(ns clj-codegraph.params
  "Evidence for :unknown/param (design §7.3): places where a var may call a
  function it was handed. Rules:
    1/6  a local in call position (clj-kondo: the local-usage span covers the call form)
    2    a local threaded into a step position (-> x f), not cond-> tests
    3    a local passed in a called-argument position of a known higher-order fn
    7    a call whose head is an expression ((:handler opts) req)
  Locals bound to inline fns (let/letfn) are exempt; so are set/keyword/map-bound locals
  used as predicates (S0.3 cause 6)."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

(def seed (delay (edn/read-string (slurp (io/resource "effects-seed.edn")))))

(defn- fn-form? [x] (and (seq? x) (symbol? (first x)) (#{"fn" "fn*"} (name (first x)))))

(defn- data-form?
  "A value that is callable but pure as a function: set, keyword, map, vector literals or (set …)."
  [x]
  (or (set? x) (keyword? x) (map? x) (vector? x)
      (and (seq? x) (symbol? (first x)) (#{"set" "hash-set" "into"} (name (first x))))))

(defn- children [x]
  (cond
    (reader-conditional? x) (take-nth 2 (rest (:form x))) ; the branch forms
    (map? x) (concat (keys x) (vals x))
    (coll? x) (seq x)
    :else nil))

(defn exempt-locals
  "Names bound (anywhere in form) to inline fns or to callable data: calling them adds nothing."
  [form]
  (let [acc (volatile! #{})]
    (letfn [(walk [x]
              (when (seq? x)
                (when (symbol? (first x))
                  (case (name (first x))
                    ("let" "loop" "when-let" "if-let" "when-some" "if-some" "binding")
                    (when (vector? (second x))
                      (doseq [[b init] (partition 2 (second x))]
                        (when (and (symbol? b) (or (fn-form? init) (data-form? init))) (vswap! acc conj b))))
                    "letfn" (when (vector? (second x))
                              (doseq [f (second x)] (when (seq? f) (vswap! acc conj (first f)))))
                    nil)))
              (run! walk (children x)))]
      (walk form))
    @acc))

(def ^:private threading #{"->" "->>" "some->" "some->>" "cond->" "cond->>" "doto"})

(defn walk-hits
  "Rules 2, 3 and 7 for one top-level form. local-names: names of locals in the file;
  call-at: {[row col] target-fqn} for var-usage call forms. Returns [{:row :col :name :rule}]."
  [form local-names call-at]
  (let [exempt (exempt-locals form)
        param? #(and (symbol? %) (local-names %) (not (exempt %)))
        hits (volatile! [])]
    (letfn [(walk [x]
              (when (seq? x)
                (let [{:keys [row col]} (meta x)
                      head (first x)]
                  (when (and row (symbol? head) (threading (name head)))
                    (doseq [step (if (#{"cond->" "cond->>"} (name head))
                                   (take-nth 2 (drop 3 x)) ; (cond-> init test form …): forms only
                                   (drop 2 x))
                            :when (param? step)]
                      (vswap! hits conj {:row row :col col :name step :rule 2})))
                  (when-let [idxs (and row (get-in @seed [:hofs (call-at [row col])]))]
                    (let [args (vec (rest x))]
                      (doseq [i (if (= :all idxs) (range (count args)) idxs)
                              :let [arg (get args i)]
                              :when (param? arg)]
                        (vswap! hits conj {:row row :col col :name arg :rule 3}))))
                  (when (and row (seq? head) (not (fn-form? head))
                             (not (and (symbol? (first head)) (#{"quote" "var"} (name (first head))))))
                    (vswap! hits conj {:row row :col col :name (symbol "expr" (str (first head))) :rule 7}))))
              (run! walk (children x)))]
      (walk form))
    @hits))

(defn call-position-hits
  "Rule 1/6 from clj-kondo local-usages: span covers the call form, not just the symbol."
  [local-usages exempt-for]
  (for [u local-usages
        :when (and (:name-col u) (not= (:col u) (:name-col u)))
        :when (not ((exempt-for [(:row u) (:col u)]) (:name u)))]
    {:row (:row u) :col (:col u) :name (:name u) :rule 1 :lang (:lang u)}))
