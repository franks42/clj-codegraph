(ns clj-codegraph.explain-test
  (:require [clj-codegraph.explain :as explain]
            [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [datalevin.core :as d]))

(deftest explanations-are-pinned-to-code
  (let [repo (tu/fixture-repo)
        db-dir (tu/temp-dir "cg-xdb")
        conn (store/open db-dir)
        ctx #(q/context (d/db conn) (:snap (index/index-snapshot! conn {:repo repo :kind :worktree})))
        item {:target-kind :var :target "fx.util/helper" :level "101" :text "Returns its argument." :author "test"}]
    (try
      (testing "stored, and current for the code it was written against"
        (is (= 2 (:added (explain/add! conn (ctx) {:items [item (assoc item :target-kind :ns :target "fx.util")]}))) "the var and its namespace")
        (let [[x] (:items (explain/explanations (ctx) {:target-kind :var :target "fx.util/helper"}))]
          (is (= "Returns its argument." (:expl/text x)))
          (is (:current? x))))
      (testing "the same content again is not a second explanation"
        (is (= {:added 0 :existing 1} (select-keys (explain/add! conn (ctx) {:items [item]}) [:added :existing])))
        (is (= 1 (count (:items (explain/explanations (ctx) {:target-kind :var :target "fx.util/helper"}))))))
      (testing "a namespace explanation"
        (is (= 1 (count (:items (explain/explanations (ctx) {:target-kind :ns :target "fx.util"}))))))
      (testing "a review points at one explanation"
        (let [k (:expl/key (first (:items (explain/explanations (ctx) {:target-kind :var :target "fx.util/helper"}))))]
          (explain/review! conn (d/db conn) {:key k :author "panel" :verdict :correct :notes "ok"})
          (is (= [:correct] (map :review/verdict (:reviews (first (:items (explain/explanations (ctx) {:target-kind :var :target "fx.util/helper"})))))))))
      (testing "when the code changes, it stays but is no longer current"
        (spit (io/file repo "src/fx/util.clj") "(ns fx.util)\n(defn helper [x] (inc x))\n")
        (let [[x] (:items (explain/explanations (ctx) {:target-kind :var :target "fx.util/helper"}))]
          (is (= "Returns its argument." (:expl/text x)))
          (is (false? (:current? x)))))
      (testing "refused: unknown target, bad level, no author"
        (is (thrown-with-msg? Exception #"not in this snapshot" (explain/add! conn (ctx) {:items [(assoc item :target "fx.util/nope")]})))
        (is (thrown-with-msg? Exception #"level" (explain/add! conn (ctx) {:items [(assoc item :level "401")]})))
        (is (thrown-with-msg? Exception #"author" (explain/add! conn (ctx) {:items [(dissoc item :author)]}))))
      (finally
        (store/close conn)
        (tu/delete-tree db-dir) (tu/delete-tree repo)))))
