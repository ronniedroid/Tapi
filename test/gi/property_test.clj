(ns gi.property-test
  "gi.property against Gio types, which need no display: GSocketClient (enum,
  flags, uint, boolean and interface-typed object properties), GApplication
  (nullable string, flags, read-only) and GSimpleAction (construct-only)."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [gi.object :as obj]
            [gi.ownership :as own]
            [gi.property :as p]
            [gobject.enums]))

(ffi/defcfn ^:private socket-client-new "g_socket_client_new" [] :pointer)
(ffi/defcfn ^:private application-new "g_application_new" [:pointer :int] :pointer)
(ffi/defcfn ^:private simple-action-new "g_simple_action_new" [:string :pointer] :pointer)
(ffi/defcfn ^:private resolver-get-default "g_proxy_resolver_get_default" [] :pointer)
(ffi/defcfn ^:private binding-flags-type "g_binding_flags_get_type" [] :size_t)

(defn- thrown-data [f]
  (try (f) nil (catch Exception e (ex-data e))))

(deftest scalars
  (let [c (own/adopt (socket-client-new))]
    (testing "uint"
      (is (= 0 (p/get c :timeout)))
      (p/set! c :timeout 30)
      (is (= 30 (p/get c :timeout))))
    (testing "boolean, both ways"
      (is (true? (p/get c :enable-proxy)))
      (p/set! c :enable-proxy false)
      (is (false? (p/get c :enable-proxy))))
    (testing "names are keywords or strings"
      (is (= 30 (p/get c "timeout"))))
    (testing "set! takes several pairs and answers its object"
      (is (identical? c (p/set! c :timeout 5 :enable-proxy true)))
      (is (= [5 true] [(p/get c :timeout) (p/get c :enable-proxy)])))))

