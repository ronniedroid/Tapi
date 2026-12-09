(ns tapi.action
  "Actions declared as data, on an application, a window or any widget:

      (action/install! app
        {:add-item {:accels [\"<Control>n\"] :on-activate #(add-todo!)}
         :zoom     {:parameter :int :on-activate (fn [pct] (zoom! pct))}
         :dark     {:state dark? :on-change (fn [on?] (restyle! on?))}
         :quit     #(gio-app/quit! app)})                ; a function alone: :on-activate

      (action/set-action! btn app :add-item)            ; the button activates it
      (action/set-action! zoom-btn app :zoom 150)       ; with this parameter
      (action/set-enabled! app :add-item false)         ; insensitive everywhere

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

  An installed action is named again by its target and name, and a
  widget's by the widget, its prefix and the name: `(set-action! btn row
  :todo :delete)`. `set-action!`, `set-enabled!` and `qualify` (the name as
  a string, \"app.add-item\", for a menu) all throw for an action that is
  not there, so a name cannot drift from its action.

  Stateful actions keep GLib's defaults when they have no :on-activate:
  activating a boolean one toggles it, and one whose parameter type is its
  state type (a radio choice) takes the parameter as its new state.

  Handlers that throw are reported like any signal handler's (tapi.signal);
  GTK never sees the exception.

  Needs libgio-2.0 and libgtk-4 declared under :jolt/native in deps.edn."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.signal :as signal]
            [tapi.variant :as variant]))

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
(ffi/defcfn ^:private variant-type-dup-string "g_variant_type_dup_string" [:pointer] :pointer)
(ffi/defcfn ^:private action-get-parameter-type "g_action_get_parameter_type" [:pointer] :pointer)
(ffi/defcfn ^:private actionable-set-action-name "gtk_actionable_set_action_name" [:pointer :pointer] :void)
(ffi/defcfn ^:private actionable-set-target-value "gtk_actionable_set_action_target_value"
  [:pointer :pointer] :void)

(def ^:private tc-action-map (obj/type-check :GActionMap "Gio.ActionMap"))
(def ^:private tc-application (obj/type-check :GApplication "Gio.Application"))
(def ^:private tc-gtk-application (obj/type-check :GtkApplication "Gtk.Application"))
(def ^:private tc-app-window (obj/type-check :GtkApplicationWindow "Gtk.ApplicationWindow"))
(def ^:private tc-window (obj/type-check :GtkWindow "Gtk.Window"))
(def ^:private tc-widget (obj/type-check :GtkWidget "Gtk.Widget"))
(def ^:private tc-actionable (obj/type-check :GtkActionable "Gtk.Actionable"))
(def ^:private tc-simple-action (obj/type-check :GSimpleAction "Gio.SimpleAction"))

(def ^:private activate-sig
  (signal/sig {:args [{:ffi :pointer :marshal :variant}] :ret {:ffi :void :marshal :none}}))
(def ^:private notify-sig
  (signal/sig {:args [{:ffi :pointer :marshal :param-name}] :ret {:ffi :void :marshal :none}}))

;; ---------------------------------------------------------------------------
;; Errors

(defn- bad! [msg data]
  (throw (ex-info msg (merge {:type :tapi/bad-action} data))))

(def ^:private spec-keys
  #{:on-activate :parameter :state :state-type :on-change :enabled :accels})

(defn- check-spec! [nm spec]
  (when-not (or (fn? spec) (map? spec))
    (bad! (str "action " nm ": expected a function or a map, got " (pr-str spec))
          {:action nm :value spec}))
  (when (map? spec)
    (doseq [k (keys spec) :when (not (spec-keys k))]
      (let [guess (tapi/did-you-mean (sort spec-keys) (name k))]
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
                   (tapi/gboolean->bool (action-name-is-valid n)))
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
        (tapi/ptr->obj (window-get-application w)))))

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
                                (merge (ex-data e) {:type :tapi/bad-action :action nm}))))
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
;; Widget groups. GTK keeps a widget's groups but cannot answer them, so
;; they are kept here too, by widget pointer, until the widget is destroyed.

(defonce ^:private groups (atom {}))   ; widget pointer -> {prefix group handle}

(def ^:private destroy-sig (signal/sig {:args [] :ret {:ffi :void :marshal :none}}))

(defn- group-of!
  "The group of `widget` (pointer `w`) under `prefix`, made and inserted the
  first time."
  [widget w prefix]
  (or (get-in @groups [w prefix])
      (let [group (own/adopt (simple-action-group-new))]
        (when-not (contains? @groups w)
          (signal/connect! widget "destroy" destroy-sig (fn [_] (swap! groups dissoc w))))
        (swap! groups assoc-in [w prefix] group)
        ;; the widget keeps the group too
        (widget-insert-action-group w prefix (obj/ptr group))
        group)))

;; ---------------------------------------------------------------------------
;; API: installing

(defn- install-into!
  "Adds the actions of `actions` to action map pointer `map-ptr`; `prefix`
  and `app` are for accels (nil when there are none to set)."
  [map-ptr actions prefix app]
  ;; everything is checked and made before anything is added
  (let [made (doall (for [[nm spec] actions] [nm spec (make-action nm spec)]))]
    (doseq [[nm spec action] made]
      (action-map-add map-ptr (obj/ptr action))
      (when-let [accels (when (map? spec) (:accels spec))]
        (tapi/call-with-strv accels
                           #(set-accels-for-action (obj/ptr app) (str prefix "." (action-name nm)) %))))))

(defn- check-accels!
  "Accels need an application to hold them and a prefix to name the action
  by; an action with a parameter would need a target per shortcut."
  [actions prefix app what]
  (doseq [[nm spec] actions
          :let [accels (when (map? spec) (:accels spec))]
          :when (some? accels)]
    (cond
      (not (tapi/strings? accels))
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
  under the same prefix adds to that group."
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
     (when-not (map? actions)
       (bad! (str "install!: actions must be a map of name -> spec, got " (pr-str actions))
             {:value actions}))
     (check-accels! actions nil nil
                    "an application: install the action on the application or its window instead")
     (install-into! (obj/ptr (group-of! widget w n)) actions nil nil)
     widget)))

;; ---------------------------------------------------------------------------
;; Finding an action again

(defn- param-type-of
  "The parameter type string of action pointer `a`, or nil for none."
  [a]
  (let [t (action-get-parameter-type a)]
    (when-not (ffi/null? t) (tapi/take-string (variant-type-dup-string t)))))

(defn- found
  "{:name \"prefix.name\" :action ptr} for action `nm` of an application,
  an application window, or a widget's group under `prefix`; throws when
  there is no such action."
  ([target nm]
   (let [p (obj/checked-ptr target tc-action-map)
         n (action-name nm)]
     (cond
       (nil? p)
       (bad! (str "expected an application or an application window, got "
                  (or (obj/type-name target) (pr-str target))
                  (when (obj/checked-ptr target tc-widget)
                    "; for a widget's actions, give the prefix too"))
             {:value target})
       (nil? (prefix-of target))
       (bad! (str (obj/type-name target) " is neither an application nor an application window,"
                  " so its actions have no prefix")
             {:action nm})
       :else
       (let [a (action-map-lookup p n)]
         (when (ffi/null? a)
           (bad! (str (obj/type-name target) " has no action " (pr-str nm)) {:action nm}))
         {:name (str (prefix-of target) "." n) :action a}))))
  ([widget prefix nm]
   (let [w (obj/checked-ptr widget tc-widget)
         g (when w (get-in @groups [w (action-name prefix)]))
         n (action-name nm)
         a (when g (action-map-lookup (obj/ptr g) n))]
     (cond
       (nil? w) (bad! (str "expected a widget, got " (or (obj/type-name widget) (pr-str widget)))
                      {:value widget})
       (nil? g) (bad! (str (obj/type-name widget) " has no actions installed under "
                           (pr-str prefix))
                      {:prefix prefix})
       (ffi/null? a) (bad! (str (obj/type-name widget) " has no action "
                                (pr-str prefix) " " (pr-str nm))
                           {:prefix prefix :action nm})
       :else {:name (str (action-name prefix) "." n) :action a}))))

(defn- find-by
  "`found` for the arguments of qualify, set-action! and set-enabled!:
  [target name] or [widget prefix name], then at most `n-rest` more, which
  come back with it: [found more]."
  [target args n-rest]
  (let [widget? (and (obj/checked-ptr target tc-widget)
                     (not (obj/checked-ptr target tc-action-map)))
        n-name  (if widget? 2 1)
        [names more] (split-at n-name args)]
    (when (or (< (count names) n-name) (> (count more) n-rest))
      (bad! (if widget?
              "a widget's action is named by the widget, its prefix and the name: (... row :todo :delete)"
              "an application's or a window's action is named by it and the name: (... app :quit)")
            {:value (vec args)}))
    [(apply found target names) more]))

;; ---------------------------------------------------------------------------
;; API: naming, connecting, enabling

(defn qualify
  "The full name of an action, as a button or a menu names it. Throws if
  there is no such action, so a name cannot drift from the action it
  means.

      (qualify app :add-item)        ; => \"app.add-item\"
      (qualify win :close)           ; => \"win.close\"
      (qualify row :todo :delete)    ; => \"todo.delete\", installed on row"
  [target & args]
  (:name (first (find-by target args 0))))

(defn set-action!
  "Connects `widget` (a button, a check button, a switch: any GtkActionable)
  to an action, and answers the widget:

      (set-action! btn app :add-item)
      (set-action! btn app :zoom 150)            ; the parameter it activates with
      (set-action! check app :theme \"dark\")    ; radio: active while the state is \"dark\"
      (set-action! btn row :todo :delete)        ; installed on row under :todo
      (set-action! btn nil)                      ; no action

  The action must exist, and a value is made with the action's parameter
  type (an int 150 for a :int parameter), so it needs no tapi.variant. An
  action with a parameter needs a value; one without takes none."
  [widget target & args]
  (let [w (obj/checked-ptr widget tc-actionable)]
    (when-not w
      (bad! (str "set-action! needs a widget that can have an action (GtkActionable), got "
                 (or (obj/type-name widget) (pr-str widget)))
            {:value widget}))
    (if (nil? target)
      ;; the name first: a target alone does no harm, a name without its target warns
      (do (actionable-set-action-name w 0)
          (actionable-set-target-value w 0))
      (let [[{:keys [name action]} more] (find-by target args 1)
            pt     (param-type-of action)
            value? (seq more)
            value  (first more)]
        (cond
          (and pt (not value?))
          (bad! (str "action " name " takes a parameter of type " pt "; give a value")
                {:action name :parameter-type pt})
          (and value? (nil? pt))
          (bad! (str "action " name " takes no parameter, got " (pr-str value))
                {:action name :value value}))
        ;; the old name off, then the target, then the name: GTK warns about
        ;; any moment where the name and the target do not fit
        (actionable-set-action-name w 0)
        (if pt
          (variant/call-with (try (variant/make pt value)
                                  (catch clojure.lang.ExceptionInfo e
                                    (bad! (str "action " name ": " (ex-message e))
                                          (merge (ex-data e) {:type :tapi/bad-action :action name}))))
                             #(actionable-set-target-value w %))
          (actionable-set-target-value w 0))
        (tapi/call-with-cstring name #(actionable-set-action-name w %))))
    widget))

(defn set-enabled!
  "Enables or disables an action, and answers `target`. A disabled action's
  buttons and menu items are insensitive, and its shortcuts do nothing.

      (set-enabled! app :add-item false)
      (set-enabled! row :todo :delete true)"
  [target & args]
  (let [[{:keys [name action]} more] (find-by target args 1)
        on? (first more)]
    (when-not (seq more)
      (bad! (str "set-enabled! " name ": give true or false") {:action name}))
    (when-not (obj/checked-ptr action tc-simple-action)
      (bad! (str "action " name " was not made by tapi.action (not a GSimpleAction)")
            {:action name}))
    (simple-action-set-enabled action (tapi/->gboolean on?))
    target))
