(ns clj-codegraph.params
  "Evidence for :unknown/param (design §7.3): places where a var may call a
  function it was handed. Rules:
    1/6  a local in call position (clj-kondo: the local-usage span covers the call form)
    2    a local threaded into a step position (-> x f), not cond-> tests
    3    a local passed in a called-argument position of a known higher-order fn: for
         clojure.core the reviewed table's :calls (positions may depend on the argument
         count), and any argument of a core name the table doesn't list (§7.3); for other
         libraries the seed's :hofs
    7    a call whose head is an expression ((:handler opts) req)
  Locals bound to inline fns (let/letfn) are exempt; so are set/keyword/map-bound locals
  used as predicates (S0.3 cause 6)."
  (:require [clj-codegraph.coretable :as core]
            [clojure.edn :as edn]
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

(defn called-positions
  "0-based argument positions that target (an fqn symbol) calls, for a call with n args;
  nil when target isn't known to call any."
  [target n]
  (when (symbol? target)
    (if (#{"clojure.core" "cljs.core"} (namespace target))
      (let [nm (symbol (name target))]
        ;; a core name the table doesn't list may call anything it is given
        (or (core/called-positions nm n (= "cljs.core" (namespace target))) (vec (range n))))
      (let [v (get-in @seed [:hofs target])]
        (cond (nil? v) nil
              (= :all v) (vec (range n))
              (map? v) (let [x (get v n (get v :else []))] (if (= :all x) (vec (range n)) (vec x)))
              :else v)))))

(defn local-scopes
  "clj-kondo locals → {name [[row col scope-end-row scope-end-col] …]}."
  [locals]
  (reduce (fn [m {:keys [name row col scope-end-row scope-end-col]}]
            (if (and row scope-end-row)
              (update m name (fnil conj []) [row col scope-end-row scope-end-col])
              m))
          {} locals))

(defn- in-scope? [scopes nm [r c]]
  (some (fn [[r1 c1 r2 c2]]
          (and (or (> r r1) (and (= r r1) (>= c c1)))
               (or (< r r2) (and (= r r2) (<= c c2)))))
        (get scopes nm)))

(defn walk-hits
  "Rules 2, 3 and 7 for one top-level form. scopes: local-scopes of the file, so a name
  counts as a local only where one is in scope (a record field named type doesn't make
  clojure.core/type a parameter elsewhere); call-at: {[row col] target-fqn} for
  var-usage call forms. Returns [{:row :col :name :rule}]."
  [form scopes call-at]
  (let [exempt (exempt-locals form)
        param? (fn [x p] (and (symbol? x) (in-scope? scopes x p) (not (exempt x))))
        hits (volatile! [])]
    (letfn [(walk [x]
              (when (seq? x)
                (let [{:keys [row col]} (meta x)
                      head (first x)]
                  (when (and row (symbol? head) (threading (name head)))
                    (doseq [step (if (#{"cond->" "cond->>"} (name head))
                                   (take-nth 2 (drop 3 x)) ; (cond-> init test form …): forms only
                                   (drop 2 x))
                            :when (param? step [row col])]
                      (vswap! hits conj {:row row :col col :name step :rule 2})))
                  (when row
                    (let [args (vec (rest x))]
                      (doseq [i (called-positions (call-at [row col]) (count args))
                              :let [arg (get args i)]
                              :when (param? arg [row col])]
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

;;; ---------------------------------------------------------------- format with a literal

(defn locale-free-format?
  "Does this format string give the same text in every locale? Only for conversions known
  to: %s %x %X %o %b %B %c %% (checked on 2026-12-22 against Arabic, Hindi, Turkish and
  German). %d, %f, %e, %g and %, localize digits and separators, %S and %C upper-case by
  locale, %t also reads the time zone, %h is an identity hash and %n depends on the platform."
  [s]
  (and (string? s)
       (every? (fn [[_ flags conv]] (and (not (re-find #"," flags)) (#{"s" "x" "X" "o" "b" "B" "c" "%"} conv)))
               (re-seq #"%([-#+ 0,(<$.\d]*)(.?)" s))))

(defn literal-format-positions
  "[row col] of the (format \"…\" …) calls in form whose literal format string is
  locale-free. A step of -> and its kin gets its first argument from the thread, so the
  literal there isn't the format string: (-> \"%d\" (format \"x\"))."
  [form]
  (let [hits (volatile! #{})]
    (letfn [(walk [x threaded?]
              (when (and (seq? x) (symbol? (first x)))
                (let [{:keys [row col]} (meta x)]
                  (when (and row (not threaded?) (= "format" (name (first x))) (locale-free-format? (second x)))
                    (vswap! hits conj [row col]))))
              (let [thread-first? (and (seq? x) (symbol? (first x))
                                       (#{"->" "some->" "cond->" "doto"} (name (first x))))]
                (doseq [[i c] (map-indexed vector (children x))]
                  (walk c (and thread-first? (or (> i 1) (and threaded? (= i 1))))))))]
      (walk form false))
    @hits))
