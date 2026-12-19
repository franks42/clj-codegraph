(require '[babashka.pods :as pods])
(let [t0 (System/nanoTime)]
  (pods/load-pod 'huahaiy/datalevin "1.2.13")
  (println "pod load ms" (/ (- (System/nanoTime) t0) 1e6)))
(require '[pod.huahaiy.datalevin :as d])
(def db-dir (str "/private/tmp/claude-501/s/283566966466/scratchpad/smoke-" (System/currentTimeMillis)))
(def schema {:var/fqn {:db/valueType :db.type/symbol :db/unique :db.unique/identity}
             :var/doc {:db/valueType :db.type/string :db/fulltext true}
             :var/calls {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}})
(def conn (d/get-conn db-dir schema))
(d/transact! conn [{:db/id -1 :var/fqn 'a/f :var/doc "reads the config file from disk"}
                   {:db/id -2 :var/fqn 'a/g :var/doc "pure helper" :var/calls [-1]}])
(println "q" (d/q '[:find ?n :where [?e :var/calls ?c] [?c :var/fqn ?n]] (d/db conn)))
(println "pull" (d/pull (d/db conn) '[:var/fqn {:var/calls [:var/fqn]}] [:var/fqn 'a/g]))
(println "fulltext" (try (d/q '[:find ?n :in $ ?s :where [(fulltext $ ?s) [[?e _ _]]] [?e :var/fqn ?n]] (d/db conn) "config")
                         (catch Exception e (str "ERR " (ex-message e)))))
(println "pod vars" (->> (ns-publics 'pod.huahaiy.datalevin) keys (map str) sort (clojure.string/join " ")))
(d/close conn)
