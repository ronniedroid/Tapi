(ns tapi.boxed
  "The handle for a C struct or union value: a boxed one, registered with
  GLib's type system (GdkRGBA, PangoFontDescription, GBytes, ...) that GLib
  knows how to copy and free, or a plain one (PangoRectangle) that it does
  not.

  A GIBoxed owns its memory and releases it when the handle is garbage
  collected. How a handle is obtained depends on where the value is:

      transfer=full   `adopt`   C's pointer is ours already: g_boxed_free
      transfer=none   `copy`    C's pointer is borrowed: take a g_boxed_copy
      C writes it     `alloc`   memory of our own, for a struct C returns by
                                value or fills in (a caller-allocated out
                                parameter); released with the handle

  A boxed value's g_boxed_free runs on the main thread (through
  tapi.ownership's dispatcher, like GObject releases). Unlike GObjects,
  struct values have no identity to preserve: two handles for equal values
  are two copies, and each is released on its own.

  Fields. Generated code describes each struct type it uses with a layout
  (see tapi.layout) through `record-type`, which also registers a boxed type
  by its GType. A handle of a described type reads its fields as a map does,
  `(:red c)`, and `fields` gives them all. `from-map` builds a value from a
  map of the writable ones, and generated functions take such a map wherever
  C wants a struct (`call-with`). A field names its kind:

      :number   an integer or floating-point C type
      :boolean  a gboolean
      :enum :flags   a keyword or a set of keywords, through the table
      :string   a char*, read only: whoever set it owns it
      :struct   a struct held by value, read as a map of its fields
      :array    a fixed-size array of numbers, read as a vector
      :bits     a C bitfield, a number (or a boolean when GIR says gboolean)

  A handle is passed back to C as is: `prop/set!` and generated functions
  take one wherever the C side wants a pointer to that struct, and a raw
  pointer works too (always borrowed: nothing frees it).

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:require [jolt.ffi :as ffi]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]))

(ffi/defcfn ^:private g-boxed-copy "g_boxed_copy" [:size_t :pointer] :pointer)
(ffi/defcfn ^:private g-boxed-free "g_boxed_free" [:size_t :pointer] :void)
(ffi/defcfn ^:private g-type-name "g_type_name" [:size_t] :string)

;; ---------------------------------------------------------------------------
;; Struct types

(defonce ^:private by-gtype (atom {}))

(defn- resolve-field
  "A field spec of `record-type` with its byte offset (and its nested fields',
  for a :struct) resolved from `layout`."
  [layout spec]
  (if (= :struct (:kind spec))
    (assoc spec :fields (into {} (for [[k f] (:fields spec)] [k (resolve-field layout f)])))
    (assoc spec :offset (ffi/field-offset layout (:path spec)))))

(defn record-type
  "Describes a struct or union type for handles: its name (\"GdkRGBA\"),
  GType (0 for a plain struct), compiled layout, and a map of field key ->
  spec {:kind k :ffi t :path p :writable? w}, plus :table for an enum or
  flags field, :n for an array, :shift and :width for a bitfield (whose
  :path is its unit), :fields for a nested struct. A boxed type is
  registered by its GType, so handles that come from elsewhere (a signal
  argument) read their fields too."
  [type-name gtype layout fields]
  (let [t {:name   type-name
           :gtype  gtype
           :layout layout
           :size   (ffi/layout-size layout)
           :fields (into {} (for [[k f] fields] [k (resolve-field layout f)]))}]
    (when (pos? gtype) (swap! by-gtype assoc gtype t))
    t))

(defn- type-of [x]
  (if (map? x) x {:gtype x}))

;; ---------------------------------------------------------------------------
;; Reading and writing fields

(defn- bits-mask [w] (dec (bit-shift-left 1 w)))

