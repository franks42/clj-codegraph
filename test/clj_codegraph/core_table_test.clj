(ns clj-codegraph.core-table-test
  "The draft clojure.core table is complete and consistent (docs/design/klara-lessons.md, P0-a)."
  (:require [clj-codegraph.coretable :as core]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.test :refer [deftest is testing]]))

(def table (edn/read-string (slurp (io/resource "effects/clojure.core.edn"))))
(def seed (edn/read-string (slurp (io/resource "effects-seed.edn"))))
(def known-effects
  #{:io/fs :io/net :io/process :io/console :io/log :state/read :state/settings :state/write :state/define
    :nondet :nondet/run :state/new :concurrency :eval :unknown/java :unknown/external :unknown/param :unknown/dispatch})

(def macro-names
  (let [{:keys [effects none defining]} (:macros table)] (concat (keys effects) none defining)))
(def fn-names (concat (keys (:effects table)) (:pure table)))

(deftest every-name-once
  (when (= (:version table) (clojure-version))
    (let [{macros true fns false} (group-by #(boolean (:macro (meta (val %)))) (ns-publics 'clojure.core))]
      (is (= (set (map key macros)) (set macro-names)))
      (is (= (set (map key fns)) (set fn-names)))))
  (is (empty? (for [[n c] (frequencies (concat macro-names fn-names)) :when (> c 1)] n))))

(deftest special-forms
  (let [{:keys [effects none]} (:special-forms table)
        listed (concat (keys effects) none)]
    ;; clojure.core/import* is the one special form with a namespace
    (is (= (set (map (comp symbol name) (keys (. clojure.lang.Compiler specials)))) (set listed)))
    (is (empty? (set/intersection (set listed) (set (concat macro-names fn-names)))))))

(deftest valid-values
  (doseq [[n v] (concat (:effects table) (get-in table [:macros :effects])) s (if (map? v) (vals v) [v])]
    (is (and (set? s) (set/subset? s known-effects)) n))
  (is (set/subset? (set (concat (keys (:calls table)) (keys (:review table)))) (set fn-names))))

(deftest keeps-seed-entries
  (testing "the draft adds to the seed table and drops none of its effects"
    (let [all (merge (:effects table) (get-in table [:macros :effects]) (get-in table [:special-forms :effects]))]
      (doseq [[k v] (:vars seed)
              :let [n (symbol (name k))]
              :when (= "clojure.core" (namespace k))]
        (is (set/subset? v (get all n)) k)))))

(deftest cljs-list
  (let [{:keys [effects pure macros]} @core/cljs-table
        names (concat (keys effects) pure (keys (:effects macros)) (:none macros) (:defining macros))]
    (is (empty? (for [[n c] (frequencies names) :when (> c 1)] n)) "once each")
    (is (empty? (filter #(core/listed? % false) names)) "shared names belong in clojure.core.edn")
    (is (every? core/cljs-only? names))
    (doseq [[n v] effects] (is (set/subset? v known-effects) n))))
