(ns gi.gen-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [gi.gir :as gir]
            [gi.gen :as gen]
            [gi.types :as types]))

(def sample
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"Demo\" version=\"1.0\" shared-library=\"libdemo.so.1\">
    <class name=\"Thing\" c:type=\"DemoThing\" parent=\"GObject.Object\">
      <implements name=\"Shape\"/>
      <implements name=\"Gio.ListModel\"/>
      <constructor name=\"new\" c:identifier=\"demo_thing_new\">
        <return-value><type name=\"Thing\" c:type=\"DemoThing*\"/></return-value>
      </constructor>
      <method name=\"set_title\" c:identifier=\"demo_thing_set_title\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"title\" nullable=\"1\"><type name=\"utf8\" c:type=\"const char*\"/></parameter>
        </parameters>
      </method>
      <method name=\"is_ok\" c:identifier=\"demo_thing_is_ok\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_size\" c:identifier=\"demo_thing_get_size\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"w\" direction=\"out\" caller-allocates=\"0\"><type name=\"gint\"/></parameter>
          <parameter name=\"h\" direction=\"out\" caller-allocates=\"0\"><type name=\"gint\"/></parameter>
        </parameters>
      </method>
      <method name=\"load\" c:identifier=\"demo_thing_load\" throws=\"1\">
        <return-value><type name=\"gboolean\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"dup_name\" c:identifier=\"demo_thing_dup_name\">
        <return-value transfer-ownership=\"full\"><type name=\"utf8\" c:type=\"char*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"each\" c:identifier=\"demo_thing_each\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"cb\" closure=\"1\"><type name=\"Func\" c:type=\"DemoFunc\"/></parameter>
          <parameter name=\"data\"><type name=\"gpointer\"/></parameter>
        </parameters>
      </method>
      <method name=\"dup_parent\" c:identifier=\"demo_thing_dup_parent\">
        <return-value transfer-ownership=\"full\" nullable=\"1\"><type name=\"Thing\" c:type=\"DemoThing*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"set_parent\" c:identifier=\"demo_thing_set_parent\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"parent\" nullable=\"1\"><type name=\"Thing\" c:type=\"DemoThing*\"/></parameter>
        </parameters>
      </method>
      <method name=\"take_child\" c:identifier=\"demo_thing_take_child\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"child\" transfer-ownership=\"full\"><type name=\"Thing\" c:type=\"DemoThing*\"/></parameter>
        </parameters>
      </method>
      <method name=\"get_node\" c:identifier=\"demo_thing_get_node\">
        <return-value nullable=\"1\"><type name=\"Node\" c:type=\"DemoNode*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_bounds\" c:identifier=\"demo_thing_get_bounds\">
        <return-value><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\"><type name=\"Thing\"/></instance-parameter>
          <parameter name=\"bounds\" direction=\"out\" caller-allocates=\"1\"><type name=\"Rect\" c:type=\"DemoRect*\"/></parameter>
        </parameters>
      </method>
      <glib:signal name=\"changed\"><return-value><type name=\"none\"/></return-value></glib:signal>
      <glib:signal name=\"poked\" detailed=\"1\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><parameter name=\"n\"><type name=\"gint\"/></parameter></parameters>
      </glib:signal>
    </class>
    <interface name=\"Shape\" c:type=\"DemoShape\">
      <prerequisite name=\"Thing\"/>
      <method name=\"get_area\" c:identifier=\"demo_shape_get_area\">
        <return-value><type name=\"gint\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Shape\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_owner\" c:identifier=\"demo_shape_get_owner\">
        <return-value><type name=\"Shape\" c:type=\"DemoShape*\"/></return-value>
        <parameters><instance-parameter name=\"self\"><type name=\"Shape\"/></instance-parameter></parameters>
      </method>
    </interface>
    <interface name=\"Marker\" c:type=\"DemoMarker\"/>
    <class name=\"Node\" c:type=\"DemoNode\" glib:fundamental=\"1\"/>
    <record name=\"Rect\" c:type=\"DemoRect\"/>
    <callback name=\"Func\" c:type=\"DemoFunc\"><return-value><type name=\"none\"/></return-value></callback>
  </namespace>
</repository>")

(def g   (gir/parse-string sample))
(def reg (types/registry [g]))
(def src (gen/type-source g reg "Thing" {}))

(defn- has? [s] (str/includes? src s))

(defn- read-all [text]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. text))]
    (loop [forms []]
      (let [f (read {:eof ::eof} rdr)]
        (if (= ::eof f) forms (recur (conj forms f)))))))

