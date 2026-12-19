(ns clj-codegraph.telemetry
  "Logging setup (design §6.4), modeled on bb-mcp-server's telemetry:
  Trove is the API everywhere; Timbre is the backend for human-readable stderr;
  a log-fn wrapper captures each structured event before Timbre stringifies it
  and appends it as one EDN map per line to the event log file."
  (:require [clojure.java.io :as io]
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
  "Capture the structured event for the EDN log, then forward to Timbre."
  [original w file-min]
  (fn [ns-str coords level id lazy_]
    (when (>= (level-rank level 0) (level-rank file-min 0))
      (try
        (let [{:keys [msg data error]} (force lazy_)]
          (write-event! w (cond-> {:ts (System/currentTimeMillis)
                                   :level level
                                   :id id
                                   :ns ns-str}
                            coords (assoc :line (first coords))
                            msg (assoc :msg msg)
                            data (assoc :data data)
                            error (assoc :error {:class (str (class error))
                                                 :message (ex-message error)}))))
        (catch Exception e
          (binding [*out* *err*] (println "telemetry: failed to write event" (ex-message e))))))
    (when original (original ns-str coords level id lazy_))))

(defn start!
  "Start logging once. Options:
   :stderr-level (default :info, or LOG_LEVEL), :file-level (default :debug: verbose
   during the testing period), :log-dir (default ~/.clj-codegraph/logs)."
  [{:keys [stderr-level file-level log-dir]}]
  (when-not @state
    (let [stderr-level (or (parse-level stderr-level) (parse-level (System/getenv "LOG_LEVEL")) :info)
          file-level (or (parse-level file-level) :debug)
          dir (io/file (or log-dir (default-log-dir)))
          _ (.mkdirs dir)
          file (io/file dir "events.edn")
          w (io/writer file :append true)]
      (timbre/set-config! {:min-level stderr-level
                           :appenders {:stderr (stderr-appender)}})
      (trove/set-log-fn! (wrap-log-fn (trove-timbre/get-log-fn) w file-level))
      (reset! state {:writer w :file (str file)})
      (trove/log! {:level :info :id ::started
                   :data {:event-log (str file) :stderr-level stderr-level :file-level file-level
                          :java (System/getProperty "java.version")}})))
  @state)

(defn stop! []
  (when-let [{:keys [writer]} @state]
    (trove/set-log-fn! nil)
    (.close ^java.io.Writer writer)
    (reset! state nil)))
