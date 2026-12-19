(ns probe2
  "Which var-usage fields depend on other files? Analyze core.clj alone vs with util.clj."
  (:require [inventory :as inv]))

(defn helper-usages [paths]
  (->> (:var-usages (:analysis (:result (inv/run-kondo "fixtures" paths {}))))
       (filter #(= 'helper (:name %)))
       (map #(dissoc % :filename :name-row :name-col :name-end-row :name-end-col :end-row :end-col))
       (sort-by (juxt :row :col))))

(defn -main [& _]
  (println "== core.clj alone")
  (doseq [u (take 3 (helper-usages ["src/fx/core.clj"]))] (println " " u))
  (println "== core.clj + util.clj")
  (doseq [u (take 3 (helper-usages ["src/fx/core.clj" "src/fx/util.clj"]))] (println " " u)))
