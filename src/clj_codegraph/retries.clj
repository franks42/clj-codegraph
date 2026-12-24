(ns clj-codegraph.retries
  "Which code may run more than once per call? swap! runs its function again when another
  thread changed the atom in between, and a transaction does the same with alter and
  commute, so that function should have no side effects (Frank, 2026-12-23).

  Works on one top-level form (edamame, with locations) and finds, for each such call, the
  spans that are part of the function given: the body of an inline fn, or a function's
  name, also inside partial, comp and the like. What is computed to *make* the function,
  such as the argument of (partial f (x)), runs once and isn't in a span. A function that
  can't be read off the call (a local, or the result of another call) makes it unclear.
  In (swap! a update k g), update runs g, so g counts too."
  (:require [clj-codegraph.coretable :as core]))

(def retrying
  "clojure.core names that may run the function they're given more than once."
  #{"swap!" "swap-vals!" "alter" "commute"})

(def ^:private threading #{"->" "some->" "doto"})

(def ^:private combining
  "Functions that make a function out of others: how many of the arguments are functions."
  {"fnil" 1 "memoize" 1 "complement" 1 "comp" :all "juxt" :all "every-pred" :all "some-fn" :all})

(defn- core-head [x]
  (when (and (seq? x) (symbol? (first x)) (contains? #{nil "clojure.core" "cljs.core"} (namespace (first x))))
    (name (first x))))

(defn- span [x]
  (let [{:keys [row col end-row end-col]} (meta x)] (when row [row col end-row end-col])))

(declare fn-spans)

(defn- passed-on
  "Spans of the functions that f itself calls: args are what f gets after its first
  `offset` arguments. A core function's arguments are known from the table; for any other
  f, an inline fn is taken to be called."
  [f offset args in locals]
  (let [core-name (when (and (symbol? f) (contains? #{nil "clojure.core" "cljs.core"} (namespace f)) (not (locals f)))
                    (symbol (name f)))
        n (+ offset (count args))
        known (when (and core-name (core/listed? core-name false)) (set (core/called-positions core-name n false)))
        rs (for [[i a] (map-indexed vector args)
                 :when (if known (known (+ offset i)) (#{"fn" "fn*"} (core-head a)))]
             (fn-spans a in locals))]
    {:spans (mapcat :spans rs) :unclear? (boolean (some :unclear? rs))}))

(defn- both [a b] {:spans (concat (:spans a) (:spans b)) :unclear? (or (:unclear? a) (:unclear? b))})

(defn- fn-spans
  "{:spans [...] :unclear? bool} of x, an expression that gives a function, inside list in.
  Only lists have a location: a function's name is found by name, directly inside `in`."
  [x in locals]
  (let [h (core-head x)]
    (cond
      (symbol? x) (if (and (nil? (namespace x)) (locals x)) {:unclear? true}
                      {:spans [{:span (span in) :name (name x) :not-in (vec (keep span (rest in)))}]})
      (#{"fn" "fn*" "bound-fn"} h) {:spans [{:span (span x)}]}
      (= "partial" h) (both (fn-spans (second x) x locals) (passed-on (second x) 0 (drop 2 x) x locals))
      (combining h) (let [n (combining h)
                          rs (map #(fn-spans % x locals) (if (= :all n) (rest x) (take n (rest x))))]
                      {:spans (mapcat :spans rs) :unclear? (boolean (some :unclear? rs))})
      (seq? x) {:unclear? true}
      :else {}))) ; a keyword, map or set: a lookup

(defn- symbols-in [x] (filter symbol? (tree-seq coll? seq x)))

(defn- binders
  "Names a form makes local, coarsely: every symbol in the parameters and binding names."
  [x]
  (let [h (core-head x) v (first (filter vector? (rest x)))]
    (cond
      (#{"let" "let*" "loop" "loop*" "binding" "for" "doseq" "dotimes" "with-open" "when-let" "if-let" "when-some"
         "if-some" "when-first"} h) (mapcat symbols-in (take-nth 2 v))
      (#{"letfn"} h) (keep #(when (seq? %) (first %)) v)
      (#{"fn" "fn*" "bound-fn" "defn" "defn-" "defmethod" "defmacro"} h)
      (concat (mapcat symbols-in (if (= "defmethod" h) (take 2 (filter vector? (rest x))) (when v [v])))
              (when (#{"fn" "fn*" "bound-fn"} h) (filter symbol? (take 1 (rest x))))
              (mapcat #(when (and (seq? %) (vector? (first %))) (symbols-in (first %))) (rest x)))
      :else (mapcat #(when (and (seq? %) (vector? (second %))) (symbols-in (second %)))
                    (when (#{"reify" "deftype" "defrecord" "extend-type" "extend-protocol" "proxy"} h) x)))))

(defn analyze
  "[{:op name :pos [row col] :spans [{:span [r c er ec] :name s :not-in [span …]} …]
  :unclear? bool} …] for a top-level form. With :name, only a use of that name counts, and
  not one in a :not-in span."
  [form]
  (let [out (volatile! [])]
    (letfn [(ev [x locals threaded?]
              (cond
                (seq? x)
                (let [h (core-head x)
                      locals (into locals (binders x))]
                  (when-not (= "quote" h)
                    (when (retrying h)
                      (let [args (if threaded? (rest x) (drop 2 x)) f (first args)]
                        (when (and f (span x))
                          (let [{:keys [spans unclear?]} (both (fn-spans f x locals) (passed-on f 1 (rest args) x locals))]
                            (vswap! out conj {:op h :pos (vec (take 2 (span x)))
                                              :spans (vec (filter :span spans)) :unclear? (boolean unclear?)})))))
                    (doseq [[i c] (map-indexed vector x)]
                      (ev c locals (boolean (or (and (threading h) (< 1 i))
                                                (and (= "cond->" h) (< 2 i) (odd? i))))))))
                (reader-conditional? x) (ev (:form x) locals false)
                (map? x) (doseq [c (concat (keys x) (vals x))] (ev c locals false))
                (coll? x) (doseq [c x] (ev c locals false))))]
      (ev form #{} false))
    @out))
