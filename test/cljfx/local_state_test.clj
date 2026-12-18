(ns cljfx.local-state-test
  (:require [cljfx.api :as fx]
            [cljfx.lifecycle :as lifecycle]
            [clojure.string :as str]
            [clojure.test :refer :all])
  (:import [javafx.scene.control TextField]))

(deftest test-lifecycle-semantics
  (binding [lifecycle/*in-progress?* false]
    (let [refresh-events (atom [])
          text-field-view (fn [{:keys [state swap-state key] :as m}]
                            (swap! refresh-events conj [state key swap-state])
                            {:fx/type :text-field
                             :text state
                             :on-text-changed #(swap-state (constantly %))})
          ;; initial creation
          c1 (fx/create-component
               {:fx/type fx/ext-state
                :initial-state "text"
                :desc {:fx/type text-field-view
                       :key 1}})
          ;; swap state
          ^TextField tf (fx/instance c1)
          _ (.setText tf "text 2")
          ;; wait for re-render
          _ @(fx/run-later)
          ;; advance: change desc
          c2 (fx/advance-component
               c1
               {:fx/type fx/ext-state
                :initial-state "text"
                :desc {:fx/type text-field-view
                       :key 2}})
          ;; advance: change initial state
          _ (fx/advance-component
              c2
              {:fx/type fx/ext-state
               :initial-state "new initial text"
               :desc {:fx/type text-field-view
                      :key 2}})]
      (let [events @refresh-events
            first-swap-state (last (first events))
            last-swap-state (last (last events))]
        (is (or
              (= [;; tuple is state+desc-key+swap-state-fn
                  ;; initial creation
                  ["text" 1 first-swap-state]
                  ;; swap state by set text
                  ["text 2" 1 first-swap-state]
                  ;; advance: change desc (key: 1 -> 2)
                  ["text 2" 2 first-swap-state]
                  ;; advance: change initial state, causes swap-state to change too
                  ["new initial text" 2 last-swap-state]
                  ;; could be duplicated in tests when run-later is run immediately,
                  ;; but then we do another update as a part of advance
                  ["new initial text" 2 last-swap-state]]
                 events)
              (= [;; tuple is state+desc-key+swap-state-fn
                  ;; initial creation
                  ["text" 1 first-swap-state]
                  ;; swap state by set text
                  ["text 2" 1 first-swap-state]
                  ;; advance: change desc (key: 1 -> 2)
                  ["text 2" 2 first-swap-state]
                  ;; advance: change initial state, causes swap-state to change too
                  ["new initial text" 2 last-swap-state]]
                 events)))))))

(deftest key-test
  (binding [lifecycle/*in-progress?* false
            *test-out* *out*]
    (let [refresh-events (atom [])
          text-field-view (fn [{:keys [text prompt-text swap-text] :as props}]
                            (swap! refresh-events conj props)
                            {:fx/type :text-field
                             :text (or text "")
                             :prompt-text (or prompt-text "")
                             :on-text-changed #(swap-text (constantly %))})
          c (fx/create-component
              {:fx/type fx/ext-state
               :initial-state "foo"
               :key :text
               :swap-key :swap-text
               :desc {:fx/type text-field-view}})
          ^TextField text-field (fx/instance c)
          _ (is (= "foo" (.getText text-field)))
          _ (is (= "" (.getPromptText text-field)))
          _ (.setText text-field "bar")
          _ @(fx/run-later "Waiting...")
          _ (is (= "bar" (.getText text-field)))
          _ (is (= "" (.getPromptText text-field)))
          c (fx/advance-component
              c
              {:fx/type fx/ext-state
               :initial-state "foo"
               :key :prompt-text
               :swap-key :swap-text
               :desc {:fx/type text-field-view}})
          _ (is (= "" (.getText text-field)))
          _ (is (= "bar" (.getPromptText text-field)))
          _ (fx/delete-component c)
          swap-text (:swap-text (first @refresh-events))]
      (is (= [;; initial render
              {:text "foo"
               :swap-text swap-text}
              ;; modification
              {:text "bar"
               :swap-text swap-text}
              ;; advance to new key
              {:prompt-text "bar"
               :swap-text swap-text}]
             @refresh-events)))))

(deftest reset-test
  @(fx/on-fx-thread
     (let [text-field (fn [{:keys [state]}]
                        {:fx/type :text-field
                         :text (str/join "," state)})
           view (fn [{:keys [key]}]
                  {:fx/type fx/ext-state
                   :initial-state [key]
                   :reset into
                   :desc {:fx/type text-field}})
           desc {:fx/type view :key :a}
           component (volatile! (fx/create-component desc))
           ^TextField instance (fx/instance @component)]
       (try
         (is (= ":a" (.getText instance)))
         (doseq [[key expected] [[:a ":a"]
                                 [:b ":a,:b"]
                                 [:b ":a,:b"]
                                 [:c ":a,:b,:c"]
                                 [:c ":a,:b,:c"]]]
           (vswap! component fx/advance-component (assoc desc :key key))
           (is (= expected (.getText instance))))
         (finally
           (fx/delete-component @component))))))

;; Reading the latest state before a render must not request another render.
(deftest read-local-state-test
  (let [requests (atom 0)
        opts {:fx.opt/type->lifecycle identity
              :fx.opt/request-render #(swap! requests inc)}
        desc {:initial-state 0
              :desc {:fx/type lifecycle/scalar}}
        component (lifecycle/create fx/ext-state desc opts)
        {:keys [state swap-state]} (fx/instance component)]
    (try
      (is (= 0 (swap-state)))
      (is (zero? @requests))
      (is (= 1 (swap-state inc)))
      (is (= 1 (swap-state)))
      (is (= 0 state))
      (is (= 1 @requests))
      (is (= 7 (swap-state + 1 2 3)))
      (is (= 7 (swap-state)))
      (is (= 2 @requests))
      (finally
        (lifecycle/delete fx/ext-state component opts)))))
