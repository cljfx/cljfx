(ns cljfx.composite
  "Part of a public API

  [[lifecycle]] should be treated as a Lifecycle protocol implementation only, it's
  internals are subject to change"
  (:require [cljfx.component :as component]
            [cljfx.lifecycle :as lifecycle]
            [cljfx.mutator :as mutator]
            [cljfx.prop :as prop]
            [clojure.string :as str])
  (:import [java.util Locale]))

(defn- desc->props-desc [desc]
  (dissoc desc :fx/type))

(defn- create-props [props-desc props-config opts]
  (reduce-kv
    (fn [acc k v]
      (assoc acc k (lifecycle/create (prop/lifecycle (prop/from props-config k)) v opts)))
    props-desc
    props-desc))

(defn- prop-keys [props props-desc]
  (persistent!
    (reduce-kv
      (fn [acc k _]
        (conj! acc k))
      (reduce-kv
        (fn [acc k _]
          (conj! acc k))
        (transient #{})
        props)
      props-desc)))

(deftype CompositeComponent [props instance]
  component/Component
  (instance [_] instance))

(defn- create-composite-component [this desc opts]
  (let [props-desc (desc->props-desc desc)
        props-config (:props this)
        props (create-props props-desc props-config opts)
        args (:args this)
        instance (apply (:ctor this) (map #(prop/coerce (prop/from props-config %) (props %)) args))
        arg-set (set args)
        sorted-props (if-let [prop-order (:prop-order this)]
                       (sort-by #(get prop-order (key %) 0)
                                props)
                       props)]
    (doseq [[k v] sorted-props
            :when (not (contains? arg-set k))]
      (prop/assign! (prop/from props-config k) instance v))
    (->CompositeComponent props instance)))

(defn- advance-composite-component [this ^CompositeComponent component desc opts]
  (let [props-desc (desc->props-desc desc)
        props-config (:props this)
        instance (.-instance component)
        props (.-props component)

        new-props
        (if-let [prop-order (:prop-order this)]
          (reduce
            (fn [acc k]
              (let [old-component (get props k ::no-key)
                    desc (get props-desc k ::no-key)]
                (cond
                  (not (identical? ::no-key desc))
                  (if (identical? ::no-key old-component)
                    (let [prop (prop/from props-config k)
                          component (lifecycle/create (prop/lifecycle prop) desc opts)]
                      (prop/assign! prop instance component)
                      (assoc acc k component))
                    (let [prop (prop/from props-config k)
                          new-component (lifecycle/advance (prop/lifecycle prop)
                                                           old-component
                                                           desc
                                                           opts)]
                      (prop/replace! prop instance old-component new-component)
                      (if (identical? old-component new-component)
                        acc
                        (assoc acc k new-component))))

                  (not (identical? ::no-key old-component))
                  (let [prop (prop/from props-config k)]
                    (prop/retract! prop instance old-component)
                    (lifecycle/delete (prop/lifecycle prop) old-component opts)
                    (dissoc acc k)))))
            props
            (sort-by #(get prop-order % 0) (prop-keys props props-desc)))
          (let [ret (reduce-kv
                      (fn [acc k desc]
                        (let [old-component (get props k ::no-key)]
                          (if (identical? ::no-key old-component)
                            (let [prop (prop/from props-config k)
                                  component (lifecycle/create (prop/lifecycle prop) desc opts)]
                              (prop/assign! prop instance component)
                              (assoc acc k component))
                            (let [prop (prop/from props-config k)
                                  new-component (lifecycle/advance (prop/lifecycle prop)
                                                                   old-component
                                                                   desc
                                                                   opts)]
                              (prop/replace! prop instance old-component new-component)
                              (if (identical? old-component new-component)
                                acc
                                (assoc acc k new-component))))))
                      props
                      props-desc)]
            (reduce-kv
              (fn [acc k old-component]
                (if (contains? props-desc k)
                  acc
                  (let [prop (prop/from props-config k)]
                    (prop/retract! prop instance old-component)
                    (lifecycle/delete (prop/lifecycle prop) old-component opts)
                    (dissoc acc k))))
              ret
              props)))]
    (if (identical? props new-props)
      component
      (->CompositeComponent new-props instance))))

(defn- delete-composite-component [this ^CompositeComponent component opts]
  (let [props-config (:props this)]
    (doseq [[k v] (.-props component)]
      (lifecycle/delete (prop/lifecycle (prop/from props-config k)) v opts))))

(defrecord CompositeLifecycle [ctor args props prop-order]
  lifecycle/Lifecycle
  (create [this desc opts]
    (create-composite-component this desc opts))
  (advance [this component desc opts]
    (advance-composite-component this component desc opts))
  (delete [this component opts]
    (delete-composite-component this component opts)))

(defn lifecycle [m]
  (map->CompositeLifecycle m))

(defn- capitalize [^String s]
  (if (< (count s) 2)
    (.toUpperCase s Locale/ROOT)
    (str (.toUpperCase (subs s 0 1) Locale/ROOT)
         (.toLowerCase (subs s 1) Locale/ROOT))))

(defmacro setter [type-expr kw]
  (let [instance-sym (with-meta (gensym "instance") {:tag type-expr})
        value-sym (gensym "value")
        setter-expr (symbol (apply str ".set" (map capitalize (-> kw
                                                                  name
                                                                  (str/split #"-")))))
        fn-name (symbol (str "set-" (name kw)))]
    `(fn ~fn-name [~instance-sym ~value-sym]
       (~setter-expr ~instance-sym ~value-sym))))

(defmacro observable-list [type-expr kw]
  (let [instance-sym (with-meta (gensym "instance") {:tag type-expr})
        getter-expr (symbol (apply str ".get" (map capitalize (-> kw
                                                                  name
                                                                  (str/split #"-")))))
        fn-name (symbol (str "get-" (name kw)))]
    `(fn ~fn-name [~instance-sym]
       (~getter-expr ~instance-sym))))

(defmacro observable-map [type-expr kw]
  (let [instance-sym (with-meta (gensym "instance") {:tag type-expr})
        getter-expr (symbol (apply str ".get" (map capitalize (-> kw
                                                                  name
                                                                  (str/split #"-")))))
        fn-name (symbol (str "get-" (name kw)))]
    `(fn ~fn-name [~instance-sym]
       (~getter-expr ~instance-sym))))

(defmacro property-change-listener [type-expr kw]
  (let [instance-sym (with-meta (gensym "instance") {:tag type-expr})
        property-name (second (re-matches #"on-(.+)-changed" (name kw)))
        prop-parts (conj (str/split property-name #"-") "property")
        prop-expr (symbol (str "."
                               (first prop-parts)
                               (apply str (map capitalize (rest prop-parts)))))
        fn-name (symbol (str/join "-" prop-parts))]
    [prop-parts prop-expr fn-name]
    `(fn ~fn-name [~instance-sym]
       (~prop-expr ~instance-sym))))

(defmacro props [type-expr & kvs]
  `(hash-map
     ~@(->> kvs
            (partition 2)
            (mapcat
              (fn [[k v]]
                (if (vector? v)
                  (let [[mutator & args] v
                        prop `(prop/make
                                ~(case mutator
                                   :setter
                                   `(mutator/setter (setter ~type-expr ~k))

                                   :list
                                   `(mutator/observable-list
                                      (observable-list ~type-expr ~k))

                                   :map
                                   `(mutator/observable-map
                                      (observable-map ~type-expr ~k))

                                   :property-change-listener
                                   `(mutator/property-change-listener
                                      (property-change-listener ~type-expr ~k))
                                   mutator)
                                ~@args)]
                    [k prop])
                  [k v]))))))

(defmacro describe [type-expr & kvs]
  (let [kv-map (apply hash-map kvs)]
    `(lifecycle
       (hash-map ~@(mapcat
                     (fn [[k v]]
                       (case k
                         :ctor
                         (let [args (map #(-> % name gensym) v)
                               ctor-sym (symbol (str type-expr "."))]
                           `[:ctor (fn [~@args]
                                     (~ctor-sym ~@args))
                             :args ~v])

                         :props []

                         [k v]))
                     kv-map)
                 :props ~(let [props (:props kv-map)]
                           (if (map? props)
                             `(props
                                ~type-expr
                                ~@(mapcat identity props))
                             props))))))
