(ns timing
  "S0.2 timing: full repo vs single file, with and without a warm cache (binary)."
  (:require [inventory :as inv]
            [clojure.java.io :as io]))

(def empty-cfg (str inv/scratch "/emptycfg"))

(defn cfg-dir [repo]
  (let [d (io/file repo ".clj-kondo")]
    (if (.isDirectory d) (str d) (do (.mkdirs (io/file empty-cfg)) empty-cfg))))

(defn t [repo paths opts]
  (let [{:keys [ms err]} (inv/run-kondo repo paths (assoc opts :config-dir (cfg-dir repo)))]
    (when (re-find #"Exception" (or err "")) (println "   ERR" (subs err 0 (min 200 (count err)))))
    (Math/round ^double ms)))

(defn best-of [n f] (apply min (repeatedly n f)))

(defn -main [repo file & paths]
  (let [cache (str inv/scratch "/kc-timing-" (System/currentTimeMillis))]
    (println "==" repo paths "| single file:" file)
    (println "  full, no cache (best of 3):     " (best-of 3 #(t repo paths {})) "ms")
    (println "  full, cold cache:               " (t repo paths {:cache-dir cache}) "ms")
    (println "  full, warm cache (best of 3):   " (best-of 3 #(t repo paths {:cache-dir cache})) "ms")
    (println "  file, no cache (best of 5):     " (best-of 5 #(t repo [file] {})) "ms")
    (println "  file, warm cache (best of 5):   " (best-of 5 #(t repo [file] {:cache-dir cache})) "ms")
    (println "  file, sequential, no cache:     " (best-of 5 #(t repo [file] {:parallel false})) "ms")))
