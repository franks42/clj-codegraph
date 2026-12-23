(ns clj-codegraph.record
  "From a recorded run (resources/record/cg_recorder.clj) to the draft of a walk
  (docs/design/walkthroughs.md). Pure data work; bin/cg-record does the running.

  1. path:  the frames of one event → the open functions, outermost first.
  2. tree:  all events → which function called which, in time order.
  3. draft: the tree → steps. Small helpers don't get a step of their own, and a long
     run is cut to its heaviest functions: choosing better is for whoever writes the walk."
  (:require [clojure.string :as str]
            [edamame.core :as e]))

;;; ---------------------------------------------------------------- 1. frames

(defn- demunge [s] (clojure.lang.Compiler/demunge s))

(defn class-owner
  "{:ns :name :closure?} of a compiled class: a.b$f → a.b/f; a.b$f$fn__1 → a closure in
  a.b/f. :name is nil when the class doesn't say (a defmethod, a record's method)."
  [nss c]
  (let [[head & more] (str/split c #"\$")
        ns-of (fn [s] (let [n (symbol (demunge s))] (when (nss n) n)))]
    (if-let [n (ns-of head)]
      (let [f (first more)]
        (if (or (nil? f) (re-matches #"(fn|eval|reify)__?\d+.*|eval\d+" f))
          {:ns n :closure? true}
          {:ns n :name (symbol (demunge (str/replace f #"__\d+$" ""))) :closure? (boolean (next more))}))
      (let [i (str/last-index-of head ".")]
        (when-let [n (and i (ns-of (subs head 0 i)))] {:ns n :closure? true})))))

(defn- owner-at
  "The var whose definition covers line, in namespace n."
  [{:keys [vars]} n line]
  (some (fn [[fqn {:keys [row end-row]}]] (when (and (= (str n) (namespace fqn)) (<= row line end-row)) fqn)) vars))

(defn path
  "The open functions of one event, outermost first: [{:fqn :key :line :closure?}]. The
  frames one call leaves behind (invoke, invokeStatic) become one entry."
  [{:keys [nss vars] :as code} frames]
  (->> (partition-by #(if (= :call %) :call (first %)) frames)
       (remove #(= :call (first %)))
       (keep (fn [same]
               (let [[c method line] (last same)
                     {n :ns nm :name :keys [closure?]} (class-owner nss c)
                     named (when nm (symbol (str n) (str nm)))
                     fqn (if (contains? vars named) named (owner-at code n line))]
                 (when fqn
                   {:fqn fqn :line line :closure? closure? :key (if closure? [c (str/replace method "Static" "")] fqn)}))))
       vec))

;;; ---------------------------------------------------------------- 2. the tree of calls

(defn- add-node [{:keys [nodes] :as st} parent from-line node]
  (let [id (count nodes)]
    (-> st
        (update :nodes conj (assoc node :id id :parent parent :from-line from-line :children []))
        (cond-> parent (update-in [:nodes parent :children] conj id))
        (update :open conj id))))

(defn tree
  "Nodes [{:id :parent :children :fqn :closure? :lib? :via :from-line}] for the events of
  one thread. :from-line is the line in the parent where it was called."
  [{:keys [nss vars] :as code} var-classes events]
  (:nodes
   (reduce
    (fn [st {:keys [var lib? frames]}]
      (let [p (path code frames)
            ;; how many of the open functions are still the same ones
            same (count (take-while true? (map (fn [id x] (= (:key x) (:key (nth (:nodes st) id)))) (:open st) p)))
            st (update st :open #(vec (take same %)))
            st (reduce (fn [st [i x]]
                         (add-node st (peek (:open st)) (when (pos? i) (:line (nth p (dec i)))) (dissoc x :line)))
                       st (drop same (map-indexed vector p)))
            ;; a var can hold another function: (def sign (backend 'sign))
            impl (when-not lib?
                   (when-let [{n :ns nm :name :keys [closure?]} (class-owner nss (get var-classes var ""))]
                     (let [f (when (and nm (not closure?)) (symbol (str n) (str nm)))]
                       (when (and f (not= f var) (contains? vars f)) f))))]
        (add-node st (peek (:open st)) (:line (peek p))
                  (cond-> {:fqn (or impl var) :key (or impl var) :lib? (boolean lib?)} impl (assoc :via var)))))
    {:nodes [] :open []} events)))

;;; ---------------------------------------------------------------- 3. the draft

(defn- weights
  "Per node: how many different functions run in it, itself included."
  [nodes]
  (mapv count
        (reduce (fn [acc {:keys [id fqn children]}] (assoc acc id (into #{fqn} (mapcat acc) children)))
                (vec (repeat (count nodes) #{})) (rseq nodes))))

(defn- offset
  "Offset in source of a file position; the source starts at row, col."
  [source row col [r c]]
  (let [starts (into [0] (keep-indexed (fn [i ch] (when (= \newline ch) (inc i))) source))
        i (- r row)]
    (when (< -1 i (count starts)) (+ (starts i) (- c (if (zero? i) col 1))))))

(defn- forms-at
  "The spans [start end] of the lists in source that start on file line, outermost first."
  [{:keys [source row]} line]
  (let [form (try (e/parse-string source {:all true :read-cond :preserve :end-location true :location? seq?
                                          :auto-resolve (fn [a] (if (= :current a) 'current a)) :readers (fn [_] identity)})
                  (catch Exception _ nil))]
    (->> (tree-seq #(or (coll? %) (reader-conditional? %)) #(if (reader-conditional? %) (:form %) (seq %)) form)
         (keep #(when (seq? %) (meta %)))
         (filter #(= line (+ row (dec (:row %)))))
         (map (fn [{r :row c :col er :end-row ec :end-col}]
                [(offset source 1 1 [r c]) (offset source 1 1 [er ec])])))))

(defn snippet
  "The piece of a function's source that runs when it calls target on line: the call as
  the code graph has it, else the outermost list starting there, else the line. nil if
  the text comes earlier in the source too, where a reader would look first."
  [{:keys [source row col usages] :as v} line target]
  (when (and source line)
    (let [spans (concat (for [[to r c er ec] usages :when (and (= to target) (<= r line er))]
                          [(offset source row col [r c]) (offset source row col [er ec])])
                        (forms-at v line)
                        (when-let [s (offset source row col [line (if (= line row) col 1)])]
                          [[s (or (str/index-of source "\n" s) (count source))]]))]
      (some (fn [[s e]]
              (when (and s e (< s e))
                (let [text (str/trim (subs source s e))]
                  (when (and (seq text) (<= (count (str/split-lines text)) 8)
                             (= (str/index-of source text) (+ s (- (count (subs source s e)) (count (str/triml (subs source s e)))))))
                    text))))
            spans))))

(defn- collapse
  "A child called again and again from the same line counts once, with :times: the call
  in which most happened."
  [nodes weight children]
  (->> (group-by (fn [c] ((juxt :fqn :from-line :closure?) (nodes c))) children)
       vals
       (map (fn [g] [(apply max-key weight (reverse g)) (count g)]))
       (sort-by first)))

(defn- hop?
  "([x] (f x nil)): a call that only passes on to another arity of the same function."
  [nodes id]
  (let [{:keys [fqn closure? children]} (nodes id)
        child (some-> (first children) nodes)]
    (and (not closure?) (= 1 (count children)) (= fqn (:fqn child)) (not (:closure? child)))))

(defn- up [nodes id] (rest (take-while some? (iterate #(:parent (nodes %)) id))))

(defn- seen-closure?
  "A closure that runs on lines its own function, still open, has already shown."
  [nodes id]
  (let [{:keys [closure? fqn]} (nodes id)
        lines (fn [x] (set (map #(:from-line (nodes %)) (:children (nodes x)))))
        open (first (filter #(= fqn (:fqn (nodes %))) (up nodes id)))]
    (and closure? open (every? (lines open) (lines id)))))

(defn- calls-of
  "What to show below a node, in time order, looking through arity hops and closures
  already shown: [{:id :times :call-in}]."
  [nodes weight id]
  (mapcat (fn [[c n]]
            (cond (seen-closure? nodes c) (map #(update % :call-in (fn [x] (or x (:fqn (nodes c))))) (calls-of nodes weight c))
                  (hop? nodes c) (calls-of nodes weight c)
                  :else [{:id c :times n}]))
          (collapse nodes weight (:children (nodes id)))))

(defn- segments
  "The calls of one function, cut where it goes on after a chosen one: [[call …] …]. A
  segment that would hold nothing but the next chosen call isn't worth a step."
  [chosen calls]
  (let [cut (reduce (fn [acc {:keys [id] :as c}]
                      (let [acc (update acc (dec (count acc)) conj c)] (if (chosen id) (conj acc []) acc)))
                    [[]] calls)]
    (into [(first cut)]
          ;; its chosen call still has to be visited: keep it, marked as not a step
          (map #(cond-> % (every? (comp chosen :id) %) (with-meta {:silent? true})))
          (rest cut))))

(defn draft
  "Steps for a walk. code: {:nss #{ns} :vars {fqn {:row :end-row :col :source :usages}}};
  recording: what the recorder wrote. Returns {:steps :order :left-out :other-threads}."
  [code {:keys [events vars main-thread]} {:keys [max-steps] :or {max-steps 16}}]
  (let [nodes (tree code vars (filter #(= main-thread (:thread %)) events))
        weight (weights nodes)
        fqn-of #(:fqn (nodes %))
        lib? #(:lib? (nodes %))
        calls (memoize #(vec (calls-of nodes weight %)))
        below (fn below [id depth] ; every function at or below id: [id depth]
                (cons [id depth] (mapcat #(below (:id %) (inc depth)) (remove (comp lib? :id) (calls id)))))
        roots (->> (collapse nodes weight (map :id (filter #(and (nil? (:parent %)) (not (:lib? %))) nodes)))
                   (map first)
                   (mapv #(if (hop? nodes %) (recur (first (:children (nodes %)))) %)))
        candidates (vec (mapcat #(below % 0) roots))
        first-visit (reduce (fn [m [id]] (update m (fqn-of id) #(or % id))) {} candidates)
        helper? (fn [[id depth]]
                  (let [before (first-visit (fqn-of id))]
                    (and (pos? depth)
                         (or (= 1 (weight id))
                             ;; been there, and nothing new happens
                             (and (not= id before) (not (:closure? (nodes id))) (<= (weight id) (weight before)))))))
        worthy (vec (remove helper? candidates))
        focus (fn [owner cs]
                (->> cs
                     (keep (fn [{:keys [id]}]
                             (let [{:keys [from-line via fqn parent]} (nodes id)
                                   ;; called from a closure already shown: that line is in owner's source
                                   line (if (= (fqn-of owner) (fqn-of parent)) from-line nil)]
                               (snippet (get-in code [:vars (fqn-of owner)]) line (or via fqn)))))
                     distinct vec))
        own-focus (fn [id] ; a function that only runs a closure it was given
                    (vec (distinct (keep #(snippet (get-in code [:vars (fqn-of id)]) (:from-line (nodes %)) (fqn-of %))
                                         (:children (nodes id))))))
        graph-call? (fn [from to] (some #(= to (first %)) (get-in code [:vars from :usages])))
        steps-for
        (fn [chosen]
          (let [used (volatile! {})
                new-id (fn [id] (let [nm (name (fqn-of id)) n (get (vswap! used update nm (fnil inc 0)) nm)]
                                  (keyword (str nm (when (> n 1) (str "-" n))))))
                details (fn [cs]
                          (let [names (fn [pred] (->> cs (filter (comp pred :id)) (map (comp fqn-of :id)) distinct vec))
                                helpers (names #(not (or (chosen %) (lib? %)))) libs (names lib?)]
                            (cond-> {} (seq helpers) (assoc :helpers helpers) (seq libs) (assoc :libraries libs))))
                emit
                (fn emit [{:keys [id times call-in]} parent parent-fqn]
                  (let [{:keys [fqn closure? via]} (nodes id)
                        me (new-id id)
                        from (or call-in parent-fqn)
                        [entry & more] (segments chosen (calls id))
                        shown (focus id entry)
                        base (cond-> {:in fqn :title (name fqn)} parent (assoc :parent parent))
                        visit (fn [cs] (mapcat #(when (chosen (:id %)) (emit % me fqn)) cs))]
                    (concat
                     [(cond-> (assoc base :id me :focus (if (seq shown) shown (own-focus id)))
                        parent (assoc :move (cond (and closure? (some #(= fqn (fqn-of %)) (up nodes id))) :callback
                                                  (and (not closure?) (not via) (graph-call? from fqn)) :call
                                                  :else :dispatch))
                        (and parent call-in (not= call-in parent-fqn)) (assoc :call-in call-in)
                        (> (or times 1) 1) (assoc :times times)
                        true (merge (details entry)))]
                     (visit entry)
                     (mapcat (fn [cs]
                               (concat (when (and (seq cs) (not (:silent? (meta cs))))
                                         [(merge (assoc base :id (new-id id) :move :continue :focus (focus id cs)) (details cs))])
                                       (visit cs)))
                             more))))]
            (vec (mapcat #(emit {:id %} nil nil) roots))))
        [chosen steps]
        (loop [chosen (set (map first worthy))]
          (let [steps (steps-for chosen)
                inner (set (mapcat #(filter chosen (up nodes %)) chosen))
                lightest (->> worthy (filter (fn [[id depth]] (and (chosen id) (not (inner id)) (pos? depth))))
                              (map first) (sort-by weight) first)]
            (if (or (<= (count steps) max-steps) (nil? lightest)) [chosen steps] (recur (disj chosen lightest)))))
        start (first steps)]
    {:steps (cond-> steps
              (and start (not= (:in start) (:in (peek steps))))
              (conj {:id :return :in (:in start) :title (str "Back in " (:title start)) :move :return :parent (:id start)
                     :focus (vec (take-last 1 (:focus start)))}))
     :order (vec (distinct (map :fqn (remove :lib? nodes))))
     :left-out (- (count worthy) (count chosen))
     :other-threads (count (remove #(= main-thread (:thread %)) events))}))
