(ns tapi.boxed
  "The handle for a boxed value: a C struct registered with GLib's type system
  (GdkRGBA, PangoFontDescription, GBytes, GVariantType, ...) that GLib knows
  how to copy and free.

  A GIBoxed owns its pointer. When the handle is garbage collected the value
  is freed with g_boxed_free, on the main thread (through tapi.ownership's
  dispatcher, like GObject releases). How a handle is obtained depends on
  what C promised:

      transfer=full   `adopt`   the pointer is ours already
      transfer=none   `copy`    the pointer is borrowed: take a g_boxed_copy

  Unlike GObjects, boxed values have no identity to preserve: two handles for
  equal values are two copies, and each is freed on its own.

  Fields are not readable yet (that needs struct layouts). A handle is passed
  back to C as is: `prop/set!` and generated functions take one wherever the
  C side wants a pointer to that struct, and a raw pointer works too (always
  borrowed: nothing frees it).

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:require [jolt.ffi :as ffi]
            [tapi.ownership :as own]))

(ffi/defcfn ^:private g-boxed-copy "g_boxed_copy" [:size_t :pointer] :pointer)
(ffi/defcfn ^:private g-boxed-free "g_boxed_free" [:size_t :pointer] :void)
(ffi/defcfn ^:private g-type-name "g_type_name" [:size_t] :string)

(deftype GIBoxed [ptr gtype arena]
  Object
  (toString [_] (str "#GIBoxed[" (g-type-name gtype) " 0x" (Long/toHexString ptr) "]")))

(defn boxed?
  "True for a GIBoxed handle (not a raw pointer)."
  [x]
  (instance? GIBoxed x))

(defn ptr
  "The raw pointer behind a boxed handle. Accepts a GIBoxed, a raw pointer (an
  integer) or nil, and answers nil for nil."
  [x]
  (cond
    (nil? x)     nil
    (boxed? x)   (.-ptr x)
    (integer? x) x
    :else (throw (ex-info (str "Not a boxed handle or pointer: " (pr-str x))
                          {:type :tapi/not-a-boxed :value x}))))

(defn gtype
  "The GType of a boxed handle."
  [b]
  (.-gtype b))

(defn type-name
  "The name of a boxed handle's type, such as \"GdkRGBA\"."
  [b]
  (g-type-name (.-gtype b)))

(defn adopt
  "A handle that owns `p`, a value of boxed GType `t` returned with
  transfer=full. NULL answers nil."
  [t p]
  (when-not (ffi/null? p)
    (let [arena (ffi/auto-arena)]
      ;; The cleanup captures the pointer and type, never the handle.
      (ffi/reinterpret arena p 8 (fn [q] (own/dispatch! (fn [] (g-boxed-free t q)))))
      (->GIBoxed p t arena))))

(defn dup
  "A copy of `x`'s value (a handle or a raw pointer of boxed GType `t`) for C
  to consume: pass it as a transfer=full argument. nil answers NULL."
  [t x]
  (if (nil? x) 0 (g-boxed-copy t (ptr x))))

(defn copy
  "A handle that owns a copy of `p`, a borrowed value of boxed GType `t`
  (transfer=none). NULL answers nil."
  [t p]
  (when-not (ffi/null? p)
    (adopt t (g-boxed-copy t p))))
