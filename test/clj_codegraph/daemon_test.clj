(ns clj-codegraph.daemon-test
  "M4: the job queue, and the daemon end to end over its socket."
  (:require [clj-codegraph.jobs :as jobs]
            [clj-codegraph.logdb :as logdb]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

(deftest queue-deduplicates-and-coalesces
  (let [gate (promise)
        runs (atom [])
        q (jobs/start! (jobs/create (fn [opts] @gate (swap! runs conj opts) :ok) :key))]
    (try
      (let [a (jobs/submit! q {:key "s1" :n 1} "w1")
            _ (Thread/sleep 100)                ; a is running, blocked on the gate
            b (jobs/submit! q {:key "s1" :n 2} "w2")
            c (jobs/submit! q {:key "s2" :n 3} "w3")
            d (jobs/submit! q {:key "s2" :n 4} "w4")]
        (testing "a running job is marked for one rerun instead of queueing another"
          (is (= (:id a) (:id b)))
          (is (:rerun-requested b)))
        (testing "a queued job absorbs later submissions for the same key"
          (is (= (:id c) (:id d))))
        (deliver gate true)
        (is (= :done (:status (jobs/await-job q (:id a) 5000))))
        (is (= :done (:status (jobs/await-job q (:id c) 5000))))
        (Thread/sleep 300)
        (testing "s1 ran twice (original + rerun), s2 once"
          (is (= 2 (count (filter #(= "s1" (:key %)) @runs))))
          (is (= 1 (count (filter #(= "s2" (:key %)) @runs))))))
      (finally (jobs/stop! q)))))

(deftest failed-jobs-are-reported
  (let [q (jobs/start! (jobs/create (fn [_] (throw (ex-info "boom" {}))) :key))]
    (try
      (let [j (jobs/submit! q {:key "x"} "w")]
        (is (= {:status :failed :error "boom"}
               (select-keys (jobs/await-job q (:id j) 5000) [:status :error]))))
      (finally (jobs/stop! q)))))

(defn- client [sock]
  (fn [req]
    (with-open [ch (SocketChannel/open (UnixDomainSocketAddress/of ^String sock))]
      (let [w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
            r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
        (.println w (pr-str (assoc req :client "test")))
        (.flush w)
        (edn/read-string (.readLine r))))))

(deftest daemon-end-to-end
  (let [repo (tu/fixture-repo)
        db-dir (tu/temp-dir "cg-ddb")
        sock (str (tu/temp-dir "cg-sock") "/cg.sock")
        conn (store/open db-dir)
        {:keys [server queue]} (server/start! conn sock :background? true)
        call (client sock)]
    (try
      (let [commit (:ok (call {:op :index :repo repo :args {:kind :commit}}))
            wt (:ok (call {:op :index :repo repo :args {:kind :worktree}}))]
        (testing "index through the queue: commit and worktree snapshots"
          (is (= :created (:snapshot commit)))
          (is (= :committed (:snapshot wt))))
        (testing "queries default to the repo's worktree snapshot"
          (is (= 'fx.util/helper (get-in (call {:op :def :repo repo :args {:name "fx.util/helper"}}) [:ok :fqn]))))
        ;; edit: helper gains a println, a new var appears, a var is renamed
        (spit (io/file repo "src/fx/util.clj")
              (str (slurp (io/file repo "src/fx/util.clj"))
                   "\n(defn added-later [] 1)\n"))
        (let [core (io/file repo "src/fx/core.clj")]
          (spit core (-> (slurp core)
                         (.replace "(defn noisy [] (println \"hi\"))" "(defn noisy-renamed [] (println \"hi\"))")
                         (.replace "(defn uses-quiet [] (quiet-log 1))" "(defn uses-quiet [] (quiet-log 1) (println :x))"))))
        (let [j (:ok (call {:op :submit :repo repo :args {:kind :worktree}}))
              done (jobs/await-job queue (:id j) 60000)]
          (is (= :done (:status done))))
        (testing "diff between the commit and the edited worktree"
          (let [resp (call {:op :diff :repo repo :args {:from (:snap commit) :effects true}})
                d (:ok resp)]
            (is (contains? resp :ok) (pr-str (dissoc resp :ok)))
            (is (= ['fx.util/added-later] (mapv :fqn (get-in d [:added :items]))))
            (is (= [{:from 'fx.core/noisy :to 'fx.core/noisy-renamed :lang :clj}] (get-in d [:renamed :items])))
            (is (some #{'fx.core/uses-quiet} (map :fqn (get-in d [:changed :items]))))
            (is (= ["src/fx/core.clj" "src/fx/util.clj"] (get-in d [:files :changed])))
            (is (some #(and (= 'fx.core/uses-quiet (:fqn %)) (= [:io/console] (:gained %)))
                      (get-in d [:effects-changed :items])))))
        (testing "jobs are listed with their writer"
          (is (<= 3 (get-in (call {:op :jobs}) [:ok :total])))))
      (finally
        (jobs/stop! queue)
        (.close ^java.nio.channels.ServerSocketChannel server)
        (store/close conn)
        (tu/delete-tree db-dir) (tu/delete-tree repo)))))

(deftest log-database
  (let [dir (tu/temp-dir "cg-logdb")
        h (logdb/start! dir)
        now (System/currentTimeMillis)]
    (try
      (logdb/log! h {:ts (- now 2000) :level :debug :id :clj-codegraph.server/request
                     :ns "clj-codegraph.server" :data {:req-id "r1" :op :callers :ms 12 :client "cg"}})
      (logdb/log! h {:ts (- now 1000) :level :warn :id :clj-codegraph.index/parse-failed
                     :data {:path "src/x.clj" :error "EOF"}})
      (logdb/log! h {:ts now :level :info :id :clj-codegraph.jobs/queued :data {:job "j1" :snap "worktree:/r"}})
      (Thread/sleep 600)
      (testing "newest first, all within the default hour"
        (is (= [:clj-codegraph.jobs/queued :clj-codegraph.index/parse-failed :clj-codegraph.server/request]
               (mapv :id (logdb/query h {})))))
      (testing "filters: level, correlation ids, id substring, time"
        (is (= [:clj-codegraph.index/parse-failed] (mapv :id (logdb/query h {:level :warn}))))
        (is (= "r1" (get-in (first (logdb/query h {:req-id "r1"})) [:data :req-id])))
        (is (= [:clj-codegraph.jobs/queued] (mapv :id (logdb/query h {:job "j1"}))))
        (is (= 1 (count (logdb/query h {:id "parse"}))))
        (is (= 1 (count (logdb/query h {:since (- now 500)})))))
      (testing "stats"
        (is (= 3 (:written (logdb/stats h))))
        (is (= 1 (count (:weeks (logdb/stats h))))))
      (finally (logdb/stop! h) (tu/delete-tree dir)))))
