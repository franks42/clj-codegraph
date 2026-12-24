(ns clj-codegraph.retries-test
  "Which code swap! and its kin may run more than once, and which of it has side effects.
  The cases are in the fixture fx.retry, each named for the answer it should give."
  (:require [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [datalevin.core :as d]))

(defn- with-snapshot [f]
  (let [repo (tu/fixture-repo) db-dir (tu/temp-dir "cg-retry") conn (store/open db-dir)]
    (try
      (let [{:keys [snap]} (index/index-snapshot! conn {:repo repo :kind :worktree})]
        (f (q/context (d/db conn) snap)))
      (finally (store/close conn) (tu/delete-tree db-dir) (tu/delete-tree repo)))))

(deftest side-effects-that-may-happen-again
  (with-snapshot
    (fn [ctx]
      (let [{:keys [items unclear]} (q/retries ctx {:limit 1000})
            hits (into {} (map (juxt (comp symbol name :fqn) identity)) (filter #(= "fx.retry" (some-> (:fqn %) namespace)) items))]
        (testing "found: named, inline, short, combined, threaded, passed on to update, and in a transaction"
          (is (= '#{named-bad! inline-bad! short-bad! partial-bad! update-bad! update-in-bad! own-hof! comp-bad!
                    threaded-bad! tx-bad! nested! interop-bad!}
                 (set (keys hits)))))
        (testing "with what happens again, and through what"
          (is (= '{:io/fs [fx.retry/save! clojure.core/spit]} (:effects (hits 'named-bad!))))
          (is (= '{:io/console [clojure.core/println]} (:effects (hits 'tx-bad!))))
          (is (= "alter" (:op (hits 'tx-bad!)))))
        (testing "not found: what runs once, what is only stored, and an object that stays inside"
          (doseq [f '[named-good! inline-good! args-once! partial-arg-once! stored-fn! local-object!]]
            (is (nil? (hits f)) f)))
        (testing "a function that can't be seen is counted, not guessed"
          (is (<= 2 unclear)))
        (testing "each function's own answer has it too"
          (is (= 1 (count (:may-repeat (q/effects ctx {:name "fx.retry/named-bad!"})))))
          (is (nil? (:may-repeat (q/effects ctx {:name "fx.retry/named-good!"})))))
        (testing "tests are left out"
          (is (not-any? #(str/includes? (:path %) "test/") items)))))))

(deftest settings-and-dynamic-vars
  (with-snapshot
    (fn [ctx]
      (let [entry #(first (:items (q/effects ctx {:name %})))]
        (testing "a setting isn't program state, and isn't pure"
          (is (= [:state/settings] (:effects (entry "fx.retry/shown"))))
          (is (= [:read-only :impure] (:views (entry "fx.retry/shown")))))
        (testing "a dynamic var the project defines is state, for those who call the reader too"
          (is (= '{:state/read fx.retry/*user*} (:introduces (entry "fx.retry/who"))))
          (is (= '{:state/read [fx.retry/who]} (:inherits (entry "fx.retry/calls-who")))))))))
