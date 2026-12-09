(ns it.gtk-classes
  "GObject classes defined in Clojure (tapi.class) with real GTK. Needs a
  display:

      xvfb-run -a jolt run -m it.gtk-classes"
  (:require [jolt.ffi :as ffi]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [gio.list-model :as list-model]
            [gio.list-store :as list-store]
            [gobject.object :as gobject]
            [gtk.label :as label]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn object-new "g_object_new_with_properties" [:size_t :uint :pointer :pointer] :pointer)
(ffi/defcfn value-init "g_value_init" [:pointer :size_t] :pointer)
(ffi/defcfn value-set-string "g_value_set_string" [:pointer :string] :void)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (dotimes [_ 4] (own/collect!)))

(class/defobject Todo
  {:properties {:text  :string
                :done  :boolean
                :votes {:type :int :min 0 :max 100}
                :owner {:type :object :of (label/gtype)}}})

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; GTK reads and writes the atom

(let [t     (class/make Todo {:text "Buy milk"})
      shown (label/make "")]
  (gobject/bind-property t :text shown :label #{:sync-create})
  (check "bind-property shows the state (sync-create reads it)" (= "Buy milk" (label/label shown)))
  (swap! (class/state t) assoc :text "Buy bread")
  (check "a swap! reaches a bound label (notify)" (= "Buy bread" (label/label shown)) (label/label shown))
  (prop/set! t :votes 7)
  (check "prop/set! goes into the atom" (= 7 (:votes @(class/state t))))
  (check "objects as properties: the handle comes back"
         (do (swap! (class/state t) assoc :owner shown) (identical? shown (prop/get t :owner))))
  (check "an object of another type is refused"
         (try (swap! (class/state t) assoc :owner t) false
              (catch Exception e (= :tapi/bad-property-value (:type (ex-data e))))))
  (check "the GType answers to its name and is a GObject"
         (= "ItGtkClassesTodo" (obj/type-name t))))

;; ---------------------------------------------------------------------------
;; Lifetime: the store holds it, the state lives; removed, it is freed

(let [store (list-store/make (class/gtype Todo))
      slot  (atom nil)]
  ((fn []
     (let [t (class/make Todo {:text "kept by the store"})]
       (reset! slot (track (obj/ptr t)))
       ;; the state refers back to its own object, and to the store
       (swap! (class/state t) assoc :self t :store store)
       (list-store/append! store t))))
  (settle!)
  (check "held only by the store, the object lives" (alive? @slot))
  (let [t (list-model/get-item store 0)]
    (check "and its state survived the collections"
           (= "kept by the store" (:text @(class/state t))) @(class/state t)))
  (list-store/remove! store 0)
  (settle!)
  (check "removed from the store, an object whose state refers back to it is freed"
         (not (alive? @slot))))

;; ---------------------------------------------------------------------------
;; An instance made by C, a property set at construction: set_property runs
;; before any handle exists

(let [names (ffi/alloc :pointer)
      v     (ffi/alloc 24)]
  (ffi/write names :pointer (ffi/string->ptr "text"))
  (value-init v 64)   ; G_TYPE_STRING
  (value-set-string v "from C")
  (let [p (object-new (class/gtype Todo) 1 names v)
        t (own/adopt p)]
    (check "made by C, the construction value is in the state"
           (= "from C" (:text @(class/state t))) @(class/state t))
    (check "and the other keys have their defaults"
           (= [false 0] [(:done @(class/state t)) (:votes @(class/state t))]))))

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
