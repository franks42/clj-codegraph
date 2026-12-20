(ns clj-codegraph.telemetry
  "Logging setup (design §6.4), modeled on bb-mcp-server's telemetry:
  Trove is the API everywhere; Timbre is the backend for human-readable stderr;
  a log-fn wrapper captures each structured event before Timbre stringifies it
  and appends it as one EDN map per line to the event log file (the fallback),
  and, in the daemon, hands it to the log database (clj-codegraph.logdb)."
  (:require [clj-codegraph.logdb :as logdb]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [taoensso.timbre :as timbre]
            [taoensso.trove :as trove]
            [taoensso.trove.timbre :as trove-timbre]))

(defonce ^:private state (atom nil))

(def ^:private level-rank {:trace 0 :debug 10 :info 20 :warn 30 :error 40 :fatal 50 :report 50})

(defn- parse-level [x]
  (cond (keyword? x) x
        (string? x) (-> x str/trim str/lower-case keyword)
        :else nil))

(defn default-log-dir []
  (str (System/getProperty "user.home") "/.clj-codegraph/logs"))

(defn- stderr-appender []
  {:enabled? true
   :fn (fn [{:keys [output_]}]
         (binding [*out* *err*]
           (println (force output_))
           (flush)))})

(defn- write-event! [^java.io.Writer w event]
  (locking w
    (.write w (pr-str event))
    (.write w "\n")
    (.flush w)))

(defn- wrap-log-fn
  "Capture the structured event for the EDN log and the log database, then
  forward to Timbre."
  [original w file-min ldb ldb-min]
  (fn [ns-str coords level id lazy_]
    (let [to-file? (>= (level-rank level 0) (level-rank file-min 0))
          to-db? (and ldb (>= (level-rank level 0) (level-rank ldb-min 0)))]
      (when (or to-file? to-db?)
        (try
          (let [{:keys [msg data error]} (force lazy_)
                event (cond-> {:ts (System/currentTimeMillis)
                               :level level
                               :id id
                               :ns ns-str}
                        coords (assoc :line (first coords))
                        msg (assoc :msg msg)
                        data (assoc :data data)
                        error (assoc :error {:class (str (class error))
                                             :message (ex-message error)}))]
            (when to-file? (write-event! w event))
            (when to-db? (logdb/log! ldb event)))
          (catch Exception e
            (binding [*out* *err*] (println "telemetry: failed to record event" (ex-message e)))))))
    (when original (original ns-str coords level id lazy_))))

(def ^:private rotate-bytes (* 50 1024 1024))

(defn- rotate!
  "Keep the fallback file bounded: past 50 MB, move it to events.edn.1 (one old file kept)."
  [^java.io.File f]
  (when (and (.exists f) (> (.length f) rotate-bytes))
    (let [old (io/file (str f ".1"))]
      (io/delete-file old true)
      (.renameTo f old))))

(defn default-log-db-dir []
  (str (System/getProperty "user.home") "/.clj-codegraph/logdb"))

(defn start!
  "Start logging once. Options:
   :stderr-level (default :info, or LOG_LEVEL), :file-level (default :debug: verbose
   during the testing period), :log-dir (default ~/.clj-codegraph/logs),
   :log-db (a directory: also write events to the log database; the daemon only),
   :log-db-level (default :debug), :retention-weeks (default 4)."
  [{:keys [stderr-level file-level log-dir log-db log-db-level retention-weeks]}]
  (when-not @state
    (let [stderr-level (or (parse-level stderr-level) (parse-level (System/getenv "LOG_LEVEL")) :info)
          file-level (or (parse-level file-level) :debug)
          dir (io/file (or log-dir (default-log-dir)))
          _ (.mkdirs dir)
          file (io/file dir "events.edn")
          _ (rotate! file)
          w (io/writer file :append true)
          ldb (when log-db (logdb/start! log-db :retention-weeks (or retention-weeks 4)))
          ldb-level (or (parse-level log-db-level) :debug)]
      (timbre/set-config! {:min-level stderr-level
                           :appenders {:stderr (stderr-appender)}})
      (trove/set-log-fn! (wrap-log-fn (trove-timbre/get-log-fn) w file-level ldb ldb-level))
      (reset! state {:writer w :file (str file) :log-db ldb})
      (trove/log! {:level :info :id ::started
                   :data (cond-> {:event-log (str file) :stderr-level stderr-level :file-level file-level
                                  :java (System/getProperty "java.version")}
                           ldb (assoc :log-db log-db :log-db-level ldb-level))})))
  @state)

(defn log-db
  "The log database handle, when this process writes one (the daemon)."
  []
  (:log-db @state))

(defn stop! []
  (when-let [{:keys [writer log-db]} @state]
    (trove/set-log-fn! nil)
    (when log-db (logdb/stop! log-db))
    (.close ^java.io.Writer writer)
    (reset! state nil)))
