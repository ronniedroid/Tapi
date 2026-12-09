(ns tapi.class
  "GObject classes defined in Clojure, whose state is an atom.

      (class/defobject Todo
        {:properties {:text :string
                      :done {:type :boolean :default false}}})

      (def t (class/make Todo {:text \"Buy milk\"}))
      (swap! (class/state t) assoc :done true)   ; GTK sees notify::done
      (prop/get t :done)                         ; => true
      (list-store/make (class/gtype Todo))

  Each instance is a real GObject of a type registered with GLib, so GTK
  can hold it in a list store, bind its properties and watch them. Its
  properties are views onto the keys of one atom:

    - GTK reading a property reads that key of the atom.
    - GTK setting one (prop/set!, a binding) does a swap!.
    - Any swap! that changes a property's key emits notify for it, once.
    - A value that does not suit the property's type is refused at the
      swap!, before GTK sees it.

  The atom may hold more keys than the properties: plain Clojure data that
  GTK never sees.

  The atom lives in the object's handle, as signal handlers do, so a state
  that refers back to its own object (or a handler that captures it) is
  collected with it. While C holds the object (a list store, a binding),
  the handle and so the state stay alive whether Clojure keeps it or not.

  Property types: :string, :boolean, :int, :uint, :int64, :double and
  :object (`:of` a GType or a class from here, default any GObject).
  Property names are GObject's: lowercase letters, digits and -, starting
  with a letter (:done, not :done?). Properties are read-write.

  Instances are made from Clojure (`make`) or by GTK. Change the state on
  GTK's thread: notify handlers run where the swap! runs."
  (:refer-clojure :exclude [instance?])
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.callback :as callback]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]))

(ffi/defcfn ^:private type-register "g_type_register_static_simple"
  [:size_t :string :uint :pointer :uint :pointer :uint] :size_t)
(ffi/defcfn ^:private type-query "g_type_query" [:size_t :pointer] :void)
(ffi/defcfn ^:private type-from-name "g_type_from_name" [:string] :size_t)
(ffi/defcfn ^:private type-parent "g_type_parent" [:size_t] :size_t)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-name-of "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private object-get-type "g_object_get_type" [] :size_t)
(ffi/defcfn ^:private object-new "g_object_new_with_properties"
  [:size_t :uint :pointer :pointer] :pointer)
(ffi/defcfn ^:private install-property "g_object_class_install_property"
  [:pointer :uint :pointer] :void)
(ffi/defcfn ^:private notify-by-pspec "g_object_notify_by_pspec" [:pointer :pointer] :void)

(ffi/defcfn ^:private spec-string "g_param_spec_string"
  [:string :string :string :pointer :int] :pointer)
(ffi/defcfn ^:private spec-boolean "g_param_spec_boolean"
  [:string :string :string :int :int] :pointer)
(ffi/defcfn ^:private spec-int "g_param_spec_int"
  [:string :string :string :int :int :int :int] :pointer)
(ffi/defcfn ^:private spec-uint "g_param_spec_uint"
  [:string :string :string :uint :uint :uint :int] :pointer)
(ffi/defcfn ^:private spec-int64 "g_param_spec_int64"
  [:string :string :string :int64 :int64 :int64 :int] :pointer)
(ffi/defcfn ^:private spec-double "g_param_spec_double"
  [:string :string :string :double :double :double :int] :pointer)
(ffi/defcfn ^:private spec-object "g_param_spec_object"
  [:string :string :string :size_t :int] :pointer)

;; GParamFlags: readable | writable, and explicit notify, since the state's
;; watch announces changes itself (GObject would announce every set again)
(def ^:private param-flags (bit-or 1 2 (bit-shift-left 1 30)))

;; ---------------------------------------------------------------------------
;; Property declarations

