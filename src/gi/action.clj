(ns gi.action
  "Actions declared as data, on an application, a window or any widget:

      (action/install! app
        {:add-item {:accels [\"<Control>n\"] :on-activate #(add-todo!)}
         :zoom     {:parameter :int :on-activate (fn [pct] (zoom! pct))}
         :dark     {:state dark? :on-change (fn [on?] (restyle! on?))}
         :quit     #(gio-app/quit! app)})                ; a function alone: :on-activate

      (actionable/set-action-name! btn (action/qualify app :add-item))   ; \"app.add-item\"

  `install!` adds one GSimpleAction per entry and answers its target. The
  target says the prefix that buttons and menus use:

      a GApplication              app.
      a GtkApplicationWindow      win.   (an Adw.ApplicationWindow is one)
      any other GActionMap        (no prefix of its own; give names in full)
      any widget, with a prefix   (install! widget :todo {...}): a group of
                                  its own, which the widget and everything
                                  inside it can activate as todo.<name>

  An entry is a function (what activation runs) or a map:

      :on-activate  run on activation: (f) for an action with no parameter,
                    (f value) with its Clojure value for one with a parameter
      :parameter    the parameter's type: :boolean :string :int :uint :int64
                    :uint64 :double, or any GVariant type string (\"(si)\")
      :state        makes the action stateful: its first state, a value or
                    an atom. An atom and the action stay in step both ways:
                    swap!ing it sets the action's state, and a change GTK
                    asks for (a toggle, a radio choice) is reset! into it,
                    so the atom's validator can refuse one.
      :state-type   the state's type, as :parameter; by default the
                    parameter's type, else inferred from the first state
      :on-change    (f value) after the state changes, from either side
      :enabled      false makes the action insensitive (default true)
      :accels       shortcuts, [\"<Control>n\"], for an application or a
                    window that belongs to one; actions without a parameter

  Stateful actions keep GLib's defaults when they have no :on-activate:
  activating a boolean one toggles it, and one whose parameter type is its
  state type (a radio choice) takes the parameter as its new state.

  Handlers that throw are reported like any signal handler's (gi.signal);
  GTK never sees the exception.

  Needs libgio-2.0 and libgtk-4 declared under :jolt/native in deps.edn."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [gi.core :as gi]
            [gi.object :as obj]
            [gi.ownership :as own]
            [gi.signal :as signal]
            [gi.variant :as variant]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private simple-action-new "g_simple_action_new" [:string :pointer] :pointer)
(ffi/defcfn ^:private simple-action-new-stateful "g_simple_action_new_stateful"
  [:string :pointer :pointer] :pointer)
(ffi/defcfn ^:private simple-action-set-state "g_simple_action_set_state" [:pointer :pointer] :void)
(ffi/defcfn ^:private simple-action-set-enabled "g_simple_action_set_enabled" [:pointer :int] :void)
(ffi/defcfn ^:private simple-action-group-new "g_simple_action_group_new" [] :pointer)
(ffi/defcfn ^:private action-get-state "g_action_get_state" [:pointer] :pointer)
(ffi/defcfn ^:private action-name-is-valid "g_action_name_is_valid" [:string] :int)
(ffi/defcfn ^:private action-map-add "g_action_map_add_action" [:pointer :pointer] :void)
(ffi/defcfn ^:private action-map-lookup "g_action_map_lookup_action" [:pointer :string] :pointer)
(ffi/defcfn ^:private widget-insert-action-group "gtk_widget_insert_action_group"
  [:pointer :string :pointer] :void)
(ffi/defcfn ^:private window-get-application "gtk_window_get_application" [:pointer] :pointer)
(ffi/defcfn ^:private set-accels-for-action "gtk_application_set_accels_for_action"
  [:pointer :string :pointer] :void)
(ffi/defcfn ^:private variant-type-new "g_variant_type_new" [:string] :pointer)
(ffi/defcfn ^:private variant-type-free "g_variant_type_free" [:pointer] :void)

(def ^:private tc-action-map (obj/type-check :GActionMap "Gio.ActionMap"))
(def ^:private tc-application (obj/type-check :GApplication "Gio.Application"))
(def ^:private tc-gtk-application (obj/type-check :GtkApplication "Gtk.Application"))
(def ^:private tc-app-window (obj/type-check :GtkApplicationWindow "Gtk.ApplicationWindow"))
(def ^:private tc-window (obj/type-check :GtkWindow "Gtk.Window"))
(def ^:private tc-widget (obj/type-check :GtkWidget "Gtk.Widget"))

(def ^:private activate-sig
  (signal/sig {:args [{:ffi :pointer :marshal :variant}] :ret {:ffi :void :marshal :none}}))
(def ^:private notify-sig
  (signal/sig {:args [{:ffi :pointer :marshal :param-name}] :ret {:ffi :void :marshal :none}}))

;; ---------------------------------------------------------------------------
;; Errors

(defn- bad! [msg data]
  (throw (ex-info msg (merge {:type :gi/bad-action} data))))

(def ^:private spec-keys
  #{:on-activate :parameter :state :state-type :on-change :enabled :accels})

(defn- check-spec! [nm spec]
  (when-not (or (fn? spec) (map? spec))
    (bad! (str "action " nm ": expected a function or a map, got " (pr-str spec))
          {:action nm :value spec}))
  (when (map? spec)
    (doseq [k (keys spec) :when (not (spec-keys k))]
      (let [guess (gi/did-you-mean (sort spec-keys) (name k))]
        (bad! (str "action " nm ": unknown key " k
                   (when guess (str "; did you mean " guess "?")))
              (cond-> {:action nm :key k} guess (assoc :did-you-mean guess)))))
    (doseq [k [:on-activate :on-change]
            :let [f (get spec k)] :when (and (some? f) (not (fn? f)))]
      (bad! (str "action " nm ": " k " must be a function, got " (pr-str f))
            {:action nm :key k :value f}))))

;; ---------------------------------------------------------------------------
;; Types and names

(def ^:private type-keywords
  {:boolean "b" :string "s" :int "i" :uint "u" :int64 "x" :uint64 "t" :double "d"})

(defn- type-string
  "A GVariant type string from a keyword in `type-keywords` or a string."
  [nm k t]
  (cond
    (nil? t)    nil
    (string? t) (try (variant/check-type! t)
                     (catch clojure.lang.ExceptionInfo e
                       (bad! (str "action " nm ": " k " " (ex-message e))
                             {:action nm :key k :value t})))
    :else (or (type-keywords t)
              (bad! (str "action " nm ": " k " must be a GVariant type string or one of "
                         (str/join " " (sort (keys type-keywords))) ", got " (pr-str t))
                    {:action nm :key k :value t}))))

(defn- action-name
  "The name string of keyword or string `k`. GIO allows dots in a name, but
  they would read as a prefix (app.x.y), so they are refused here."
  [k]
  (let [n (if (keyword? k) (subs (str k) 1) k)]
    (when-not (and (string? n) (not (str/includes? n "."))
                   (gi/gboolean->bool (action-name-is-valid n)))
      (bad! (str "Not an action name: " (pr-str k)
                 " (letters, digits and '-'; no prefix like \"app.\")")
            {:action k}))
    n))

(defn- prefix-of
  "The prefix buttons use for the actions of action map `target`, or nil."
  [target]
  (cond
    (obj/checked-ptr target tc-application) "app"
    (obj/checked-ptr target tc-app-window)  "win"))

(defn- application-of
  "The GtkApplication whose accels reach `target`'s actions, or nil."
  [target]
  (or (when (obj/checked-ptr target tc-gtk-application) target)
      (when-let [w (obj/checked-ptr target tc-window)]
        (gi/ptr->obj (window-get-application w)))))

;; ---------------------------------------------------------------------------
;; One action

(defn- with-variant-type [t f]
  (if (nil? t)
    (f 0)
    (let [vt (variant-type-new t)]
      (try (f vt) (finally (variant-type-free vt))))))

(defn- new-action
  "A handle for a new GSimpleAction named `n`."
  [n param-type state-type first-state]
  (own/adopt
   (with-variant-type param-type
     (fn [pt]
       (if (some? state-type)
         ;; the constructor sinks the floating state
         (simple-action-new-stateful n pt (variant/floating state-type first-state))
         (simple-action-new n pt))))))

(defn- sync-atom!
  "Keeps atom `a` and the state of `action` in step. GTK's requests are
  reset! into the atom; the atom's changes become the action's state. The
  watch holds the action weakly, and goes when the action has."
  [action a state-type]
  (let [ref (java.lang.ref.WeakReference. action)
        key [::state (obj/id action)]]
    (add-watch a key
               (fn [k a _ new]
                 (if-let [act (.get ref)]
                   (variant/call-with (variant/make state-type new)
                                      #(simple-action-set-state (obj/ptr act) %))
                   (remove-watch a k))))
    ;; GTK asks (a toggle, a radio choice): the atom decides, through its
    ;; validator; a refusal leaves both as they were
    (signal/connect! action "change-state" activate-sig
                     (fn [_ v]
                       (let [x  @v
                             ok (get-validator a)]
                         (when (or (nil? ok) (ok x))
                           (reset! a x)))))))

(defn- make-action
  "A GSimpleAction for entry `nm` -> `spec`, connected as the spec says."
  [nm spec]
  (check-spec! nm spec)
  (let [spec       (if (fn? spec) {:on-activate spec} spec)
        {:keys [on-activate on-change state enabled]} spec
        n          (action-name nm)
        param-type (type-string nm :parameter (:parameter spec))
        atom?      (instance? clojure.lang.IAtom state)
        first-st   (if atom? @state state)
        stateful?  (contains? spec :state)
        state-type (when stateful?
                     (or (type-string nm :state-type (:state-type spec)) param-type))
        ;; a state that does not fit its type, or has none to infer, is a
        ;; mistake in the spec: say which action
        action     (try (let [st (when stateful?
                                   (or state-type (variant/type-string (variant/make first-st))))]
                          (new-action n param-type st first-st))
                        (catch clojure.lang.ExceptionInfo e
                          (bad! (str "action " nm ": " (ex-message e))
                                (merge (ex-data e) {:type :gi/bad-action :action nm}))))
        state-type (when stateful? (variant/type-string (variant/take (action-get-state (obj/ptr action)))))]
    (when (some? on-activate)
      (signal/connect! action "activate" activate-sig
                       (if param-type
                         (fn [_ v] (on-activate (variant/value v)))
                         (fn [_ _] (on-activate)))))
    (when atom? (sync-atom! action state state-type))
    (when (some? on-change)
      (signal/connect! action "notify::state" notify-sig
                       (fn [self _]
                         (on-change (variant/value (variant/take (action-get-state (obj/ptr self))))))))
    (when (false? enabled) (simple-action-set-enabled (obj/ptr action) 0))
    action))

;; ---------------------------------------------------------------------------
;; API

(defn- install-into!
  "Adds the actions of `actions` to action map pointer `map-ptr`; `prefix`
  and `app` are for accels (nil when there are none to set)."
  [map-ptr actions prefix app]
  ;; everything is checked and made before anything is added
  (let [made (doall (for [[nm spec] actions] [nm spec (make-action nm spec)]))]
    (doseq [[nm spec action] made]
      (action-map-add map-ptr (obj/ptr action))
      (when-let [accels (when (map? spec) (:accels spec))]
        (gi/call-with-strv accels
                           #(set-accels-for-action (obj/ptr app) (str prefix "." (action-name nm)) %))))))

(defn- check-accels!
  "Accels need an application to hold them and a prefix to name the action
  by; an action with a parameter would need a target per shortcut."
  [actions prefix app what]
  (doseq [[nm spec] actions
          :let [accels (when (map? spec) (:accels spec))]
          :when (some? accels)]
    (cond
      (not (gi/strings? accels))
      (bad! (str "action " nm ": :accels must be a collection of strings, got " (pr-str accels))
            {:action nm :key :accels :value accels})
      (some? (:parameter spec))
      (bad! (str "action " nm ": :accels for an action with a parameter is not supported;"
                 " give it a parameterless action")
            {:action nm :key :accels})
      (or (nil? app) (nil? prefix))
      (bad! (str "action " nm ": :accels need " what)
            {:action nm :key :accels}))))

(defn install!
  "Adds the actions `actions` (a map of name -> function or spec, see the
  namespace doc) to `target`, and answers `target`.

  With two arguments `target` is an action map: an application or an
  application window. With three it is any widget, and the actions form a
  group of their own under `prefix` (a keyword or string): installing again
  under the same prefix replaces that group."
  ([target actions]
   (let [p (obj/checked-ptr target tc-action-map)]
     (when-not p
       (bad! (str "install! needs an action map (an application or an application window), got "
                  (or (obj/type-name target) (pr-str target))
                  (when (obj/checked-ptr target tc-widget)
                    "; for another widget, give a prefix: (install! widget :prefix actions)"))
             {:value target}))
     (when-not (map? actions)
       (bad! (str "install!: actions must be a map of name -> spec, got " (pr-str actions))
             {:value actions}))
     (let [prefix (prefix-of target)
           app    (application-of target)]
       (check-accels! actions prefix app
                      "an application, or a window that belongs to one (set its application first)")
       (install-into! p actions prefix app))
     target))
  ([widget prefix actions]
   (let [w (obj/checked-ptr widget tc-widget)
         n (action-name prefix)]
     (when-not w
       (bad! (str "install! with a prefix needs a widget, got "
                  (or (obj/type-name widget) (pr-str widget)))
             {:value widget}))
     (when (str/includes? n ".")
       (bad! (str "Not an action prefix: " (pr-str prefix) " (no dots)") {:prefix prefix}))
     (when-not (map? actions)
       (bad! (str "install!: actions must be a map of name -> spec, got " (pr-str actions))
             {:value actions}))
     (check-accels! actions nil nil
                    "an application: install the action on the application or its window instead")
     (let [group (own/adopt (simple-action-group-new))]
       (install-into! (obj/ptr group) actions nil nil)
       ;; the widget keeps the group
       (widget-insert-action-group w n (obj/ptr group)))
     widget)))

(defn qualify
  "The full name of action `nm` as a button or menu names it.

      (qualify app :add-item)   ; => \"app.add-item\"
      (qualify win :close)      ; => \"win.close\"
      (qualify :todo :delete)   ; => \"todo.delete\"

  Given an application or application window, throws if it has no such
  action, so a name cannot drift from the action it means. Given a prefix
  (a keyword or string, for actions installed on a widget), the name is
  not checked: a widget's groups cannot be looked up."
  [target nm]
  (if (or (keyword? target) (string? target))
    (str (action-name target) "." (action-name nm))
    (let [p      (obj/checked-ptr target tc-action-map)
          n      (action-name nm)
          prefix (when p (prefix-of target))]
      (cond
        (nil? p)
        (bad! (str "qualify needs an action map or a prefix, got "
                   (or (obj/type-name target) (pr-str target)))
              {:value target})
        (ffi/null? (action-map-lookup p n))
        (bad! (str (obj/type-name target) " has no action " (pr-str nm)) {:action nm})
        (nil? prefix)
        (bad! (str (obj/type-name target) " is neither an application nor an application window,"
                   " so its actions have no prefix")
              {:action nm})
        :else (str prefix "." n)))))
