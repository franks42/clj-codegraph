;; Phase results per arm, from ~/.clj-codegraph/ab/runs/*/{summary,check}.edn.
;;   bb tools/ab/report.clj [--phase 1]      markdown tables on stdout
;; Dry runs (n = 0) are left out.
(require '[babashka.fs :as fs] '[clojure.edn :as edn] '[clojure.string :as str])

(def ab-dir (str (System/getProperty "user.home") "/.clj-codegraph/ab"))
(def arms ["A" "A2" "B1" "B2" "B3" "B4"])

(defn load-runs []
  (for [d (fs/list-dir (str ab-dir "/runs"))
        :let [s (fs/file d "summary.edn") c (fs/file d "check.edn")]
        :when (and (fs/exists? s) (fs/exists? c))
        :let [summary (edn/read-string (slurp s)) check (edn/read-string (slurp c))]
        :when (pos? (:n summary 0))]
    (assoc summary :success (:success check))))

(defn tokens [r] (let [t (:tokens r)] (+ (:input t 0) (:output t 0) (:cache-read t 0) (:cache-write t 0))))
(defn mean [xs] (if (seq xs) (/ (reduce + xs) (double (count xs))) 0.0))
(defn median [xs] (if (seq xs) (let [v (vec (sort xs)) n (count v)] (if (odd? n) (v (quot n 2)) (/ (+ (v (dec (quot n 2))) (v (quot n 2))) 2.0))) 0))
(defn pad [rows]
  (let [w (apply map (fn [& cells] (apply max (map count cells))) rows)
        line (fn [cells] (str "| " (str/join " | " (map #(format (str "%-" %2 "s") %1) cells w)) " |"))]
    (str/join "\n" (concat [(line (first rows)) (line (map #(apply str (repeat % "-")) w))] (map line (rest rows))))))

(defn row [label rs]
  (let [ok (count (filter true? (map :success rs)))
        tool-users (count (filter #(pos? (+ (:codegraph-calls % 0) (:clojure-lsp-calls % 0))) rs))]
    [label
     (format "%d/%d" ok (count rs))
     (format "%.2f" (mean (map :cost-usd rs)))
     (format "%.0fk" (/ (mean (map tokens rs)) 1000))
     (format "%.1f" (mean (map :turns rs)))
     (format "%.0f" (/ (median (map :duration-ms rs)) 1000.0))
     (format "%.1f" (mean (map :grep-calls rs)))
     (format "%.1f" (mean (map #(+ (:codegraph-calls % 0) (:clojure-lsp-calls % 0)) rs)))
     (format "%d/%d" tool-users (count rs))
     (format "%.0f" (mean (map #(:setup-ms % 0) rs)))]))

(let [runs (load-runs)
      header ["Arm" "Success" "Cost $" "Tokens" "Turns" "Median s" "Greps" "Tool calls" "Used tool" "Setup ms"]
      by-arm (group-by :arm runs)
      tasks (sort (distinct (map :task runs)))]
  (println "## All tasks\n")
  (println (pad (cons header (for [a arms :when (by-arm a)] (row a (by-arm a))))))
  (println "\n## Success by task\n")
  (println (pad (cons (cons "Task" arms)
                      (for [t tasks]
                        (cons t (for [a arms :let [rs (filter #(= t (:task %)) (by-arm a))]]
                                  (format "%d/%d" (count (filter true? (map :success rs))) (count rs))))))))
  (println "\n## Mean cost $ by task\n")
  (println (pad (cons (cons "Task" arms)
                      (for [t tasks]
                        (cons t (for [a arms :let [rs (filter #(= t (:task %)) (by-arm a))]]
                                  (format "%.2f" (mean (map :cost-usd rs))))))))))
