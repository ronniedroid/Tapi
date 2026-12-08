(ns todo
  "Example: a small todo list built on a Gtk.ListView.

      jolt run -m todo

  The model is a Gio.ListStore of Gtk.StringObjects, each holding a todo's
  id; the todos themselves (text, done) live in a Clojure atom. The list
  view only creates as many rows as fit on screen and reuses them while
  scrolling, through a Gtk.SignalListItemFactory:

    setup   builds an empty row (check button, label, delete button) and
            connects its handlers once. They look up the row's current item
            when they run, since the row is reused for other todos.
    bind    fills a row in from a todo.

  Type a todo and press Enter (or +) to add it; tick it to mark it done;
  the trash button deletes it, \"Clear done\" deletes every done todo."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [gi.ownership :as own]
            [adw.application :as adw-app]
            [adw.application-window :as adw-window]
            [adw.header-bar :as header-bar]
            [adw.toolbar-view :as toolbar-view]
            [gio.application :as gio-app]
            [gio.list-model :as list-model]
            [gio.list-store :as list-store]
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
            [gtk.string-object :as string-object]
            [gtk.widget :as widget]
            [gtk.window :as window]))

;; A Gio.ListStore is told the GType of its items when it is made (a number
;; GLib assigns each class at runtime), so it can refuse items of another
;; type. The generated bindings do not expose a type's GType yet: they check
;; types by name internally. So this one line calls the C function GTK
;; provides for it directly. Once the generator emits a public `gtype` per
;; type (GIR names the C function, glib:get-type), this becomes
;; (list-store/make (string-object/gtype)) and the jolt.ffi require goes.
(ffi/defcfn ^:private string-object-type "gtk_string_object_get_type" [] :size_t)

;; ---------------------------------------------------------------------------
;; State: the todos by id, and the store that orders them for the list view

(defonce ^:private todos (atom {}))      ; id -> {:text "..." :done? bool}
(defonce ^:private next-id (atom 0))
(defonce ^:private store (atom nil))     ; Gio.ListStore of StringObject ids
(defonce ^:private on-change (atom (fn [])))

(defn- changed! [] (@on-change))

(defn- add-todo! [text]
  (let [text (str/trim text)]
    (when (seq text)
      (let [id (str (swap! next-id inc))]
        (swap! todos assoc id {:text text :done? false})
        (list-store/append! @store (string-object/make id))
        (changed!)))))

(defn- position-of [id]
  (first (filter #(= id (string-object/string (list-model/get-object @store %)))
                 (range (list-model/n-items @store)))))

(defn- delete-todo! [id]
  (when-let [i (position-of id)]
    (list-store/remove! @store i)
    (swap! todos dissoc id)
    (changed!)))

(defn- clear-done! []
  ;; from the end, so the positions still to visit do not move
  (doseq [i (reverse (range (list-model/n-items @store)))
          :let [id (string-object/string (list-model/get-object @store i))]
          :when (:done? (@todos id))]
    (list-store/remove! @store i)
    (swap! todos dissoc id))
  (changed!))

;; ---------------------------------------------------------------------------
;; Rows

(defn- escape [s]
  (-> s (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;")))

(defn- show-text! [lbl {:keys [text done?]}]
  (label/set-markup! lbl (if done? (str "<s>" (escape text) "</s>") (escape text)))
  (if done?
    (widget/add-css-class! lbl "dim-label")
    (widget/remove-css-class! lbl "dim-label")))

(defn- row-parts
  "The check button, label and delete button of a row built by `setup`."
  [li]
  (let [row   (list-item/child li)
        check (widget/first-child row)
        lbl   (widget/next-sibling check)]
    [check lbl (widget/next-sibling lbl)]))

(defn- item-id
  "The id of the todo the row shows now, or nil while it is unbound."
  [li]
  (some-> (list-item/item li) string-object/string))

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
       (when-let [id (item-id li)]
         (let [done? (check-button/active? self)]
           ;; bind sets the check box too; only a real change counts
           (when (not= done? (:done? (@todos id)))
             (swap! todos assoc-in [id :done?] done?)
             (show-text! lbl (@todos id))
             (changed!))))))
    (button/connect-clicked! trash (fn [_] (some-> (item-id li) delete-todo!)))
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
        todo        (@todos (item-id li))]
    (check-button/set-active! check (:done? todo))
    (show-text! lbl todo)))

;; ---------------------------------------------------------------------------
;; Window

(defn- activate [app]
  (reset! store (list-store/make (string-object-type)))
  (doseq [t ["Try clj-gi" "Write a list view" "Tick this one off"]] (add-todo! t))
  (let [input  (doto (entry/make)
                 (entry/set-placeholder-text! "What needs doing?")
                 (widget/set-hexpand! true))
        add    (doto (button/make-from-icon-name "list-add-symbolic")
                 (widget/add-css-class! "suggested-action")
                 (widget/set-tooltip-text! "Add"))
        submit (fn [_]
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
    (button/connect-clicked! add submit)
    (reset! on-change
            (fn []
              (let [n (count (remove :done? (vals @todos)))]
                (label/set-label! left (str n (if (= 1 n) " item" " items") " left"))
                (widget/set-sensitive! clear (boolean (some :done? (vals @todos)))))))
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
