(ns tapi.holds-test
  (:require [clojure.test :refer [deftest is testing]]
            [tapi.holds :as holds]))

(deftest table-shape
  (testing "each entry names one parameter, as GIR spells it"
    (is (every? (fn [[c p]] (and (string? c) (string? p) (re-matches #"[a-z_]+" p)))
                holds/params)))
  (testing "a callable is either held or not-holding, never both"
    (is (empty? (filter holds/not-holding (keys holds/params)))))
  (testing "kinds are qualified GIR type names"
    (is (every? #(re-matches #"[A-Z][A-Za-z]*\.[A-Z][A-Za-z]*" %) holds/kinds))))
