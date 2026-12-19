(ns handcheck
  "Print 20 sampled non-test vars: source, effects, why-chains (for hand-checking)."
  (:require [effects :as fx]
            [clojure.string :as str]))

(defn source-of [d]
  (let [lines (vec (str/split-lines (slurp (:filename d))))]
    (str/join "\n" (subvec lines (dec (:row d)) (min (count lines) (:end-row d))))))

(defn -main [repo n & paths]
  (let [{:keys [m res]} (fx/run repo paths)
        defs (->> (get-in m [:a :var-definitions])
                  (remove #((:test-ns? m) (:ns %)))
                  (remove #((:macro? m) (fx/vfqn (:file->ns m) (:filename %) (:ns %) (:name %))))
                  (sort-by #(str (:ns %) "/" (:name %))))
        rnd (java.util.Random. 2026)
        picks (->> (repeatedly #(nth defs (.nextInt rnd (count defs)))) distinct (take (parse-long n)))]
    (doseq [[i d] (map-indexed vector picks)
            :let [v [:var (fx/vfqn (:file->ns m) (:filename d) (:ns d) (:name d))] effs (get-in res [v :effects])]]
      (println (format "\n### %d. %s   view=%s" (inc i) (second v) (fx/view effs)))
      (doseq [k (sort (keys effs))] (println "   " k "←" (str/join " → " (fx/why-chain res v k))))
      (let [src (source-of d)
            src (if (> (count (str/split-lines src)) 40) (str (str/join "\n" (take 40 (str/split-lines src))) "\n    …") src)]
        (println src)))))
