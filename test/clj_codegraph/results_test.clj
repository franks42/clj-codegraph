(ns clj-codegraph.results-test
  "P1-b: a function that uses what swap! returns depends on state; one that throws it
  away doesn't. And what :deterministic means."
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [clj-codegraph.results :as results]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [datalevin.core :as d]
            [edamame.core :as e]))

(defn- discarded?
  "Is the value of the one (s! …) call in code thrown away?"
  [code]
  (let [col (inc (str/index-of code "(s!"))]
    (contains? (results/discarded-calls (e/parse-string code {:all true :read-cond :preserve})) [1 col])))

(deftest thrown-away
  (doseq [code ["(defn f [a] (s! a) 1)"
                "(defn f ([a] (s! a) 1) ([a b] b))"
                "(fn [a] (do (s! a) nil))"
                "(defn f [a] (when a (s! a)) 1)"
                "(defn f [a] (if a 1 (s! a)) 1)"
                "(defn f [a] (cond a (s! a)) 1)"
                "(defn f [a] (case a :x (s! a) 2) 1)"
                "(defn f [a] (doseq [x a] (s! x)))"
                "(defn f [a] (dotimes [_ 3] (s! a)))"
                "(defn f [a] (while a (s! a)))"
                "(defn f [a] (let [_ (s! a)] 1))"
                "(defn f [a] (let [b a] (s! b) b))"
                "(defn f [a] (try 1 (finally (s! a))))"
                "(defn f [a] (try (g) (catch Exception _ (s! a))) 1)"
                "(defmethod m :k [a] (s! a) 1)"
                "(defn f [a] #?(:clj (s! a)) 1)"
                "(clojure.core/defn f [a] (clojure.core/when a (s! a)) 1)"]]
    (is (discarded? code) code)))

(deftest used
  (doseq [code ["(defn f [a] (s! a))"
                "(defn f [a] 1 (s! a))"
                "(defn f [a] (when a (s! a)))"
                "(defn f [a] (when (s! a) 1) 2)"
                "(defn f [a] (if (s! a) 1 2) 3)"
                "(defn f [a] (cond (s! a) 1) 3)"
                "(defn f [a] (g (s! a)) 1)"
                "(defn f [a] (let [b (s! a)] 1))"
                "(defn f [a] (let [[b] (s! a)] b))"
                "(defn f [a] [(s! a)] 1)"
                "(defn f [a] (try (s! a) (finally 1)))"
                "(defn f [a] (run! (fn [x] (s! x)) a) 1)"
                "(defn f [a] (doseq [x (s! a)] x))"
                "(defmethod m :k [a] (s! a))"
                "(my/when a (s! a) 1)"
                "(some-macro (s! a) 1)"]]
    (is (not (discarded? code)) code)))

(deftest deterministic-view
  (let [det? (fn [& effs] (boolean (some #{:deterministic} (fx/views effs))))]
    (testing "logging, printing and changing state don't decide the result (Frank, 2026-12-23)"
      (is (every? true? [(det?) (det? :io/log) (det? :io/console) (det? :state/write) (det? :io/log :state/write)])))
    (testing "everything else might"
      (doseq [e [:state/read :state/new :state/define :nondet :nondet/run :io/fs :io/net :io/process
                 :concurrency :eval :unknown/java :unknown/param :unknown/core]]
        (is (not (det? e)) e)
        (is (not (det? :io/log e)) e)))))

(deftest effects-of-used-and-unused-results
  (let [repo (tu/fixture-repo) db-dir (tu/temp-dir "cg-rdb")]
    (try
      (let [conn (store/open db-dir)]
        (try
          (let [ctx (q/context (d/db conn) (:snap (index/index-snapshot! conn {:repo repo :kind :worktree})))
                entry (fn [f] (first (:items (q/effects ctx {:name (str "probe.results/" f)}))))
                effs (comp set :effects entry)
                det? #(boolean (some #{:deterministic} (:views (entry %))))]
            (testing "the value is used: state decides the result"
              (doseq [f ["next-id" "passes-on" "old-value" "as-a-value" "uses-next-id" "claims"]]
                (is (= #{:state/read :state/write} (effs f)) f)
                (is (not (det? f)) f))
              (is (= '[probe.results/next-id clojure.core/swap!] (get-in (entry "next-id") [:why :state/read]))))
            (testing "the value is thrown away, or is what was passed in"
              (doseq [f ["counts" "sets" "counts-all"]]
                (is (= #{:state/write} (effs f)) f)
                (is (det? f) f)))
            (testing "printing is fine, reading the console isn't"
              (is (det? "prints"))
              (is (= #{:io/console :state/read} (effs "ask")))
              (is (not (det? "ask")))))
          (finally (store/close conn))))
      (finally (tu/delete-tree db-dir) (tu/delete-tree repo)))))
