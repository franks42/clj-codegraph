(ns clj-codegraph.jobs
  "The daemon's job queue (design §6.3, M4). Writers (agents, file watchers,
  ingestion workers) submit jobs; one worker thread runs them in order, so the
  database sees one writer at a time.

  De-duplication by output key (the snapshot id):
  - a job for a key that is already queued returns the queued job;
  - a job for a key that is running marks it for one more run afterwards, so a
    burst of edits (a branch switch) costs at most two runs, and the last run
    sees the final state.

  A job is a map: {:id :key :kind :opts :status (:queued :running :done :failed)
                   :submitted :started :finished :result :error :writer}."
  (:require [taoensso.trove :as log])
  (:import [java.util.concurrent LinkedBlockingQueue TimeUnit]))

(def ^:private keep-finished 500)

(defn- now [] (System/currentTimeMillis))

(defn create
  "A queue that runs (run-fn opts) for each job on one worker thread.
  key-fn: opts → de-duplication key."
  [run-fn key-fn]
  {:run-fn run-fn
   :key-fn key-fn
   :queue (LinkedBlockingQueue.)
   :jobs (atom {})        ; id → job
   :active (atom {})      ; key → id of the queued or running job
   :rerun (atom #{})      ; keys to run once more after the running job
   :promises (atom {})    ; id → promise of the finished job
   :stopped (atom false)})

(defn job [q id] (get @(:jobs q) id))

(defn jobs
  "Recent jobs, newest first."
  [q]
  (->> (vals @(:jobs q)) (sort-by :submitted >) vec))

(defn- enqueue! [q opts writer]
  (let [id (str (random-uuid))
        k ((:key-fn q) opts)
        j {:id id :key k :kind (:kind opts) :opts opts :status :queued :submitted (now) :writer writer}]
    (swap! (:jobs q) assoc id j)
    (swap! (:active q) assoc k id)
    (swap! (:promises q) assoc id (promise))
    (.put ^LinkedBlockingQueue (:queue q) id)
    (log/log! {:level :debug :id ::queued :data {:job id :key k :writer writer}})
    j))

(defn submit!
  "Submit a job. Returns the job that will produce the result: a new one, the
  already queued one for the same key, or the running one (marked for a rerun)."
  [q opts writer]
  (locking q
    (let [k ((:key-fn q) opts)
          existing (some->> (get @(:active q) k) (job q))]
      (case (:status existing)
        :queued (do (log/log! {:level :debug :id ::deduplicated :data {:job (:id existing) :key k :writer writer}})
                    existing)
        :running (do (swap! (:rerun q) conj k)
                     (log/log! {:level :debug :id ::rerun-requested :data {:job (:id existing) :key k :writer writer}})
                     (assoc existing :rerun-requested true))
        (enqueue! q opts writer)))))

(defn await-job
  "Block until job id finishes (or timeout-ms passes). Returns the job."
  [q id timeout-ms]
  (if-let [p (get @(:promises q) id)]
    (deref p timeout-ms (assoc (job q id) :timed-out true))
    (job q id)))

(defn- trim! [q]
  (let [done (->> (vals @(:jobs q)) (filter #(#{:done :failed} (:status %))) (sort-by :finished >))]
    (when (> (count done) keep-finished)
      (let [old (map :id (drop keep-finished done))]
        (swap! (:jobs q) #(apply dissoc % old))
        (swap! (:promises q) #(apply dissoc % old))))))

(defn- run-one! [q id]
  (let [{:keys [key opts writer]} (job q id)
        _ (swap! (:jobs q) update id assoc :status :running :started (now))
        outcome (try {:status :done :result ((:run-fn q) opts)}
                     (catch Throwable e
                       {:status :failed :error (or (ex-message e) (str (class e)))}))
        finished (merge (job q id) outcome {:finished (now)})]
    (swap! (:jobs q) assoc id finished)
    (locking q
      (when (= id (get @(:active q) key)) (swap! (:active q) dissoc key))
      (when (contains? @(:rerun q) key)
        (swap! (:rerun q) disj key)
        (enqueue! q opts (str writer " (rerun)"))))
    (some-> (get @(:promises q) id) (deliver finished))
    (trim! q)))

(defn start!
  "Start the worker thread. Returns the queue."
  [q]
  (future
    (loop []
      (when-not @(:stopped q)
        (when-let [id (.poll ^LinkedBlockingQueue (:queue q) 500 TimeUnit/MILLISECONDS)]
          (try (run-one! q id)
               (catch Throwable e
                 (log/log! {:level :error :id ::worker-error :data {:job id :error (ex-message e)}}))))
        (recur))))
  q)

(defn stop! [q] (reset! (:stopped q) true))
