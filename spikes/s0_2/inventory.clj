(ns inventory
  "S0.2: run clj-kondo analysis with everything enabled; report keys, counts, fields, timing."
  (:require [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.string :as str]))

(def scratch "/private/tmp/claude-501/s/283566966466/scratchpad")

(def analysis-config
  {:analysis {:locals true
              :keywords true
              :arglists true
              :protocol-impls true
              :java-class-definitions true
              :java-class-usages true
              :java-member-definitions true
              :instance-invocations true
              :symbols true
              :context true
              :var-definitions {:shallow false :meta true}
              :namespace-definitions {:meta true}}
   :output {:format :edn :canonical-paths true}})

(defn run-kondo
  "Run the clj-kondo binary on paths; cache goes to the scratchpad, never into the repo."
  [repo paths {:keys [cache-dir config-dir parallel] :or {parallel true}}]
  (let [args (concat ["clj-kondo" "--lint" (str/join ":" paths)
                      "--config" (pr-str analysis-config)
                      ]
                     (if cache-dir
                       (do (.mkdirs (java.io.File. ^String cache-dir)) ["--cache-dir" cache-dir])
                       ["--cache" "false"])
                     (when config-dir ["--config-dir" config-dir])
                     (when parallel ["--parallel"]))
        t0 (System/nanoTime)
        {:keys [out err]} (p/shell {:dir repo :out :string :err :string :continue true} (str/join " " (map #(str "'" % "'") args)))
        ms (/ (- (System/nanoTime) t0) 1e6)]
    {:ms ms :result (edn/read-string out) :err err}))

(defn field-freqs [entries]
  (->> entries (mapcat keys) frequencies (sort-by (comp - val)) (into [])))

(defn report [repo paths]
  (let [{:keys [ms result err]} (run-kondo repo paths {})
        a (:analysis result)]
    (println "==" repo paths (format "%.0f ms" ms))
    (when (seq err) (println "stderr:" (subs err 0 (min 300 (count err)))))
    (println "findings:" (count (:findings result)))
    (doseq [[k v] (sort-by key a)]
      (println (format "  %-28s %6d" k (if (coll? v) (count v) -1)))
      (when (and (sequential? v) (seq v))
        (println "     fields:" (str/join " " (map (fn [[f n]] (if (= n (count v)) (name f) (str (name f) "(" n ")"))) (field-freqs v))))))
    a))

(defn -main [& [cmd repo & paths]]
  (case cmd
    "report" (report repo paths)
    "dump" (let [{:keys [result]} (run-kondo repo paths {})]
             (spit (str scratch "/analysis-" (last (str/split repo #"/")) ".edn") (pr-str (:analysis result)))
             (println "dumped"))))
