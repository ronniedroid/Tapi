(ns editor
  "A small text editor: opens, edits and saves UTF-8 text files.

      jolt -A:dev run -m editor [file ...]

  Each window has one document. Ctrl+N opens a new window, Ctrl+O a file,
  Ctrl+S saves, Ctrl+Shift+S saves under a new name, Ctrl+W closes the
  window and Ctrl+Q all of them. A window with unsaved changes asks before
  it closes. Undo and redo are GtkTextView's own (Ctrl+Z, Ctrl+Shift+Z).

  Files are read and written without blocking the window. GTK's
  asynchronous functions come in pairs: `load-contents-async!` takes a
  function to call when it is done, and that calls `load-contents-finish`
  for the result, or the exception.

  The size of the last window is kept in a key file (GKeyFile) in the
  user's configuration folder."
  (:require [tapi.action :as action]
            [tapi.ownership :as own]
            [adw.alert-dialog :as alert]
            [adw.application :as adw-app]
            [adw.application-window :as adw-app-window]
            [adw.header-bar :as header-bar]
            [adw.toast :as toast]
            [adw.toast-overlay :as toast-overlay]
            [adw.toolbar-view :as toolbar-view]
            [adw.window-title :as window-title]
            [gio.application :as gio-app]
            [gio.file :as file]
            [glib.functions.utils :as utils]
            [glib.key-file :as key-file]
            [gtk.application :as gtk-app]
            [gtk.button :as button]
            [gtk.file-dialog :as file-dialog]
            [gtk.scrolled-window :as scrolled]
            [gtk.text-buffer :as buffer]
            [gtk.text-view :as view]
            [gtk.widget :as widget]
            [gtk.window :as window]))

;; ---------------------------------------------------------------------------
;; Text and files

(defn decode
  "The text of UTF-8 `contents` (a byte-array). Throws for anything else:
  shown with replacement characters, it would be saved damaged."
  [contents]
  (let [text (String. ^bytes contents "UTF-8")]
    (when-not (java.util.Arrays/equals ^bytes contents (.getBytes text "UTF-8"))
      (throw (ex-info "This is not a UTF-8 text file" {:type ::not-text})))
    (when (some zero? contents)
      (throw (ex-info "This is not a text file" {:type ::not-text})))
    text))

(defn load-text!
  "Reads `f`, then calls (done text) or (failed exception)."
  [f done failed]
  (file/load-contents-async! f
    (fn [f result]
      (when-let [text (try
                        (let [[_ contents _etag] (file/load-contents-finish f result)]
                          (decode contents))
                        (catch Exception e (failed e) nil))]
        (done text)))))

(defn save-text!
  "Writes `text` to `f`, then calls (done) or (failed exception)."
  [f text done failed]
  (file/replace-contents-async! f text nil false #{}
    (fn [f result]
      (when (try (file/replace-contents-finish f result) true
                 (catch Exception e (failed e) false))
        (done)))))

;; ---------------------------------------------------------------------------
;; The window's size, in a key file

(defn- settings-file []
  (str (utils/user-config-dir) "/tapi-editor.ini"))

