(ns tapi.abi-test
  "Checks every tapi.abi layout against the sizes and field offsets that
  libgirepository reports from GLib's typelibs (GLib-2.0, GObject-2.0).
  The typelib compiler computed those for this machine, independently of
  Jolt, so the two agreeing is evidence both are right."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]))

;; libgirepository is only needed here, so it is loaded here rather than
;; declared under :jolt/native.
(ffi/load-library "libgirepository-2.0.so.0")

(defn- symbol-of [sym]
  (or (ffi/find-symbol sym)
      (throw (ex-info (str "libgirepository-2.0 lacks " sym) {:symbol sym}))))

(defmacro ^:private c-fn
  "A function calling C symbol `sym` (pointer-fn wants literal types)."
  [sym args ret]
  `(let [p# (symbol-of ~sym) f# (ffi/pointer-fn ~args ~ret)]
     (fn [& xs#] (apply f# p# xs#))))

(def ^:private repository-new (c-fn "gi_repository_new" [] :pointer))
(def ^:private repository-require (c-fn "gi_repository_require" [:pointer :string :string :int :pointer] :pointer))
(def ^:private find-by-name (c-fn "gi_repository_find_by_name" [:pointer :string :string] :pointer))
(def ^:private struct-size (c-fn "gi_struct_info_get_size" [:pointer] :size_t))
(def ^:private struct-n-fields (c-fn "gi_struct_info_get_n_fields" [:pointer] :uint))
(def ^:private struct-field (c-fn "gi_struct_info_get_field" [:pointer :uint] :pointer))
(def ^:private object-n-fields (c-fn "gi_object_info_get_n_fields" [:pointer] :uint))
(def ^:private object-field (c-fn "gi_object_info_get_field" [:pointer :uint] :pointer))
(def ^:private union-size (c-fn "gi_union_info_get_size" [:pointer] :size_t))
(def ^:private field-offset (c-fn "gi_field_info_get_offset" [:pointer] :size_t))
(def ^:private info-name (c-fn "gi_base_info_get_name" [:pointer] :string))

(def ^:private repo
  (delay (let [r (repository-new)]
           (doseq [[n v] [["GLib" "2.0"] ["GObject" "2.0"]]]
             (when (ffi/null? (repository-require r n v 0 0))
               (throw (ex-info (str "typelib " n "-" v " not found") {}))))
           r)))

(defn- info [ns type-name]
  (let [i (find-by-name @repo ns type-name)]
    (when (ffi/null? i) (throw (ex-info (str ns "." type-name " not in the typelib") {})))
    i))

(defn- gir-offsets
  "{c-field-name offset} of a record (`:struct`) or class (`:object`)."
  [kind i]
  (let [[n get] (case kind
                  :struct [struct-n-fields struct-field]
                  :object [object-n-fields object-field])]
    (into {} (for [k (range (n i)) :let [f (get i k)]]
               [(info-name f) (field-offset f)]))))

(defn- c-name
  "GParamSpec's private fields carry a leading underscore in C."
  [k]
  (let [s (str/replace (name k) "-" "_")]
    (if (#{"nick" "blurb"} s) (str "_" s) s)))

(defn- fields [layout]
  (map first (second (:descriptor layout))))

(defn- check-offsets
  "Every field of `layout` the typelib knows sits where the typelib says, and
  the ones in `required` are among them."
  [layout gir required]
  (doseq [k (fields layout)
          :let [c (c-name k)]
          :when (contains? gir c)]
    (is (= (gir c) (ffi/field-offset layout k)) (str c " offset")))
  (doseq [k required]
    (is (contains? gir (c-name k)) (str (c-name k) " is in the typelib"))))

(def ^:private records
  "[namespace type layout fields-the-runtime-reads]"
  [["GObject" "TypeInstance" abi/type-instance [:g-class]]
   ["GObject" "TypeClass"    abi/type-class    [:g-type]]
   ["GObject" "Value"        abi/value         [:g-type :data]]
   ["GLib"    "Error"        abi/error         [:domain :code :message]]
   ["GObject" "EnumValue"    abi/enum-value    [:value :value-name :value-nick]]
   ["GObject" "FlagsValue"   abi/flags-value   [:value :value-name :value-nick]]
   ["GObject" "EnumClass"    abi/enum-class    [:g-type-class :n-values :values]]
   ["GObject" "FlagsClass"   abi/flags-class   [:g-type-class :n-values :values]]
   ["GObject" "TypeQuery"    abi/type-query    [:type :class-size :instance-size]]
   ["GObject" "ObjectClass"  abi/object-class  [:g-type-class :set-property :get-property
                                                :finalize :pdummy]]])

(deftest records-match-the-typelib
  (doseq [[ns tn layout required] records]
    (testing (str ns "." tn)
      (let [i (info ns tn)]
        (is (= (struct-size i) (ffi/sizeof layout)) "size")
        (check-offsets layout (gir-offsets :struct i) required)))))

(deftest value-data-union-matches-the-typelib
  ;; GValue's data is an array of two unions; GObject names the union
  ;; _Value__data__union
  (let [stride (- (ffi/field-offset abi/value [:data 1]) (ffi/field-offset abi/value [:data 0]))]
    (is (= (union-size (info "GObject" "_Value__data__union")) stride))))

(def ^:private param-specs
  [["ParamSpec" abi/param-spec [:g-type-instance :name :flags :value-type]]
   ["ParamSpecChar"   abi/param-spec-char   [:minimum :maximum]]
   ["ParamSpecUChar"  abi/param-spec-uchar  [:minimum :maximum]]
   ["ParamSpecInt"    abi/param-spec-int    [:minimum :maximum]]
   ["ParamSpecUInt"   abi/param-spec-uint   [:minimum :maximum]]
   ["ParamSpecLong"   abi/param-spec-long   [:minimum :maximum]]
   ["ParamSpecULong"  abi/param-spec-ulong  [:minimum :maximum]]
   ["ParamSpecInt64"  abi/param-spec-int64  [:minimum :maximum]]
   ["ParamSpecUInt64" abi/param-spec-uint64 [:minimum :maximum]]
   ["ParamSpecFloat"  abi/param-spec-float  [:minimum :maximum]]
   ["ParamSpecDouble" abi/param-spec-double [:minimum :maximum]]])

(deftest param-specs-match-the-typelib
  (doseq [[tn layout required] param-specs]
    (testing (str "GObject." tn)
      (check-offsets layout (gir-offsets :object (info "GObject" tn)) required)))
  (testing "a subclass's own fields start right after the GParamSpec"
    ;; the typelib gives classes no size, so GParamSpec's comes from here
    (is (= (ffi/sizeof abi/param-spec)
           (get (gir-offsets :object (info "GObject" "ParamSpecInt")) "minimum")))))

(deftest every-numeric-param-spec-has-a-layout
  (is (= #{"GParamChar" "GParamUChar" "GParamInt" "GParamUInt" "GParamLong" "GParamULong"
           "GParamInt64" "GParamUInt64" "GParamFloat" "GParamDouble"}
         (set (keys abi/numeric-param-specs))
         (set (keys abi/param-spec-ranges)))))

(deftest hot-path-offsets-come-from-the-layouts
  ;; the offsets are read with a type beside them; check each type too
  (let [types (fn [layout] (into {} (second (:descriptor layout))))]
    (is (= :pointer (get-in (types abi/type-instance) [:g-class])))
    (is (= :size_t (get-in (types abi/type-class) [:g-type])))
    (is (= :uint32 (:flags (types abi/param-spec))))
    (is (= :size_t (:value-type (types abi/param-spec)))))
  (doseq [[n [layout t]] abi/numeric-param-specs
          :let [[t' lo hi] (abi/param-spec-ranges n)]]
    (is (= t t' (:minimum (into {} (second (:descriptor layout))))) n)
    (is (= [lo hi] [(ffi/field-offset layout :minimum) (ffi/field-offset layout :maximum)]) n)))

(deftest pointer-size-matches-the-platform
  (is (= (ffi/sizeof :pointer) abi/pointer-size)))
