(ns gi.property
  "GObject properties by name, on any handle:

      (prop/get w :title)                             ; => \"Hello\"
      (prop/set! w :title \"Hi\" :default-width 640)  ; => w, so it chains
      (prop/names w)                                  ; => [:accessible-role ... :width-request]
      (prop/spec-name pspec)                          ; a ParamSpec's name => :title

  Meant to be used through an alias, `[gi.property :as prop]`: `get` and
  `set!` shadow clojure.core's.

  Values convert as they do in generated functions: booleans, numbers,
  strings (nil for NULL), enums as keywords, flags as sets of keywords,
  objects as handles, string arrays (GStrv) as vectors of strings. A raw
  gpointer property is a raw pointer. Other boxed types, GVariant and
  ParamSpec values are not converted yet and throw
  `{:type :gi/unsupported-property-type}`.

  Enum and flags keywords come from GObject's own type data at run time (the
  value nicks), so any enum works whether or not its `<lib>.enums` namespace
  is loaded. The nicks are the GIR member names that the generated tables
  use, kebab-cased, so both give the same keywords.

  Errors are exceptions, not GLib warnings: an unknown name throws
  `{:type :gi/unknown-property}`, reading a write-only property
  `:gi/property-not-readable`, and writing a read-only or construct-only one
  `:gi/property-not-writable`. A value that does not convert keeps its own
  error (`:gi/unknown-enum`, say), or `:gi/bad-property-value` when it has
  none, with `:property` and `:object` added and both named in the message:
  \"Cannot set GtkBox:halign: No GtkAlign value :centre; did you mean
  :center? ...\"

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:refer-clojure :exclude [get set!])
  (:require [jolt.ffi :as ffi]
            [gi.core :as gi]
            [gi.object :as obj]
            [gi.ownership :as own]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private g-free "g_free" [:pointer] :void)
(ffi/defcfn ^:private find-property "g_object_class_find_property" [:pointer :string] :pointer)
(ffi/defcfn ^:private list-properties "g_object_class_list_properties" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private get-property "g_object_get_property" [:pointer :string :pointer] :void)
(ffi/defcfn ^:private set-property "g_object_set_property" [:pointer :string :pointer] :void)
(ffi/defcfn ^:private type-name-from-instance "g_type_name_from_instance" [:pointer] :string)
(ffi/defcfn ^:private pspec-get-name "g_param_spec_get_name" [:pointer] :string)

(ffi/defcfn ^:private type-fundamental "g_type_fundamental" [:size_t] :size_t)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-name "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private type-class-ref "g_type_class_ref" [:size_t] :pointer)
(ffi/defcfn ^:private strv-get-type "g_strv_get_type" [] :size_t)

(ffi/defcfn ^:private value-init "g_value_init" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private value-unset "g_value_unset" [:pointer] :void)

(ffi/defcfn ^:private get-boolean "g_value_get_boolean" [:pointer] :int)
(ffi/defcfn ^:private get-schar "g_value_get_schar" [:pointer] :int8)
(ffi/defcfn ^:private get-uchar "g_value_get_uchar" [:pointer] :uint8)
(ffi/defcfn ^:private get-int "g_value_get_int" [:pointer] :int)
(ffi/defcfn ^:private get-uint "g_value_get_uint" [:pointer] :uint)
(ffi/defcfn ^:private get-long "g_value_get_long" [:pointer] :long)
(ffi/defcfn ^:private get-ulong "g_value_get_ulong" [:pointer] :ulong)
(ffi/defcfn ^:private get-int64 "g_value_get_int64" [:pointer] :int64)
(ffi/defcfn ^:private get-uint64 "g_value_get_uint64" [:pointer] :uint64)
(ffi/defcfn ^:private get-float "g_value_get_float" [:pointer] :float)
(ffi/defcfn ^:private get-double "g_value_get_double" [:pointer] :double)
(ffi/defcfn ^:private get-enum "g_value_get_enum" [:pointer] :int)
(ffi/defcfn ^:private get-flags "g_value_get_flags" [:pointer] :uint)
(ffi/defcfn ^:private get-string "g_value_get_string" [:pointer] :pointer)
(ffi/defcfn ^:private get-pointer "g_value_get_pointer" [:pointer] :pointer)
(ffi/defcfn ^:private get-object "g_value_get_object" [:pointer] :pointer)
(ffi/defcfn ^:private get-boxed "g_value_get_boxed" [:pointer] :pointer)

