(ns kondo-lib
  "S0.2/O3: clj-kondo as an in-process library (what the JVM daemon would use)."
  (:require [clj-kondo.core :as k]))

(def analysis-config
  {:analysis {:locals true :keywords true :arglists true :protocol-impls true
              :java-class-definitions true :java-class-usages true :java-member-definitions true
              :instance-invocations true :symbols true :context true
              :var-definitions {:shallow false :meta true}
              :namespace-definitions {:meta true}}
   :output {:canonical-paths true}})

(defn run [repo paths cache-dir]
  (let [t0 (System/nanoTime)
        res (k/run! (cond-> {:lint (mapv #(str repo "/" %) paths)
                             :config [analysis-config]
                             :parallel true
                             :cache (boolean cache-dir)}
                      cache-dir (assoc :cache-dir cache-dir)
                      (.isDirectory (java.io.File. (str repo "/.clj-kondo"))) (assoc :config-dir (str repo "/.clj-kondo"))))
        ms (/ (- (System/nanoTime) t0) 1e6)]
    [ms (count (get-in res [:analysis :var-usages]))]))

(defn stats [xs] (let [v (vec (sort xs))] {:min (Math/round ^double (first v)) :p50 (Math/round ^double (nth v (quot (count v) 2)))}))

(defn -main [repo file & paths]
  (println "==" repo)
  (let [[ms n] (run repo paths nil)]
    (println "  full, first call (cold JIT):" (Math/round ^double ms) "ms," n "var-usages"))
  (println "  full, warm JIT (10 runs):  " (stats (repeatedly 10 #(first (run repo paths nil)))))
  (println "  file, warm JIT (20 runs):  " (stats (repeatedly 20 #(first (run repo [file] nil)))))
  (shutdown-agents))