(deftest output-is-valid-clojure
  (is (seq (read-all src))))

(deftest header-and-ns
  (is (has? "(ns demo.thing"))
  (is (has? ";; Needs libdemo.so.1 declared under :jolt/native in deps.edn."))
  (is (not (has? "load-library!")))
  (is (has? "GENERATED"))
  (testing "library version in the header"
    (is (has? ";; Generated against Demo (version unknown)."))
    (is (str/includes? (gen/type-source (assoc g :packages ["demo-1"]) reg "Thing"
                                        {:library-version "1.2.3"})
                       ";; Generated against demo-1 1.2.3."))))

(deftest wrappers
  (testing "constructor"
    (is (has? "(defn make\n"))
    (is (has? "(ffi/defcfn ^:private c-demo-thing-new \"demo_thing_new\" [] :pointer)")))
  (testing "command returns self; nullable string goes through call-with-cstring"
    (is (has? "(defn set-title!"))
    (is (has? "(gi/call-with-cstring title (fn [title-p] (c-demo-thing-set-title (obj/ptr self) title-p)))"))
    (is (has? "[:pointer :pointer] :void)")))
  (testing "predicate converts the gboolean"
    (is (has? "(defn is-ok?"))
    (is (has? "(gi/gboolean->bool (c-demo-thing-is-ok (obj/ptr self)))")))
  (testing "out-params become a returned vector"
    (is (has? "(defn get-size"))
    (is (has? "[(ffi/read w-out :int) (ffi/read h-out :int)]"))
    (is (has? "(ffi/free w-out)")))
  (testing "GError is checked and its slot freed"
    (is (has? "(gi/check-error! err)"))
    (is (has? "(ffi/free err)")))
  (testing "owned strings are read then freed"
    (is (has? "(gi/take-string (c-demo-thing-dup-name (obj/ptr self)))")))
  (testing "signals"
    (is (has? "(defn connect-changed!"))
    (is (has? "(signal/connect! self \"changed\""))
    (is (not (has? "connects to `changed::detail`"))))
  (testing "a detailed signal also takes a detail: poked::detail"
    (is (has? "(defn connect-poked!"))
    (is (has? "([self f] (connect-poked! self nil f))"))
    (is (has? "With `detail`, connects to `poked::detail` only."))
    (is (has? "(signal/connect! self (cond-> \"poked\" detail (str \"::\" detail))"))))

(deftest object-handles
  (testing "requires the ownership namespaces"
    (is (has? "[gi.object :as obj]"))
    (is (has? "[gi.ownership :as own]")))
  (testing "constructors (transfer=none, maybe floating) go through acquire"
    (is (has? "(own/acquire (c-demo-thing-new))")))
  (testing "transfer=full returns are adopted"
    (is (has? "(own/adopt (c-demo-thing-dup-parent (obj/ptr self)))")))
  (testing "the instance is unwrapped"
    (is (has? "(gi/gboolean->bool (c-demo-thing-is-ok (obj/ptr self)))")))
  (testing "nullable object arguments are unwrapped, nil becomes NULL"
    (is (has? "(c-demo-thing-set-parent (obj/ptr self) (gi/->ptr (obj/ptr parent)))")))
  (testing "transfer=full arguments get a reference of their own"
    (is (has? "(c-demo-thing-take-child (obj/ptr self) (own/ref! child))")))
  (testing "non-GObject classes stay raw pointers"
    (is (has? "(gi/ptr->obj (c-demo-thing-get-node (obj/ptr self)))"))))

