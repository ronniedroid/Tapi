(ns notify-bindings
  "Example: notify handlers and binding names, both as keywords.

      jolt run -m notify-bindings

  Resize or maximize the window: the notify handler records the new size
  and state, and prints them. The window's title and close button are bound
  to the Hickey button's label and sensitivity; the bindings are printed at
  start. \"Unbind title\" removes the binding that drives the title, found by
  its target property. Close the window to quit.

  There is no gi.main or generated Gtk.Application yet, so this calls
  gtk_init and runs the main loop by hand, like hello.clj."
  (:require [jolt.ffi :as ffi]
            [gi.ownership :as own]
            [gi.property :as prop]
            [gobject.binding :as binding]
            [gobject.object :as gobject]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.window :as window]))

(ffi/defcfn ^:private gtk-init "gtk_init" [] :void)
(ffi/defcfn ^:private main-iteration "g_main_context_iteration" [:pointer :int] :int)

(def settings
  "The window's size and maximized state, kept up to date by notify."
  (atom {}))

(defn- remember-settings!
  "A notify handler: `property` is the name of the property that changed, as
  a keyword. Only the three we care about are stored; any other is ignored."
  [w property]
  (case property
    (:default-width :default-height :maximized)
    (do (swap! settings assoc property (prop/get w property))
        (println "settings:" @settings))
    nil))

(defn- describe [bd]
  {:from  (binding/source-property bd)
   :to    (binding/target-property bd)
   :flags (binding/flags bd)})

(defn -main [& _]
  (gtk-init)
  (let [running? (atom true)
        hickey   (button/make-with-label "Hickey")
        unbind   (button/make-with-label "Unbind title")
        w        (doto (window/make)
                   (window/set-default-size! 640 480)
                   (window/set-child! (doto (box/make :vertical 12)
                                        (prop/set! :halign :center :valign :center)
                                        (box/append! hickey)
                                        (box/append! unbind))))
        bindings (atom [(gobject/bind-property hickey :label w :title #{:sync-create})
                        (gobject/bind-property hickey :sensitive w :deletable #{:sync-create})])]
    (println "bindings:")
    (doseq [bd @bindings] (println " " (describe bd)))
    ;; read the title binding's source value with its own keyword
    (let [bd (first @bindings)]
      (println "title comes from" (binding/source-property bd) "=>"
               (prop/get (binding/dup-source bd) (binding/source-property bd))))

    (gobject/connect-notify! w remember-settings!)
    (button/connect-clicked!
     hickey
     (fn [self] (println "You clicked" (prop/get self :label))))
    (button/connect-clicked!
     unbind
     (fn [_]
       ;; split first: a binding is released by unbind!, so ask before
       (let [{title true others false}
             (group-by #(= :title (binding/target-property %)) @bindings)]
         (doseq [bd title]
           (println "unbinding" (describe bd))
           (binding/unbind! bd))
         (reset! bindings (vec others)))
       (window/set-title! w "Unbound")))
    ;; false lets GTK go on and destroy the window
    (window/connect-close-request! w (fn [_] (reset! running? false) false))
    (window/present! w)
    (while @running?
      (main-iteration 0 1))
    (println "final settings:" @settings)
    (own/shutdown!)))