(deftest enums-and-flags
  (let [c (own/adopt (socket-client-new))]
    (testing "an enum is a keyword"
      (is (= :invalid (p/get c :family)))
      (p/set! c :family :ipv6)
      (is (= :ipv6 (p/get c :family)))
      (p/set! c :protocol :tcp)
      (is (= :tcp (p/get c :protocol))))
    (testing "an integer goes in too"
      (p/set! c :family 2)
      (is (= :ipv4 (p/get c :family))))
    (testing "an unknown keyword says what was expected"
      (is (= {:type :gi/unknown-enum :enum "GSocketFamily" :value :ipv5
              :expected [:invalid :ipv4 :ipv6 :unix] :did-you-mean :ipv4
              :property :family :object "GSocketClient"}
             (thrown-data #(p/set! c :family :ipv5)))))
    (testing "the message names the object, the property and the guess"
      (is (re-find #"^Cannot set GSocketClient:family: No GSocketFamily value :ipv5; did you mean :ipv4\?"
                   (try (p/set! c :timeout 1 :family :ipv5) "" (catch Exception e (ex-message e))))))
    (testing "a string is not an enum value, and the error has the same keys"
      (is (= [:gi/unknown-enum [:invalid :ipv4 :ipv6 :unix]]
             ((juxt :type :expected) (thrown-data #(p/set! c :family "ipv4")))))))
  (let [a (own/adopt (application-new 0 0))]
    (testing "flags are a set of keywords"
      (is (= #{} (p/get a :flags)))
      (p/set! a :flags #{:handles-open :non-unique})
      (is (= #{:handles-open :non-unique} (p/get a :flags))))))

(deftest strings
  (let [a (own/adopt (application-new 0 0))]
    (is (nil? (p/get a :application-id)) "NULL is nil")
    (p/set! a :application-id "org.example.Test")
    (is (= "org.example.Test" (p/get a :application-id)))
    (p/set! a :application-id nil)
    (is (nil? (p/get a :application-id)))))

(deftest objects
  (let [c (own/adopt (socket-client-new))
        r (own/acquire (resolver-get-default))]
    (testing "an interface-typed property holds the canonical handle"
      ;; unset, GSocketClient answers the default resolver
      (is (identical? r (p/get c :proxy-resolver)))
      (p/set! c :proxy-resolver r)
      (is (identical? r (p/get c :proxy-resolver))))
    (testing "nil and a raw pointer go in as well"
      (p/set! c :proxy-resolver nil)
      (p/set! c :proxy-resolver (obj/ptr r))
      (is (identical? r (p/get c :proxy-resolver))))))

(deftest errors
  (let [c (own/adopt (socket-client-new))
        a (own/adopt (application-new 0 0))
        s (own/adopt (simple-action-new "go" 0))]
    (testing "an unknown name suggests a near miss"
      (is (= {:type :gi/unknown-property :property :timeot :object "GSocketClient"
              :did-you-mean :timeout}
             (thrown-data #(p/get c :timeot))))
      (is (= "GSocketClient has no property :timeot; did you mean :timeout?"
             (try (p/set! c "timeot" 1) "" (catch Exception e (ex-message e)))))
      (is (= {:type :gi/unknown-property :property :nope :object "GSocketClient"}
             (thrown-data #(p/get c :nope)))
          "no guess when half the name would change"))
    (is (= :gi/property-not-writable
           (:type (thrown-data #(p/set! a :is-registered true))))
        "read-only")
    (is (re-find #"construction"
                 (try (p/set! s :name "stop") "" (catch Exception e (ex-message e))))
        "construct-only")
    (is (= "go" (p/get s :name)) "construct-only properties still read")
    (is (= {:type :gi/unsupported-property-type :property :state :object "GSimpleAction"
            :value-type "GVariant"}
           (thrown-data #(p/get s :state))))
    (is (= {:type :gi/odd-arguments :property :family}
           (thrown-data #(p/set! c :timeout 1 :family))))
    (is (re-find #":family has no value"
                 (try (p/set! c :timeout 1 :family) "" (catch Exception e (ex-message e)))))
    (is (= {:type :gi/odd-arguments :property :family}
           (thrown-data #(p/set! c :timeout 1 "family")))
        "the dangling name is a keyword even when written as a string")
    (is (= :gi/not-an-object (:type (thrown-data #(p/get nil :timeout)))))))

(deftest bad-values
  (let [c (own/adopt (socket-client-new))
        a (own/adopt (application-new 0 0))]
    (testing "the wrong type says what was expected"
      (is (= {:type :gi/bad-property-value :value "soon" :value-type "guint"
              :property :timeout :object "GSocketClient"}
             (thrown-data #(p/set! c :timeout "soon"))))
      (is (= "Cannot set GSocketClient:timeout: expected an integer (guint), got \"soon\""
             (try (p/set! c :timeout "soon") "" (catch Exception e (ex-message e))))))
    (testing "out of range, from the C type when the ParamSpec has the full range"
      (is (= {:type :gi/bad-property-value :value -1 :value-type "guint" :min 0 :max 4294967295
              :property :timeout :object "GSocketClient"}
             (thrown-data #(p/set! c :timeout -1)))))
    (testing "strings and string arrays"
      (is (= :gi/bad-property-value (:type (thrown-data #(p/set! a :application-id 42)))))
      (is (nil? (p/get a :application-id)) "nothing was set"))
    (testing "an object of the wrong type names both types"
      (is (= "Cannot set GSocketClient:proxy-resolver: expected a GProxyResolver, got a GApplication"
             (try (p/set! c :proxy-resolver a) "" (catch Exception e (ex-message e)))))
      (is (= :gi/bad-property-value (:type (thrown-data #(p/set! c :proxy-resolver :default))))))
    (testing "the pairs before a bad one are set, the ones after are not"
      (p/set! c :timeout 1 :enable-proxy true)
      (is (thrown? Exception (p/set! c :timeout 7 :family :nope :enable-proxy false)))
      (is (= [7 true] [(p/get c :timeout) (p/get c :enable-proxy)])))))

(deftest names-and-pspecs
  (let [c (own/adopt (socket-client-new))
        ns (p/names c)]
    (is (vector? ns))
    (is (= ns (sort ns)))
    (is (every? (set ns) [:family :timeout :proxy-resolver :enable-proxy]))))

(deftest runtime-tables-match-generated-ones
  (let [t (p/table (binding-flags-type))]
    (is (= "GBindingFlags" (:c-type t)))
    (is (= (:->c gobject.enums/binding-flags) (:->c t)))
    (is (= (:bits gobject.enums/binding-flags) (:bits t)))))