(defn- saved-size []
  (let [k (key-file/make)]
    (try
      (key-file/load-from-file k (settings-file) #{})
      [(key-file/get-integer k "window" "width") (key-file/get-integer k "window" "height")]
      (catch Exception _ [720 560]))))      ; none yet

(defn- save-size! [win]
  (let [[width height] (window/get-default-size win)]
    (try
      (doto (key-file/make)
        (key-file/set-integer! "window" "width" width)
        (key-file/set-integer! "window" "height" height)
        (key-file/save-to-file (settings-file)))
      (catch Exception e (println "The window's size was not saved:" (ex-message e))))))

;; ---------------------------------------------------------------------------
;; A document: {:win :buffer :title :toasts
;;              :file    an atom: where it is saved, nil until it is
;;              :saving  an atom: nil, or while a save runs :saving, or
;;                       :then-close when the window was closed meanwhile}

(defn text [{:keys [buffer]}]
  (let [[start end] (buffer/get-bounds buffer)]
    (buffer/get-text buffer start end true)))

(defn- document-name [doc]
  (if-let [f @(:file doc)] (file/basename f) "Untitled"))

(defn- show-title! [{:keys [win title buffer file] :as doc}]
  (let [shown (str (when (buffer/modified? buffer) "• ") (document-name doc))]
    (window-title/set-title! title shown)
    (window-title/set-subtitle! title (or (some-> @file file/parent file/path) ""))
    (window/set-title! win shown)))          ; for the task switcher

(defn- tell! [doc message]
  (toast-overlay/add-toast! (:toasts doc) (toast/make message)))

(defn open-in!
  "Shows `f` in `doc`, replacing what it has."
  [{:keys [buffer file] :as doc} f]
  (load-text! f
    (fn [text]
      (reset! file f)
      ;; not something Ctrl+Z may take back
      (doto buffer
        (buffer/begin-irreversible-action!)
        (buffer/set-text! text -1)
        (buffer/end-irreversible-action!)
        (buffer/place-cursor! (buffer/get-start-iter buffer))
        (buffer/set-modified! false))
      (show-title! doc))
    (fn [e] (tell! doc (str "Could not open " (file/basename f) ": " (ex-message e))))))

(defn save-as!
  "Saves `doc` to `f`, then calls `saved`."
  [{:keys [win buffer file saving] :as doc} f saved]
  ;; before the write, not after: what is typed meanwhile is unsaved
  (let [contents (text doc)]
    (buffer/set-modified! buffer false)
    (reset! saving :saving)
    (save-text! f contents
      (fn []
        (let [[was] (reset-vals! saving nil)]
          (reset! file f)
          (show-title! doc)
          (saved)
          (when (= :then-close was) (window/close! win))))
      (fn [e]
        (reset! saving nil)
        (buffer/set-modified! buffer true)
        (tell! doc (str "Could not save: " (ex-message e)))))))

;; ---------------------------------------------------------------------------
;; Dialogs

(defn- chosen
  "The file a dialog answered, or nil when it was dismissed, which GTK
  reports as an error."
  [finish dialog result]
  (try (finish dialog result)
       (catch Exception e
         (when-not (= "gtk-dialog-error-quark" (:domain (ex-data e))) (throw e)))))

(defn- ask-where-to-save! [{:keys [win] :as doc} saved]
  (doto (file-dialog/make)
    (file-dialog/set-initial-name! (if @(:file doc) (document-name doc) "Untitled.txt"))
    (file-dialog/save! win (fn [dialog result]
                             (when-let [f (chosen file-dialog/save-finish dialog result)]
                               (save-as! doc f saved))))))

(defn- save! [doc saved]
  (if-let [f @(:file doc)]
    (save-as! doc f saved)
    (ask-where-to-save! doc saved)))

(defn- ask-before-closing! [{:keys [win] :as doc}]
  (doto (alert/make "Save Changes?"
                    (str "“" (document-name doc) "” has changes that will be lost if you do not save them."))
    (alert/add-response! "cancel" "Cancel")
    (alert/add-response! "discard" "Discard")
    (alert/add-response! "save" "Save")
    (alert/set-response-appearance! "discard" :destructive)
    (alert/set-response-appearance! "save" :suggested)
    (alert/set-default-response! "save")
    (alert/set-close-response! "cancel")      ; Escape
    (alert/choose! win (fn [dialog result]
                         (case (alert/choose-finish dialog result)
                           "save"    (save! doc #(window/destroy! win))
                           "discard" (window/destroy! win)
                           nil)))))

;; ---------------------------------------------------------------------------
;; A window

(declare new-window!)

(defn- untouched? [{:keys [buffer file]}]
  (and (nil? @file) (not (buffer/modified? buffer))))

(defn- ask-what-to-open! [app {:keys [win] :as doc}]
  (doto (file-dialog/make)
    (file-dialog/open! win (fn [dialog result]
                             (when-let [f (chosen file-dialog/open-finish dialog result)]
                               (open-in! (if (untouched? doc) doc (new-window! app)) f))))))

(defn- tool-button [win icon tooltip action-name]
  (doto (button/make-from-icon-name icon)
    (widget/set-tooltip-text! tooltip)
    (action/set-action! win action-name)))

(defn- close-request!
  "Whether the window of `doc` must stay open for now: GTK asks before it
  closes one."
  [{:keys [win buffer saving] :as doc}]
  (save-size! win)
  (cond
    @saving                   (do (reset! saving :then-close) true)
    (buffer/modified? buffer) (do (ask-before-closing! doc) true)
    :else                     false))

(defn new-window!
  "Opens a window with an empty document, and answers the document."
  [app]
  (let [[width height] (saved-size)
        text-view (doto (view/make)
                    (view/set-monospace! true)
                    (view/set-wrap-mode! :word-char)
                    (view/set-left-margin! 12)
                    (view/set-right-margin! 12)
                    (view/set-top-margin! 12)
                    (view/set-bottom-margin! 12))
        title  (window-title/make "" "")
        toasts (doto (toast-overlay/make)
                 (toast-overlay/set-child! (doto (scrolled/make)
                                             (scrolled/set-child! text-view))))
        win    (adw-app-window/make app)
        doc    {:win win :buffer (view/buffer text-view) :title title :toasts toasts
                :file (atom nil) :saving (atom nil)}]
    (action/install! win
      {:open    {:accels ["<Control>o"]        :on-activate #(ask-what-to-open! app doc)}
       :save    {:accels ["<Control>s"]        :on-activate #(save! doc (fn []))}
       :save-as {:accels ["<Control><Shift>s"] :on-activate #(ask-where-to-save! doc (fn []))}
       :close   {:accels ["<Control>w"]        :on-activate #(window/close! win)}})
    (buffer/connect-modified-changed! (:buffer doc) (fn [_] (show-title! doc)))
    (window/connect-close-request! win (fn [_] (close-request! doc)))
    (doto win
      (adw-app-window/set-content! (doto (toolbar-view/make)
                                     (toolbar-view/add-top-bar!
                                      (doto (header-bar/make)
                                        (header-bar/set-title-widget! title)
                                        (header-bar/pack-start! (tool-button win "document-open-symbolic" "Open (Ctrl+O)" :open))
                                        (header-bar/pack-end! (tool-button win "document-save-symbolic" "Save (Ctrl+S)" :save))))
                                     (toolbar-view/set-content! toasts)))
      (window/set-default-size! width height))
    (show-title! doc)
    (window/present! win)
    (widget/grab-focus text-view)
    doc))

;; ---------------------------------------------------------------------------
;; The application

(defn- start-up! [app]
  (action/install! app
    {:new  {:accels ["<Control>n"] :on-activate #(new-window! app)}
     ;; each window asks for its own changes; the last one closed ends the application
     :quit {:accels ["<Control>q"] :on-activate #(run! window/close! (gtk-app/windows app))}}))

(defn make-app
  "`flags` besides :handles-open, with which GApplication hands the files
  of the command line, or a file manager, to the `open` signal."
  [flags]
  (doto (adw-app/make "org.cljgi.Editor" (conj flags :handles-open))
    (gio-app/connect-startup! start-up!)
    (gio-app/connect-activate! (fn [app] (new-window! app)))
    (gio-app/connect-open! (fn [app files _hint]
                             (doseq [f files] (open-in! (new-window! app) f))))))

(defn -main [& args]
  (let [status (gio-app/run (make-app #{}) (cons "editor" args))]
    (own/shutdown!)
    (System/exit status)))