(defn- read-spec [p spec]
  (let [off (:offset spec)]
    (case (:kind spec)
      :number  (ffi/read p (:ffi spec) off)
      :boolean (not (zero? (ffi/read p (:ffi spec) off)))
      :enum    (tapi/enum-> (:table spec) (ffi/read p (:ffi spec) off))
      :flags   (tapi/flags-> (:table spec) (ffi/read p (:ffi spec) off))
      :string  (let [s (ffi/read p :pointer off)] (when-not (ffi/null? s) (ffi/ptr->string s)))
      :array   (let [w (ffi/sizeof (:ffi spec))]
                 (mapv #(ffi/read p (:ffi spec) (+ off (* w %))) (range (:n spec))))
      :bits    (let [v (bit-and (unsigned-bit-shift-right (ffi/read p (:ffi spec) off) (:shift spec))
                                (bits-mask (:width spec)))]
                 (if (:boolean? spec) (not (zero? v)) v))
      :struct  (into {} (for [[k f] (:fields spec)] [k (read-spec p f)])))))

(defn- bad-value! [t k spec v expected]
  (throw (ex-info (str "Cannot set " (:name t) " field " k ": expected " expected ", got " (pr-str v))
                  {:type :tapi/bad-field-value :struct (:name t) :field k
                   :kind (:kind spec) :value v})))

(declare write-fields!)

(defn- write-spec! [t p k spec v]
  (let [off (:offset spec)
        int-type? (not (#{:float :double} (:ffi spec)))
        number    (fn [v]
                    (cond
                      (and int-type? (integer? v)) v
                      (and (not int-type?) (number? v)) (double v)
                      :else (bad-value! t k spec v (if int-type? "an integer" "a number"))))]
    (case (:kind spec)
      :number  (ffi/write p (:ffi spec) (number v) off)
      :boolean (ffi/write p (:ffi spec) (if v 1 0) off)
      :enum    (ffi/write p (:ffi spec) (tapi/->enum (:table spec) v) off)
      :flags   (ffi/write p (:ffi spec) (tapi/->flags (:table spec) v) off)
      :array   (let [w (ffi/sizeof (:ffi spec))]
                 (when-not (and (sequential? v) (= (:n spec) (count v)))
                   (bad-value! t k spec v (str (:n spec) " numbers")))
                 (doseq [[i x] (map-indexed vector v)]
                   (ffi/write p (:ffi spec) (number x) (+ off (* w i)))))
      :bits    (let [n    (if (:boolean? spec) (if v 1 0) (number v))
                     mask (bits-mask (:width spec))]
                 (when-not (<= 0 n mask)
                   (bad-value! t k spec v (str "an integer from 0 to " mask)))
                 (let [unit (ffi/read p (:ffi spec) off)
                       s    (:shift spec)]
                   (ffi/write p (:ffi spec)
                              (bit-or (bit-and unit (bit-not (bit-shift-left mask s)))
                                      (bit-shift-left n s))
                              off)))
      :struct  (if (map? v)
                 (write-fields! (assoc t :name (str (:name t) "." (name k))) p (:fields spec) v)
                 (bad-value! t k spec v "a map")))))

(defn- unknown-field [t k fields what]
  (let [expected (vec (sort (keys fields)))
        guess    (tapi/did-you-mean expected k)]
    (ex-info (str (:name t) " has no " what " field " (pr-str k) "; "
                  (if guess (str "did you mean " guess "? Expected") "expected")
                  " one of " (pr-str (seq expected)))
             (cond-> {:type :tapi/unknown-field :struct (:name t) :field k :expected expected}
               guess (assoc :did-you-mean guess)))))

(defn- write-fields! [t p fields m]
  (let [writable (into {} (filter (comp :writable? val)) fields)]
    (doseq [[k v] m]
      (if-let [spec (writable k)]
        (write-spec! t p k spec v)
        (throw (unknown-field t k writable "writable"))))))

;; ---------------------------------------------------------------------------
;; The handle

(declare info)

(deftype GIBoxed [ptr gtype arena t]
  clojure.lang.ILookup
  (valAt [this k]
    (let [ty (info this)]
      (if-let [spec (get-in ty [:fields k])]
        (read-spec ptr spec)
        (throw (unknown-field ty k (:fields ty) "readable")))))
  (valAt [this k not-found]
    (if-let [spec (get-in (info this) [:fields k])]
      (read-spec ptr spec)
      not-found))
  Object
  (toString [this]
    (str "#GIBoxed[" (or (:name t) (g-type-name gtype)) " 0x" (Long/toHexString ptr) "]")))

(defonce ^:private live (atom 0))

(defn live-count
  "How many handles hold a value that is not released yet. For leak checks:
  it falls back once collected handles are released."
  []
  @live)

(defn boxed?
  "True for a GIBoxed handle (not a raw pointer)."
  [x]
  (instance? GIBoxed x))

(defn- info
  "The struct type of handle `b`, as record-type described it: the one it
  was made with, or the one registered for its GType. Answers a map with no
  fields when no loaded namespace described it."
  [b]
  (or (.-t b)
      (get @by-gtype (.-gtype b))
      {:name (g-type-name (.-gtype b)) :fields {}}))

(defn ptr
  "The raw pointer behind a boxed handle. Accepts a GIBoxed, a raw pointer (an
  integer) or nil, and answers nil for nil."
  [x]
  (cond
    (nil? x)     nil
    (boxed? x)   (.-ptr x)
    (integer? x) x
    :else (throw (ex-info (str "Not a boxed handle or pointer: " (pr-str x))
                          {:type :tapi/not-a-boxed :value x}))))

(defn gtype
  "The GType of a boxed handle (0 for a plain struct)."
  [b]
  (.-gtype b))

(defn type-name
  "The name of a boxed handle's type, such as \"GdkRGBA\"."
  [b]
  (:name (info b)))

(defn fields
  "The readable fields of handle `b` as a map, for a type a loaded namespace
  describes."
  [b]
  (let [p (.-ptr b)]
    (into {} (for [[k spec] (:fields (info b))] [k (read-spec p spec)]))))

(defn adopt
  "A handle that owns `p`, a value of boxed GType `t` (or of a type from
  `record-type`) returned with transfer=full. NULL answers nil."
  [t p]
  (when-not (ffi/null? p)
    (let [ty    (type-of t)
          g     (:gtype ty)
          arena (ffi/auto-arena)]
      (swap! live inc)
      ;; The cleanup captures the pointer and type, never the handle.
      (ffi/reinterpret arena p 8 (fn [q] (own/dispatch! (fn [] (g-boxed-free g q) (swap! live dec)))))
      (->GIBoxed p g arena (when (:layout ty) ty)))))

(defn copy
  "A handle that owns a copy of `p`, a borrowed value of boxed GType `t` (or
  of a type from `record-type`) (transfer=none). NULL answers nil."
  [t p]
  (when-not (ffi/null? p)
    (adopt t (g-boxed-copy (:gtype (type-of t)) p))))

(defn alloc
  "A handle for a zeroed value of struct type `t` (from `record-type`), in
  memory of its own that is released with the handle: for C to fill in."
  [t]
  (let [arena (ffi/auto-arena)
        p     (ffi/alloc arena (:layout t))]
    (swap! live inc)
    ;; the arena frees the memory; this only counts it
    (ffi/reinterpret arena p 8 (fn [_] (swap! live dec)))
    (->GIBoxed p (:gtype t) arena t)))

(defn from-map
  "A handle for a value of struct type `t` (from `record-type`) with the
  writable fields in `m` set, the others zero."
  [t m]
  (let [b (alloc t)]
    (write-fields! t (.-ptr b) (:fields t) m)
    b))

(defn returning
  "Calls (f p) with the pointer of a new handle of struct type `t` for C to
  write a value into (a struct returned by value), and answers the handle."
  [t f]
  (let [b (alloc t)]
    (f (.-ptr b))
    b))

(defn call-with
  "Calls (f p) with a pointer to the value of `x` for C to borrow: a handle,
  a raw pointer, nil, or a map of fields, written into memory of type `t`
  (from `record-type`) that lasts the call."
  [t x f]
  (if (map? x)
    (with-open [arena (ffi/confined-arena)]
      (let [p (ffi/alloc arena (:layout t))]
        (write-fields! t p (:fields t) x)
        (f p)))
    ;; nothing else uses `x` after its pointer is read: a handle collected
    ;; during the call could be freed by a drain the call triggers
    (obj/keep-alive (f (ptr x)) x)))

(defn dup
  "A copy of `x`'s value for C to consume (a transfer=full argument): a
  handle, a raw pointer, or a map of fields, of boxed GType `t` (or of a
  type from `record-type`). nil answers NULL."
  [t x]
  (let [ty (type-of t)]
    (cond
      (nil? x) 0
      (map? x) (call-with ty x #(g-boxed-copy (:gtype ty) %))
      :else    (g-boxed-copy (:gtype ty) (ptr x)))))
