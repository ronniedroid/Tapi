(ns tapi.signal
  "Signal connection with plain Clojure functions.

  A handler belongs to the handle it was connected through, not to a global
  table: the handle holds the handler, and the C side reaches it only through
  a weak reference. That is what lets a handle and a closure that captures it
  be collected together (see tapi.ownership). While C owns the object the handle
  is held strongly, so its handlers keep working.

  GLib's user_data is the handler's id: one foreign-callable per C signature
  serves every connection, finding its handler by that id. GLib's destroy
  notification (the object is finalized, or the handler is disconnected)
  removes the registry entry.

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:require [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.variant :as variant]))

(ffi/defcfn ^:private g-signal-connect-data
  "g_signal_connect_data"
  [:pointer :string :pointer :pointer :pointer :int]
  :ulong)

(ffi/defcfn ^:private param-spec-get-name
  "g_param_spec_get_name"
  [:pointer]
  :string)

(ffi/defcfn ^:private g-strdup "g_strdup" [:string] :pointer)

(ffi/defcfn ^:private g-signal-handler-disconnect
  "g_signal_handler_disconnect"
  [:pointer :ulong]
  :void)

;; id -> {:ref WeakReference<handler> :owner WeakReference<handle>}
;; handler is {:id id :fn f}, f taking the instance and the signal's arguments
(defonce ^:private registry (atom {}))
(defonce ^:private next-id (atom 0))

(defn handler-count
  "Number of handlers currently registered, for diagnostics and tests."
  []
  (count @registry))

(defonce on-error
  (atom (fn [signal e]
          (binding [*out* *err*]
            (println (str "tapi.signal: handler for \"" signal "\" threw: " (ex-message e)))))))

