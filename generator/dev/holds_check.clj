(ns holds-check
  "Checks tapi.holds against the system's GIR files.

      jolt -A:dev run -m holds-check

  Lists two things, and exits 1 if there are any:

    - callables that take an object of a kind tapi.holds lists (an event
      controller, a list item factory, ... or a subclass) and are neither
      in the table nor in its not-holding set: a new GTK function that
      probably keeps its argument. Read its docs, then add it to one or
      the other;
    - table entries whose function is gone, or has no parameter of that
      name.

  Run it after the GIR files change, as optional-check."
  (:require [tapi.gir :as gir]
            [tapi.holds :as holds]
            [clojure.string :as str]))

(def dirs ["/usr/share/gir-1.0/" "/usr/lib/x86_64-linux-gnu/gir-1.0/"])

(def namespaces ["GObject-2.0" "Gio-2.0" "Gdk-4.0" "Gsk-4.0" "Gtk-4.0" "Adw-1"])

(defn- load-gir [n]
  (some (fn [d] (try (gir/parse-file (str d n ".gir")) (catch Exception _ nil))) dirs))

(defn- qualify [ns-name t]
  (when t (if (str/includes? t ".") t (str ns-name "." t))))

(defn- class-parents
  "{qualified class name -> qualified parent name} over `girs`."
  [girs]
  (into {} (for [g girs, c (:classes g)]
             [(qualify (:name g) (:name c)) (qualify (:name g) (:parent c))])))

(defn- kind-of
  "The tapi.holds kind type `t` is, or derives from, or nil."
  [parent t]
  (loop [t t]
    (cond (nil? t)               nil
          (holds/kinds t)        t
          :else                  (recur (parent t)))))

(defn -main [& _]
  (let [girs   (keep load-gir namespaces)
        parent (class-parents girs)
        found  (for [g girs
                     t (concat (:classes g) (:interfaces g))
                     c (concat (:constructors t) (:methods t))
                     :when (and (gir/usable? c) (not (:deprecated? c)))
                     p (:params c)
                     :when (= :in (:direction p))
                     :let [k (kind-of parent (qualify (:name g) (get-in p [:type :name])))]
                     :when k]
                 {:c-name (:c-name c) :param (:name p) :kind k})
        by-name (group-by :c-name found)
        new     (remove #(or (contains? holds/params (:c-name %))
                             (holds/not-holding (:c-name %)))
                        found)
        stale   (remove (fn [[c p]] (some #(= p (:param %)) (by-name c))) holds/params)]
    (doseq [{:keys [c-name param kind]} (sort-by :c-name new)]
      (println "not in tapi.holds:" c-name param (str "(" kind ")")))
    (doseq [[c p] (sort stale)]
      (println "in tapi.holds, but no such function or parameter:" c p))
    (println (format "%d callables take a listed kind; %d entries; %d new, %d stale"
                     (count by-name) (count holds/params) (count new) (count stale)))
    (System/exit (if (or (seq new) (seq stale)) 1 0))))
