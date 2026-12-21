;; Harder tasks (docs/design/harder-tasks.md): results per arm against the pass mark.
;;   bb tools/ab/report_hard.clj
(require '[babashka.fs :as fs] '[clojure.edn :as edn] '[clojure.string :as str])
(def ab-dir (str (System/getProperty "user.home") "/.clj-codegraph/ab"))
(def arms ["PA" "PB1" "PB3"])
(def list-tasks ["H1" "H2" "H3" "H4" "H5" "H8"])
(def runs (for [d (sort (map str (fs/glob (str ab-dir "/runs") "H*")))
                :let [s (edn/read-string (slurp (str d "/summary.edn"))) c (edn/read-string (slurp (str d "/check.edn")))]
                :when (and (pos? (:n s)) (:turns s) (not (:is-error s)))]
            (assoc s :check c)))
(def cell (group-by (juxt :task :arm) runs))
(defn tokens [r] (reduce + (remove nil? (vals (:tokens r)))))
(defn mean [xs] (/ (reduce + xs) (double (count xs))))
(defn table [head rows]
  (let [all (cons head rows) w (apply map (fn [& cs] (apply max (map count cs))) all)
        line #(str "| " (str/join " | " (map (fn [c n] (format (str "%-" n "s") c)) % w)) " |")]
    (println (line head)) (println (line (map #(apply str (repeat % "-")) w))) (run! (comp println line) rows) (println)))
(def tasks (sort (distinct (map :task runs))))
(defn per-task [title f] (println title "\n") (table (into ["Task"] arms) (for [t tasks] (into [t] (map #(f (cell [t %])) arms)))))
(per-task "Success" #(format "%d/%d" (count (filter (comp true? :success :check) %)) (count %)))
(per-task "Missed / wrong items, all runs" #(if-let [cs (seq (filter :recall (map :check %)))] (format "%d / %d" (reduce + (map (comp count :missing) cs)) (reduce + (map (comp count :wrong) cs))) "-"))
(per-task "Mean tokens (k)" #(format "%.0f" (/ (mean (map tokens %)) 1000)))
(per-task "Mean cost $" #(format "%.2f" (mean (map :cost-usd %))))
(per-task "Mean requests" #(format "%.1f" (mean (map :requests %))))
(per-task "Runs using cg" #(format "%d/%d" (count (filter (comp pos? :codegraph-calls) %)) (count %)))
(defn ratio [f arm pick] (Math/exp (mean (for [t tasks] (Math/log (/ (mean (map f (pick (cell [t arm])))) (mean (map f (pick (cell [t "PA"]))))))))))
(defn with-interval [f arm]
  (let [rnd (java.util.Random. 42) pick (fn [rs] (let [v (vec rs)] (doall (repeatedly (count v) #(v (.nextInt rnd (count v)))))))
        xs (vec (sort (repeatedly 1000 #(ratio f arm pick))))]
    (format "%.2f (%.2f-%.2f)" (ratio f arm identity) (xs 25) (xs 974))))
(println "Totals\n")
(table ["Arm" "Success" "Missed" "Wrong" "Tokens vs PA" "Cost vs PA" "Time vs PA" "Cost $"]
       (for [a arms :let [rs (filter #(= a (:arm %)) runs) ls (filter (comp (set list-tasks) :task) rs)]]
         [a (format "%d/%d" (count (filter (comp true? :success :check) rs)) (count rs))
          (str (reduce + (map (comp count :missing :check) ls))) (str (reduce + (map (comp count :wrong :check) ls)))
          (with-interval tokens a) (with-interval :cost-usd a) (with-interval :duration-ms a) (format "%.2f" (reduce + (map :cost-usd rs)))]))
;; the same ratios with the tasks resampled too: would another choice of tasks give the same answer?
(println "Tasks resampled as well (95%)\n")
(table ["Arm" "Tokens vs PA" "Cost vs PA"]
       (for [a ["PB1" "PB3"]]
         (into [a] (for [f [tokens :cost-usd]
                         :let [rnd (java.util.Random. 42)
                               pick (fn [xs] (let [v (vec xs)] (doall (repeatedly (count v) #(v (.nextInt rnd (count v)))))))
                               one (fn [] (Math/exp (mean (for [t (pick tasks)] (Math/log (/ (mean (map f (pick (cell [t a])))) (mean (map f (pick (cell [t "PA"]))))))))))
                               xs (vec (sort (repeatedly 1000 one)))]]
                     (format "%.2f-%.2f" (xs 25) (xs 974))))))