(defonce ^:private destroy-notify
  ;; GClosureNotify: void (*)(gpointer data, GClosure *closure)
  (ffi/foreign-callable
   (fn [id _closure]
     (when-let [{:keys [owner]} (get @registry id)]
       (swap! registry dissoc id)
       (when-let [h (some-> owner (.get))]
         (swap! (obj/handlers h) (fn [v] (filterv #(not= id (:id %)) v)))))
     nil)
   [:pointer :pointer] :void :collect-safe))

(defn lookup
  "The function of live handler `id`, or nil. Public because the callables
  built by `callable-for` call it."
  [id]
  (when-let [e (get @registry id)]
    (:fn (.get (:ref e)))))

;; ---------------------------------------------------------------------------
;; Callables, one per C signature
;;
;; GLib passes the handler id as user_data, the callback's last argument, so
;; one callable serves every connection with the same C signature: it finds
;; its handler by that id. foreign-callable is a macro that wants literal type
;; vectors, so `sig` builds the callable at compile time from a literal
;; descriptor. Nothing is compiled at run time, which keeps `eval` (and the
;; compiler) out of built binaries. Each signature's callable is made once
;; and kept for the life of the process (there are few distinct signatures).

(defonce ^:private callables (atom {}))   ; [c-args ret-ffi] -> callable

(defn zero-for
  "What C gets when no handler answers: nothing for void, 0 otherwise.
  Public because `sig` expands to it."
  [ret-ffi]
  (case ret-ffi :void nil (:float :double) 0.0 0))

(defn cached-callable
  "The callable for signature key `k`, made by `make` the first time.
  Public because `sig` expands to it."
  [k make]
  (or (get @callables k)
      (let [c (make)]
        (get (swap! callables #(if (% k) % (assoc % k c))) k))))

(defmacro sig
  "A signal descriptor for `connect!`: the literal map `m`,

      {:args [{:ffi :int :marshal :boolean}] :ret {:ffi :void :marshal :none}}

  with the callable for its C signature added under :callable. Every :ffi
  must be a literal keyword, since the callable is built at compile time.
  Cheap to evaluate repeatedly: the callable is made once per signature."
  [m]
  (let [ffi-of  (fn [d]
                  (let [t (:ffi d)]
                    (when-not (keyword? t)
                      (throw (ex-info (str "tapi.signal/sig needs literal :ffi keywords, got " (pr-str t))
                                      {:type :tapi/bad-signal-descriptor :descriptor m})))
                    t))
        c-args  (-> [:pointer] (into (map ffi-of (:args m))) (conj :pointer))
        ret-ffi (ffi-of (:ret m))
        params  (mapv #(symbol (str "p" %)) (range (count c-args)))
        zero    (zero-for ret-ffi)]
    `(assoc ~m :callable
            (cached-callable
             ~[c-args ret-ffi]
             (fn []
               (ffi/foreign-callable
                (fn ~params
                  (let [handler# (lookup ~(peek params))]
                    (if handler# (handler# ~@(pop params)) ~zero)))
                ~c-args ~ret-ffi :collect-safe))))))

;; ---------------------------------------------------------------------------
;; Conversions, chosen once per connection

(defn arg-converter
  "The converter for one argument C passes to a handler (a signal's or a
  tapi.callback's), from its C representation."
  [{:keys [marshal table gtype]}]
  (case marshal
    :boolean     tapi/gboolean->bool
    :enum        #(tapi/enum-> table %)
    :flags       #(tapi/flags-> table %)
    :object      own/acquire
    :fundamental tapi/ptr->obj
    ;; notify's ParamSpec: the handler gets the property's name
    :param-name  #(keyword (param-spec-get-name %))
    ;; borrowed for the emission: a boxed value is copied into a handle
    :record      (if gtype #(boxed/copy gtype %) tapi/ptr->obj)
    ;; a handle with a reference of its own (`@v` for the Clojure value)
    :variant     variant/borrow
    identity))

(defn- bad-return!
  "Throws for a handler result C cannot take. Thrown inside the handler's
  try, so it is reported like any other handler error and C gets 0."
  [signal expected r]
  (throw (ex-info (str "the " signal " handler must return " expected ", got " (pr-str r))
                  {:type :tapi/bad-return :signal signal :expected expected :value r})))

(defn result-converter
  "The converter for a handler's result, as return descriptor `ret` says;
  `signal` names the signal or callback type in error messages. An object
  or string C takes ownership of (`:transfer :full`) gets a reference or a
  copy of its own."
  [signal {:keys [marshal table ffi transfer]}]
  (case marshal
    :boolean tapi/->gboolean
    :enum    #(tapi/->enum table %)
    :flags   #(tapi/->flags table %)
    :object  (if (= :full transfer)
               #(tapi/->ptr (some-> % own/ref!))
               #(tapi/->ptr (obj/ptr %)))
    :record  #(tapi/->ptr (boxed/ptr %))
    ;; a handle or a Clojure value; C only borrows a transfer=none result,
    ;; and nothing would free one made here
    :variant (if (= :full transfer)
               variant/dup
               #(if (or (nil? %) (variant/variant? %))
                  (tapi/->ptr (variant/ptr %))
                  (bad-return! signal "a GIVariant or nil: C borrows the result" %)))
    (:string :string-owned)
    (if (= :full transfer)
      #(if (or (nil? %) (string? %)) (tapi/->ptr (some-> % g-strdup)) (bad-return! signal "a string or nil" %))
      #(bad-return! signal "nothing: C would not free the string" %))
    ;; a plain number, or nothing for void: the handler's own value is ignored
    :none    (case ffi
               :void (constantly nil)
               (:float :double) #(if (number? %) (double %) (bad-return! signal "a number" %))
               #(if (integer? %) % (bad-return! signal "an integer" %)))
    identity))

(defn- array-reader
  "For an :array argument {:elem descr :length i}: a function of all the
  signal's C arguments answering a vector. Without :length the array ends
  in NULL. The array and its elements are C's, borrowed for the emission."
  [i {:keys [elem length]}]
  (let [conv (if (= :string (:marshal elem)) tapi/peek-string (arg-converter elem))
        at   (fn [p k] (ffi/read p :pointer (* (ffi/sizeof :pointer) k)))]
    (fn [cargs]
      (let [p (nth cargs i)]
        (cond
          (ffi/null? p) []
          length        (mapv #(conv (at p %)) (range (nth cargs length)))
          :else         (loop [k 0 acc []]
                          (let [e (at p k)]
                            (if (ffi/null? e) acc (recur (inc k) (conj acc (conv e)))))))))))

(defn- array-handler-fn
  "handler-fn for a signal with an :array argument, whose length is another
  argument, marked :hidden, that `f` does not get."
  [h signal descrs ret f]
  (let [out   (result-converter signal ret)
        zero  (zero-for (:ffi ret))
        reads (into [] (keep-indexed
                        (fn [i d]
                          (case (:marshal d)
                            :hidden nil
                            :array  (array-reader i d)
                            (let [c (arg-converter d)] (fn [cargs] (c (nth cargs i)))))))
                    descrs)]
    (fn [_ & more]
      (try
        (let [cargs (vec more)]
          (out (apply f h (mapv #(% cargs) reads))))
        (catch Exception e
          (try (@on-error signal e) (catch Exception _ nil))
          zero)))))

(defn- handler-fn
  "The function the callable calls: takes the instance and the signal's C
  arguments, calls `f` with handle `h` and the converted arguments, and
  converts the result. Fixed arities up to four arguments, so an emission
  allocates no argument lists. `h` is the instance's canonical handle:
  capturing it is safe, since the handle owns this function (a cycle the
  collector frees, see tapi.ownership)."
  [h signal descrs ret f]
  (let [[c0 c1 c2 c3 :as cs] (mapv arg-converter descrs)
        out  (result-converter signal ret)
        zero (zero-for (:ffi ret))
        fail (fn [e]
               (try (@on-error signal e) (catch Exception _ nil))
               zero)]
    (case (count cs)
      0 (fn [_] (try (out (f h)) (catch Exception e (fail e))))
      1 (fn [_ a] (try (out (f h (c0 a))) (catch Exception e (fail e))))
      2 (fn [_ a b] (try (out (f h (c0 a) (c1 b))) (catch Exception e (fail e))))
      3 (fn [_ a b c] (try (out (f h (c0 a) (c1 b) (c2 c))) (catch Exception e (fail e))))
      4 (fn [_ a b c d] (try (out (f h (c0 a) (c1 b) (c2 c) (c3 d))) (catch Exception e (fail e))))
      (fn [_ & more]
        (try (out (apply f h (map #(%1 %2) cs more)))
             (catch Exception e (fail e)))))))

(defn connect!
  "Connects `f` to `signal` on `obj`, a handle or a raw pointer (a raw pointer
  gets a pinned handle: it is never collected). The descriptor describes the
  signal and is built with the `sig` macro:

      (sig {:args [{:ffi :int :marshal :boolean}] :ret {:ffi :void :marshal :none}})

  (enum and flags descriptors also carry `:table`, see tapi.core/enum-table;
  instance and user_data are implicit). f is called with the instance's
  handle followed by the signal's arguments; GObject arguments arrive as
  handles too (borrowed from C, so through `acquire`), an array of objects
  or strings as a vector (`{:ffi :pointer :marshal :array :elem {...}
  :length i}`, argument i being its length, marked `:hidden`), and a `:param-name`
  argument (notify's GParamSpec) as the property's name, a keyword. f's
  result goes back to C converted by `:ret`; for a void signal it is
  ignored. If f throws, or returns something C cannot take (nil for a gint
  status), the exception is reported to the `on-error` function and C gets
  a zero result; an exception never crosses into C. Returns GLib's handler
  id."
  [obj signal {:keys [args ret callable]} f]
  (when-not callable
    (throw (ex-info (str "the descriptor for " signal " has no :callable: build it with tapi.signal/sig")
                    {:type :tapi/bad-signal-descriptor :signal signal})))
  (let [h        (own/handle-of obj)
        id       (swap! next-id inc)
        make     (if (some #(= :array (:marshal %)) args) array-handler-fn handler-fn)
        handler  {:id id :fn (make h signal (vec args) ret f)}]
    (swap! (obj/handlers h) conj handler)           ; the handle owns the handler
    (swap! registry assoc id {:ref (java.lang.ref.WeakReference. handler)
                              :owner (java.lang.ref.WeakReference. h)})
    (g-signal-connect-data (obj/ptr h) signal callable id destroy-notify 0)))

(defn disconnect!
  "Disconnects a handler by the id `connect!` returned."
  [obj handler-id]
  (g-signal-handler-disconnect (obj/ptr obj) handler-id))
