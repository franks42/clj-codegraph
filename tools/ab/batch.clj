;; A/B batch driver (M6): runs task × arm × n with a few sessions at a time, then checks each.
;;   bb tools/ab/batch.clj phase1|phase2 [--parallel 3] [--model claude-opus-5-5]
;; Runs already recorded in ~/.clj-codegraph/ab/runs.edn (same task, arm, n) are skipped,
;; so an interrupted batch can be restarted. The order is shuffled with a fixed seed,
;; so arms are spread over time instead of running one after another.
(require '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.edn :as edn]
         '[clojure.string :as str])

(def home (System/getProperty "user.home"))
(def root (str (fs/canonicalize (fs/path (fs/parent *file*) "../.."))))
(def ab-dir (str home "/.clj-codegraph/ab"))

(def phases
  {"phase1" {:tasks ["T3" "T4" "T8" "T11" "T12"] :arms ["A" "A2" "B1" "B2" "B3" "B4"] :runs [1 2 3]}
   ;; all 13 tasks; phase 1's runs of its five tasks count (same model, doors and setup) and are skipped
   "phase2" {:tasks ["T1" "T2" "T3" "T4" "T5" "T6" "T7" "T8" "T9" "T10" "T11" "T12" "T13"]
             :arms ["A" "A2" "B1" "B2" "B3"] :runs [1 2 3]}
   ;; docs/design/harder-tasks.md; room for long lists and refactorings, the same for every arm
   "hard" {:tasks ["H1" "H2" "H3" "H4" "H5" "H6" "H7" "H8"] :arms ["PA" "PB1" "PB3"] :runs [1 2 3]
           :run-opts ["--max-turns" "120" "--budget" "8"]}})

(defn done []
  (let [f (fs/file ab-dir "runs.edn")]
    (if (fs/exists? f)
      (set (for [l (str/split-lines (slurp f)) :when (not (str/blank? l))
                 :let [r (edn/read-string l)] :when (and (:turns r) (not= 0 (:n r)) (not (:is-error r)))]
             [(:task r) (:arm r) (:n r)]))
      #{})))

(defn shuffle-with
  "A deterministic shuffle."
  [^java.util.Random rnd coll]
  (let [al (java.util.ArrayList. ^java.util.Collection coll)]
    (java.util.Collections/shuffle al rnd)
    (vec al)))

(defn log [& xs] (locking *out* (apply println (.format (java.text.SimpleDateFormat. "HH:mm:ss") (java.util.Date.)) xs) (flush)))

(defn run-one [[task arm n] model run-opts]
  (let [r (apply p/shell {:dir root :out :string :err :string :continue true :in ""}
                 "bb" "tools/ab/run.clj" task arm (str n) "--model" model run-opts)
        run-id (second (re-find #":run-id \"([^\"]+)\"" (:out r)))
        cost (second (re-find #":cost-usd ([0-9.]+)" (:out r)))]
    (if-not run-id
      (log "FAILED" task arm n (subs (str (:err r) (:out r)) 0 (min 300 (count (str (:err r) (:out r))))))
      (let [c (p/shell {:dir root :out :string :err :string :continue true :in ""}
                       "bb" "tools/ab/check.clj" (str ab-dir "/runs/" run-id))]
        (log "done" task arm n "cost" cost "→" (str/trim (:out c)))))))

(let [[phase & more] *command-line-args*
      opts (apply hash-map more)
      parallel (parse-long (get opts "--parallel" "3"))
      model (get opts "--model" "claude-opus-5-5")
      {:keys [tasks arms runs run-opts]} (or (phases phase) (throw (ex-info (str "unknown phase " phase) {})))
      all (for [t tasks a arms n runs] [t a n])
      todo (vec (remove (done) (shuffle-with (java.util.Random. 42) all)))]
  (log phase ":" (count all) "runs," (count todo) "to do," parallel "at a time, model" model)
  (let [q (java.util.concurrent.LinkedBlockingQueue. ^java.util.Collection todo)
        workers (doall (for [_ (range parallel)]
                         (future (loop [] (when-let [job (.poll q)] (run-one job model run-opts) (recur))))))]
    (run! deref workers)
    (log phase "finished")))
