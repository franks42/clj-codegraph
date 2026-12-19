(ns probe3 (:require [inventory :as inv]))
(defn us [paths cache]
  (->> (:var-usages (:analysis (:result (inv/run-kondo "fixtures" paths {:cache-dir cache}))))
       (filter #(= 'uses-refer-all (:from-var %)))
       (map #(select-keys % [:name :to :arity :fixed-arities]))))
(defn -main [& _]
  (let [c (str inv/scratch "/kondo-cache-refall-" (System/currentTimeMillis))]
    (println "alone, no cache:     " (us ["src/fx/refall.clj"] nil))
    (println "alone, empty cache:  " (us ["src/fx/refall.clj"] c))
    (println "util first -> cache: " (us ["src/fx/util.clj"] c))
    (println "alone, warm cache:   " (us ["src/fx/refall.clj"] c))))
