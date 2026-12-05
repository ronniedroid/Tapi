(ns gi.core
  "Runtime support for generated bindings. Needs libglib-2.0 declared under
  :jolt/native in deps.edn.

  Generated code stays small and declarative; everything that needs a decision
  (how a gboolean becomes true/false, who frees a returned string, what a
  GError turns into) lives here, so it can be fixed in one place."
  (:require [jolt.ffi :as ffi]))

;; ---------------------------------------------------------------------------
;; Native libraries are declared in deps.edn under :jolt/native, and Jolt loads
;; them before any namespace is required. glib is needed by this namespace.

(ffi/defcfn ^:private g-free "g_free" [:pointer] :void)
(ffi/defcfn ^:private g-error-free "g_error_free" [:pointer] :void)
(ffi/defcfn ^:private g-quark-to-string "g_quark_to_string" [:uint32] :string)

;; ---------------------------------------------------------------------------
;; Values

(defn ->gboolean
  "Clojure truthiness to C. Jolt's :bool rejects numbers on purpose, and GLib's
  gboolean is an int, so we convert here."
  [x]
  (if x 1 0))

(defn gboolean->bool [n]
  (not (zero? n)))

(defn ->ptr
  "nil becomes NULL; pointers pass through."
  [x]
  (if (nil? x) 0 x))

(defn ptr->obj
  "NULL becomes nil, so nullable returns are falsey in Clojure."
  [p]
  (if (ffi/null? p) nil p))

(defn take-string
  "Reads a C string we own (transfer=full) and frees it."
  [p]
  (when-not (ffi/null? p)
    (try
      (ffi/ptr->string p)
      (finally (g-free p)))))

(defn call-with-cstring
  "Calls (f ptr) with `s` as a NUL-terminated C string, or NULL when s is nil.
  Jolt's :string argument type does not accept nil, so nullable string
  parameters are bound as :pointer and go through here."
  [s f]
  (if (nil? s)
    (f 0)
    (let [p (ffi/string->ptr s)]
      (try
        (f p)
        (finally (ffi/free p))))))

;; ---------------------------------------------------------------------------
;; GError

(defn check-error!
  "`slot` is the GError** we passed to C. Throws ex-info when C set it.

      (ex-data e) => {:type :gi/gerror :domain \"g-file-error-quark\" :code 4}"
  [slot]
  (let [e (ffi/read slot :pointer)]
    (when-not (ffi/null? e)
      ;; struct GError { GQuark domain; gint code; gchar *message; }
      (let [domain  (g-quark-to-string (ffi/read e :uint32 0))
            code    (ffi/read e :int32 4)
            message (ffi/ptr->string (ffi/read e :pointer 8))]
        (g-error-free e)
        (throw (ex-info message {:type :gi/gerror :domain domain :code code}))))))
