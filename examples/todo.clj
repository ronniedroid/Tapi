(ns todo
  "Example: a small todo list built on a Gtk.ListView.

      jolt run -m todo

  Each todo is an instance of Todo, a GObject class defined here with
  gi.class: GTK sees its properties (text, done), and Clojure keeps them in
  an atom, `(class/state todo)`. The model is a Gio.ListStore of todos. The
  list view only creates as many rows as fit on screen and reuses them
  while scrolling, through a Gtk.SignalListItemFactory:

    setup   builds an empty row (check button, label, delete button) and
            connects its handlers once. They look up the row's current item
            when they run, since the row is reused for other todos.
    bind    fills a row in from a todo.

  Type a todo and press Enter, + or Ctrl+N to add it (+ and Ctrl+N go
  through the app.add-item action); tick it to mark it done;
  the trash button deletes it, \"Clear done\" deletes every done todo."
  (:require [clojure.string :as str]
            [gi.class :as class]
            [gi.ownership :as own]
            [adw.application :as adw-app]
            [adw.application-window :as adw-window]
            [adw.header-bar :as header-bar]
            [adw.toolbar-view :as toolbar-view]
            [gio.application :as gio-app]
            [gio.list-model :as list-model]
            [gio.list-store :as list-store]
            [gio.action-map :as action-map]
            [gio.simple-action :as action]
            [gtk.application :as gtk-app]
            [gtk.actionable :as actionable]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.check-button :as check-button]
            [gtk.editable :as editable]
            [gtk.entry :as entry]
            [gtk.label :as label]
            [gtk.list-item :as list-item]
            [gtk.list-view :as list-view]
            [gtk.no-selection :as no-selection]
            [gtk.scrolled-window :as scrolled-window]
            [gtk.signal-list-item-factory :as factory]
            [gtk.widget :as widget]
            [gtk.window :as window]))

(defn- add-action!
  "Adds a parameterless action `name` to `app`, running (f) when activated,
  with `accels` as its shortcuts. Returns the action."
  [app name accels f]
  (let [a (doto (action/make name nil)                     ; nil: no parameter
            (action/connect-activate! (fn [_ _param] (f))))]
    (action-map/add-action! app a)                          ; Gtk.Application is a GActionMap
    (gtk-app/set-accels-for-action! app (str "app." name) accels)
    a))

;; ---------------------------------------------------------------------------
;; Model: todos, in a store that orders them for the list view

(class/defobject Todo
  "A todo: GTK sees :text and :done as properties; Clojure, as an atom."
  {:properties {:text :string
                :done :boolean}})

(defonce ^:private store (atom nil))     ; Gio.ListStore of Todos
(defonce ^:private on-change (atom (fn [])))

(defn- changed! [] (@on-change))

