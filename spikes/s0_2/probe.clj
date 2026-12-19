(ns probe
  (:require [inventory :as inv]))

(defn pick [m ks] (select-keys m ks))

(defn -main [& _]
  (let [{:keys [result]} (inv/run-kondo "fixtures" ["src"] {})
        a (:analysis result)]
    (println "== var-usages (from-var → to/name)")
    (doseq [u (sort-by (juxt :filename :row :col) (:var-usages a))
            :when (not= 'clojure.core (:to u))]
      (println " " (pick u [:from-var :to :name :arity :row :col :context :defmethod :lang :macro])))
    (println "== clojure.core usages of interest")
    (doseq [u (:var-usages a)
            :when (and (= 'clojure.core (:to u)) (#{'map 'swap! 'deref 'println 'binding 'apply 'inc 'slurp} (:name u)))]
      (println " " (pick u [:from-var :name :arity :row :col :lang])))
    (println "== local-usages")
    (doseq [u (sort-by (juxt :row :col) (:local-usages a))]
      (println " " u))
    (println "== locals (core.clj, selected)")
    (doseq [l (:locals a) :when (#{'g 'f 'h 'conn 'y} (:name l))]
      (println " " (pick l [:name :id :row :col :scope-end-row :filename])))
    (println "== instance-invocations")
    (doseq [x (:instance-invocations a)] (println " " x))
    (println "== java-class-usages")
    (doseq [x (:java-class-usages a)] (println " " (pick x [:class :method-name :call :row :col :lang])))
    (println "== protocol-impls")
    (doseq [x (:protocol-impls a)] (println " " (pick x [:protocol-name :method-name :impl-ns :defined-by :row])))
    (println "== var-definitions (fx.*)")
    (doseq [d (:var-definitions a)] (println " " (pick d [:ns :name :defined-by :defined-by->lint-as :fixed-arities :lang :row])))
    (println "== findings")
    (doseq [f (:findings result)] (println " " (pick f [:type :message :row :filename])))))
