(ns tapi.optional-rules
  "The rules that found the optional parameters of tapi.optional's io table.
  The generator does not run them: it reads only the table, so what is
  optional changes only when the table is edited. The rules are for
  checking the table against GIR files (`jolt -A:dev run -m optional-check`):
  they name the parameters that look optional, and a difference from the
  table is a parameter to read through and add, or an entry to look at.

  Each rule gives entries in the table's shape, [gir-param default what]."
  (:require [tapi.types :as types]))

;; ---------------------------------------------------------------------------
;; io_priority and cancellable

(defn io-optionals
  "An `io_priority` (G_PRIORITY_DEFAULT, as nearly every caller passes) and
  a nullable `cancellable` (nil: most calls are not cancelled), by name and
  type. `ins` are the Clojure-side parameter descriptors."
  [ins]
  (for [a ins
        :let [n (:name a)]
        :when (or (and (= "io_priority" n) (= :int (:ffi a)))
                  (and (= "cancellable" n) (= "Gio.Cancellable" (:type a)) (:nullable? a)))]
    (if (= "io_priority" n)
      [n "0" "G_PRIORITY_DEFAULT"]
      [n "nil" nil])))

;; ---------------------------------------------------------------------------
;; All of them

(defn clojure-params
  "The descriptors of `callable`'s parameters that are Clojure parameters,
  in C order: not the instance, a hidden one (an array's length, user_data),
  an out parameter or the GError, as tapi.gen leaves them out."
  [reg current-ns callable]
  (remove #(or (:instance? %) (:hidden %) (= :out (:marshal %)) (= :gerror (:marshal %)))
          (:args (types/signature reg current-ns callable))))

(defn candidates
  "{:io [...]}: the entries the rules give for parsed GIR `callable` of
  namespace `current-ns`. None for a callable with a parameter called
  opts, which has no options map."
  [reg current-ns callable]
  (let [ins (clojure-params reg current-ns callable)]
    (if (some #(= "opts" (:name %)) ins)
      {}
      {:io (vec (io-optionals ins))})))