(deftest skips-are-reported
  (is (has? ";; Skipped (not generated yet):"))
  (is (has? ";;   demo_thing_each -- marshalling not implemented: callback"))
  (is (not (has? "(defn each")))
  (testing "caller-allocated out parameters are skipped, not given a pointer-sized slot"
    (is (has? ";;   demo_thing_get_bounds -- caller-allocated out parameter not supported: bounds"))
    (is (not (has? "(defn get-bounds")))))

(deftest interfaces
  (let [shape (gen/type-source g reg "Shape" {})]
    (testing "an interface generates like a class: methods on handles"
      (is (seq (read-all shape)))
      (is (str/includes? shape "(ns demo.shape"))
      (is (str/includes? shape "(defn area\n"))
      (is (str/includes? shape "(c-demo-shape-get-area (obj/ptr self))"))
      (is (str/includes? shape "(own/acquire (c-demo-shape-get-owner (obj/ptr self)))")))
    (testing "its docstring names it an interface and lists prerequisites as namespaces"
      (is (str/includes? shape "Demo.Shape (DemoShape), an interface."))
      (is (str/includes? shape "Implemented only by types that are also:\n  demo.thing"))))
  (testing "a class lists its parent and interfaces as namespaces, other GIR namespaces included"
    (is (has? "Demo.Thing (DemoThing). Parent: gobject.object."))
    (is (has? "Interfaces (their functions also take this type's handles):\n  demo.shape, gio.list-model\""))))

(deftest type-with-nothing-to-bind
  (let [marker (gen/type-source g reg "Marker" {})
        forms  (read-all marker)]
    (testing "still gets a namespace, with no unused requires"
      (is (= 1 (count forms)))
      (is (= '(ns demo.marker "Demo.Marker (DemoMarker), an interface.") (first forms))))
    (testing "and says why it is empty"
      (is (str/includes? marker ";; This type has no functions or signals of its own to bind.")))))

(def gobject-sample
  "<repository xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <namespace name=\"GObject\" version=\"2.0\" shared-library=\"libgobject-2.0.so.0\">
    <class name=\"Object\" c:type=\"GObject\">
      <method name=\"ref\" c:identifier=\"g_object_ref\">
        <return-value><type name=\"Object\" c:type=\"gpointer\"/></return-value>
        <parameters><instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter></parameters>
      </method>
      <method name=\"get_data\" c:identifier=\"g_object_get_data\">
        <return-value><type name=\"gpointer\"/></return-value>
        <parameters>
          <instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter>
          <parameter name=\"key\"><type name=\"utf8\" c:type=\"const gchar*\"/></parameter>
        </parameters>
      </method>
      <method name=\"freeze_notify\" c:identifier=\"g_object_freeze_notify\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><instance-parameter name=\"object\"><type name=\"Object\"/></instance-parameter></parameters>
      </method>
    </class>
  </namespace>
</repository>")

(deftest withheld-callables
  (let [g   (gir/parse-string gobject-sample)
        src (gen/type-source g (types/registry [g]) "Object" {})]
    (testing "reference counting and raw data are listed as skipped, with the reason"
      (is (str/includes? src ";;   g_object_ref -- reference counting belongs to gi.ownership; use handles"))
      (is (str/includes? src ";;   g_object_get_data -- raw gpointer data"))
      (is (not (str/includes? src "(defn ref")))
      (is (not (str/includes? src "(defn get-data"))))
    (testing "the rest of GObject.Object is generated as usual"
      (is (str/includes? src "(defn freeze-notify!"))
      (is (seq (read-all src))))))

