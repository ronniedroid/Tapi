(ns gi.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [gi.core :as gi]))

(def orientation (gi/enum-table "GtkOrientation" [[:horizontal 0] [:vertical 1]]))
(def response (gi/enum-table "GtkResponseType" [[:none -1] [:reject -2] [:nope -1]]))
(def binding-flags (gi/flags-table "GBindingFlags"
                                   [[:default 0] [:bidirectional 1] [:sync-create 2]
                                    [:invert-boolean 4] [:both 3]]))

(deftest names
  (is (= "default-width" (gi/->name :default-width)))
  (is (= "label" (gi/->name "label")))
  (is (nil? (gi/->name nil)))
  (is (thrown? Exception (gi/->name 3))))

(deftest enums
  (is (= 1 (gi/->enum orientation :vertical)))
  (is (= 7 (gi/->enum orientation 7)) "integers pass through")
  (is (= :vertical (gi/enum-> orientation 1)))
  (is (= 9 (gi/enum-> orientation 9)) "unknown values come back as integers")
  (testing "negative values, and the first of two members with one value names it"
    (is (= -1 (gi/->enum response :nope)))
    (is (= :none (gi/enum-> response -1))))
  (testing "an unknown keyword says what was expected"
    (let [e (try (gi/->enum orientation :diagonal) nil (catch Exception e e))]
      (is (= {:type :gi/unknown-enum :enum "GtkOrientation" :value :diagonal
              :expected [:horizontal :vertical]}
             (ex-data e)))
      (is (re-find #":horizontal :vertical" (ex-message e)))
      (is (not (re-find #"did you mean" (ex-message e))) "nothing close, no guess")))
  (testing "a near miss suggests the member"
    (let [e (try (gi/->enum orientation :vertcal) nil (catch Exception e e))]
      (is (= :vertical (:did-you-mean (ex-data e))))
      (is (re-find #"did you mean :vertical\? Expected one of" (ex-message e)))))
  (testing "flags suggest too"
    (is (= :sync-create
           (:did-you-mean (ex-data (try (gi/->flags binding-flags #{:sync-crate}) nil
                                        (catch Exception e e))))))))

(deftest flags
  (is (= 2 (gi/->flags binding-flags #{:sync-create})))
  (is (= 3 (gi/->flags binding-flags [:bidirectional :sync-create])))
  (is (= 2 (gi/->flags binding-flags :sync-create)))
  (is (= 0 (gi/->flags binding-flags #{})))
  (is (= 0 (gi/->flags binding-flags nil)))
  (is (= 0 (gi/->flags binding-flags :default)))
  (is (= 3 (gi/->flags binding-flags :both)) "masks are accepted going in")
  (is (= 6 (gi/->flags binding-flags #{:sync-create 4})))
  (is (= #{} (gi/flags-> binding-flags 0)))
  (is (= #{:bidirectional :sync-create} (gi/flags-> binding-flags 3)) "masks never come out")
  (is (= #{:sync-create 64} (gi/flags-> binding-flags 66)) "unnamed bits stay, as one integer")
  (is (= 66 (gi/->flags binding-flags (gi/flags-> binding-flags 66))) "and round-trip"))

(defn- bad-arg [& args]
  (try (apply gi/bad-argument! args) nil (catch Exception e [(ex-message e) (ex-data e)])))

(deftest argument-errors
  (testing "a value of the wrong kind says what it got, and no range"
    (is (= ["gtk.box/make: spacing must be an integer (gint), got the string \"6\""
            {:type :gi/bad-argument :function 'gtk.box/make :param :spacing
             :expected "an integer (gint)" :value "6"}]
           (bad-arg "gtk.box/make" "spacing" :integer "gint" "6" -2147483648 2147483647))))
  (testing "an integer out of range names the bound it broke, with :min and :max"
    (is (= ["f: n must be at most 255 (guint8), got 256" {:min 0 :max 255}]
           (update (bad-arg "f" "n" :integer "guint8" 256 0 255) 1 select-keys [:min :max])))
    (is (= "f: n must be at least 0 (guint), got -1"
           (first (bad-arg "f" "n" :integer "guint" -1 0 4294967295)))))
  (testing "the other checks"
    (is (= "f: x must be a number (gdouble), got the keyword :a" (first (bad-arg "f" "x" :number "gdouble" :a))))
    (is (= "f: c must be a character (gchar), got 97" (first (bad-arg "f" "c" :char "gchar" 97))))
    (is (= "f: s must be a string, got nil" (first (bad-arg "f" "s" :string "utf8" nil))))
    (is (= "f: s must be a string or nil, got a collection, [1]" (first (bad-arg "f" "s" :string-or-nil "utf8" [1]))))
    (is (= "f: self must be a Gtk.Widget, got nil" (first (bad-arg "f" "self" :not-nil "Gtk.Widget" nil))))
    (is (= "f: argv must be a collection of strings, got the string \"-v\""
           (first (bad-arg "f" "argv" :strings "utf8[]" "-v"))))
    (is (= "f: argv must be a collection of strings or nil, got 5"
           (first (bad-arg "f" "argv" :strings-or-nil "utf8[]" 5))))))

(deftest string-arrays
  (testing "what counts as a string array"
    (is (gi/strings? ["a" "b"]))
    (is (gi/strings? '("a")))
    (is (gi/strings? []))
    (is (not (gi/strings? "ab")))
    (is (not (gi/strings? ["a" 1])))
    (is (not (gi/strings? {"a" "b"})))
    (is (not (gi/strings? nil))))
  (testing "a collection round-trips through a NULL-terminated char**"
    (is (= ["hello" "-v" "über"] (gi/call-with-strv ["hello" "-v" "über"] gi/read-strv)))
    (is (= [] (gi/call-with-strv [] gi/read-strv))))
  (testing "an array with a length reads that many strings"
    (is (= ["a" "b"] (gi/call-with-strv ["a" "b" "c"] #(gi/take-string-array % 2 :none))))
    (is (= [] (gi/call-with-strv [] #(gi/take-string-array % 0 :none))))
    (is (nil? (gi/take-string-array 0 3 :full))))
  (testing "nil is passed as NULL and NULL reads back as nil"
    (is (= 0 (gi/call-with-strv nil identity)))
    (is (nil? (gi/read-strv 0)))
    (is (nil? (gi/take-strv 0)))))
