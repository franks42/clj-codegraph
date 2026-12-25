(ns clj-codegraph.logdb
  "The daemon's event log database (design §6.4): high-volume events (requests,
  jobs, watcher-driven indexing, effects) in a separate Datalevin database, so
  logging never waits on graph writes and history can be queried with Datalog.

  - One database per ISO week (<dir>/2026-W51); retention deletes whole weeks.
  - Asynchronous: log calls enqueue; one writer thread transacts in batches.
    If the queue overflows (100k events), events are dropped and counted.
  - Correlation ids pulled out of an event's :data into their own indexed
    attributes: :req-id :job :snap :client :op :fqn :ms.
  - The EDN-lines file (clj-codegraph.telemetry) stays as the fallback."
  (:require [clj-codegraph.lmdb :as lmdb]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [datalevin.core :as d])
  (:import [java.time Instant LocalDate ZoneId]
           [java.time.temporal IsoFields]
           [java.util ArrayList]
           [java.util.concurrent LinkedBlockingQueue TimeUnit]))

(def schema
  {:ev/ts     {:db/valueType :db.type/long}
   :ev/level  {:db/valueType :db.type/keyword}
   :ev/id     {:db/valueType :db.type/keyword}
   :ev/ns     {:db/valueType :db.type/string}
   :ev/line   {:db/valueType :db.type/long}
   :ev/msg    {:db/valueType :db.type/string}
   :ev/error  {:db/valueType :db.type/string}
   :ev/data   {:db/valueType :db.type/string}
   :ev/req-id {:db/valueType :db.type/string}
   :ev/job    {:db/valueType :db.type/string}
   :ev/snap   {:db/valueType :db.type/string}
   :ev/client {:db/valueType :db.type/string}
   :ev/op     {:db/valueType :db.type/keyword}
   :ev/fqn    {:db/valueType :db.type/string}
   :ev/ms     {:db/valueType :db.type/long}})

(def ^:private max-queue 100000)
(def ^:private max-data-chars 4000)

(defn week-of
  "ISO week label for an epoch-ms timestamp, e.g. 2026-W51."
  [ts]
  (let [date (LocalDate/ofInstant (Instant/ofEpochMilli ts) (ZoneId/systemDefault))]
    (format "%d-W%02d" (.get date IsoFields/WEEK_BASED_YEAR) (.get date IsoFields/WEEK_OF_WEEK_BASED_YEAR))))

