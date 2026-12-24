(ns clj-codegraph.query
  "Named query operations (design §8, §8.1). Every operation is scoped to one
  snapshot (§6.5) and returns {:total n :items [...]} with :limit/:offset,
  or a single map for def/source."
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.mapkeys :as mapkeys]
            [clj-codegraph.sigs :as sigs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [datalevin.core :as d]))

(def default-limit 50)

;;; ---------------------------------------------------------------- snapshot context

(defn context
  "Everything an operation needs about one snapshot: its file versions and their paths."
  [db snap-id]
  (let [rows (d/q '[:find ?fv ?p :in $ ?id
                    :where [?s :snap/id ?id] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]]
                  db snap-id)]
    (when (empty? rows)
      (throw (ex-info (str "unknown or empty snapshot: " snap-id) {:snap snap-id :type :unknown-snapshot})))
    {:db db :snap snap-id :fvs (vec (set (map first rows))) :path-of (into {} rows)}))

(defn- page [items {:keys [limit offset]}]
  (let [limit (or limit default-limit) offset (or offset 0)]
    {:total (count items) :offset offset :limit limit
     :items (vec (take limit (drop offset items)))}))

(defn- first-line [s] (some-> s str/split-lines first str/trim))

;;; ---------------------------------------------------------------- name resolution

(defn- vars-named [{:keys [db fvs]} nm]
  (d/q '[:find [?f ...] :in $ [?fv ...] ?n :where [?v :var/name ?n] [?v :var/fv ?fv] [?v :var/fqn ?f]]
       db fvs (symbol nm)))

