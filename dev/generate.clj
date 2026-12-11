(ns generate
  "Generate binding namespaces into ./generated.

      jolt -A:dev run -m generate Gtk Button Window

  First argument is the GIR namespace, the rest are type names, or groups
  of the namespace's free functions (those of no type), grouped by C
  header: `functions.main` for one group, `functions` for all of them.

      jolt -A:dev run -m generate GLib functions.main   ; -> glib.functions.main"
  (:require [tapi.gir :as gir]
            [tapi.gen :as gen]
            [tapi.names :as names]
            [tapi.types :as types]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [jolt.ffi :as ffi]))

(def dirs ["/usr/share/gir-1.0/" "/usr/lib/x86_64-linux-gnu/gir-1.0/"])

(def dependencies
  ["GLib-2.0" "GObject-2.0" "Gio-2.0" "GModule-2.0" "cairo-1.0" "Graphene-1.0"
   "HarfBuzz-0.0" "Pango-1.0" "GdkPixbuf-2.0" "PangoCairo-1.0" "Gdk-4.0" "Gsk-4.0" "Gtk-4.0" "Adw-1"])

(defn- load-gir [n]
  (some (fn [d] (try (gir/parse-file (str d n ".gir")) (catch Exception _ nil))) dirs))

(ffi/defcfn ^:private c-mkdir "mkdir" [:string :int] :int)

(defn- mkdir-p!
  "Creates each directory along `dir`; existing ones are fine."
  [dir]
  (reduce (fn [acc seg]
            (let [p (if acc (str acc "/" seg) seg)]
              (c-mkdir p 0755)
              p))
          nil
          (remove str/blank? (str/split dir #"/"))))

(defn- write-file! [path text]
  (mkdir-p! (subs path 0 (str/last-index-of path "/")))
  (spit path text))

(defn- package-version
  "The installed release of a pkg-config package, or nil."
  [pkg]
  (when pkg
    (try
      (let [{:keys [exit out]} (sh/sh "pkg-config" "--modversion" pkg)]
        (when (zero? exit) (str/trim out)))
      (catch Exception _ nil))))

(defn- target-path [clj-ns]
  (str "generated/" (-> clj-ns
                        (str/replace "-" "_")   ; gtk.constraint-target -> gtk/constraint_target
                        (str/replace "." "/"))
       ".clj"))

(defn -main
  "Writes the namespace of each type, then the enum tables (`<lib>.enums`) of
  every GIR namespace those files refer to."
  [ns-name & type-names]
  (let [girs (types/with-cairo (keep load-gir dependencies))
        reg  (types/registry girs)
        g    (first (filter #(= ns-name (:name %)) girs))
        units (mapcat (fn [tn]
                        (cond
                          (= "functions" tn) (map #(str "functions." %) (gen/function-groups g))
                          :else [tn]))
                      type-names)
        srcs (doall
              (for [tn units]
                (let [ver (package-version (first (:packages g)))]
                  (when-not ver
                    (println "warning: no pkg-config version for" (:packages g)))
                  (let [group  (second (re-matches #"functions\.(.+)" tn))
                        target (target-path (if group
                                              (gen/functions-ns ns-name group)
                                              (names/type-ns ns-name tn)))
                        src    (if group
                                 (gen/functions-source g reg group {:library-version ver})
                                 (gen/type-source g reg tn {:library-version ver}))]
                    (write-file! target (str src "\n"))
                    (println "wrote" target)
                    src))))
        used (set (mapcat #(map second (re-seq #"\[([a-z0-9-]+\.enums)\]" %)) srcs))]
    (doseq [eg girs :when (used (gen/enums-ns (:name eg)))]
      (let [target (target-path (gen/enums-ns (:name eg)))]
        (write-file! target (str (gen/enums-source eg {:library-version
                                                       (package-version (first (:packages eg)))})
                                 "\n"))
        (println "wrote" target)))
    (println "\nDeclare in deps.edn :jolt/native:" (:shared-libraries g))))
