(ns gi.signal
  "Signal connection with plain Clojure functions.

  A handler belongs to the handle it was connected through, not to a global
  table: the handle holds the handler, and the C side reaches it only through
  a weak reference. That is what lets a handle and a closure that captures it
  be collected together (see gi.ownership). While C owns the object the handle
  is held strongly, so its handlers keep working.

  The foreign-callable for each connection looks its handler up by id. The id
  is also GLib's user_data, and GLib's destroy notification (the object is
  finalized, or the handler is disconnected) removes the registry entry and
  frees the callable.

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:require [jolt.ffi :as ffi]
            [gi.boxed :as boxed]
            [gi.core :as gi]
            [gi.object :as obj]
            [gi.ownership :as own]))

(ffi/defcfn ^:private g-signal-connect-data
  "g_signal_connect_data"
  [:pointer :string :pointer :pointer :pointer :int]
  :ulong)

(ffi/defcfn ^:private param-spec-get-name
  "g_param_spec_get_name"
  [:pointer]
  :string)

(ffi/defcfn ^:private g-signal-handler-disconnect
  "g_signal_handler_disconnect"
  [:pointer :ulong]
  :void)

(defonce ^:private registry (atom {}))   ; id -> {:callable ptr :ref WeakReference<handler> :owner WeakReference<handle>}
(defonce ^:private next-id (atom 0))

(defn handler-count
  "Number of handlers currently registered, for diagnostics and tests."
  []
  (count @registry))

(defonce on-error
  (atom (fn [signal e]
          (binding [*out* *err*]
            (println (str "gi.signal: handler for \"" signal "\" threw: " (ex-message e)))))))

(defonce ^:private destroy-notify
  ;; GClosureNotify: void (*)(gpointer data, GClosure *closure)
  (ffi/foreign-callable
   (fn [id _closure]
     (when-let [{:keys [callable owner]} (get @registry id)]
       (swap! registry dissoc id)
       (when-let [h (some-> owner (.get))]
         (swap! (obj/handlers h) (fn [v] (filterv #(not= id (:id %)) v))))
       (ffi/free-callable callable))
     nil)
   [:pointer :pointer] :void :collect-safe))

(defn dispatch
  "Entry point for the generated callables; public because eval'd code calls it."
  [id & args]
  (when-let [{:keys [ref]} (get @registry id)]
    (when-let [handler (.get ref)]
      (apply (:fn handler) args))))

(defn- from-c
  "Converts one callback argument from its C representation."
  [{:keys [marshal table gtype]} v]
  (case marshal
    :boolean (gi/gboolean->bool v)
    :enum        (gi/enum-> table v)
    :flags       (gi/flags-> table v)
    :object      (own/acquire v)
    :fundamental (gi/ptr->obj v)
    ;; notify's ParamSpec: the handler gets the property's name
    :param-name  (keyword (param-spec-get-name v))
    ;; borrowed for the emission: a boxed value is copied into a handle
    :record      (if gtype (boxed/copy gtype v) (gi/ptr->obj v))
    v))

(defn- bad-return!
  "Throws for a handler result C cannot take. Thrown inside the handler's
  try, so it is reported like any other handler error and C gets 0."
  [signal expected r]
  (throw (ex-info (str "the " signal " handler must return " expected ", got " (pr-str r))
                  {:type :gi/bad-return :signal signal :expected expected :value r})))

(defn- to-c
  "A handler's result `r` for C, as signal `signal`'s return descriptor says."
  [signal {:keys [marshal table ffi]} r]
  (case marshal
    :boolean (gi/->gboolean r)
    :enum    (gi/->enum table r)
    :flags   (gi/->flags table r)
    :object  (gi/->ptr (obj/ptr r))
    :record  (gi/->ptr (boxed/ptr r))
    ;; a plain number, or nothing for void: the handler's own value is ignored
    :none    (case ffi
               :void nil
               (:float :double) (if (number? r) (double r) (bad-return! signal "a number" r))
               (if (integer? r) r (bad-return! signal "an integer" r)))
    r))

(defn- zero-return
  "What C gets back when a handler throws: nothing for void, 0 otherwise."
  [ret]
  (if (= :void (:ffi ret)) nil 0))

(defn connect!
  "Connects `f` to `signal` on `obj`, a handle or a raw pointer (a raw pointer
  gets a pinned handle: it is never collected). `sig` describes the signal:

      {:args [{:ffi :int :marshal :boolean}] :ret {:ffi :void :marshal :none}}

  (enum and flags descriptors also carry `:table`, see gi.core/enum-table)

  (instance and user_data are implicit). f is called with the instance's
  handle followed by the signal's arguments; GObject arguments arrive as
  handles too (borrowed from C, so through `acquire`), and a `:param-name`
  argument (notify's GParamSpec) as the property's name, a keyword. f's
  result goes back to C converted by `:ret`; for a void signal it is
  ignored. If f throws, or returns something C cannot take (nil for a gint
  status), the exception is reported to the `on-error` function and C gets
  a zero result; an exception never crosses into C. Returns GLib's handler
  id."
  [obj signal {:keys [args ret]} f]
  (let [h        (own/handle-of obj)
        id       (swap! next-id inc)
        descrs   (vec args)
        c-args   (-> [:pointer] (into (map :ffi args)) (conj :pointer))
        handler  {:id id
                  :fn (fn [instance & more]
                        (try
                          (let [vals (map from-c descrs (butlast more))
                                r    (apply f (own/acquire instance) vals)]
                            (to-c signal ret r))
                          (catch Exception e
                            (try (@on-error signal e) (catch Exception _ nil))
                            (zero-return ret))))}
        ;; foreign-callable is a macro that wants literal type vectors, and
        ;; signal shapes are only known at run time, so build the call as data.
        ;; The form must hold only symbols and numbers (eval re-emits it as
        ;; source), so it reaches the handler through `dispatch` by id.
        params   (mapv #(symbol (str "p" %)) (range (count c-args)))
        callable (eval (list 'jolt.ffi/foreign-callable
                             (list 'fn params (list* 'gi.signal/dispatch id params))
                             c-args (:ffi ret) :collect-safe))]
    (swap! (obj/handlers h) conj handler)           ; the handle owns the handler
    (swap! registry assoc id {:callable callable
                              :ref (java.lang.ref.WeakReference. handler)
                              :owner (java.lang.ref.WeakReference. h)})
    (g-signal-connect-data (obj/ptr h) signal callable id destroy-notify 0)))

(defn disconnect!
  "Disconnects a handler by the id `connect!` returned."
  [obj handler-id]
  (g-signal-handler-disconnect (obj/ptr obj) handler-id))
