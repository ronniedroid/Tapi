(ns runner
  "jolt run -m runner"
  (:require [clojure.test :as t]
            gi.names-test
            gi.gir-test
            gi.types-test
            gi.gen-test
            gi.core-test
            gi.ownership-test
            gi.signal-leak-test
            gi.property-test
            gi.abi-test
            gi.support-test gi.class-test gi.variant-test))

(defn -main [& _]
  (let [r (t/run-tests 'gi.names-test 'gi.gir-test 'gi.types-test 'gi.gen-test 'gi.core-test 'gi.ownership-test 'gi.signal-leak-test 'gi.property-test 'gi.abi-test 'gi.support-test 'gi.class-test 'gi.variant-test)]
    (when (pos? (+ (:fail r) (:error r)))
      (System/exit 1))))
