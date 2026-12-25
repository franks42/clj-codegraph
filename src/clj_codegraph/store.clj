(ns clj-codegraph.store
  "Datalevin store: schema, the single committer, put-if-absent file versions,
  snapshots (immutable commit snapshots; CAS-updated worktree snapshots), and
  provenance records (design §6.1, §6.3, §6.4)."
  (:require [clj-codegraph.lmdb :as lmdb]
            [datalevin.core :as d]
            [taoensso.trove :as log]))

(def schema
  {;; repositories and snapshots
   :repo/path        {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :snap/id          {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :snap/repo        {:db/valueType :db.type/ref}
   :snap/kind        {:db/valueType :db.type/keyword}
   :snap/commit      {:db/valueType :db.type/string}
   :snap/indexed-at  {:db/valueType :db.type/long}
   :entry/key        {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :entry/snap       {:db/valueType :db.type/ref}
   :entry/path       {:db/valueType :db.type/string}
   :entry/fv         {:db/valueType :db.type/ref}
   ;; file versions (immutable, content-addressed)
   :fv/key           {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :fv/blob          {:db/valueType :db.type/string}
   :fv/lang          {:db/valueType :db.type/keyword}
   :fv/status        {:db/valueType :db.type/keyword}
   :fv/parse-error   {:db/valueType :db.type/string}
   :fv/findings      {:db/valueType :db.type/long}
   :fv/indexed-at    {:db/valueType :db.type/long}
   ;; namespace dependencies (requires, with alias) inside one file version
   :nsdep/fv         {:db/valueType :db.type/ref}
   :nsdep/from       {:db/valueType :db.type/symbol}
   :nsdep/to         {:db/valueType :db.type/symbol}
   :nsdep/alias      {:db/valueType :db.type/symbol}
   :nsdep/lang       {:db/valueType :db.type/keyword}
   :nsdep/row        {:db/valueType :db.type/long}
   ;; namespaces and var versions
   :ns/key           {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :ns/name          {:db/valueType :db.type/symbol}
   :ns/fv            {:db/valueType :db.type/ref}
   :ns/lang          {:db/valueType :db.type/keyword}
   :ns/doc           {:db/valueType :db.type/string}
   :ns/row           {:db/valueType :db.type/long}
   :ns/col           {:db/valueType :db.type/long}
   :ns/end-row       {:db/valueType :db.type/long}
   :ns/end-col       {:db/valueType :db.type/long}
   :var/key          {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :var/fqn          {:db/valueType :db.type/symbol}
   :var/ns           {:db/valueType :db.type/symbol}
   :var/name         {:db/valueType :db.type/symbol}
   :var/fv           {:db/valueType :db.type/ref}
   :var/lang         {:db/valueType :db.type/keyword}
   :var/row          {:db/valueType :db.type/long}
   :var/col          {:db/valueType :db.type/long}
   :var/end-row      {:db/valueType :db.type/long}
   :var/end-col      {:db/valueType :db.type/long}
   :var/defined-by   {:db/valueType :db.type/symbol}
   :var/private?     {:db/valueType :db.type/boolean}
   :var/macro?       {:db/valueType :db.type/boolean}
   :var/value-def?   {:db/valueType :db.type/boolean}
   :var/value-literal? {:db/valueType :db.type/boolean}
   :var/test?        {:db/valueType :db.type/boolean}
   :var/deprecated?  {:db/valueType :db.type/boolean}
   :var/fixed-arities {:db/valueType :db.type/long :db/cardinality :db.cardinality/many}
   :var/varargs-min  {:db/valueType :db.type/long}
   :var/doc          {:db/valueType :db.type/string :db/fulltext true}
   :var/source       {:db/valueType :db.type/string}
   :var/hash         {:db/valueType :db.type/string}
   :var/body-hash    {:db/valueType :db.type/string}
   ;; type information per arity, EDN (design O11; clj-codegraph.sigs)
   :var/sig          {:db/valueType :db.type/string}
   ;; usages (one per reference site, inside one file version)
   :usage/fv         {:db/valueType :db.type/ref}
   :usage/to         {:db/valueType :db.type/symbol}
   :usage/kind       {:db/valueType :db.type/keyword}
   :usage/arity      {:db/valueType :db.type/long}
   :usage/lang       {:db/valueType :db.type/keyword}
   :usage/from-ns    {:db/valueType :db.type/symbol}
   :usage/from-fqn   {:db/valueType :db.type/symbol}
   :usage/from-var   {:db/valueType :db.type/ref}
   ;; arity body of a multi-arity owner: param count, -1 = varargs (O12)
   :usage/from-arity {:db/valueType :db.type/long}
   :usage/owner-kind {:db/valueType :db.type/keyword}
   :usage/unresolved? {:db/valueType :db.type/boolean}
   :usage/delay-force? {:db/valueType :db.type/boolean}
   ;; a write to, or the making of, an object that never leaves the function (P0-b, clj-codegraph.fresh)
   :usage/local-only? {:db/valueType :db.type/boolean}
   ;; a call that a literal argument makes pure, (format "%02x" b) (clj-codegraph.params)
   :usage/pure-literal? {:db/valueType :db.type/boolean}
   ;; a call whose value is thrown away; only recorded for core/result-reads-state? (clj-codegraph.results)
   :usage/discarded? {:db/valueType :db.type/boolean}
   ;; inside a function that swap! and its kin may run more than once: "swap! row col" of
   ;; that call (clj-codegraph.retries); :usage/retry-unclear? on the swap! call itself
   :usage/retry      {:db/valueType :db.type/string}
   :usage/retry-unclear? {:db/valueType :db.type/boolean}
   :usage/row        {:db/valueType :db.type/long}
   :usage/col        {:db/valueType :db.type/long}
   :usage/end-row    {:db/valueType :db.type/long}
   :usage/end-col    {:db/valueType :db.type/long}
   :var/declared-effects {:db/valueType :db.type/string}
   :var/dynamic?     {:db/valueType :db.type/boolean}
   ;; interop calls inside one file version
   :interop/fv       {:db/valueType :db.type/ref}
   :interop/kind     {:db/valueType :db.type/keyword}
   :interop/class    {:db/valueType :db.type/string}
   :interop/method   {:db/valueType :db.type/string}
   :interop/lang     {:db/valueType :db.type/keyword}
   :interop/row      {:db/valueType :db.type/long}
   :interop/col      {:db/valueType :db.type/long}
   :interop/owner-kind {:db/valueType :db.type/keyword}
   :interop/from-fqn {:db/valueType :db.type/symbol}
   :interop/from-arity {:db/valueType :db.type/long}
   :interop/local-only? {:db/valueType :db.type/boolean}
   :interop/retry    {:db/valueType :db.type/string}
   ;; :unknown/param evidence inside one file version
   :param/fv         {:db/valueType :db.type/ref}
   :param/name       {:db/valueType :db.type/symbol}
   :param/rule       {:db/valueType :db.type/long}
   :param/lang       {:db/valueType :db.type/keyword}
   :param/retry      {:db/valueType :db.type/string}
   :param/row        {:db/valueType :db.type/long}
   :param/col        {:db/valueType :db.type/long}
   :param/owner-kind {:db/valueType :db.type/keyword}
   :param/from-fqn   {:db/valueType :db.type/symbol}
   :param/from-arity {:db/valueType :db.type/long}
   ;; map keys read and added inside one file version (clj-codegraph.mapkeys)
   :mapkey/fv        {:db/valueType :db.type/ref}
   :mapkey/op        {:db/valueType :db.type/keyword} ; :read, :add or :miss
   :mapkey/lang      {:db/valueType :db.type/keyword}
   :mapkey/key       {:db/valueType :db.type/string}  ; the last key of the path, as EDN
   :mapkey/path      {:db/valueType :db.type/string}  ; the whole path, an EDN vector
   :mapkey/arg       {:db/valueType :db.type/long}    ; argument position; absent for any other map
   :mapkey/on        {:db/valueType :db.type/string}  ; the argument's name, or the other map's text
   :mapkey/default?  {:db/valueType :db.type/boolean}
   :mapkey/why       {:db/valueType :db.type/keyword} ; of a :miss
   :mapkey/to        {:db/valueType :db.type/symbol}  ; :passed-on: the function it goes to
   :mapkey/to-arg    {:db/valueType :db.type/long}
   :mapkey/row       {:db/valueType :db.type/long}
   :mapkey/col       {:db/valueType :db.type/long}
   :mapkey/owner-kind {:db/valueType :db.type/keyword}
   :mapkey/from-fqn  {:db/valueType :db.type/symbol}
   :mapkey/from-arity {:db/valueType :db.type/long}
   ;; top-level forms
   :form/key         {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :form/fv          {:db/valueType :db.type/ref}
   :form/index       {:db/valueType :db.type/long}
   :form/kind        {:db/valueType :db.type/keyword}
   :form/hash        {:db/valueType :db.type/string}
   :form/source      {:db/valueType :db.type/string}
   :form/row         {:db/valueType :db.type/long}
   :form/col         {:db/valueType :db.type/long}
   :form/end-row     {:db/valueType :db.type/long}
   :form/end-col     {:db/valueType :db.type/long}
   ;; provenance (design §6.3/§6.4): jobs and writes to refs
   :job/id           {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :job/kind         {:db/valueType :db.type/keyword}
   :job/key          {:db/valueType :db.type/string}
   :job/status       {:db/valueType :db.type/keyword}
   :job/writer       {:db/valueType :db.type/string}
   :job/started      {:db/valueType :db.type/long}
   :job/finished     {:db/valueType :db.type/long}
   :job/stats        {:db/valueType :db.type/string}
   :write/id         {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :write/ref        {:db/valueType :db.type/string}
   :write/writer     {:db/valueType :db.type/string}
   :write/base       {:db/valueType :db.type/string}
   :write/outcome    {:db/valueType :db.type/keyword}
   :write/changes    {:db/valueType :db.type/long}
   :write/at         {:db/valueType :db.type/long}
   :write/job        {:db/valueType :db.type/ref}
   ;; explanations (clj-codegraph.explain): immutable, keyed by content, pinned to code
   :expl/key         {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :expl/repo        {:db/valueType :db.type/string}
   :expl/target-kind {:db/valueType :db.type/keyword}
   :expl/target      {:db/valueType :db.type/symbol}
   :expl/aspect      {:db/valueType :db.type/keyword}
   :expl/level       {:db/valueType :db.type/string}
   :expl/text        {:db/valueType :db.type/string}
   :expl/pin         {:db/valueType :db.type/string}
   :expl/author      {:db/valueType :db.type/string}
   :expl/basis       {:db/valueType :db.type/string}
   :expl/created-at  {:db/valueType :db.type/long}
   :review/key       {:db/valueType :db.type/string :db/unique :db.unique/identity}
   :review/expl      {:db/valueType :db.type/ref}
   :review/author    {:db/valueType :db.type/string}
   :review/verdict   {:db/valueType :db.type/keyword}
   :review/notes     {:db/valueType :db.type/string}
   :review/created-at {:db/valueType :db.type/long}})

(defn open [dir] (d/get-conn (lmdb/prepare! dir) schema))
(defn close [conn] (d/close conn))
(defn now [] (System/currentTimeMillis))

;;; The single committer. In M1 this is a lock; M4 puts the daemon's queue in front of it.

(defonce ^:private committer (Object.))

(defn commit! [conn tx-data]
  (locking committer
    (d/transact! conn tx-data)))

(defn writable?
  "Can the database still be written? Tries an empty write, up to 3 times. Reads aren't
  enough: they can go on working when LMDB's semaphore is gone (clj-codegraph.lmdb)."
  [conn]
  (loop [attempt 1]
    (cond (try (commit! conn []) true (catch Throwable _ false)) true
          (< attempt 3) (do (Thread/sleep 200) (recur (inc attempt)))
          :else false)))

;;; File versions: put-if-absent

(defn existing-fv-keys [db ks]
  (if (empty? ks)
    #{}
    (set (d/q '[:find [?k ...] :in $ [?k ...] :where [_ :fv/key ?k]] db (vec ks)))))

(defn fv-tx
  "Tx data for one normalized file version; tempids are the entity keys."
  [{:keys [fv nss nsdeps vars forms usages interops params mapkeys]}]
  (let [fid (str "fv:" (:fv/key fv))]
    (concat
     [(assoc fv :db/id fid :fv/indexed-at (now))]
     (for [n nss] (assoc n :ns/fv fid))
     (for [n nsdeps] (assoc n :nsdep/fv fid))
     (for [i interops] (assoc i :interop/fv fid))
     (for [p params] (assoc p :param/fv fid))
     (for [m mapkeys] (assoc m :mapkey/fv fid))
     (for [v vars] (assoc v :db/id (:var/key v) :var/fv fid))
     (for [f forms] (assoc f :form/fv fid))
     ;; :usage/from-var holds the var's key, which is also its tempid in this tx
     (for [u usages] (assoc u :usage/fv fid)))))

(defn put-file-versions!
  "Commit file versions not already present (checked again under the committer)."
  [conn normalized]
  (locking committer
    (let [present (existing-fv-keys (d/db conn) (map (comp :fv/key :fv) normalized))
          todo (remove #(present (get-in % [:fv :fv/key])) normalized)]
      (doseq [batch (partition-all 25 todo)]
        (d/transact! conn (vec (mapcat fv-tx batch))))
      (count todo))))

;;; Snapshots

(defn snapshot-entries
  "{path fv-key} of a snapshot, or nil if it doesn't exist."
  [db snap-id]
  (when (d/q '[:find ?s . :in $ ?id :where [?s :snap/id ?id]] db snap-id)
    (into {} (d/q '[:find ?p ?k :in $ ?id
                    :where [?s :snap/id ?id] [?e :entry/snap ?s] [?e :entry/path ?p]
                    [?e :entry/fv ?fv] [?fv :fv/key ?k]]
                  db snap-id))))

(defn- entry-key [snap-id path] (str snap-id "|" path))

(defn- job-tx [job]
  (cond-> {:db/id "job"
           :job/id (:id job)
           :job/kind (:kind job)
           :job/key (:key job)
           :job/status (:status job)
           :job/writer (:writer job)
           :job/started (:started job)
           :job/finished (now)}
    (:stats job) (assoc :job/stats (pr-str (:stats job)))))

(defn put-commit-snapshot!
  "Write an immutable commit snapshot; a no-op if it exists. Returns :created, :exists,
  or :reanalyzed: a commit's paths never change, but a newer analyzer gives its files
  new file-version keys, and the snapshot is re-pointed to them."
  [conn {:keys [repo snap-id commit entries job]}]
  (locking committer
    (if-let [current (snapshot-entries (d/db conn) snap-id)]
      (if (= current entries)
        (do (d/transact! conn [(job-tx job)]) ; every job leaves a record (§6.4)
            :exists)
        (do (when (not= (set (keys current)) (set (keys entries)))
              (throw (ex-info "commit snapshot paths changed" {:snap snap-id})))
            (d/transact! conn
                         (concat [{:db/id "snap" :snap/id snap-id :snap/indexed-at (now)} ; new version: caches refresh
                                  (job-tx job)]
                                 (for [[path fk] entries :when (not= fk (current path))]
                                   {:entry/key (entry-key snap-id path) :entry/snap "snap"
                                    :entry/path path :entry/fv [:fv/key fk]})))
            :reanalyzed))
      (do (d/transact! conn
                       (concat [{:db/id "repo" :repo/path repo}
                                {:db/id "snap" :snap/id snap-id :snap/kind :commit :snap/commit commit
                                 :snap/repo "repo" :snap/indexed-at (now)}
                                (job-tx job)]
                               (for [[path fk] entries]
                                 {:entry/key (entry-key snap-id path) :entry/snap "snap"
                                  :entry/path path :entry/fv [:fv/key fk]})))
          :created))))

(defn update-worktree-snapshot!
  "CAS update of a worktree snapshot (a ref, design §6.3): applies the new
  {path fv-key} only if the current entries still equal `base` (what the
  writer read). Returns {:outcome :committed|:conflict ...}. Every attempt
  leaves a write record."
  [conn {:keys [repo snap-id base entries job]}]
  (locking committer
    (let [write-id (str (random-uuid))
          base-hash (str (hash base))
          result
          (d/with-transaction [cn conn]
            (let [current (or (snapshot-entries (d/db cn) snap-id) {})]
              (if (not= current (or base {}))
                (do (d/abort-transact cn)
                    {:outcome :conflict :current-size (count current)})
                (let [removed (remove (set (keys entries)) (keys current))
                      changed (filter (fn [[p fk]] (not= fk (get current p))) entries)]
                  (d/transact! cn
                               (concat [{:db/id "repo" :repo/path repo}
                                        {:db/id "snap" :snap/id snap-id :snap/kind :worktree
                                         :snap/repo "repo" :snap/indexed-at (now)}
                                        (job-tx job)
                                        {:write/id write-id :write/ref snap-id :write/writer (:writer job)
                                         :write/base base-hash :write/outcome :committed
                                         :write/changes (+ (count removed) (count changed))
                                         :write/at (now) :write/job "job"}]
                                       (for [p removed] [:db/retractEntity [:entry/key (entry-key snap-id p)]])
                                       (for [[p fk] changed]
                                         {:entry/key (entry-key snap-id p) :entry/snap "snap"
                                          :entry/path p :entry/fv [:fv/key fk]})))
                  {:outcome :committed :removed (count removed) :changed (count changed)}))))]
      (when (= :conflict (:outcome result))
        ;; record the failed attempt outside the aborted transaction
        (d/transact! conn [{:write/id write-id :write/ref snap-id :write/writer (:writer job)
                            :write/base base-hash :write/outcome :conflict :write/changes 0 :write/at (now)}]))
      (log/log! {:level :info :id ::worktree-write
                 :data (assoc result :snap snap-id :write-id write-id)})
      result)))

;;; Small read helpers used by the CLI and tests

(defn stats [db]
  (into {} (for [[label attr] [[:snapshots :snap/id] [:file-versions :fv/key] [:namespaces :ns/key]
                               [:vars :var/key] [:usages :usage/to] [:forms :form/key] [:jobs :job/id]
                               [:writes :write/id]]]
             [label (or (d/q [:find '(count ?e) '. :where ['?e attr '_]] db) 0)])))

(defn snapshot-ids [db]
  (sort (d/q '[:find [?id ...] :where [_ :snap/id ?id]] db)))

(defn fv-set
  "Entity ids of the file versions in a snapshot."
  [db snap-id]
  (vec (d/q '[:find [?fv ...] :in $ ?id :where [?s :snap/id ?id] [?e :entry/snap ?s] [?e :entry/fv ?fv]]
            db snap-id)))

(defn resolve-var
  "Var versions for a FQN within a snapshot (one per :lang)."
  [db snap-id fqn]
  (let [fvs (fv-set db snap-id)]
    (->> (d/q '[:find [?v ...] :in $ [?fv ...] ?fqn :where [?v :var/fqn ?fqn] [?v :var/fv ?fv]]
              db fvs fqn)
         (map #(d/pull db '[* {:var/fv [:fv/key]}] %)))))

(defn callers
  "Usages pointing at fqn within a snapshot: [{:from :path :row :kind}]."
  [db snap-id fqn]
  (->> (d/q '[:find ?from ?path ?row ?kind
              :in $ ?id ?to
              :where [?s :snap/id ?id] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?path]
              [?u :usage/to ?to] [?u :usage/fv ?fv] [?u :usage/kind ?kind]
              [(get-else $ ?u :usage/from-fqn :load) ?from] [(get-else $ ?u :usage/row 0) ?row]]
            db snap-id fqn)
       (map #(zipmap [:from :path :row :kind] %))
       (sort-by (juxt :path :row))))

(defn describe-snapshot [db snap-id]
  (let [e (d/pull db '[:snap/id :snap/kind :snap/commit :snap/indexed-at {:snap/repo [:repo/path]}] [:snap/id snap-id])]
    (assoc e :entries (count (fv-set db snap-id)))))
