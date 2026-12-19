(ns clj-codegraph.cli
  "M1 command line (JVM). The bb client CLI arrives in M2; the daemon in M4.
    index <repo> [--commit REV] [--worktree] [--db DIR]
    stats [--db DIR]
    snapshots [--db DIR]
    show <fqn> --snap ID [--db DIR]
    callers <fqn> --snap ID [--db DIR]
    serve [--socket PATH] [--db DIR]   (query server for the bb client bin/cg)"
  (:require [clj-codegraph.index :as index]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.telemetry :as telemetry]
            [clojure.pprint :as pp]
            [datalevin.core :as d]))

(defn default-db-dir [] (str (System/getProperty "user.home") "/.clj-codegraph/db"))

(defn- parse-opts [args]
  (loop [args args opts {} pos []]
    (if-let [a (first args)]
      (case a
        "--db" (recur (nnext args) (assoc opts :db (second args)) pos)
        "--snap" (recur (nnext args) (assoc opts :snap (second args)) pos)
        "--commit" (recur (nnext args) (assoc opts :commit (second args)) pos)
        "--worktree" (recur (next args) (assoc opts :worktree true) pos)
        "--socket" (recur (nnext args) (assoc opts :socket (second args)) pos)
        (recur (next args) opts (conj pos a)))
      [opts pos])))

(defn- out [x] (pp/pprint x) (flush))

(defn -main [& args]
  (let [[opts [cmd & pos]] (parse-opts args)
        conn (do (telemetry/start! {})
                 (store/open (or (:db opts) (default-db-dir))))]
    (try
      (case cmd
        "index" (do
                  (when (or (:commit opts) (not (:worktree opts)))
                    (out (index/index-snapshot! conn {:repo (first pos) :kind :commit :rev (or (:commit opts) "HEAD")})))
                  (when (:worktree opts)
                    (out (index/index-snapshot! conn {:repo (first pos) :kind :worktree}))))
        "serve" (server/start! conn (or (:socket opts) (server/default-socket)))
        "stats" (out (store/stats (d/db conn)))
        "snapshots" (out (mapv #(store/describe-snapshot (d/db conn) %) (store/snapshot-ids (d/db conn))))
        "show" (out (mapv #(dissoc % :db/id) (store/resolve-var (d/db conn) (:snap opts) (symbol (first pos)))))
        "callers" (let [cs (store/callers (d/db conn) (:snap opts) (symbol (first pos)))]
                    (out {:total (count cs) :items (vec (take 50 cs))}))
        (println "usage: index|stats|snapshots|show|callers (see clj-codegraph.cli docstring)"))
      (finally
        (store/close conn)
        (telemetry/stop!)
        (shutdown-agents)))))
