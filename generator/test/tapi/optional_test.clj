(ns tapi.optional-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.edn :as edn]
            [tapi.optional :as optional]))

(deftest table-shape
  (testing "every entry: a GIR parameter name, a default that reads as Clojure, a description or nil"
    (doseq [[c-name entries] optional/params
            [p v what :as e] entries]
      (is (and (string? c-name) (re-matches #"[a-z][a-z0-9_]*" c-name)) c-name)
      (is (= 3 (count e)) [c-name e])
      (is (re-matches #"[a-z][a-z0-9_]*" p) [c-name p])
      (is (string? v) [c-name e])
      (is (or (nil? what) (string? what)) [c-name e])
      (is (not= ::unreadable (try (edn/read-string v) (catch Exception _ ::unreadable)))
          (str c-name ": " v " is not Clojure source")))))

(deftest one-default-each
  (testing "no parameter is listed twice, in one group or across them"
    (doseq [[c-name entries] optional/params]
      (is (apply distinct? (map first entries)) [c-name entries])))
  (testing "by-hand lists only what the rules do not give"
    (doseq [c-name (keys optional/by-hand)]
      (is (not (contains? optional/io c-name)) c-name))))

(deftest what-the-groups-hold
  (testing "io: io_priority G_PRIORITY_DEFAULT and cancellable nil, nothing else"
    (is (every? #{["io_priority" "0" "G_PRIORITY_DEFAULT"] ["cancellable" "nil" nil]}
                (mapcat val optional/io))))
  (testing "the merged table holds every group's entries"
    (is (= (+ (count (mapcat val optional/by-hand)) (count (mapcat val optional/io)))
           (count (mapcat val optional/params))))))
