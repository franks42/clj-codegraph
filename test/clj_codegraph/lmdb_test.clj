(ns clj-codegraph.lmdb-test
  "Databases that share a macOS semaphore: new ones avoid it, and the daemon notices when
  its own is gone. The tests remove only semaphores that they made themselves."
  (:require [clj-codegraph.jobs :as jobs]
            [clj-codegraph.lmdb :as lmdb]
            [clj-codegraph.logdb :as logdb]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing]]))

(defn- until [ms f]
  (let [end (+ (System/currentTimeMillis) ms)]
    (loop [] (or (f) (when (< (System/currentTimeMillis) end) (Thread/sleep 50) (recur))))))

(defn- lose-semaphore!
  "What another database does when it closes: delete the semaphore. `before` holds the
  keys that existed before the test opened its database."
  [lock before]
  (let [k (lmdb/sem-key lock)]
    (assert (not (contains? before k)) "never touch somebody else's semaphore")
    (is (zero? (:exit (shell/sh "ipcrm" "-S" k))))))

(deftest a-new-database-avoids-keys-in-use
  (when lmdb/mac?
    (let [dir (tu/temp-dir "cg-lmdb") seen (atom [])
          taken? (fn [k] (swap! seen conj k) (<= (count @seen) 2))]
      (try
        (lmdb/new-lock-file! dir taken?)
        (is (= 3 (count @seen)))
        (is (apply distinct? @seen))
        (is (= (peek @seen) (lmdb/sem-key (io/file dir "lock.mdb"))))
        (is (= ["lock.mdb"] (vec (.list (io/file dir)))) "the files set aside are gone")
        (let [conn (store/open dir)]
          (is (store/writable? conn))
          (is (= (peek @seen) (lmdb/sem-key (io/file dir "lock.mdb"))) "LMDB keeps our lock file")
          (is (contains? (lmdb/keys-in-use) (peek @seen)) "and this is the key it uses")
          (store/close conn))
        (finally (tu/delete-tree dir))))))

(deftest a-lost-semaphore-is-noticed
  (when lmdb/mac?
    (let [db-dir (tu/temp-dir "cg-lmdb") sock-dir (tu/temp-dir "cg-lsock") repo (tu/fixture-repo)
          before (lmdb/keys-in-use) conn (store/open db-dir) calls (atom 0)
          {:keys [server queue state]} (server/start! conn (str sock-dir "/cg.sock") :background? true :on-broken #(swap! calls inc))
          index #(server/handle state (pr-str {:op :index :repo repo :args {:kind :worktree}}))]
      (try
        (testing "an ordinary failure isn't mistaken for a broken database"
          (is (:error (server/handle state (pr-str {:op :index :repo "/no/such/repo" :args {:kind :worktree}}))))
          (is (:ok (index)))
          (is (zero? @calls)))
        (lose-semaphore! (io/file db-dir "lock.mdb") before)
        (is (not (store/writable? conn)))
        (spit (io/file repo "src/fx/later.clj") "(ns fx.later)\n(defn z [] 1)\n")
        (testing "a failed read is enough to notice, and the client still gets its answer"
          (with-redefs-fn {#'server/run-op (fn [& _] (throw (ex-info "Failed to acquire LMDB read transaction" {:type :lmdb/read-transaction})))}
            #(is (= :lmdb/read-transaction (:type (server/handle state (pr-str {:op :stats}))))))
          (is (until 5000 #(= 1 @calls))))
        (is (:error (index)))
        (index)
        (Thread/sleep 300)
        (is (= 1 @calls) "reported once")
        (finally
          (.close ^java.io.Closeable server)
          (jobs/stop! queue)
          (store/close conn)
          (run! tu/delete-tree [db-dir sock-dir repo]))))))

(deftest the-log-database-opens-again
  (when lmdb/mac?
    (let [dir (tu/temp-dir "cg-lmdb-log") before (lmdb/keys-in-use) h (logdb/start! dir)
          event (fn [id] (logdb/log! h {:ts (System/currentTimeMillis) :level :info :id id}))]
      (try
        (event ::one)
        (is (until 5000 #(= 1 @(:written h))))
        (lose-semaphore! (first (filter #(= "lock.mdb" (.getName ^java.io.File %)) (file-seq (io/file dir)))) before)
        (event ::two)
        (is (until 5000 #(= 2 @(:written h))))
        (is (= #{::one ::two} (set (map :id (logdb/query h {})))))
        (finally (logdb/stop! h) (tu/delete-tree dir))))))
