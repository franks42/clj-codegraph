(ns effects
  "S0.3: effect propagation prototype (throwaway).
  clj-kondo analysis + edamame top-level forms → local effects per var →
  SCC + fixpoint propagation → effect sets with one witness each."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [edamame.core :as e]
            [inventory :as inv]))

;;; ---------------------------------------------------------------- inputs

(def seed (edn/read-string (slurp "effects-seed.edn")))

(def ed-opts {:all true :read-cond :allow :features #{:clj}
              :auto-resolve (fn [x] (if (= :current x) 'cur x))
              :readers (fn [_tag] identity) :location? seq? :end-location true})

(defn analyze [repo paths]
  (let [cfg (str repo "/.clj-kondo")
        a (:analysis (:result (inv/run-kondo repo paths (cond-> {} (fs/directory? cfg) (assoc :config-dir cfg)))))
        clj? #(not= :cljs (:lang %))]
    (-> a
        (update :var-definitions #(filter clj? %))
        (update :var-usages #(filter clj? %))
        (update :locals #(filter clj? %))
        (update :local-usages #(filter clj? %))
        (update :protocol-impls #(filter clj? %))
        (update :java-class-usages #(filter clj? %)))))

(defn parse-file [f]
  (try (vec (e/parse-string-all (slurp f) ed-opts))
       (catch Exception ex (println "edamame failed" f (ex-message ex)) [])))

;;; ---------------------------------------------------------------- positions

(defn pos<= [[r1 c1] [r2 c2]] (or (< r1 r2) (and (= r1 r2) (<= c1 c2))))
(defn contains-pos? [{:keys [row col end-row end-col]} p]
  (and row end-row (pos<= [row col] p) (pos<= p [end-row end-col])))
(defn span-size [{:keys [row col end-row end-col]}] (+ (* 1000 (- end-row row)) (- end-col col)))

(defn fqn [ns nm] (symbol (str ns) (str nm)))

(defn script-ns [file] (symbol (str "script." (fs/strip-ext (fs/file-name file)))))

(defn vfqn
  "FQN for a var seen in file: ns-less scripts get their own pseudo-ns instead of a shared `user`."
  [file->ns file ns nm]
  (fqn (if (and (= 'user ns) (not (get file->ns file))) (script-ns file) ns) nm))

;;; ---------------------------------------------------------------- the model

(defn build-model [repo paths]
  (let [a (analyze repo paths)
        file->ns (into {} (map (juxt :filename :name) (:namespace-definitions a)))
        vdefs (:var-definitions a)
        dfqn #(vfqn file->ns (:filename %) (:ns %) (:name %))
        macro? (set (for [d vdefs :when (or (:macro d) (= 'clojure.core/defmacro (:defined-by d)))] (dfqn d)))
        project-vars (set (map dfqn vdefs))
        ;; `def`/`defonce` whose value isn't a fn: its init runs once at load time
        value-def? (set (for [d vdefs :when (and (#{'clojure.core/def 'clojure.core/defonce} (:defined-by d))
                                                 (not (:fixed-arities d)) (not (:varargs-min-arity d)))]
                          (dfqn d)))
        defs-by-file (group-by :filename vdefs)
        impls-by-file (group-by :filename (:protocol-impls a))
        files (distinct (concat (map :filename vdefs) (keys file->ns)))
        forms-by-file (into {} (for [f files] [f (parse-file f)]))
        ;; defmethod usages give the multimethod FQN for a defmethod form
        defmethods-by-file (group-by :filename (filter :defmethod (:var-usages a)))]
    {:a a :file->ns file->ns :project-vars project-vars :macro? macro? :value-def? value-def?
     :defs-by-file defs-by-file :impls-by-file impls-by-file
     :forms-by-file forms-by-file :defmethods-by-file defmethods-by-file
     :test-ns? (set (filter #(str/ends-with? (str %) "-test") (vals file->ns)))}))

(defn top-form-at [m file p]
  (first (filter #(contains-pos? (meta %) p) (get-in m [:forms-by-file file]))))

(defn attribute
  "Which node owns position p in file? Returns [:var fqn] | [:load ns] | [:comment] | nil."
  [m file p]
  (let [ns (get-in m [:file->ns file] (script-ns file))
        impl (->> (get-in m [:impls-by-file file]) (filter #(contains-pos? % p)) (sort-by span-size) first)
        vdef (->> (get-in m [:defs-by-file file]) (filter #(contains-pos? % p)) (sort-by span-size) first)
        top (top-form-at m file p)
        head (when (seq? top) (first top))]
    (cond
      impl [:var (fqn (:protocol-ns impl) (:method-name impl))]
      (and vdef (not (#{'defrecord 'deftype} (symbol (name (:defined-by vdef)))))) [:var (vfqn (:file->ns m) file (:ns vdef) (:name vdef))]
      (= 'comment head) [:comment]
      (= 'defmethod head)
      (let [dm (first (filter #(contains-pos? (meta top) [(:row %) (:col %)]) (get-in m [:defmethods-by-file file])))]
        (if dm [:var (vfqn (:file->ns m) file (:to dm) (:name dm))] [:load ns]))
      top [:load ns]
      :else nil)))

;;; ---------------------------------------------------------------- local effects

(defn seed-effects
  "Effects of calling external var t, or nil if pure; :unknown/external if unknown."
  [t]
  (let [ns (symbol (namespace t))]
    (cond
      (contains? (:vars seed) t) (get-in seed [:vars t])
      (contains? (:pure-vars seed) t) nil
      (contains? (:namespaces seed) ns) (get-in seed [:namespaces ns])
      (contains? (:pure-namespaces seed) ns) nil
      :else #{:unknown/external})))

(defn add-effect [acc node eff witness]
  (update-in acc [node :local eff] #(or % witness)))

(defn add-edge [acc node target kind]
  (update-in acc [node :edges target] #(or % kind)))

(defn usage-locals
  "Local effects and edges from var-usages."
  [m acc]
  (reduce
   (fn [acc u]
     (let [p [(or (:row u) (:name-row u) 0) (or (:col u) (:name-col u) 0)]
           node (if (:from-var u)
                  [:var (vfqn (:file->ns m) (:filename u) (:from u) (:from-var u))]
                  (attribute m (:filename u) p))
           to (:to u)]
       (cond
         (or (nil? node) (= [:comment] node) (:defmethod u)) acc
         (= :clj-kondo/unknown-namespace to)
         (if (:arity u) (add-effect acc node :unknown/external {:prim (symbol "?" (str (:name u)))}) acc)
         (not (symbol? to)) acc
         :else
         (let [t (vfqn (:file->ns m) (:filename u) to (:name u))]
           (cond
             ((:macro? m) t) acc
             ((:project-vars m) t) (add-edge acc node t (if (:arity u) :call :ref))
             :else (reduce #(add-effect %1 node %2 {:prim t}) acc (seed-effects t)))))))
   acc (:var-usages (:a m))))

(defn interop-locals [m acc]
  (let [acc (reduce
             (fn [acc u]
               (let [node (when (:row u) (attribute m (:filename u) [(:row u) (:col u)]))
                     t (symbol (str (:class u)) (str (:method-name u)))]
                 (cond
                   (or (nil? node) (= [:comment] node) (not (:call u)) (nil? (:method-name u))) acc
                   (contains? (:static seed) t) (reduce #(add-effect %1 node %2 {:prim t}) acc (get-in seed [:static t]))
                   (contains? (:pure-classes seed) (symbol (str (:class u)))) acc
                   :else (add-effect acc node :unknown/java {:prim t}))))
             acc (:java-class-usages (:a m)))]
    (reduce
     (fn [acc u]
       (let [node (attribute m (:filename u) [(:name-row u) (:name-col u)])
             meth (symbol (str (:method-name u)))
             t (symbol "." (str meth))]
         (cond
           (or (nil? node) (= [:comment] node)) acc
           (contains? (:method-effects seed) meth) (reduce #(add-effect %1 node %2 {:prim t}) acc (get-in seed [:method-effects meth]))
           (contains? (:pure-methods seed) meth) acc
           :else (add-effect acc node :unknown/java {:prim t}))))
     acc (:instance-invocations (:a m)))))

;;; :unknown/param (design §7.3)

(defn fn-form? [x] (and (seq? x) (#{'fn 'fn*} (first x))))

(defn fn-bound-locals
  "Names bound to inline fns in let/letfn within a form (approximate, by name)."
  [form]
  (let [acc (atom #{})]
    (letfn [(walk [x]
              (cond
                (seq? x)
                (do (case (first x)
                      (let loop when-let if-let when-some if-some)
                      (when (vector? (second x))
                        (doseq [[b init] (partition 2 (second x))]
                          (when (and (symbol? b) (fn-form? init)) (swap! acc conj b))))
                      letfn (when (vector? (second x))
                              (doseq [f (second x)] (when (seq? f) (swap! acc conj (first f)))))
                      nil)
                    (run! walk x))
                (coll? x) (run! walk x)))]
      (walk form))
    @acc))

(def threading '#{-> ->> some-> some->> cond-> cond->> doto})

(defn param-locals
  "Rules 1/6 (call position from clj-kondo spans) plus 2, 3a and 7 from an edamame walk."
  [m acc]
  (let [a (:a m)
        ;; rule 1/6: local in call position (span covers the call form)
        locals-by-file (group-by :filename (:locals a))
        call-pos (filter #(and (:name-col %) (not= (:col %) (:name-col %))) (:local-usages a))
        usage-at (into {} (for [u (:var-usages a) :when (and (:row u) (symbol? (:to u)))]
                            [[(:filename u) (:row u) (:col u)] (fqn (:to u) (:name u))]))
        acc (reduce
             (fn [acc u]
               (let [node (attribute m (:filename u) [(:row u) (:col u)])
                     top (top-form-at m (:filename u) [(:row u) (:col u)])]
                 (if (or (nil? node) (= [:comment] node) (contains? (fn-bound-locals top) (:name u)))
                   acc
                   (add-effect acc node :unknown/param {:prim (symbol "local" (str (:name u))) :rule 1}))))
             acc call-pos)]
    ;; rules 2, 3a, 7: walk each top-level form
    (reduce
     (fn [acc [file forms]]
       (let [local-names (set (map :name (get locals-by-file file)))]
         (reduce
          (fn [acc top]
            (let [fn-locals (fn-bound-locals top)
                  param? #(and (symbol? %) (local-names %) (not (fn-locals %)))
                  hits (atom [])]
              (letfn [(walk [x]
                        (cond
                          (seq? x)
                          (let [{:keys [row col]} (meta x)
                                head (first x)
                                t (when row (usage-at [file row col]))]
                            ;; rule 2: threading step that is a bare local
                            (when (and (symbol? head) (threading (symbol (name head))))
                              (doseq [step (if ('#{cond-> cond->>} (symbol (name head)))
                                             (take-nth 2 (drop 3 x)) ; (cond-> init test form …): forms only
                                             (drop 2 x))
                                      :when (param? step)]
                                (swap! hits conj [[row col] step 2])))
                            ;; rule 3a: local in a called-argument position of a core HOF
                            (when-let [idxs (get-in seed [:hofs t])]
                              (let [args (vec (rest x))]
                                (doseq [i (if (= :all idxs) (range (count args)) idxs)
                                        :let [arg (get args i)] :when (param? arg)]
                                  (swap! hits conj [[row col] arg 3]))))
                            ;; rule 7: call head is an expression (not fn/fn*/keyword)
                            (when (and row (seq? head) (not (fn-form? head))
                                       (not (#{'quote 'var} (first head))))
                              (swap! hits conj [[row col] (symbol "expr" (str (first head))) 7]))
                            (run! walk x))
                          (coll? x) (run! walk x)))]
                (when (seq? top) (walk top)))
              (reduce (fn [acc [p sym rule]]
                        (let [node (attribute m file p)]
                          (if (or (nil? node) (= [:comment] node))
                            acc
                            (add-effect acc node :unknown/param {:prim (symbol "local" (str sym)) :rule rule}))))
                      acc @hits)))
          acc forms)))
     acc (:forms-by-file m))))

;;; ---------------------------------------------------------------- propagation

(defn tarjan
  "SCCs of graph {node #{succ}}; returned in reverse topological order (callees first)."
  [nodes succ]
  (let [index (atom 0) idx (atom {}) low (atom {}) stack (atom []) on (atom #{}) out (atom [])]
    (letfn [(strong [v]
              (swap! idx assoc v @index) (swap! low assoc v @index) (swap! index inc)
              (swap! stack conj v) (swap! on conj v)
              (doseq [w (succ v)]
                (cond
                  (not (contains? @idx w)) (do (strong w) (swap! low assoc v (min (@low v) (@low w))))
                  (@on w) (swap! low assoc v (min (@low v) (@idx w)))))
              (when (= (@low v) (@idx v))
                (loop [scc []]
                  (let [w (peek @stack)]
                    (swap! stack pop) (swap! on disj w)
                    (if (= w v) (swap! out conj (conj scc w)) (recur (conj scc w)))))))]
      (doseq [v nodes :when (not (contains? @idx v))] (strong v)))
    @out))

(defn propagate [nodes]
  (let [succ (fn [n] (keep #(when (contains? nodes [:var %]) [:var %]) (keys (get-in nodes [n :edges]))))
        sccs (tarjan (keys nodes) succ)]
    (reduce
     (fn [res scc]
       (let [members (set scc)
             ;; effects with witnesses: local first, then from callees outside the SCC, then within
             eff (reduce
                  (fn [acc n]
                    (let [acc (merge-with (fn [old _] old) acc (get-in nodes [n :local]))]
                      (reduce (fn [acc callee]
                                (if (members callee)
                                  acc
                                  (merge-with (fn [old _] old) acc
                                              (into {} (for [[k _] (get-in res [callee :effects])] [k {:via (second callee)}])))))
                              acc (succ n))))
                  {} scc)]
         (reduce (fn [res n]
                   ;; per member: keep its own witnesses where it has them
                   (assoc res n {:effects (merge (into {} (for [[k w] eff] [k (if (= 1 (count scc)) w (or (get-in nodes [n :local k]) w))]))
                                                 (get-in nodes [n :local]))
                                 :scc-size (count scc)}))
                 res scc)))
     {} sccs)))

(defn why-chain [res node eff]
  (loop [n node chain [] seen #{}]
    (let [w (get-in res [n :effects eff])]
      (cond
        (nil? w) (conj chain '?)
        (seen n) (conj chain '…cycle)
        (:prim w) (conj chain (second n) (:prim w))
        (:via w) (recur [:var (:via w)] (conj chain (second n)) (conj seen n))
        :else (conj chain (second n) w)))))

;;; Value defs: their init runs at load time, so its effects belong to the ns load node.

(defn redirect-value-defs [m acc]
  (reduce (fn [acc v]
            (let [node [:var v]
                  {:keys [local edges]} (get acc node)
                  ld [:load (symbol (namespace v))]]
              (-> acc
                  (update-in [ld :local] #(merge local %))
                  (update-in [ld :edges] #(merge edges %))
                  (assoc node {:local {} :edges {}}))))
          acc (filter (:value-def? m) (:project-vars m))))

;;; ---------------------------------------------------------------- views + report

(def unknown? #(= "unknown" (namespace %)))

(defn view [effs]
  (let [ks (set (keys effs))
        known (remove unknown? ks)]
    (cond
      (empty? ks) :pure
      (and (seq known) (every? #{:io/log :io/console} known) (empty? (filter unknown? ks))) :pure-modulo-logging
      (seq known) :impure
      :else :unknown)))

(defn run [repo paths]
  (let [m (build-model repo paths)
        acc0 (into {} (for [v (:project-vars m) :when (not ((:macro? m) v))] [[:var v] {:local {} :edges {}}]))
        acc (->> acc0 (usage-locals m) (interop-locals m) (param-locals m) (redirect-value-defs m))
        ;; drop edges/effects for nodes that aren't project vars (e.g. impls of external protocols)
        res (propagate acc)]
    {:m m :nodes acc :res res}))

(defn -main [repo & paths]
  (let [{:keys [m nodes res]} (run repo paths)
        vars (filter #(and (= :var (first %)) ((:project-vars m) (second %))) (keys res))
        prod (remove #((:test-ns? m) (symbol (namespace (second %)))) vars)
        views (frequencies (map #(view (get-in res [% :effects])) prod))
        eff-counts (frequencies (mapcat #(keys (get-in res [% :effects])) prod))
        local-param (count (filter #(get-in nodes [% :local :unknown/param]) prod))
        any-param (count (filter #(get-in res [% :effects :unknown/param]) prod))
        only-param-unknown (count (filter #(let [ks (keys (get-in res [% :effects]))]
                                             (and (some #{:unknown/param} ks)
                                                  (= :unknown (view (get-in res [% :effects])))
                                                  (= #{:unknown/param} (set (filter unknown? ks)))))
                                          prod))
        loads (filter #(= :load (first %)) (keys res))]
    (println "== nodes:" (count vars) "vars," (count prod) "outside test namespaces;" (count loads) "ns load nodes")
    (println "views (non-test vars):" (into (sorted-map) views))
    (println "effects (non-test vars):" (into (sorted-map) eff-counts))
    (println ":unknown/param — local:" local-param "| any (incl. inherited):" any-param
             "| vars whose only unknown is :unknown/param:" only-param-unknown)
    (println "largest SCC:" (apply max (map #(get-in res [% :scc-size]) vars)))
    (println "top :unknown/external witnesses:"
             (->> prod (keep #(get-in nodes [% :local :unknown/external :prim])) frequencies (sort-by (comp - val)) (take 12)))
    (println "top :unknown/java witnesses:"
             (->> prod (keep #(get-in nodes [% :local :unknown/java :prim])) frequencies (sort-by (comp - val)) (take 12)))
    (println ":unknown/param rules (local witnesses):"
             (->> prod (keep #(get-in nodes [% :local :unknown/param :rule])) frequencies))
    (println "load-time effects by ns:")
    (doseq [l (sort-by str loads) :let [effs (keys (get-in res [l :effects]))] :when (seq effs)]
      (println "  " (second l) (vec (sort effs))))
    (spit "/private/tmp/claude-501/s/283566966466/scratchpad/s03-result.edn"
          (pr-str (into (sorted-map) (for [v vars] [(second v) (into (sorted-map) (for [[k _] (get-in res [v :effects])] [k (why-chain res v k)]))]))))))
