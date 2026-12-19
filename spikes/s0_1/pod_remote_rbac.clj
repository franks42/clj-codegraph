(require '[babashka.pods :as pods])
(pods/load-pod 'huahaiy/datalevin "1.2.13")
(require '[pod.huahaiy.datalevin :as d :refer [open-transact close-transact abort-transact]])
(def schema {:var/fqn {:db/valueType :db.type/symbol :db/unique :db.unique/identity}
             :var/calls {:db/valueType :db.type/ref :db/cardinality :db.cardinality/many}})
(defn try* [label f] (println label (try (f) (catch Exception e (str "ERR " (ex-message e))))))

;; admin writes
(def admin (d/get-conn "dtlv://datalevin:spikepw@127.0.0.1:18898/graph" schema))
(try* :admin-tx (fn [] (select-keys (d/transact! admin [{:db/id -1 :var/fqn 'a/f} {:db/id -2 :var/fqn 'a/g :var/calls [-1]}]) [:tx-data :tempids])))
(try* :admin-q  (fn [] (d/q '[:find ?n :where [?e :var/fqn ?n]] (d/db admin))))
(try* :with-transaction
      (fn [] (d/with-transaction [cn admin]
               (let [cur (d/q '[:find ?e . :where [?e :var/fqn a/f]] (d/db cn))]
                 (d/transact! cn [{:db/id cur :var/fqn 'a/f2}])
                 :ok))))
(try* :after-wt (fn [] (d/q '[:find ?n :where [?e :var/fqn ?n]] (d/db admin))))
(d/close admin)

;; view-only agent
(def agent (d/get-conn "dtlv://agent:agentpw@127.0.0.1:18898/graph"))
(try* :agent-q  (fn [] (d/q '[:find ?n :where [?e :var/fqn ?n]] (d/db agent))))
(try* :agent-tx (fn [] (d/transact! agent [{:var/fqn 'evil/x}])))
(try* :agent-q2 (fn [] (d/q '[:find ?n :where [?e :var/fqn ?n]] (d/db agent))))
(d/close agent)