(defn- week-dirs [dir]
  (->> (.listFiles (io/file dir))
       (filter #(and (.isDirectory ^java.io.File %) (re-matches #"\d{4}-W\d{2}" (.getName ^java.io.File %))))
       (sort-by #(.getName ^java.io.File %))))

(defn- delete-tree [f]
  (doseq [x (reverse (file-seq (io/file f)))] (io/delete-file x true)))

(defn- prune!
  "Delete week databases older than `weeks` weeks (whole directories)."
  [dir weeks current]
  (let [all (week-dirs dir)
        keep (set (take-last weeks (map #(.getName ^java.io.File %) all)))]
    (doseq [f all
            :let [n (.getName ^java.io.File f)]
            :when (and (not (keep n)) (not= n current))]
      (delete-tree f))))

(defn- ->tx
  "Event map (from telemetry) → transaction map."
  [{:keys [ts level id ns line msg data error]}]
  (let [data (when (map? data) data)
        s (fn [v] (when (some? v) (str v)))]
    (cond-> {:ev/ts ts :ev/level (or level :info) :ev/id (or id :unknown/event)}
      ns (assoc :ev/ns (str ns))
      line (assoc :ev/line (long line))
      msg (assoc :ev/msg (str msg))
      error (assoc :ev/error (pr-str error))
      data (assoc :ev/data (let [t (pr-str data)] (if (> (count t) max-data-chars) (str (subs t 0 max-data-chars) "…") t)))
      (:req-id data) (assoc :ev/req-id (s (:req-id data)))
      (:job data) (assoc :ev/job (s (:job data)))
      (:snap data) (assoc :ev/snap (s (:snap data)))
      (:client data) (assoc :ev/client (s (:client data)))
      (keyword? (:op data)) (assoc :ev/op (:op data))
      (:fqn data) (assoc :ev/fqn (s (:fqn data)))
      (number? (:ms data)) (assoc :ev/ms (long (:ms data))))))

(defn start!
  "Open the log database dir and start the writer thread. Options:
  :retention-weeks (default 4). Returns the log handle."
  [dir & {:keys [retention-weeks] :or {retention-weeks 4}}]
  (.mkdirs (io/file dir))
  (let [h {:dir (str dir)
           :retention retention-weeks
           :queue (LinkedBlockingQueue.)
           :conns (atom {})                ; week → conn (only the daemon opens these)
           :dropped (atom 0)
           :written (atom 0)
           :stopped (atom false)
           :done (promise)}
        conn-for (fn [week]
                   (or (get @(:conns h) week)
                       (let [c (d/get-conn (lmdb/prepare! (str dir "/" week)) schema {:validate-data? false})]
                         (swap! (:conns h) assoc week c)
                         (prune! dir retention-weeks week)
                         c)))]
    (future
      (try
        (loop []
          (let [batch (ArrayList.)
                first-ev (.poll ^LinkedBlockingQueue (:queue h) 250 TimeUnit/MILLISECONDS)]
            (when first-ev
              (.add batch first-ev)
              (.drainTo ^LinkedBlockingQueue (:queue h) batch 999)
              (doseq [[week evs] (group-by (comp week-of :ts) batch)]
                (try
                  (let [write! #(d/transact! (conn-for week) (mapv ->tx evs))]
                    (try (write!)
                         (catch Throwable _ ; perhaps the semaphore is gone: a fresh connection makes a new one
                           (when-let [c (get @(:conns h) week)]
                             (swap! (:conns h) dissoc week)
                             (try (d/close c) (catch Throwable _)))
                           (write!))))
                  (swap! (:written h) + (count evs))
                  (catch Throwable e
                    (binding [*out* *err*] (println "logdb: batch failed:" (ex-message e)))))))
            (when-not (and @(:stopped h) (nil? first-ev))
              (recur))))
        (finally (deliver (:done h) true))))
    (assoc h :conn-for conn-for)))

(defn log!
  "Enqueue one event (non-blocking). Events beyond the queue limit are dropped and counted."
  [h event]
  (if (< (.size ^LinkedBlockingQueue (:queue h)) max-queue)
    (.offer ^LinkedBlockingQueue (:queue h) event)
    (swap! (:dropped h) inc)))

(defn stop!
  "Flush the queue and close the databases."
  [h]
  (reset! (:stopped h) true)
  (deref (:done h) 10000 nil)
  (doseq [[_ c] @(:conns h)] (try (d/close c) (catch Throwable _)))
  (reset! (:conns h) {}))

(defn stats [h]
  {:dir (:dir h) :queued (.size ^LinkedBlockingQueue (:queue h)) :written @(:written h)
   :dropped @(:dropped h) :weeks (mapv #(.getName ^java.io.File %) (week-dirs (:dir h)))})

(def ^:private level-rank {:trace 0 :debug 10 :info 20 :warn 30 :error 40 :fatal 50 :report 50})

(defn- ->event [db eid]
  (let [e (d/pull db '[*] eid)
        data (some-> (:ev/data e) (#(try (edn/read-string {:default tagged-literal} %) (catch Exception _ %))))]
    (cond-> {:ts (:ev/ts e) :time (str (Instant/ofEpochMilli (:ev/ts e))) :level (:ev/level e) :id (:ev/id e)}
      (:ev/ns e) (assoc :ns (:ev/ns e))
      (:ev/msg e) (assoc :msg (:ev/msg e))
      (:ev/error e) (assoc :error (:ev/error e))
      data (assoc :data data))))

(defn query
  "Events, newest first. Filters: :since/:until (epoch ms), :id (keyword, or a
  string matched as a substring of the id), :level (minimum), :req-id, :job,
  :snap, :client, :op, :fqn, :limit (default 50)."
  [h {:keys [since until id level req-id job snap client op fqn limit] :or {limit 50}}]
  (let [now (System/currentTimeMillis)
        since (or since (- now (* 3600 1000)))
        until (or until now)
        weeks (set (map week-of (range since (+ until 1) (* 24 3600 1000))))
        weeks (conj weeks (week-of until))
        present (set (map #(.getName ^java.io.File %) (week-dirs (:dir h))))
        min-rank (level-rank (keyword (or level :trace)) 0)
        eq {:ev/req-id req-id :ev/job job :ev/snap snap :ev/client client
            :ev/op (some-> op keyword) :ev/fqn (some-> fqn str)}
        id-kw (when (keyword? id) id)
        id-sub (when (string? id) id)]
    (->> (for [w (sort weeks) :when (present w)
               :let [db (d/db ((:conn-for h) w))
                     eids (d/q '[:find [?e ...] :in $ ?lo ?hi
                                 :where [?e :ev/ts ?t] [(<= ?lo ?t)] [(<= ?t ?hi)]]
                               db since until)]
               eid eids
               :let [e (d/pull db '[:ev/ts :ev/level :ev/id :ev/req-id :ev/job :ev/snap :ev/client :ev/op :ev/fqn] eid)]
               :when (and (>= (level-rank (:ev/level e) 0) min-rank)
                          (or (nil? id-kw) (= id-kw (:ev/id e)))
                          (or (nil? id-sub) (str/includes? (str (:ev/id e)) id-sub))
                          (every? (fn [[k v]] (or (nil? v) (= v (get e k)))) eq))]
           [(:ev/ts e) db eid])
         (sort-by first >)
         (take limit)
         (mapv (fn [[_ db eid]] (->event db eid))))))