(defn- var-exists? [{:keys [db fvs]} fqn]
  (boolean (d/q '[:find ?v . :in $ [?fv ...] ?f :where [?v :var/fqn ?f] [?v :var/fv ?fv]] db fvs fqn)))

(defn- ns-exists? [{:keys [db fvs]} ns]
  (boolean (d/q '[:find ?n . :in $ [?fv ...] ?ns :where [?n :ns/name ?ns] [?n :ns/fv ?fv]] db fvs ns)))

(defn- ns-fvs [{:keys [db fvs]} ns]
  (vec (d/q '[:find [?fv ...] :in $ [?fv ...] ?ns :where [?n :ns/name ?ns] [?n :ns/fv ?fv]] db fvs ns)))

(defn- alias-targets [{:keys [db] :as ctx} alias from-ns]
  (if from-ns
    (d/q '[:find [?to ...] :in $ [?fv ...] ?a :where [?d :nsdep/alias ?a] [?d :nsdep/fv ?fv] [?d :nsdep/to ?to]]
         db (ns-fvs ctx from-ns) alias)
    (d/q '[:find [?to ...] :in $ [?fv ...] ?a :where [?d :nsdep/alias ?a] [?d :nsdep/fv ?fv] [?d :nsdep/to ?to]]
         db (:fvs ctx) alias)))

(defn resolve-name
  "What an agent types → a FQN in this snapshot. Accepts a FQN, an alias-qualified
  name (`str/join`) and an unqualified name, optionally in a namespace context.
  Returns {:fqn sym}, {:candidates [...]} or {:not-found name}."
  [{:keys [db] :as ctx} nm ns-ctx]
  (let [nm (str nm)
        ns-ctx (some-> ns-ctx symbol)
        [q n] (if (and (str/includes? nm "/") (not (str/starts-with? nm "/")))
                (let [i (str/last-index-of nm "/")] [(subs nm 0 i) (subs nm (inc i))])
                [nil nm])]
    (cond
      ;; qualified: a namespace in the snapshot, or an alias
      (and q (ns-exists? ctx (symbol q))) {:fqn (symbol q n)}
      q (let [ts (alias-targets ctx (symbol q) ns-ctx)]
          (case (count ts)
            0 (if (var-exists? ctx (symbol q n)) {:fqn (symbol q n)} {:not-found nm})
            1 {:fqn (symbol (str (first ts)) n)}
            {:candidates (mapv #(symbol (str %) n) (sort ts))}))
      ;; unqualified in a namespace context: own var, then how that file resolved it, then core
      ns-ctx (cond
               (var-exists? ctx (symbol (str ns-ctx) n)) {:fqn (symbol (str ns-ctx) n)}
               :else
               (let [tos (d/q '[:find [?to ...] :in $ [?fv ...] ?n
                                :where [?u :usage/fv ?fv] [?u :usage/to ?to]
                                [(name ?to) ?nm] [(= ?nm ?n)]]
                              db (ns-fvs ctx ns-ctx) n)
                     tos (remove #(= "?" (namespace %)) tos)]
                 (case (count tos)
                   0 {:fqn (symbol "clojure.core" n)}
                   1 {:fqn (first tos)}
                   {:candidates (vec (sort tos))})))
      :else
      (let [fs (vars-named ctx n)]
        (case (count fs)
          0 {:not-found nm}
          1 {:fqn (first fs)}
          {:candidates (vec (sort fs))})))))

(defn- resolved!
  "Resolve or throw an informative error (candidates or not found)."
  [ctx nm ns-ctx]
  (let [r (resolve-name ctx nm ns-ctx)]
    (or (:fqn r)
        (throw (ex-info (if (:candidates r) (str "ambiguous name " nm) (str "not found: " nm))
                        (assoc r :type (if (:candidates r) :ambiguous :not-found)))))))

;;; ---------------------------------------------------------------- def / source

(defn- var-versions [{:keys [db fvs]} fqn]
  (->> (d/q '[:find [?v ...] :in $ [?fv ...] ?f :where [?v :var/fqn ?f] [?v :var/fv ?fv]] db fvs fqn)
       (map #(d/pull db '[* {:var/fv [:db/id]}] %))))

(declare direct-callers card snapshot-effects)

(defn- usage-count
  "Use sites, counted like `callers` does (a .cljc site once, comment forms left out)."
  [ctx fqn]
  (count (direct-callers ctx fqn false)))

(defn- read-sig
  "Stored signature EDN → data; source forms that EDN can't read (regex
  literals in a schema) come back as the raw string."
  [s]
  (try (edn/read-string {:default tagged-literal} s)
       (catch Exception _ s)))

(defn def*
  "Definition(s) of a name: one entry per :lang."
  [ctx {:keys [name ns source] :as opts}]
  (let [fqn (resolved! ctx name ns)
        vs (var-versions ctx fqn)]
    (when (empty? vs)
      (throw (ex-info (str "no definition in this snapshot: " fqn) {:type :not-found :fqn fqn})))
    {:fqn fqn
     :usages (usage-count ctx fqn)
     :items (vec (for [v (sort-by :var/lang vs)]
                   (cond-> {:lang (:var/lang v)
                            :path ((:path-of ctx) (get-in v [:var/fv :db/id]))
                            :row (:var/row v) :end-row (:var/end-row v)
                            :defined-by (:var/defined-by v)}
                     (:var/fixed-arities v) (assoc :arities (vec (sort (:var/fixed-arities v))))
                     (:var/varargs-min v) (assoc :varargs-min (:var/varargs-min v))
                     (:var/private? v) (assoc :private? true)
                     (:var/macro? v) (assoc :macro? true)
                     (:var/value-def? v) (assoc :value-def? true)
                     (:var/doc v) (assoc :doc (:var/doc v))
                     (:var/sig v) (assoc :sig (read-sig (:var/sig v)))
                     source (assoc :source (:var/source v)))))
     ;; the fact card (O14), unless :card false
     :card (when-not (false? (:card opts)) (card ctx fqn))}))

(defn- in-span?
  "Is [line col] inside the span? col nil: any column of the line."
  [{:keys [row col end-row end-col]} line c]
  (and row end-row (<= row line end-row)
       (or (nil? c)
           (and (or (> line row) (nil? col) (>= c col))
                (or (< line end-row) (nil? end-col) (<= c end-col))))))

(defn at
  "What is at path:line[:col] in this snapshot: the enclosing var version (one entry
  per :lang) and top-level form, with their spans (design §8, M5). path is relative
  to the repo root, or absolute inside it."
  [{:keys [db fvs path-of snap]} {:keys [path line col source]}]
  (when-not (and path line) (throw (ex-info "at needs :path and :line" {:type :bad-request})))
  (let [root (d/q '[:find ?p . :in $ ?id :where [?s :snap/id ?id] [?s :snap/repo ?r] [?r :repo/path ?p]] db snap)
        rel (if (and root (str/starts-with? path (str root "/"))) (subs path (inc (count root))) path)
        fv (some (fn [fv] (when (= rel (path-of fv)) fv)) fvs)
        line (long line) c (some-> col long)]
    (when-not fv
      (throw (ex-info (str "no file in this snapshot: " rel) {:type :not-found :path rel})))
    (let [span #(hash-map :row (%1 (keyword %2 "row")) :col (%1 (keyword %2 "col"))
                          :end-row (%1 (keyword %2 "end-row")) :end-col (%1 (keyword %2 "end-col")))
          vars (->> (d/q '[:find [?v ...] :in $ ?fv :where [?v :var/fv ?fv]] db fv)
                    (map #(d/pull db '[*] %))
                    (filter #(in-span? (span % "var") line c))
                    (sort-by (fn [v] [(- (:var/end-row v) (:var/row v)) (str (:var/lang v))])))
          innermost (when-let [v (first vars)] (filter #(= (span % "var") (span v "var")) vars))
          form (->> (d/q '[:find [?f ...] :in $ ?fv :where [?f :form/fv ?fv]] db fv)
                    (map #(d/pull db '[*] %))
                    (filter #(in-span? (span % "form") line c))
                    first)
          blob (:fv/blob (d/pull db '[:fv/blob] fv))]
      (cond-> {:path rel :line line :blob blob}
        c (assoc :col c)
        (seq innermost)
        (assoc :var (let [v (first innermost)]
                      (cond-> {:fqn (:var/fqn v)
                               :langs (vec (sort (map :var/lang innermost)))
                               :row (:var/row v) :end-row (:var/end-row v)
                               :defined-by (:var/defined-by v)
                               :hash (:var/hash v)}
                        source (assoc :source (:var/source v)))))
        form (assoc :form (cond-> {:index (:form/index form) :kind (:form/kind form)
                                   :row (:form/row form) :end-row (:form/end-row form)}
                            (and source (nil? (seq innermost)) (:form/source form))
                            (assoc :source (:form/source form))))))))

(defn source [ctx {:keys [name ns]}]
  (let [r (def* ctx {:name name :ns ns :source true})]
    {:fqn (:fqn r) :items (mapv #(select-keys % [:lang :path :row :source]) (:items r))}))

;;; ---------------------------------------------------------------- callers / callees

(defn- direct-callers [{:keys [db fvs path-of]} fqn include-comments?]
  (->> (d/q '[:find ?u ?fv ?kind ?ok ?row ?col ?from ?lang
              :in $ [?fv ...] ?to
              :where [?u :usage/to ?to] [?u :usage/fv ?fv] [?u :usage/kind ?kind] [?u :usage/owner-kind ?ok]
              [(get-else $ ?u :usage/row 0) ?row] [(get-else $ ?u :usage/col 0) ?col]
              [(get-else $ ?u :usage/from-fqn :load) ?from] [?u :usage/lang ?lang]]
            db fvs fqn)
       (remove (fn [[_ _ _ ok]] (and (= :comment ok) (not include-comments?))))
       ;; the same site in a .cljc file shows up once per :lang: merge them (by row AND column,
       ;; so two calls on one line stay two)
       (group-by (fn [[_ fv kind ok row col from]] [fv kind ok row col from]))
       (map (fn [[[fv kind ok row _col from] g]]
              (let [from-ns (when (symbol? from) (some-> (namespace from) symbol))]
                (cond-> {:from from :path (path-of fv) :row row :kind kind :owner ok
                         :langs (vec (sort (distinct (map last g))))}
                  from-ns (assoc :ns from-ns)))))
       (sort-by (juxt :path :row))))

(defn callers
  "Who uses a var. depth 1: every use site (file:line). depth > 1: transitive
  calling vars with their depth and the var they reach it through."
  [ctx {:keys [name ns depth include-comments] :as opts}]
  (let [fqn (resolved! ctx name ns)
        depth (or depth 1)]
    (if (= 1 depth)
      (let [sites (direct-callers ctx fqn include-comments)]
        (assoc (page sites opts)
               :fqn fqn
               :by-ns (into (sorted-map) (frequencies (map #(or (:ns %) '<top-level>) sites)))))
      (loop [frontier #{fqn} seen {} d 1]
        (if (or (> d depth) (empty? frontier))
          (assoc (page (sort-by (juxt :depth (comp str :fqn)) (vals seen)) opts) :fqn fqn)
          ;; one query per level: every use of any frontier var, with its owning var
          (let [rows (d/q '[:find ?from ?to ?fv ?row
                            :in $ [?fv ...] [?to ...]
                            :where [?u :usage/to ?to] [?u :usage/fv ?fv] [?u :usage/owner-kind ?ok]
                            [(contains? #{:var :impl :defmethod} ?ok)]
                            [?u :usage/from-fqn ?from] [(get-else $ ?u :usage/row 0) ?row]]
                          (:db ctx) (:fvs ctx) (vec frontier))
                found (reduce (fn [acc [from to fv row]]
                                (if (or (= from fqn) (contains? seen from) (contains? acc from))
                                  acc
                                  (assoc acc from {:fqn from :depth d :via to :path ((:path-of ctx) fv) :row row})))
                              {} (sort-by (comp str first) rows))]
            (recur (set (keys found)) (merge found seen) (inc d))))))))

(defn- direct-callees [{:keys [db fvs] :as ctx} fqn]
  (->> (d/q '[:find ?to ?kind :in $ [?fv ...] ?from
              :where [?u :usage/from-fqn ?from] [?u :usage/fv ?fv] [?u :usage/to ?to] [?u :usage/kind ?kind]]
            db fvs fqn)
       (group-by first)
       (map (fn [[to g]] {:fqn to
                          :kinds (vec (sort (distinct (map second g))))
                          :in-snapshot (var-exists? ctx to)}))
       (sort-by (comp str :fqn))))

(defn callees
  "What a var uses. depth > 1 follows callees that are defined in the snapshot."
  [ctx {:keys [name ns depth external] :as opts}]
  (let [fqn (resolved! ctx name ns)
        depth (or depth 1)]
    (loop [frontier #{fqn} seen {} d 1]
      (if (or (> d depth) (empty? frontier))
        (assoc (page (->> (vals seen)
                          (filter #(or external (:in-snapshot %)))
                          (sort-by (juxt :depth (comp str :fqn))))
                     opts)
               :fqn fqn)
        (let [found (into {} (for [f frontier
                                   c (direct-callees ctx f)
                                   :when (and (not= (:fqn c) fqn) (not (contains? seen (:fqn c))))]
                               [(:fqn c) (assoc c :depth d :via f)]))]
          (recur (set (keep (fn [[k v]] (when (:in-snapshot v) k)) found)) (merge found seen) (inc d)))))))

;;; ---------------------------------------------------------------- namespaces

(defn- purity-of
  "The most specific effect view of a var's :clj (else :cljs) node, or nil (a macro)."
  [ctx fqn]
  (let [{:keys [result]} (snapshot-effects ctx)
        r (or (get result [:var fqn :clj]) (get result [:var fqn :cljs]))]
    (when r (fx/purity (keys (:effects r))))))

(defn ns* [{:keys [db path-of] :as ctx} {:keys [name] :as opts}]
  (let [ns (symbol name)
        fvs (ns-fvs ctx ns)]
    (when (empty? fvs)
      (throw (ex-info (str "namespace not in this snapshot: " ns) {:type :not-found :ns ns})))
    (let [doc (d/q '[:find ?doc . :in $ [?fv ...] ?ns :where [?n :ns/name ?ns] [?n :ns/fv ?fv] [?n :ns/doc ?doc]] db fvs ns)
          requires (->> (d/q '[:find ?to ?alias :in $ [?fv ...] ?from
                               :where [?d :nsdep/fv ?fv] [?d :nsdep/from ?from] [?d :nsdep/to ?to]
                               [(get-else $ ?d :nsdep/alias :none) ?alias]]
                             db fvs ns)
                        (map (fn [[to a]] (cond-> {:ns to} (not= :none a) (assoc :alias a))))
                        (sort-by (comp str :ns)) vec)
          publics (->> (d/q '[:find ?f ?doc :in $ [?fv ...] ?ns
                              :where [?v :var/fv ?fv] [?v :var/ns ?ns] [?v :var/private? false] [?v :var/fqn ?f]
                              [(get-else $ ?v :var/doc "") ?doc]]
                            db fvs ns)
                       (map (fn [[f doc]] (cond-> {:name (symbol (clojure.core/name f))}
                                            (seq doc) (assoc :doc (first-line doc))
                                            ;; purity at a glance (O14): the most specific view
                                            (purity-of ctx f) (assoc :purity (purity-of ctx f)))))
                       distinct (sort-by (comp str :name)))]
      (merge {:ns ns :paths (vec (sort (distinct (map path-of fvs)))) :requires requires}
             (when doc {:doc doc})
             {:publics (page publics opts)}))))

(defn ns-deps
  "Namespace dependency edges. :direction :out (what it requires, default) or :in (who requires it)."
  [{:keys [db fvs path-of] :as ctx} {:keys [name direction] :as opts}]
  (let [ns (symbol name)]
    (if (= :in (keyword (or direction :out)))
      (page (->> (d/q '[:find ?from ?fv :in $ [?fv ...] ?to
                        :where [?d :nsdep/to ?to] [?d :nsdep/fv ?fv] [?d :nsdep/from ?from]]
                      db fvs ns)
                 (map (fn [[from fv]] {:ns from :path (path-of fv)}))
                 distinct (sort-by (comp str :ns)))
            opts)
      (page (->> (d/q '[:find ?to :in $ [?fv ...] ?from
                        :where [?d :nsdep/fv ?fv] [?d :nsdep/from ?from] [?d :nsdep/to ?to]]
                      db (ns-fvs ctx ns) ns)
                 (map (fn [[to]] {:ns to :in-snapshot (ns-exists? ctx to)}))
                 (sort-by (comp str :ns)))
            opts))))

;;; ---------------------------------------------------------------- find

(defn find*
  "Vars whose name contains text (case-insensitive), then docstring full-text matches."
  [{:keys [db fvs]} {:keys [text] :as opts}]
  (let [needle (str/lower-case (str text))
        by-name (->> (d/q '[:find ?f ?doc :in $ [?fv ...]
                            :where [?v :var/fv ?fv] [?v :var/fqn ?f] [(get-else $ ?v :var/doc "") ?doc]]
                          db fvs)
                     (filter (fn [[f]] (str/includes? (str/lower-case (name f)) needle)))
                     (map (fn [[f doc]] (cond-> {:fqn f :match :name} (seq doc) (assoc :doc (first-line doc))))))
        name-set (set (map :fqn by-name))
        fvset (set fvs)
        by-doc (try
                 (->> (d/q '[:find ?f ?fv ?doc :in $ ?s
                             :where [(fulltext $ ?s) [[?v _ ?doc]]] [?v :var/fv ?fv] [?v :var/fqn ?f]]
                           db (str text))
                      (filter (fn [[f fv]] (and (fvset fv) (not (name-set f)))))
                      (map (fn [[f _ doc]] {:fqn f :match :doc :doc (first-line doc)})))
                 (catch Exception _ []))]
    (page (vec (concat (distinct (sort-by (comp str :fqn) by-name))
                       (distinct (sort-by (comp str :fqn) by-doc))))
          opts)))

;;; ---------------------------------------------------------------- q (read-only escape hatch)

(def allowed-fns
  "Functions a q :where clause may call. Datalevin resolves any qualified symbol,
  so anything else is rejected rather than evaluated."
  '#{= == not= != < > <= >= + - * / quot rem mod inc dec max min compare
     zero? pos? neg? even? odd? identity some? nil? true? false?
     str subs name namespace keyword symbol count empty? not-empty contains? get
     re-find re-matches re-seq re-pattern
     ground missing? get-else get-some tuple untuple fulltext
     clojure.string/blank? clojure.string/includes? clojure.string/starts-with?
     clojure.string/ends-with? clojure.string/lower-case clojure.string/upper-case})

(def rules
  "Provided rules: (in-snapshot ?snap ?fv) scopes a file version to a snapshot id."
  '[[(in-snapshot ?snap ?fv) [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv]]])

(defn- check-clauses!
  "Walk :where clauses; a fn-call clause is a vector whose first element is a list.
  Rule calls and data patterns pass; or/and/not(-join) bodies are checked recursively."
  [clauses]
  (doseq [c clauses]
    (cond
      (and (vector? c) (seq? (first c)))
      (let [f (first (first c))]
        (when-not (and (symbol? f) (contains? allowed-fns f))
          (throw (ex-info (str "function not allowed in q: " f) {:type :forbidden :fn f}))))
      (and (seq? c) ('#{or and not or-join not-join} (first c)))
      (check-clauses! (filter coll? (rest c))))))

(defn- check-query! [query]
  (check-clauses! (:where query))
  query)

(defn- query-map [query]
  (if (map? query)
    query
    (let [parts (partition-by keyword? query)]
      (into {} (map (fn [[[k] vs]] [k (vec vs)]) (partition 2 parts))))))

(defn q
  "Read-only Datalog. If :in starts with `$ % ?snap`, the provided rules and the
  current snapshot id are bound; further inputs come from :inputs."
  [{:keys [db snap]} {:keys [query inputs] :as opts}]
  (let [query (if (string? query) (edn/read-string query) query) ; never clojure.core/read-string (#= read-eval)
        qm (check-query! (query-map query))
        in (:in qm)
        args (if (= '[$ % ?snap] (vec (take 3 in)))
               (concat [db rules snap] inputs)
               (concat [db] inputs))
        result (apply d/q query args)]
    (if (coll? result)
      (page (vec result) opts)
      {:total 1 :items [result]})))

;;; ---------------------------------------------------------------- effects and impact

(defn snapshot-effects
  "The snapshot's effect analysis: from the caller's cache (:effects delay in ctx) or computed now."
  [{:keys [db snap fvs effects]}]
  (if effects (force effects) (fx/compute db snap fvs)))

(defn- arity-nodes
  "The [:arity fqn lang k] nodes of a multi-arity var in an effects result."
  [result fqn lang]
  (sort-by #(str (nth % 3)) (filter #(and (= :arity (first %)) (= fqn (second %)) (= lang (nth % 2))) (keys result))))

(declare retries-of)

(defn effects
  "Effect set per :lang with views, one why-chain per effect, and how it was decided.
  A multi-arity var also gets :arities {k {:effects :views :why}} (design O12).
  A declared var also gets :inferred, what its code gives without the declaration, and
  :context-changed when a callee gained effects since it was pinned (P1-a).
  :introduces and :inherits say where each effect comes in: {effect what-does-it} for the
  ones it brings in itself, {effect [callees]} for the ones it gets from what it calls.
  :may-repeat lists its calls of swap! and the like whose function has side effects.
  :pin adds {:hash :context}: what to put next to :effects in effects.edn."
  [ctx {:keys [name ns pin]}]
  (let [fqn (resolved! ctx name ns)
        {:keys [result graph] :as computed} (snapshot-effects ctx)
        again (filter #(and (= fqn (:fqn %)) (seq (:effects %))) (retries-of ctx))
        entries (for [lang [:clj :cljs]
                      :let [node [:var fqn lang] r (get result node)]
                      :when r]
                  (let [effs (sort (keys (:effects r)))]
                    (cond-> {:lang lang
                             :effects (vec effs)
                             :views (fx/views effs)
                             :source (if (:declared r) :declared :inferred)
                             :why (into (sorted-map) (for [e effs] [e (fx/why-chain result node e)]))}
                      (seq effs) (merge (fx/origin computed node))
                      (:declared r) (assoc :declared-in (:declared r))
                      ;; per arity, when they differ or the var has several (O12)
                      (seq (arity-nodes result fqn lang))
                      (assoc :arities (into (sorted-map-by #(compare (str %1) (str %2)))
                                            (for [an (arity-nodes result fqn lang)
                                                  :let [ae (sort (keys (get-in result [an :effects])))]]
                                              [(nth an 3) {:effects (vec ae)
                                                           :views (fx/views ae)
                                                           :why (into (sorted-map) (for [e ae] [e (fx/why-chain result an e)]))}])))
                      (:stale-override r) (assoc :stale-override (:stale-override r))
                      (:unpinned-override r) (assoc :unpinned-override true)
                      (:override-without-effects r) (assoc :override-without-effects true)
                      (:declared r)
                      (assoc :inferred (let [res (assoc-in result [node :effects] (:inferred r))]
                                         (into (sorted-map) (for [e (keys (:inferred r))] [e (fx/why-chain res node e)]))))
                      (:context-changed r) (assoc :context-changed (:context-changed r))
                      (:unpinned-context r) (assoc :unpinned-context true))))]
    (when (empty? entries)
      (throw (ex-info (str "no effect data for " fqn " (macro, or not defined in this snapshot)")
                      {:type :not-found :fqn fqn})))
    (cond-> {:fqn fqn :items (vec entries)}
      (seq again) (assoc :may-repeat (mapv #(dissoc % :fqn) again))
      pin (assoc :pin {:hash (:var/hash (first (var-versions ctx fqn)))
                       ;; one entry serves both languages: the union of their contexts, without
                       ;; the doubt a callee's own stale declaration adds
                       :context (into (sorted-map)
                                      (for [[callee effs] (apply merge-with into
                                                                 (for [lang [:clj :cljs] :let [node [:var fqn lang]] :when (get result node)]
                                                                   (fx/context graph result node)))
                                            :let [effs (disj effs fx/stale-declaration)] :when (seq effs)]
                                        [callee effs]))}))))

(defn- test-var? [fqn]
  (let [ns (namespace fqn)]
    (or (str/ends-with? ns "-test") (str/includes? ns ".test."))))

(defn- test-fqns
  "Vars that live in a test directory, or in a namespace named like a test."
  [{:keys [db fvs path-of]}]
  (set (for [[f fv] (d/q '[:find ?f ?fv :in $ [?fv ...] :where [?v :var/fv ?fv] [?v :var/fqn ?f]] db fvs)
             :when (or (test-var? f) (re-find #"(^|/)test/" (str (path-of fv))))]
         f)))

(defn origins
  "Where effects come into the project: the vars that introduce one themselves, and how
  many others inherit it from each, without the tests. :name is an effect (state/write);
  without it, all known effects, and the unknown/* ones only when asked for."
  [ctx {:keys [name] :as opts}]
  (let [wanted (some-> name (str/replace #"^:" "") keyword)
        test? (test-fqns ctx)
        {:keys [totals items]} (fx/origins (snapshot-effects ctx)
                                           (if wanted #{wanted} (complement fx/unknown?)) (complement test?))]
    (assoc (page items opts) :totals totals)))

(defn- retries-of
  "fx/retries as places in files, once for a .cljc call: [{:op :path :row :fqn :effects …}]."
  [{:keys [db fvs path-of] :as ctx}]
  (->> (fx/retries db fvs (snapshot-effects ctx))
       (group-by (juxt :fv :row :col))
       (map (fn [[[fv] g]]
              (cond-> (-> (first g) (dissoc :fv :lang :col) (assoc :path (path-of fv) :effects (apply merge (map :effects g))))
                (some :unclear? g) (assoc :unclear? true))))
       (sort-by (juxt :path :row))))

(defn retries
  "Places where a function with side effects is given to swap!, swap-vals!, alter or
  commute, which may run it more than once; without the tests. :unclear says in how many
  more the function can't be seen well enough to tell."
  [ctx opts]
  (let [all (remove #(or (re-find #"(^|/)test/" (str (:path %))) (some-> (:fqn %) test-var?)) (retries-of ctx))
        {hits true unclear false} (group-by (comp boolean seq :effects) all)]
    (assoc (page hits opts) :unclear (count unclear))))

(defn impact
  "Everything that can reach a var: transitive callers grouped by namespace, and the tests among them."
  [ctx {:keys [name ns] :as opts}]
  (let [r (callers ctx {:name name :ns ns :depth 50 :limit 100000})
        items (:items r)
        by-ns (into (sorted-map) (for [[n g] (group-by #(symbol (namespace (:fqn %))) items)]
                                   [n (count g)]))
        tests (->> items (filter #(test-var? (:fqn %))) (sort-by (juxt :depth (comp str :fqn))) (map :fqn) distinct vec)]
    (assoc (page (sort-by (juxt :depth (comp str :fqn)) items) opts)
           :fqn (:fqn r)
           :by-ns by-ns
           ;; nearest first; the full list can run to hundreds for a hub var
           :tests {:total (count tests) :items (vec (take (or (:limit opts) default-limit) tests))}
           :max-depth (reduce max 0 (map :depth items)))))

;;; ---------------------------------------------------------------- map keys

(defn- key-facts
  "The stored map-key facts of some functions, paths read back."
  [{:keys [db fvs]} fqns]
  (->> (d/q '[:find [?m ...] :in $ [?fv ...] [?f ...] :where [?m :mapkey/from-fqn ?f] [?m :mapkey/fv ?fv]]
            db fvs (vec fqns))
       (map #(update (d/pull db '[*] %) :mapkey/path edn/read-string))))

(defn- key-paths
  "Facts of one op → [{:path [k …] :lines [n …] :optional? true}]. :optional? when every
  site has a default. A path that only leads to a longer one is left out."
  [facts op]
  (let [by-path (group-by :mapkey/path (filter #(= op (:mapkey/op %)) facts))
        leads? (fn [p] (some #(and (> (count %) (count p)) (= p (subvec % 0 (count p)))) (keys by-path)))]
    (vec (for [[p g] (sort-by (comp pr-str key) by-path)
               :when (not (and (= :read op) (leads? p)))]
           (cond-> {:path p :lines (vec (sort (distinct (map :mapkey/row g))))}
             (every? :mapkey/default? g) (assoc :optional? true))))))

(defn- reads+adds [facts]
  (let [r (key-paths facts :read) a (key-paths facts :add)]
    (cond-> {} (seq r) (assoc :reads r) (seq a) (assoc :adds a))))

(def ^:private map-only-misses
  "Misses that show by themselves that the value is a map."
  #{:computed-key :select-keys :merge :merge-with :keys :vals :reduce-kv :update-keys :update-vals :dissoc})

(defn- arg-entry
  "One argument of one arity. callee-facts: {[fqn arg] facts} of the functions it is passed to."
  [[arity arg] facts callee-facts]
  (let [ra (reads+adds facts)
        misses (filter #(= :miss (:mapkey/op %)) facts)
        lines (fn [g] (vec (sort (distinct (map :mapkey/row g)))))
        passed (for [[[to to-arg path] g] (sort-by (comp pr-str key)
                                                   (group-by (juxt :mapkey/to :mapkey/to-arg :mapkey/path)
                                                             (filter #(= :passed-on (:mapkey/why %)) misses)))
                     :let [theirs (reads+adds (callee-facts [to to-arg]))]
                     ;; any value can be passed on: listed when it is known to be a map
                     :when (or (seq theirs) (and (empty? path) (seq ra)))]
                 (cond-> (merge {:to to :arg to-arg :lines (lines g)}
                                ;; one level: what the callee itself reads and adds
                                (update-vals theirs #(mapv (fn [e] (dissoc e :lines)) %)))
                   (seq path) (assoc :path path)))
        missed (for [[[why path] g] (sort-by (comp pr-str key)
                                             (group-by (juxt :mapkey/why :mapkey/path)
                                                       (remove #(= :passed-on (:mapkey/why %)) misses)))
                     :when (or (map-only-misses why)
                               (and (seq ra) (or (empty? path) (= :contains? why))))]
                 (cond-> {:why why :lines (lines g)} (seq path) (assoc :path path)))]
    (when (or (seq ra) (seq passed) (seq missed))
      (cond-> (merge {:arg arg} ra)
        (some :mapkey/on facts) (assoc :name (some :mapkey/on facts))
        arity (assoc :arity (sigs/decode-arity arity))
        (seq passed) (assoc :passed-on (vec passed))
        (seq missed) (assoc :missed (vec missed))))))

(defn map-keys
  "The map keys a function reads and adds, per argument, and on other maps in its body
  (:others), one item per file and language (clj-codegraph.mapkeys). Paths: [:user :id] is :id of the map under :user. What the
  analysis saw but couldn't follow is listed per argument: :passed-on (with what the
  callee itself reads and adds, one level) and :missed; :not-covered says the rest."
  [ctx {:keys [name ns]}]
  (let [fqn (resolved! ctx name ns)
        _ (when-not (var-exists? ctx fqn)
            (throw (ex-info (str "no definition in this snapshot: " fqn) {:type :not-found :fqn fqn})))
        facts (key-facts ctx [fqn])
        callees (distinct (keep :mapkey/to facts))
        theirs (when (seq callees) (group-by :mapkey/lang (filter :mapkey/arg (key-facts ctx callees))))
        entry (fn [[lang _] fs]
                (let [callee-facts (group-by (juxt :mapkey/from-fqn :mapkey/arg) (get theirs lang))
                      args (->> (filter :mapkey/arg fs)
                                (group-by (juxt :mapkey/from-arity :mapkey/arg))
                                (sort-by (fn [[[a i]]] [(or a 0) i]))
                                (keep (fn [[k g]] (arg-entry k g callee-facts))))
                      others (for [[on g] (sort-by key (group-by #(str (:mapkey/on %)) (remove :mapkey/arg fs)))
                                   :let [ra (reads+adds g)] :when (seq ra)]
                               (assoc ra :on on))]
                  {:args (vec args) :others (vec others)}))
        ;; a protocol method or multimethod has bodies in several files: one item per file
        fv-of #(get-in % [:mapkey/fv :db/id])
        entries (for [[[lang fv :as k] fs] (group-by (juxt :mapkey/lang fv-of) facts)]
                  [lang (assoc (entry k fs) :path ((:path-of ctx) fv))])]
    {:fqn fqn
     ;; a .cljc function that reads the same in both languages is one item
     :items (vec (sort-by (juxt :path (comp str :langs))
                          (for [[e g] (group-by second entries)
                                :when (or (seq (:args e)) (seq (:others e)))]
                            (assoc e :langs (vec (sort (map first g)))))))
     :not-covered mapkeys/not-covered}))

;;; ---------------------------------------------------------------- fact cards (O14)

(defn- short-why
  "A why-chain trimmed for a card: the var's first hop and the primitive."
  [chain]
  (if (> (count chain) 3) [(second chain) '… (last chain)] (vec (rest chain))))

(defn card
  "A var's fact card (design O14): effects with short why-chains, callers by namespace,
  project callees, and the nearest tests that reach it. Assembled from stored facts on
  every request, so it is always current for the snapshot."
  [ctx fqn]
  (let [fx (try (:items (effects ctx {:name (str fqn)})) (catch Exception _ nil))
        clj (or (first (filter #(= :clj (:lang %)) fx)) (first fx))
        same? (apply = (map :effects fx))
        cs (callers ctx {:name (str fqn) :limit 0})
        ce (callees ctx {:name (str fqn) :external true :limit 1000})
        project (->> (:items ce) (filter :in-snapshot) (map :fqn) distinct sort vec)
        imp (impact ctx {:name (str fqn) :limit 5})]
    (cond-> {:callers {:total (:total cs) :namespaces (count (:by-ns cs))
                       :top (vec (take 5 (sort-by (comp - val) (:by-ns cs))))}
             :callees {:project (vec (take 12 project)) :more (max 0 (- (count project) 12))
                       :external (count (remove :in-snapshot (:items ce)))}
             :tests (:tests imp)}
      clj (assoc :effects (:effects clj) :purity (fx/purity (:effects clj))
                 :why (into (sorted-map) (for [[e ch] (:why clj)] [e (short-why ch)])))
      (and clj (not same?)) (assoc :effects-by-lang (into {} (for [e fx] [(:lang e) (:effects e)]))))))

;;; ---------------------------------------------------------------- explore (M5, A/B arm B4)

(def ^:private stopwords
  #{"a" "an" "the" "how" "does" "do" "did" "what" "which" "where" "who" "why" "when" "is" "are" "was"
    "be" "in" "of" "to" "and" "or" "for" "with" "from" "by" "on" "at" "it" "its" "this" "that" "these"
    "those" "i" "we" "you" "can" "could" "should" "would" "use" "uses" "used" "using" "function"
    "functions" "fn" "fns" "var" "vars" "code" "call" "calls" "called" "get" "set" "find" "show" "me"
    "about" "work" "works" "there" "any" "all" "into" "out" "if" "not" "no" "so" "as"})

(defn- terms
  "Query → [identifier tokens, lower-case word terms] (identifier segments split on - _ . / ? ! >).
  Tokens in skip (already resolved to a var) give no word terms."
  [query & [skip]]
  (let [toks (vec (distinct (re-seq #"[A-Za-z*+!?<>=_][A-Za-z0-9*+!?<>=_\-./']*" (str query))))
        words (->> (remove (set skip) toks)
                   (mapcat #(str/split (str/lower-case %) #"[-_./?!>*<=']+"))
                   (remove #(or (< (count %) 3) (stopwords %)))
                   distinct vec)]
    [toks words]))

(defn- term-hit? [term seg]
  (or (= term seg)
      (and (>= (count term) 4) (>= (count seg) 4)
           (or (str/starts-with? seg term) (str/starts-with? term seg)))))

(defn- explore-hits
  "Ranked fqns: names that resolve exactly score highest; the project vars they call
  get 30 (the call-graph neighborhood comes first); then query words (weighted by rarity, IDF) matching name segments (3), namespace segments (1) and
  docstrings (1). Vars under test/ only when the query asks about tests."
  [{:keys [db fvs path-of] :as ctx} query limit]
  (let [[toks] (terms query)
        ;; identifier-shaped tokens (verify-edn, key/kid, lock!) name vars; a plain word
        ;; (check, vault) that happens to be a var name only counts a little
        ident? #(boolean (re-find #"[-/?!>*<=_0-9]" %))
        resolved (for [t toks :let [r (try (resolve-name ctx t nil) (catch Exception _ nil))]
                       f (cond (:fqn r) [(:fqn r)]
                               (and (:candidates r) (ident? t)) (take 3 (:candidates r))
                               :else [])
                       :when (var-exists? ctx f)]
                   [f (ident? t)])
        exact (set (map first (filter second resolved)))
        plain (set (map first (remove second resolved)))
        ;; an identifier that named a var has done its job: its pieces aren't search words
        words (second (terms query (for [t toks :when (and (ident? t)
                                                           (:fqn (try (resolve-name ctx t nil) (catch Exception _ nil))))]
                                     t)))
        want-tests? (some #{"test" "tests" "tested"} words)
        near (set (for [e exact c (direct-callees ctx e) :when (:in-snapshot c)] (:fqn c)))
        test-path? #(let [p (str %)] (or (str/starts-with? p "test/") (str/includes? p "/test/")))
        rows (->> (d/q '[:find ?f ?doc ?fv :in $ [?fv ...]
                         :where [?v :var/fv ?fv] [?v :var/fqn ?f] [?v :var/macro? false] [(get-else $ ?v :var/doc "") ?doc]]
                       db fvs)
                  (remove (fn [[f _ fv]] (and (not want-tests?) (not (exact f))
                                              (or (test-var? f) (test-path? (path-of fv)))))))
        feats (fn [[f doc]]
                {:segs (str/split (str/lower-case (name f)) #"[-_?!>*<=.]+")
                 :nsegs (str/split (str/lower-case (namespace f)) #"[-_.]+")
                 :ldoc (str/lower-case doc)})
        matches (fn [w {:keys [segs nsegs ldoc]}]
                  {:name (boolean (some #(term-hit? w %) segs))
                   :ns (boolean (some #(term-hit? w %) nsegs))
                   :doc (str/includes? ldoc w)})
        fs (into {} (map (juxt first feats)) rows)
        ;; rare words weigh more (IDF): "vault" in a vault library says little, "semaphore" a lot
        n (max 1 (count rows))
        idf (into {} (for [w words
                           :let [df (count (filter (fn [[_ ft]] (some true? (vals (matches w ft)))) fs))]]
                       [w (Math/log (/ (+ n 1.0) (+ df 1.0)))]))
        score (fn [[f]]
                (let [ft (fs f)]
                  (+ (cond (exact f) 100 (plain f) 4 :else 0)
                     (if (near f) 30 0)
                     (reduce + (for [w words :let [m (matches w ft)]]
                                 (* (idf w) (+ (if (:name m) 3 0) (if (:ns m) 1 0) (if (:doc m) 1 0))))))))]
    (->> rows
         (map (fn [r] [(first r) (score r)]))
         (filter #(pos? (second %)))
         (sort-by (fn [[f s]] [(- s) (count (str f)) (str f)]))
         (map first) distinct (take limit) vec)))

(defn- read-format
  "Lines of src numbered from row, in Claude Code's Read layout (right-aligned number, tab)."
  [src row]
  (->> (str/split-lines src)
       (map-indexed (fn [i l] (format "%6d\t%s" (+ row i) l)))
       (str/join "\n")))

(defn explore
  "One budgeted call for a question or a bag of names (design §8, A/B arm B4): the
  relevant vars' source in Read format grouped by file, the call paths among them,
  and per var its effects, callers and the nearest tests. Returns data and :text."
  [{:keys [db snap path-of] :as ctx} {:keys [query limit lines]}]
  (when (str/blank? (str query)) (throw (ex-info "explore needs :query" {:type :bad-request})))
  (let [limit (or limit 8) max-lines (or lines 400)
        hits (explore-hits ctx query limit)
        hitset (set hits)
        info (into {} (for [f hits
                            :let [v (or (first (filter #(= :clj (:var/lang %)) (var-versions ctx f)))
                                        (first (var-versions ctx f)))]]
                        [f {:path (path-of (get-in v [:var/fv :db/id])) :row (:var/row v)
                            :end-row (:var/end-row v) :source (:var/source v)
                            :card (card ctx f)}]))
        ;; source within the line budget, in rank order
        shown (loop [[f & more] hits used 0 acc #{}]
                (if-not f
                  acc
                  (let [n (inc (- (get-in info [f :end-row] 0) (get-in info [f :row] 0)))]
                    (if (and (get-in info [f :source]) (<= (+ used n) max-lines))
                      (recur more (+ used n) (conj acc f))
                      (recur more used acc)))))
        direct (into {} (for [f hits] [f (set (map :fqn (direct-callees ctx f)))]))
        paths (vec (concat
                    (for [a hits b (sort-by str (direct a)) :when (and (hitset b) (not= a b))] [a b])
                    (for [a hits m (sort-by str (direct a)) :when (and (not (hitset m)) (var-exists? ctx m))
                          b (sort-by str (set (map :fqn (direct-callees ctx m))))
                          :when (and (hitset b) (not= a b) (not ((direct a) b)))]
                      [a m b])))
        {:snap/keys [kind indexed-at] :as s}
        (d/pull db '[:snap/kind :snap/indexed-at {:snap/repo [:repo/path]}] [:snap/id snap])
        root (get-in s [:snap/repo :repo/path])
        stale? (memoize (fn [path] (and (= :worktree kind) root indexed-at
                                        (let [f (java.io.File. (str root "/" path))]
                                          (and (.exists f) (> (.lastModified f) indexed-at))))))
        by-file (->> hits (filter shown) (group-by #(get-in info [% :path])) (sort-by key))
        text (str "explore " (pr-str (str query)) " · snapshot " snap
                  " · " (count hits) " vars, source for " (count shown)
                  ". The spans below are the files' current text at this snapshot: no need to Read them"
                  " again to understand them (Claude Code still needs a Read before an Edit).\n"
                  (apply str
                         (for [[path fs] by-file]
                           (str "\n== " path (when (stale? path) "  [changed on disk after indexing]") "\n"
                                (str/join "\n      ⋯\n"
                                          (for [f (sort-by #(get-in info [% :row]) fs)]
                                            (read-format (get-in info [f :source]) (get-in info [f :row]))))
                                "\n")))
                  (when (seq paths)
                    (str "\nCall paths among these vars:\n"
                         (apply str (for [p paths] (str "  " (str/join " → " p) "\n")))))
                  "\nVars (rank order):\n"
                  (apply str
                         (for [f hits :let [{:keys [path row card]} (info f)]]
                           (str "  " f "  " path ":" row
                                (when-not (shown f) "  (source not shown: budget)") "\n"
                                "      effects " (pr-str (:effects card)) (when (:purity card) (str " (" (name (:purity card)) ")"))
                                " · callers " (get-in card [:callers :total])
                                " in " (get-in card [:callers :namespaces]) " ns"
                                " · tests " (get-in card [:tests :total])
                                (when-let [ts (seq (take 3 (get-in card [:tests :items])))]
                                  (str ": " (str/join ", " ts)))
                                "\n"))))]
    {:query query :snap snap
     :vars (vec (for [f hits] (merge {:fqn f :source-shown (boolean (shown f))}
                                     (select-keys (info f) [:path :row :end-row :card]))))
     :paths paths
     :text text}))

;;; ---------------------------------------------------------------- diff between snapshots

(defn- var-hashes
  "{[fqn lang] {:hash h :body b}} of the vars in a context's snapshot (macros included).
  :body is the name-independent hash used to detect renames and moves."
  [{:keys [db fvs]}]
  (into {} (map (fn [[f lang h b]] [[f lang] {:hash h :body (when (seq b) b)}]))
        (d/q '[:find ?f ?lang ?h ?b :in $ [?fv ...]
               :where [?v :var/fv ?fv] [?v :var/fqn ?f] [?v :var/lang ?lang] [?v :var/hash ?h]
               [(get-else $ ?v :var/body-hash "") ?b]]
             db fvs)))

(defn diff
  "What changed between two snapshots (design §6.5), var by var:
  added, removed, changed (same name, different source hash), renamed or moved
  (a removed var whose source hash reappears under a new name), changed files,
  and with :effects, vars whose transitive effects changed, including vars whose
  own code didn't change. ctx-a/ctx-b: query contexts with :effects delays."
  [ctx-a ctx-b {:keys [effects limit] :or {limit 200}}]
  (let [a (var-hashes ctx-a) b (var-hashes ctx-b)
        ->m (fn [[[f lang] _]] {:fqn f :lang lang})
        added (remove (fn [[k]] (contains? a k)) b)
        removed (remove (fn [[k]] (contains? b k)) a)
        changed (filter (fn [[k h]] (and (contains? a k) (not= (:hash h) (:hash (get a k))))) b)
        by-body (group-by (fn [[[_ lang] h]] [(:body h) lang]) (filter (comp :body val) added))
        renamed (vec (for [[[f lang] h] removed
                           :let [to (when (:body h) (first (get by-body [(:body h) lang])))]
                           :when to]
                       {:from f :to (ffirst to) :lang lang}))
        rn-from (set (map (juxt :from :lang) renamed))
        rn-to (set (map (juxt :to :lang) renamed))
        paths-a (into {} (map (fn [[fv p]] [p fv]) (:path-of ctx-a)))
        paths-b (into {} (map (fn [[fv p]] [p fv]) (:path-of ctx-b)))
        lim (fn [xs] (let [v (vec (sort-by (comp str :fqn) xs))] {:total (count v) :items (vec (take limit v))}))
        effects-diff
        (when effects
          (let [ra (:result (force (:effects ctx-a))) rb (:result (force (:effects ctx-b)))
                effs (fn [r k] (set (keys (get-in r [(into [:var] k) :effects]))))]
            (vec (for [[k _] b
                       :when (contains? a k)
                       :let [ea (effs ra k) eb (effs rb k)]
                       :when (not= ea eb)]
                   {:fqn (first k) :lang (second k)
                    :code-changed (not= (:hash (get a k)) (:hash (get b k)))
                    :gained (vec (sort (remove ea eb)))
                    :lost (vec (sort (remove eb ea)))}))))]
    (cond-> {:from (:snap ctx-a) :to (:snap ctx-b)
             :added (lim (map ->m (remove (fn [[[f lang]]] (rn-to [f lang])) added)))
             :removed (lim (map ->m (remove (fn [[[f lang]]] (rn-from [f lang])) removed)))
             :changed (lim (map ->m changed))
             :renamed {:total (count renamed) :items (vec (take limit renamed))}
             :files {:added (vec (sort (remove paths-a (keys paths-b))))
                     :removed (vec (sort (remove paths-b (keys paths-a))))
                     :changed (vec (sort (filter #(and (paths-a %) (not= (paths-a %) (paths-b %))) (keys paths-b))))}}
      effects (assoc :effects-changed {:total (count effects-diff)
                                       :items (vec (take limit (sort-by (comp str :fqn) effects-diff)))}))))

;;; ---------------------------------------------------------------- dispatch

(def ops
  {:def def* :source source :callers callers :callees callees :ns ns* :ns-deps ns-deps :find find* :q q
   :effects effects :origins origins :retries retries :impact impact :at at :explore explore :keys map-keys})
