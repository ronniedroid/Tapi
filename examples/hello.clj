(ns hello
  "Testing ground: a window for trying generated bindings against real GTK.
  What it shows changes with each experiment; the README is the
  documentation. Close the window to quit.

      jolt run -m hello

  There is no gi.main or generated Gtk.Application yet, so this calls
  gtk_init and runs the main loop by hand."
  (:require [jolt.ffi :as ffi]
            [gi.ownership :as own]
            [gobject.object :as gobject]
            [gi.property :as prop]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn ^:private gtk-init "gtk_init" [] :void)
(ffi/defcfn ^:private main-iteration "g_main_context_iteration" [:pointer :int] :int)

(defn- make-button []
  (let [clicks (atom 0)]
    (doto (button/make-with-label "Click me")
      (widget/add-css-class! "suggested-action")
      (widget/add-css-class! "flat")
      ;; enums are keywords: GTK_ALIGN_CENTER
      (prop/set! :halign :center :valign :center :tooltip-text "Counts your clicks")
      ;; `self` is this button's own handle
      (button/connect-clicked!
       (fn [self]
         (let [n (swap! clicks inc)]
           (button/set-label! self (str "Clicked " n (if (= 1 n) " time" " times")))))))))

(defn -main [& _]
  (gtk-init)
  (let [running? (atom true)]
    ;; The window handle is not kept. That is safe: GTK's toplevel list holds
    ;; a reference to the window, so its handle (and the close-request handler
    ;; it owns) stays alive until the window is destroyed.
    (let [b   (make-button)
          rss (doto (button/make-from-icon-name "application-rss+xml-symbolic")
                (widget/add-css-class! "destructive-action")
                (button/connect-clicked!
                 (fn [self] (println "I am destructive:" (prop/get self :icon-name)))))
          container (doto (box/make :horizontal 6)
                      (box/append! b)
                      (box/append! rss)
                      (prop/set! :valign :center :halign :center :orientation :horizontal))
          w   (doto (window/make)
                (window/set-default-size! 360 200)
                (window/set-child! container))]
      ;; GObject functions work on any handle. Property names are keywords,
      ;; flags a set: sync-create copies the label into the title right away.
      (gobject/bind-property b :label w :title #{:sync-create})
      (gobject/connect-notify! w :title (fn [self _] (println "title:" (prop/get self :title))))
      ;; false lets GTK go on and destroy the window
      (window/connect-close-request! w (fn [_] (reset! running? false) false))
      (window/present! w))
    (while @running?
      (main-iteration 0 1))   ; NULL = default main context; 1 = block until something happens
    (own/shutdown!)))
