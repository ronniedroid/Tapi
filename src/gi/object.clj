(ns gi.object
  "The handle for a GObject.

  There is one canonical GIObject per live object (see gi.ownership), so
  `identical?` works between handles for the same object. A handle owns the
  object's *toggle reference* and the signal handlers connected through it,
  and is released when the handle is garbage collected. A widget's handle
  also holds the handles of its children while GTK holds them (`kids`, see
  gi.ownership), so the Clojure side mirrors the widget tree.

  Generated functions accept either a GIObject or a raw pointer. A raw pointer
  is an interop escape hatch and is always treated as borrowed: nothing
  releases it.")

(deftype GIObject [ptr arena id handlers kids]
  Object
  (equals [this o] (and (instance? GIObject o) (= ptr (.-ptr o))))
  (hashCode [this] (hash ptr))
  (toString [this] (str "#GIObject[0x" (Long/toHexString ptr) "]")))

(defn object?
  "True for a GIObject handle (not a raw pointer)."
  [x]
  (instance? GIObject x))

(defn ptr
  "The raw pointer behind a handle. Accepts a GIObject, a raw pointer (an
  integer) or nil, and answers nil for nil."
  [x]
  (cond
    (nil? x)     nil
    (object? x)  (.-ptr x)
    (integer? x) x
    :else (throw (ex-info (str "Not a GObject handle or pointer: " (pr-str x))
                          {:type :gi/not-an-object :value x}))))

(defn id
  "The handle's unique id. It pairs the handle with its toggle reference."
  [h]
  (.-id h))

(defn handlers
  "Atom holding the signal handlers owned by this handle. Keeping them here,
  not in a global table, lets a handle and the closures that capture it be
  collected together."
  [h]
  (.-handlers h))

(defn kids
  "Atom holding the handles this handle keeps alive on GTK's behalf: its
  widget's children, by handle id (see gi.ownership)."
  [h]
  (.-kids h))
