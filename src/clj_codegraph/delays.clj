(ns clj-codegraph.delays
  "Forcing a delay (D1, 2026-12-20): `@d` on a delay has the effects of the delay's
  body, once, at the first force; it is not a state read. This namespace finds, in a
  file's edamame forms:
    - delay defs: (def name (delay …)) / defonce, whose body runs at first force,
      not at namespace load;
    - force sites: (deref x) / @x where x is known to be a delay:
        a delay def of this file, by name;
        a local bound to (delay …) in an enclosing let-like form;
        (k m) or (get m k) where keyword k holds a (delay …) in some map literal of
        this file and never holds something that may be mutable state there: an
        atom/ref/agent/volatile/promise/future constructor, or a name bound to one
        (e.g. {:index (delay …)} then @(:index src); an unrelated (assoc m :index i)
        doesn't disqualify :index). A heuristic: a keyword holding a delay in one map
        and a state cell passed in from elsewhere in another would lose its state read.
  The body's effects stay where the delay is created: on the delay def's var, or on
  the function that builds it.")

(defn- head-name [x] (when (and (seq? x) (symbol? (first x))) (name (first x))))

(defn delay-form? [x] (= "delay" (head-name x)))

(defn- def-init
  "The init of (def name init) or (def name \"doc\" init), else nil."
  [x]
  (when (#{"def" "defonce"} (head-name x))
    (let [[_ nm & more] x]
      (when (symbol? nm) [nm (last more)]))))

(defn delay-def-names
  "Names defined in forms as (def name (delay …))."
  [forms]
  (set (for [f forms :let [[nm init] (def-init f)] :when (delay-form? init)] nm)))

(defn- children [x]
  (cond
    (reader-conditional? x) (take-nth 2 (rest (:form x)))
    (map? x) (concat (keys x) (vals x))
    (coll? x) (seq x)
    :else nil))

(def ^:private state-ctors
  #{"atom" "ref" "agent" "volatile!" "promise" "future" "future-call" "delay-call"})

(defn- state-form? [x] (contains? state-ctors (head-name x)))

(defn- state-names
  "Names bound anywhere in forms (def or let-like) to a state constructor."
  [forms]
  (let [acc (volatile! #{})]
    (letfn [(walk [x]
              (when-let [[nm init] (def-init x)] (when (state-form? init) (vswap! acc conj nm)))
              (when (and (#{"let" "let*" "loop" "binding" "when-let" "if-let"} (head-name x)) (vector? (second x)))
                (doseq [[b init] (partition 2 (second x))] (when (and (symbol? b) (state-form? init)) (vswap! acc conj b))))
              (run! walk (children x)))]
      (run! walk forms))
    @acc))

(defn delay-keys
  "Keywords that hold a (delay …) in some map literal of forms and never a possible state cell."
  [forms]
  (let [vals-of (volatile! {})
        note! (fn [k v] (when (keyword? k) (vswap! vals-of update k (fnil conj []) v)))
        snames (state-names forms)
        state? (fn [v] (or (state-form? v) (and (symbol? v) (contains? snames v))))]
    (letfn [(walk [x]
              (when (map? x) (doseq [[k v] x] (note! k v)))
              (when (#{"assoc" "assoc!" "assoc-in"} (head-name x))
                (doseq [[k v] (partition 2 (drop 2 x))] (note! k v)))
              (run! walk (children x)))]
      (run! walk forms))
    (set (for [[k vs] @vals-of :when (and (some delay-form? vs) (not-any? state? vs))] k))))

(def ^:private let-like #{"let" "let*" "loop" "when-let" "if-let" "when-some" "if-some" "binding"})
(def ^:private fn-like #{"fn" "fn*" "defn" "defn-" "defmethod" "bound-fn"})

(defn- binding-syms
  "Every symbol in a binding form, destructuring included (keys of maps aside from :keys etc.)."
  [b]
  (filter symbol? (tree-seq coll? #(if (map? %) (concat (keys %) (vals %)) (seq %)) b)))

(defn- param-vectors
  "Parameter vectors of a fn-like form: (fn [a] …), (defn f [a] …), (defn f ([a] …) ([a b] …))."
  [x]
  (concat (filter vector? (rest x))
          (keep #(when (and (seq? %) (vector? (first %))) (first %)) (rest x))))

(defn force-positions
  "[row col] of each (deref x) or (force x) in form whose x is known to be a delay."
  [form delay-vars dkeys]
  (let [hits (volatile! #{})]
    (letfn [(delay-expr? [x locals]
              (cond
                (symbol? x) (or (contains? locals x)
                                (and (not (contains? locals [:shadow x])) (contains? delay-vars (symbol (name x)))))
                (and (seq? x) (keyword? (first x))) (contains? dkeys (first x))
                (= "get" (head-name x)) (contains? dkeys (nth x 2 nil))
                :else (delay-form? x)))
            (walk [x locals]
              (cond
                (and (let-like (head-name x)) (vector? (second x)))
                (let [shadow (fn [ls syms] (reduce #(-> %1 (disj %2) (conj [:shadow %2])) ls syms))
                      locals (reduce (fn [ls [b init]]
                                       (walk init ls)
                                       (if (and (symbol? b) (delay-form? init))
                                         (conj ls b)
                                         (shadow ls (binding-syms b))))
                                     locals (partition 2 (second x)))]
                  (run! #(walk % locals) (drop 2 x)))

                (fn-like (head-name x))
                (let [locals (reduce #(-> %1 (disj %2) (conj [:shadow %2]))
                                     locals (mapcat binding-syms (param-vectors x)))]
                  (run! #(walk % locals) (children x)))

                :else
                (do (when (and (#{"deref" "force"} (head-name x)) (delay-expr? (second x) locals))
                      (let [{:keys [row col]} (meta x)] (when row (vswap! hits conj [row col]))))
                    (run! #(walk % locals) (children x)))))]
      (walk form #{}))
    @hits))
