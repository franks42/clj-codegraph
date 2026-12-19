(require '[babashka.pods :as pods])
(pods/load-pod 'huahaiy/datalevin "1.2.13")
(require '[pod.huahaiy.datalevin :as d :refer [open-transact close-transact abort-transact]])
(defn try* [label f] (println label (try (f) (catch Exception e (str "ERR " (ex-message e))))))
(def conn (d/get-conn (str "/private/tmp/claude-501/s/283566966466/scratchpad/wt-" (System/currentTimeMillis))
                      {:var/fqn {:db/unique :db.unique/identity} :var/hash {}}))
(d/transact! conn [{:var/fqn 'a/f :var/hash "h1"}])
(defn cas-write! [expected new]
  (d/with-transaction [cn conn]
    (let [cur (d/q '[:find ?h . :where [?e :var/fqn a/f] [?e :var/hash ?h]] (d/db cn))]
      (if (= cur expected)
        (do (d/transact! cn [{:var/fqn 'a/f :var/hash new}]) :written)
        (do (d/abort-transact cn) [:conflict cur])))))
(try* :cas-ok (fn [] (cas-write! "h1" "h2")))
(try* :cas-stale (fn [] (cas-write! "h1" "h3")))
(try* :final (fn [] (d/q '[:find ?h . :where [?e :var/fqn a/f] [?e :var/hash ?h]] (d/db conn))))
(d/close conn)
