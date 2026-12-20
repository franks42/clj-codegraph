;; S4 model panel (notes.md, decided 2026-12-20): several LLMs label the S4
;; sheet's functions blind; unanimous answers become labels, the rest go to Frank.
;;
;;   bb tools/s4/panel.clj make  [sheet]   write the packet to docs/design/s4-panel/
;;   bb tools/s4/panel.clj merge           read responses/, write consensus.edn and results.md
;;
;; `make` needs the daemon (bin/cg-daemon) with the sheet's commit snapshots indexed.
;; The packet is blind: it shows each function's source and the source of the
;; project functions it calls, never our analysis's answer.
(require '[cheshire.core :as json]
         '[clojure.edn :as edn]
         '[clojure.java.io :as io]
         '[clojure.pprint :as pp]
         '[clojure.set :as set]
         '[clojure.string :as str])
(import '[java.net UnixDomainSocketAddress]
        '[java.nio.channels Channels SocketChannel])

(def home (System/getProperty "user.home"))
(def default-sheet "docs/design/s4-labeling.md")
(def out-dir "docs/design/s4-panel")
(def prompt-file "tools/s4/panel-prompt.md")
(def batch-size 15)
(def callee-line-budget 250)   ; lines of callee source per function
(def max-callees-with-source 25)

(def vocabulary
  #{:io/fs :io/net :io/process :io/console :io/log :state/write :state/read :state/define
    :nondet :concurrency :eval :unknown/java :unknown/external :unknown/param :unknown/dispatch})

;;; ---------------------------------------------------------------- daemon

(defn socket-path []
  (or (System/getenv "CG_SOCKET") (str home "/.clj-codegraph/cg.sock")))

(defn call [req]
  (with-open [ch (SocketChannel/open (UnixDomainSocketAddress/of ^String (socket-path)))]
    (let [w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
          r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
      (.println w (pr-str (assoc req :req-id (str (random-uuid)) :client "s4-panel" :timeout-ms 60000)))
      (.flush w)
      (let [resp (edn/read-string (.readLine r))]
        (if (contains? resp :ok) (:ok resp) (throw (ex-info (str (:error resp)) resp)))))))

;;; ---------------------------------------------------------------- sheet

(defn sheet-vars
  "[{:n :fqn :snap-prefix :path :row}] in sheet order."
  [text]
  (for [block (rest (str/split text #"\n### "))
        :let [[_ n fqn] (re-find #"^(\d+)\. (\S+)" block)
              [_ path row] (re-find #"- Where: `([^`:]+):(\d+)`" block)
              [_ snap] (re-find #"snapshot `(commit:[0-9a-f]+)`" block)]
        :when (and fqn snap)]
    {:n (parse-long n) :fqn fqn :snap-prefix snap :path path :row (parse-long row)}))

(defn full-snap-ids []
  (map :snap/id (call {:op :snapshots})))

;;; ---------------------------------------------------------------- packet

(defn source-of [snap fqn]
  (try
    (let [items (:items (call {:op :source :snap snap :args {:name fqn}}))
          item (or (first (filter #(= :clj (:lang %)) items)) (first items))]
      item)
    (catch Exception _ nil)))

(defn context-for
  "Own source, project callees with source (within budget), callees without
  source, and library callees, for one function."
  [snap fqn]
  (let [own (source-of snap fqn)
        cs (:items (call {:op :callees :snap snap :args {:name fqn :depth 6 :external true :limit 2000}}))
        internal (->> cs (filter :in-snapshot) (sort-by (juxt :depth (comp str :fqn))))
        external (->> cs (remove :in-snapshot) (map (comp str :fqn)) (remove #(str/starts-with? % "?/")) distinct sort)
        unresolved (->> cs (remove :in-snapshot) (map (comp str :fqn)) (filter #(str/starts-with? % "?/")) distinct sort)
        [with-src without-src]
        (loop [todo internal lines 0 with [] without []]
          (if-let [c (first todo)]
            (let [s (source-of snap (str (:fqn c)))
                  n (count (str/split-lines (or (:source s) "")))]
              (if (and s (< (count with) max-callees-with-source) (<= (+ lines n) callee-line-budget))
                (recur (rest todo) (+ lines n) (conj with (assoc c :src s)) without)
                (recur (rest todo) lines with (conj without c))))
            [with without]))]
    {:own own :with-src with-src :without-src without-src :external external :unresolved unresolved}))

(defn render-var [i fqn {:keys [own with-src without-src external unresolved]}]
  (str "\n---\n\n### " i ". " fqn "\n\n"
       "Defined in `" (:path own) "`:\n\n"
       "```clojure\n" (:source own) "\n```\n"
       (when (seq with-src)
         (str "\nProject functions it calls, directly or indirectly (source):\n"
              (apply str (for [c with-src]
                           (str "\n`" (:fqn c) "` in `" (get-in c [:src :path]) "`:\n\n```clojure\n"
                                (get-in c [:src :source]) "\n```\n")))))
       (when (seq without-src)
         (str "\nMore project functions it calls (source left out for space): "
              (str/join ", " (map #(str "`" (:fqn %) "`") without-src)) "\n"))
       (when (seq external)
         (str "\nLibrary functions it calls, directly or through the project functions above: "
              (str/join ", " (map #(str "`" % "`") external)) "\n"))
       (when (seq unresolved)
         (str "\nCalls the static analysis couldn't resolve to a namespace: "
              (str/join ", " (map #(str "`" (subs % 2) "`") unresolved)) "\n"))))

(defn readme [batches]
  (str "# S4 model panel packet\n\n"
       "Generated by `bb tools/s4/panel.clj make` from `docs/design/s4-labeling.md`. See `docs/design/notes.md` (Open questions, S4 labels by a model panel) for the method.\n\n"
       "## How to run it (Devin)\n\n"
       "**Keep it blind and hands-off.** The point is independent opinions, so:\n\n"
       "- Give each model only the batch file's text, nothing else from this repo. Never show it `docs/design/s4-labeling.md`, `results.md`, `consensus.edn`, other models' replies, or the project source: they contain the static analysis's answers or other opinions.\n"
       "- If the model can use tools (file access, browsing, code execution), turn them off or use a plain chat.\n"
       "- Don't summarize, fix, reformat or complete the replies yourself; save them verbatim.\n"
       "- Don't change anything else in the repo, and don't run anything except the merge in step 4.\n\n"
       "1. For each model (`gemini`, `chatgpt`, `qwen`) and each batch file below: start a **fresh conversation**, send the **whole batch file** as the message, and nothing else.\n"
       "2. Save the model's reply **verbatim** as `responses/<model>/<batch name>.jsonl`, e.g. `responses/gemini/batch-01.jsonl`. Code fences or stray text around the JSON lines are fine; the merge script strips them.\n"
       "3. Use the most capable model each service offers, with default settings. If a reply is cut off, ask once for \"the remaining lines\" and append them to the same file.\n"
       "4. When all files are in, run `bb tools/s4/panel.clj merge`. It writes `consensus.edn` and `results.md`; `results.md` lists the functions for Frank to decide.\n\n"
       "**Or, one file per model:** send `all.md` (all " (reduce + (map (comp count :fqns) batches)) " functions, about 85k tokens) in one fresh conversation instead of the batches, and save the reply as `responses/<model>/all.jsonl`. It needs a model with a large context (Gemini, current ChatGPT; check Qwen's limit). Long prompts can get less careful answers, so check that the reply has one line per function; ask for \"the remaining lines\" if it stops early. Use either the batches or `all.md` for a given model, not both: if both are there, the batch answers win.\n\n"
       "Model names are directory names: any other model works too (`responses/<name>/…`).\n\n"
       "## Batches\n\n"
       "| File | Functions |\n| ---- | --------- |\n"
       (apply str (for [{:keys [file fqns]} batches] (str "| `" file "` | " (count fqns) " |\n")))
       "\nThe packet is blind: it never shows the static analysis's answer.\n"))

(defn make [sheet]
  (let [vars (sheet-vars (slurp sheet))
        ids (full-snap-ids)
        snap-of (fn [prefix] (or (first (filter #(str/starts-with? % prefix) ids))
                                 (throw (ex-info (str "snapshot not indexed in the daemon: " prefix) {}))))
        prompt (slurp prompt-file)
        ctxs (mapv (fn [v]
                     (binding [*out* *err*] (print ".") (flush))
                     (context-for (snap-of (:snap-prefix v)) (:fqn v)))
                   vars)
        doc (fn [vs cs]
              (str prompt "\n## Functions\n"
                   (apply str (map-indexed (fn [i [v c]] (render-var (inc i) (:fqn v) c)) (map vector vs cs)))
                   "\n---\n\nReply with the JSON Lines now: " (count vs) " objects, one per function, in the order above.\n"))
        batches (vec (map-indexed
                      (fn [bi [vs cs]]
                        {:file (format "batch-%02d.md" (inc bi))
                         :fqns (mapv :fqn vs)
                         :text (doc vs cs)})
                      (map vector (partition-all batch-size vars) (partition-all batch-size ctxs))))
        all {:file "all.md" :fqns (mapv :fqn vars) :text (doc vars ctxs)}]
    (io/make-parents (io/file out-dir "x"))
    (doseq [{:keys [file text]} (conj batches all)] (spit (io/file out-dir file) text))
    (spit (io/file out-dir "manifest.edn")
          (with-out-str (pp/pprint {:sheet sheet :generated (str (java.time.Instant/now))
                                    :batches (mapv #(dissoc % :text) batches)
                                    :all (dissoc all :text)})))
    (spit (io/file out-dir "README.md") (readme batches))
    (doseq [m ["gemini" "chatgpt" "qwen"]] (io/make-parents (io/file out-dir "responses" m ".keep")) (spit (io/file out-dir "responses" m ".keep") ""))
    (binding [*out* *err*] (println))
    (println "wrote" (count batches) "batches with" (count vars) "functions to" out-dir)
    (doseq [{:keys [file text]} (conj batches all)]
      (println " " file (count (str/split-lines text)) "lines," (quot (count text) 4) "tokens approx."))))

;;; ---------------------------------------------------------------- merge

(defn ->effect [s]
  (let [k (keyword (str/replace (str/trim (str s)) #"^:" ""))]
    (when (vocabulary k) k)))

(defn parse-response
  "JSON objects in a reply, one per line; code fences and other lines ignored."
  [text]
  (keep (fn [line]
          (let [l (str/trim line)]
            (when (str/starts-with? l "{")
              (try (json/parse-string l true) (catch Exception _ nil)))))
        (str/split-lines text)))

(defn read-answers
  "{model {fqn {:effects #{} :invalid [...] :confidence :reason}}}"
  []
  (let [dir (io/file out-dir "responses")]
    (into {}
          (for [mdir (sort (.listFiles dir)) :when (.isDirectory mdir)
                :let [answers (into {}
                                    (for [f (sort (.listFiles mdir))
                                          :when (str/ends-with? (.getName f) ".jsonl")
                                          o (parse-response (slurp f))
                                          :when (:fqn o)]
                                      (let [raw (:effects o)]
                                        [(:fqn o) {:effects (set (keep ->effect raw))
                                                   :invalid (vec (remove ->effect raw))
                                                   :confidence (:confidence o)
                                                   :reason (:reason o)}])))]
                :when (seq answers)]
            [(.getName mdir) answers]))))

(defn inferred-of
  "Our analysis's effect set per fqn, from the sheet (for the comparison only)."
  [sheet]
  (into {} (for [block (rest (str/split (slurp sheet) #"\n### "))
                 :let [[_ fqn] (re-find #"^\d+\. (\S+)" block)
                       inferred (some-> (re-find #"- Inferred: `([^`]*)`" block) second edn/read-string)]
                 :when fqn]
             [fqn (set inferred)])))

(defn fmt-set [s] (if (empty? s) "`#{}` (pure)" (str "`" (pr-str (into (sorted-set-by #(compare (str %1) (str %2))) s)) "`")))

(def default-observers
  "Models whose answers are recorded and compared but don't vote (Frank, 2026-12-20:
  Qwen4 runs locally as a benchmark)."
  #{"qwen"})

(defn known-effects [s] (set (remove #(= "unknown" (namespace %)) s)))

(def definitions
  "Definition questions that decide several contested functions at once."
  [["D1" "Is forcing a `delay` (`@basis`, `@index`) a state read?"
    "The models split: forcing a delay returns a memoized value (pure), or it reads state (our analysis and Qwen). A `future` or `promise` deref would be `:concurrency` either way."]
   ["D2" "Is checking whether an OS process is alive (`ProcessHandle.isAlive`) `:nondet`, `:io/process`, or `:unknown/java`?"
    "The hosted models say `:nondet` (the answer changes over time without starting or controlling a process); our analysis says `:io/process`; Qwen says `:unknown/java`. It repeats through every port-registry function that calls `process-alive?`."]
   ["D3" "Does acquiring a semaphore or lock (the vault's gate) count as `:concurrency`?"
    "The models split on the signet vault functions (`hmac`, `sign`, `commitment`, `derive!`, `save!`)."]])

(defn merge! [observers]
  (let [{:keys [sheet batches]} (edn/read-string (slurp (io/file out-dir "manifest.edn")))
        fqns (distinct (mapcat :fqns batches))
        answers (read-answers)
        models (sort (keys answers))
        voters (remove observers models)
        obs (filter observers models)
        inferred (inferred-of sheet)
        rows (for [f fqns
                   :let [as (into {} (for [m models :let [a (get-in answers [m f])] :when a] [m a]))
                         vs (keep #(get as %) voters)
                         ks (map (comp known-effects :effects) vs)
                         freq (frequencies ks)
                         [top n] (first (sort-by (comp - val) freq))
                         status (cond (< (count vs) (count voters)) :missing
                                      (= 1 (count freq)) :unanimous
                                      (> n (/ (count vs) 2)) :majority
                                      :else :split)
                         ;; label: the agreed real effects, plus unknowns named by most voters
                         unk (set (for [[e c] (frequencies (mapcat (comp #(remove (set (known-effects %)) %) :effects) vs))
                                        :when (> c (/ (count vs) 2))] e))
                         disputed (when (seq ks) (set/difference (apply set/union ks) (apply set/intersection ks)))]]
               {:fqn f :answers as :status status :disputed disputed
                :label (when (= :unanimous status) (into top unk))
                :inferred (get inferred f)})
        by-status (group-by :status rows)
        unanimous (:unanimous by-status)
        rnd (java.util.Random. 20261220)
        spot (->> unanimous (sort-by :fqn) (sort-by (fn [_] (.nextInt rnd))) (take 3))
        cmp (fn [r] (let [inf (:inferred r) lab (:label r)
                          known #(set (remove (comp #{"unknown"} namespace) %))]
                      (cond (= inf lab) :exact
                            (and (empty? inf) (seq (known lab))) :false-pure
                            (seq (set/difference (known lab) (known inf))) :misses-effect
                            (seq (set/difference (known inf) (known lab))) :extra-effect
                            :else :unknowns-differ)))
        obs-stats (for [o obs
                        :let [base (filter #(and (:label %) (get-in % [:answers o])) unanimous)
                              hit (filter #(= (known-effects (:label %)) (known-effects (get-in % [:answers o :effects]))) base)]]
                    [o (count hit) (count base)])
        fmt-answer (fn [[m a]]
                     (str "- " m (when (observers m) " (observer)") ": " (fmt-set (:effects a)) " · " (:confidence a) " · " (:reason a)
                          (when (seq (:invalid a)) (str " · invalid names: " (str/join ", " (:invalid a))))
                          "\n"))
        voter-first (fn [as] (sort-by (fn [[m]] [(boolean (observers m)) m]) as))]
    (spit (io/file out-dir "consensus.edn")
          (with-out-str
            (pp/pprint (into (sorted-map)
                             (for [r rows]
                               [(:fqn r) (cond-> {:status (:status r)
                                                  :answers (into (sorted-map) (for [[m a] (:answers r)] [m (:effects a)]))}
                                           (:label r) (assoc :label (:label r)))])))))
    (spit (io/file out-dir "results.md")
          (str "# S4 model panel results\n\n"
               "Generated by `bb tools/s4/panel.clj merge` on " (java.time.LocalDate/now) ". "
               "Voters: " (str/join ", " voters) ". Observers (recorded, not voting): " (if (seq obs) (str/join ", " obs) "none") ".\n\n"
               "## Summary\n\n"
               "A function is settled when all voters give the same **real** effects; differences only in `unknown/*` effects don't count (S4 scores real effects). Its label is those effects plus any `unknown/*` effect most voters named.\n\n"
               "| Agreement among voters | Functions |\n| ---------------------- | --------- |\n"
               (apply str (for [s [:unanimous :majority :split :missing]]
                            (format "| %-22s | %-9d |\n" (name s) (count (get by-status s)))))
               "\n**Our analysis against the settled labels** (preliminary; the S4 score uses Frank's decisions too): "
               (str/join ", " (for [[k v] (sort-by key (frequencies (map cmp unanimous)))] (str (name k) " " v))) ".\n"
               (apply str (for [[o h b] obs-stats]
                            (format "\n**Observer %s** matches the settled real effects on %d of %d functions (%.0f%%).\n" o h b (* 100.0 (/ h (max 1 b))))))
               "\n## For Frank: definitions first\n\n"
               "Each answer decides several functions below at once. Write it after `Answer:`; I then apply it to the functions it covers.\n"
               (apply str (for [[id q why] definitions]
                            (str "\n### " id ". " q "\n\n" why "\n\n- Answer: \n")))
               "\n## For Frank: the voters disagree\n\n"
               "`Disputed` lists the real effects some voters named and others didn't. Write your answer after `Decision:` as an effect set, e.g. `#{:io/fs :state/read}` or `#{}`, or leave it until the definitions are applied.\n"
               (apply str
                      (for [r (concat (:split by-status) (:majority by-status) (:missing by-status))]
                        (str "\n### " (:fqn r) " (" (name (:status r)) ")\n\n"
                             "- Disputed: " (if (seq (:disputed r)) (fmt-set (:disputed r)) "none") " · our analysis: " (fmt-set (or (:inferred r) #{})) "\n"
                             (apply str (map fmt-answer (voter-first (:answers r))))
                             "- Decision: \n")))
               "\n## For Frank: spot checks of settled answers\n\n"
               "Shared blind spots don't show up as disagreement. Please check these 3 randomly chosen settled answers; write `ok` or the right set after `Check:`.\n"
               (apply str
                      (for [r spot]
                        (str "\n### " (:fqn r) "\n\n- Panel: " (fmt-set (:label r)) "\n"
                             (apply str (for [[m a] (voter-first (:answers r))]
                                          (str "  - " m (when (observers m) " (observer)") ": " (:reason a) "\n")))
                             "- Check: \n")))))
    (println "voters:" (str/join ", " voters) "| observers:" (str/join ", " obs))
    (println "agreement:" (into (sorted-map) (update-vals by-status count)))
    (println "our analysis vs settled:" (frequencies (map cmp unanimous)))
    (doseq [[o h b] obs-stats] (println "observer" o "matches settled real effects:" h "of" b))
    (println "wrote" (str out-dir "/consensus.edn") "and" (str out-dir "/results.md"))))

(let [[cmd arg] *command-line-args*]
  (case cmd
    "make" (make (or arg default-sheet))
    "merge" (merge! (if arg (set (str/split arg #",")) default-observers))
    (println "usage: bb tools/s4/panel.clj make [sheet] | merge [observer,observer...]")))
