(ns clj-codegraph.fresh
  "Objects a function makes for itself (P0-b of docs/design/klara-lessons.md; Frank,
  2026-12-22: Q11, Q17, Q22 in docs/design/core-table-review.md). Changes nobody outside
  the function can see don't count:

    - a write to an array or transient the function made itself adds nothing: aset and
      its typed forms, Arrays/fill and the other in-place Arrays methods, conj!, assoc!,
      dissoc!, disj!, pop!, persistent!;
    - making a reference type (atom, ref, agent, volatile!, promise, transient, a regex
      Matcher) adds nothing when the object never leaves the function.

  Works on one top-level form (edamame, with locations). A local is fresh when a let or
  loop binds it to a maker call, or to a transient op on a fresh local. Conservative:
  a fresh object counts as leaving the function when it is returned, passed to any other
  function, put in a collection, recurred into a loop local that isn't its own, or used
  inside a nested fn (a closure can outlive the call). Writes inside a nested fn to the
  outer function's objects count. Arrays are values (Q22): making one adds nothing, so
  only writes to them matter, and those count once the array came from outside.

  Returns {:calls #{[row col]} :refs [{:span [r c er ec] :to sym}]}: call forms whose
  effects drop, and value uses (conj! passed to reduce) inside a span.")

(defn- head [x] (when (and (seq? x) (symbol? (first x))) (first x)))
(defn- head-name [x] (some-> (head x) name))
(defn- head-str [x] (some-> (head x) str))

(def ^:private array-makers
  #{"boolean-array" "byte-array" "char-array" "double-array" "float-array" "int-array" "long-array"
    "short-array" "object-array" "make-array" "into-array" "aclone"
    "Arrays/copyOf" "Arrays/copyOfRange" "java.util.Arrays/copyOf" "java.util.Arrays/copyOfRange"})

(def ^:private ref-makers #{"atom" "ref" "agent" "volatile!" "promise" "transient" "re-matcher"})

(def ^:private transient-ops #{"conj!" "assoc!" "dissoc!" "disj!" "pop!"})

(def ^:private array-writes
  #{"aset" "aset-boolean" "aset-byte" "aset-char" "aset-double" "aset-float" "aset-int" "aset-long"
    "aset-short"
    "Arrays/fill" "Arrays/sort" "Arrays/parallelSort" "Arrays/setAll" "Arrays/parallelSetAll"
    "Arrays/parallelPrefix" "java.util.Arrays/fill" "java.util.Arrays/sort" "java.util.Arrays/parallelSort"
    "java.util.Arrays/setAll" "java.util.Arrays/parallelSetAll" "java.util.Arrays/parallelPrefix"})

;; take the object as first argument, don't keep it, and don't return it
(def ^:private uses
  #{"deref" "count" "get" "nth" "contains?" "aget" "alength" "swap!" "reset!" "vswap!" "vreset!"
    "compare-and-set!" "swap-vals!" "reset-vals!" "deliver" "re-find" "re-groups"})

