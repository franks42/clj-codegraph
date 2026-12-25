(ns clj-codegraph.server
  "The daemon (M4): newline-delimited EDN over a Unix domain socket, one thread
  per connection. It is the only process that opens the database (design §6.2).
  Reads run on the connection threads; writes go through the job queue
  (clj-codegraph.jobs), one at a time. File watchers (bin/cg-watch) are clients
  that submit jobs.

  Request:  {:op kw :args map :repo path? :snap id? :req-id str}
  Response: {:ok result :ms n :snap id :req-id str} or {:error msg :type kw :data map :req-id str}"
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.explain :as explain]
            [clj-codegraph.git :as git]
            [clj-codegraph.index :as index]
            [clj-codegraph.jobs :as jobs]
            [clj-codegraph.logdb :as logdb]
            [clj-codegraph.telemetry :as telemetry]
            [clj-codegraph.query :as query]
            [clj-codegraph.store :as store]
            [clojure.edn :as edn]
            [datalevin.core :as d]
            [taoensso.trove :as log])
  (:import [java.io BufferedReader PrintWriter]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels Channels ServerSocketChannel]
           [java.util.concurrent TimeUnit TimeoutException]))

(def default-timeout-ms 10000)

;; Effects are derived per snapshot (design §7): cache them by snapshot id and version.
(defonce ^:private effects-cache (atom {}))

(defn- snapshot-version [db snap-id]
  (d/q '[:find ?t . :in $ ?id :where [?s :snap/id ?id] [?s :snap/indexed-at ?t]] db snap-id))

(defn- cached-effects [db snap-id fvs]
  (let [v [(snapshot-version db snap-id) (fx/overrides-version db snap-id)]
        hit (get @effects-cache snap-id)]
    (if (= v (:version hit))
      (:value hit)
      (let [value (fx/compute db snap-id fvs)]
        (log/log! {:level :debug :id ::effects-computed
                   :data {:snap snap-id :nodes (:nodes value) :ms (:ms value) :overrides (:overrides value)}})
        (swap! effects-cache assoc snap-id {:version v :value value})
        value))))

;; A snapshot's file versions and paths, cached by snapshot version (M1 note:
;; every snapshot-scoped query needs them; recomputing costs ~1 ms per 100 files).
(defonce ^:private context-cache (atom {}))

(defn- snapshot-context [db snap-id]
  (let [v (snapshot-version db snap-id)
        hit (get @context-cache snap-id)]
    (if (and v (= v (:version hit)))
      (assoc (:ctx hit) :db db)
      (let [ctx (query/context db snap-id)]
        (swap! context-cache assoc snap-id {:version v :ctx (dissoc ctx :db)})
        ctx))))

(defn- full-context [db snap-id]
  (let [ctx (snapshot-context db snap-id)]
    (assoc ctx :effects (delay (cached-effects db (:snap ctx) (:fvs ctx))))))

;;; ---------------------------------------------------------------- health

(def broken-exit-code 75)

(defn- exit-broken!
  "The database can't be written any more, and opening it again helps: exit, and let the
  supervisor (cg-daemon) start a new daemon. Closing normally may take 20 s at most."
  []
  (doto (Thread. ^Runnable (fn [] (Thread/sleep 20000) (.halt (Runtime/getRuntime) broken-exit-code)))
    (.setDaemon true) (.start))
  (System/exit broken-exit-code))

(defn- maybe-database?
  "Could this error come from the database? Our own errors have a :type; Datalevin's have
  none, or one such as :lmdb/read-transaction."
  [e]
  (let [t (:type (ex-data e))]
    (or (nil? t) (and (keyword? t) (= "lmdb" (namespace t))))))

(defn- check-after!
  "After an error that may come from the database: is it still writable?
  If not, call on-broken, once. In the background, so the client gets its answer."
  [{:keys [conn health on-broken]} e]
  (when (and health (maybe-database? e) (compare-and-set! health :ok :checking))
    (future
      (if (store/writable? conn)
        (reset! health :ok)
        (do (reset! health :broken)
            (log/log! {:level :error :id ::database-broken :data {:error (ex-message e)}})
            (on-broken))))))

;;; ---------------------------------------------------------------- jobs

(defn job-key
  "De-duplication key of an index job: the snapshot it writes."
  [{:keys [repo kind rev]}]
  (let [root (git/repo-root repo)]
    (if (= :commit kind)
      (str "commit:" (git/resolve-commit root (or rev "HEAD")))
      (str "worktree:" root))))

(defn- run-index-job
  "Index a snapshot. A worktree CAS conflict means another writer moved the
  snapshot between read and write: retry, up to 3 times (design §6.3)."
  [conn opts]
  (loop [attempt 1]
    (let [r (index/index-snapshot! conn opts)]
      (if (and (= :conflict (:snapshot r)) (< attempt 3))
        (do (log/log! {:level :info :id ::cas-retry :data {:snap (:snap r) :attempt attempt}})
            (recur (inc attempt)))
        r))))

(defn- job-view [j]
  (when j (dissoc j :opts)))

(defn- index-opts [req args]
  {:repo (or (:repo args) (:repo req))
   :kind (keyword (or (:kind args) :worktree))
   :rev (or (:rev args) "HEAD")
   :writer (or (:writer args) (:client req) "cli")})

(defn default-socket [] (str (System/getProperty "user.home") "/.clj-codegraph/cg.sock"))

(defonce ^:private repo-roots (atom {}))

(defn- canonical-root
  "git's top-level path for a path inside a repo (symlinks resolved, e.g. /var →
  /private/var on macOS), cached: snapshot ids are built from it."
  [path]
  (or (get @repo-roots path)
      (let [root (git/repo-root path)]
        (swap! repo-roots assoc path root)
        root)))

