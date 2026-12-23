(ns clj-codegraph.labels-test
  "The data dictionary has a definition for every label the tools can show."
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.labels :as labels]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(defn- effect-keywords
  "Every effect keyword in a table or a source file."
  [text]
  (set (map (comp keyword #(subs % 1))
            (re-seq #":(?:io|state|nondet|unknown)/[a-z]+(?![\w/.-])|:(?:nondet|concurrency|eval)(?![\w/.-])" text))))

(deftest every-effect-is-defined
  (doseq [f ["effects/clojure.core.edn" "effects/cljs.core.edn" "effects-seed.edn"]
          e (effect-keywords (slurp (io/resource f)))]
    (is (labels/label e) (str e " in " f)))
  (doseq [e (effect-keywords (slurp (io/resource "clj_codegraph/effects.clj")))]
    (is (labels/label e) (str e " in effects.clj"))))

(deftest every-summary-is-defined
  (doseq [effs [[] [:io/log] [:state/read] [:unknown/java] [:io/fs] [:state/write] [:io/fs :unknown/java]]
          v (conj (fx/views effs) (fx/purity effs))]
    (is (labels/label v) v)))

(deftest every-move-of-a-walk-is-defined
  (doseq [f (.listFiles (io/file "docs/design/walk-trial")) :when (str/ends-with? (str f) ".edn")
          m (keep :move (:steps (edn/read-string (slurp f))))]
    (is (labels/label m) m)))

(deftest well-formed
  (let [all (mapcat :labels @labels/groups)]
    (is (apply distinct? (map :id all)))
    (is (apply distinct? (map (comp labels/anchor :id) all)))
    (doseq [l all] (is (and (:name l) (str/ends-with? (:means l) ".")) (:id l))))
  (testing "a hover text: the definition, what it doesn't say, an example"
    (is (= 3 (count (str/split-lines (labels/explain :pure))))))
  (is (= ":no/such" (labels/label-name :no/such))))
