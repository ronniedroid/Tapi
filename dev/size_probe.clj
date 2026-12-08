(ns size-probe
  (:require [jolt.ffi :as ffi] [gtk.button :as button] [gtk.box :as box]))
(ffi/defcfn gtk-init "gtk_init" [] :void)
(defn -main [& _]
  (gtk-init)
  (let [b (button/make-with-label "x")]
    (button/connect-clicked! b (fn [_] (println "clicked")))
    (box/append! (box/make :vertical 0) b)))
