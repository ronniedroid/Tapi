(ns tapi.layout
  "C layouts of GIR records, unions and class instance structs, as Jolt
  layout descriptors.

  GIR lists a struct's fields with their types but no offsets: the C
  compiler decides those. A Jolt layout makes the same decisions for the
  machine it runs on, so turning the field list into a descriptor such as

      [:struct [[:red :float] [:green :float] [:blue :float] [:alpha :float]]]

  is enough. generator/test/tapi/layout_test.clj checks the result against the sizes
  and offsets libgirepository's typelibs record, for every record and union
  of the namespaces Tapi binds.

  `describe` answers {:descriptor d :fields [...]} for a type with a layout,
  or {:unsupported reason}. :fields lists the top-level fields a Clojure
  program may see, in C order:

      {:key :red :name \"red\" :readable? true :writable? true
       :ffi :float :type T}                 ; T is the GIR type, for marshalling

  Private fields and fields without a type stay in the descriptor (they give
  the struct its size) but not in :fields.

  This namespace runs at generation time. Generated code holds the
  descriptors as literals, since ffi/layout takes literals only."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.names :as names]
            [tapi.types :as types]))

(declare describe-fields named-or-array)

(defn field-key
  "The keyword for a C field name: `red`, `parent_instance` ->
  :parent-instance. An anonymous member gets :anonymous-N."
  [field-name i]
  (if field-name
    (keyword (names/snake->kebab field-name))
    (keyword (str "anonymous-" i))))

(def ^:private no-layout
  "Types whose C layout cannot be computed from GIR, and why. Checked
  against the C compiler by generator/dev/layout_check.clj."
  {"Graphene.Simd4F"   "a SIMD vector, 16-byte aligned (a Jolt layout aligns to its fields)"
   "Graphene.Simd4X4F" "SIMD vectors, 16-byte aligned (a Jolt layout aligns to its fields)"
   ;; deprecated; the real structs hold pthread types GIR does not describe
   "GLib.StaticMutex"    "GIR does not describe its C layout"
   "GLib.StaticRecMutex" "GIR does not describe its C layout"
   "GLib.StaticRWLock"   "GIR does not describe its C layout"})

(defn- unsupported? [x] (and (map? x) (contains? x :unsupported)))

