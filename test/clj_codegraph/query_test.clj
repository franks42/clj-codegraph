(ns clj-codegraph.query-test
  (:require [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [datalevin.core :as d]))

(def ^:dynamic *ctx* nil)

(use-fixtures :once
  (fn [t]
    (let [repo (tu/fixture-repo)
          db-dir (tu/temp-dir "cg-qdb")
          conn (store/open db-dir)]
      (try
        (let [{:keys [snap]} (index/index-snapshot! conn {:repo repo :kind :commit})]
          (binding [*ctx* (q/context (d/db conn) snap)]
            (t)))
        (finally (store/close conn) (tu/delete-tree db-dir) (tu/delete-tree repo))))))

(deftest name-resolution
  (testing "FQN"
    (is (= {:fqn 'fx.util/helper} (q/resolve-name *ctx* "fx.util/helper" nil))))
  (testing "alias-qualified in a namespace context"
    (is (= {:fqn 'clojure.string/trim} (q/resolve-name *ctx* "str/trim" "fx.core"))))
  (testing "unqualified in a namespace context: own var, then how that file resolved it"
    (is (= {:fqn 'fx.core/uses-call} (q/resolve-name *ctx* "uses-call" "fx.core")))
    (is (= {:fqn 'fx.util/helper} (q/resolve-name *ctx* "helper" "fx.core"))))
  (testing "unqualified without context: unique match, or candidates"
    (is (= {:fqn 'fx.util/helper} (q/resolve-name *ctx* "helper" nil)))
    (is (= 2 (count (:candidates (q/resolve-name *ctx* "shout" nil)))))))

(deftest def-and-source
  (let [r (q/def* *ctx* {:name "fx.util/helper"})]
    (is (= 'fx.util/helper (:fqn r)))
    (is (= "src/fx/util.clj" (:path (first (:items r)))))
    (is (= [1] (:arities (first (:items r)))))
    (is (nil? (:source (first (:items r)))) "source only on request"))
  (is (= "(defn helper [x] x)" (:source (first (:items (q/source *ctx* {:name "fx.util/helper"}))))))
  (testing ".cljc vars list one entry per lang"
    (is (= [:clj :cljs] (mapv :lang (:items (q/def* *ctx* {:name "fx.plat/both"})))))))

(deftest callers-and-callees
  (let [r (q/callers *ctx* {:name "fx.util/helper"})]
    (testing "comment forms are left out unless asked for"
      (is (not-any? #(= :comment (:owner %)) (:items r)))
      (is (some #(= :comment (:owner %)) (:items (q/callers *ctx* {:name "fx.util/helper" :include-comments true})))))
    (testing "defmethod and protocol impl bodies are attributed"
      (is (some #(= 'fx.core/area (:from %)) (:items r)))
      (is (some #(= 'fx.core/pm (:from %)) (:items r))))
    (testing "a .cljc call site appears once, with both langs"
      (is (= [:clj :cljs] (:langs (first (filter #(= 'fx.plat/both (:from %)) (:items r))))))))
  (testing "two calls on one line are two sites"
    (is (= 2 (count (filter #(= 'fx.core/twice (:from %)) (:items (q/callers *ctx* {:name "fx.util/helper" :limit 100})))))))
  (testing "transitive callers"
    (let [r (q/callers *ctx* {:name "fx.core/pm" :depth 2})]
      (is (some #(= 'fx.core/calls-protocol (:fqn %)) (:items r)))))
  (testing "callees, internal by default"
    (let [r (q/callees *ctx* {:name "fx.core/local-fn"})]
      (is (= ['fx.util/helper] (mapv :fqn (:items r))))
      (is (= 0 (:total (q/callees *ctx* {:name "fx.core/uses-call"}))) "external callees hidden by default")
      (is (= [{:fqn 'clojure.string/upper-case :kinds [:call] :in-snapshot false}]
             (mapv #(dissoc % :depth :via) (:items (q/callees *ctx* {:name "fx.core/uses-call" :external true})))))))
  (testing "limit and offset"
    (let [r (q/callers *ctx* {:name "fx.util/helper" :limit 2 :offset 1})]
      (is (= 2 (count (:items r))))
      (is (< 2 (:total r))))))

(deftest namespaces
  (let [r (q/ns* *ctx* {:name "fx.core"})]
    (is (some #(= {:ns 'clojure.string :alias 'str} %) (:requires r)))
    (is (some #(= 'uses-call (:name %)) (:items (:publics r)))))
  (is (= ['fx.core 'fx.plat] (mapv :ns (:items (q/ns-deps *ctx* {:name "fx.util" :direction :in})))))
  (is (some #(= 'fx.util (:ns %)) (:items (q/ns-deps *ctx* {:name "fx.core"})))))

(deftest find-by-name
  (let [r (q/find* *ctx* {:text "shout"})]
    (is (= #{'script.scripts.tool/shout 'script.scripts.other-tool/shout} (set (map :fqn (:items r)))))))

(deftest q-escape-hatch
  (testing "snapshot-scoped query with the provided rule"
    (let [r (q/q *ctx* {:query "[:find [?f ...] :in $ % ?snap :where (in-snapshot ?snap ?fv) [?v :var/fv ?fv] [?v :var/fqn ?f] [(clojure.string/starts-with? ?f \"fx.util\")]]"})]
      (is (= ['fx.util/helper] (:items r)))))
  (testing "functions outside the allow-list are rejected, not evaluated"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not allowed"
                          (q/q *ctx* {:query "[:find ?x :where [(clojure.java.shell/sh \"true\") ?x]]"})))))

(deftest signatures
  (let [sig #(:sig (first (:items (q/def* *ctx* {:name %}))))]
    (testing "clj-kondo's inferred types, per arity"
      (is (= {:args [:number :number] :ret :number} (get-in (sig "fx.typed/add") [:inferred 2]))))
    (testing "type hints: argument and return"
      (is (= {:args ['String] :ret 'String} (get-in (sig "fx.typed/greet") [:hints 1])))
      (is (= :string (get-in (sig "fx.typed/greet") [:inferred 1 :ret]))))
    (testing ":pre/:post per arity, and arglists"
      (is (= {:pre ['(<= lo hi)]} (get-in (sig "fx.typed/clamp") [:pre-post 3])))
      (is (= ["[x]" "[x lo hi]"] (:arglists (sig "fx.typed/clamp")))))
    (testing "Malli schemas: :malli/schema metadata and (m/=> name schema)"
      (is (= [:=> [:cat :int] :int] (:malli (sig "fx.typed/sq"))))
      (is (= '[:=> [:cat number?] number?] (:malli (sig "fx.typed/half")))))))

(deftest at-a-position
  (testing "a line inside a defn gives the var and its top-level form"
    (let [r (q/at *ctx* {:path "src/fx/lazy.clj" :line 8})]
      (is (= 'fx.lazy/install (get-in r [:var :fqn])))
      (is (= [:clj] (get-in r [:var :langs])))
      (is (= 8 (get-in r [:form :row])))
      (is (string? (:blob r)))))
  (testing "the ns form, with source"
    (let [r (q/at *ctx* {:path "src/fx/lazy.clj" :line 1 :source true})]
      (is (nil? (:var r)) "the ns form is not a var")
      (is (= :ns (get-in r [:form :kind])))))
  (testing "a column outside the form on the same line"
    (is (nil? (:var (q/at *ctx* {:path "src/fx/lazy.clj" :line 8 :col 200})))))
  (testing "a blank line between forms"
    (is (nil? (:form (q/at *ctx* {:path "src/fx/lazy.clj" :line 3})))))
  (testing "unknown path"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"no file in this snapshot"
                          (q/at *ctx* {:path "src/fx/nope.clj" :line 1})))))