(def ^:private kinds #{:string :boolean :int :uint :int64 :double :object})

(def ^:private ranges
  {:int    [-2147483648 2147483647]
   :uint   [0 4294967295]
   :int64  [-9223372036854775808 9223372036854775807]
   :double [(- Double/MAX_VALUE) Double/MAX_VALUE]})

(def ^:private zero
  {:string nil :boolean false :int 0 :uint 0 :int64 0 :double 0.0 :object nil})

(defn- bad-declaration! [type-name msg & [data]]
  (throw (ex-info (str "defobject " type-name ": " msg)
                  (merge {:type :tapi/bad-class} data))))

(defn- gtype-of
  "A GType from a number or a class made here."
  [x]
  (if (map? x) (:gtype x) x))

(defn- property
  "A property declaration as a map: `k` its key, `v` a type keyword or a
  map with :type and optionally :default, :min, :max, :of, :doc."
  [type-name k v]
  (let [{t :type :as d} (if (keyword? v) {:type v} v)
        n (when (keyword? k) (name k))]
    (when-not (and n (nil? (namespace k)) (re-matches #"[a-z][a-z0-9-]*" n))
      (bad-declaration! type-name
                        (str "property " (pr-str k) " is not a GObject property name"
                             " (lowercase letters, digits and -, starting with a letter"
                             (when (and n (str/ends-with? n "?")) (str "; :" (subs n 0 (dec (count n))) " would do"))
                             ")")
                        {:property k}))
    (when-not (kinds t)
      (bad-declaration! type-name (str "property " k " has type " (pr-str t)
                                       ", expected one of " (str/join " " (sort kinds)))
                        {:property k}))
    (let [[lo hi] (ranges t)
          lo      (:min d lo)
          hi      (:max d hi)
          dflt    (if (contains? d :default) (:default d) (zero t))]
      (cond-> {:key k :name n :kind t :default dflt :doc (or (:doc d) "")}
        lo         (assoc :min lo :max hi)
        (= :object t) (assoc :of (gtype-of (:of d)))))))

;; ---------------------------------------------------------------------------
;; Values: the validator of each instance's atom

(defn- suits?
  "Whether `x` can be the value of property `p`."
  [{:keys [kind min max of]} x]
  (case kind
    :string  (or (nil? x) (string? x))
    :boolean (boolean? x)
    (:int :uint :int64) (and (integer? x) (<= min x max))
    :double  (and (number? x) (<= min x max))
    :object  (or (nil? x)
                 (and (obj/object? x)
                      (or (nil? of) (not (zero? (type-is-a (obj/instance-gtype (obj/ptr x)) of))))))))

(defn- expected [{:keys [kind min max of]}]
  (case kind
    :string  "a string or nil"
    :boolean "true or false"
    (:int :uint :int64) (str "an integer from " min " to " max)
    :double  (str "a number from " min " to " max)
    :object  (str "a " (if of (type-name-of of) "GObject") " handle or nil")))

(defn- check-value! [type-name p x]
  (when-not (suits? p x)
    (throw (ex-info (str "Cannot set " type-name ":" (:name p) ": expected " (expected p)
                         ", got " (pr-str x))
                    {:type :tapi/bad-property-value :object type-name
                     :property (:key p) :value x}))))

;; ---------------------------------------------------------------------------
;; Registry

(defonce ^:private classes (atom {}))   ; GType -> class

(defn- class-of-type
  "The class made here that GType `g` is, or derives from; nil if none."
  [g]
  (loop [g g]
    (when-not (zero? g)
      (or (get @classes g) (recur (type-parent g))))))

(defn- class-chain
  "Classes made here from `c` up: subclasses first."
  [c]
  (take-while some? (iterate #(class-of-type (type-parent (:gtype %))) c)))

(defn- all-properties [c]
  (mapcat :properties (reverse (class-chain c))))

(defn- report! [what e]
  (try (@callback/on-error what e) (catch Exception _ nil)))

;; ---------------------------------------------------------------------------
;; Instances' state

(defn- new-state
  "The atom of a new instance `p` of class `c`: the defaults, checked on
  every change, and a watch that emits notify for each property whose key
  changed."
  [p c]
  (let [props (vec (all-properties c))
        tn    (:type-name c)
        a     (atom (into {} (map (juxt :key :default)) props))]
    (set-validator! a (fn [m]
                        (doseq [pr props] (check-value! tn pr (get m (:key pr))))
                        true))
    (add-watch a ::notify
               (fn [_ _ old new]
                 (when-not (identical? old new)
                   (doseq [pr props
                           :when (not= (get old (:key pr)) (get new (:key pr)))]
                     (notify-by-pspec p @(:pspec pr))))))
    a))

(defn state
  "The atom holding the state of `h`, an instance of a class made with
  `defobject`. Its property keys are the object's properties."
  [h]
  (let [c (when (obj/object? h) (class-of-type (obj/instance-gtype (obj/ptr h))))]
    (when-not c
      (throw (ex-info (str "Not an instance of a class defined with defobject: " (pr-str h))
                      {:type :tapi/not-a-clojure-object :value h})))
    (obj/state h #(new-state (obj/ptr h) c))))

;; ---------------------------------------------------------------------------
;; GObject's side: class_init, set_property, get_property

(defn- prop-of
  "The property declaration behind ParamSpec `ps` of the class that owns it,
  `id` its index there."
  [ps id]
  (let [owner (ffi/read ps :size_t abi/param-spec-owner-type)]
    (nth (:properties (get @classes owner)) (dec id))))

(defonce ^:private set-property
  (ffi/foreign-callable
   (fn [o id v ps]
     (try
       (let [h (own/acquire o)
             p (prop-of ps id)]
         (swap! (state h) assoc (:key p) (prop/read-value v)))
       (catch Exception e (report! (str (type-name-of (obj/instance-gtype o)) " set_property") e)))
     nil)
   [:pointer :uint :pointer :pointer] :void :collect-safe))

(defonce ^:private get-property
  (ffi/foreign-callable
   (fn [o id v ps]
     (try
       (let [h (own/acquire o)
             p (prop-of ps id)]
         (prop/write-value! v (get @(state h) (:key p))))
       (catch Exception e (report! (str (type-name-of (obj/instance-gtype o)) " get_property") e)))
     nil)
   [:pointer :uint :pointer :pointer] :void :collect-safe))

(defn- param-spec [{:keys [name kind doc default min max of]}]
  (case kind
    :string  (tapi/call-with-cstring default #(spec-string name name doc % param-flags))
    :boolean (spec-boolean name name doc (tapi/->gboolean default) param-flags)
    :int     (spec-int name name doc min max default param-flags)
    :uint    (spec-uint name name doc min max default param-flags)
    :int64   (spec-int64 name name doc min max default param-flags)
    :double  (spec-double name name doc (double min) (double max) (double default) param-flags)
    :object  (spec-object name name doc (or of (object-get-type)) param-flags)))

(defn- init-class!
  "GObject's class_init: our set_property and get_property, and a ParamSpec
  per property, numbered from 1 in declaration order."
  [klass]
  (let [c (get @classes (ffi/read klass :size_t abi/class-type))]
    ;; the value comes before the offset in ffi/write
    (ffi/write klass :pointer set-property abi/object-class-set-property)
    (ffi/write klass :pointer get-property abi/object-class-get-property)
    (doseq [[i p] (map-indexed vector (:properties c))]
      (let [ps (param-spec p)]
        (reset! (:pspec p) ps)
        (install-property klass (inc i) ps)))))

(defonce ^:private class-init
  (ffi/foreign-callable
   (fn [klass _]
     (try (init-class! klass)
          (catch Exception e (report! "class_init" e)))
     nil)
   [:pointer :pointer] :void :collect-safe))

;; ---------------------------------------------------------------------------
;; API

(defn- same-shape? [a b]
  (= (map #(dissoc % :pspec) (:properties a)) (map #(dissoc % :pspec) (:properties b))))

(defn register!
  "Registers the GObject type `type-name` with `opts` ({:properties {...}}),
  once per process, and answers the class. `defobject` calls this.
  Registering the same name again with the same properties (reloading a
  namespace) answers the class already registered."
  [type-name {:keys [properties] :as opts}]
  (when-not (re-matches #"[A-Za-z_][A-Za-z0-9_+-]{2,}" type-name)
    (bad-declaration! type-name "not a GType name (letters, digits, _ + -, at least 3)"))
  (when-let [bad (seq (remove #{:properties :type-name :doc} (keys opts)))]
    (bad-declaration! type-name (str "unknown options " (str/join " " bad))))
  (let [props (mapv #(assoc (property type-name (key %) (val %)) :pspec (atom nil))
                    properties)
        want  {:type-name type-name :properties props}
        g     (type-from-name type-name)]
    (if-not (zero? g)
      (let [c (get @classes g)]
        (cond
          (nil? c) (bad-declaration! type-name "a GType of that name exists already, not made here")
          (same-shape? c want) c
          :else (bad-declaration! type-name
                                  "registered already with other properties; GLib cannot change a type, restart to redefine it")))
      (let [parent (object-get-type)
            q      (ffi/alloc abi/type-query)
            _      (type-query parent q)
            csize  (ffi/read q :uint32 (ffi/field-offset abi/type-query :class-size))
            isize  (ffi/read q :uint32 (ffi/field-offset abi/type-query :instance-size))
            _      (ffi/free q)
            g      (type-register parent type-name csize class-init isize 0 0)
            c      (assoc want :gtype g :parent parent)]
        (when (zero? g)
          (bad-declaration! type-name "GLib refused to register the type"))
        (swap! classes assoc g c)
        c))))

(defn- default-type-name
  "my.app/Todo -> MyAppTodo"
  [ns-sym sym]
  (str (str/join (map str/capitalize (str/split (str ns-sym) #"[.\-_]+"))) sym))

(defmacro defobject
  "Defines `name` as a GObject class whose instances keep their state in an
  atom (see the namespace doc). `opts`:

      :properties  {key type-or-map}, as in the namespace doc
      :type-name   the GType name, by default the namespace and `name` in
                   CamelCase (todo/Todo -> TodoTodo)"
  [name & [doc-or-opts opts]]
  (let [[doc opts] (if (string? doc-or-opts) [doc-or-opts opts] [nil doc-or-opts])
        tn         (or (:type-name opts) (default-type-name (ns-name *ns*) name))]
    `(def ~(vary-meta name assoc :doc (or doc (str "GObject class " tn ".")))
       (register! ~tn ~(dissoc (or opts {}) :type-name)))))

(defn gtype
  "The GType of class `c`, for functions that take one:
  (list-store/make (class/gtype Todo))."
  [c]
  (:gtype c))

(defn make
  "A new instance of class `c`, its properties set from `init` (a map, keys
  must be properties)."
  ([c] (make c nil))
  ([c init]
   (let [known (set (map :key (all-properties c)))]
     (doseq [k (keys init) :when (not (known k))]
       (let [guess (when (or (keyword? k) (string? k)) (tapi/did-you-mean known k))]
         (throw (ex-info (str (:type-name c) " has no property " (pr-str k)
                              (when guess (str "; did you mean " guess "?")))
                         {:type :tapi/unknown-property :object (:type-name c) :property k})))))
   (let [h (own/adopt (object-new (:gtype c) 0 0 0))]
     (when (seq init) (swap! (state h) merge init))
     h)))

(defn instance?
  "True if `x` is a handle of an instance of class `c` (or a subclass)."
  [c x]
  (and (obj/object? x)
       (not (zero? (type-is-a (obj/instance-gtype (obj/ptr x)) (:gtype c))))))