(defn- todos [] (map #(list-model/get-item @store %) (range (list-model/n-items @store))))

(defn- add-todo! [text]
  (let [text (str/trim text)]
    (when (seq text)
      (list-store/append! @store (class/make Todo {:text text}))
      (changed!))))

(defn- delete-todo! [todo]
  (let [[found? i] (list-store/find @store todo)]
    (when found?
      (list-store/remove! @store i)
      (changed!))))

(defn- clear-done! []
  ;; from the end, so the positions still to visit do not move
  (doseq [i (reverse (range (list-model/n-items @store)))
          :when (:done @(class/state (list-model/get-item @store i)))]
    (list-store/remove! @store i))
  (changed!))

;; ---------------------------------------------------------------------------
;; Rows

(defn- escape [s]
  (-> s (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;")))

(defn- show-text! [lbl {:keys [text done]}]
  (label/set-markup! lbl (if done (str "<s>" (escape text) "</s>") (escape text)))
  (if done
    (widget/add-css-class! lbl "dim-label")
    (widget/remove-css-class! lbl "dim-label")))

(defn- row-parts
  "The check button, label and delete button of a row built by `setup`."
  [li]
  (let [row   (list-item/child li)
        check (widget/first-child row)
        lbl   (widget/next-sibling check)]
    [check lbl (widget/next-sibling lbl)]))

(defn- setup [_ li]
  (let [check (check-button/make)
        lbl   (doto (label/make "")
                (label/set-xalign! 0)
                (widget/set-hexpand! true))
        trash (doto (button/make-from-icon-name "user-trash-symbolic")
                (widget/add-css-class! "flat")
                (widget/set-tooltip-text! "Delete"))]
    (check-button/connect-toggled!
     check
     (fn [self]
       ;; the todo the row shows now (rows are reused), nil while unbound
       (when-let [todo (list-item/item li)]
         (let [done (check-button/active? self)]
           ;; bind sets the check box too; only a real change counts
           (when (not= done (:done @(class/state todo)))
             (swap! (class/state todo) assoc :done done)
             (show-text! lbl @(class/state todo))
             (changed!))))))
    (button/connect-clicked! trash (fn [_] (some-> (list-item/item li) delete-todo!)))
    (list-item/set-child! li (doto (box/make :horizontal 12)
                               (widget/set-margin-start! 12)
                               (widget/set-margin-end! 6)
                               (widget/set-margin-top! 6)
                               (widget/set-margin-bottom! 6)
                               (box/append! check)
                               (box/append! lbl)
                               (box/append! trash)))))

(defn- bind [_ li]
  (let [[check lbl] (row-parts li)
        todo        @(class/state (list-item/item li))]
    (check-button/set-active! check (:done todo))
    (show-text! lbl todo)))

;; ---------------------------------------------------------------------------
;; Window

(defn- activate [app]
  ;; a list store is told the type of its items (a GType, the number GLib
  ;; gives each class at runtime) and refuses others
  (reset! store (list-store/make (class/gtype Todo)))
  (doseq [t ["Try clj-gi" "Write a list view" "Tick this one off"]] (add-todo! t))
  (let [input  (doto (entry/make)
                 (entry/set-placeholder-text! "What needs doing?")
                 (widget/set-hexpand! true))
        add    (doto (button/make-from-icon-name "list-add-symbolic")
                 (widget/add-css-class! "suggested-action")
                 (widget/set-tooltip-text! "Add")
                 (actionable/set-action-name! "app.add-item"))
        submit (fn [& _]
                 (add-todo! (editable/text input))
                 (editable/set-text! input ""))
        items  (doto (factory/make)
                 (factory/connect-setup! setup)
                 (factory/connect-bind! bind))
        view   (doto (list-view/make (no-selection/make @store) items)
                 (widget/add-css-class! "boxed-list")
                 (list-view/set-show-separators! true))
        left   (doto (label/make "") (label/set-xalign! 0) (widget/set-hexpand! true)
                     (widget/add-css-class! "dim-label"))
        clear  (doto (button/make-with-label "Clear done")
                 (widget/add-css-class! "flat")
                 (button/connect-clicked! (fn [_] (clear-done!))))]
    (entry/connect-activate! input submit)
    (add-action! app "add-item" ["<Control>n"] submit)
    (reset! on-change
            (fn []
              (let [states (map (comp deref class/state) (todos))
                    n      (count (remove :done states))]
                (label/set-label! left (str n (if (= 1 n) " item" " items") " left"))
                (widget/set-sensitive! clear (boolean (some :done states))))))
    (changed!)
    (doto (adw-window/make app)
      (adw-window/set-content!
       (doto (toolbar-view/make)
         (toolbar-view/add-top-bar! (header-bar/make))
         (toolbar-view/set-content!
          (doto (box/make :vertical 12)
            (widget/set-margin-start! 12)
            (widget/set-margin-end! 12)
            (widget/set-margin-top! 6)
            (widget/set-margin-bottom! 12)
            (box/append! (doto (box/make :horizontal 6)
                           (box/append! input)
                           (box/append! add)))
            (box/append! (doto (scrolled-window/make)
                           (widget/set-vexpand! true)
                           (scrolled-window/set-child! view)))
            (box/append! (doto (box/make :horizontal 6)
                           (box/append! left)
                           (box/append! clear)))))))
      (window/set-title! "Todo")
      (window/set-default-size! 420 520)
      (window/present!))))

(defn -main [& args]
  (let [app    (doto (adw-app/make "org.cljgi.Todo" #{})
                 (gio-app/connect-activate! activate))
        status (gio-app/run app (cons "todo" args))]
    (own/shutdown!)
    (System/exit status)))
