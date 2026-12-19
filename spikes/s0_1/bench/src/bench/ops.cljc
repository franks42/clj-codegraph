(ns bench.ops
  "Query mix for the daemon comparison. Same code under bb (pod) and JVM (library)."
  (:require #?(:bb [pod.huahaiy.datalevin :as d]
               :clj [datalevin.core :as d])
            [bench.gen :as gen]))

(def schema
  {:var/fqn     {:db/valueType :db.type/symbol :db/unique :db.unique/identity}
   :var/ns      {:db/valueType :db.type/symbol}
   :var/name    {:db/valueType :db.type/string}
   :var/file    {:db/valueType :db.type/string}
   :var/row     {:db/valueType :db.type/long}
   :var/doc     {:db/valueType :db.type/string :db/fulltext true}
   :var/source  {:db/valueType :db.type/string}
   :usage/from  {:db/valueType :db.type/symbol}
   :usage/to    {:db/valueType :db.type/symbol}
   :usage/kind  {:db/valueType :db.type/keyword}
   :usage/arity {:db/valueType :db.type/long}
   :usage/file  {:db/valueType :db.type/string}
   :usage/row   {:db/valueType :db.type/long}})

(defonce state (atom {}))

(defn now [] (System/nanoTime))
(defn ms-since [t] (/ (- (now) t) 1e6))

(defn open! [{:keys [dir]}]
  (swap! state assoc :conn (d/get-conn dir schema))
  {:dir dir})

(defn conn [] (:conn @state))
(defn db [] (d/db (conn)))

(defn load! [{:keys [n-vars n-usages batch] :or {batch 5000}}]
  (let [t0 (now)
        {:keys [vars usages]} (gen/generate {:n-vars n-vars :n-usages n-usages})
        t-gen (ms-since t0)
        t1 (now)]
    (doseq [b (partition-all batch (concat vars usages))]
      (d/transact! (conn) (vec b)))
    {:gen-ms t-gen :load-ms (ms-since t1)
     :datoms (d/count-datoms (db) nil nil nil)}))

(defn sample-fqns [{:keys [n] :or {n 50}}]
  (let [fqns (d/q '[:find [?f ...] :where [?e :var/fqn ?f]] (db))
        rnd (java.util.Random. 7)
        v (vec (sort fqns))]
    (vec (repeatedly n #(nth v (.nextInt rnd (count v)))))))

(defn callers1 [{:keys [fqn limit] :or {limit 50}}]
  (let [rs (d/q '[:find ?f ?file ?row
                  :in $ ?t
                  :where [?u :usage/to ?t] [?u :usage/from ?f]
                         [?u :usage/file ?file] [?u :usage/row ?row]]
                (db) fqn)]
    {:total (count rs) :items (vec (take limit (sort rs)))}))

(defn- callers-of-set [db targets]
  (set (d/q '[:find [?f ...] :in $ [?t ...] :where [?u :usage/to ?t] [?u :usage/from ?f]]
            db (vec targets))))

(defn callers-bfs
  "Depth-limited transitive callers, one query per level."
  [{:keys [fqn depth limit] :or {depth 3 limit 50}}]
  (let [db (db)]
    (loop [frontier #{fqn} seen #{} lvl 0]
      (if (or (= lvl depth) (empty? frontier))
        {:total (count seen) :items (vec (take limit (sort seen)))}
        (let [nxt (reduce disj (callers-of-set db frontier) (conj seen fqn))]
          (recur nxt (into seen nxt) (inc lvl)))))))

(def caller-rules
  '[[(caller ?t ?f) [?u :usage/to ?t] [?u :usage/from ?f]]
    [(caller ?t ?f) [?u :usage/to ?t] [?u :usage/from ?m] (caller ?m ?f)]])

(defn impact-rule
  "Unbounded transitive callers with a recursive Datalog rule (O7)."
  [{:keys [fqn limit] :or {limit 50}}]
  (let [rs (d/q '[:find [?f ...] :in $ % ?t :where (caller ?t ?f)] (db) caller-rules fqn)]
    {:total (count rs) :items (vec (take limit (sort rs)))}))

(defn impact-bfs
  "Unbounded transitive callers in Clojure, one query per level (O7)."
  [{:keys [fqn limit] :or {limit 50}}]
  (callers-bfs {:fqn fqn :depth 1000 :limit limit}))

(defn def* [{:keys [fqn]}]
  (d/pull (db) '[*] [:var/fqn fqn]))

(defn pull50 [{:keys [fqns]}]
  (count (d/pull-many (db) [:var/fqn :var/file :var/row :var/doc]
                      (mapv #(vector :var/fqn %) fqns))))

(defn edges
  "Bulk-load every edge, as effect propagation would. `bust` varies the
  query input so Datalevin's query result cache can't answer it."
  [{:keys [bust]}]
  (let [rs (d/q '[:find ?f ?t :in $ ?x :where [?u :usage/from ?f] [?u :usage/to ?t] [(not= ?f ?x)]]
                (db) (symbol "bust" (str bust)))]
    {:total (count rs)}))

(defn fulltext [{:keys [text limit] :or {limit 20}}]
  (let [rs (d/q '[:find [?f ...] :in $ ?s :where [(fulltext $ ?s) [[?e _ _]]] [?e :var/fqn ?f]]
                (db) text)]
    {:total (count rs) :items (vec (take limit (sort rs)))}))

(defonce tx-counter (atom 0))

(defn tx10k
  "Transact about 10k datoms: 1667 new usage entities with 6 attributes each."
  [{:keys [fqns]}]
  (let [k (swap! tx-counter inc)
        ents (vec (for [i (range 1667)]
                    {:usage/from (nth fqns (mod i (count fqns)))
                     :usage/to (nth fqns (mod (* 7 i) (count fqns)))
                     :usage/kind :call :usage/arity 1
                     :usage/file (str "bench/tx" k ".clj") :usage/row i}))]
    (d/transact! (conn) ents)
    {:entities (count ents)}))

(defn reindex-file
  "S2 shape: retract every usage from one file, assert the same number of new ones."
  [{:keys [file]}]
  (let [db (db)
        eids (d/q '[:find [?u ...] :in $ ?file :where [?u :usage/file ?file]] db file)
        k (swap! tx-counter inc)
        adds (vec (for [i (range (count eids))]
                    {:usage/from 'app.ns0/f0 :usage/to 'app.ns1/f1 :usage/kind :call
                     :usage/arity 1 :usage/file file :usage/row (+ i (* 1000 k))}))]
    (d/transact! (conn) (into (mapv (fn [e] [:db/retractEntity e]) eids) adds))
    {:retracted (count eids) :added (count adds)}))

(defn stats [_] {:datoms (d/count-datoms (db) nil nil nil)})

(def ops
  {:open open! :load load! :sample-fqns sample-fqns :stats stats
   :callers1 callers1 :callers3 (fn [a] (callers-bfs (assoc a :depth 3)))
   :impact-rule impact-rule :impact-bfs impact-bfs
   :def def* :pull50 pull50 :edges edges :fulltext fulltext
   :tx10k tx10k :reindex-file reindex-file
   :ping (fn [_] :pong)})
