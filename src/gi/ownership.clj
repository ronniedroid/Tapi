(ns gi.ownership
  "Reference ownership for GObjects, using toggle references as PyGObject and
  gjs do.

  Every object that has a Clojure handle gets exactly one *toggle reference*,
  held by its canonical handle. GObject calls our notify function when that
  toggle reference becomes the only reference left (`last`) and when another
  reference appears again:

      C owns the object too   the handle is strongly held (in `strong`), so it
                              and its signal handlers live as long as the
                              object does
      only we own it          the handle is plain garbage once the program
                              stops using it, and so are the closures that
                              capture it; its arena cleanup then drops the
                              toggle reference and the object is freed

  A plain strong reference could not do this: a handler that captures its own
  handle would keep the object alive forever, because the closure registry is
  a GC root and the handle holds a reference to the object.

  How a handle is obtained depends on what C promised (GIR's
  transfer-ownership):

      transfer=full   `adopt`    the reference is ours already; a floating one
                                 is sunk first
      transfer=none   `acquire`  the object is borrowed; take a reference with
                                 g_object_ref_sink (right for floating and
                                 non-floating objects alike)

  Both answer the canonical handle for the object, which is the same handle
  every time while one exists.

  Release runs when `ffi/drain-auto-arenas!` runs, on whichever thread does
  that, and GTK objects must be finalized on the main thread. The default
  dispatcher therefore drops the toggle reference immediately only when the
  calling thread owns the default GLib main context, and otherwise queues the
  release and schedules a g_idle_add on the main loop.

  Needs libglib-2.0 and libgobject-2.0 declared under :jolt/native."
  (:require [jolt.ffi :as ffi]
            [gi.object :as obj]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private g-object-ref "g_object_ref" [:pointer] :pointer)
(ffi/defcfn ^:private g-object-ref-sink "g_object_ref_sink" [:pointer] :pointer)
(ffi/defcfn ^:private g-object-unref "g_object_unref" [:pointer] :void)
(ffi/defcfn ^:private g-object-is-floating "g_object_is_floating" [:pointer] :int)
(ffi/defcfn ^:private g-object-add-toggle-ref "g_object_add_toggle_ref" [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private g-object-remove-toggle-ref "g_object_remove_toggle_ref" [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private g-main-context-default "g_main_context_default" [] :pointer)
(ffi/defcfn ^:private g-main-context-is-owner "g_main_context_is_owner" [:pointer] :int)
(ffi/defcfn ^:private g-idle-add "g_idle_add" [:pointer :pointer] :uint)

;; ---------------------------------------------------------------------------
;; State

(defonce ^:private cache (atom {}))     ; ptr -> WeakReference<GIObject>: the canonical handle
(defonce ^:private strong (atom {}))    ; ptr -> GIObject, while C holds other references
(defonce ^:private pinned (atom #{}))   ; handles that are never collected
(defonce ^:private toggles (atom {}))   ; ptr -> id of the handle whose toggle reference is installed
(defonce ^:private next-id (atom 0))

(defn- live
  "The canonical handle for `p` if it has not been garbage collected."
  [p]
  (some-> (get @cache p) (.get)))

(defn- forget!
  "Drops the cache and strong entries for `p` that belong to handle `id`. A
  cache entry whose handle was already collected belongs to nobody, so it goes
  too."
  [p id]
  (swap! cache (fn [m]
                 (let [r (get m p)]
                   (if (and r (let [h (.get r)] (or (nil? h) (= id (obj/id h)))))
                     (dissoc m p)
                     m))))
  (swap! strong (fn [m]
                  (let [h (get m p)]
                    (if (and h (= id (obj/id h))) (dissoc m p) m)))))

;; ---------------------------------------------------------------------------
;; Toggle notifications

(defonce ^:private toggle-notify
  ;; void (*GToggleNotify)(gpointer data, GObject *object, gboolean is_last_ref)
  ;; `data` is the id of the handle that installed the toggle reference. May be
  ;; called from any thread.
  (ffi/foreign-callable
   (fn [id p last?]
     (if (zero? last?)
       (when-let [h (live p)]
         (when (= id (obj/id h))
           (swap! strong assoc p h)))
       (swap! strong (fn [m] (let [h (get m p)]
                               (if (and h (= id (obj/id h))) (dissoc m p) m)))))
     nil)
   [:pointer :pointer :int] :void :collect-safe))

;; ---------------------------------------------------------------------------
;; Release dispatching

(defonce ^:private pending (atom []))          ; release thunks waiting for the main thread
(defonce ^:private idle-scheduled? (atom false))

(defn pending-count
  "Number of releases queued for the main thread."
  []
  (count @pending))

(defn flush!
  "Runs every queued release on the calling thread, which should be the GTK
  main thread. Answers how many ran."
  []
  (let [[old _] (swap-vals! pending (constantly []))]
    (doseq [release old] (release))
    (count old)))

(defonce ^:private idle-callback
  ;; GSourceFunc: gboolean (*)(gpointer). Returning 0 removes the source.
  (ffi/foreign-callable
   (fn [_]
     (reset! idle-scheduled? false)
     (flush!)
     0)
   [:pointer] :int :collect-safe))

(defn- schedule! []
  (when (compare-and-set! idle-scheduled? false true)
    (g-idle-add idle-callback 0)))

(defn main-thread?
  "True when this thread owns the default GLib main context: it is running the
  main loop, or has acquired the context."
  []
  (not (zero? (g-main-context-is-owner (g-main-context-default)))))

(defn default-dispatch!
  "Run the release now on the main thread; otherwise queue it and wake the
  main loop."
  [release]
  (if (main-thread?)
    (release)
    (do (swap! pending conj release)
        (schedule!))))

(defonce ^:private dispatcher (atom default-dispatch!))

(defn set-dispatcher!
  "Replaces the function that performs a release. It is called with a no-argument
  function that drops an object's toggle reference or frees a boxed value
  (gi.boxed), once per released handle, and decides when and where to call it. Pass default-dispatch! to restore the
  default."
  [f]
  (reset! dispatcher f))

(defn dispatch!
  "Hands `release`, a no-argument function, to the current dispatcher. For
  other kinds of handle (gi.boxed) whose release must also run on the main
  thread."
  [release]
  (@dispatcher release))

(defn- release-toggle!
  "Drops handle `id`'s toggle reference on `p`, once. Safe to call twice."
  [p id]
  (let [[old _] (swap-vals! toggles (fn [m] (if (= id (get m p)) (dissoc m p) m)))]
    (when (= id (get old p))
      (forget! p id)
      (g-object-remove-toggle-ref p toggle-notify id))))

;; ---------------------------------------------------------------------------
;; Handles

(defn- install-handle!
  "Builds the canonical handle for `p`. Precondition: we own one plain
  reference to `p`, which this converts into the toggle reference."
  [p]
  ;; A handle for this object may have been collected without its cleanup
  ;; having run yet. GObject allows one toggle reference per object, so finish
  ;; that release now. It is safe from any thread because our plain reference
  ;; keeps the object from being finalized.
  (when-let [stale (get @toggles p)]
    (release-toggle! p stale))
  (let [id    (swap! next-id inc)
        arena (ffi/auto-arena)
        h     (obj/->GIObject p arena id (atom []))]
    (swap! cache assoc p (java.lang.ref.WeakReference. h))
    (swap! toggles assoc p id)
    ;; Start out strong. If nobody else owns the object, dropping our plain
    ;; reference below makes GObject call notify(last), which lets go again.
    (swap! strong assoc p h)
    ;; The cleanup captures the raw pointer and id, never the handle.
    (ffi/reinterpret arena p 8 (fn [q] (@dispatcher (fn [] (release-toggle! q id)))))
    (g-object-add-toggle-ref p toggle-notify id)
    (g-object-unref p)
    h))

(defn adopt
  "The canonical handle for a pointer returned with transfer=full: the
  reference is ours already. A floating reference is sunk so the object is
  owned like any other. NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (when-not (zero? (g-object-is-floating p))
      (g-object-ref-sink p))
    (if-let [h (live p)]
      (do (g-object-unref p) h)      ; the handle's toggle reference already covers it
      (install-handle! p))))

(defn acquire
  "The canonical handle for a pointer returned with transfer=none (borrowed, or
  floating): takes a reference of our own with g_object_ref_sink when a new
  handle is needed. NULL answers nil."
  [p]
  (when-not (ffi/null? p)
    (or (live p)
        (do (g-object-ref-sink p)
            (install-handle! p)))))

(defn pin!
  "Makes `h` immortal: it is never collected, so its object and handlers live
  for the life of the process. Answers `h`. This is what a raw pointer gets
  when something needs a handle for it, since a raw pointer carries no
  lifetime information."
  [h]
  (swap! pinned conj h)
  h)

(defn handle-of
  "A handle for `x`: `x` itself if it is one, otherwise the canonical handle
  for the raw pointer, pinned."
  [x]
  (cond
    (obj/object? x) x
    (integer? x)    (pin! (acquire x))
    :else           (throw (ex-info (str "Not a GObject handle or pointer: " (pr-str x))
                                    {:type :gi/not-an-object :value x}))))

(defn ref!
  "Takes an additional reference to `x` (a handle or a raw pointer) and answers
  the raw pointer. Use it to pass an object to C as a transfer=full argument: C
  consumes that reference, and the handle keeps its own."
  [x]
  (g-object-ref (obj/ptr x)))

;; ---------------------------------------------------------------------------
;; Forcing collection (tests, shutdown)

(defn collect!
  "Forces a full collection, runs the cleanups of reclaimed handles and flushes
  the queue on this thread. For tests and diagnostics; normal code never needs
  it. Answers the number of handles released."
  []
  ((resolve 'jolt.host/gc-full!))
  (let [n (ffi/drain-auto-arenas!)]
    (flush!)
    n))

(defn shutdown!
  "Releases what is already reclaimed and flushes the queue. Handles still
  reachable keep their references, which is fine: the process is exiting."
  []
  (ffi/drain-auto-arenas!)
  (flush!))
