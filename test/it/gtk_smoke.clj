(ns it.gtk-smoke
  "Integration test against real GTK. Needs a display:

      xvfb-run -a jolt run -m it.gtk-smoke"
  (:require [jolt.ffi :as ffi]
            [gi.core :as gi]
            [gi.object :as obj]
            [gi.ownership :as own]
            [gi.signal :as signal]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)
(ffi/defcfn g-error-new-literal "g_error_new_literal" [:uint32 :int :string] :pointer)
(ffi/defcfn g-quark-from-string "g_quark_from_string" [:string] :uint32)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj ok?)
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(gtk-init)

;; --- Button ---------------------------------------------------------------
(let [b (button/make-with-label "Hello")]
  (check "constructor returns a handle" (obj/object? b) b)
  (check "acquiring its pointer again answers the same handle"
         (identical? b (own/acquire (obj/ptr b))))
  (check "label read back" (= "Hello" (button/label b)) (button/label b))
  (check "chaining returns self" (= b (button/set-label! b "Bye")))
  (check "label updated" (= "Bye" (button/label b)))
  (check "nullable icon-name is nil" (nil? (button/icon-name b)) (button/icon-name b))
  (button/set-has-frame! b false)
  (check "boolean false round-trips" (false? (button/has-frame? b)))
  (button/set-has-frame! b true)
  (check "boolean true round-trips" (true? (button/has-frame? b)))
  (check "child of label button is a handle or nil"
         (let [c (button/child b)] (or (nil? c) (obj/object? c))))
  (button/set-child! b nil)
  (check "set-child! nil accepted" (nil? (button/child b)))

  ;; signals
  (let [calls (atom [])
        id    (button/connect-clicked! b (fn [self] (swap! calls conj self) nil))]
    (check "connect returns a handler id" (and (integer? id) (pos? id)) id)
    (emit-by-name (obj/ptr b) "clicked")
    (emit-by-name (obj/ptr b) "clicked")
    (check "clicked handler ran twice with the button's own handle"
           (and (= 2 (count @calls)) (every? #(identical? b %) @calls)) @calls)
    (signal/disconnect! b id)))

;; --- Window ---------------------------------------------------------------
(let [w (window/make)]
  (window/set-title! w "Jolt")
  (check "title round-trips" (= "Jolt" (window/title w)) (window/title w))
  (window/set-title! w nil)
  (check "nil title accepted" (nil? (window/title w)) (window/title w))
  (window/set-default-size! w 640 480)
  (check "get-default-size returns [w h]" (= [640 480] (window/get-default-size w))
         (window/get-default-size w))
  (window/set-decorated! w false)
  (check "decorated? false" (false? (window/decorated? w)))
  (let [b (button/make-with-label "x")]
    (window/set-child! w b)
    (check "window child is the button's own handle" (identical? b (window/child w)) (window/child w))
    (window/set-child! w nil)
    (window/set-child! w (obj/ptr b))
    (check "a raw pointer is accepted as an argument" (identical? b (window/child w))))
  (let [seen (atom nil)]
    (window/connect-close-request! w (fn [self] (reset! seen self) false))
    (window/present! w)
    (window/close! w)
    (check "close-request handler ran and returned false" (= w @seen) @seen)))

;; --- Inheritance: gtk.widget functions on Button and Window handles ---------
(let [b (button/make-with-label "inherit")]
  (check "a widget command on a button returns the button's handle"
         (identical? b (widget/set-visible! b false)))
  (check "widget getter reads it back" (false? (widget/visible? b)))
  (widget/set-name! b "my-button")
  (check "widget name on a button" (= "my-button" (widget/name b)) (widget/name b))
  (widget/add-css-class! b "suggested-action")
  (check "css class via widget" (widget/has-css-class? b "suggested-action"))
  (check "button and widget functions mix in one -> chain"
         (= "chained" (-> b
                          (button/set-label! "chained")
                          (widget/set-tooltip-text! "tip")
                          (button/label))))
  (let [shown (atom nil)]
    (widget/connect-show! b (fn [self] (reset! shown self)))
    (widget/set-visible! b true)
    (check "widget signal on a button gets the button's handle" (identical? b @shown) @shown))
  (let [w (window/make)]
    (window/set-child! w b)
    (check "parent of the child is the window's handle" (identical? w (widget/parent b)) (widget/parent b))
    (check "root (an interface return) is the window's handle" (identical? w (widget/root b)) (widget/root b))
    (check "is-ancestor? across Button and Window" (widget/is-ancestor? b w))
    (check "widget functions on a window" (identical? w (widget/set-size-request! w 100 50)))
    (window/destroy! w)))

;; --- GError ---------------------------------------------------------------
(let [slot (ffi/alloc :pointer)]
  (ffi/write slot :pointer (g-error-new-literal (g-quark-from-string "demo-error") 7 "boom"))
  (let [e (try (gi/check-error! slot) nil (catch Exception e e))]
    (check "GError becomes ex-info with message" (= "boom" (ex-message e)) e)
    (check "ex-data has domain and code"
           (= {:type :gi/gerror :domain "demo-error" :code 7} (ex-data e)) (some-> e ex-data)))
  (ffi/free slot))
(let [slot (ffi/alloc :pointer)]
  (check "no error leaves check-error! quiet" (nil? (gi/check-error! slot)))
  (ffi/free slot))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