(defn- snapshot-for
  "An explicit :snap wins; otherwise the live worktree snapshot of :repo (design §6.5)."
  [{:keys [snap repo]}]
  (or snap
      (when repo (str "worktree:" (canonical-root repo)))
      (throw (ex-info "no snapshot: pass :snap or :repo" {:type :no-snapshot}))))

(defn- run-op [{:keys [conn queue]} {:keys [op args] :as req}]
  (case op
    :ping {:pong true}
    :stats (cond-> (store/stats (d/db conn))
             (telemetry/log-db) (assoc :log-db (logdb/stats (telemetry/log-db))))
    ;; the daemon's event log (design §6.4)
    :events (if-let [h (telemetry/log-db)]
              (let [evs (logdb/query h args)] {:total (count evs) :items evs})
              (throw (ex-info "no log database in this process" {:type :no-log-db})))
    :snapshots (mapv #(store/describe-snapshot (d/db conn) %) (store/snapshot-ids (d/db conn)))
    ;; writes: through the queue. :index waits for the result, :submit doesn't.
    :submit (job-view (jobs/submit! queue (index-opts req args) (:writer (index-opts req args))))
    :index (let [o (index-opts req args)
                 j (jobs/submit! queue o (:writer o))
                 done (jobs/await-job queue (:id j) (* 30 60 1000))]
             (if (= :failed (:status done))
               (throw (ex-info (str "index job failed: " (:error done)) {:type :job-failed :job (:id done)}))
               (:result done)))
    :job (or (job-view (jobs/job queue (:id args)))
             (throw (ex-info (str "no such job: " (:id args)) {:type :not-found})))
    :jobs (let [js (jobs/jobs queue)]
            {:total (count js) :items (mapv job-view (take (or (:limit args) 20) js))})
    ;; explanations (graph-only data): small writes straight through the single committer
    :explain-add (explain/add! conn (full-context (d/db conn) (snapshot-for req)) args)
    :explain-review (explain/review! conn (d/db conn) args)
    :explain (explain/explanations (full-context (d/db conn) (snapshot-for req)) args)
    :diff (let [db (d/db conn)]
            (query/diff (full-context db (or (:from args) (throw (ex-info "diff needs :from" {:type :bad-request}))))
                        (full-context db (or (:to args) (snapshot-for req)))
                        args))
    (if-let [f (get query/ops op)]
      (f (full-context (d/db conn) (snapshot-for req)) args)
      (throw (ex-info (str "unknown op " op) {:type :unknown-op})))))

(defn- with-timeout [ms f]
  (let [fut (future (f))]
    (try
      (.get ^java.util.concurrent.Future fut ms TimeUnit/MILLISECONDS)
      (catch TimeoutException _
        (future-cancel fut)
        (throw (ex-info (str "timed out after " ms " ms") {:type :timeout})))
      (catch java.util.concurrent.ExecutionException e
        (throw (or (.getCause e) e))))))

(defn handle [state line]
  (let [t0 (System/nanoTime)
        req (try (edn/read-string line) (catch Exception e {:op ::bad-request :error (ex-message e)}))
        req-id (or (:req-id req) (str (random-uuid)))
        ms #(Math/round (/ (- (System/nanoTime) t0) 1e6))]
    (try
      (when (= ::bad-request (:op req)) (throw (ex-info (str "bad request: " (:error req)) {:type :bad-request})))
      (let [timeout (if (= :index (:op req)) (* 30 60 1000) (or (:timeout-ms req) default-timeout-ms))
            result (with-timeout timeout #(run-op state req))
            n (when (map? result) (:total result))]
        (log/log! {:level :debug :id ::request
                   :data (cond-> {:req-id req-id :op (:op req) :ms (ms) :client (:client req)}
                           n (assoc :total n))})
        {:ok result :ms (ms) :req-id req-id})
      (catch Exception e
        (check-after! state e)
        (let [data (ex-data e)]
          (log/log! {:level (if (#{:timeout} (:type data)) :warn :info) :id ::request-failed
                     :data {:req-id req-id :op (:op req) :ms (ms) :error (ex-message e) :type (:type data)}})
          {:error (or (ex-message e) (str (class e))) :type (:type data :error)
           :data (dissoc data :type) :req-id req-id})))))

(defn- serve-conn [state ch]
  (with-open [r (BufferedReader. (Channels/newReader ch "UTF-8"))
              w (PrintWriter. (Channels/newWriter ch "UTF-8"))]
    (loop []
      (when-let [line (.readLine r)]
        (.println w (pr-str (handle state line)))
        (.flush w)
        (recur)))))

(defn start!
  "Serve on a Unix socket until the process exits. With :background? returns
  {:server channel :queue q :state s} (for tests; s is what `handle` takes). on-broken is called when the database can't be
  written any more; the default ends the process, but not with :background?."
  [conn sock-path & {:keys [background? on-broken]}]
  (let [f (java.io.File. ^String sock-path)
        health {:conn conn :health (atom :ok) :on-broken (or on-broken (if background? (fn []) exit-broken!))}
        run-job (fn [opts] (try (run-index-job conn opts)
                                (catch Throwable e (check-after! health e) (throw e))))
        queue (jobs/start! (jobs/create run-job job-key))
        state (assoc health :queue queue)]
    (.mkdirs (.getParentFile f))
    (.delete f)
    (let [srv (doto (ServerSocketChannel/open StandardProtocolFamily/UNIX)
                (.bind (UnixDomainSocketAddress/of ^String sock-path)))
          ;; socket file: owner only (file-permission access control, design §6.2)
          _ (doto f (.setReadable false false) (.setWritable false false)
                  (.setReadable true true) (.setWritable true true))
          loop! (fn []
                  (loop []
                    (when (.isOpen srv)
                      (when-let [ch (try (.accept srv) (catch Exception _ nil))]
                        (future (try (serve-conn state ch)
                                     (catch Exception e
                                       (log/log! {:level :warn :id ::connection-error :data {:error (ex-message e)}}))))
                        (recur)))))]
      (log/log! {:level :info :id ::listening :data {:socket sock-path}})
      (if background? (do (future (loop!)) {:server srv :queue queue :state state}) (loop!)))))
