(ns tapi.signal-leak-test
  "Signal handlers and object lifetime, with GSimpleAction (a plain GObject with
  an `activate` signal, so no display is needed).

  Handlers belong to the handle they were connected through. While C owns the
  object the handle is held strongly and its handlers keep working; once only
  Clojure owns it, the handle and any closure that captures it are garbage
  together. These tests pin both halves, including the patterns that leaked
  under the earlier strong-reference design (a handler capturing its own
  handle, mutual capture)."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [jolt.ffi :as ffi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.signal :as signal]))

(ffi/defcfn g-simple-action-new "g_simple_action_new" [:string :pointer] :pointer)
(ffi/defcfn g-action-activate "g_action_activate" [:pointer :pointer] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn g-ref "g_object_ref" [:pointer] :pointer)
(ffi/defcfn g-unref "g_object_unref" [:pointer] :void)

(def activate (signal/sig {:args [{:ffi :pointer :marshal :record}] :ret {:ffi :void :marshal :none}}))

(defn- track [p]
  (let [slot (ffi/alloc :pointer)]
    (ffi/write slot :pointer p)
    (g-weak p slot)
    slot))

(defn- alive? [slot] (not (ffi/null? (ffi/read slot :pointer))))

(defn- settle! [] (own/collect!) (own/collect!))

;; No main loop runs here, so this thread is GTK's by declaration: releases
;; and flush! run on it (see tapi.ownership/main-thread?).
(own/claim-main-thread!)

(defn- baseline [t]
  (settle!)
  (let [before (signal/handler-count)]
    (t)
    (settle!)
    (is (= before (signal/handler-count))
        "every test leaves the handler registry as it found it")))

;; The known-issue test leaves one handler behind on purpose, so it runs last
;; and outside the baseline check.
(use-fixtures :each baseline)

(deftest handler-without-capture-is-freed
  (let [slot (atom nil)]
    ((fn []
       (let [h (own/adopt (g-simple-action-new "plain" 0))]
         (reset! slot (track (obj/ptr h)))
         (signal/connect! h "activate" activate (fn [self param] self))
         nil)))
    (settle!)
    (is (not (alive? @slot)) "the instance is freed")
    (is (zero? (signal/handler-count)) "and its handler was destroyed with it")))

(deftest handler-fires-while-the-handle-is-held
  (let [fired (atom 0)
        h (own/adopt (g-simple-action-new "fires" 0))]
    (signal/connect! h "activate" activate (fn [self param] (swap! fired inc)))
    (g-action-activate (obj/ptr h) 0)
    (g-action-activate (obj/ptr h) 0)
    (is (= 2 @fired))
    (is (some? h))))

(deftest handler-keeps-working-when-C-owns-the-object
  (let [fired (atom 0)
        p (g-simple-action-new "c-owned" 0)
        slot (track p)]
    ((fn []
       (let [h (own/adopt p)]
         (signal/connect! h "activate" activate (fn [self param] (swap! fired inc)))
         (g-ref p)                      ; a C owner takes a reference
         nil)))
    (settle!)                           ; the Clojure handle is gone
    (is (alive? slot))
    (g-action-activate p 0)
    (is (= 1 @fired) "the handler survives the handle")
    (g-unref p)                         ; the C owner lets go: last reference
    (settle!)
    (is (not (alive? slot)))
    (is (zero? (signal/handler-count)))))

(deftest disconnect-stops-the-handler
  (let [fired (atom 0)
        h (own/adopt (g-simple-action-new "disc" 0))
        id (signal/connect! h "activate" activate (fn [self param] (swap! fired inc)))]
    (g-action-activate (obj/ptr h) 0)
    (signal/disconnect! h id)
    (g-action-activate (obj/ptr h) 0)
    (is (= 1 @fired))
    (is (zero? (signal/handler-count)) "disconnecting destroys the handler entry")))