(defn- pointer-c-type?
  "A field held as a pointer: its C type ends in `*`, or is gpointer."
  [t]
  (let [c (:c-type t)]
    (and c (or (str/ends-with? c "*")
               (#{"gpointer" "gconstpointer"} c)))))

(defn- named-element
  "The descriptor element for a field of named GIR type `t`, declared in
  namespace `ns`: a scalar keyword, a nested descriptor, or {:unsupported}."
  [reg ns t seen]
  (let [n (:name t)]
    (cond
      (pointer-c-type? t)                     :pointer
      (#{"utf8" "filename"} n)                :pointer
      (#{"gpointer" "gconstpointer"} n)       :pointer
      (= "gboolean" n)                        :int
      (contains? types/basic-ffi n)           (types/basic-ffi n)
      (contains? #{"GLib.List" "GLib.SList" "GLib.HashTable" "GLib.PtrArray"
                   "GLib.Array" "GLib.ByteArray"} n)
      :pointer

      :else
      (let [qn    (types/qualify ns n)
            entry (get reg qn)]
        (case (:kind entry)
          nil         {:unsupported (str "unknown type " qn)}
          :enum       :int
          ;; C stores flags in an enum, so an int; read unsigned
          :bitfield   :uint
          (:callback :interface) :pointer
          :alias      (let [a (:type entry)]
                        (if (seen qn)
                          {:unsupported (str "alias loop at " qn)}
                          (named-element reg (:ns entry) (assoc a :c-type (or (:c-type t) (:c-type a)))
                                         (conj seen qn))))
          ;; a struct, union or instance struct held by value
          (:record :union :class)
          (cond
            (no-layout qn) {:unsupported (str qn ": " (no-layout qn))}
            (seen qn)      {:unsupported (str "contains itself: " qn)}
            :else
            (let [d (describe-fields reg (:ns entry) (:kind entry) (:fields entry) (conj seen qn))]
              (cond
                (unsupported? d) {:unsupported (str qn ": " (:unsupported d))}
                (empty? (:fields entry)) {:unsupported (str "opaque: " qn)}
                :else (:descriptor d)))))))))

(defn- element
  "The descriptor element of one field."
  [reg ns field seen]
  (let [t (:type field)]
    (cond
      (:callback? field)   :pointer
      (:nested field)      (let [{k :kind fs :fields} (:nested field)
                                 d (describe-fields reg ns k fs seen)]
                             (if (unsupported? d) d (:descriptor d)))
      (nil? t)             {:unsupported (str "field without a type: " (:name field))}
      (:array? t)
      (cond
        (:fixed-size t)
        (let [e (named-or-array reg ns (:elem t) seen)]
          (if (unsupported? e) e [:array e (:fixed-size t)]))
        :else :pointer)
      :else (named-element reg ns t seen))))

(defn- named-or-array [reg ns t seen]
  (cond
    (nil? t)          {:unsupported "array without an element type"}
    (:array? t)       (element reg ns {:type t} seen)
    :else             (named-element reg ns t seen)))

(defn- visible
  "The entry in :fields for field `f`, held at descriptor key `k`."
  [f k e]
  {:key       k
   :name      (:name f)
   :readable? (:readable? f)
   :writable? (:writable? f)
   :element   e
   :type      (:type f)})

(defn- shown? [f]
  (and (:type f) (not (:private? f)) (not (:nested f))))

(defn- bit-units
  "Packs a run of consecutive C bitfields into whole units of their declared
  type, as the System V ABI does for a run that starts a unit: in order,
  low bits first, a new unit when the next field does not fit. Answers
  {:members [[unit-key element] ...] :fields [...]}, or {:unsupported}.
  Jolt layouts have no bit-level members; the layout test checks every
  struct this packs against the typelib."
  [reg ns run seen]
  (loop [[f & more] run, units [], fields []]
    (if (nil? f)
      {:members (mapv (juxt :key :element) units) :fields fields}
      (let [e     (named-element reg ns (:type f) seen)
            width (:bits f)]
        (if (or (not (keyword? e)) (= :pointer e))
          {:unsupported (str "bitfield of type " (pr-str e) ": " (:name f))}
          (let [unit-bits (* 8 (ffi/sizeof e))
                u         (peek units)
                fits?     (and u (= e (:element u)) (pos? width)
                               (<= (+ (:used u) width) unit-bits))
                units     (cond
                            (zero? width) units
                            fits?         units
                            :else (conj units {:key (keyword (str "bits-" (names/snake->kebab (:name f))))
                                               :element e :used 0}))
                u         (peek units)
                shift     (:used u)
                units     (if (zero? width) units (conj (pop units) (update u :used + width)))]
            (recur more units
                   (cond-> fields
                     (and (pos? width) (shown? f))
                     (conj (assoc (visible f (:key u) e)
                                  :key (field-key (:name f) 0)
                                  :bits {:unit (:key u) :shift shift :width width}))))))))))

(defn- describe-fields
  "{:descriptor [kind [[key element] ...]] :fields [...]} for a list of GIR
  fields, or {:unsupported reason}."
  [reg ns kind fields seen]
  (if (empty? fields)
    {:unsupported "no fields (opaque)"}
    (loop [fields fields, i 0, members [], shown []]
      (let [[f & more] fields]
        (cond
          (nil? f)
          {:descriptor [(if (= :union kind) :union :struct) members]
           :fields shown}

          (:bits f)
          (if (= :union kind)
            {:unsupported (str "bitfield in a union: " (:name f))}
            (let [[run rest-fields] (split-with :bits fields)
                  b (bit-units reg ns run seen)]
              (if (unsupported? b)
                b
                (recur rest-fields (+ i (count run))
                       (into members (:members b))
                       (into shown (:fields b))))))

          :else
          (let [e (element reg ns f seen)]
            (if (unsupported? e)
              e
              (let [k (field-key (:name f) i)]
                (recur more (inc i)
                       (conj members [k e])
                       (cond-> shown (shown? f) (conj (visible f k e))))))))))))

(defn describe
  "The layout of GIR type `qn` (\"Gdk.RGBA\"), a record, union or class:
  {:descriptor d :fields [...]} or {:unsupported reason}."
  [reg qn]
  (let [entry (get reg qn)]
    (cond
      (no-layout qn) {:unsupported (no-layout qn)}
      (#{:record :union :class} (:kind entry))
      (describe-fields reg (:ns entry) (:kind entry) (:fields entry) #{qn})
      :else {:unsupported (str "not a record, union or class: " qn)})))
