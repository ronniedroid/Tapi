(ns tapi.abi-test
  "Checks every tapi.abi layout against the sizes and field offsets that
  libgirepository reports from GLib's typelibs (GLib-2.0, GObject-2.0).
  The typelib compiler computed those for this machine, independently of
  Jolt, so the two agreeing is evidence both are right."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.typelib :as tl]))

(defn- info [ns type-name]
  (or (tl/info ns type-name)
      (throw (ex-info (str ns "." type-name " not in the typelib") {}))))

(def ^:private struct-size tl/struct-size)
(def ^:private union-size tl/union-size)
(def ^:private gir-offsets tl/offsets)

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