(deftest many-handlers-many-objects
  (let [slots (atom [])]
    ((fn []
       (dotimes [i 100]
         (let [h (own/adopt (g-simple-action-new (str "n" i) 0))]
           (swap! slots conj (track (obj/ptr h)))
           (signal/connect! h "activate" activate (fn [self param] self))
           (signal/connect! h "activate" activate (fn [self param] nil))))
       nil))
    (settle!)
    (is (every? (complement alive?) @slots))
    (is (zero? (signal/handler-count)))))

(deftest self-capturing-handler-is-freed
  ;; Used to leak: the handler registry was a GC root, and the closure held the
  ;; handle, which held a strong reference to its own instance.
  (let [slot (atom nil)]
    ((fn []
       (let [h (own/adopt (g-simple-action-new "self" 0))]
         (reset! slot (track (obj/ptr h)))
         (signal/connect! h "activate" activate (fn [self param] (obj/ptr h)))   ; captures h
         nil)))
    (settle!)
    (is (not (alive? @slot)))
    (is (zero? (signal/handler-count)))))

(deftest mutual-capture-while-C-owned-then-released
  ;; parent and child capture each other's handles, and the "parent" owns the
  ;; child through a C-side reference (the close-the-window pattern).
  (let [parent (g-simple-action-new "parent" 0)
        child  (g-simple-action-new "child" 0)
        slots  [(track parent) (track child)]
        fired  (atom 0)]
    ((fn []
       (let [hp (own/adopt parent) hc (own/adopt child)]
         (g-ref child)                                       ; parent owns child
         (signal/connect! hc "activate" activate (fn [self param] (swap! fired inc) (obj/ptr hp)))
         (signal/connect! hp "activate" activate (fn [self param] (obj/ptr hc)))
         nil)))
    (settle!)
    (testing "while the child is owned, both live and handlers fire"
      (is (every? alive? slots))
      (g-action-activate child 0)
      (is (= 1 @fired)))
    (testing "once the owner lets go, nothing leaks"
      (g-unref child)                                        ; parent releases the child
      (settle!)
      (is (every? (complement alive?) slots))
      (is (zero? (signal/handler-count))))))

(deftest a-throwing-handler-never-reaches-C
  (let [errors (atom [])
        old    @signal/on-error
        fired  (atom 0)
        h      (own/adopt (g-simple-action-new "throws" 0))]
    (reset! signal/on-error (fn [sig e] (swap! errors conj [sig (ex-message e)])))
    (try
      (signal/connect! h "activate" activate (fn [self param] (throw (ex-info "boom" {}))))
      (signal/connect! h "activate" activate (fn [self param] (swap! fired inc)))
      (g-action-activate (obj/ptr h) 0)                      ; would abort the process if it escaped
      (g-action-activate (obj/ptr h) 0)
      (is (= [["activate" "boom"] ["activate" "boom"]] @errors) "reported, not thrown")
      (is (= 2 @fired) "the other handler still runs, and so does the next emission")
      (finally (reset! signal/on-error old)))))

(deftest raw-pointers-get-a-pinned-handle
  (let [p (g-simple-action-new "raw" 0)
        slot (track p)
        fired (atom 0)]
    (let [id (signal/connect! p "activate" activate (fn [self param] (swap! fired inc)))]   ; a raw pointer
      (settle!)
      (g-action-activate p 0)
      (is (= 1 @fired) "the handler survives: a raw pointer carries no lifetime, so its handle is pinned")
      (is (alive? slot))
      (signal/disconnect! p id))))                              ; the pinned handle itself stays, by design

(deftest handlers-are-bookkept-on-the-handle
  (let [h (own/adopt (g-simple-action-new "book" 0))
        a (signal/connect! h "activate" activate (fn [self param] nil))
        b (signal/connect! h "activate" activate (fn [self param] nil))]
    (is (= 2 (count @(obj/handlers h))))
    (signal/disconnect! h a)
    (is (= 1 (count @(obj/handlers h))) "disconnecting removes the handler from its handle")
    (signal/disconnect! h b)
    (is (zero? (count @(obj/handlers h))))
    (is (zero? (signal/handler-count)))))