(ffi/defcfn ^:private set-boolean "g_value_set_boolean" [:pointer :int] :void)
(ffi/defcfn ^:private set-schar "g_value_set_schar" [:pointer :int8] :void)
(ffi/defcfn ^:private set-uchar "g_value_set_uchar" [:pointer :uint8] :void)
(ffi/defcfn ^:private set-int "g_value_set_int" [:pointer :int] :void)
(ffi/defcfn ^:private set-uint "g_value_set_uint" [:pointer :uint] :void)
(ffi/defcfn ^:private set-long "g_value_set_long" [:pointer :long] :void)
(ffi/defcfn ^:private set-ulong "g_value_set_ulong" [:pointer :ulong] :void)
(ffi/defcfn ^:private set-int64 "g_value_set_int64" [:pointer :int64] :void)
(ffi/defcfn ^:private set-uint64 "g_value_set_uint64" [:pointer :uint64] :void)
(ffi/defcfn ^:private set-float "g_value_set_float" [:pointer :float] :void)
(ffi/defcfn ^:private set-double "g_value_set_double" [:pointer :double] :void)
(ffi/defcfn ^:private set-enum "g_value_set_enum" [:pointer :int] :void)
(ffi/defcfn ^:private set-flags "g_value_set_flags" [:pointer :uint] :void)
(ffi/defcfn ^:private set-string "g_value_set_string" [:pointer :pointer] :void)   ; copies
(ffi/defcfn ^:private set-pointer "g_value_set_pointer" [:pointer :pointer] :void)
(ffi/defcfn ^:private set-object "g_value_set_object" [:pointer :pointer] :void)   ; takes its own reference
(ffi/defcfn ^:private set-boxed "g_value_set_boxed" [:pointer :pointer] :void)     ; copies

;; ---------------------------------------------------------------------------
;; Types

;; Fundamental type ids are fixed by GLib's ABI: G_TYPE_MAKE_FUNDAMENTAL(n) = n << 2.
(def ^:private fundamental
  {20 :boolean, 12 :char, 16 :uchar, 24 :int, 28 :uint, 32 :long, 36 :ulong,
   40 :int64, 44 :uint64, 48 :enum, 52 :flags, 56 :float, 60 :double,
   64 :string, 68 :pointer, 72 :boxed, 76 :param, 80 :object, 84 :variant})

(def ^:private g-type-object 80)

(def ^:private strv-type (delay (strv-get-type)))

(defn- kind
  "How values of GType `t` are marshalled: a keyword from `fundamental`,
  :strv, or :object for anything that is a GObject (interfaces included)."
  [t]
  (cond
    (= t @strv-type)                            :strv
    (not (zero? (type-is-a t g-type-object)))   :object
    :else (clojure.core/get fundamental (type-fundamental t) :unknown)))

;; ---------------------------------------------------------------------------
;; Enum and flags tables, built from the type's class

(defonce ^:private tables (atom {}))   ; GType -> gi.core table

(defn- read-members
  "[[:nick value] ...] from a GEnumValue or GFlagsValue array. Both are
  { int value; const char *name; const char *nick; }, 24 bytes."
  [values n value-type]
  (vec (for [i (range n)
             :let [off (* 24 i)]]
         [(keyword (ffi/ptr->string (ffi/read values :pointer (+ off 16))))
          (ffi/read values value-type off)])))

(defn- build-table [t k]
  ;; The class is referenced once and never released: a registered enum
  ;; class lives as long as the type does.
  (let [cls (type-class-ref t)]
    (case k
      ;; GEnumClass  { GTypeClass; gint minimum; gint maximum; guint n_values; GEnumValue *values; }
      :enum  (gi/enum-table (type-name t)
                            (read-members (ffi/read cls :pointer 24) (ffi/read cls :uint32 16) :int32))
      ;; GFlagsClass { GTypeClass; guint mask; guint n_values; GFlagsValue *values; }
      :flags (gi/flags-table (type-name t)
                             (read-members (ffi/read cls :pointer 16) (ffi/read cls :uint32 12) :uint32)))))

