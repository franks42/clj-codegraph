(ns clj-codegraph.browse.model
  "What a person browsing a project sees, as plain data: the project's namespaces
  in layers, one namespace, one var, search results. No HTML here, so the web page
  and a later terminal version can share it.

  Every function takes `ask`, a (fn [op args] result) that runs one daemon
  operation against the snapshot being browsed. Runs in Babashka and on the JVM."
  (:require [clojure.string :as str]))

(def ^:private no-limit 1000000)

(defn- q [ask query & inputs]
  (:items (ask :q {:query query :inputs (vec inputs) :limit no-limit})))

(defn- by-str [xs] (sort-by str xs))

;;; ---------------------------------------------------------------- projects

(defn projects
  "The projects to choose from: [{:id :path}] for every indexed live worktree that
  keep? accepts. The id is the directory name, numbered when two share it."
  [ask keep?]
  (->> (ask :snapshots {})
       (filter #(= :worktree (:snap/kind %)))
       (keep #(get-in % [:snap/repo :repo/path]))
       distinct (filter keep?)
       (group-by #(last (str/split % #"/")))
       (mapcat (fn [[nm paths]]
                 (map-indexed (fn [i path] {:id (if (zero? i) nm (str nm "-" (inc i))) :path path}) (sort paths))))
       (sort-by :id) vec))

;;; ---------------------------------------------------------------- namespaces

(defn test-ns? [ns paths]
  (boolean (or (str/ends-with? (str ns) "-test")
               (str/includes? (str ns) ".test.")
               (and (seq paths) (every? #(re-find #"(^|/)test/" %) paths)))))

(defn- first-line [s] (some-> s str/trim str/split-lines first str/trim))

(defn- namespaces
  "{ns {:ns :paths :doc :vars :test?}} for the snapshot."
  [ask]
  (let [paths (q ask '[:find ?n ?p :in $ % ?snap
                       :where [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]
                       [?x :ns/fv ?fv] [?x :ns/name ?n]])
        docs (into {} (q ask '[:find ?n ?doc :in $ % ?snap
                               :where (in-snapshot ?snap ?fv) [?x :ns/fv ?fv] [?x :ns/name ?n] [?x :ns/doc ?doc]]))
        vars (frequencies (map second (q ask '[:find ?f ?n :in $ % ?snap
                                               :where (in-snapshot ?snap ?fv) [?v :var/fv ?fv]
                                               [?v :var/fqn ?f] [?v :var/ns ?n]])))]
    (into {} (for [[n g] (group-by first paths)
                   :let [ps (vec (sort (distinct (map second g))))]]
               [n {:ns n :paths ps :doc (first-line (docs n)) :vars (get vars n 0) :test? (test-ns? n ps)}]))))

(defn- dependencies
  "[[from to] ...], external targets included."
  [ask]
  (->> (q ask '[:find ?f ?t :in $ % ?snap
                :where (in-snapshot ?snap ?fv) [?d :nsdep/fv ?fv] [?d :nsdep/from ?f] [?d :nsdep/to ?t]])
       (remove (fn [[f t]] (= f t)))))

(defn layers
  "Dependency layers of a graph {node #{nodes it uses}}: 0 for a node that uses
  nothing, otherwise one above the highest node it uses. Edges that close a cycle
  don't count, so a cycle still gets a (then arbitrary) order."
  [uses]
  (letfn [(visit [[done active] n]
            (if (or (done n) (active n))
              [done active]
              (let [active' (conj active n)
                    targets (by-str (uses n))
                    done' (reduce (fn [d t] (first (visit [d active'] t))) done targets)
                    below (keep done' targets)]
                [(assoc done' n (if (seq below) (inc (apply max below)) 0)) active])))]
    (reduce (fn [done n] (first (visit [done #{}] n))) {} (by-str (keys uses)))))

(defn project
  "The whole project: code namespaces in layers, top (nothing below it depends on
  it) first, and test namespaces apart."
  [ask]
  (let [nss (namespaces ask)
        edges (filter (fn [[f t]] (and (nss f) (nss t))) (dependencies ask))
        uses (reduce (fn [m [f t]] (update m f (fnil conj #{}) t)) {} edges)
        used-by (reduce (fn [m [f t]] (update m t (fnil conj #{}) f)) {} edges)
        test? (comp :test? nss)
        code (remove test? (keys nss))
        level (layers (into {} (for [n code] [n (set (remove test? (uses n)))])))
        view (fn [n] (assoc (nss n)
                            :uses (vec (by-str (uses n)))
                            :used-by (vec (by-str (remove test? (used-by n))))
                            :tested-by (vec (by-str (filter test? (used-by n))))))]
    {:layers (vec (for [[l ns-names] (sort-by (comp - key) (group-by level code))]
                    {:level l :namespaces (mapv view (by-str ns-names))}))
     :tests (mapv view (by-str (filter test? (keys nss))))
     :totals {:namespaces (count code) :tests (count (filter test? (keys nss)))
              :vars (reduce + (map (comp :vars nss) code))}}))

;;; ---------------------------------------------------------------- effects, for people

(defn effect-summary
  "One word for a var, from its effect set: :pure, :effects (known side effects),
  :unknown (the analysis can't tell) or nil (a macro: no data)."
  [effects]
  (cond (nil? effects) nil
        (empty? effects) :pure
        (every? #(= "unknown" (namespace %)) effects) :unknown
        :else :effects))

(defn- effects-answer
  "The daemon's answer about a var's effects, or nil for one without effect data (macros)."
  [ask fqn]
  (try (ask :effects {:name (str fqn)})
       (catch Exception e
         (when-not (= :not-found (:type (ex-data e))) (throw e)))))

(defn- effects-of [ask fqn] (:items (effects-answer ask fqn)))

(defn- all-effects [entries]
  (when (seq entries) (vec (sort (distinct (mapcat :effects entries))))))

(defn- strip-arity
  "signet.vault/lookup:2 → signet.vault/lookup (chains name arities that way)."
  [sym]
  (if-let [[_ base] (re-matches #"(.+/.+?):(\d+|&)" (str sym))] (symbol base) sym))

(defn- known-in [project-vars sym]
  (let [s (strip-arity sym)] (when (project-vars s) s)))

(defn- origins-of
  "{effect {:by what-does-it-here :from [callees]}} over a var's languages: brought in by
  the var itself, inherited from what it calls, or both. nil when the daemon doesn't say:
  one started before 2026-12-23 sends effects without their origin."
  [entries]
  (when (every? #(or (empty? (:effects %)) (:introduces %)) entries)
    (let [in (or (apply merge (map :introduces entries)) {})
          from (apply merge-with into (map #(update-vals (:inherits %) set) entries))]
      (into {} (for [e (all-effects entries)]
                 [e (cond-> {} (in e) (assoc :by (in e)) (seq (get from e)) (assoc :from (by-str (get from e))))])))))

(defn retries-page
  "Functions with side effects given to swap! and its kin."
  [ask]
  (try (let [{:keys [items unclear]} (ask :retries {:limit no-limit})]
         {:items items :unclear unclear})
       (catch Exception e
         (throw (if (= :unknown-op (:type (ex-data e)))
                  (ex-info "the daemon is older than this page" {:type :old-daemon} e)
                  e)))))

(defn origins-page
  "Where side effects come into the project, per effect, the ones most others inherit first."
  [ask]
  (let [{:keys [items totals]} (try (ask :origins {:limit no-limit})
                                    (catch Exception e
                                      (throw (if (= :unknown-op (:type (ex-data e)))
                                               (ex-info "the daemon is older than this page" {:type :old-daemon} e)
                                               e))))
        by-effect (group-by :effect items)]
    {:effects (vec (for [[e t] (sort-by (comp - :introduce val) totals)]
                     (assoc t :effect e :vars (by-effect e))))}))

;;; ---------------------------------------------------------------- explanations

(def level-order ["101" "201" "301" "ai"])

(defn explanations
  "Stored explanations of a namespace or var, as {aspect {level item}}: per aspect
  (:overview, :thread) and level, the newest one written for the code as it is now,
  else the newest one at all (then :current? is false)."
  [ask kind target]
  (let [items (:items (ask :explain {:target-kind kind :target (str target)}))]
    (->> (group-by (juxt :expl/aspect :expl/level) items)
         (reduce (fn [m [[aspect level] xs]]
                   (let [x (or (first (filter :current? xs)) (first xs))]
                     (assoc-in m [aspect level]
                               {:key (:expl/key x) :text (:expl/text x) :author (:expl/author x)
                                :basis (:expl/basis x) :created-at (:expl/created-at x)
                                :current? (:current? x) :reviews (:reviews x)})))
                 {}))))

(defn- explained-vars
  "The vars of ns that have explanations in this repo."
  [ask ns]
  (set (map first (q ask '[:find ?t :in $ % ?snap ?ns
                           :where [?s :snap/id ?snap] [?s :snap/repo ?r] [?r :repo/path ?p]
                           [?e :expl/repo ?p] [?e :expl/target-kind :var] [?e :expl/target ?t]
                           [(namespace ?t) ?n] [(= ?n ?ns)]]
                     (str ns)))))

;;; ---------------------------------------------------------------- one namespace

(defn- vars-in [ask ns]
  (let [rows (q ask '[:find ?f ?p ?row ?private ?by ?lang ?doc :in $ % ?snap ?ns
                      :where [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]
                      [?v :var/fv ?fv] [?v :var/ns ?ns] [?v :var/fqn ?f] [?v :var/row ?row]
                      [(get-else $ ?v :var/private? false) ?private]
                      [(get-else $ ?v :var/defined-by :unknown) ?by] [?v :var/lang ?lang]
                      [(get-else $ ?v :var/doc "") ?doc]]
                ns)]
    (->> (group-by first rows)
         (map (fn [[fqn g]]
                ;; a declare before the definition isn't where the var lives
                (let [defs (or (seq (remove #(= "declare" (name (nth % 4))) g)) g)
                      [_ path row private? by] (first (sort-by (juxt second #(nth % 2)) defs))
                      doc (first (remove str/blank? (map #(nth % 6) g)))]
                  {:fqn fqn :name (symbol (name fqn)) :path path :row row :private? private?
                   :defined-by (symbol (name by)) :langs (vec (sort (distinct (map #(nth % 5) g))))
                   :doc (first-line doc)})))
         ;; a record's ->X and map->X say nothing the record itself doesn't
         (remove #(and ('#{defrecord deftype} (:defined-by %)) (re-find #"^(map)?->" (str (:name %)))))
         (sort-by (juxt :path :row)) vec)))

(defn namespace-page
  "One namespace: its neighbours on both sides and its vars in file order."
  [ask ns]
  (let [ns (symbol ns)
        info (ask :ns {:name (str ns) :limit 1})
        nss (namespaces ask)
        edges (dependencies ask)
        neighbours (fn [xs] (mapv nss (by-str (distinct xs))))
        out (distinct (for [[f t] edges :when (= f ns)] t))
        users (neighbours (for [[f t] edges :when (and (= t ns) (nss f))] f))
        vars (vars-in ask ns)
        fx (into {} (pmap (fn [{:keys [fqn]}] [fqn (effects-of ask fqn)]) vars))
        explained (explained-vars ask ns)]
    {:ns ns
     :doc (:doc info)
     :explanations (explanations ask :ns ns)
     :paths (:paths info)
     :uses (neighbours (filter nss out))
     :external (vec (by-str (remove nss out)))
     :used-by (vec (remove :test? users))
     :tested-by (vec (filter :test? users))
     :vars (mapv (fn [{:keys [fqn] :as v}]
                   (assoc v :effects (all-effects (fx fqn)) :origins (origins-of (fx fqn))
                          :summary (effect-summary (all-effects (fx fqn))) :explained? (contains? explained fqn)))
                 vars)}))

;;; ---------------------------------------------------------------- source with links

(defn- line-starts
  "Offset of the first character of each line."
  [s]
  (into [0] (keep-indexed (fn [i c] (when (= \newline c) (inc i))) s)))

(defn- name-at
  "The span [start end] of target's name at or just after offset, where a call's
  offset points at its open paren. nil if the text there is something else (code a
  macro produced, say), so a link never lands on the wrong word."
  [source offset target]
  (when (< -1 offset (count source))
    (let [m (re-matcher #"[(\s@#'`~]*([^\s()\[\]{}\"@;`~^,]+)" source)]
      (.region m (int offset) (int (count source)))
      (when (and (.lookingAt m)
                 (= (name target) (let [t (.group m 1) i (str/index-of t "/")]
                                    (if (and i (pos? i) (< (inc i) (count t))) (subs t (inc i)) t))))
        [(.start m 1) (.end m 1)]))))

(defn source-links
  "Spans of source that name a project var: [{:start :end :fqn}], in order, not
  overlapping. usages are [target row col] in file positions; the source starts at
  row, col of the file."
  [source row col usages]
  (let [starts (line-starts source)]
    (->> usages
         (keep (fn [[to r c]]
                 (let [line (- r row)]
                   (when (< -1 line (count starts))
                     (when-let [[s e] (name-at source (+ (starts line) (- c (if (zero? line) col 1))) to)]
                       {:start s :end e :fqn to})))))
         distinct
         (sort-by (juxt :start :end (comp str :fqn)))
         (reduce (fn [acc l] (if (and (seq acc) (< (:start l) (:end (peek acc)))) acc (conj acc l))) []))))

;;; ---------------------------------------------------------------- one var

(defn- project-vars [ask]
  (set (map first (q ask '[:find ?f :in $ % ?snap
                           :where (in-snapshot ?snap ?fv) [?v :var/fv ?fv] [?v :var/fqn ?f]]))))

(defn- usages-from
  "{path [[target row col] ...]} for the code of one var, methods included."
  [ask fqn]
  (->> (q ask '[:find ?p ?to ?row ?col :in $ % ?snap ?from
                :where [?u :usage/from-fqn ?from] [?u :usage/fv ?fv]
                [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]
                [?u :usage/to ?to] [?u :usage/row ?row] [?u :usage/col ?col]]
          fqn)
       (reduce (fn [m [p & u]] (update m p (fnil conj []) (vec u))) {})))

(defn- columns
  "{[path row] col} of a var's definitions."
  [ask fqn]
  (into {} (for [[p r c] (q ask '[:find ?p ?row ?col :in $ % ?snap ?f
                                  :where [?v :var/fqn ?f] [?v :var/fv ?fv]
                                  [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]
                                  [?v :var/row ?row] [?v :var/col ?col]]
                            fqn)]
             [[p r] c])))

(defn- group-callers
  "Call sites → [{:ns :test? :vars [{:fqn :sites [{:path :row}]}]}]; code before tests."
  [sites]
  (->> (group-by :ns sites)
       (map (fn [[ns g]]
              {:ns ns :test? (test-ns? ns (distinct (map :path g)))
               :vars (->> (group-by :from g)
                          (map (fn [[from ss]] {:fqn (when (symbol? from) from)
                                                :sites (vec (distinct (map #(select-keys % [:path :row]) ss)))}))
                          (sort-by (comp str :fqn)) vec)}))
       (sort-by (juxt :test? (comp str :ns))) vec))

(defn var-page
  "One var: definitions with linked source, methods, effects with their reasons,
  who uses it, what it uses, and the tests that reach it. file-lines is a
  (fn [path from-row to-row] text) on the project's files: the graph stores where a
  defmethod is, not its text."
  [ask file-lines fqn]
  (let [d (ask :def {:name (str fqn) :source true})
        fqn (:fqn d)
        pvars (project-vars ask)
        usages (update-vals (usages-from ask fqn) (fn [us] (filterv (fn [[to]] (and (pvars to) (not= to fqn))) us)))
        cols (columns ask fqn)
        sites (:items (ask :callers {:name (str fqn) :limit no-limit}))
        callees (:items (ask :callees {:name (str fqn) :external true :limit no-limit}))
        {fx :items again :may-repeat} (effects-answer ask fqn)
        linked (fn [path row col source] (source-links source row col (get usages path)))
        step (fn [sym] (let [k (known-in pvars sym)] (cond-> {:text (str sym)} (and k (not= k fqn)) (assoc :fqn k))))]
    {:fqn fqn
     :ns (symbol (namespace fqn))
     :name (symbol (name fqn))
     :explanations (explanations ask :var fqn)
     ;; one entry per place and text: a .cljc var is the same source for :clj and :cljs
     :definitions (vec (for [[[path row source] g] (sort-by (comp vec (partial take 2) key)
                                                            (group-by (juxt :path :row :source) (:items d)))
                             :let [i (first g)]]
                         {:path path :row row :langs (vec (sort (distinct (map :lang g))))
                          :defined-by (some-> (:defined-by i) name symbol)
                          :private? (boolean (:private? i))
                          :arglists (or (:arglists (:sig i)) [])
                          :doc (:doc i)
                          :source source
                          :links (linked path row (get cols [path row] 1) (str source))}))
     :methods (vec (for [{:keys [path row]} (distinct (map #(select-keys % [:path :row])
                                                           (filter #(= :defmethod (:kind %)) sites)))
                         :let [{from :row to :end-row} (:form (ask :at {:path path :line row}))
                               source (when from (file-lines path from to))]
                         :when source]
                     {:path path :row from :source source :links (linked path from 1 source)}))
     :effects (vec (for [e fx]
                     {:lang (:lang e) :declared? (= :declared (:source e)) :effects (:effects e)
                      :gained (get-in e [:context-changed :gained]) :in-doubt? (boolean (:context-changed e))
                      :why (vec (for [[k chain] (:why e)] {:effect k :chain (mapv step chain)
                                                           :by (get-in e [:introduces k]) :from (get-in e [:inherits k])}))}))
     :summary (effect-summary (all-effects fx))
     :origins (origins-of fx)
     :may-repeat again
     :callers {:total (count (remove #(= :defmethod (:kind %)) sites))
               :groups (group-callers (remove #(= :defmethod (:kind %)) sites))}
     :callees {:project (->> callees (filter :in-snapshot) (map :fqn) distinct by-str vec)
               :external (->> callees (remove :in-snapshot) (map :fqn) distinct by-str vec)}
     :tests (get-in d [:card :tests])}))

;;; ---------------------------------------------------------------- walks

(defn paint
  "Splits source into [{:start :end :kind}] covering all of it: :focus for the
  snippets in focus, :path for the first line and the snippets in path, :off for the
  rest. Returns {:spans :missing}, missing being the snippets that aren't there."
  [source focus path]
  (let [n (count source)
        kinds (object-array (repeat n :off))
        fill! (fn [kind snippet]
                (when-let [i (and (seq snippet) (str/index-of source snippet))]
                  (doseq [j (range i (+ i (count snippet)))] (aset kinds j kind))
                  true))]
    (doseq [j (range (or (str/index-of source "\n") n))] (aset kinds j :path))
    (run! #(fill! :path %) path)
    (let [missing (vec (remove #(fill! :focus %) focus))]
      {:missing missing
       :spans (->> (range n)
                   (partition-by #(aget kinds %))
                   (mapv (fn [is] {:start (first is) :end (inc (last is)) :kind (aget kinds (first is))})))})))

(defn- walk-definition
  "{:path :row :source :doc :links :calls} of a function on a walk, or nil if it's gone."
  [ask pvars fqn]
  (when-let [d (try (ask :def {:name (str fqn) :source true})
                    (catch Exception e
                      (when-not (= :not-found (:type (ex-data e))) (throw e))))]
    (let [{:keys [path row source doc]} (or (first (filter #(= :clj (:lang %)) (:items d))) (first (:items d)))
          used (get (usages-from ask fqn) path)]
      {:path path :row row :source (str source) :doc doc
       :calls (set (map first used))
       :links (source-links (str source) row (get (columns ask fqn) [path row] 1)
                            (filterv (fn [[to]] (and (pvars to) (not= to fqn))) used))})))

(defn- stack-of
  "The functions open at step i, outermost first: the chain of :parent steps."
  [steps by-id i]
  (loop [s (steps i) out ()]
    (let [out (cond-> out (:in s) (conj (:in s)))]
      (if-let [p (by-id (:parent s))] (recur p out) (vec out)))))

(defn- evidence
  "How we know that a walk gets to this step: :start, :same (goes on in a function
  already open), :graph (the code graph has the call), :recorded (only a recorded
  run shows it, as for a call through a protocol), :ran (the program, or the other side
  of an exchange, calls it, as in a recorded run) or :none. nil for a step without code."
  [{:keys [in parent call-in move calls]} by-id defs recorded]
  (let [caller (or call-in (:in (by-id parent)))]
    (cond (nil? in) nil
          (nil? move) :start
          (#{:next :message} move) (if (recorded in) :ran :none)
          (#{:continue :return :callback} move) :same
          (contains? (:calls (defs caller)) (or calls in)) (if calls (if (recorded in) :recorded :none) :graph)
          (recorded in) :recorded
          :else :none)))

(defn- puzzles
  "For every step, how far each goal of the walk has come: [{:id :name :status :change}].
  A step's :pieces {goal [status text]} says what moves; :status stays until then."
  [goals steps]
  (rest (reductions (fn [now {:keys [pieces]}]
                      (mapv (fn [{:keys [id] :as g}]
                              (if-let [[status change] (get pieces id)]
                                (assoc g :status status :change change)
                                (dissoc g :change)))
                            now))
                    (mapv #(assoc % :status :open) goals) steps)))

(defn- held
  "For every step, what each party has: [{:id :name :has :h :key}]. A step's :at {party n}
  points at the party's n-th recorded state, and :has {party [text]} replaces its list."
  [parties states steps]
  (rest (reductions (fn [now {:keys [at has]}]
                      (mapv (fn [{:keys [id] :as p}]
                              (cond-> p
                                (get has id) (assoc :has (get has id))
                                (get at id) (merge {:key nil :session nil} (get-in states [id (dec (get at id))]))))
                            now))
                    (vec parties) steps)))

(defn walk-page
  "A walk (see docs/design/walkthroughs.md) joined with the code as it is now: every
  step gets its source with the parts in focus and on the path marked, the open
  functions, and the evidence for it."
  [ask walk]
  (let [steps (vec (:steps walk))
        by-id (into {} (map (juxt :id identity)) steps)
        fns (vec (distinct (keep :in steps)))
        pvars (project-vars ask)
        defs (into {} (pmap (fn [f] [f (walk-definition ask pvars f)]) fns))
        recorded (set (get-in walk [:recorded :order]))
        path-of (update-vals (group-by :in steps) #(mapcat :focus %))
        p (project ask)
        ;; the parties of an exchange, as {:id :name}, or the namespaces of one operation
        lanes (or (:lanes walk) (vec (distinct (map (comp symbol namespace) fns))))
        puzzle (vec (puzzles (:goals walk) steps))
        parties (vec (held (filter #(get-in walk [:recorded :states (:id %)]) (:lanes walk)) (get-in walk [:recorded :states]) steps))]
    (assoc walk
           :lanes lanes
           :functions (count fns)
           :project p
           :steps (vec (map-indexed
                        (fn [i {:keys [in focus] :as s}]
                          (let [d (defs in) n (some-> in namespace symbol)]
                            (assoc s :number (inc i) :ns n
                                   :on (let [l (:lane s)] (cond (vector? l) l l [l] :else [n]))
                                   :puzzle (puzzle i) :parties (parties i)
                                   :stack (stack-of steps by-id i)
                                   :evidence (evidence s by-id defs recorded)
                                   :code (when d (merge (dissoc d :calls) (paint (:source d) focus (path-of in)))))))
                        steps)))))

;;; ---------------------------------------------------------------- search

(defn search
  "Namespaces and vars whose name contains text, then docstring matches."
  [ask text]
  (let [text (str/trim (str text))]
    (if (str/blank? text)
      {:text text :namespaces [] :vars [] :total 0}
      (let [needle (str/lower-case text)
            nss (filter #(str/includes? (str/lower-case (str (:ns %))) needle) (vals (namespaces ask)))
            found (ask :find {:text text :limit 200})]
        {:text text
         :namespaces (vec (sort-by (juxt :test? (comp str :ns)) nss))
         :vars (:items found)
         :total (:total found)}))))
