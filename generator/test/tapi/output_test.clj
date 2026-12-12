(ns tapi.output-test
  (:require [clojure.test :refer [deftest is]]
            [tapi.output :as output]))

(deftest paths
  (is (= "generated/gtk/constraint_target.clj" (output/path {} "gtk.constraint-target")))
  (is (= "core/generated/glib/functions/main.clj"
         (output/path {"glib" "core/generated"} "glib.functions.main")))
  (is (= "generated/webkit/web_view.clj"
         (output/path {"glib" "core/generated"} "webkit.web-view"))))

(deftest folders-to-scan
  (is (= ["a" "b" "generated"] (output/all-folders (array-map "x" "a" "y" "b" "z" "a")))))
