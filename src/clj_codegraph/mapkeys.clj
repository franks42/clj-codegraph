(ns clj-codegraph.mapkeys
  "Which map keys a function reads and adds (Frank, 2026-12-22): the implicit contract of
  a map passed along. First version: direct lookups, destructuring, assoc and update.

  Reads:  (:k m) (get m :k) (get-in m [:a :b]) (find m :k), {:keys [k]} and the
          other destructuring forms, and update (it reads the key it changes).
  Adds:   assoc, assoc-in, update, update-in, also through swap! and vswap!.
  A key is a literal: keyword, string or quoted symbol. Threading macros are followed.

  Each map is a place: a root (an argument of the function, or another expression) and a
  path of keys. A local bound to a place keeps it, so (let [u (:user req)] (:id u)) reads
  [:user :id] of req. A key the function wrote itself isn't read from the argument.
  @x is the same place as x: the contract is about the map inside.

  What it sees but can't follow becomes a :miss fact, so an answer can say it is
  incomplete: a computed key, (contains? x :k), where x may be a set, the whole map used (select-keys, merge, keys, …), and an
  argument passed on to another function. What it doesn't see at all is in `not-covered`.

  Works on edamame forms of one language, like clj-codegraph.fresh. clj-kondo resolves
  the names of called functions."
  (:require [clojure.string :as str]))

(def not-covered
  (str "Not covered: keywords passed as functions ((map :id xs), juxt, sort-by), a map called as a "
       "function (m :k), .-field access, keys of maps built as literals and returned, keys removed "
       "with dissoc, and keys used inside macros that rewrite their body."))

(def auto-ns-prefix
  "::k and ::alias/k are parsed to :cg-auto.<current or alias>/k (analyze/parse-key-forms)."
  "cg-auto.")

;;; ---------------------------------------------------------------- forms

