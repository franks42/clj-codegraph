(ns bench.client
  "Thin bb client and benchmark driver for the daemon comparison."
  (:require [clojure.edn :as edn])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels SocketChannel Channels]
           [java.io BufferedReader PrintWriter]))

(defn connect [sock]
  (let [ch (SocketChannel/open (UnixDomainSocketAddress/of ^String sock))]
    {:ch ch
     :r (BufferedReader. (Channels/newReader ch "UTF-8"))
     :w (PrintWriter. (Channels/newWriter ch "UTF-8"))}))

(defn call [{:keys [^PrintWriter w ^BufferedReader r]} op args]
  (.println w (pr-str {:op op :args args}))
  (.flush w)
  (let [resp (edn/read-string (.readLine r))]
    (when (:error resp) (throw (ex-info (:error resp) {:op op})))
    resp))

(defn timed [c op args]
  (let [t0 (System/nanoTime)
        resp (call c op args)]
    [(/ (- (System/nanoTime) t0) 1e6) resp]))

(defn pct [xs p]
  (let [v (vec (sort xs))]
    (nth v (min (dec (count v)) (int (Math/floor (* p (count v))))))))

(defn summarize [ms]
  {:n (count ms) :p50 (pct ms 0.5) :p95 (pct ms 0.95) :max (apply max ms)})

(def read-ops [:callers1 :callers3 :def :pull50 :fulltext])

(defn op-args [op fqns i]
  (let [fqn (nth fqns (mod i (count fqns)))]
    (case op
      (:callers1 :callers3 :def :impact-rule :impact-bfs) {:fqn fqn}
      :pull50 {:fqns (vec (take 50 (drop (mod i (count fqns)) (cycle fqns))))}
      :fulltext {:text (let [v ["config" "load" "parse" "user" "request" "handler" "cache" "file" "token"
                         "session" "query" "index" "map" "vector" "transform" "validate" "render" "db"]]
                  (str (nth v (mod i 18)) " " (nth v (mod (quot i 18) 18))))}
      :edges {:bust (str (System/nanoTime))}
      :tx10k {:fqns fqns}
      :reindex-file {:file (str "src/app/ns" (mod (* 13 i) 500) ".clj")})))

(defn run-op [c op fqns n & [offset]]
  (let [ms (mapv (fn [i] (first (timed c op (op-args op fqns (+ i (or offset 0)))))) (range n))]
    (summarize ms)))

(defn fmt [m] (into {} (map (fn [[k v]] [k (if (double? v) (/ (Math/round (* 100 v)) 100.0) v)]) m)))

(defn bench [sock]
  (let [c (connect sock)
        fqns (:ok (call c :sample-fqns {:n 500}))
        n 100]
    (call c :ping {})
    ;; warm-up
    (doseq [op read-ops] (run-op c op fqns 10 450))
    (println "single client")
    (doseq [op read-ops] (println " " op (fmt (run-op c op fqns n))))
    (doseq [[op k] [[:impact-bfs 20] [:edges 10]]]
      (println " " op (fmt (run-op c op fqns k))))
    (println "3 parallel clients (same read-op mix, each its own connection)")
    (let [results (->> (range 3)
                       (mapv (fn [k] (future (let [c2 (connect sock)]
                                               (into {} (for [op read-ops]
                                                          [op (mapv (fn [i] (first (timed c2 op (op-args op fqns (+ i (* 100 (inc k)))))))
                                                                    (range n))]))))))
                       (mapv deref))]
      (doseq [op read-ops]
        (println " " op (fmt (summarize (mapcat op results))))))
    (println "writes")
    (println "  :reindex-file" (fmt (run-op c :reindex-file fqns 20)))
    (println "  :tx10k" (fmt (run-op c :tx10k fqns 10)))
    (println "  stats" (:ok (call c :stats {})))))

(defn -main [sock cmd & args]
  (case cmd
    "bench" (do (println "== run 1 (cold)") (bench sock) (println "== run 2 (warm)") (bench sock))
    "load" (let [[nv nu dir] args
                 c (connect sock)]
             (println :open (call c :open {:dir dir}))
             (println :load (call c :load {:n-vars (parse-long nv) :n-usages (parse-long nu)})))
    "impact" (let [c (connect sock)
                   fqns (:ok (call c :sample-fqns {:n 50}))]
               (doseq [[op k] [[:impact-bfs 10] [:impact-rule 5]]]
                 (println " " op (fmt (run-op c op fqns k)))))
    "open" (println (call (connect sock) :open {:dir (first args)}))
    "q1" (let [c (connect sock)] (println (call c (keyword (first args)) (edn/read-string (second args)))))))
