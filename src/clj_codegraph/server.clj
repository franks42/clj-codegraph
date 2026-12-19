(ns clj-codegraph.server
  "Minimal query server (M2): newline-delimited EDN over a Unix domain socket,
  one thread per connection. It is the only process that opens the database
  (design §6.2). File watching, the write queue and supervision come in M4.

  Request:  {:op kw :args map :repo path? :snap id? :req-id str}
  Response: {:ok result :ms n :snap id :req-id str} or {:error msg :type kw :data map :req-id str}"
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.index :as index]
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
  (let [v (snapshot-version db snap-id)
        hit (get @effects-cache snap-id)]
    (if (= v (:version hit))
      (:value hit)
      (let [value (fx/compute db snap-id fvs)]
        (log/log! {:level :debug :id ::effects-computed
                   :data {:snap snap-id :nodes (:nodes value) :ms (:ms value) :overrides (:overrides value)}})
        (swap! effects-cache assoc snap-id {:version v :value value})
        value))))

(defn default-socket [] (str (System/getProperty "user.home") "/.clj-codegraph/cg.sock"))

(defn- snapshot-for
  "An explicit :snap wins; otherwise the live worktree snapshot of :repo (design §6.5)."
  [{:keys [snap repo]}]
  (or snap
      (when repo (str "worktree:" repo))
      (throw (ex-info "no snapshot: pass :snap or :repo" {:type :no-snapshot}))))

(defn- run-op [conn {:keys [op args] :as req}]
  (case op
    :ping {:pong true}
    :stats (store/stats (d/db conn))
    :snapshots (mapv #(store/describe-snapshot (d/db conn) %) (store/snapshot-ids (d/db conn)))
    :index (index/index-snapshot! conn {:repo (or (:repo args) (:repo req))
                                        :kind (keyword (or (:kind args) :worktree))
                                        :rev (or (:rev args) "HEAD")
                                        :writer (or (:writer args) "cli")})
    (if-let [f (get query/ops op)]
      (let [db (d/db conn)
            ctx (query/context db (snapshot-for req))
            ctx (assoc ctx :effects (delay (cached-effects db (:snap ctx) (:fvs ctx))))]
        (f ctx args))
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

(defn handle [conn line]
  (let [t0 (System/nanoTime)
        req (try (edn/read-string line) (catch Exception e {:op ::bad-request :error (ex-message e)}))
        req-id (or (:req-id req) (str (random-uuid)))
        ms #(Math/round (/ (- (System/nanoTime) t0) 1e6))]
    (try
      (when (= ::bad-request (:op req)) (throw (ex-info (str "bad request: " (:error req)) {:type :bad-request})))
      (let [timeout (if (= :index (:op req)) (* 30 60 1000) (or (:timeout-ms req) default-timeout-ms))
            result (with-timeout timeout #(run-op conn req))
            n (when (map? result) (:total result))]
        (log/log! {:level :debug :id ::request
                   :data (cond-> {:req-id req-id :op (:op req) :ms (ms) :client (:client req)}
                           n (assoc :total n))})
        {:ok result :ms (ms) :req-id req-id})
      (catch Exception e
        (let [data (ex-data e)]
          (log/log! {:level (if (#{:timeout} (:type data)) :warn :info) :id ::request-failed
                     :data {:req-id req-id :op (:op req) :ms (ms) :error (ex-message e) :type (:type data)}})
          {:error (or (ex-message e) (str (class e))) :type (:type data :error)
           :data (dissoc data :type) :req-id req-id})))))

(defn- serve-conn [conn ch]
  (with-open [r (BufferedReader. (Channels/newReader ch "UTF-8"))
              w (PrintWriter. (Channels/newWriter ch "UTF-8"))]
    (loop []
      (when-let [line (.readLine r)]
        (.println w (pr-str (handle conn line)))
        (.flush w)
        (recur)))))

(defn start!
  "Serve on a Unix socket until the process exits. Returns the server channel (for tests)."
  [conn sock-path & {:keys [background?]}]
  (let [f (java.io.File. ^String sock-path)]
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
                        (future (try (serve-conn conn ch)
                                     (catch Exception e
                                       (log/log! {:level :warn :id ::connection-error :data {:error (ex-message e)}}))))
                        (recur)))))]
      (log/log! {:level :info :id ::listening :data {:socket sock-path}})
      (if background? (do (future (loop!)) srv) (loop!)))))
