;; A/B checker (M6): success per run, from ground truth that no arm's tool produces.
;;   bb tools/ab/check.clj <run-dir>...      (or --all: every run in ~/.clj-codegraph/ab/runs)
;; Ground truth: clj-kondo run directly on an export of the pinned commit
;; (~/.clj-codegraph/ab/gt/<repo>-analysis.edn), the S4 panel labels (T8), and the
;; repo's own tests (T12). Answers are free text; a small model (Haiku) turns them
;; into lists, and the comparison itself is code.
(require '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[cheshire.core :as json]
         '[clojure.edn :as edn]
         '[clojure.pprint :as pp]
         '[clojure.set :as set]
         '[clojure.string :as str])

(def home (System/getProperty "user.home"))
(def root (str (fs/canonicalize (fs/path (fs/parent *file*) "../.."))))
(def ab-dir (str home "/.clj-codegraph/ab"))
(def claude-bin (str home "/.local/bin/claude"))

(def analysis
  (memoize (fn [repo]
             (:analysis (edn/read-string {:default tagged-literal}
                                         (slurp (str ab-dir "/gt/" repo "-analysis.edn")))))))

(defn rel [repo filename]
  (str/replace (str filename) (str ab-dir "/gt/" repo "-src/") ""))

;;; ---------------------------------------------------------------- extraction

(defn extract
  "Free-text answer → data matching schema, via Haiku with structured output."
  [instruction answer schema]
  (let [r (p/shell {:out :string :err :string :continue true :in ""}
                   claude-bin "-p" (str instruction "\n\nAnswer to extract from:\n\n" answer)
                   "--model" "claude-haiku-5-5" "--output-format" "json"
                   "--json-schema" (json/generate-string schema)
                   "--strict-mcp-config" "--setting-sources" "project" "--tools" ""
                   "--no-session-persistence")
        m (try (json/parse-string (:out r) true) (catch Exception _ nil))]
    (or (:structured_output m)
        (throw (ex-info "extraction failed" {:out (subs (str (:out r)) 0 (min 400 (count (str (:out r))))) :err (:err r)})))))

(defn list-score
  "Recall and wrong items of a found set against the truth; success per the task doc."
  [truth found & [{:keys [recall-min] :or {recall-min 0.95}}]]
  (when (empty? truth) (throw (ex-info "empty ground truth: check the gt analysis file" {})))
  (let [hit (set/intersection truth found)
        wrong (set/difference found truth)
        recall (if (empty? truth) 1.0 (/ (double (count hit)) (count truth)))]
    {:success (and (>= recall recall-min) (<= (count wrong) 1))
     :recall recall :truth (count truth) :found (count found)
     :missing (vec (sort (set/difference truth found))) :wrong (vec (sort wrong))}))

;;; ---------------------------------------------------------------- ground truth

(defn src-file? [repo f] (str/starts-with? (rel repo f) "src/"))

(defn gt-T3 []
  ;; callers of signet.key/kid outside test/, by enclosing function; defmethod
  ;; bodies (no :from-var) count as their multimethod
  (let [a (analysis "signet")]
    (set (for [u (:var-usages a)
               :when (and (= 'signet.key (:to u)) (= 'kid (:name u)) (src-file? "signet" (:filename u)))]
           (if (:from-var u)
             (str (:from u) "/" (:from-var u))
             ;; the nearest defmethod above it in the same file (its body holds the call)
             (let [d (->> (:var-usages a)
                          (filter #(and (= (:filename %) (:filename u)) (:defmethod %) (<= (:row %) (:row u))))
                          (sort-by :row) last)]
               (if d (str (:to d) "/" (:name d)) (str (:from u) "/<top-level>"))))))))

(defn gt-T4 []
  ;; call sites of signet.sign/verify-edn (usages with an arity), file:line, tests included
  (let [a (analysis "signet")]
    (set (for [u (:var-usages a) :when (and (= 'signet.sign (:to u)) (= 'verify-edn (:name u)) (:arity u))]
           (str (rel "signet" (:filename u)) ":" (:row u))))))

(def unsafe-effects
  "T8: not safe in a REPL = touches files, processes, the network, or writes shared state."
  #{:io/fs :io/process :io/net :state/write :state/define})

(defn panel-labels []
  (let [dir (str root "/docs/design/s4-panel")
        consensus (edn/read-string (slurp (str dir "/consensus.edn")))
        results (slurp (str dir "/results.md"))
        unanimous (into {} (for [[f {:keys [label]}] consensus :when label] [f label]))
        frank (into {} (for [block (rest (str/split results #"\n### "))
                             :let [[_ fqn] (re-find #"^(\S+)" block)
                                   [_ v] (re-find #"- (?:Decision|Check):[ \t]*(\S[^\n]*)" block)]
                             :when (and fqn v)]
                         [fqn (if (= "ok" (str/trim v)) (get unanimous fqn) (set (edn/read-string (str/replace v "`" ""))))]))]
    (merge unanimous (into {} (remove (comp nil? val) frank)))))

(defn gt-T8 []
  (let [a (analysis "bb-mcp-server")
        publics (->> (:var-definitions a)
                     (filter #(and (= 'bb-mcp-server.port-registry (:ns %)) (not (:private %))
                                   (str/starts-with? (rel "bb-mcp-server" (:filename %)) "src/")
                                   (or (:fixed-arities %) (:varargs-min-arity %))))
                     (map #(str (:name %))) set)
        labels (panel-labels)]
    (into {} (for [f publics :let [l (get labels (str "bb-mcp-server.port-registry/" f))]]
               [f (cond (nil? l) :unlabeled (seq (set/intersection l unsafe-effects)) :unsafe :else :safe)]))))

(defn gt-T11
  "Entry points (-main vars, script files under scripts/) → can reach System/exit through
  functions (an exit in a script's own top level doesn't count). Vars of ns-less files
  (namespace user) are keyed by file, so scripts don't merge."
  []
  (let [repo "bb-mcp-server"
        a (analysis repo)
        node (fn [file ns nm] (if (= 'user ns) [file nm] [ns nm]))
        defs (filter #(and (:row %) (:end-row %)) (:var-definitions a))
        defs-by-file (group-by :filename defs)
        owner (fn [file row] (->> (defs-by-file file)
                                  (filter #(<= (:row %) row (:end-row %)))
                                  (sort-by #(- (:end-row %) (:row %))) first))
        exiters (set (for [u (:java-class-usages a)
                           :when (and (= "exit" (str (:method-name u))) (re-find #"System$" (str (:class u))))
                           :let [d (owner (:filename u) (:row u))] :when d]
                       (node (:filename d) (:ns d) (:name d))))
        target (fn [u] (node (:filename u) (:to u) (:name u)))
        edges (reduce (fn [m u] (if (:from-var u)
                                  (update m (node (:filename u) (:from u) (:from-var u)) (fnil conj #{}) (target u))
                                  m))
                      {} (:var-usages a))
        reach (memoize (fn rch [v seen]
                         (or (contains? exiters v)
                             (boolean (some #(and (not (seen %)) (rch % (conj seen v))) (edges v))))))
        mains (for [d defs :when (= '-main (:name d))]
                [(str "main:" (rel repo (:filename d))) (reach (node (:filename d) (:ns d) (:name d)) #{})])
        scripts (for [[file us] (group-by :filename (:var-usages a))
                      :let [r (rel repo file)] :when (str/starts-with? r "scripts/")
                      :let [tops (remove :from-var us)]]
                  [(str "script:" r) (boolean (some #(reach (target %) #{}) tops))])]
    (into {} (concat mains scripts))))

;;; ---------------------------------------------------------------- per task

(defmulti check (fn [summary _answer] (:task summary)))

(defmethod check "T3" [_ answer]
  (let [truth (gt-T3)
        found (set (:functions (extract (str "List every function the answer names as calling signet.key/kid, as fully qualified "
                                             "names ns/name (use the namespace headings). A multimethod's methods count once, as "
                                             "the multimethod's name. Leave out functions the answer says do NOT call it.")
                                        answer {:type "object" :properties {:functions {:type "array" :items {:type "string"}}}
                                                :required ["functions"]})))]
    (list-score truth found)))

(defmethod check "T4" [_ answer]
  (let [truth (gt-T4)
        sites (:call_sites (extract (str "List every call site of verify-edn the answer gives, as file path relative to the repo "
                                         "root (e.g. test/signet/sign_test.clj) and line number. Expand ranges and lists of lines "
                                         "into separate entries.")
                                    answer {:type "object" :properties {:call_sites {:type "array" :items {:type "object" :properties {:file {:type "string"} :line {:type "integer"}} :required ["file" "line"]}}}
                                            :required ["call_sites"]}))
        ;; the answer may give a bare file name: match it to the truth's paths
        norm (fn [{:keys [file line]}]
               (let [f (str/replace (str file) #"^\./" "")
                     full (or (first (filter #(str/ends-with? % (str "/" f ":" line)) truth))
                              (first (filter #(= % (str f ":" line)) truth)))]
                 (or full (str f ":" line))))
        found (set (map norm sites))]
    (assoc (list-score truth found) :note "ripple list not checked automatically")))

(defmethod check "T8" [_ answer]
  (let [truth (gt-T8)
        names (vec (sort (keys truth)))
        verdicts (:functions (extract (str "For each of these functions, say whether the answer calls it safe or unsafe to call in "
                                           "a REPL (\"not mentioned\" if it doesn't say): " (str/join ", " names))
                                      answer {:type "object" :properties {:functions {:type "array" :items {:type "object" :properties {:name {:type "string"} :verdict {:type "string" :enum ["safe" "unsafe" "not mentioned"]}} :required ["name" "verdict"]}}}
                                              :required ["functions"]}))
        got (into {} (for [{:keys [name verdict]} verdicts] [name (keyword (str/replace verdict " " "-"))]))
        wrong (vec (sort (for [n names :when (not= (truth n) (got n))] [n {:truth (truth n) :answer (got n)}])))]
    {:success (<= (count wrong) 1) :functions (count names) :wrong wrong}))

(defmethod check "T11" [_ answer]
  (let [truth (gt-T11)
        yes (set (keep (fn [[k v]] (when v k)) truth))
        ids (vec (sort (keys truth)))
        found (set (:reaching (extract (str "Which of these entry points does the answer say CAN end up calling System/exit? "
                                            "Return the ids exactly as given, only those the answer says can. Ids: "
                                            (str/join ", " ids))
                                       answer {:type "object" :properties {:reaching {:type "array" :items {:type "string"}}}
                                               :required ["reaching"]})))]
    (list-score yes (set/intersection found (set ids)))))

(defmethod check "T12" [{:keys [clone]} _]
  (let [sh (fn [& args] (apply p/shell {:dir clone :out :string :err :string :continue true :in ""} args))
        changed (set (str/split-lines (str/trim (:out (sh "git" "diff" "--name-only" "HEAD")))))
        untracked (set (remove str/blank? (str/split-lines (:out (sh "git" "ls-files" "--others" "--exclude-standard")))))
        files (set/union (disj changed "") untracked)
        ;; the repo's test-many-retries backs off up to 60 s per attempt (about 30 min): left out;
        ;; everything else in the namespace runs, the agent's new tests included, with a time limit
        test-code (str "(require 'clojure.test 'bb-mcp-server.utils.retry-test)"
                       "(let [vs (->> (ns-interns 'bb-mcp-server.utils.retry-test) vals (filter (comp :test meta))"
                       "              (remove #(= 'test-many-retries (:name (meta %)))))"
                       "      c (binding [clojure.test/*report-counters* (ref clojure.test/*initial-report-counters*)]"
                       "          (clojure.test/test-vars vs) @clojure.test/*report-counters*)]"
                       "  (println c) (System/exit (if (zero? (+ (:fail c) (:error c))) 0 1)))")
        proc (p/process {:dir clone :out :string :err :string :in ""} "bb" "-e" test-code)
        res (deref proc (* 5 60 1000) ::timeout)
        test-run (if (= ::timeout res) (do (p/destroy-tree proc) {:exit -1 :out "timed out after 5 min" :err ""}) res)
        new-test? (str/includes? (str (try (slurp (str clone "/test/bb_mcp_server/utils/retry_test.clj")) (catch Exception _ "")))
                                 "max-elapsed-ms")
        kondo (sh "clj-kondo" "--lint" "src/bb_mcp_server/utils/retry.clj" "test/bb_mcp_server/utils/retry_test.clj")
        kondo-errors (count (re-seq #": error: " (:out kondo)))
        outside (vec (remove #(or (str/includes? % "retry") (str/starts-with? % ".lsp") (str/starts-with? % ".clj-kondo")) files))]
    {:success (and (zero? (:exit test-run)) new-test? (zero? kondo-errors) (empty? outside))
     :tests-pass (zero? (:exit test-run)) :new-test new-test? :kondo-errors kondo-errors
     :files-changed (vec (sort files)) :outside-retry outside
     :test-output (last (str/split-lines (str (:out test-run) (:err test-run))))}))

(defmethod check :default [s _] {:success nil :note (str "no checker for " (:task s))})

(defn check-run [dir]
  (let [summary (edn/read-string (slurp (str dir "/summary.edn")))
        answer (slurp (str dir "/answer.md"))
        r (try (check summary answer) (catch Exception e {:success nil :error (ex-message e) :data (ex-data e)}))
        out (merge (select-keys summary [:run-id :task :arm :n]) r)]
    (spit (str dir "/check.edn") (with-out-str (pp/pprint out)))
    out))

(when (= *file* (System/getProperty "babashka.file")) ; not when loaded as a library
  (let [args *command-line-args*
        dirs (if (= ["--all"] args)
               (sort (map str (filter fs/directory? (fs/list-dir (str ab-dir "/runs")))))
               args)]
    (doseq [d dirs]
      (let [r (check-run d)]
        (println (:run-id r) (:success r)
                 (select-keys r [:recall :missing :wrong :error :tests-pass :new-test :outside-retry]))))))
