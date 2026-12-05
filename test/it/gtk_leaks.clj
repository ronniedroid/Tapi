(ns it.gtk-leaks
  "Object lifetime with real GTK widgets. Needs a display:

      xvfb-run -a jolt run -m it.gtk-leaks

  Each scenario runs in its own frame, so every handle is unreachable
  afterwards, then forces a collection and checks with a weak pointer whether
  the widget was really finalized."
  (:require [jolt.ffi :as ffi]
            [gi.object :as obj]
            [gi.ownership :as own]
            [gi.signal :as signal]
            [gtk.button :as button]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn gtk-window-destroy "gtk_window_destroy" [:pointer] :void)
(ffi/defcfn g-object-run-dispose "g_object_run_dispose" [:pointer] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)

(def clicked {:args [] :ret {:ffi :void :marshal :none}})

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj ok?)
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (own/collect!) (own/collect!))
(defn new-button [label] (own/acquire (button/make-with-label label)))
(defn new-window [] (own/acquire (window/make)))

(gtk-init)
(settle!)
(def baseline (signal/handler-count))

;; 1. an unparented floating widget
(let [slot (atom nil)]
  ((fn [] (reset! slot (track (obj/ptr (new-button "floating"))))))
  (settle!)
  (check "unparented floating button is freed" (not (alive? @slot))))

;; 2. a handler that captures its own widget
(let [slot (atom nil)]
  ((fn []
     (let [b (new-button "self")]
       (reset! slot (track (obj/ptr b)))
       (signal/connect! b "clicked" clicked (fn [self] (obj/ptr b))))))
  (settle!)
  (check "button whose handler captures itself is freed" (not (alive? @slot))))

;; 3. a window keeps its child alive, and the child's handlers keep working
(let [fired (atom 0) wslot (atom nil) bslot (atom nil) w-ptr (atom nil) b-ptr (atom nil)]
  ((fn []
     (let [b (new-button "child") w (new-window)]
       (reset! wslot (track (obj/ptr w))) (reset! bslot (track (obj/ptr b)))
       (reset! w-ptr (obj/ptr w))        (reset! b-ptr (obj/ptr b))
       (signal/connect! b "clicked" clicked (fn [self] (swap! fired inc) (obj/ptr b)))
       (window/set-child! (obj/ptr w) (obj/ptr b)))))
  (settle!)
  (check "child stays alive while its window does" (alive? @bslot))
  (emit-by-name @b-ptr "clicked")
  (check "its handler still fires after the Clojure handles are dropped" (= 1 @fired) @fired)
  ;; 3b. drop the window too
  (gtk-window-destroy @w-ptr)
  (settle!)
  (check "destroying the window frees window and child (handler captured only the child)"
         (and (not (alive? @wslot)) (not (alive? @bslot)))
         [(alive? @wslot) (alive? @bslot)]))

;; 4. a child that captures its own handle, removed from a live window
(let [bslot (atom nil) w (new-window)]
  ((fn []
     (let [b (new-button "removed")]
       (reset! bslot (track (obj/ptr b)))
       (signal/connect! b "clicked" clicked (fn [self] (obj/ptr b)))
       (window/set-child! (obj/ptr w) (obj/ptr b))
       (window/set-child! (obj/ptr w) nil))))
  (settle!)
  (check "child removed from a live window is freed" (not (alive? @bslot)))
  (check "and so are its handlers" (= baseline (signal/handler-count))
         [baseline (signal/handler-count)])
  (gtk-window-destroy (obj/ptr w)))
(settle!)

;; 5. KNOWN LIMITATION: a descendant's handler captures an ancestor's handle.
;; The cycle runs through C (window -> child -> handler -> window handle), which
;; the collector cannot see. g_object_run_dispose on the window breaks it.
(let [wslot (atom nil) bslot (atom nil) w-ptr (atom nil)]
  ((fn []
     (let [b (new-button "limit") w (new-window)]
       (reset! wslot (track (obj/ptr w))) (reset! bslot (track (obj/ptr b)))
       (reset! w-ptr (obj/ptr w))
       (signal/connect! b "clicked" clicked (fn [self] (obj/ptr w)))     ; child captures the window
       (window/set-child! (obj/ptr w) (obj/ptr b))
       (gtk-window-destroy (obj/ptr w)))))
  (settle!)
  (check "KNOWN LIMITATION: child capturing its window keeps both alive after destroy"
         (and (alive? @wslot) (alive? @bslot)))
  (g-object-run-dispose @w-ptr)
  (settle!)
  (check "g_object_run_dispose on the window releases the cycle"
         (and (not (alive? @wslot)) (not (alive? @bslot)))
         [(alive? @wslot) (alive? @bslot)]))

(check "handler registry back to baseline" (= baseline (signal/handler-count))
       [baseline (signal/handler-count)])

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
