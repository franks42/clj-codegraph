(ns clj-codegraph.index-test
  (:require [clj-codegraph.analyze :as an]
            [clj-codegraph.index :as index]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [datalevin.core :as d]))

(defmacro with-fixture [[repo conn] & body]
  `(let [~repo (tu/fixture-repo)
         db-dir# (tu/temp-dir "cg-db")
         ~conn (store/open db-dir#)]
     (try ~@body
          (finally (store/close ~conn) (tu/delete-tree db-dir#) (tu/delete-tree ~repo)))))

(deftest commit-snapshot-is-immutable-and-reuses-file-versions
  (with-fixture [repo conn]
    (let [first-run (index/index-snapshot! conn {:repo repo :kind :commit})
          second-run (index/index-snapshot! conn {:repo repo :kind :commit})]
      (is (= :created (:snapshot first-run)))
      (is (= 0 (:parse-errors first-run)))
      (is (= (:entries first-run) (:new-fvs first-run)))
      (testing "indexing the same commit again analyzes nothing"
        (is (= :exists (:snapshot second-run)))
        (is (= 0 (:analyzed second-run))))
      (testing "a job record per run"
        (is (= 2 (:jobs (store/stats (d/db conn)))))))))

(deftest a-new-analyzer-reanalyzes-a-commit
  (with-fixture [repo conn]
    (let [first-run (index/index-snapshot! conn {:repo repo :kind :commit})
          snap (:snap first-run)
          again (with-redefs [an/analyzer-version 999]
                  (index/index-snapshot! conn {:repo repo :kind :commit}))
          entries (store/snapshot-entries (d/db conn) snap)]
      (is (= :reanalyzed (:snapshot again)))
      (is (= (:entries first-run) (:analyzed again)) "every file analyzed again")
      (is (every? #(str/ends-with? % "#a999") (vals entries)) "the snapshot points at the new file versions"))))

(deftest worktree-snapshot-tracks-edits-without-touching-commit-snapshot
  (with-fixture [repo conn]
    (let [commit-run (index/index-snapshot! conn {:repo repo :kind :commit})
          commit-snap (:snap commit-run)
          wt1 (index/index-snapshot! conn {:repo repo :kind :worktree})
          wt-snap (:snap wt1)
          util (io/file repo "src/fx/util.clj")]
      (is (= 0 (:analyzed wt1)) "a clean worktree reuses the commit's file versions")
      (spit util (str/replace (slurp util) "(defn helper [x] x)" "(defn helper [x] (inc x))"))
      (let [wt2 (index/index-snapshot! conn {:repo repo :kind :worktree})
            db (d/db conn)
            hash-in (fn [snap] (:var/hash (first (store/resolve-var db snap 'fx.util/helper))))]
        (is (= 1 (:analyzed wt2)) "only the edited file is analyzed")
        (is (= :committed (:snapshot wt2)))
        (testing "the same FQN resolves to different var versions per snapshot"
          (is (some? (hash-in commit-snap)))
          (is (not= (hash-in commit-snap) (hash-in wt-snap))))
        (testing "callers are snapshot-scoped"
          (is (= (count (store/callers db commit-snap 'fx.util/helper))
                 (count (store/callers db wt-snap 'fx.util/helper)))))))))

(deftest worktree-cas-rejects-stale-base
  (with-fixture [repo conn]
    (index/index-snapshot! conn {:repo repo :kind :worktree})
    (let [snap (str "worktree:" (.getCanonicalPath (io/file repo)))
          snap (if (store/snapshot-entries (d/db conn) snap) snap
                   (first (filter #(str/starts-with? % "worktree:") (store/snapshot-ids (d/db conn)))))
          current (store/snapshot-entries (d/db conn) snap)
          stale (dissoc current (first (keys current)))
          result (store/update-worktree-snapshot!
                  conn {:repo repo :snap-id snap :base stale :entries current
                        :job {:id (str (random-uuid)) :kind :test :key snap :status :done :writer "test"
                              :started (store/now)}})]
      (is (= :conflict (:outcome result)))
      (is (= current (store/snapshot-entries (d/db conn) snap)) "nothing changed")
      (is (= #{:committed :conflict}
             (set (d/q '[:find [?o ...] :where [?w :write/outcome ?o]] (d/db conn))))
          "both the committed write and the conflicting attempt are recorded"))))