(defn resolve-reader-conditionals
  "form as one language reads it, call locations kept."
  [form lang]
  (letfn [(branch [rc]
            (let [m (into {} (map vec (partition 2 (:form rc))))]
              (cond (contains? m lang) (get m lang) (contains? m :default) (get m :default) :else ::none)))
          (kids [xs]
            (reduce (fn [acc x]
                      (if (reader-conditional? x)
                        (let [b (branch x)]
                          (cond (= ::none b) acc
                                (:splicing? x) (into acc (kids b))
                                :else (conj acc (walk b))))
                        (conj acc (walk x))))
                    [] xs))
          (walk [x]
            (cond
              (reader-conditional? x) (let [b (branch x)] (when-not (= ::none b) (walk b)))
              (seq? x) (with-meta (apply list (kids x)) (meta x))
              (vector? x) (kids x)
              (map? x) (into {} (map vec (filter #(= 2 (count %)) (partition-all 2 (kids (mapcat identity x))))))
              (set? x) (set (kids x))
              :else x))]
    (walk form)))

;; a value already evaluated, put back into a form when a threading macro is expanded
(deftype Val [place])

(defn- head-name [x] (when (and (seq? x) (symbol? (first x))) (name (first x))))
(defn- pos-of [x] (let [{:keys [row col]} (meta x)] (when row [row col])))

(defn- text [x]
  (cond (symbol? x) (str x)
        (keyword? x) (str x)
        (and (seq? x) (#{"deref"} (head-name x))) (str "@" (text (second x)))
        (seq? x) (str "(" (text (first x)) " …)")
        (map? x) "{…}"
        (vector? x) "[…]"
        :else "…"))

(def ^:private let-like #{"let" "let*" "loop" "loop*" "go-loop" "when-let" "if-let" "when-some" "if-some" "with-open"
                          "when-first" "dotimes"})
(def ^:private seq-binding #{"for" "doseq" "when-first" "dotimes"})
(def ^:private body-like #{"do" "when" "when-not" "locking" "try" "doall" "time" "dosync" "delay" "future" "and"
                           "lazy-seq" "identity"})
(def ^:private skipped #{"quote" "comment" "defmacro" "ns" "defprotocol" "definterface" "import" "require" "use"
                         "declare" "var" "refer" "refer-clojure" "in-ns"})
;; the whole map is used: its keys aren't in the source
(def ^:private whole-map #{"select-keys" "merge" "merge-with" "keys" "vals" "reduce-kv" "update-keys" "update-vals"
                           "dissoc" "into" "conj" "apply" "seq"})
(def ^:private returns-map #{"select-keys" "merge" "dissoc" "into" "conj" "with-meta" "vary-meta" "not-empty"})
(def ^:private typed #{"deftype" "defrecord"})
(def ^:private extending #{"extend-type" "extend-protocol" "reify" "proxy"})

(defn- arities
  "[[params body location] …] of a fn-like form's tail: ([a] …) or (([a] …) ([a b] …)).
  location is the arity's own list when it has several, else nil."
  [tail]
  (let [more (drop-while #(not (or (vector? %) (and (seq? %) (vector? (first %))))) tail)]
    (if (vector? (first more))
      [[(first more) (rest more) nil]]
      (for [a more :when (and (seq? a) (vector? (first a)))] [(first a) (rest a) (pos-of a)]))))

(defn- fn-literal? [x] (contains? #{"fn" "fn*"} (head-name x)))

;;; ---------------------------------------------------------------- the walk

(defn analyze
  "Facts of one top-level form (already one language). resolve-fn: head symbol → the fqn
  clj-kondo resolved it to, or nil. current-ns, aliases {alias ns}: for ::k and ::a/k.
  Returns distinct [{:op :read|:add|:miss :path [k …] :pos [row col] :row r
  :arg i? :on text? :default? bool? :why kw? :to fqn? :to-arg i?}]."
  [form {:keys [resolve-fn current-ns aliases]}]
  (let [facts (volatile! [])
        fix-key (fn [k]
                  (if (and (keyword? k) (some-> (namespace k) (str/starts-with? auto-ns-prefix)))
                    (let [a (subs (namespace k) (count auto-ns-prefix))]
                      (keyword (str (if (= "current" a) current-ns (get aliases (symbol a) a))) (name k)))
                    k))
        quoted-sym? (fn [x] (and (= "quote" (head-name x)) (symbol? (second x))))
        key? (fn [x] (or (keyword? x) (string? x) (quoted-sym? x)))
        ->key (fn [x] (if (seq? x) (second x) (fix-key x)))
        emit! (fn [env op place more]
                (let [[r c] (:pos env)]
                  (when r
                    (vswap! facts conj (merge {:op op :path (:path place) :pos [r c] :row (or (:row env) r)}
                                              (:root place) more)))))
        sub (fn [place k] (update place :path conj k))
        written? (fn [{:keys [path written]}]
                   (some #(and (<= (count %) (count path)) (= % (subvec path 0 (count %)))) written))
        read! (fn [env place k default?]
                (let [p (sub place k)]
                  (when-not (written? p) (emit! env :read p (when default? {:default? true})))
                  p))
        add! (fn [env place path]
               (let [p (update place :path into path)]
                 (emit! env :add p nil)
                 (update place :written (fnil conj #{}) (:path p))))
        miss! (fn [env place why more]
                (when (and (:arg (:root place)) (not (written? place)))
                  (emit! env :miss place (merge {:why why} more))))
        other (fn [t] {:root {:on t} :path []})
        ;; the same map on every branch keeps only what every branch wrote
        join (fn [places]
               (let [ps (remove nil? places)]
                 (when (and (seq ps) (apply = (map (juxt :root :path) ps)))
                   (assoc (first ps) :written (reduce (fn [a b] (set (filter (set b) a))) (map #(set (:written %)) ps))))))]
    (letfn
     [(core-head [env h]
        ;; the clojure.core name h refers to, or nil
        (when-not (and (nil? (namespace h)) (contains? (:locals env) h))
          (let [t (resolve-fn h)]
            (cond (nil? t) (when (contains? #{nil "clojure.core" "cljs.core"} (namespace h)) (name h))
                  (#{"clojure.core" "cljs.core"} (namespace t)) (name t)
                  ;; core.async's go-loop binds like loop
                  (= "go-loop" (name t)) "go-loop"
                  :else nil))))

      (place-of [env x] (or (ev env x) (other (text x))))

      ;; ---- binding forms
      (bind [env pat place]
        (cond
          (symbol? pat) (assoc-in env [:locals pat] (or place (other (str pat))))
          (map? pat)
          (let [place (or place (other (if-let [a (:as pat)] (str a) "{…}")))
                defaults (set (map #(symbol (name %)) (filter #(or (symbol? %) (keyword? %)) (keys (:or pat)))))
                env (if (symbol? (:as pat)) (assoc-in env [:locals (:as pat)] place) env)]
            (doseq [d (vals (when (map? (:or pat)) (:or pat)))] (ev env d))
            (reduce
             (fn [env [k v]]
               (cond
                 (#{:as :or} k) env
                 (and (keyword? k) (#{"keys" "syms" "strs"} (name k)) (vector? v))
                 (let [knsp (namespace (fix-key k))]
                   (reduce (fn [env e]
                             (if-not (or (symbol? e) (keyword? e))
                               env
                               (let [e (fix-key e)
                                     nsp (or (namespace e) knsp)
                                     local (symbol (name e))
                                     kk (case (name k)
                                          "keys" (keyword nsp (name e))
                                          "syms" (symbol nsp (name e))
                                          "strs" (name e))]
                                 (assoc-in env [:locals local] (read! env place kk (contains? defaults local))))))
                           env v))
                 (or (symbol? k) (map? k) (vector? k))
                 (if (key? v)
                   (bind env k (read! env place (->key v) (contains? defaults k)))
                   (do (ev env v) (miss! env place :computed-key nil) (bind env k nil)))
                 :else env))
             env pat))
          (vector? pat)
          (loop [env env [p & more] pat]
            (cond (nil? p) (if (seq more) (recur env more) env)
                  (= :as p) (recur (bind env (first more) place) (rest more))
                  (= '& p) (recur env more)
                  :else (recur (bind env p nil) more)))
          :else env))

      (ev-body [env forms]
        (doseq [f (butlast forms)] (ev env f))
        (when (seq forms) (ev env (last forms))))

      ;; a function defined here: its arguments are the places we report on
      (ev-root-fn [env x tail]
        (doseq [[params body loc] (arities tail)]
          (let [[r c :as p] (or loc (pos-of x) (:pos env))
                ;; one column in, so the owner is this definition and not its def macro
                env (cond-> env p (assoc :pos [r (inc c)] :row r))
                [env] (reduce (fn [[env i] p]
                                (if (= '& p)
                                  [env i]
                                  (let [nm (cond (symbol? p) (str p)
                                                 (map? p) (some-> (:as p) str)
                                                 (vector? p) (some-> (second (drop-while #(not= :as %) p)) str))]
                                    [(bind env p {:root (cond-> {:arg i} nm (assoc :on nm)) :path []}) (inc i)])))
                              [env 0] params)]
            (ev-body env body)))
        nil)

      (ev-fn [env tail]
        (doseq [[params body] (arities tail)]
          (ev-body (reduce #(if (= '& %2) %1 (bind %1 %2 nil)) env params) body))
        nil)

      (ev-let [env nm x]
        (let [seqs? (contains? seq-binding nm)
              env' (reduce (fn [env [pat init]]
                             (cond
                               (and seqs? (= :let pat) (vector? init))
                               (reduce (fn [env [p i]] (bind env p (ev env i))) env (partition 2 init))
                               (keyword? pat) (do (ev env init) env)
                               :else (let [pl (ev env init)] (bind env pat (when-not seqs? pl)))))
                           env (partition 2 (second x)))]
          (if (#{"if-let" "if-some"} nm)
            (join [(ev env' (nth x 2 nil)) (ev env (nth x 3 nil))])
            (ev-body env' (drop 2 x)))))

      ;; ---- threading macros: put the evaluated value into each step
      (step [form v last?]
        (cond
          (and (seq? form) (not (fn-literal? form)))
          (with-meta (apply list (if last? (concat form [v]) (list* (first form) v (rest form)))) (meta form))
          :else (list form v)))
      (ev-thread [env nm x]
        (let [last? (contains? #{"->>" "some->>" "cond->>"} nm)
              start (place-of env (second x))]
          (if (#{"cond->" "cond->>"} nm)
            (reduce (fn [pl [t f]] (ev env t) (join-or pl (ev env (step f (Val. pl) last?)))) start (partition 2 (drop 2 x)))
            (reduce (fn [pl f] (ev env (step f (Val. pl) last?))) start (drop 2 x)))))
      (join-or [a b] (if (and a b) (join [a b]) nil))

      ;; ---- calls
      (call-with [env f v args]
        ;; (update m k f a …) calls (f v a …)
        (if (fn-literal? f)
          (let [[params body] (first (arities (rest f)))
                env (if (seq params) (bind (reduce #(if (= '& %2) %1 (bind %1 %2 nil)) env params) (first params) (.-place ^Val v)) env)]
            (run! #(ev env %) args)
            (ev-body env body))
          (ev env (list* f v args))))

      (ev-core [env nm x]
        (let [args (rest x) [a b c] args n (count args)]
          (cond
            (skipped nm) nil
            (#{"defn" "defn-"} nm) (ev-root-fn env x (drop 1 args))
            (= "defmethod" nm) (ev-root-fn env x (drop 2 args))
            (and (#{"def" "defonce"} nm) (fn-literal? (last args))) (ev-root-fn env (last args) (rest (last args)))
            (#{"def" "defonce"} nm) (do (when (> n 1) (ev env (last args))) nil)
            (#{"fn" "fn*" "bound-fn"} nm) (ev-fn env args)
            (= "letfn" nm) (let [env (reduce #(bind %1 %2 nil) env (keep #(when (seq? %) (first %)) a))]
                             (doseq [f a :when (seq? f)] (ev-fn env (rest f)))
                             (ev-body env (rest args)))
            (or (typed nm) (extending nm))
            (let [env (if (and (typed nm) (vector? b)) (reduce #(bind %1 %2 nil) env b) env)]
              (doseq [m (rest args) :when (and (seq? m) (symbol? (first m)))]
                ;; reify and proxy sit inside a function: their methods are closures
                (if (#{"reify" "proxy"} nm) (ev-fn env (rest m)) (ev-root-fn env m (rest m))))
              nil)
            (and (or (let-like nm) (seq-binding nm)) (vector? a)) (ev-let env nm x)
            (= "binding" nm) (do (when (vector? a) (doseq [[_ i] (partition 2 a)] (ev env i))) (ev-body env (rest args)))
            (#{"->" "->>" "some->" "some->>" "cond->" "cond->>"} nm) (ev-thread env nm x)
            (= "as->" nm) (let [[init s & forms] args]
                            (reduce (fn [pl f] (ev (bind env s pl) f)) (ev env init) forms))
            (= "doto" nm) (let [pl (ev env a)] (doseq [f (rest args)] (ev env (step f (Val. pl) false))) pl)
            (body-like nm) (ev-body env args)
            (= "finally" nm) (do (ev-body env args) nil)
            (= "catch" nm) (do (ev-body (if (symbol? b) (bind env b nil) env) (drop 2 args)) nil)
            (#{"if" "if-not"} nm) (do (ev env a) (join [(ev env b) (ev env c)]))
            (= "or" nm) (join (mapv #(ev env %) args))
            (= "cond" nm) (join (vec (map-indexed (fn [i f] (let [p (ev env f)] (when (odd? i) p))) args)))
            (= "case" nm) (do (ev env a)
                              (join (mapv #(ev env %) (map last (partition-all 2 (rest args))))))
            (= "deref" nm) (ev env a)

            ;; a key of a map, or a member of a set: the source doesn't say which
            (and (= "contains?" nm) (= n 2) (key? b))
            (do (miss! env (sub (place-of env a) (->key b)) :contains? nil) nil)

            (and (#{"get" "contains?" "find"} nm) (>= n 2))
            (let [pl (place-of env a)]
              (when (> n 2) (ev env c))
              (cond (key? b) (let [p (read! env pl (->key b) (> n 2))]
                               (when (= "get" nm) p))
                    (number? b) nil
                    :else (do (ev env b) (miss! env pl :computed-key nil) nil)))

            (and (= "get-in" nm) (>= n 2))
            (let [pl (place-of env a) ks (when (vector? b) (take-while key? b))]
              (when (> n 2) (ev env c))
              (let [deep (read-path env pl (map ->key ks) (> n 2))]
                (if (and (vector? b) (= (count ks) (count b)))
                  deep
                  (do (ev env b) (miss! env pl :computed-key nil) nil))))

            (and (#{"assoc" "assoc!"} nm) (>= n 3))
            (reduce (fn [pl [k v]]
                      (ev env v)
                      (if (key? k)
                        (add! env pl [(->key k)])
                        (do (ev env k) (when-not (number? k) (miss! env pl :computed-key nil)) pl)))
                    (place-of env a) (partition 2 (rest args)))

            (and (= "assoc-in" nm) (= n 3))
            (let [pl (place-of env a)]
              (ev env c)
              (if (and (vector? b) (seq b) (every? key? b))
                (add! env pl (mapv ->key b))
                (do (ev env b) (miss! env pl :computed-key nil) pl)))

            (and (#{"update" "update-in"} nm) (>= n 3))
            (let [pl (place-of env a) in? (= "update-in" nm)
                  ks (cond in? (when (and (vector? b) (seq b) (every? key? b)) (mapv ->key b))
                           (key? b) [(->key b)])]
              (if ks
                (let [inner (read-path env pl ks false)]
                  (call-with env c (Val. inner) (drop 3 args))
                  (add! env pl ks))
                (do (ev env b) (run! #(ev env %) (drop 2 args))
                    (when-not (number? b) (miss! env pl :computed-key nil))
                    pl)))

            (and (#{"swap!" "vswap!" "swap-vals!" "alter"} nm) (>= n 2))
            (do (call-with env b (Val. (place-of env a)) (drop 2 args)) nil)

            :else
            (let [ps (mapv #(ev env %) args)]
              (when (whole-map nm)
                (doseq [p (if (= "select-keys" nm) (take 1 ps) ps) :when p] (miss! env p (keyword nm) nil)))
              (when (returns-map nm) (first ps))))))

      (read-path [env pl ks default?]
        ;; one read of the whole path, not one per level
        (if (empty? ks)
          pl
          (read! env (update pl :path into (butlast ks)) (last ks) default?)))

      (ev-seq [env x]
        (let [env (if-let [p (pos-of x)] (assoc env :pos p :row (first p)) env)
              h (first x) args (rest x)]
          (cond
            (keyword? h) (if (<= 1 (count args) 2)
                           (let [pl (place-of env (first args))]
                             (when (second args) (ev env (second args)))
                             (read! env pl (->key h) (= 2 (count args))))
                           (do (run! #(ev env %) args) nil))
            (symbol? h)
            (if-let [nm (core-head env h)]
              (ev-core env nm x)
              (let [target (when-not (or (contains? (:locals env) h) (str/starts-with? (name h) "."))
                             (or (resolve-fn h) h))]
                (doseq [[i a] (map-indexed vector args) :let [p (ev env a)] :when (and p target)]
                  (miss! env p :passed-on {:to target :to-arg i}))
                nil))
            (fn-literal? h) (do (call-with env h (Val. (ev env (first args))) (rest args)) nil)
            :else (do (run! #(ev env %) x) nil))))

      (ev [env x]
        (cond
          (instance? Val x) (.-place ^Val x)
          (symbol? x) (get-in env [:locals x])
          (seq? x) (when (seq x) (ev-seq env x))
          (map? x) (do (doseq [[k v] x] (ev env k) (ev env v)) nil)
          (or (vector? x) (set? x)) (do (run! #(ev env %) x) nil)
          :else nil))]
      (ev {:locals {}} form)
      (vec (distinct @facts)))))
