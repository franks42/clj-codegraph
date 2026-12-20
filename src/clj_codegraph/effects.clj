(ns clj-codegraph.effects
  "Effect (purity) analysis for one snapshot (design §7). Derived data: computed
  on demand from the stored facts and cached by the caller per snapshot version.

  Nodes are [:var fqn lang] and [:load ns lang] (load-time code of a namespace).
  Each node gets local effects with a witness, then SCC + fixpoint propagation
  over :call and :ref edges gives the transitive effects, again with a witness
  per effect: {:prim sym} (a primitive), {:via fqn} (a callee), or {:declared src}."
  (:require [clj-codegraph.git :as git]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [datalevin.core :as d]))

(def seed (delay (edn/read-string (slurp (io/resource "effects-seed.edn")))))

;;; ---------------------------------------------------------------- seed lookups

(defn- core-name
  "cljs.core vars are looked up under clojure.core."
  [t]
  (if (= "cljs.core" (namespace t)) (symbol "clojure.core" (name t)) t))

(defn seed-effects
  "Effects of calling external var t: a set (empty = pure), or #{:unknown/external}."
  [t]
  (let [s @seed
        t (core-name t)
        ns (some-> (namespace t) symbol)]
    (cond
      (= "?" (namespace t)) #{:unknown/external}
      (contains? (:vars s) t) (get-in s [:vars t])
      (contains? (:pure-vars s) t) #{}
      (contains? (:namespaces s) ns) (get-in s [:namespaces ns])
      (contains? (:pure-namespaces s) ns) #{}
      :else #{:unknown/external})))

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

(defn- read-overrides
  "effects.edn of the snapshot's repo: {fqn {:effects #{…} :hash \"…\"?}}, or {}."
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
  {:vars (d/q '[:find ?f ?lang ?vd ?macro ?decl ?hash ?ns ?fv
                :in $ [?fv ...]
                :where [?v :var/fv ?fv] [?v :var/fqn ?f] [?v :var/lang ?lang] [?v :var/value-def? ?vd]
                [?v :var/macro? ?macro] [?v :var/hash ?hash] [?v :var/ns ?ns]
                [(get-else $ ?v :var/declared-effects "") ?decl]]
              db fvs)
   :usages (d/q '[:find ?u ?ok ?from ?to ?kind ?lang ?fns
                  :in $ [?fv ...]
                  :where [?u :usage/fv ?fv] [?u :usage/owner-kind ?ok] [?u :usage/to ?to] [?u :usage/kind ?kind]
                  [?u :usage/lang ?lang] [(get-else $ ?u :usage/from-fqn :none) ?from]
                  [(get-else $ ?u :usage/from-ns :none) ?fns]]
                db fvs)
   :interops (d/q '[:find ?i ?ok ?from ?kind ?class ?method ?lang ?fv
                    :in $ [?fv ...]
                    :where [?i :interop/fv ?fv] [?i :interop/owner-kind ?ok] [?i :interop/kind ?kind]
                    [?i :interop/method ?method] [?i :interop/lang ?lang]
                    [(get-else $ ?i :interop/class "") ?class] [(get-else $ ?i :interop/from-fqn :none) ?from]]
                  db fvs)
   :params (d/q '[:find ?p ?ok ?from ?name ?rule ?lang ?fv
                  :in $ [?fv ...]
                  :where [?p :param/fv ?fv] [?p :param/owner-kind ?ok] [?p :param/name ?name]
                  [?p :param/rule ?rule] [?p :param/lang ?lang] [(get-else $ ?p :param/from-fqn :none) ?from]]
                db fvs)
   :fv-ns (into {} (d/q '[:find ?fv ?ns :in $ [?fv ...] :where [?n :ns/fv ?fv] [?n :ns/name ?ns]] db fvs))})

;;; ---------------------------------------------------------------- local effects

(defn- add-effect [acc node eff witness]
  (update-in acc [node :local eff] #(or % witness)))

(defn- add-edge [acc node target kind]
  (update-in acc [node :edges target] #(or % kind)))

(def ^:private skipped-owners #{:comment :def :ns})

(defn local-effects
  "Nodes with :local {effect witness} and :edges {target-node kind}."
  [{:keys [vars usages interops params fv-ns]} overrides]
  (let [var-info (into {} (for [[f lang vd macro decl hash ns] vars]
                            [[f lang] {:value-def? vd :macro? macro :hash hash :ns ns
                                       :declared (when (seq decl) (edn/read-string decl))}]))
        node-of (fn [ok from lang ns]
                  (cond
                    (skipped-owners ok) nil
                    (= :load ok) (when (symbol? ns) [:load ns lang])
                    (symbol? from) [:var from lang]
                    :else nil))
        target-node (fn [t lang]
                      (cond (var-info [t lang]) [:var t lang]
                            (var-info [t :clj]) [:var t :clj]
                            :else nil))
        acc (into {} (for [[k] var-info :when (not (:macro? (var-info k)))] [[:var (first k) (second k)] {:local {} :edges {}}]))
        acc (reduce
             (fn [acc [_ ok from to kind lang fns]]
               (if-let [node (node-of ok from lang fns)]
                 (let [tn (target-node to lang)]
                   (cond
                     (and tn (:macro? (var-info [(second tn) (nth tn 2)]))) acc ; macros expand away
                     tn (add-edge acc node tn kind)
                     :else (reduce #(add-effect %1 node %2 {:prim (core-name to)}) acc (seed-effects to))))
                 acc))
             acc usages)
        acc (reduce
             (fn [acc [_ ok from kind class method lang fv]]
               (if-let [node (node-of ok from lang (fv-ns fv))]
                 (let [i {:kind kind :class class :method method}
                       prim (if (= :static kind) (symbol class method) (symbol "." method))]
                   (reduce #(add-effect %1 node %2 {:prim prim}) acc (interop-effects i)))
                 acc))
             acc interops)
        acc (reduce
             (fn [acc [_ ok from nm rule lang fv]]
               (if-let [node (node-of ok from lang (fv-ns fv))]
                 (add-effect acc node :unknown/param {:prim (symbol "local" (str nm)) :rule rule})
                 acc))
             acc params)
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
        decl (fn [acc node effs src]
               (assoc acc node {:local (into {} (for [e effs] [e {:declared src}])) :edges {} :declared src}))
        acc (reduce (fn [acc [[f lang] {:keys [declared]}]]
                      (if (and declared (get acc [:var f lang])) (decl acc [:var f lang] declared :meta) acc))
                    acc var-info)]
    (reduce (fn [acc [f {:keys [effects hash]}]]
              (let [f (symbol f)
                    targets (filter #(get acc [:var f %]) [:clj :cljs])]
                (reduce (fn [acc lang]
                          (let [cur (:hash (var-info [f lang]))]
                            (if (and hash (not= hash cur))
                              (assoc-in acc [[:var f lang] :stale-override] {:pinned hash :current cur})
                              (cond-> (decl acc [:var f lang] (set effects) :effects-edn)
                                (nil? hash) (assoc-in [[:var f lang] :unpinned-override] true)))))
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

(defn propagate [nodes]
  (let [succ (fn [n] (filter #(contains? nodes %) (keys (get-in nodes [n :edges]))))
        sccs (tarjan (keys nodes) succ)]
    (reduce
     (fn [res scc]
       (let [members (set scc)
             eff (reduce (fn [acc n]
                           (reduce (fn [acc callee]
                                     (if (members callee)
                                       acc
                                       (merge-with (fn [old _] old) acc
                                                   (into {} (for [[k _] (get-in res [callee :effects])]
                                                              [k {:via (second callee)}])))))
                                   (merge-with (fn [old _] old) acc (get-in nodes [n :local]))
                                   (succ n)))
                         {} scc)]
         (reduce (fn [res n]
                   (assoc res n (merge (select-keys (get nodes n) [:declared :stale-override :unpinned-override])
                                       {:effects (merge eff (get-in nodes [n :local]))
                                        :scc-size (count scc)})))
                 res scc)))
     {} sccs)))

;;; ---------------------------------------------------------------- views and chains

(defn unknown? [e] (= "unknown" (namespace e)))

(def read-effects
  "Effects that only observe the world: reading mutable state or the clock (design O10)."
  #{:state/read :nondet})

(defn views
  "Derived views (design §7.2, O10); queries over the effect set, not stored labels.
  :read-only = only reads of state or the clock: safe to call, not deterministic."
  [effs]
  (let [ks (set effs)
        known (remove unknown? ks)
        unk (filter unknown? ks)]
    (cond-> []
      (empty? ks) (conj :pure)
      (and (seq known) (empty? unk) (every? #{:io/log :io/console} known)) (conj :pure-modulo-logging)
      (and (seq known) (empty? unk) (every? read-effects known)) (conj :read-only)
      (and (empty? unk) (not-any? #(or (= % :state/read) (= % :nondet) (str/starts-with? (str %) ":io/")) ks)) (conj :deterministic)
      (and (seq unk) (empty? known)) (conj :unknown)
      (seq known) (conj :impure))))

(defn why-chain
  "Follow witnesses from node for one effect: [fqn … primitive]."
  [res node eff]
  (loop [n node chain [] seen #{}]
    (let [w (get-in res [n :effects eff])]
      (cond
        (nil? w) (conj chain '?)
        (seen n) (conj chain '...cycle)
        (:prim w) (conj chain (second n) (:prim w))
        (:declared w) (conj chain (second n) (keyword "declared" (name (:declared w))))
        (:via w) (recur [:var (:via w) (nth n 2)] (conj chain (second n)) (conj seen n))
        :else (conj chain (second n))))))

;;; ---------------------------------------------------------------- entry point

(defn compute
  "Effects for every node in a snapshot: {:result {node {...}} :ms n :nodes n :overrides n}."
  [db snap-id fvs]
  (let [t0 (System/nanoTime)
        facts (snapshot-facts db fvs)
        overrides (read-overrides db snap-id)
        nodes (local-effects facts overrides)
        res (propagate nodes)]
    {:result res
     :nodes (count res)
     :overrides (count overrides)
     :ms (Math/round (/ (- (System/nanoTime) t0) 1e6))}))
