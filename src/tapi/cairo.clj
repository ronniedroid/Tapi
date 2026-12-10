(ns tapi.cairo
  "Drawing with cairo, by hand: cairo's functions are in no GIR file, so
  nothing generates them (PyGObject has pycairo for this, gjs its own cairo
  module).

  A drawing area's draw function gets a cairo context as a tapi.boxed
  handle, and so does everything here: contexts, surfaces and patterns are
  boxed handles of libcairo-gobject's GTypes, freed when collected (their
  copy and free are cairo's reference counting). tapi.types knows these
  types without cairo's GIR file, so generated functions take and answer
  them too (`gdk.functions.cairo`, `pango-cairo`).

      (require '[tapi.cairo :as cr])

      (drawing-area/set-draw-func!
       area
       (fn [_ c w h]
         (doto c
           (cr/set-source-rgb! 0.2 0.4 0.8)
           (cr/rectangle! 10 10 (- w 20) (- h 20))
           (cr/fill!)
           (cr/set-source-rgba! 1 1 1 0.8)
           (cr/set-line-width! 4)
           (cr/arc! (/ w 2) (/ h 2) 30 0 (* 2 Math/PI))
           (cr/stroke!))))

  As in generated namespaces: commands answer the context, so `doto`
  works; enums are keywords (`:round`, `:even-odd`, `:bold`); arguments are
  checked before cairo sees them. Coordinates and sizes are any numbers.
  cairo keeps its first error in the context and ignores later drawing:
  `status` answers it.

  Text here is cairo's toy text API (`select-font-face!`, `show-text!`).
  For real text, lay it out with Pango and draw it with
  `pango_cairo_show_layout`.

  Needs libcairo.so.2 and libcairo-gobject.so.2 declared under :jolt/native
  in deps.edn."
  (:refer-clojure :exclude [format])
  (:require [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]))

;; ---------------------------------------------------------------------------
;; Types

(ffi/defcfn ^:private context-gtype "cairo_gobject_context_get_type" [] :size_t)
(ffi/defcfn ^:private surface-gtype "cairo_gobject_surface_get_type" [] :size_t)
(ffi/defcfn ^:private pattern-gtype "cairo_gobject_pattern_get_type" [] :size_t)

(def ^:private gtypes
  (delay {:context (context-gtype) :surface (surface-gtype) :pattern (pattern-gtype)}))

(def ^:private labels
  {:context "cairo.Context" :surface "cairo.Surface" :pattern "cairo.Pattern"})

(defn- ptr-of
  "The raw pointer behind handle `x` of cairo type `kind`, or a bad-argument
  error naming `f` and `param`."
  [f param kind x]
  (if (and (boxed/boxed? x) (= (get @gtypes kind) (boxed/gtype x)))
    (boxed/ptr x)
    (tapi/bad-argument! f param :type (labels kind) x)))

(defn- ->double
  "`x` as a double, or a bad-argument error."
  [f param x]
  (if (number? x) (double x) (tapi/bad-argument! f param :number "double" x)))

(defn- adopt [kind p] (boxed/adopt (get @gtypes kind) p))

;; ---------------------------------------------------------------------------
;; Enums

(def line-cap  (tapi/enum-table "cairo_line_cap_t"  [[:butt 0] [:round 1] [:square 2]]))
(def line-join (tapi/enum-table "cairo_line_join_t" [[:miter 0] [:round 1] [:bevel 2]]))
(def fill-rule (tapi/enum-table "cairo_fill_rule_t" [[:winding 0] [:even-odd 1]]))
(def font-slant  (tapi/enum-table "cairo_font_slant_t"  [[:normal 0] [:italic 1] [:oblique 2]]))
(def font-weight (tapi/enum-table "cairo_font_weight_t" [[:normal 0] [:bold 1]]))
(def format
  (tapi/enum-table "cairo_format_t"
                   [[:invalid -1] [:argb32 0] [:rgb24 1] [:a8 2] [:a1 3] [:rgb16-565 4]
                    [:rgb30 5] [:rgb96f 6] [:rgba128f 7]]))
(def operator
  (tapi/enum-table "cairo_operator_t"
                   [[:clear 0] [:source 1] [:over 2] [:in 3] [:out 4] [:atop 5]
                    [:dest 6] [:dest-over 7] [:dest-in 8] [:dest-out 9] [:dest-atop 10]
                    [:xor 11] [:add 12] [:saturate 13] [:multiply 14] [:screen 15]
                    [:overlay 16] [:darken 17] [:lighten 18] [:color-dodge 19]
                    [:color-burn 20] [:hard-light 21] [:soft-light 22] [:difference 23]
                    [:exclusion 24] [:hsl-hue 25] [:hsl-saturation 26] [:hsl-color 27]
                    [:hsl-luminosity 28]]))

;; ---------------------------------------------------------------------------
;; Commands on a context

(defmacro ^:private defcmd
  "A command on a context taking numbers: (defcmd move-to! \"cairo_move_to\"
  [x y]) binds the C function and defines (move-to! cr x y), answering cr."
  [nm c-name params & [doc]]
  (let [cfn (symbol (str "c-" nm))
        f   (str "tapi.cairo/" nm)]
    `(do
       (ffi/defcfn ~(with-meta cfn {:private true}) ~c-name
         ~(vec (cons :pointer (repeat (count params) :double))) :void)
       (defn ~nm
         ~(str (or doc c-name))
         [~'cr ~@params]
         (~cfn (ptr-of ~f "cr" :context ~'cr)
               ~@(for [p params] `(->double ~f ~(str p) ~p)))
         ~'cr))))

