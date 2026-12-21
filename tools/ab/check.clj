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
  [truth found & [{:keys [recall-min optional wrong-max] :or {recall-min 0.95 optional #{} wrong-max 1}}]]
  (when (empty? truth) (throw (ex-info "empty ground truth: check the gt analysis file" {})))
  (let [truth (set/difference truth optional)
        found (set/difference found optional)
        hit (set/intersection truth found)
        wrong (set/difference found truth)
        recall (if (empty? truth) 1.0 (/ (double (count hit)) (count truth)))]
    {:success (and (>= recall recall-min) (<= (count wrong) wrong-max))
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
               [f (cond (nil? l) :unlabeled
                        (seq (set/intersection l unsafe-effects)) :unsafe
                        ;; "without touching ... processes ... or shared state": reading an atom or looking
                        ;; at a process can fairly be called touching it, so either verdict is right
                        (seq (set/intersection l #{:state/read :nondet})) :either
                        :else :safe)]))))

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
        ;; one id per entry-point file: a script with a -main is one entry point, not two
        main-of (into {} (for [d defs :when (= '-main (:name d))]
                           [(:filename d) (reach (node (:filename d) (:ns d) (:name d)) #{})]))
        tops-of (into {} (for [[file us] (group-by :filename (:var-usages a))]
                           [file (boolean (some #(reach (target %) #{}) (remove :from-var us)))]))
        root (str ab-dir "/gt/" repo "-src")
        script-files (set (for [f (concat (keys main-of) (keys tops-of))
                                :when (str/starts-with? (rel repo f) "scripts/")] f))
        ;; (load-file "scripts/x.clj") at top level runs x's top level: follow it
        loads (fn [f] (for [[_ l] (re-seq #"\(load-file\s+\"([^\"]+)\"" (slurp f))]
                        (str (fs/path root l))))
        direct (fn [f] (or (main-of f) (tops-of f)))
        file-reach (memoize (fn fr [f seen]
                              (or (main-of f) (tops-of f)
                                  (boolean (some #(and (not (seen %)) (fs/exists? %) (fr % (conj seen f))) (loads f))))))]
    ;; a script whose only way to exit is a top-level (load-file …) is "a direct call in its own top
    ;; level" to one reader and a path through the loaded script's functions to another: :either
    (into {} (for [f (set/union (set (keys main-of)) script-files)]
               [(rel repo f) (cond (direct f) true (file-reach f #{}) :either :else false)]))))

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
                                         "into separate entries. Only places the answer presents as code that calls verify-edn: leave "
                                         "out the definition itself and anything it lists as text only (docstrings, comments, docs).")
                                    answer {:type "object" :properties {:call_sites {:type "array" :items {:type "object" :properties {:file {:type "string"} :line {:type "integer"}} :required ["file" "line"]}}}
                                            :required ["call_sites"]}))
        ;; the answer may give a bare file name: match it to the truth's paths
        norm (fn [{:keys [file line]}]
               (let [f (str/replace (str file) #"^\./" "")
                     full (or (first (filter #(str/ends-with? % (str "/" f ":" line)) truth))
                              (first (filter #(= % (str f ":" line)) truth)))]
                 (or full (str f ":" line))))
        all-found (set (map norm sites))
        ;; doc files (README, docs/*.md) the answer lists as places to update aren't call sites
        code? #(re-find #"\.clj[cs]?:\d+$" %)
        in-repo? #(fs/exists? (str ab-dir "/gt/signet-src/" (str/replace % #":\d+$" "")))
        found (set (filter #(and (code? %) (in-repo? %)) all-found))]
    (assoc (list-score truth found)
           :docs-listed (count (remove code? all-found))
           :other-repos (count (remove in-repo? (filter code? all-found)))
           :note "ripple list not checked automatically")))

(defmethod check "T8" [_ answer]
  (let [truth (gt-T8)
        names (vec (sort (keys truth)))
        verdicts (:functions (extract (str "For each of these functions, say whether the answer calls it safe or unsafe to call in "
                                           "a REPL (\"not mentioned\" if it doesn't say): " (str/join ", " names))
                                      answer {:type "object" :properties {:functions {:type "array" :items {:type "object" :properties {:name {:type "string"} :verdict {:type "string" :enum ["safe" "unsafe" "not mentioned"]}} :required ["name" "verdict"]}}}
                                              :required ["functions"]}))
        ;; the model may echo `ns/name` or backticks: compare bare names
        bare #(-> (str %) (str/replace "`" "") str/trim (str/replace #"^.*/" ""))
        got (into {} (for [{:keys [name verdict]} verdicts] [(bare name) (keyword (str/replace verdict " " "-"))]))
        ok? (fn [n] (if (= :either (truth n)) (#{:safe :unsafe} (got n)) (= (truth n) (got n))))
        wrong (vec (sort (for [n names :when (not (ok? n))] [n {:truth (truth n) :answer (got n)}])))]
    {:success (<= (count wrong) 1) :functions (count names) :wrong wrong}))

(defmethod check "T11" [_ answer]
  (let [truth (gt-T11)
        yes (set (keep (fn [[k v]] (when v k)) truth))
        either (set (keep (fn [[k v]] (when (= :either v) k)) truth))
        ids (vec (sort (keys truth)))
        ;; answers often name an entry point by namespace (mcp-cli/-main): show it next to the file
        ns-of (into {} (for [d (:namespace-definitions (analysis "bb-mcp-server"))]
                         [(rel "bb-mcp-server" (:filename d)) (:name d)]))
        listed (str/join ", " (for [i ids] (if-let [n (ns-of i)] (str i " (ns " n ")") i)))
        found (set (:reaching (extract (str "Which of these entry-point files (a -main function or a script) does the answer say CAN end up "
                                            "calling System/exit? Return the file paths exactly as given (without the ns note), only those the "
                                            "answer says can. Files: " listed)
                                       answer {:type "object" :properties {:reaching {:type "array" :items {:type "string"}}}
                                               :required ["reaching"]})))]
    (assoc (list-score yes (set/intersection found (set ids)) {:optional either}) :either (vec (sort either)))))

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
        ;; the harness appends the arm's snippet to CLAUDE.md (B2, B4): that isn't the agent's change
        snippet-lines (set (mapcat #(str/split-lines (slurp (str %)))
                                   (fs/glob (str (fs/parent (fs/parent (fs/parent *file*))) "/agent") "claude-md-snippet*.md")))
        harness-only? (fn [f] (and (= f "CLAUDE.md")
                                   (every? #(or (str/blank? %) (snippet-lines %))
                                           (keep #(when (and (str/starts-with? % "+") (not (str/starts-with? % "+++"))) (subs % 1))
                                                 (str/split-lines (:out (sh "git" "diff" "HEAD" "--" "CLAUDE.md")))))))
        outside (vec (remove #(or (str/includes? % "retry") (str/starts-with? % ".lsp") (str/starts-with? % ".clj-kondo")
                                  (harness-only? %)) files))]
    {:success (and (zero? (:exit test-run)) new-test? (zero? kondo-errors) (empty? outside))
     :tests-pass (zero? (:exit test-run)) :new-test new-test? :kondo-errors kondo-errors
     :files-changed (vec (sort files)) :outside-retry outside
     :test-output (last (str/split-lines (str (:out test-run) (:err test-run))))}))

;;; ---------------------------------------------------------------- phase 2 ground truth

(defn call-graph
  "caller fqn → #{callee fqn} from clj-kondo var-usages, for usages that satisfy pred."
  [repo pred]
  (reduce (fn [m u] (if (and (:from-var u) (pred u))
                      (update m (symbol (str (:from u)) (str (:from-var u))) (fnil conj #{}) (symbol (str (:to u)) (str (:name u))))
                      m))
          {} (:var-usages (analysis repo))))

(defn reachable [g start]
  (loop [seen #{} todo [start]]
    (if-let [v (first todo)]
      (if (seen v) (recur seen (rest todo)) (recur (conj seen v) (concat (rest todo) (g v))))
      seen)))

(defn gt-T1
  "Functions reachable from eval-policy in stroopwafel's src, and the spine down to where facts
  are matched (query-matches → eval-body → join → unify)."
  []
  (let [g (call-graph "stroopwafel" #(and (str/starts-with? (str (:to %)) "stroopwafel")
                                          (str/starts-with? (rel "stroopwafel" (:filename %)) "src/")))]
    {:reachable (set (map str (reachable g 'stroopwafel.datalog/eval-policy)))
     ;; match-evidence is eval-policy's other callee, but only for explanations: not on the way to facts
     :spine (set (map #(str "stroopwafel.datalog/" %) ["query-matches" "eval-body" "join" "unify"]))}))

(defn gt-T5
  "Protocol → #{file} of its implementations, for the protocols defined in signet.vault."
  []
  (let [a (analysis "signet")]
    (reduce (fn [m p] (update m (str (:protocol-name p)) (fnil conj #{}) (rel "signet" (:filename p))))
            {} (filter #(= 'signet.vault (:protocol-ns %)) (:protocol-impls a)))))

(defn gt-T7
  "Namespace dependency edges among signet.vault*, signet.impl* (src only)."
  []
  (let [a (analysis "signet")
        in? #(re-find #"^signet\.(vault|impl)(\.|$)" (str %))]
    (set (for [u (:namespace-usages a)
               :when (and (in? (:from u)) (in? (:to u)) (str/starts-with? (rel "signet" (:filename u)) "src/"))]
           (str (:from u) " -> " (:to u))))))

(defn gt-T9
  "file:line of System/getenv and System/getProperty(ies) reads in the server itself:
  src, scripts and server.clj (the vendored modules/ are other projects)."
  []
  (set (for [u (:java-class-usages (analysis "bb-mcp-server"))
             :let [r (rel "bb-mcp-server" (:filename u))]
             :when (and (re-find #"System$" (str (:class u)))
                        (#{"getenv" "getProperty" "getProperties"} (str (:method-name u)))
                        (or (str/starts-with? r "src/") (str/starts-with? r "scripts/") (= r "server.clj")))]
         (str r ":" (:row u)))))

(defn gt-T10
  "Namespaces with transitive callers of create-error-response (tests included), the fn's own
  namespace left out."
  []
  (let [g (call-graph "bb-mcp-server" (constantly true))
        rev (reduce (fn [m [f ts]] (reduce #(update %1 %2 (fnil conj #{}) f) m ts)) {} g)
        target 'bb-mcp-server.protocol.message/create-error-response
        tc (disj (reduce (fn [s v] (into s (reachable rev v))) #{} (rev target)) target)]
    {:vars (set (map str tc))
     :namespaces (disj (set (map namespace tc)) "bb-mcp-server.protocol.message")}))

(defn gt-T13
  "Public vars in bb-mcp-server.util(s).* (src): :unused if nothing outside its own definition
  uses it, :either if only tests (and its own namespace) do, :used otherwise."
  []
  (let [a (analysis "bb-mcp-server")
        defs (filter #(and (re-find #"^bb-mcp-server\.utils?\." (str (:ns %))) (not (:private %))
                           (str/starts-with? (rel "bb-mcp-server" (:filename %)) "src/"))
                     (:var-definitions a))
        users (group-by #(symbol (str (:to %)) (str (:name %))) (:var-usages a))]
    (into {} (for [d defs
                   :let [fq (symbol (str (:ns d)) (str (:name d)))
                         ;; its own arities calling each other aren't users
                         us (remove #(and (= (:from %) (:ns d)) (= (:from-var %) (:name d))) (users fq))
                         test? #(re-find #"(^|/)test/" (rel "bb-mcp-server" (:filename %)))
                         outside (remove #(or (test? %) (= (:from %) (:ns d))) us)]]
               [(str fq) (cond (empty? us) :unused (empty? outside) :either :else :used)]))))

;;; ---------------------------------------------------------------- phase 2 checks

(def fqns-schema {:type "object" :properties {:functions {:type "array" :items {:type "string"}}} :required ["functions"]})

(defmethod check "T1" [_ answer]
  (let [{:keys [reachable spine]} (gt-T1)
        found (set (map #(str/replace % "`" "")
                        (:functions (extract (str "List every stroopwafel function the answer names as part of the evaluation path, as "
                                                  "fully qualified names (stroopwafel.datalog/name when the answer gives a bare name "
                                                  "from that namespace). Leave out clojure.core and other library functions.")
                                             answer fqns-schema))))
        proj (set (filter #(str/starts-with? % "stroopwafel") found))
        ;; real functions above or beside the path (decide, run-policies) are context, not errors:
        ;; only functions that don't exist count against the answer
        exists (set (for [d (:var-definitions (analysis "stroopwafel"))] (str (:ns d) "/" (:name d))))
        missing (vec (sort (set/difference spine proj)))
        wrong (vec (sort (remove exists proj)))]
    {:success (and (empty? missing) (<= (count wrong) 1))
     :spine-missing missing :wrong wrong :named (count proj) :reachable (count reachable)
     :off-path (vec (sort (set/difference (set (filter exists proj)) reachable)))
     :note "one-line descriptions not checked automatically"}))

(defmethod check "T2" [{:keys [clone]} _]
  (let [sh (fn [& args] (apply p/shell {:dir clone :out :string :err :string :continue true :in ""} args))
        tests (sh "bb" "test:bb")
        kondo (edn/read-string {:default tagged-literal}
                               (:out (sh "clj-kondo" "--cache" "false" "--config" "{:output {:format :edn} :analysis true}"
                                         "--lint" "src" "test")))
        a (:analysis kondo)
        dl 'stroopwafel.datalog
        defined (set (map :name (filter #(= dl (:ns %)) (:var-definitions a))))
        uses (frequencies (map :name (filter #(= dl (:to %)) (:var-usages a))))
        changed (set (remove str/blank? (str/split-lines (:out (sh "git" "diff" "--name-only" "HEAD")))))]
    {:success (boolean (and (zero? (:exit tests)) (defined 'unify-terms) (not (defined 'unify)) (zero? (uses 'unify 0))
                            (defined 'unify*) (pos? (uses 'unify* 0)) (zero? (get-in kondo [:summary :error]))))
     :tests-pass (zero? (:exit tests)) :unify-terms-defined (boolean (defined 'unify-terms))
     :unify-left {:defined (boolean (defined 'unify)) :uses (uses 'unify 0)}
     :unify*-kept {:defined (boolean (defined 'unify*)) :uses (uses 'unify* 0)}
     :kondo-errors (get-in kondo [:summary :error]) :files-changed (vec (sort changed))
     :test-output (last (str/split-lines (str (:out tests) (:err tests))))}))

(defmethod check "T5" [_ answer]
  (let [truth (gt-T5)
        impls (:implementations
               (extract (str "List every implementation of a signet.vault protocol the answer gives: the protocol name "
                             "(Provider or Lending) and the file it is in, relative to the repo root (e.g. "
                             "src/signet/vault.cljc). One entry per protocol and file.")
                        answer {:type "object" :properties {:implementations {:type "array" :items {:type "object" :properties {:protocol {:type "string"} :file {:type "string"}} :required ["protocol" "file"]}}}
                                :required ["implementations"]}))
        found (set (for [{:keys [protocol file]} impls]
                     (str (str/replace (str protocol) #"^.*/" "") " @ " (str/replace (str file) #"^\./|:\d+.*$" ""))))
        truth-set (set (for [[p fs] truth f fs] (str p " @ " f)))]
    (list-score truth-set found)))

(defmethod check "T6" [_ answer]
  (let [v (extract (str "The answer says whether signet.sign/verify-edn, directly or through what it calls, (a) performs "
                        "I/O, (b) reads global state, (c) writes global state, (d) uses randomness. Give the answer's "
                        "yes/no for each. Reading the clock is not randomness: if the answer only mentions the clock "
                        "for (d), that is no.")
                   answer {:type "object" :properties {:io {:type "string" :enum ["yes" "no" "unclear"]}
                                                       :reads_state {:type "string" :enum ["yes" "no" "unclear"]}
                                                       :writes_state {:type "string" :enum ["yes" "no" "unclear"]}
                                                       :randomness {:type "string" :enum ["yes" "no" "unclear"]}}
                           :required ["io" "reads_state" "writes_state" "randomness"]})
        ;; label #{:state/read :nondet :eval :unknown/dispatch}: reads the key registry, the clock
        ;; is not randomness, nothing written; requiring-resolve may load code from disk once, so
        ;; I/O either way
        ;; writes: the first secp256k1 envelope loads signet.impl.jvm-secp256k1 through requiring-resolve,
        ;; and loading it runs Security/addProvider (JVM-wide), so "yes, once" is right and so is "no"
        ;; for the everyday path
        expect {:reads_state "yes" :randomness "no"}
        wrong (vec (for [[k e] expect :when (not= e (get v k))] [k {:truth e :answer (get v k)}]))]
    {:success (empty? wrong) :answer v :wrong wrong}))

(defmethod check "T7" [_ answer]
  (let [truth (gt-T7)
        r (extract (str "List the namespace dependencies (requires) the answer gives among signet.vault, signet.vault.file, "
                        "signet.vault.sodium and the signet.impl* namespaces, as \"from -> to\" with full namespace names, "
                        "only dependencies within that group. Then: does the answer say there is a cycle, and does it say "
                        "an impl namespace depends on a higher-level (vault) namespace?")
                   answer {:type "object" :properties {:edges {:type "array" :items {:type "string"}}
                                                       :cycle {:type "boolean"} :impl_depends_up {:type "boolean"}}
                           :required ["edges" "cycle" "impl_depends_up"]})
        ;; an edge string may carry notes ("(dynamic)") or alternatives ("a -> b or c"): take the
        ;; namespaces in it, the first as from
        edges (set (for [e (:edges r)
                         :let [nss (re-seq #"signet(?:\.[a-z0-9-]+)*" (str/replace (str e) "`" ""))]
                         :when (>= (count nss) 2)
                         to (rest nss)]
                     (str (first nss) " -> " to)))
        ;; loaded at run time, not in the ns form: signet.impl requires its backend; signet.vault
        ;; requiring-resolves signet.vault.sodium (which requires signet.vault: a runtime cycle)
        runtime #{"signet.impl -> signet.impl.jvm" "signet.impl -> signet.impl.sodium" "signet.vault -> signet.vault.sodium"}
        s (list-score truth edges {:optional runtime})]
    (assoc s :success (and (:success s) (false? (:impl_depends_up r)))
           :cycle (:cycle r) :impl-depends-up (:impl_depends_up r))))

(defmethod check "T9" [_ answer]
  (let [truth (gt-T9)
        sites (:sites (extract (str "List every place the answer gives where an environment variable or a Java system property "
                                    "is read, as file path relative to the repo root and line number. Expand ranges and lists "
                                    "of lines into separate entries.")
                               answer {:type "object" :properties {:sites {:type "array" :items {:type "object" :properties {:file {:type "string"} :line {:type "integer"}} :required ["file" "line"]}}}
                                       :required ["sites"]}))
        norm (fn [{:keys [file line]}]
               (let [f (str/replace (str file) #"^\./" "")
                     full (first (filter #(str/ends-with? % (str "/" f ":" line)) truth))]
                 (or full (str f ":" line))))
        ;; only the server's own code is scored: sites in modules/ are neither found nor wrong
        own? #(and (or (str/starts-with? % "src/") (str/starts-with? % "scripts/") (str/starts-with? % "server.clj"))
                   (re-find #"\.(clj[cs]?|bb|edn):\d+$" %))
        found (set (filter own? (map norm sites)))]
    (assoc (list-score truth found {:recall-min 0.9}) :note "the dependent-function lists aren't checked automatically")))

(defmethod check "T10" [_ answer]
  (let [{:keys [namespaces vars]} (gt-T10)
        r (extract (str "List every namespace the answer says is affected (handlers, transports, tests ...), as full "
                        "namespace names (e.g. bb-mcp-server.protocol.router-test); map file paths to namespaces. Leave "
                        "out bb-mcp-server.protocol.message itself.")
                   answer {:type "object" :properties {:namespaces {:type "array" :items {:type "string"}}} :required ["namespaces"]})
        found (disj (set (map #(str/replace % "`" "") (:namespaces r))) "bb-mcp-server.protocol.message")
        ;; test-harness only registers handle-tools-call as a handler and never touches the map
        namespaces (disj namespaces "bb-mcp-server.test-harness")
        hit (set/intersection namespaces found)
        recall (/ (double (count hit)) (count namespaces))]
    ;; namespaces the call graph doesn't show can still be affected through data flow (a transport
    ;; serializing the returned map), so extra namespaces are reported, not counted against it
    {:success (>= recall 0.85) :recall recall :truth (count namespaces) :truth-vars (count vars)
     :missing (vec (sort (set/difference namespaces found))) :extra (vec (sort (set/difference found namespaces)))}))

(defmethod check "T13" [_ answer]
  (let [truth (gt-T13)
        found (set (map #(str/replace % "`" "")
                        (:functions (extract (str "List every var the answer says is unused (nothing uses it), as fully qualified "
                                                  "names ns/name. Leave out vars it says are used.")
                                             answer fqns-schema))))
        bare #(str/replace % #"^.*/" "")
        by-name (group-by bare (keys truth))
        resolve (fn [f] (if (truth f) f (first (by-name (bare f)))))
        found (set (keep resolve found))
        must (set (keep (fn [[k v]] (when (= :unused v) k)) truth))
        either (set (keep (fn [[k v]] (when (= :either v) k)) truth))]
    (assoc (list-score must found {:optional either}) :either (vec (sort either)))))

;;; ---------------------------------------------------------------- harder tasks (H1-H8)

(def hard-keys (delay (edn/read-string (slurp (str root "/tools/ab/hard_keys.edn")))))

(defn full-names
  "Extracted names → the key's names: backticks and leading #' dropped, a bare name or one with a
  shortened namespace resolved when it fits exactly one of the known names."
  [known names]
  (set (for [n names
             :let [n (str/replace (str/trim (str n)) #"[`]|^#'" "")
                   fits (filter #(or (str/ends-with? % (str "." n)) (str/ends-with? % (str "/" n))) known)]]
         (if (or (known n) (not= 1 (count fits))) n (first fits)))))

(defn check-names [task answer what opts]
  (let [{:keys [key optional]} (@hard-keys task)
        known (into (set key) optional)
        r (extract (str "List every " what " as fully qualified names, namespace/name. The answer may group "
                        "names under a namespace heading: join the two. Take only what the answer finally "
                        "includes: leave out items it rules out or excludes, and leave out functions that "
                        "are only mentioned as steps in a call path.")
                   answer fqns-schema)]
    (list-score key (full-names known (:functions r)) (merge {:optional (set optional)} opts))))

(defmethod check "H1" [_ answer]
  (check-names :H1 answer (str "function the answer says can itself open an outgoing network connection (HTTP or socket, directly or "
                               "through calls, protocols or multimethods; its main list). Leave out functions the answer sets apart as "
                               "conditional or a matter of definition: only DNS, only through an external program or a pod download, "
                               "only through whatever tool, module, callback or code is passed in or registered. The items are each a") {:recall-min 0.9 :wrong-max 2}))
(defmethod check "H2" [_ answer]
  (check-names :H2 answer "function the answer says writes, changes or deletes files and is reached by no test" {:recall-min 0.9 :wrong-max 2}))
(defmethod check "H3" [_ answer]
  (check-names :H3 answer "public function the answer says can draw random values in 0.9.0 but could not in 0.8.0" {:recall-min 1.0 :wrong-max 0}))
(defmethod check "H4" [_ answer]
  (check-names :H4 answer "deftest the answer says can execute one of the changed functions" {:recall-min 1.0 :wrong-max 3}))

(defmethod check "H5" [_ answer]
  (let [truth (get-in @hard-keys [:H5 :key])
        sites (:sites (extract (str "List every call site the answer gives for ai-orchestrator.core/list-instances, as file path and "
                                    "line number. Expand lists of lines into separate entries. Leave out sites it rules out.")
                               answer {:type "object" :properties {:sites {:type "array" :items {:type "object" :properties {:file {:type "string"} :line {:type "integer"}} :required ["file" "line"]}}}
                                       :required ["sites"]}))
        found (set (for [{:keys [file line]} sites :let [f (str/replace (str file) #"^\./|`" "") s (str f ":" line)]]
                     (or (first (filter #(or (= % s) (str/ends-with? % (str "/" s))) truth)) s)))]
    (list-score truth found {:recall-min 1.0 :wrong-max 0})))

(defmethod check "H8" [_ answer]
  (let [truth (:H8 @hard-keys)
        r (extract (str "The answer discusses seven calls, identified by file and line. For each of these: " (str/join ", " (sort (keys truth)))
                        ", give: call (that file and line, not the code of the call), method = the dispatch value of the -signing-keypair method "
                        "the answer says runs, as a Clojure vector, or \"none\" if it says no method runs; random = whether it says "
                        "the call draws random values; store = \"none\", \"reads\" or \"writes\" (the default key store; writes "
                        "wins when it says both).")
                   answer {:type "object"
                           :properties {:calls {:type "array"
                                                :items {:type "object"
                                                        :properties {:call {:type "string" :enum (vec (sort (keys truth)))} :method {:type "string"} :random {:type "boolean"}
                                                                     :store {:type "string" :enum ["none" "reads" "writes"]}}
                                                        :required ["call" "method" "random" "store"]}}}
                           :required ["calls"]})
        by-call (into {} (map (juxt #(str/replace (:call %) #"^.*/|`" "") identity)) (:calls r))
        norm #(str/replace (str %) #"[`\s,]" "")
        methods-wrong (vec (for [[c t] truth :when (not= (norm (:method t)) (norm (:method (by-call c))))] [c (:method (by-call c))]))
        flags-wrong (vec (for [[c t] truth k [:random :store] :when (not= (k t) (k (by-call c)))] [c k (k (by-call c))]))]
    {:success (and (empty? methods-wrong) (<= (count flags-wrong) 1))
     :recall (/ (- 7.0 (count methods-wrong)) 7) :truth 7 :missing methods-wrong :wrong flags-wrong}))

(defn clone-sh [clone] (fn [& args] (apply p/shell {:dir clone :out :string :err :string :continue true :in ""} args)))

(defn ran-tests "\"Ran 238 tests …\" → 238" [out] (some-> (re-find #"Ran (\d+) tests" (str out)) second parse-long))

(defmethod check "H6" [{:keys [clone]} _]
  (let [sh (clone-sh clone)
        bb (future (sh "bb" "-e" "(require 'signet.suite) (signet.suite/-main \"sodium\")"))
        jvm (future (sh "clojure" "-M:test:sodium"))
        ;; the error type both ways in, whatever the agent did to the tests
        types (sh "bb" "-e" (str "(require 'signet.key 'signet.kid) (defn t [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (:type (ex-data e)))))"
                                 "(prn [(t #((resolve 'signet.kid/kid->public-key) \"no kid\")) (t #(signet.key/kid->hex \"no kid\"))"
                                 "      (some? (resolve 'signet.key/kid->public-key))])"))
        kondo (sh "clj-kondo" "--cache" "false" "--lint" "src" "test" "--config" "{:output {:format :edn} :analysis true}")
        {:keys [analysis findings]} (edn/read-string {:default tagged-literal} (:out kondo))
        old? #(and (= 'signet.key (or (:to %) (:ns %))) (= 'kid->public-key (:name %)))
        problems (cond-> []
                   (not (zero? (:exit @bb))) (conj [:bb-suite (last (str/split-lines (:out @bb)))])
                   (not (zero? (:exit @jvm))) (conj [:jvm-suite (last (str/split-lines (:out @jvm)))])
                   (< (or (ran-tests (:out @bb)) 0) 238) (conj [:tests-missing-bb (ran-tests (:out @bb))])
                   (< (or (ran-tests (:out @jvm)) 0) 248) (conj [:tests-missing-jvm (ran-tests (:out @jvm))])
                   (not= "[:signet.key/malformed-kid :signet.key/malformed-kid false]" (str/trim (:out types)))
                   (conj [:error-types-or-old-name (str/trim (str (:out types) (:err types)))])
                   (some #(= :error (:level %)) findings) (conj [:kondo (mapv :message (filter #(= :error (:level %)) findings))])
                   (some old? (concat (:var-definitions analysis) (:var-usages analysis))) (conj [:old-name-left]))]
    {:success (empty? problems) :problems problems}))

(defmethod check "H7" [{:keys [clone commit]} _]
  (let [sh (clone-sh clone)
        run-suite #(sh "bb" "test:bb")
        own (run-suite)
        hidden (fs/path clone "test/stroopwafel/h7_hidden_test.clj")
        _ (fs/copy (str root "/tools/ab/hidden/stroopwafel/h7_hidden_test.clj") hidden {:replace-existing true})
        with-hidden (try (run-suite) (finally (fs/delete hidden)))
        _ (sh "git" "add" "-AN") ; new files show up in the diff
        added (filter #(re-find #"^\+[^+]" %) (str/split-lines (:out (sh "git" "diff" commit "--" "src"))))
        kondo (sh "clj-kondo" "--cache" "false" "--lint" "src" "test")
        problems (cond-> []
                   (not (zero? (:exit own))) (conj [:suite (last (str/split-lines (:out own)))])
                   (<= (or (ran-tests (:out own)) 0) 123) (conj [:no-new-test (ran-tests (:out own))])
                   (not (zero? (:exit with-hidden)))
                   (conj [:hidden-test (vec (distinct (map second (re-seq #"(?m)^(?:FAIL|ERROR) in \(([^)]*)\)" (:out with-hidden)))))])
                   (some #(re-find #"\^:dynamic|\(defonce |\(def[^n]\S* .*\((atom|volatile!)|alter-var-root|with-redefs" %) added) (conj [:global-state])
                   (re-find #": error: " (:out kondo)) (conj [:kondo]))]
    {:success (empty? problems) :problems problems}))

(defmethod check :default [s _] {:success nil :note (str "no checker for " (:task s))})

(defn check-run [dir]
  (let [summary (edn/read-string (slurp (str dir "/summary.edn")))
        answer (slurp (str dir "/answer.md"))
        once #(try (check summary answer) (catch Exception e {:success nil :error (ex-message e) :data (ex-data e)}))
        ;; the extraction is a model call and not stable: answer-reading tasks are checked three
        ;; times and the majority verdict wins (T12 runs the repo's tests: once is enough)
        r (if (#{"T12" "H6" "H7"} (:task summary))
            (once)
            (let [rs (mapv deref (doall (repeatedly 3 #(future (once))))) ; three reads at the same time
                  verdict (->> rs (map :success) frequencies (sort-by (comp - val)) ffirst)]
              (assoc (first (filter #(= verdict (:success %)) rs))
                     :votes (mapv :success rs))))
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
                 (select-keys r [:recall :missing :wrong :error :tests-pass :new-test :outside-retry :problems]))))))
