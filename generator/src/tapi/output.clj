(ns tapi.output
  "Where generated namespaces are written. A project that keeps them in more
  than one folder says so in its deps.edn, by the first segment of the
  namespace:

      :tapi/generated {\"glib\" \"core/generated\", \"gtk\" \"gtk/generated\"}

  Anything it does not list goes under generated/. Paths are relative to
  the current directory, as that deps.edn is."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def default-folder "generated")

(defn folders
  "The :tapi/generated map of the deps.edn in the current directory, or {}."
  []
  (if (.exists (io/file "deps.edn"))
    (:tapi/generated (edn/read-string (slurp "deps.edn")) {})
    {}))

(defn all-folders
  "Every folder that can hold generated namespaces, given a `folders` map."
  [folders]
  (distinct (concat (vals folders) [default-folder])))

(defn path
  "The file of `clj-ns`: gtk.constraint-target -> <folder>/gtk/constraint_target.clj."
  [folders clj-ns]
  (str (get folders (first (str/split clj-ns #"\.")) default-folder)
       "/"
       (-> clj-ns
           (str/replace "-" "_")
           (str/replace "." "/"))
       ".clj"))
