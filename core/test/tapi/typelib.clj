(ns tapi.typelib
  "Sizes and field offsets from libgirepository-2.0, read from the installed
  typelibs, for tests that check layouts. The typelib compiler computed them
  for this machine, independently of Jolt.

  libgirepository is only needed by tests, so it is loaded here rather than
  declared under :jolt/native."
  (:require [jolt.ffi :as ffi]))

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
(def struct-size (c-fn "gi_struct_info_get_size" [:pointer] :size_t))
(def ^:private struct-n-fields (c-fn "gi_struct_info_get_n_fields" [:pointer] :uint))
(def ^:private struct-field (c-fn "gi_struct_info_get_field" [:pointer :uint] :pointer))
(def ^:private object-n-fields (c-fn "gi_object_info_get_n_fields" [:pointer] :uint))
(def ^:private object-field (c-fn "gi_object_info_get_field" [:pointer :uint] :pointer))
(def union-size (c-fn "gi_union_info_get_size" [:pointer] :size_t))
(def ^:private union-n-fields (c-fn "gi_union_info_get_n_fields" [:pointer] :uint))
(def ^:private union-field (c-fn "gi_union_info_get_field" [:pointer :uint] :pointer))
(def ^:private field-offset (c-fn "gi_field_info_get_offset" [:pointer] :size_t))
(def ^:private info-name (c-fn "gi_base_info_get_name" [:pointer] :string))

(def ^:private repo (delay (repository-new)))
(def ^:private required (atom #{}))

(defn info
  "The typelib's info for `ns`.`type-name`, loading typelib `ns`-`version`
  (default: GLib and GObject 2.0) on first use."
  ([ns type-name] (info ns "2.0" type-name))
  ([ns version type-name]
   (when-not (@required [ns version])
     (when (ffi/null? (repository-require @repo ns version 0 0))
       (throw (ex-info (str "typelib " ns "-" version " not found") {})))
     (swap! required conj [ns version]))
   (let [i (find-by-name @repo ns type-name)]
     (when-not (ffi/null? i) i))))

(defn offsets
  "{c-field-name offset} of a struct (`:struct`), union (`:union`) or class
  (`:object`) info."
  [kind i]
  (let [[n get] (case kind
                  :struct [struct-n-fields struct-field]
                  :union  [union-n-fields union-field]
                  :object [object-n-fields object-field])]
    (into {} (for [k (range (n i)) :let [f (get i k)]]
               [(info-name f) (field-offset f)]))))