(defcmd save!             "cairo_save"           [] "Pushes the drawing state (source, line width, transform, clip, ...); restore! pops it.")
(defcmd restore!          "cairo_restore"        [])
(defcmd new-path!         "cairo_new_path"       [])
(defcmd new-sub-path!     "cairo_new_sub_path"   [])
(defcmd close-path!       "cairo_close_path"     [])
(defcmd move-to!          "cairo_move_to"        [x y])
(defcmd line-to!          "cairo_line_to"        [x y])
(defcmd rel-move-to!      "cairo_rel_move_to"    [dx dy])
(defcmd rel-line-to!      "cairo_rel_line_to"    [dx dy])
(defcmd curve-to!         "cairo_curve_to"       [x1 y1 x2 y2 x3 y3])
(defcmd rel-curve-to!     "cairo_rel_curve_to"   [dx1 dy1 dx2 dy2 dx3 dy3])
(defcmd arc!              "cairo_arc"            [xc yc radius angle1 angle2]
  "Adds a circular arc around (xc, yc), clockwise from angle1 to angle2, in radians.")
(defcmd arc-negative!     "cairo_arc_negative"   [xc yc radius angle1 angle2])
(defcmd rectangle!        "cairo_rectangle"      [x y width height])
(defcmd stroke!           "cairo_stroke"         [])
(defcmd stroke-preserve!  "cairo_stroke_preserve" [])
(defcmd fill!             "cairo_fill"           [])
(defcmd fill-preserve!    "cairo_fill_preserve"  [])
(defcmd paint!            "cairo_paint"          [])
(defcmd paint-with-alpha! "cairo_paint_with_alpha" [alpha])
(defcmd clip!             "cairo_clip"           [])
(defcmd clip-preserve!    "cairo_clip_preserve"  [])
(defcmd reset-clip!       "cairo_reset_clip"     [])
(defcmd translate!        "cairo_translate"      [tx ty])
(defcmd scale!            "cairo_scale"          [sx sy])
(defcmd rotate!           "cairo_rotate"         [angle] "Rotates the user space by angle radians.")
(defcmd identity-matrix!  "cairo_identity_matrix" [])
(defcmd set-source-rgb!   "cairo_set_source_rgb" [red green blue] "Components from 0 to 1.")
(defcmd set-source-rgba!  "cairo_set_source_rgba" [red green blue alpha] "Components from 0 to 1.")
(defcmd set-line-width!   "cairo_set_line_width" [width])
(defcmd set-font-size!    "cairo_set_font_size"  [size])
(defcmd show-page!        "cairo_show_page"      [])

