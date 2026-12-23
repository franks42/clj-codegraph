(ns measure
  "Effect-analysis measurements for P0 (docs/design/klara-lessons.md). A bb client of the daemon.
    bb tools/effects/measure.clj snapshot OUT.edn     effects of every candidate var in the 3 test repos
    bb tools/effects/measure.clj report OUT.edn [BEFORE.edn]
                                                      distribution, signet docstring check, changes
    bb tools/effects/measure.clj s4 OUT.edn           S4 labels scored against OUT.edn
    bb tools/effects/measure.clj keys [N SEED]        map keys: coverage, and N random functions to check by hand
  Candidates: non-test, non-macro :clj vars of each repo's latest commit snapshot (as in tools/s4/sheet.clj)."
  (:require [clojure.edn :as edn]
            [clojure.pprint :as pp]
            [clojure.string :as str])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

(def home (System/getProperty "user.home"))
(def repos ["signet" "bb-mcp-server" "stroopwafel"])

(defn socket-path [] (or (System/getenv "CG_SOCKET") (str home "/.clj-codegraph/cg.sock")))

(defn call [req]
  (with-open [ch (SocketChannel/open (UnixDomainSocketAddress/of ^String (socket-path)))]
    (let [w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
          r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
      (.println w (pr-str (assoc req :req-id (str (random-uuid)) :client "measure" :timeout-ms 120000)))
      (.flush w)
      (let [resp (edn/read-string (.readLine r))]
        (if (contains? resp :ok) (:ok resp) (throw (ex-info (str (:error resp)) resp)))))))

(defn commit-snap [repo]
  (let [root (str home "/Development/" repo)]
    (->> (call {:op :snapshots})
         (filter #(and (= :commit (:snap/kind %)) (= root (get-in % [:snap/repo :repo/path]))))
         (sort-by :snap/indexed-at) last)))

(defn candidates [snap]
  (->> (call {:op :q :snap snap
              :args {:limit 100000
                     :query (str "[:find ?f ?p ?doc :in $ % ?snap "
                                 ":where (in-snapshot ?snap ?fv) [?v :var/fv ?fv] [?v :var/fqn ?f] "
                                 "[?v :var/lang :clj] [?v :var/macro? false] "
                                 "[(get-else $ ?v :var/test? false) ?t] [(= ?t false)] "
                                 "[(get-else $ ?v :var/doc \"\") ?doc] "
                                 "[?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]]")}})
       :items
       (remove (fn [[f p]] (or (str/ends-with? (namespace f) "-test") (str/includes? p "/test/") (str/starts-with? p "test/"))))
       (sort-by (comp str first))))

(defn effects-of [snap fqn]
  (try (first (filter #(= :clj (:lang %)) (:items (call {:op :effects :snap snap :args {:name (str fqn)}}))))
       (catch Exception _ nil)))

(defn snapshot! [out]
  (let [data (into {}
                   (for [repo repos
                         :let [{:snap/keys [id commit]} (commit-snap repo)]]
                     (do (binding [*out* *err*] (println repo commit))
                         [repo {:snap id :commit commit
                                :vars (into (sorted-map)
                                            (for [[f _ doc] (candidates id)
                                                  :let [e (effects-of id f)]]
                                              [f {:effects (set (:effects e)) :why (:why e) :doc doc}]))}])))]
    (spit out (with-out-str (pp/pprint data)))
    (println "wrote" out)))

;;; ---------------------------------------------------------------- report

(defn unknown? [e] (= "unknown" (namespace e)))
(def safe-effects #{:state/read :nondet :nondet/run :state/new})

(defn shade [effs]
  (let [known (remove unknown? effs) unk (filter unknown? effs)]
    (cond (empty? effs) :pure
          (and (empty? unk) (every? #{:io/log :io/console} known)) :pure-modulo-logging
          (and (empty? unk) (every? safe-effects known)) :read-only
          (and (seq unk) (every? safe-effects known)) :unknown
          :else :impure)))

(defn doc-label [doc]
  (cond (re-find #"(?i)\bimpure\b" doc) :impure
        (re-find #"\bPure\b" doc) :pure))

(defn- pct [n d] (format "%d (%.0f%%)" n (* 100.0 (/ n (max 1 d)))))

(defn report [in before-path]
  (let [data (edn/read-string (slurp in))
        before (when before-path (edn/read-string (slurp before-path)))]
    (println "| Repo | Commit | Vars | Pure | Read-only | Unknown only | Impure | Changed |")
    (println "| ---- | ------ | ---- | ---- | --------- | ------------ | ------ | ------- |")
    (doseq [repo repos :let [{:keys [commit vars]} (data repo)
                             n (count vars)
                             shades (frequencies (map (comp shade :effects val) vars))
                             bvars (get-in before [repo :vars])
                             changed (when before (count (filter (fn [[f {:keys [effects]}]] (not= effects (get-in bvars [f :effects]))) vars)))]]
      (println (format "| %s | %s | %d | %s | %s | %s | %s | %s |" repo (subs (str commit) 0 7) n
                       (pct (+ (shades :pure 0) 0) n) (pct (shades :read-only 0) n) (pct (shades :unknown 0) n)
                       (pct (+ (shades :impure 0) (shades :pure-modulo-logging 0)) n) (if before changed "-"))))
    (println)
    (println "Unlisted clojure.core names (:unknown/core):")
    (doseq [repo repos
            :let [names (frequencies (for [[_ {:keys [why]}] (get-in data [repo :vars])
                                           :let [chain (:unknown/core why)] :when chain] (last chain)))]]
      (println " " repo (if (seq names) (str/join ", " (map (fn [[k v]] (str k " " v)) (sort-by (comp - val) names))) "none")))
    (println)
    (println "signet docstrings (`Pure.` / `Impure: …`) against the analysis:")
    (let [vars (get-in data ["signet" :vars])
          rows (for [[f {:keys [effects doc]}] vars :let [l (doc-label doc)] :when l]
                 {:f f :doc l :shade (shade effects) :effects effects})
          cell (fn [doc pred] (count (filter #(and (= doc (:doc %)) (pred %)) rows)))]
      (println "| Docstring | pure | read-only | unknown only | effects |")
      (println "| --------- | ---- | --------- | ------------ | ------- |")
      (doseq [d [:impure :pure]]
        (println (format "| %s | %d | %d | %d | %d |" (name d)
                         (cell d #(= :pure (:shade %))) (cell d #(= :read-only (:shade %)))
                         (cell d #(= :unknown (:shade %))) (cell d #(#{:impure :pure-modulo-logging} (:shade %))))))
      (println)
      (println "Documented impure, inferred pure:")
      (doseq [r rows :when (and (= :impure (:doc r)) (= :pure (:shade r)))] (println "  " (:f r)))
      (println "Documented pure, inferred with known effects:")
      (doseq [r rows :when (and (= :pure (:doc r)) (#{:impure :pure-modulo-logging :read-only} (:shade r)))]
        (println "  " (:f r) (vec (sort (remove unknown? (:effects r)))))))
    (when before
      (println)
      (println "Changed vars (before → after):")
      (doseq [repo repos
              [f {:keys [effects]}] (get-in data [repo :vars])
              :let [b (get-in before [repo :vars f :effects])]
              :when (not= effects b)]
        (println " " f (vec (sort b)) "→" (vec (sort effects)))))))

(defn panel-labels
  "As tools/s4/sheet.clj: Frank's decisions in results.md win over unanimous panel answers."
  [dir]
  (let [consensus (edn/read-string (slurp (str dir "/consensus.edn")))
        rf (java.io.File. (str dir "/results.md"))
        results (if (.exists rf) (slurp rf) "")
        unanimous (into {} (for [[f {:keys [label]}] consensus :when label] [f label]))
        frank (into {} (for [block (rest (str/split results #"\n### "))
                             :let [[_ fqn] (re-find #"^(\S+)" block)
                                   [_ v] (re-find #"- (?:Decision|Check):[ \t]*(\S[^\n]*)" block)]
                             :when (and fqn v)]
                         [fqn (if (= "ok" (str/trim v)) (get unanimous fqn) (set (edn/read-string (str/replace v "`" ""))))]))]
    (merge unanimous (into {} (remove (comp nil? val) frank)))))

(defn s4
  "S4 scored against the effects in a snapshot file (the sheet keeps the effects from when it was made)."
  [in]
  (let [data (edn/read-string (slurp in))
        effs (into {} (for [repo repos [f {:keys [effects]}] (get-in data [repo :vars])] [(str f) effects]))
        labels (panel-labels "docs/design/s4-panel")
        rows (for [[f label] labels :when (contains? effs f)] {:f f :label label :inferred (effs f)})
        n (count rows)
        false-pure (filter #(and (= :pure (shade (:inferred %))) (seq (remove unknown? (:label %)))) rows)
        unknown-only (filter #(and (seq (:inferred %)) (every? unknown? (:inferred %))) rows)
        exact (filter #(= (:inferred %) (:label %)) rows)]
    (println (format "S4: %d labeled vars found; false pure %d; unknown-only %d (%.1f%%); exact %d"
                     n (count false-pure) (count unknown-only) (* 100.0 (/ (count unknown-only) (max 1 n))) (count exact)))
    (doseq [r false-pure] (println "  false pure:" (:f r) (:label r)))))

;;; ---------------------------------------------------------------- map keys

(defn keys-report
  "Per repo: how many candidates have map-key facts, and how many answers are incomplete
  (the argument is passed on, or a :missed entry). Then N random functions, to check by hand."
  [n seed]
  (let [answers (for [repo repos
                      :let [snap (:snap/id (commit-snap repo))
                            fqns (map first (candidates snap))]]
                  [repo snap (count fqns)
                   (->> fqns
                        (pmap (fn [f]
                                (let [r (call {:op :keys :snap snap :args {:name (str f)}})]
                                  (some-> (first (filter #(some #{:clj} (:langs %)) (:items r))) (assoc :fqn f)))))
                        (filterv some?))])
        args-with (fn [k item] (some (comp seq k) (:args item)))]
    (println "| Repo | Vars | With key facts | Argument reads | Argument adds | Passed on | Missed | Failed forms |")
    (println "| ---- | ---- | -------------- | -------------- | ------------- | --------- | ------ | ------------ |")
    (doseq [[repo _ total items] answers
            :let [c (fn [k] (count (filter #(args-with k %) items)))]]
      (println (format "| %s | %d | %s | %d | %d | %d | %d | %d |" repo total (pct (count items) total)
                       (c :reads) (c :adds) (c :passed-on) (c :missed)
                       (:total (call {:op :events :args {:id "map-keys-failed" :limit 1}})))))
    (let [rnd (java.util.Random. seed)
          pool (java.util.ArrayList. ^java.util.Collection (for [[_ snap _ items] answers i items] (assoc i :snap snap)))]
      (java.util.Collections/shuffle pool rnd)
      (doseq [{:keys [fqn snap] :as i} (take n pool)]
        (println "\n=====" fqn)
        (println (:source (first (:items (call {:op :source :snap snap :args {:name (str fqn)}})))))
        (pp/pprint (dissoc i :fqn :snap :langs))))))

(case (first *command-line-args*)
  "keys" (let [[_ n seed] *command-line-args*] (keys-report (parse-long (or n "0")) (parse-long (or seed "1"))))
  "s4" (s4 (second *command-line-args*))
  "snapshot" (snapshot! (or (second *command-line-args*) "measure.edn"))
  "report" (report (second *command-line-args*) (nth *command-line-args* 2 nil))
  (println "usage: bb tools/effects/measure.clj snapshot OUT.edn | report OUT.edn [BEFORE.edn] | s4 OUT.edn | keys [N SEED]"))