(def ^:private let-like #{"let" "let*" "loop" "loop*"})
(def ^:private let-branch #{"when-let" "if-let" "when-some" "if-some" "when-first"})
(def ^:private fn-like #{"fn" "fn*" "defn" "defn-" "defmethod" "bound-fn" "letfn" "reify" "proxy" "deftype"
                         "defrecord" "extend-protocol" "extend-type" "defmacro"})

(defn- binding-syms [b]
  (filter symbol? (tree-seq coll? #(if (map? %) (concat (keys %) (vals %)) (seq %)) b)))

(defn- pos [x] (let [{:keys [row col]} (meta x)] (when row [row col])))
(defn- span [x] (let [{:keys [row col end-row end-col]} (meta x)] (when row [row col end-row end-col])))

(defn- children [x]
  (cond
    (reader-conditional? x) (take-nth 2 (rest (:form x)))
    (map? x) (concat (keys x) (vals x))
    (coll? x) (seq x)
    :else nil))

(defn- fn-arities
  "[[params body-forms] …] of a fn-like form, after its name, docstring and attr map."
  [x]
  (let [more (drop-while #(not (or (vector? %) (seq? %))) (rest x))]
    (cond
      (vector? (first more)) [[(first more) (rest more)]]
      :else (keep #(when (and (seq? %) (vector? (first %))) [(first %) (rest %)]) more))))

(defn analyze
  "Local-only call positions in one top-level form; see the namespace doc."
  [form]
  (let [sites (volatile! {}) ; id -> {:kind :array|:transient|:ref :pos [r c] :escaped? bool}
        calls (volatile! #{})
        refs (volatile! [])
        next-id (volatile! 0)
        new-site! (fn [kind x]
                    (let [id (vswap! next-id inc)]
                      (vswap! sites assoc id {:kind kind :pos (pos x)})
                      #{id}))
        escape! (fn [ss] (doseq [s ss] (vswap! sites assoc-in [s :escaped?] true)))
        drop! (fn [x] (when-let [p (pos x)] (vswap! calls conj p)))]
    (letfn [(lookup [env sym]
              (when-let [{:keys [sites depth]} (get (:locals env) sym)]
                (if (< depth (:depth env))
                  (do (escape! sites) nil) ; used inside a closure
                  sites)))
            (shadow [env syms] (update env :locals #(apply dissoc % syms)))
            (bind [env sym ss] (assoc-in env [:locals sym] {:sites ss :depth (:depth env)}))
            (fresh-only? [ss] (and (seq ss) (every? #(#{:array :transient} (get-in @sites [% :kind])) ss)))
            ;; evaluate x; returns the fresh sites its value may be
            (ev [x env]
              (cond
                (symbol? x) (or (lookup env x) #{})
                (seq? x) (ev-seq x env)
                (or (vector? x) (map? x) (set? x) (reader-conditional? x))
                (do (doseq [c (children x)] (escape! (ev c env))) #{})
                :else #{}))
            (escaping [xs env] (doseq [c xs] (escape! (ev c env))))
            (body [forms env] ; implicit do: the last value is the result
              (doseq [f (butlast forms)] (ev f env))
              (if (seq forms) (ev (last forms) env) #{}))
            (ev-fn [x env]
              (let [inner (update env :depth inc)
                    inner (dissoc inner :recur)]
                (case (head-name x)
                  "defmacro" #{} ; expands away; its body builds code
                  "letfn" (let [fns (when (vector? (second x)) (second x))
                                env' (shadow env (keep #(when (seq? %) (first %)) fns))]
                            (doseq [f fns :when (seq? f)] (ev-fn (cons 'fn (rest f)) env'))
                            (body (drop 2 x) env'))
                  ("reify" "proxy" "deftype" "defrecord" "extend-protocol" "extend-type")
                  ;; method bodies are closures; anything else inside is walked as escaping
                  (do (doseq [c (rest x)]
                        (if (and (seq? c) (symbol? (first c)) (vector? (second c)))
                          (escape! (body (drop 2 c) (shadow inner (binding-syms (second c)))))
                          (escaping [c] inner)))
                      #{})
                  (let [arities (fn-arities x)]
                    (if (empty? arities)
                      (escaping (rest x) inner)
                      (doseq [[params forms] arities]
                        (let [e (-> inner (shadow (binding-syms params))
                                    (assoc :recur {:locals (vec (map (constantly nil) params))}))]
                          (escape! (body forms e)))))
                    #{}))))
            (ev-let [x env loop?]
              (let [pairs (partition 2 (second x))
                    [env slots] (reduce (fn [[env slots] [b init]]
                                          (let [ss (ev init env)]
                                            (if (and (symbol? b) (seq ss))
                                              [(bind env b ss) (conj slots ss)]
                                              (do (escape! ss) [(shadow env (binding-syms b)) (conj slots nil)]))))
                                        [env []] pairs)
                    env (if loop? (assoc env :recur {:locals slots}) env)]
                (body (drop 2 x) env)))
            (ev-seq [x env]
              (let [h (head-name x) hs (head-str x) args (rest x)]
                (cond
                  (nil? h) (do (escaping x env) #{})
                  (= "quote" h) #{}
                  (fn-like h) (ev-fn x env)
                  (and (let-like h) (vector? (second x))) (ev-let x env (#{"loop" "loop*"} h))
                  (and (let-branch h) (vector? (second x)))
                  (let [[b init] (second x) ss (ev init env)]
                    (escape! ss) ; destructured or tested: don't follow
                    (let [env (shadow env (binding-syms b))]
                      (reduce into #{} (map #(ev % env) (drop 2 x)))))
                  (= "recur" h)
                  (let [slots (get-in env [:recur :locals])]
                    (doseq [[i a] (map-indexed vector args)
                            :let [ss (ev a env) own (get slots i)]]
                      (when-not (and (seq ss) own (every? own ss)) (escape! ss)))
                    #{})
                  (#{"if" "if-not"} h) (do (ev (first args) env) (reduce into #{} (map #(ev % env) (rest args))))
                  (#{"when" "when-not"} h) (do (ev (first args) env) (body (rest args) env))
                  (= "do" h) (body args env)
                  (= "cond" h) (reduce into #{} (map-indexed (fn [i a] (let [ss (ev a env)] (if (even? i) #{} ss))) args))
                  (= "try" h) (let [plain (remove #(#{"catch" "finally"} (head-name %)) args)
                                    r (body plain env)]
                                (doseq [c args :when (= "catch" (head-name c))]
                                  (escape! (body (drop 3 c) (shadow env [(nth c 2 nil)]))))
                                (doseq [c args :when (= "finally" (head-name c))] (body (rest c) env))
                                r)
                  (or (array-makers h) (array-makers hs)) (do (escaping args env) (new-site! :array x))
                  (ref-makers h) (do (escaping args env) (new-site! (if (= "transient" h) :transient :ref) x))
                  (transient-ops h) (let [ss (ev (first args) env)]
                                      (escaping (rest args) env)
                                      (if (fresh-only? ss) (do (drop! x) ss) ss))
                  (= "persistent!" h) (let [ss (ev (first args) env)]
                                        (when (fresh-only? ss) (drop! x))
                                        #{})
                  (or (array-writes h) (array-writes hs))
                  (let [ss (ev (first args) env)]
                    (escaping (rest args) env)
                    (when (fresh-only? ss) (drop! x))
                    #{})
                  (uses h) (do (ev (first args) env) (escaping (rest args) env) #{})
                  ;; (reduce conj! (transient …) coll): the transient stays with reduce
                  (and (#{"reduce"} h) (= 3 (count args)) (symbol? (first args)) (transient-ops (name (first args))))
                  (let [ss (ev (second args) env)]
                    (escaping [(nth args 2)] env)
                    (if (fresh-only? ss)
                      (do (when-let [sp (span x)] (vswap! refs conj {:span sp :to (symbol "clojure.core" (name (first args)))}))
                          ss)
                      (do (escape! ss) #{})))
                  (= "doto" h) (let [ss (ev (first args) env)]
                                 (doseq [step (rest args)]
                                   (if (and (seq? step) (or (array-writes (head-name step)) (array-writes (head-str step))) (fresh-only? ss))
                                     (do (drop! step) (escaping (rest step) env))
                                     (do (escape! ss) (when (seq? step) (escaping (rest step) env)))))
                                 ss)
                  :else (do (escaping args env) #{}))))]
      (escape! (ev form {:locals {} :depth 0})))
    {:calls (into @calls (for [[_ {:keys [kind pos escaped?]}] @sites
                               :when (and pos (not escaped?) (#{:transient :ref} kind))]
                           pos))
     :refs @refs}))
