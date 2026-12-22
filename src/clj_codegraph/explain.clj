(ns clj-codegraph.explain
  "Explanations for people and agents (design O14; notes.md, 2026-12-21): prose about
  a namespace or a var at a reading level (\"101\" \"201\" \"301\", or \"ai\" for
  agents), stored in the graph database next to the code it describes.

  An explanation is immutable and keyed by its content (put-if-absent, design §6.3).
  It is pinned to the code it was written against: the var's source hash, or the
  namespace's file versions. When the code changes it is still shown, marked as
  written for an earlier version. Reviews (a panel of models, or a person) are
  separate records that point at one explanation."
  (:require [clj-codegraph.analyze :as an]
            [clj-codegraph.store :as store]
            [clojure.string :as str]
            [datalevin.core :as d]))

(def levels #{"101" "201" "301" "ai"})
(def aspects #{:overview :thread})
(def verdicts #{:correct :minor-issues :wrong})

(defn- repo-of [{:keys [db snap]}]
  (d/q '[:find ?p . :in $ ?id :where [?s :snap/id ?id] [?s :snap/repo ?r] [?r :repo/path ?p]] db snap))

(defn pin
  "What a target's explanation is pinned to in this snapshot, or nil if the
  target isn't in it: the var's source hashes, or the namespace's file blobs."
  [{:keys [db fvs]} kind target]
  (let [xs (case kind
             :var (d/q '[:find [?h ...] :in $ [?fv ...] ?f :where [?v :var/fqn ?f] [?v :var/fv ?fv] [?v :var/hash ?h]]
                       db fvs target)
             :ns (d/q '[:find [?b ...] :in $ [?fv ...] ?n :where [?x :ns/name ?n] [?x :ns/fv ?fv] [?fv :fv/blob ?b]]
                      db fvs target))]
    (when (seq xs) (str (name kind) ":" (str/join "," (sort xs))))))

(defn- bad [msg data] (throw (ex-info msg (assoc data :type :bad-request))))

(defn- item-tx [ctx repo now {:keys [target-kind target aspect level text author basis] :as item}]
  (let [kind (keyword target-kind)
        target (symbol (str target))
        aspect (keyword (or aspect :overview))]
    (when-not (#{:ns :var} kind) (bad "target-kind must be :ns or :var" {:item (dissoc item :text)}))
    (when-not (aspects aspect) (bad (str "aspect must be one of " aspects) {:target target}))
    (when-not (levels (str level)) (bad (str "level must be one of " levels) {:target target}))
    (when (str/blank? text) (bad "an explanation needs text" {:target target}))
    (when (str/blank? author) (bad "an explanation needs an author (who or which model wrote it)" {:target target}))
    (let [p (or (pin ctx kind target) (throw (ex-info (str "not in this snapshot: " target) {:type :not-found :target target})))
          k (an/sha256 (pr-str [repo kind target aspect (str level) p author text]))]
      (cond-> {:expl/key k :expl/repo repo :expl/target-kind kind :expl/target target :expl/aspect aspect
               :expl/level (str level) :expl/text text :expl/pin p :expl/author author :expl/created-at now}
        basis (assoc :expl/basis basis)))))

(defn add!
  "Store explanations for targets in this snapshot. Already stored ones (same
  content) are left as they are. Returns {:added n :existing n :keys [...]}."
  [conn ctx {:keys [items]}]
  (let [repo (repo-of ctx)
        txs (mapv #(item-tx ctx repo (store/now) %) items)
        existing (set (d/q '[:find [?k ...] :in $ [?k ...] :where [_ :expl/key ?k]] (:db ctx) (mapv :expl/key txs)))
        new (vec (distinct (remove #(existing (:expl/key %)) txs)))]
    (when (seq new) (store/commit! conn new))
    {:added (count new) :existing (count existing) :keys (mapv :expl/key txs)}))

(defn review!
  "Record a review of one explanation. Returns the review's key."
  [conn db {:keys [key author verdict notes]}]
  (let [e (or (d/q '[:find ?e . :in $ ?k :where [?e :expl/key ?k]] db key)
              (throw (ex-info (str "no such explanation: " key) {:type :not-found})))
        verdict (keyword verdict)]
    (when-not (verdicts verdict) (bad (str "verdict must be one of " verdicts) {}))
    (when (str/blank? author) (bad "a review needs an author" {}))
    (let [k (an/sha256 (pr-str [key author verdict notes]))]
      (store/commit! conn [(cond-> {:review/key k :review/expl e :review/author author :review/verdict verdict
                                    :review/created-at (store/now)}
                             notes (assoc :review/notes notes))])
      {:key k})))

(defn explanations
  "The explanations of a target in this snapshot's repo, newest first, each with
  :current? (written for the code as it is now) and its reviews."
  [{:keys [db] :as ctx} {:keys [target-kind target]}]
  (let [kind (keyword (or target-kind :var))
        target (symbol (str target))
        now-pin (pin ctx kind target)
        es (d/q '[:find [?e ...] :in $ ?repo ?kind ?t
                  :where [?e :expl/target ?t] [?e :expl/target-kind ?kind] [?e :expl/repo ?repo]]
                db (repo-of ctx) kind target)
        reviews (fn [e] (->> (d/q '[:find [?r ...] :in $ ?e :where [?r :review/expl ?e]] db e)
                             (map #(dissoc (d/pull db '[*] %) :db/id :review/expl))
                             (sort-by :review/created-at) vec))]
    {:target target :target-kind kind
     :items (->> es
                 (map (fn [e] (let [x (d/pull db '[*] e)]
                                (assoc (dissoc x :db/id :expl/repo) :current? (= now-pin (:expl/pin x)) :reviews (reviews e)))))
                 (sort-by (juxt (comp - :expl/created-at) :expl/level))
                 vec)}))
