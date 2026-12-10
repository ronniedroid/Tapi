(ns drawing
  "Custom drawing: a GtkDrawingArea whose draw function paints with
  tapi.cairo, and a slider that changes what it draws.

      jolt run -m drawing

  The draw function runs whenever GTK needs the area painted: when it is
  shown, resized, or after `queue-draw!`. It gets the area, a cairo context
  and the size to fill; everything it draws comes from `state`, so moving
  the slider only changes the state and asks for a redraw."
  (:require [tapi.cairo :as cr]
            [gio.application :as gio-app]
            [gtk.application :as gtk-app]
            [gtk.box :as box]
            [gtk.drawing-area :as area]
            [gtk.range :as range]
            [gtk.scale :as scale]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(def state (atom {:bars 7}))

(defn- bar-height
  "A smooth wave, so neighbouring bars differ: 0.15 to 0.95 of the height."
  [i n]
  (+ 0.55 (* 0.4 (Math/sin (+ 0.6 (* 2 Math/PI (/ i n)))))))

(defn- draw [_ c w h]
  (let [n   (:bars @state)
        pad 16
        gap 8
        bw  (/ (- w (* 2 pad) (* gap (dec n))) n)]
    ;; background: a vertical gradient
    (doto c
      (cr/set-source! (-> (cr/linear-gradient 0 0 0 h)
                          (cr/add-color-stop! 0 0.16 0.18 0.24)
                          (cr/add-color-stop! 1 0.08 0.09 0.12)))
      (cr/paint!))
    ;; the bars, each with a rounded top and its value above it
    (doseq [i (range n)]
      (let [frac (bar-height i n)
            bh   (* frac (- h (* 3 pad)))
            x    (+ pad (* i (+ bw gap)))
            y    (- h pad bh)
            r    (min 6 (/ bw 2))]
        (doto c
          (cr/new-path!)
          (cr/arc! (+ x r) (+ y r) r Math/PI (* 1.5 Math/PI))
          (cr/arc! (+ x bw (- r)) (+ y r) r (* 1.5 Math/PI) (* 2 Math/PI))
          (cr/line-to! (+ x bw) (- h pad))
          (cr/line-to! x (- h pad))
          (cr/close-path!)
          (cr/set-source-rgb! 0.35 (+ 0.3 (* 0.5 frac)) 0.9)
          (cr/fill!))
        (let [label (str (Math/round (* 100 frac)))
              ext   (cr/text-extents (doto c (cr/select-font-face! "Sans" :normal :bold)
                                       (cr/set-font-size! 11))
                                     label)]
          (doto c
            (cr/set-source-rgba! 1 1 1 0.85)
            (cr/move-to! (+ x (/ (- bw (:width ext)) 2)) (- y 5))
            (cr/show-text! label)))))
    ;; a dashed baseline
    (doto c
      (cr/set-source-rgba! 1 1 1 0.4)
      (cr/set-line-width! 1)
      (cr/set-dash! [4 3])
      (cr/move-to! pad (- h pad 0.5))
      (cr/line-to! (- w pad) (- h pad 0.5))
      (cr/stroke!))))

(defn- activate [app]
  (let [chart  (doto (area/make)
                 (area/set-content-width! 480)
                 (area/set-content-height! 260)
                 (widget/set-vexpand! true)
                 (area/set-draw-func! draw))
        slider (doto (scale/make-with-range :horizontal 3 24 1)
                 (range/set-value! (:bars @state))
                 (range/connect-value-changed!
                  (fn [self]
                    (swap! state assoc :bars (int (range/value self)))
                    (widget/queue-draw! chart))))
        root   (doto (box/make :vertical 6)
                 (box/append! chart)
                 (box/append! slider))]
    (doto (window/make)
      (window/set-application! app)
      (window/set-title! "Drawing")
      (window/set-child! root)
      (window/present!))))

(defn -main [& args]
  (let [app (doto (gtk-app/make "org.cljgi.Drawing" #{})
              (gio-app/connect-activate! activate))]
    (System/exit (gio-app/run app (cons "drawing" args)))))