(defmacro ^:private defenum-cmd
  [nm c-name table]
  (let [cfn (symbol (str "c-" nm))]
    `(do
       (ffi/defcfn ~(with-meta cfn {:private true}) ~c-name [:pointer :int] :void)
       (defn ~nm
         ~(str c-name ": a keyword of `" table "`.")
         [~'cr ~'v]
         (~cfn (ptr-of ~(str "tapi.cairo/" nm) "cr" :context ~'cr) (tapi/->enum ~table ~'v))
         ~'cr))))

(defenum-cmd set-line-cap!  "cairo_set_line_cap"  line-cap)
(defenum-cmd set-line-join! "cairo_set_line_join" line-join)
(defenum-cmd set-fill-rule! "cairo_set_fill_rule" fill-rule)
(defenum-cmd set-operator!  "cairo_set_operator"  operator)

(ffi/defcfn ^:private c-set-dash "cairo_set_dash" [:pointer :pointer :int :double] :void)

(defn set-dash!
  "Dashes for lines: `dashes` alternate on and off lengths ([] for a solid
  line), starting `offset` into the pattern."
  ([cr dashes] (set-dash! cr dashes 0))
  ([cr dashes offset]
   (let [f "tapi.cairo/set-dash!"
         p (ptr-of f "cr" :context cr)
         _ (when-not (and (coll? dashes) (every? number? dashes))
             (tapi/bad-argument! f "dashes" :type "collection of numbers" dashes))
         n (count dashes)
         a (ffi/alloc (max 8 (* 8 n)))]
     (try
       (doseq [[i d] (map-indexed vector dashes)] (ffi/write a :double (double d) (* 8 i)))
       (c-set-dash p a n (->double f "offset" offset))
       (finally (ffi/free a)))
     cr)))

(ffi/defcfn ^:private c-get-line-width "cairo_get_line_width" [:pointer] :double)

(defn line-width [cr] (c-get-line-width (ptr-of "tapi.cairo/line-width" "cr" :context cr)))

;; ---------------------------------------------------------------------------
;; Sources and patterns

(ffi/defcfn ^:private c-set-source "cairo_set_source" [:pointer :pointer] :void)
(ffi/defcfn ^:private c-set-source-surface "cairo_set_source_surface" [:pointer :pointer :double :double] :void)
(ffi/defcfn ^:private c-linear "cairo_pattern_create_linear" [:double :double :double :double] :pointer)
(ffi/defcfn ^:private c-radial "cairo_pattern_create_radial" [:double :double :double :double :double :double] :pointer)
(ffi/defcfn ^:private c-stop-rgba "cairo_pattern_add_color_stop_rgba" [:pointer :double :double :double :double :double] :void)

(defn set-source!
  "Paints with `pattern` (a gradient) from now on."
  [cr pattern]
  (let [f "tapi.cairo/set-source!"]
    (c-set-source (ptr-of f "cr" :context cr) (ptr-of f "pattern" :pattern pattern))
    cr))

(defn set-source-surface!
  "Paints with `surface`, its origin at (x, y) in user space."
  [cr surface x y]
  (let [f "tapi.cairo/set-source-surface!"]
    (c-set-source-surface (ptr-of f "cr" :context cr) (ptr-of f "surface" :surface surface)
                          (->double f "x" x) (->double f "y" y))
    cr))

(defn linear-gradient
  "A pattern blending along the line from (x0, y0) to (x1, y1). Add colours
  with add-color-stop!."
  [x0 y0 x1 y1]
  (let [f "tapi.cairo/linear-gradient"]
    (adopt :pattern (c-linear (->double f "x0" x0) (->double f "y0" y0) (->double f "x1" x1) (->double f "y1" y1)))))

(defn radial-gradient
  "A pattern blending between the circles (cx0, cy0, radius0) and (cx1, cy1,
  radius1)."
  [cx0 cy0 radius0 cx1 cy1 radius1]
  (let [f "tapi.cairo/radial-gradient"]
    (adopt :pattern (c-radial (->double f "cx0" cx0) (->double f "cy0" cy0) (->double f "radius0" radius0)
                              (->double f "cx1" cx1) (->double f "cy1" cy1) (->double f "radius1" radius1)))))

(defn add-color-stop!
  "Adds a colour at `offset` (0 to 1) along a gradient; answers the pattern."
  ([pattern offset red green blue] (add-color-stop! pattern offset red green blue 1))
  ([pattern offset red green blue alpha]
   (let [f "tapi.cairo/add-color-stop!"]
     (c-stop-rgba (ptr-of f "pattern" :pattern pattern) (->double f "offset" offset)
                  (->double f "red" red) (->double f "green" green) (->double f "blue" blue) (->double f "alpha" alpha))
     pattern)))

;; ---------------------------------------------------------------------------
;; Text (cairo's toy API)

(ffi/defcfn ^:private c-select-font-face "cairo_select_font_face" [:pointer :string :int :int] :void)
(ffi/defcfn ^:private c-show-text "cairo_show_text" [:pointer :string] :void)
(ffi/defcfn ^:private c-text-extents "cairo_text_extents" [:pointer :string :pointer] :void)

(defn select-font-face!
  "Uses font `family` (\"Sans\", \"Serif\", \"Monospace\" ...) for show-text!,
  with `slant` (:normal :italic :oblique) and `weight` (:normal :bold)."
  ([cr family] (select-font-face! cr family :normal :normal))
  ([cr family slant weight]
   (let [f "tapi.cairo/select-font-face!"]
     (when-not (string? family) (tapi/bad-argument! f "family" :string "utf8" family))
     (c-select-font-face (ptr-of f "cr" :context cr) family
                         (tapi/->enum font-slant slant) (tapi/->enum font-weight weight))
     cr)))

(defn show-text!
  "Draws `text` with its baseline starting at the current point."
  [cr text]
  (let [f "tapi.cairo/show-text!"]
    (when-not (string? text) (tapi/bad-argument! f "text" :string "utf8" text))
    (c-show-text (ptr-of f "cr" :context cr) text)
    cr))

(defn text-extents
  "How `text` would be drawn with the current font, as a map: :x-bearing
  :y-bearing :width :height :x-advance :y-advance."
  [cr text]
  (let [f "tapi.cairo/text-extents"
        p (ptr-of f "cr" :context cr)
        _ (when-not (string? text) (tapi/bad-argument! f "text" :string "utf8" text))
        e (ffi/alloc 48)]
    (try
      (c-text-extents p text e)
      (zipmap [:x-bearing :y-bearing :width :height :x-advance :y-advance]
              (for [i (range 6)] (ffi/read e :double (* 8 i))))
      (finally (ffi/free e)))))

;; ---------------------------------------------------------------------------
;; Surfaces and contexts of your own

(ffi/defcfn ^:private c-create "cairo_create" [:pointer] :pointer)
(ffi/defcfn ^:private c-image-surface "cairo_image_surface_create" [:int :int :int] :pointer)
(ffi/defcfn ^:private c-surface-flush "cairo_surface_flush" [:pointer] :void)
(ffi/defcfn ^:private c-write-png "cairo_surface_write_to_png" [:pointer :string] :int)
(ffi/defcfn ^:private c-image-width "cairo_image_surface_get_width" [:pointer] :int)
(ffi/defcfn ^:private c-image-height "cairo_image_surface_get_height" [:pointer] :int)
(ffi/defcfn ^:private c-image-stride "cairo_image_surface_get_stride" [:pointer] :int)
(ffi/defcfn ^:private c-image-data "cairo_image_surface_get_data" [:pointer] :pointer)
(ffi/defcfn ^:private c-status "cairo_status" [:pointer] :int)
(ffi/defcfn ^:private c-status-string "cairo_status_to_string" [:int] :string)

(defn image-surface
  "A surface of `width` by `height` pixels in memory, transparent black, in
  `fmt` (:argb32 by default)."
  ([width height] (image-surface :argb32 width height))
  ([fmt width height]
   (let [f "tapi.cairo/image-surface"]
     (doseq [[n v] [["width" width] ["height" height]]]
       (when-not (and (integer? v) (<= 0 v 32767)) (tapi/bad-argument! f n :integer "int" v 0 32767)))
     (adopt :surface (c-image-surface (tapi/->enum format fmt) width height)))))

(defn context
  "A new context that draws on `surface`."
  [surface]
  (adopt :context (c-create (ptr-of "tapi.cairo/context" "surface" :surface surface))))

(defn write-png!
  "Writes `surface` to the PNG file at `path`; answers the surface. Throws
  with cairo's message if it cannot."
  [surface path]
  (let [f "tapi.cairo/write-png!"]
    (when-not (string? path) (tapi/bad-argument! f "path" :string "filename" path))
    (let [s (c-write-png (ptr-of f "surface" :surface surface) path)]
      (when-not (zero? s)
        (throw (ex-info (str f ": " (c-status-string s)) {:type :tapi/cairo-error :status s})))
      surface)))

(defn pixel
  "The pixel at (x, y) of an :argb32 image surface, as [r g b a] from 0 to
  255. cairo stores colours premultiplied by alpha, and so does this."
  [surface x y]
  (let [f "tapi.cairo/pixel"
        p (ptr-of f "surface" :surface surface)]
    (c-surface-flush p)
    (when-not (and (integer? x) (< -1 x (c-image-width p)))
      (tapi/bad-argument! f "x" :integer "int" x 0 (dec (c-image-width p))))
    (when-not (and (integer? y) (< -1 y (c-image-height p)))
      (tapi/bad-argument! f "y" :integer "int" y 0 (dec (c-image-height p))))
    ;; ARGB32 is a native-endian 32-bit word: 0xAARRGGBB
    (let [w (ffi/read (c-image-data p) :uint32 (+ (* y (c-image-stride p)) (* 4 x)))]
      [(bit-and (bit-shift-right w 16) 0xff) (bit-and (bit-shift-right w 8) 0xff)
       (bit-and w 0xff) (bit-and (bit-shift-right w 24) 0xff)])))

(defn status
  "nil while `cr` (a context) is fine; cairo's message for the first error
  otherwise. After an error, cairo ignores further drawing on the context."
  [cr]
  (let [s (c-status (ptr-of "tapi.cairo/status" "cr" :context cr))]
    (when-not (zero? s) (c-status-string s))))
