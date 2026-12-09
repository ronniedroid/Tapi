(ns it.gtk-actions
  "Actions declared with gi.action, against real GTK. Needs a display:

      xvfb-run -a jolt run -m it.gtk-actions"
  (:require [jolt.ffi :as ffi]
            [gi.action :as action]
            [gi.ownership :as own]
            [gi.variant :as variant]
            [gio.action-group :as action-group]
            [gio.application]
            [gtk.actionable :as actionable]
            [gtk.application :as gtk-app]
            [gtk.application-window :as app-window]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn emit-by-name "g_signal_emit_by_name" [:pointer :string] :void)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn thrown [f]
  (try (f) nil (catch Exception e (assoc (ex-data e) :message (ex-message e)))))

(gtk-init)
(own/claim-main-thread!)

(def app (gtk-app/make "org.cljgi.ActionsTest" #{:non-unique}))
;; an application answers as an action group once registered (non-unique:
;; no D-Bus name to own)
(gio.application/register app nil)

;; ---------------------------------------------------------------------------
;; An application's actions

(let [ran   (atom [])
      dark  (atom false)
      seen  (atom [])
      theme (atom "light")]
  (check "install! answers its target"
         (identical? app
                     (action/install! app
                       {:add-item {:accels ["<Control>n"] :on-activate #(swap! ran conj :add)}
                        :quit     #(swap! ran conj :quit)
                        :zoom     {:parameter :int :on-activate #(swap! ran conj [:zoom %])}
                        :pick     {:parameter "(si)" :on-activate #(swap! ran conj [:pick %])}
                        :dark     {:state dark :on-change #(swap! seen conj %)}
                        :theme    {:parameter :string :state theme}
                        :off      {:enabled false :on-activate #(swap! ran conj :off)}})))
  (action-group/activate-action! app "add-item" nil)
  (action-group/activate-action! app "quit" nil)
  (check "parameterless actions run their function with no arguments"
         (= [:add :quit] @ran) @ran)
  (reset! ran [])
  (action-group/activate-action! app "zoom" (variant/make "i" 150))
  ;; a plain vector would infer to av: a typed parameter wants a typed handle
  (action-group/activate-action! app "pick" (variant/make "(si)" ["a" 1]))
  (check "a parameter arrives as its Clojure value"
         (= [[:zoom 150] [:pick ["a" 1]]] @ran) @ran)
  (check "the shortcut is set for app.add-item"
         (= ["<Control>n"] (gtk-app/get-accels-for-action app "app.add-item"))
         (gtk-app/get-accels-for-action app "app.add-item"))
  (check "a disabled action is not enabled"
         (false? (action-group/get-action-enabled app "off")))

  ;; a boolean state: activation toggles it (GLib's default), and the atom follows
  (action-group/activate-action! app "dark" nil)
  (check "activating a boolean action toggles it into the atom" (true? @dark) @dark)
  (check "and the action's state" (= true @(action-group/get-action-state app "dark")))
  (reset! dark false)
  (check "swap!ing the atom sets the action's state"
         (= false @(action-group/get-action-state app "dark")))
  (check "on-change saw every change, from both sides" (= [true false] @seen) @seen)

  ;; a radio choice: parameter type = state type, activation sets the state
  (action-group/activate-action! app "theme" "dark")
  (check "a radio action takes its parameter as the state, into the atom"
         (and (= "dark" @theme) (= "dark" @(action-group/get-action-state app "theme")))
         [@theme (action-group/get-action-state app "theme")])
  (set-validator! theme #{"light" "dark"})
  (action-group/change-action-state! app "theme" "neon")
  (check "the atom's validator refuses a change GTK asks for"
         (and (= "dark" @theme) (= "dark" @(action-group/get-action-state app "theme")))
         [@theme (action-group/get-action-state app "theme")])

  (check "qualify names an application's action with app."
         (= "app.add-item" (action/qualify app :add-item)))
  (check "qualify refuses an action that does not exist"
         (= :gi/bad-action (:type (thrown #(action/qualify app :add-iten))))))

;; ---------------------------------------------------------------------------
;; A window's actions, and a button bound by name

(let [w     (app-window/make app)
      ran   (atom 0)
      btn   (button/make-with-label "go")]
  (action/install! w {:close {:accels ["<Control>w"] :on-activate #(swap! ran inc)}})
  (check "a window's actions are win., with accels through its application"
         (and (= "win.close" (action/qualify w :close))
              (= ["<Control>w"] (gtk-app/get-accels-for-action app "win.close")))
         (gtk-app/get-accels-for-action app "win.close"))
  (window/set-child! w btn)
  (actionable/set-action-name! btn (action/qualify w :close))
  (check "a button named after the action is sensitive" (widget/is-sensitive? btn))
  (emit-by-name (gi.object/ptr btn) "clicked")
  (check "clicking it runs the action" (= 1 @ran) @ran))

;; ---------------------------------------------------------------------------
;; A widget's own group

(let [outer (box/make :vertical 0)
      inner (button/make-with-label "delete")
      ran   (atom [])]
  (box/append! outer inner)
  (check "install! with a prefix answers the widget"
         (identical? outer (action/install! outer :todo {:delete {:parameter :string
                                                                  :on-activate #(swap! ran conj %)}})))
  ;; the target first: a name alone would not fit the parameter type
  (actionable/set-action-target-value! inner "milk")
  (actionable/set-action-name! inner (action/qualify :todo :delete))
  (emit-by-name (gi.object/ptr inner) "clicked")
  (check "a button inside the widget reaches the group, with its target"
         (= ["milk"] @ran) @ran)
  (widget/activate-action outer "todo.delete" "bread")
  (check "and so does activate-action on the widget" (= ["milk" "bread"] @ran) @ran))

;; ---------------------------------------------------------------------------
;; Mistakes

(doseq [[label f pred]
        [["an unknown key, with a guess"
          #(action/install! app {:x {:on-activat identity}})
          #(= :on-activate (:did-you-mean %))]
         ["a bad action name" #(action/install! app {"app.x" identity}) #(= :gi/bad-action (:type %))]
         ["a bad parameter type" #(action/install! app {:x {:parameter :integer :on-activate identity}})
          #(= :gi/bad-action (:type %))]
         ["a bad type string" #(action/install! app {:x {:parameter "ii" :on-activate identity}})
          #(= :gi/bad-action (:type %))]
         ["a state with no type to infer" #(action/install! app {:x {:state []}})
          #(= :gi/bad-action (:type %))]
         ["accels on a widget group" #(action/install! (box/make :vertical 0) :p {:x {:accels ["a"] :on-activate identity}})
          #(= :gi/bad-action (:type %))]
         ["accels with a parameter" #(action/install! app {:x {:parameter :int :accels ["<Control>z"] :on-activate identity}})
          #(= :gi/bad-action (:type %))]
         ["a widget without a prefix" #(action/install! (box/make :vertical 0) {:x identity})
          #(re-find #"give a prefix" (:message %))]
         ["a prefix with a dot" #(action/install! (box/make :vertical 0) "a.b" {:x identity})
          #(= :gi/bad-action (:type %))]]]
  (let [e (thrown f)]
    (check (str "refused: " label) (and e (pred e)) e)))
(check "a refused install! adds nothing, even the entries that were fine"
       (do (thrown #(action/install! app {:fine identity :bad {:on-activat identity}}))
           (not (action-group/has-action? app "fine"))))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
