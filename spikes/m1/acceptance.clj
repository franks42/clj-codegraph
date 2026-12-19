(ns m1.acceptance
  "M1 acceptance helpers (throwaway): spot-check random var versions against
  the blob text, and time snapshot-scoped queries.
  Run: clojure -M:jvm -i spikes/m1/acceptance.clj -m m1.acceptance <cmd> <db>"
  (:require [clj-codegraph.analyze :as an]
            [clj-codegraph.git :as git]
            [clj-codegraph.store :as store]
            [clojure.string :as str]
            [datalevin.core :as d]))

(defn- var-with-context [db v]
  (let [e (d/pull db '[* {:var/fv [:fv/key :fv/blob]}] v)
        fv (:db/id (d/pull db '[{:var/fv [:db/id]}] v))
        [path snap repo] (d/q '[:find [?p ?sid ?rp] :in $ ?v
                                :where [?v :var/fv ?fv] [?en :entry/fv ?fv] [?en :entry/path ?p]
                                [?en :entry/snap ?s] [?s :snap/id ?sid] [?s :snap/kind :commit]
                                [?s :snap/repo ?r] [?r :repo/path ?rp]]
                              db v)]
    (assoc e :path path :snap snap :repo repo :fv-eid fv)))

(defn spot [db-dir n]
  (let [conn (store/open db-dir)
        db (d/db conn)
        vars (sort (d/q '[:find [?v ...] :where [?v :var/key _] [?v :var/test? false]] db))
        vars (if (empty? vars) (sort (d/q '[:find [?v ...] :where [?v :var/key _]] db)) vars)
        rnd (java.util.Random. 20261219)
        picks (take n (distinct (repeatedly #(nth vars (.nextInt rnd (count vars))))))]
    (doseq [v picks
            :let [e (var-with-context db v)
                  content (get (git/blob-contents (:repo e) [(get-in e [:var/fv :fv/blob])]) (get-in e [:var/fv :fv/blob]))
                  lines (vec (str/split-lines content))
                  expected (an/span-text lines {:row (:var/row e) :col (:var/col e) :end-row (:var/end-row e) :end-col (:var/end-col e)})
                  callers (store/callers db (:snap e) (:var/fqn e))]]
      (println (format "\n### %s  [%s]  %s:%d-%d" (:var/fqn e) (name (:var/lang e)) (:path e) (:var/row e) (:var/end-row e)))
      (println "  defined-by" (:var/defined-by e) "| arities" (:var/fixed-arities e) (when (:var/varargs-min e) (str "& " (:var/varargs-min e)))
               "| private" (:var/private? e) "| macro" (:var/macro? e) "| value-def" (:var/value-def? e))
      (println "  doc:" (some-> (:var/doc e) (str/split-lines) first))
      (println "  source matches blob at span:" (= expected (:var/source e)))
      (println "  callers in snapshot:" (count callers) (vec (take 4 (map (juxt :from :path :row :kind) callers))))
      (println "  source:" (first (str/split-lines (or (:var/source e) "")))))
    (store/close conn)))

(defn- time-ms [f n]
  (let [ts (vec (sort (for [_ (range n)] (let [t0 (System/nanoTime)] (f) (/ (- (System/nanoTime) t0) 1e6)))))]
    {:p50 (nth ts (quot n 2)) :p95 (nth ts (min (dec n) (int (* 0.95 n))))}))

(defn measure [db-dir snap fqns-str]
  (let [conn (store/open db-dir)
        _ (d/datalog-index-cache-limit (d/db conn) 0) ; no query-result cache: measure real work
        db (d/db conn)
        fqns (mapv symbol (str/split fqns-str #","))
        fvs (store/fv-set db snap)
        ;; variant A: snapshot join inside the Datalog query (store/callers)
        a #(doseq [f fqns] (store/callers db snap f))
        ;; variant B: file-version set computed once, passed as input
        b #(doseq [f fqns]
             (d/q '[:find ?from ?row :in $ [?fv ...] ?to
                    :where [?u :usage/to ?to] [?u :usage/fv ?fv]
                    [(get-else $ ?u :usage/from-fqn :load) ?from] [(get-else $ ?u :usage/row 0) ?row]]
                  db fvs f))
        ;; variant C: no scoping at all (all snapshots mixed), as a floor
        c #(doseq [f fqns] (d/q '[:find ?u :in $ ?to :where [?u :usage/to ?to]] db f))
        r #(doseq [f fqns] (store/resolve-var db snap f))]
    (dotimes [_ 20] (a) (b) (c))
    (println {:snapshots (count (store/snapshot-ids db)) :fvs-in-snap (count fvs) :fqns (count fqns)
              :callers-join-in-query (time-ms a 50)
              :callers-fv-set-input (time-ms b 50)
              :usages-unscoped (time-ms c 50)
              :resolve-var (time-ms r 50)
              :cache-limit (d/datalog-index-cache-limit db)
              :note "times are for all fqns together"})
    (store/close conn)))

(defn -main [cmd db & args]
  (case cmd
    "spot" (spot db (parse-long (or (first args) "10")))
    "measure" (measure db (first args) (second args)))
  (shutdown-agents))
