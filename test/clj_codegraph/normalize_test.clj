(ns clj-codegraph.normalize-test
  (:require [clj-codegraph.analyze :as an]
            [clj-codegraph.normalize :as norm]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]))

(def fixture-paths ["src/fx/core.clj" "src/fx/util.clj" "src/fx/plat.cljc" "scripts/tool.clj" "scripts/other_tool.clj"])

(defn normalized []
  (let [files (into {} (for [p fixture-paths] [p (slurp (io/file "test-resources/fixture-repo" p))]))
        analyzed (an/analyze-files files nil)]
    (into {} (for [[p a] analyzed] [p (norm/normalize-file p (str "blob-" p) a)]))))

(defn var-by-fqn [n fqn] (first (filter #(= fqn (:var/fqn %)) (:vars n))))

(deftest vars-and-value-defs
  (let [core (get (normalized) "src/fx/core.clj")]
    (testing "var versions are keyed by file version + FQN + lang"
      (is (= (str "blob-src/fx/core.clj#a" an/analyzer-version "|fx.core/uses-call|clj") (:var/key (var-by-fqn core 'fx.core/uses-call)))))
    (testing "a def with a non-fn value is a value def (design §7.3)"
      (is (true? (:var/value-def? (var-by-fqn core 'fx.core/config))))
      (is (true? (:var/value-def? (var-by-fqn core 'fx.core/m)))))
    (testing "defs whose value is a fn count like defn"
      (is (false? (:var/value-def? (var-by-fqn core 'fx.core/f-alias))))
      (is (false? (:var/value-def? (var-by-fqn core 'fx.core/handler-fn))))
      (is (false? (:var/value-def? (var-by-fqn core 'fx.core/uses-call)))))
    (testing "source and hash are captured"
      (is (= "(defn uses-call [s] (str/upper-case s))" (:var/source (var-by-fqn core 'fx.core/uses-call))))
      (is (= 64 (count (:var/hash (var-by-fqn core 'fx.core/uses-call))))))))

(defn usages-to [n target] (filter #(= target (:usage/to %)) (:usages n)))

(deftest usage-attribution
  (let [core (get (normalized) "src/fx/core.clj")
        helper (usages-to core 'fx.util/helper)
        by-row (group-by :usage/row helper)]
    (testing "usages inside a defn belong to that var, with a ref to the var version"
      (is (= 'fx.core/in-own-macro (:usage/from-fqn (first (by-row 14)))))
      (is (= :var (:usage/owner-kind (first (by-row 14)))))
      (is (string? (:usage/from-var (first (by-row 14))))))
    (testing "comment forms are marked, not counted as load-time code"
      (is (= :comment (:usage/owner-kind (first (by-row 15))))))
    (testing "real top-level calls are load-time"
      (is (= :load (:usage/owner-kind (first (by-row 16))))))
    (testing "defmethod bodies belong to the multimethod"
      (is (= [:defmethod 'fx.core/area] ((juxt :usage/owner-kind :usage/from-fqn) (first (by-row 18))))))
    (testing "protocol impl bodies belong to the protocol method"
      (is (= [:impl 'fx.core/pm] ((juxt :usage/owner-kind :usage/from-fqn) (first (by-row 20))))))
    (testing "ref + synthesized call for HOF args collapse into one call"
      (let [uc (usages-to core 'clojure.string/upper-case)]
        (is (= 1 (count (filter #(= 9 (:usage/row %)) uc))))
        (is (= :call (:usage/kind (first (filter #(= 9 (:usage/row %)) uc)))))))
    (testing "binding symbols of unknown macros are dropped"
      (is (empty? (usages-to core '?/conn))))))

(deftest cljc-and-scripts
  (let [n (normalized)
        plat (get n "src/fx/plat.cljc")]
    (testing ".cljc vars exist once per lang"
      (is (= #{:clj :cljs} (set (map :var/lang (filter #(= 'fx.plat/both (:var/fqn %)) (:vars plat)))))))
    (testing "ns-less scripts get a path-based pseudo-namespace and a path-scoped file version key"
      (let [tool (get n "scripts/tool.clj")
            other (get n "scripts/other_tool.clj")]
        (is (some? (var-by-fqn tool 'script.scripts.tool/shout)))
        (is (some? (var-by-fqn other 'script.scripts.other-tool/shout)))
        (is (= (str "blob-scripts/tool.clj@scripts/tool.clj#a" an/analyzer-version) (get-in tool [:fv :fv/key])))))))

(deftest hash-ignores-formatting
  (let [h #(-> (an/parse-forms %) :forms first :hash)]
    (is (= (h "(defn f [x]\n  (inc x))") (h "(defn f [x] ;; comment\n (inc   x))")))
    (is (not= (h "(defn f [x] (inc x))") (h "(defn f [x] (dec x))")))))
