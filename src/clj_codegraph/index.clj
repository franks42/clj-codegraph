(ns clj-codegraph.index
  "Index a commit or worktree snapshot: list entries, analyze only file
  versions not yet stored, commit them put-if-absent, then write the snapshot."
  (:require [clj-codegraph.analyze :as an]
            [clj-codegraph.git :as git]
            [clj-codegraph.normalize :as norm]
            [clj-codegraph.store :as store]
            [clojure.java.io :as io]
            [datalevin.core :as d]
            [taoensso.trove :as log]))

(defn- ms-since [t0] (Math/round (/ (- (System/nanoTime) t0) 1e6)))

(defn- config-dir [root]
  (let [d (io/file root ".clj-kondo")]
    (when (.isDirectory d) (str d))))

(defn- entry->fv-key
  "An entry's file version key: blob@path for ns-less files, else the blob."
  [present {:keys [path blob]}]
  (let [scoped (norm/fv-key blob path true)]
    (if (present scoped) scoped (norm/fv-key blob path false))))

(defn- index-snapshot*
  [conn {:keys [repo kind rev writer] :or {kind :commit rev "HEAD" writer "cli"}}]
  (let [t-start (System/nanoTime)
        job-id (str (random-uuid))
        root (git/repo-root repo)
        commit (when (= :commit kind) (git/resolve-commit root rev))
        snap-id (if (= :commit kind) (str "commit:" commit) (str "worktree:" root))
        _ (log/log! {:level :info :id ::job-started
                     :data {:job job-id :snap snap-id :repo root :kind kind}})
        t0 (System/nanoTime)
        entries (if (= :commit kind) (git/commit-entries root commit) (git/worktree-entries root))
        base (when (= :worktree kind) (store/snapshot-entries (d/db conn) snap-id))
        t-git (ms-since t0)
        candidate-keys (mapcat (fn [{:keys [path blob]}] [(norm/fv-key blob path false) (norm/fv-key blob path true)]) entries)
        present (store/existing-fv-keys (d/db conn) candidate-keys)
        missing (remove (fn [{:keys [path blob]}] (or (present (norm/fv-key blob path false)) (present (norm/fv-key blob path true)))) entries)
        t1 (System/nanoTime)
        contents (if (= :commit kind)
                   (let [by-blob (git/blob-contents root (distinct (map :blob missing)))]
                     (into {} (for [{:keys [path blob]} missing] [path (get by-blob blob)])))
                   (into {} (for [{:keys [path]} missing] [path (slurp (io/file root path))])))
        t-read (ms-since t1)
        t2 (System/nanoTime)
        analyzed (an/analyze-files contents (config-dir root))
        t-analyze (ms-since t2)
        t3 (System/nanoTime)
        blob-of (into {} (map (juxt :path :blob) missing))
        normalized (vec (for [[path a] analyzed] (norm/normalize-file path (blob-of path) a)))
        t-normalize (ms-since t3)
        t4 (System/nanoTime)
        added (store/put-file-versions! conn normalized)
        t-commit-fvs (ms-since t4)
        present2 (store/existing-fv-keys (d/db conn) candidate-keys)
        snap-entries (into {} (for [e entries] [(:path e) (entry->fv-key present2 e)]))
        parse-errors (count (filter #(= :parse-error (get-in % [:fv :fv/status])) normalized))
        stats {:snap snap-id :entries (count entries) :analyzed (count missing) :new-fvs added
               :reused (- (count entries) (count missing)) :parse-errors parse-errors
               :vars (reduce + (map (comp count :vars) normalized))
               :usages (reduce + (map (comp count :usages) normalized))
               :ms {:git t-git :read t-read :analyze t-analyze :normalize t-normalize :commit-fvs t-commit-fvs}}
        job {:id job-id :kind :index-snapshot :key snap-id :status :done :writer writer
             :started (- (store/now) (ms-since t-start)) :stats stats}
        t5 (System/nanoTime)
        snap-result (if (= :commit kind)
                      {:outcome (store/put-commit-snapshot! conn {:repo root :snap-id snap-id :commit commit
                                                                  :entries snap-entries :job job})}
                      (store/update-worktree-snapshot! conn {:repo root :snap-id snap-id :base base
                                                             :entries snap-entries :job job}))
        stats (-> stats
                  (assoc-in [:ms :commit-snapshot] (ms-since t5))
                  (assoc-in [:ms :total] (ms-since t-start))
                  (assoc :snapshot (:outcome snap-result)))]
    (log/log! {:level :info :id ::job-finished :data (assoc stats :job job-id)})
    stats))

(defn index-snapshot!
  "Options: :repo (path), :kind (:commit or :worktree), :rev (for commits, default HEAD),
  :writer (who asked; recorded in provenance). Returns a stats map.
  A failure is logged as ::job-failed (design §6.4) and rethrown."
  [conn opts]
  (try
    (index-snapshot* conn opts)
    (catch Exception e
      (log/log! {:level :error :id ::job-failed :error e
                 :data (select-keys opts [:repo :kind :rev :writer])})
      (throw e))))
