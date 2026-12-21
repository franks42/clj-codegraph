;; Phase results per arm, from ~/.clj-codegraph/ab/runs/*/{summary,check}.edn.
;;   bb tools/ab/report.clj [arm...]      markdown tables on stdout (default: all six arms)
;; e.g. phase 2: bb tools/ab/report.clj A A2 B1 B2 B3   (B4 only ran phase 1's tasks)
;; Dry runs (n = 0) are left out.
(require '[babashka.fs :as fs] '[cheshire.core :as json] '[clojure.edn :as edn] '[clojure.string :as str])

(def ab-dir (str (System/getProperty "user.home") "/.clj-codegraph/ab"))
(def arms (or (seq *command-line-args*) ["A" "A2" "B1" "B2" "B3" "B4"]))

;; counted from the transcript: summaries from before 2026-12-20 21:00 lack :requests and took any
;; path containing "clojure-lsp" for a call
(defn recount [d]
  (let [msgs (->> (str/split-lines (slurp (str d "/transcript.jsonl")))
                  (filter #(str/includes? % "\"type\":\"assistant\""))
                  (keep #(try (json/parse-string % true) (catch Exception _ nil)))
                  (filter #(= "assistant" (:type %))))
        cmds (for [m msgs c (get-in m [:message :content]) :when (and (= "tool_use" (:type c)) (= "Bash" (:name c)))]
               (str (get-in c [:input :command])))]
    {:requests (count (distinct (map #(get-in % [:message :id]) msgs)))
     :clojure-lsp-calls (count (filter #(re-find #"(^|[;&|(`\n]|time )\s*clojure-lsp\s+[a-z-]" %) cmds))}))

(defn load-runs []
  (for [d (fs/list-dir (str ab-dir "/runs"))
        :let [s (fs/file d "summary.edn") c (fs/file d "check.edn")]
        :when (and (fs/exists? s) (fs/exists? c))
        :let [summary (edn/read-string (slurp s)) check (edn/read-string (slurp c))]
        :when (pos? (:n summary 0))]
    (merge summary (recount d) {:success (:success check)})))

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
     (format "%.1f" (mean (map :requests rs)))
     (format "%.0f" (/ (median (map :duration-ms rs)) 1000.0))
     (format "%.1f" (mean (map :grep-calls rs)))
     (format "%.1f" (mean (map #(+ (:codegraph-calls % 0) (:clojure-lsp-calls % 0)) rs)))
     (format "%d/%d" tool-users (count rs))
     (format "%.0f" (mean (map #(:setup-ms % 0) rs)))]))

;; per task, an arm's mean over A's mean; then the geometric mean over tasks, so every task weighs
;; the same. The 95% interval resamples the runs within each task and arm (fixed seed).
(defn ratio [f by-cell tasks arm pick]
  (Math/exp (mean (for [t tasks] (Math/log (/ (mean (map f (pick (by-cell [t arm])))) (mean (map f (pick (by-cell [t "A"]))))))))))
(defn interval [f by-cell tasks arm]
  (let [rnd (java.util.Random. 42)
        pick (fn [rs] (let [v (vec rs)] (doall (repeatedly (count v) #(v (.nextInt rnd (count v)))))))
        xs (vec (sort (repeatedly 1000 #(ratio f by-cell tasks arm pick))))]
    [(xs 25) (xs 974)]))

(let [runs (filter (comp (set arms) :arm) (load-runs))
      header ["Arm" "Success" "Cost $" "Tokens" "Requests" "Median s" "Greps" "Tool calls" "Used tool" "Setup ms"]
      by-arm (group-by :arm runs)
      tasks (sort (distinct (map :task runs)))]
  (println "## Against A, per task (ratio, 95% interval)\n")
  (let [by-cell (group-by (juxt :task :arm) runs)
        cell (fn [f a] (let [[lo hi] (interval f by-cell tasks a)] (format "%.2f (%.2f-%.2f)" (ratio f by-cell tasks a identity) lo hi)))]
    (println (pad (cons ["Arm" "Cost" "Tokens" "Requests" "Time"]
                        (for [a arms :when (and (not= a "A") (every? #(by-cell [% a]) tasks))]
                          [a (cell :cost-usd a) (cell tokens a) (cell :requests a) (cell :duration-ms a)])))))
  (println "\n## All tasks\n")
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
                                  (format "%.2f" (mean (map :cost-usd rs)))))))))
  (println "\n## Runs that used the arm's tool, by task\n")
  (println (pad (cons (cons "Task" arms)
                      (for [t tasks]
                        (cons t (for [a arms :let [rs (filter #(= t (:task %)) (by-arm a))]]
                                  (format "%d/%d" (count (filter #(pos? (+ (:codegraph-calls % 0) (:clojure-lsp-calls % 0))) rs)) (count rs)))))))))
