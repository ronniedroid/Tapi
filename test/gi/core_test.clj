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