(defn table
  "The gi.core table for enum or flags GType `t`, built once from the type's
  class. Public so tests can compare it with a generated table."
  [t]
  (or (clojure.core/get @tables t)
      (let [tbl (build-table t (kind t))]
        (swap! tables assoc t tbl)
        tbl)))

;; ---------------------------------------------------------------------------
;; GValue <-> Clojure

(def ^:private gvalue-size 24)   ; struct GValue { GType g_type; union { ... } data[2]; }

(defn- read-strv [p]
  (when-not (ffi/null? p)
    (loop [i 0 acc []]
      (let [s (ffi/read p :pointer (* 8 i))]
        (if (ffi/null? s) acc (recur (inc i) (conj acc (ffi/ptr->string s))))))))

(defn- with-strv
  "Calls (f p) with `xs` as a NULL-terminated char**, or NULL for nil."
  [xs f]
  (if (nil? xs)
    (f 0)
    (let [ss  (mapv #(ffi/string->ptr (str %)) xs)
          arr (ffi/alloc (* 8 (inc (count ss))))]
      (try
        (doseq [[i s] (map-indexed vector ss)] (ffi/write arr :pointer s (* 8 i)))
        (f arr)
        (finally
          (run! ffi/free ss)
          (ffi/free arr))))))

(defn- value->clj
  "Reads GValue `v` of type `t`, marshalled as `k`."
  [v t k]
  (case k
    :boolean (gi/gboolean->bool (get-boolean v))
    :char    (get-schar v)
    :uchar   (get-uchar v)
    :int     (get-int v)
    :uint    (get-uint v)
    :long    (get-long v)
    :ulong   (get-ulong v)
    :int64   (get-int64 v)
    :uint64  (get-uint64 v)
    :float   (get-float v)
    :double  (get-double v)
    :enum    (gi/enum-> (table t) (get-enum v))
    :flags   (gi/flags-> (table t) (get-flags v))
    :string  (let [p (get-string v)] (when-not (ffi/null? p) (ffi/ptr->string p)))
    :pointer (gi/ptr->obj (get-pointer v))
    :strv    (read-strv (get-boxed v))
    ;; the GValue holds a reference until it is unset; acquire takes our own
    :object  (own/acquire (get-object v))))

(defn- clj->value!
  "Stores `x` in GValue `v` of type `t`, marshalled as `k`."
  [v t k x]
  (case k
    :boolean (set-boolean v (gi/->gboolean x))
    :char    (set-schar v x)
    :uchar   (set-uchar v x)
    :int     (set-int v x)
    :uint    (set-uint v x)
    :long    (set-long v x)
    :ulong   (set-ulong v x)
    :int64   (set-int64 v x)
    :uint64  (set-uint64 v x)
    :float   (set-float v (double x))
    :double  (set-double v (double x))
    :enum    (set-enum v (gi/->enum (table t) x))
    :flags   (set-flags v (gi/->flags (table t) x))
    :string  (gi/call-with-cstring x #(set-string v %))
    :pointer (set-pointer v (gi/->ptr x))
    :strv    (with-strv x #(set-boxed v %))
    :object  (set-object v (gi/->ptr (obj/ptr x)))))

(defn- with-gvalue
  "Calls (f v) with a GValue initialised to type `t`, and unsets it after."
  [t f]
  (let [v (ffi/alloc gvalue-size)]
    (try
      (value-init v t)
      (try (f v) (finally (value-unset v)))
      (finally (ffi/free v)))))

;; ---------------------------------------------------------------------------
;; ParamSpecs

;; struct GParamSpec { GTypeInstance g_type_instance; const gchar *name;
;;                     GParamFlags flags; GType value_type; GType owner_type; ... }
;; Public, stable ABI, read at fixed offsets like GError in gi.core.
(defn- pspec-flags [ps] (ffi/read ps :uint32 16))
(defn- pspec-value-type [ps] (ffi/read ps :size_t 24))

(def ^:private readable 1)
(def ^:private writable 2)
(def ^:private construct-only 8)

(defn- flag? [ps bit] (not (zero? (bit-and (pspec-flags ps) bit))))

(defn spec-name
  "The name of a ParamSpec pointer as a keyword, such as the second argument
  of a `notify` handler: (fn [w pspec] (prop/spec-name pspec)) => :title."
  [pspec]
  (keyword (pspec-get-name pspec)))

(defn- object-class [p] (ffi/read p :pointer 0))   ; GTypeInstance.g_class

(defn- pspec
  "The ParamSpec of property `n` (a string) on object pointer `p`, or throws."
  [p n]
  (let [ps (find-property (object-class p) n)]
    (when (ffi/null? ps)
      (throw (ex-info (str "No property \"" n "\" on " (type-name-from-instance p))
                      {:type :gi/unknown-property :property n
                       :object (type-name-from-instance p)})))
    ps))

(defn- marshal-kind
  "The marshalling kind of a ParamSpec's value type, or throws when values of
  that type are not converted yet."
  [p n ps]
  (let [t (pspec-value-type ps)
        k (kind t)]
    (when (#{:boxed :param :variant :unknown} k)
      (throw (ex-info (str "Property \"" n "\" of " (type-name-from-instance p)
                           " has type " (type-name t) ", which is not converted yet")
                      {:type :gi/unsupported-property-type :property n
                       :value-type (type-name t)})))
    k))

(defn- pointer-of [x]
  (or (obj/ptr x)
      (throw (ex-info "Not a GObject handle or pointer: nil"
                      {:type :gi/not-an-object :value nil}))))

;; ---------------------------------------------------------------------------
;; API

(defn get
  "The value of property `name` (a keyword or string) of `obj`, a handle or a
  raw pointer."
  [obj name]
  (let [p  (pointer-of obj)
        n  (gi/->name name)
        ps (pspec p n)
        _  (when-not (flag? ps readable)
             (throw (ex-info (str "Property \"" n "\" of " (type-name-from-instance p)
                                  " is not readable")
                             {:type :gi/property-not-readable :property n
                              :object (type-name-from-instance p)})))
        k  (marshal-kind p n ps)
        t  (pspec-value-type ps)]
    (with-gvalue t (fn [v]
                     (get-property p n v)
                     (value->clj v t k)))))

(defn- set-one! [p name x]
  (let [n  (gi/->name name)
        ps (pspec p n)
        _  (when (or (not (flag? ps writable)) (flag? ps construct-only))
             (throw (ex-info (str "Property \"" n "\" of " (type-name-from-instance p)
                                  (if (flag? ps construct-only)
                                    " can only be set at construction"
                                    " is not writable"))
                             {:type :gi/property-not-writable :property n
                              :object (type-name-from-instance p)})))
        k  (marshal-kind p n ps)
        t  (pspec-value-type ps)]
    (with-gvalue t (fn [v]
                     (try
                       (clj->value! v t k x)
                       (catch Exception e
                         (let [o (type-name-from-instance p)]
                           (throw (ex-info (str "Cannot set " o ":" n ": " (ex-message e))
                                           (merge {:type :gi/bad-property-value :value x}
                                                  (ex-data e)
                                                  {:property n :object o})
                                           e)))))
                     (set-property p n v)))))

(defn set!
  "Sets property `name` (a keyword or string) of `obj` to `value`, and any
  further name/value pairs in order. Answers `obj`, so it chains:

      (-> w (prop/set! :title \"Hi\" :resizable false) (window/present!))"
  [obj name value & more]
  (when (odd? (count more))
    (let [k (last more)]
      (throw (ex-info (str "prop/set! takes name/value pairs, but " (pr-str k) " has no value")
                      {:type :gi/odd-arguments :property k}))))
  (let [p (pointer-of obj)]
    (doseq [[n x] (cons [name value] (partition 2 more))]
      (set-one! p n x)))
  obj)

(defn names
  "The names of the properties of `obj`, its class's and its interfaces', as
  a sorted vector of keywords."
  [obj]
  (let [p     (pointer-of obj)
        n-out (ffi/alloc :uint32)]
    (try
      (let [arr (list-properties (object-class p) n-out)
            n   (ffi/read n-out :uint32)]
        (try
          (vec (sort (for [i (range n)] (spec-name (ffi/read arr :pointer (* 8 i))))))
          (finally (g-free arr))))
      (finally (ffi/free n-out)))))
