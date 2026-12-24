(ns clj-codegraph.effects
  "Effect (purity) analysis for one snapshot (design §7). Derived data: computed
  on demand from the stored facts and cached by the caller per snapshot version.

  Nodes are [:var fqn lang] and [:load ns lang] (load-time code of a namespace).
  A multi-arity var also gets [:arity fqn lang k] per arity (k = param count or
  :varargs, design O12): usages inside an arity body belong to that arity, a call
  reaches the arity matching its argument count, and the [:var …] node is the
  union of its arities (what references, views and labels use).
  Each node gets local effects with a witness, then SCC + fixpoint propagation
  over :call and :ref edges gives the transitive effects, again with a witness
  per effect: {:prim sym} (a primitive), {:via fqn :node n} (a callee), or
  {:declared src}."
  (:require [clj-codegraph.coretable :as core]
            [clj-codegraph.git :as git]
            [clj-codegraph.sigs :as sigs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [datalevin.core :as d]))

(def seed (delay (edn/read-string (slurp (io/resource "effects-seed.edn")))))

;;; ---------------------------------------------------------------- seed lookups

(defn- core-name
  "cljs.core vars are looked up under clojure.core, except the names only cljs.core has."
  [t]
  (if (and (= "cljs.core" (namespace t)) (not (core/cljs-only? (symbol (name t)))))
    (symbol "clojure.core" (name t))
    t))

(defn seed-effects
  "Effects of calling external var t with n args (n < 0: used as a value): a set (empty =
  pure), #{:unknown/external}, or for an unlisted clojure.core name #{:unknown/core}.
  clojure.core names come from the reviewed table (clj-codegraph.coretable); defining?
  says a defining macro sits inside a function, where it defines at run time."
  ([t] (seed-effects t -1 false))
  ([t n defining?]
   (let [s @seed
         t (core-name t)
         ns (some-> (namespace t) symbol)]
     (cond
       (= "?" (namespace t)) #{:unknown/external}
       ('#{clojure.core cljs.core} ns) (core/effects-of (symbol (name t)) n defining? (= 'cljs.core ns))
       (contains? (:vars s) t) (get-in s [:vars t])
       (contains? (:pure-vars s) t) #{}
       (contains? (:namespaces s) ns) (get-in s [:namespaces ns])
       (contains? (:pure-namespaces s) ns) #{}
       :else #{:unknown/external}))))

(defn- reads-state-for-result? [t]
  (let [t (core-name t)]
    (and (= "clojure.core" (namespace t)) (core/result-reads-state? (symbol (name t))))))

(defn interop-effects [{:keys [kind class method]}]
  (let [s @seed]
    (if (= :static kind)
      (let [t (symbol class method)]
        (cond
          (contains? (:static s) t) (get-in s [:static t])
          (contains? (:pure-classes s) (symbol class)) #{}
          :else #{:unknown/java}))
      (let [m (symbol method)]
        (cond
          (contains? (:method-effects s) m) (get-in s [:method-effects m])
          (contains? (:pure-methods s) m) #{}
          :else #{:unknown/java})))))

;;; ---------------------------------------------------------------- overrides (effects.edn)

(defn overrides-version
  "Changes when a worktree's effects.edn does. It isn't an indexed file, so the
  snapshot's own version doesn't say; a commit's effects.edn never changes."
  [db snap-id]
  (let [{:snap/keys [kind repo]} (d/pull db '[:snap/kind {:snap/repo [:repo/path]}] [:snap/id snap-id])]
    (when (and (= :worktree kind) (:repo/path repo))
      (let [f (io/file (:repo/path repo) "effects.edn")] [(.lastModified f) (.length f)]))))

(defn- read-overrides
  "effects.edn of the snapshot's repo, or {}: {fqn {:effects #{…} :hash \"…\"? :context {…}?}}.
  :hash pins the entry to the function's source, :context to its callees' effects (see
  apply-declarations). An entry without :effects pins the var's ^{:effects …} metadata."
  [db snap-id]
  (let [{:snap/keys [kind commit repo]} (d/pull db '[:snap/kind :snap/commit {:snap/repo [:repo/path]}] [:snap/id snap-id])
        root (:repo/path repo)
        text (when root
               (if (= :commit kind)
                 (git/file-at root commit "effects.edn")
                 (let [f (io/file root "effects.edn")] (when (.isFile f) (slurp f)))))]
    (if (str/blank? text) {} (edn/read-string text))))

;;; ---------------------------------------------------------------- facts for one snapshot

(defn- snapshot-facts [db fvs]
  {:vars (d/q '[:find ?f ?lang ?vd ?macro ?decl ?hash ?ns ?fv ?lit ?dyn
                :in $ [?fv ...]
                :where [?v :var/fv ?fv] [?v :var/fqn ?f] [?v :var/lang ?lang] [?v :var/value-def? ?vd]
                [?v :var/macro? ?macro] [?v :var/hash ?hash] [?v :var/ns ?ns]
                [(get-else $ ?v :var/declared-effects "") ?decl]
                [(get-else $ ?v :var/value-literal? false) ?lit]
                [(get-else $ ?v :var/dynamic? false) ?dyn]]
              db fvs)
   :arities (d/q '[:find ?f ?lang ?a
                   :in $ [?fv ...]
                   :where [?v :var/fv ?fv] [?v :var/fqn ?f] [?v :var/lang ?lang] [?v :var/fixed-arities ?a]]
                 db fvs)
   :varargs (d/q '[:find ?f ?lang ?m
                   :in $ [?fv ...]
                   :where [?v :var/fv ?fv] [?v :var/fqn ?f] [?v :var/lang ?lang] [?v :var/varargs-min ?m]]
                 db fvs)
   :usages (d/q '[:find ?u ?ok ?from ?to ?kind ?lang ?fns ?fa ?n ?force ?local ?literal ?gone
                  :in $ [?fv ...]
                  :where [?u :usage/fv ?fv] [?u :usage/owner-kind ?ok] [?u :usage/to ?to] [?u :usage/kind ?kind]
                  [?u :usage/lang ?lang] [(get-else $ ?u :usage/from-fqn :none) ?from]
                  [(get-else $ ?u :usage/from-ns :none) ?fns]
                  [(get-else $ ?u :usage/from-arity -2) ?fa]
                  [(get-else $ ?u :usage/arity -2) ?n]
                  [(get-else $ ?u :usage/delay-force? false) ?force]
                  [(get-else $ ?u :usage/local-only? false) ?local]
                  [(get-else $ ?u :usage/pure-literal? false) ?literal]
                  [(get-else $ ?u :usage/discarded? false) ?gone]]
                db fvs)
   :interops (d/q '[:find ?i ?ok ?from ?kind ?class ?method ?lang ?fv ?fa ?local
                    :in $ [?fv ...]
                    :where [?i :interop/fv ?fv] [?i :interop/owner-kind ?ok] [?i :interop/kind ?kind]
                    [?i :interop/method ?method] [?i :interop/lang ?lang]
                    [(get-else $ ?i :interop/class "") ?class] [(get-else $ ?i :interop/from-fqn :none) ?from]
                    [(get-else $ ?i :interop/from-arity -2) ?fa]
                    [(get-else $ ?i :interop/local-only? false) ?local]]
                  db fvs)
   :params (d/q '[:find ?p ?ok ?from ?name ?rule ?lang ?fv ?fa
                  :in $ [?fv ...]
                  :where [?p :param/fv ?fv] [?p :param/owner-kind ?ok] [?p :param/name ?name]
                  [?p :param/rule ?rule] [?p :param/lang ?lang] [(get-else $ ?p :param/from-fqn :none) ?from]
                  [(get-else $ ?p :param/from-arity -2) ?fa]]
                db fvs)
   :fv-ns (into {} (d/q '[:find ?fv ?ns :in $ [?fv ...] :where [?n :ns/fv ?fv] [?n :ns/name ?ns]] db fvs))})

;;; ---------------------------------------------------------------- local effects

(defn- add-effect [acc node eff witness]
  (update-in acc [node :local eff] #(or % witness)))

(defn- add-edge [acc node target kind]
  (update-in acc [node :edges target] #(or % kind)))

(def ^:private skipped-owners #{:comment :def :ns})

(defn- index-facts
  "Lookups over a snapshot's vars: {:var-info :arity-keys} and the functions :node-of (who
  a usage belongs to) and :target-node (what it calls, nil outside the project)."
  [{:keys [vars arities varargs]}]
  (let [fixed (reduce (fn [m [f lang a]] (update m [f lang] (fnil conj #{}) a)) {} arities)
        vmin (into {} (for [[f lang m] varargs] [[f lang] m]))
        ;; arity keys of multi-arity vars only; single-arity vars keep one node (O12)
        arity-keys (into {} (for [k (distinct (concat (keys fixed) (keys vmin)))
                                  :let [ks (cond-> (vec (sort (get fixed k))) (vmin k) (conj :varargs))]
                                  :when (>= (count ks) 2)]
                              [k ks]))
        var-info (into {} (for [[f lang vd macro decl hash ns _ lit dyn] vars]
                            [[f lang] {:value-def? vd :value-literal? lit :dynamic? dyn :macro? macro :hash hash :ns ns
                                       :declared (when (seq decl) (edn/read-string decl))}]))
        node-of (fn [ok from lang ns fa]
                  (cond
                    (skipped-owners ok) nil
                    (= :load ok) (when (symbol? ns) [:load ns lang])
                    (symbol? from) (let [a (when (>= fa -1) (sigs/decode-arity fa))]
                                     (if (and a (some #{a} (arity-keys [from lang])))
                                       [:arity from lang a]
                                       [:var from lang]))
                    :else nil))
        target-node (fn [t lang n]
                      (let [l (cond (var-info [t lang]) lang (var-info [t :clj]) :clj)
                            ks (when l (arity-keys [t l]))
                            a (when (and ks (>= n 0))
                                (cond (some #{n} ks) n
                                      (and (vmin [t l]) (>= n (vmin [t l]))) :varargs))]
                        (cond (nil? l) nil
                              a [:arity t l a]
                              :else [:var t l])))]
    {:var-info var-info :arity-keys arity-keys :node-of node-of :target-node target-node}))

(defn- usage-effects
  "What one usage of a var does by itself: {:edge node-it-calls :effects {effect by}}, or
  nil for one that doesn't count."
  [{:keys [var-info target-node]} {:keys [owner-kind to kind lang n force? local? literal? discarded?]}]
  (let [tn (target-node to lang (if (= :call kind) n -2))
        vi (when tn (var-info [(second tn) (nth tn 2)]))]
    (cond
      force? nil ; forcing a delay: its body's effects sit where the delay is made (D1)
      ;; a write to, or the making of, an object that never leaves the function (P0-b)
      local? nil
      ;; a call its literal argument makes pure: (format "%02x" b) (P0 follow-up 2)
      literal? nil
      (:macro? vi) nil ; macros expand away
      tn {:edge tn
          :effects (cond-> {}
                     ;; calling a var whose value was computed (not literal data): any function
                     ;; could run, e.g. a backend facade (def f (resolve …)) (S4, 2026-12-20)
                     (and (= :call kind) (:value-def? vi) (not (:value-literal? vi))) (assoc :unknown/dispatch (second tn))
                     ;; any dynamic var is state (Q10, Frank 2026-12-22), the project's own too
                     (:dynamic? vi) (assoc :state/read (second tn)))}
      :else {:effects (into {} (for [e (cond-> (seed-effects to (if (= :call kind) n -1) (contains? #{:var :impl} owner-kind))
                                         ;; what swap! returns depends on the state it changes (P1-b)
                                         (and (not discarded?) (reads-state-for-result? to)) (conj :state/read))]
                                 [e (core-name to)]))})))

(defn local-effects
  "Nodes with :local {effect witness} and :edges {target-node kind}."
  [{:keys [usages interops params fv-ns]} {:keys [var-info arity-keys node-of] :as index} overrides]
  (let [acc (into {} (for [[k] var-info :when (not (:macro? (var-info k)))] [[:var (first k) (second k)] {:local {} :edges {}}]))
        ;; the var node is the union of its arity nodes
        acc (reduce (fn [acc [[f lang] ks]]
                      (if (get acc [:var f lang])
                        (reduce (fn [acc a]
                                  (-> acc
                                      (assoc [:arity f lang a] {:local {} :edges {} :arity-of [:var f lang]})
                                      (add-edge [:var f lang] [:arity f lang a] :arity)))
                                acc ks)
                        acc))
                    acc arity-keys)
        acc (reduce
             (fn [acc [_ ok from to kind lang fns fa n force? local? literal? discarded?]]
               (if-let [node (node-of ok from lang fns fa)]
                 (let [{:keys [edge effects]} (usage-effects index {:owner-kind ok :to to :kind kind :lang lang :n n :force? force?
                                                                    :local? local? :literal? literal? :discarded? discarded?})]
                   (reduce-kv #(add-effect %1 node %2 {:prim %3}) (cond-> acc edge (add-edge node edge kind)) (or effects {})))
                 acc))
             acc usages)
        acc (reduce
             (fn [acc [_ ok from kind class method lang fv fa local?]]
               (if-let [node (and (not local?) (node-of ok from lang (fv-ns fv) fa))]
                 (let [i {:kind kind :class class :method method}
                       prim (if (= :static kind) (symbol class method) (symbol "." method))]
                   (reduce #(add-effect %1 node %2 {:prim prim}) acc (interop-effects i)))
                 acc))
             acc interops)
        acc (reduce
             (fn [acc [_ ok from nm rule lang fv fa]]
               (if-let [node (node-of ok from lang (fv-ns fv) fa)]
                 (add-effect acc node :unknown/param {:prim (symbol "local" (str nm)) :rule rule})
                 acc))
             acc params)
        ;; what sits on a multi-arity var node outside any arity body (protocol impls,
        ;; usages that couldn't be placed in a body) belongs to every arity: callers
        ;; routed to one arity must not miss it, or they'd look purer than they are
        acc (reduce (fn [acc [[f lang] ks]]
                      (if-let [u (get acc [:var f lang])]
                        (let [own-edges (into {} (remove (fn [[_ k]] (= :arity k)) (:edges u)))]
                          (reduce (fn [acc a]
                                    (-> acc
                                        (update-in [[:arity f lang a] :local] #(merge (:local u) %))
                                        (update-in [[:arity f lang a] :edges] #(merge own-edges %))))
                                  acc ks))
                        acc))
                    acc arity-keys)
        ;; value defs: their init runs at load time (design §7.3)
        acc (reduce (fn [acc [[f lang] {:keys [value-def? ns]}]]
                      (if-let [n (and value-def? (get acc [:var f lang]))]
                        (-> acc
                            (update-in [[:load ns lang] :local] #(merge (:local n) %))
                            (update-in [[:load ns lang] :edges] #(merge (:edges n) %))
                            (assoc [:var f lang] {:local {} :edges {}}))
                        acc))
                    acc var-info)
        ;; declared effects replace the var's whole set (metadata, then effects.edn pinned to the hash)
        decl (fn [acc [_ f lang :as node] effs src]
               (let [d {:local (into {} (for [e effs] [e {:declared src}])) :edges {} :declared src}
                     family (cons node (map #(vector :arity f lang %) (arity-keys [f lang])))
                     ;; what the code itself says, kept to check the declaration against
                     raw (or (get-in acc [node :raw])
                             {:local (apply merge (map #(get-in acc [% :local]) (reverse family)))
                              :edges (apply dissoc (apply merge (map #(get-in acc [% :edges]) (reverse family))) family)})]
                 ;; a declaration covers every arity: callers of one arity see it too
                 (reduce (fn [acc a] (assoc acc [:arity f lang a] (assoc d :arity-of node)))
                         (assoc acc node (assoc d :raw raw))
                         (arity-keys [f lang]))))
        acc (reduce (fn [acc [[f lang] {:keys [declared]}]]
                      (if (and declared (get acc [:var f lang])) (decl acc [:var f lang] declared :meta) acc))
                    acc var-info)]
    (reduce (fn [acc [f {:keys [effects hash context] :as entry}]]
              (let [f (symbol f)
                    targets (filter #(get acc [:var f %]) [:clj :cljs])]
                (reduce (fn [acc lang]
                          (let [node [:var f lang]
                                cur (:hash (var-info [f lang]))
                                stale (when (and hash (not= hash cur)) {:pinned hash :current cur})
                                own? (contains? entry :effects)]
                            (cond
                              ;; the entry's own declaration: a stale one isn't applied
                              (and own? stale) (assoc-in acc [node :stale-override] stale)
                              own? (cond-> (decl acc node (set effects) :effects-edn)
                                     context (assoc-in [node :pinned-context] context)
                                     (nil? hash) (assoc-in [node :unpinned-override] true))
                              ;; pins for the metadata's declaration
                              (get-in acc [node :declared])
                              (cond-> acc
                                context (assoc-in [node :pinned-context] context)
                                stale (assoc-in [node :stale-override] stale))
                              :else (assoc-in acc [node :override-without-effects] true))))
                        acc targets)))
            acc overrides)))

;;; ---------------------------------------------------------------- propagation

(defn tarjan
  "SCCs of {node #{succ}} in reverse topological order (callees first)."
  [nodes succ]
  (let [index (volatile! 0) idx (volatile! {}) low (volatile! {}) stack (volatile! []) on (volatile! #{}) out (volatile! [])]
    (letfn [(strong [v]
              (vswap! idx assoc v @index) (vswap! low assoc v @index) (vswap! index inc)
              (vswap! stack conj v) (vswap! on conj v)
              (doseq [w (succ v)]
                (cond
                  (not (contains? @idx w)) (do (strong w) (vswap! low assoc v (min (@low v) (@low w))))
                  (@on w) (vswap! low assoc v (min (@low v) (@idx w)))))
              (when (= (@low v) (@idx v))
                (loop [scc []]
                  (let [w (peek @stack)]
                    (vswap! stack pop) (vswap! on disj w)
                    (if (= w v) (vswap! out conj (conj scc w)) (recur (conj scc w)))))))]
      (doseq [v nodes :when (not (contains? @idx v))] (strong v)))
    @out))

(defn- scc-witnesses
  "Functions that call each other in a circle have the same effects, but each effect comes
  in at certain members. {node {effect witness}}: a member's own witness, or else the next
  member on a shortest way to one that has its own."
  [own scc succ]
  (let [members (set scc)
        callers (reduce (fn [m n] (reduce #(update %1 %2 (fnil conj []) n) m (filter members (succ n)))) {} scc)]
    (reduce
     (fn [out e]
       (loop [front (filterv #(get-in own [% e]) scc)
              out (reduce #(assoc-in %1 [%2 e] (get-in own [%2 e])) out front)]
         (if (empty? front)
           out
           (let [found (into {} (for [n front c (callers n) :when (not (get-in out [c e]))]
                                  [c {:via (second n) :node n}]))]
             (recur (vec (keys found)) (reduce-kv #(assoc-in %1 [%2 e] %3) out found))))))
     {} (distinct (mapcat keys (vals own))))))

(defn propagate [nodes]
  (let [succ (fn [n] (filter #(contains? nodes %) (keys (get-in nodes [n :edges]))))
        sccs (tarjan (keys nodes) succ)]
    (reduce
     (fn [res scc]
       (let [members (set scc)
             own (into {} (for [n scc]
                            [n (reduce (fn [acc callee]
                                         (if (members callee)
                                           acc
                                           (merge (into {} (for [[k _] (get-in res [callee :effects])]
                                                             [k {:via (second callee) :node callee}]))
                                                  acc)))
                                       (or (get-in nodes [n :local]) {})
                                       (succ n))]))
             eff (if (next scc) (scc-witnesses own scc succ) own)]
         (reduce (fn [res n]
                   (assoc res n (merge (select-keys (get nodes n) [:declared :stale-override :unpinned-override
                                                                   :override-without-effects :arity-of])
                                       {:effects (get eff n {})
                                        :scc-size (count scc)})))
                 res scc)))
     {} sccs)))

;;; ---------------------------------------------------------------- views and chains

(defn unknown? [e] (= "unknown" (namespace e)))

(def read-effects
  "Effects that change nothing: reading mutable state, settings or the clock (design O10), the same
  only within one run (:nondet/run), making a new reference type (:state/new). Safe to
  call, not deterministic (design §7.2, Frank 2026-12-22)."
  #{:state/read :state/settings :nondet :nondet/run :state/new})

(def result-neutral-effects
  "Effects that never decide what a function returns: logging, printing and changing
  state (Frank, 2026-12-23). Reading state, files, the network, the clock or the console
  does, and other threads, defining and running code from data may."
  #{:io/log :io/console :state/write})

(defn views
  "Derived views (design §7.2, O10); queries over the effect set, not stored labels.
  :read-only = only reads of state or the clock: safe to call, not deterministic.
  :deterministic = the same argument values give the same result; it may still log,
  print or change state, so it says nothing about being safe to call."
  [effs]
  (let [ks (set effs)
        known (remove unknown? ks)
        unk (filter unknown? ks)]
    (cond-> []
      (empty? ks) (conj :pure)
      (and (seq known) (empty? unk) (every? #{:io/log :io/console} known)) (conj :pure-modulo-logging)
      (and (seq known) (empty? unk) (every? read-effects known)) (conj :read-only)
      (every? result-neutral-effects ks) (conj :deterministic)
      (and (seq unk) (empty? known)) (conj :unknown)
      (seq known) (conj :impure))))

(defn purity
  "One label for a var, for a listing or a fact card: :pure, :pure-modulo-logging,
  :read-only, :unknown or :impure. Not the first of `views`: :deterministic says
  nothing about side effects (a function that only writes state is deterministic),
  so as a one-word label it would pass for harmless."
  [effs]
  (let [vs (set (views effs))]
    (some #(when (vs %) %) [:pure :pure-modulo-logging :read-only :unknown :impure])))

(defn node-label
  "fqn for a var or load node; fqn:arity for an arity node, readable as one EDN
  symbol: signet.vault/lookup:2, and name:& for the variadic arity."
  [n]
  (if (= :arity (first n))
    (let [f (second n) a (nth n 3)]
      (symbol (namespace f) (str (name f) ":" (if (= :varargs a) "&" a))))
    (second n)))

(defn why-chain
  "Follow witnesses from node for one effect: [fqn … primitive]. A var node
  hands over to its own arity without repeating the name."
  [res node eff]
  (loop [n node chain [] seen #{}]
    (let [w (get-in res [n :effects eff])
          next-n (when (:via w) (or (:node w) [:var (:via w) (nth n 2)]))
          own-arity? (and next-n (= :arity (first next-n)) (= (second next-n) (second n)) (= :var (first n)))]
      (cond
        (nil? w) (conj chain '?)
        (seen n) (conj chain '...cycle)
        (:prim w) (conj chain (node-label n) (:prim w))
        (:declared w) (conj chain (node-label n) (keyword "declared" (name (:declared w))))
        next-n (recur next-n (if own-arity? chain (conj chain (node-label n))) (conj seen n))
        :else (conj chain (node-label n))))))

;;; ---------------------------------------------------------------- where effects come in

(defn- family
  "A var's node and those of its arities."
  [nodes [_ f lang :as node]]
  (cons node (filter #(= [:arity f lang] (take 3 %)) (keys (get-in nodes [node :edges])))))

(defn- introduced
  "{effect by}: the effects a var brings in itself, in any arity, and what does it: the
  library function or Java method it calls, or :declared for a hand-made declaration."
  [nodes res node]
  (let [found (into {} (for [n (family nodes node) [e w] (get-in nodes [n :local])]
                         [e (or (:prim w) :declared)]))]
    (cond-> found
      (get-in res [node :context-changed]) (assoc :unknown/declaration :declared))))

(defn origin
  "Where a var's effects come from: {:introduces {effect by} :inherits {effect [callee …]}}.
  An effect can be in both: the var does it itself, and so does something it calls."
  [{:keys [graph result]} node]
  (let [fam (set (family graph node))
        callees (remove fam (distinct (mapcat #(keys (get-in graph [% :edges])) fam)))]
    {:introduces (into (sorted-map) (introduced graph result node))
     :inherits (into (sorted-map)
                     (update-vals (reduce (fn [m c] (reduce #(update %1 %2 (fnil conj (sorted-set)) (second c))
                                                            m (keys (get-in result [c :effects]))))
                                          {} callees)
                                  vec))}))

(defn origins
  "Every place where one of the wanted effects comes in: [{:effect :fqn :by :inherited-by n}],
  and per effect how many vars introduce it and how many only inherit it. inherited-by counts
  the vars that have the effect because, directly or not, they call this one. Vars that
  aren't in `shown?` (tests) neither introduce nor count."
  [{:keys [graph result]} wanted? shown?]
  (let [vars (filter #(and (= :var (first %)) (shown? (second %))) (keys result))
        sources (reduce (fn [m node]
                          (reduce-kv (fn [m e by] (if (wanted? e) (update-in m [e (second node)] #(or % by)) m))
                                     m (introduced graph result node)))
                        {} vars)
        nodes-of (group-by second (filter #(#{:var :arity} (first %)) (keys result)))
        callers (reduce-kv (fn [m n {:keys [edges]}] (reduce #(update %1 %2 (fnil conj []) n) m (keys edges))) {} graph)
        inheritors (fn [e fqn]
                     (loop [todo (filterv #(get-in result [% :effects e]) (nodes-of fqn)) seen (set todo)]
                       (if-let [n (peek todo)]
                         (let [new (filterv #(and (not (seen %)) (get-in result [% :effects e])) (callers n))]
                           (recur (into (pop todo) new) (into seen new)))
                         (count (into #{} (comp (filter #(#{:var :arity} (first %))) (map second)
                                                (remove #{fqn}) (filter shown?))
                                      seen)))))]
    {:totals (into (sorted-map)
                   (for [[e fs] sources
                         :let [have (into #{} (comp (filter #(get-in result [% :effects e])) (map second)) vars)]]
                     [e {:introduce (count fs) :only-inherit (count (remove fs have))}]))
     :items (vec (sort-by (juxt (comp str :effect) (comp - :inherited-by) (comp str :fqn))
                          (for [[e fs] sources [f by] fs]
                            {:effect e :fqn f :by by :inherited-by (inheritors e f)})))}))

;;; ---------------------------------------------------------------- side effects that may happen again

(def ^:private repeat-matters
  "Effects that do harm, or at least show, when they happen twice. Reading, the clock and
  making an object don't: the attempt that counts is the last one."
  #{:io/fs :io/net :io/process :io/console :io/log :state/write :state/define :concurrency :eval})

(defn retries
  "Calls of swap! and its kin (clj-codegraph.retries) whose function has side effects that
  matter when it runs again: [{:op :fqn :lang :fv :row :col :effects {effect [who … by]}}].
  :unclear? when the function, or a part of it, can't be seen; then :effects may be empty."
  [db fvs {:keys [result index]}]
  (let [facts (d/q '[:find ?u ?retry ?fv ?ok ?from ?to ?kind ?lang ?n ?force ?local ?literal ?gone
                     :in $ [?fv ...]
                     :where [?u :usage/fv ?fv] [?u :usage/retry ?retry] [?u :usage/owner-kind ?ok] [?u :usage/to ?to]
                     [?u :usage/kind ?kind] [?u :usage/lang ?lang] [(get-else $ ?u :usage/from-fqn :none) ?from]
                     [(get-else $ ?u :usage/arity -2) ?n] [(get-else $ ?u :usage/delay-force? false) ?force]
                     [(get-else $ ?u :usage/local-only? false) ?local] [(get-else $ ?u :usage/pure-literal? false) ?literal]
                     [(get-else $ ?u :usage/discarded? false) ?gone]]
                   db fvs)
        interops (d/q '[:find ?i ?retry ?fv ?ok ?from ?kind ?class ?method ?lang ?local
                        :in $ [?fv ...]
                        :where [?i :interop/fv ?fv] [?i :interop/retry ?retry] [?i :interop/owner-kind ?ok] [?i :interop/kind ?kind]
                        [?i :interop/method ?method] [?i :interop/lang ?lang] [(get-else $ ?i :interop/class "") ?class]
                        [(get-else $ ?i :interop/from-fqn :none) ?from] [(get-else $ ?i :interop/local-only? false) ?local]]
                      db fvs)
        params (d/q '[:find ?p ?retry ?fv ?ok ?from ?lang
                      :in $ [?fv ...]
                      :where [?p :param/fv ?fv] [?p :param/retry ?retry] [?p :param/owner-kind ?ok] [?p :param/lang ?lang]
                      [(get-else $ ?p :param/from-fqn :none) ?from]]
                    db fvs)
        unclear (d/q '[:find ?fv ?ok ?from ?to ?lang ?row ?col
                       :in $ [?fv ...]
                       :where [?u :usage/fv ?fv] [?u :usage/retry-unclear? true] [?u :usage/owner-kind ?ok] [?u :usage/to ?to]
                       [?u :usage/lang ?lang] [?u :usage/row ?row] [?u :usage/col ?col] [(get-else $ ?u :usage/from-fqn :none) ?from]]
                     db fvs)
        site (fn [fv ok from lang retry] {:retry retry :fv fv :owner-kind ok :from from :lang lang})
        found (concat
               (for [[_ retry fv ok from to kind lang n force? local? literal? discarded?] facts
                     :let [{:keys [edge effects]} (usage-effects index {:owner-kind ok :to to :kind kind :lang lang :n n :force? force?
                                                                        :local? local? :literal? literal? :discarded? discarded?})]
                     [e chain] (concat (for [[e by] effects] [e [by]])
                                       (for [e (keys (get-in result [edge :effects]))] [e (why-chain result edge e)]))]
                 [(site fv ok from lang retry) e chain])
               (for [[_ retry fv ok from kind class method lang local?] interops :when (not local?)
                     e (interop-effects {:kind kind :class class :method method})]
                 [(site fv ok from lang retry) e [(if (= :static kind) (symbol class method) (symbol "." method))]])
               (for [[_ retry fv ok from lang] params] [(site fv ok from lang retry) :unknown/param []])
               (for [[fv ok from to lang row col] unclear]
                 [(site fv ok from lang (str (name to) " " row " " col)) :unknown/param []]))]
    (for [[{:keys [retry fv owner-kind from lang]} es] (group-by first found)
          :when (not= :comment owner-kind)
          :let [[op row col] (str/split retry #" ")
                effects (into (sorted-map) (for [[_ e chain] es :when (repeat-matters e)] [e chain]))
                unclear? (boolean (some #(unknown? (second %)) es))]
          :when (or (seq effects) unclear?)]
      (cond-> {:op op :lang lang :fv fv :row (parse-long row) :col (parse-long col) :effects effects}
        (symbol? from) (assoc :fqn from)
        unclear? (assoc :unclear? true)))))

;;; ---------------------------------------------------------------- declarations and their context (P1-a)

(def stale-declaration
  "Added to a declared function when a function it calls has gained effects since the
  declaration was pinned: someone has to look again. Callers inherit it, like any effect."
  :unknown/declaration)

(defn- raw-edges
  "The project functions a node really calls, also when a declaration replaced its edges."
  [nodes [_ f lang :as node]]
  (or (get-in nodes [node :raw :edges])
      (let [family (cons node (filter #(= [:arity f lang] (take 3 %)) (keys (get-in nodes [node :edges]))))]
        (apply dissoc (apply merge (map #(get-in nodes [% :edges]) family)) family))))

(defn context
  "The effects of a function's direct project callees: {callee #{effects}}, pure ones left
  out, so {} says that all of them are pure. What a declaration relies on."
  [nodes res node]
  (into (sorted-map)
        (for [[label ts] (group-by node-label (keys (raw-edges nodes node)))
              :let [effs (into (sorted-set) (mapcat #(keys (get-in res [% :effects]))) ts)]
              :when (seq effs)]
          [label effs])))

(defn- gained
  "Effects in the current context that the pinned one doesn't have. An effect that went
  away leaves a declaration safe, so it doesn't count."
  [pinned current]
  (into (sorted-map)
        (for [[callee effs] current
              :let [new (into (sorted-set) (remove (set (get pinned callee))) effs)]
              :when (seq new)]
          [callee new])))

(defn apply-declarations
  "Propagate, with every declaration checked against its pin. When a callee has gained
  effects since (or a metadata pin's source hash is old), the declared set is kept, plus
  stale-declaration. Repeats until no more change, because a declared function that calls
  one now in doubt is in doubt too. Declared nodes also get what the code itself gives:
  :inferred {effect witness}, and :context-changed or :unpinned-context."
  [nodes]
  (let [declared (filter (fn [n] (and (= :var (first n)) (get-in nodes [n :declared]))) (keys nodes))
        flag (fn [nodes [_ f lang :as n]]
               (reduce (fn [acc m] (assoc-in acc [m :local stale-declaration] {:declared :context-changed}))
                       nodes
                       (cons n (filter #(= [:arity f lang] (take 3 %)) (keys nodes)))))
        doubt (fn [res n]
                (let [{:keys [pinned-context stale-override]} (get nodes n)
                      g (when pinned-context (gained pinned-context (context nodes res n)))]
                  (cond-> {} (seq g) (assoc :gained g) stale-override (assoc :source stale-override))))]
    ;; flagged keeps the reason from the round that found it: later rounds would add a
    ;; function's own doubt, coming back to it through recursion
    (loop [flagged {} cur nodes]
      (let [res (propagate cur)
            new (into {} (for [n declared :when (not (flagged n)) :let [why (doubt res n)] :when (seq why)] [n why]))]
        (if (seq new)
          (recur (into flagged new) (reduce flag cur (keys new)))
          (reduce (fn [out n]
                    (let [inferred (reduce (fn [acc c]
                                             (merge (into {} (for [e (keys (get-in res [c :effects]))]
                                                               [e {:via (second c) :node c}]))
                                                    acc))
                                           (get-in nodes [n :raw :local]) (keys (raw-edges nodes n)))]
                      (update out n #(cond-> (assoc % :inferred inferred)
                                       (flagged n) (assoc :context-changed (flagged n))
                                       (nil? (get-in nodes [n :pinned-context])) (assoc :unpinned-context true)))))
                  res declared))))))

;;; ---------------------------------------------------------------- entry point

(defn compute
  "Effects for every node in a snapshot: {:result {node {...}} :ms n :nodes n :overrides n}."
  [db snap-id fvs]
  (let [t0 (System/nanoTime)
        facts (snapshot-facts db fvs)
        overrides (read-overrides db snap-id)
        index (index-facts facts)
        nodes (local-effects facts index overrides)
        res (apply-declarations nodes)]
    {:result res
     :index index ; for `retries`
     :graph nodes ; for `context`
     :nodes (count res)
     :overrides (count overrides)
     :ms (Math/round (/ (- (System/nanoTime) t0) 1e6))}))
