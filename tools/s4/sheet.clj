(ns sheet
  "S4 labeling and purity survey (M3). A bb client of the codegraph server.
    bb tools/s4/sheet.clj make  [out.md]   write the sheet (keeps labels already in it)
    bb tools/s4/sheet.clj score [in.md]    score labels and summarize the survey
  Needs CG_SOCKET (or the default socket) and indexed commit snapshots of the 3 test repos."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

(def default-sheet "docs/design/s4-labeling.md")
(def home (System/getProperty "user.home"))
(def repos ["stroopwafel" "signet" "bb-mcp-server"])

(def vocabulary
  [:io/fs :io/net :io/process :io/console :io/log :state/write :state/read :state/define
   :nondet :concurrency :eval :unknown/java :unknown/external :unknown/param :unknown/dispatch])

;;; ---------------------------------------------------------------- shades of purity (design O10)

(def read-effects #{:state/read :nondet})
(defn unknown? [e] (= "unknown" (namespace e)))

(defn shade
  "pure > pure-modulo-logging > read-only > impure; unknown when only unknowns are left to decide."
  [effs]
  (let [effs (set effs)
        known (remove unknown? effs)
        unk (filter unknown? effs)]
    (cond
      (empty? effs) :pure
      (and (empty? unk) (every? #{:io/log :io/console} known)) :pure-modulo-logging
      (and (empty? unk) (every? read-effects known)) :read-only
      (and (seq unk) (every? read-effects known)) :unknown
      :else :impure)))

(def shade-text
  {:pure "pure" :pure-modulo-logging "pure modulo logging" :read-only "read-only (only state/clock reads)"
   :impure "impure (writes, I/O, processes, eval)"
   :unknown "unknown (unknowns, and nothing that already makes it impure)"})

;;; What an effect's root primitive says about how a signature could stay pure

(def clock-prims '#{java.lang.System/currentTimeMillis java.lang.System/nanoTime java.time.Instant/now
                    java.time.LocalDateTime/now java.time.LocalDate/now java.time.ZonedDateTime/now
                    java.time.OffsetDateTime/now java.time.Clock/systemUTC})
(def random-prims '#{clojure.core/rand clojure.core/rand-int clojure.core/rand-nth clojure.core/shuffle
                     clojure.core/random-uuid clojure.core/random-sample java.util.UUID/randomUUID})
(def config-prims '#{java.lang.System/getenv java.lang.System/getProperty java.time.ZoneId/systemDefault})
(def runtime-prims '#{clojure.core/resolve clojure.core/ns-resolve clojure.core/find-var clojure.core/all-ns
                      clojure.core/find-ns clojure.core/ns-publics clojure.core/ns-interns clojure.core/the-ns
                      clojure.core/requiring-resolve})

(def option-text
  {:time "pass the time as a value (the caller reads the clock)"
   :random "pass randomness as a value (a seed, or the random value itself)"
   :state "pass state as a value (a store/db snapshot, or the atom's current value)"
   :config "pass config/env values in instead of reading them"
   :runtime "pass resolved fns/vars in instead of resolving them at runtime"
   :callback "replace a callback parameter with a value"
   :split "split into a pure core + a convenience wrapper that supplies the defaults"
   :none "not worth it here"})

(def option-order [:time :random :state :config :runtime :callback :split :none])

(defn suggestions
  "From an effects entry's why-chains: [{:kind :reader :prim}] where purity could be kept by passing values."
  [{:keys [why]}]
  (distinct
   (for [[eff chain] why
         :let [prim (last chain)
               reader (when (>= (count chain) 2) (nth chain (- (count chain) 2)))
               kind (cond
                      (= :unknown/param eff) :callback
                      (clock-prims prim) :time
                      (random-prims prim) :random
                      (config-prims prim) :config
                      (runtime-prims prim) :runtime
                      (= 'clojure.core/deref prim) :state)]
         :when kind]
     {:kind kind :reader reader :prim prim})))

;;; ---------------------------------------------------------------- server calls

(defn socket-path []
  (or (System/getenv "CG_SOCKET") (str home "/.clj-codegraph/cg.sock")))

(defn call [req]
  (let [ch (SocketChannel/open (UnixDomainSocketAddress/of ^String (socket-path)))
        w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
        r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
    (.println w (pr-str (assoc req :req-id (str (random-uuid)) :client "s4-sheet" :timeout-ms 60000)))
    (.flush w)
    (let [resp (edn/read-string (.readLine r))]
      (.close ch)
      (if (contains? resp :ok) (:ok resp) (throw (ex-info (str (:error resp)) resp))))))

(defn commit-snap [repo]
  (let [root (str home "/Development/" repo)]
    (->> (call {:op :snapshots})
         (filter #(and (= :commit (:snap/kind %)) (= root (get-in % [:snap/repo :repo/path]))))
         (sort-by :snap/indexed-at) last :snap/id)))

(defn candidates
  "Non-test, non-macro :clj vars in a snapshot: [[fqn path row hash] ...], sorted."
  [snap]
  (->> (call {:op :q :snap snap
              :args {:limit 100000
                     :query (str "[:find ?f ?p ?row ?hash :in $ % ?snap "
                                 ":where (in-snapshot ?snap ?fv) [?v :var/fv ?fv] [?v :var/fqn ?f] "
                                 "[?v :var/lang :clj] [?v :var/macro? false] [?v :var/row ?row] [?v :var/hash ?hash] "
                                 "[(get-else $ ?v :var/test? false) ?t] [(= ?t false)] "
                                 "[?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?p]]")}})
       :items
       (remove (fn [[f p]] (or (str/ends-with? (namespace f) "-test") (str/includes? p "/test/") (str/starts-with? p "test/"))))
       (sort-by (comp str first))
       vec))

(defn sample [cands n seed]
  (let [rnd (java.util.Random. seed)]
    (->> (repeatedly #(nth cands (.nextInt rnd (count cands)))) distinct (take (min n (count cands))) vec)))

(defn effects-of [snap fqn]
  (try (first (filter #(= :clj (:lang %)) (:items (call {:op :effects :snap snap :args {:name (str fqn)}}))))
       (catch Exception _ nil)))

;;; ---------------------------------------------------------------- reading an existing sheet

(defn- blocks [text] (rest (str/split text #"\n### ")))

(defn parse-sheet [text]
  (for [block (blocks text)
        :let [[_ fqn] (re-find #"^\d+\. (\S+)" block)
              inferred (some-> (re-find #"- Inferred: `([^`]*)`" block) second edn/read-string)
              ticked (boolean (re-find #"- \[[xX]\] inferred is right" block))
              label-raw (some-> (re-find #"- Label:[ \t]*(\S[^\n]*)" block) second str/trim not-empty)
              label (some-> label-raw (str/replace #"^`|`$" "") edn/read-string)
              notes (some-> (re-find #"- Notes:[ \t]*(\S[^\n]*)" block) second str/trim)
              purer (set (for [[k t] option-text
                               :when (re-find (re-pattern (str "- \\[[xX]\\] " (java.util.regex.Pattern/quote t))) block)]
                           k))
              other (some-> (re-find #"- \[[xX]\] other:[ \t]*([^\n]*)" block) second str/trim)]
        :when fqn]
    {:fqn fqn :inferred inferred :ticked ticked :label-raw label-raw :notes notes :purer purer :other other
     :label (cond label (set label) ticked inferred :else nil)}))

;;; ---------------------------------------------------------------- make

(defn- fmt-set [xs] (str "#{" (str/join " " (sort-by str xs)) "}"))
(defn- tick [b] (if b "[x]" "[ ]"))

(defn- section [i snap [fqn path row hash] reason old]
  (let [e (effects-of snap fqn)
        effs (:effects e)
        sh (shade effs)
        sugg (suggestions e)
        sugg-by-kind (group-by :kind sugg)
        src (-> (call {:op :source :snap snap :args {:name (str fqn)}}) :items first :source (or ""))
        lines (str/split-lines src)
        src (if (> (count lines) 60) (str (str/join "\n" (take 60 lines)) "\n;; … (" (- (count lines) 60) " more lines)") src)
        options (when (not= :pure sh)
                  (distinct (concat (filter sugg-by-kind option-order) [:split :none])))]
    (str "### " i ". " fqn "\n\n"
         "- Where: `" path ":" row "` · snapshot `" (subs snap 0 (min 19 (count snap))) "` · hash `" (subs hash 0 12) "`"
         (when reason (str " · " reason)) "\n"
         "- Inferred: `" (fmt-set effs) "` · shade **" (name sh) "**"
         (when (= :declared (:source e)) " · declared") "\n"
         (str/join (for [[eff chain] (:why e)]
                     (str "  - `" eff "` ← " (str/join " → " chain) "\n")))
         "- " (tick (:ticked old)) " inferred is right\n"
         "- Label: " (or (:label-raw old) "") "\n"
         (when options
           (str "- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)\n"
                (str/join (for [k options
                                :let [hint (first (sugg-by-kind k))]]
                            (str "  - " (tick (contains? (:purer old) k)) " " (option-text k)
                                 (when hint
                                   (str " ← " (case k :callback "calls a handed-in fn" :state "reads state" :time "reads the clock"
                                                    :random "uses randomness" :config "reads config/env" :runtime "resolves at runtime")
                                        " in `" (:reader hint) "` (`" (:prim hint) "`)"
                                        (when (not= (:reader hint) fqn) ", inherited")))
                                 "\n")))
                "  - " (tick (:other old)) " other: " (or (:other old) "") "\n"))
         "- Notes: " (or (:notes old) "") "\n\n"
         "```clojure\n" src "\n```\n")))

(defn convenience-summary
  "Per repo: shades of all non-test vars, and the reader vars that make the most functions read-only."
  [snaps cand]
  (str/join
   (for [r repos
         :let [snap (snaps r)
               es (keep (fn [[f]] (when-let [e (effects-of snap f)] [f e])) (get cand r))
               shades (frequencies (map (comp shade :effects second) es))
               n (count es)
               ro (filter #(= :read-only (shade (:effects (second %)))) es)
               ;; attribute each read-only var to the readers its read-effects come from
               readers (frequencies (for [[_ e] ro
                                          :let [rs (distinct (keep :reader (suggestions e)))]
                                          :when (= 1 (count rs))]
                                      (first rs)))
               kinds (into {} (for [[_ e] ro, s (suggestions e)] [(:reader s) (:kind s)]))]]
     (str "### " r " (" n " non-test vars)\n\n"
          "| Shade | Vars | Share |\n| ----- | ---- | ----- |\n"
          (str/join (for [k [:pure :pure-modulo-logging :read-only :impure :unknown]
                          :let [c (get shades k 0)]]
                      (format "| %s | %d | %.0f%% |\n" (name k) c (* 100.0 (/ c (max 1 n))))))
          "\n"
          (if (empty? readers)
            "No read-only vars attributable to a single reader.\n\n"
            (str "Read-only vars that would be pure if one reader took its input as a value (top readers):\n\n"
                 "| Reader | Reads | Read-only vars it accounts for |\n| ------ | ----- | ------------------------------ |\n"
                 (str/join (for [[rd c] (take 8 (sort-by (comp - val) readers))]
                             (format "| `%s` | %s | %d |\n" rd (name (or (kinds rd) :state)) c)))
                 "\n"))))))

(defn make [out]
  (let [old (when (.isFile (io/file out)) (into {} (map (juxt :fqn identity) (parse-sheet (slurp out)))))
        snaps (into {} (for [r repos] [r (commit-snap r)]))
        cand (into {} (for [[r s] snaps] [r (candidates s)]))
        ;; FQNs aren't unique across repos (build/install is in signet and stroopwafel): key by repo too
        by-key (into {} (for [[r cs] cand, c cs] [[r (first c)] [r c]]))
        forced (concat [["signet" 'signet.sign/verify-edn "T6"]]
                       (for [[f] (get cand "bb-mcp-server")
                             :when (= "bb-mcp-server.port-registry" (namespace f))]
                         ["bb-mcp-server" f "T8"]))
        forced-keys (set (map (juxt first second) forced))
        randoms (concat (for [c (sample (get cand "signet") 30 4001)] ["signet" (first c) nil])
                        (for [c (sample (get cand "bb-mcp-server") 40 4002)] ["bb-mcp-server" (first c) nil])
                        (for [c (sample (get cand "stroopwafel") 13 4003)] ["stroopwafel" (first c) nil]))
        picks (concat forced (remove #(forced-keys [(first %) (second %)]) randoms))
        sections (map-indexed (fn [i [repo f reason]]
                                (let [[r c] (by-key [repo f])]
                                  (section (inc i) (snaps r) c reason (get old (str f)))))
                              picks)
        kept (count (filter #(or (:ticked %) (:label-raw %) (:notes %) (seq (:purer %))) (vals old)))]
    (spit out
          (str "# S4 effect labeling and purity survey\n\n"
               "**Status:** for Frank to label. Generated " (java.time.LocalDate/now) " by `bb tools/s4/sheet.clj make` from the pinned commit snapshots (labels already in the sheet are kept on regeneration). Score with `bb tools/s4/sheet.clj score`.\n\n"
               "## How to label\n\n"
               "For each var, give its real effects (what calling it can do, directly or through what it calls):\n\n"
               "- If the inferred set is right, tick `- [x] inferred is right` and move on.\n"
               "- Otherwise write the correct set as EDN after `Label:`, e.g. `Label: #{:io/fs :state/read}`; `#{}` means pure.\n"
               "- Vocabulary (design §7.2): " (str/join ", " (map #(str "`" % "`") vocabulary)) ".\n"
               "- Label from the code as it is at the snapshot. The hash pins each label to that version of the var.\n"
               "- Effects of a `def` initializer happen at load time; label a value def by what *referencing* it does (usually pure).\n\n"
               "## Shades of purity (design O10)\n\n"
               "Each var shows its inferred shade; your label determines its real one:\n\n"
               "1. **pure**: no effects; same arguments, same result.\n"
               "2. **pure modulo logging**: only logging or console output.\n"
               "3. **read-only**: only reads of mutable state or the clock (`:state/read`, `:nondet`); safe to call, but the result can change over time.\n"
               "4. **impure**: writes state, does I/O, starts processes, evaluates code.\n"
               "5. **unknown**: the analysis can't tell (unknown library, Java, handed-in functions), and nothing it does know already makes the var impure. (Broader than S4's \"unknown only\" metric, which counts vars whose effects are all unknown.)\n\n"
               "## Purer by signature?\n\n"
               "For each non-pure var the sheet asks whether a different signature would keep it purer: the caller passes in a *value* (the time, a store or db snapshot, config) instead of the function reading it. Passing a *function* instead (a clock or resolver callback) doesn't help: the function becomes higher-order (`:unknown/param`). The usual way to keep the convenience is two functions: a **pure core** that takes every input as a value, and a **convenience wrapper** that reads the defaults (clock, store, env) and calls the core. Callers who want purity call the core.\n\n"
               "Tick what would apply, or `not worth it here`. A `←` marks what the analysis suggests and names the *reader* (the var that actually reads the clock or state), because that's where a split would go; `inherited` means this var only gets the effect from a callee.\n\n"
               "## Convenience cost: how much purity the code gives up\n\n"
               "Computed over all non-test, non-macro vars of the pinned snapshots. \"Read-only\" vars are impure only because they read state or the clock; they would become pure if the reader took that input as a value.\n\n"
               (convenience-summary snaps cand)
               "## Open questions\n\n- None yet.\n\n"
               "## Vars\n\n"
               (str/join "\n" sections)))
    (println "wrote" out "with" (count picks) "vars:" (count forced) "forced (T6, T8) +" (- (count picks) (count forced)) "random;"
             kept "labeled entries carried over")))

;;; ---------------------------------------------------------------- score

(defn panel-labels
  "Labels from the model panel (docs/design/s4-panel): Frank's decisions and spot
  checks in results.md win over unanimous answers in consensus.edn. {fqn #{...}}"
  [dir]
  (let [consensus (edn/read-string (slurp (str dir "/consensus.edn")))
        results (let [f (io/file dir "results.md")] (if (.exists f) (slurp f) ""))
        unanimous (into {} (for [[f {:keys [label]}] consensus :when label] [f label]))
        frank (into {} (for [block (rest (str/split results #"\n### "))
                             :let [[_ fqn] (re-find #"^(\S+)" block)
                                   [_ v] (re-find #"- (?:Decision|Check):[ \t]*(\S[^\n]*)" block)]
                             :when (and fqn v)]
                         [fqn (if (= "ok" (str/trim v)) (get unanimous fqn) (set (edn/read-string (str/replace v "`" ""))))]))]
    (merge unanimous (into {} (remove (comp nil? val) frank)))))

(defn score [in & [panel-dir]]
  (let [panel (when panel-dir (panel-labels panel-dir))
        rows (cond->> (->> (parse-sheet (slurp in))           ; a FQN listed twice counts once
                           (reduce (fn [[seen acc] r] (if (seen (:fqn r)) [seen acc] [(conj seen (:fqn r)) (conj acc r)])) [#{} []])
                           second)
               panel (map (fn [r] (if (or (:label r) (not (contains? panel (:fqn r))))
                                    r
                                    (assoc r :label (get panel (:fqn r)) :from-panel true)))))
        labeled (filter :label rows)
        n (count labeled)
        pure-inferred (filter #(= :pure (shade (:inferred %))) labeled)
        false-pure (filter #(seq (remove unknown? (:label %))) pure-inferred)
        ;; S4's metric is strict: ONLY unknown effects (the survey's "unknown" shade is broader)
        unknown-only (filter #(and (seq (:inferred %)) (every? unknown? (:inferred %))) rows)
        exact (filter #(= (:inferred %) (:label %)) labeled)
        effs (set (mapcat #(concat (:inferred %) (:label %)) labeled))
        per-eff (for [e (sort-by str effs)
                      :let [tp (count (filter #(and ((:inferred %) e) ((:label %) e)) labeled))
                            fp (count (filter #(and ((:inferred %) e) (not ((:label %) e))) labeled))
                            fn (count (filter #(and (not ((:inferred %) e)) ((:label %) e)) labeled))]]
                  [e tp fp fn])
        purer (filter #(seq (disj (:purer %) :none)) rows)]
    (println (format "vars: %d  labeled: %d  exact: %d (%.0f%%)" (count rows) n (count exact) (* 100.0 (/ (count exact) (max 1 n)))))
    (when panel
      (println (format "labels: %d from the sheet, %d from the model panel (%s)"
                       (count (remove :from-panel labeled)) (count (filter :from-panel labeled)) panel-dir)))
    (println (format "false-pure: %d of %d labeled (%.1f%%; S4 target ≤ 2%%)" (count false-pure) n (* 100.0 (/ (count false-pure) (max 1 n)))))
    (println (format "unknown-only inferred: %d of %d (%.1f%%; S4 target ≤ 20%%)" (count unknown-only) (count rows) (* 100.0 (/ (count unknown-only) (max 1 (count rows))))))
    (println "\nshades, inferred → labeled:" (frequencies (map (juxt (comp shade :inferred) (comp shade :label)) labeled)))
    (println "\npurer by signature (ticked):" (frequencies (mapcat :purer rows)))
    (println "vars with a purer-signature tick:" (count purer))
    (println "\nper effect: [effect agree inferred-only label-only]")
    (doseq [r per-eff] (println " " r))
    (when (seq false-pure)
      (println "\nFALSE PURE:")
      (doseq [r false-pure] (println " " (:fqn r) "label" (:label r))))
    (println "\ndisagreements:")
    (doseq [r (remove #(= (:inferred %) (:label %)) labeled)]
      (println " " (:fqn r) "\n     inferred" (:inferred r) "\n     label   " (:label r)))))

(let [[cmd path] *command-line-args*]
  (case cmd
    "make" (make (or path default-sheet))
    "score" (let [args (rest *command-line-args*)
                  panel (second (drop-while #(not= "--panel" %) args))
                  sheet (or (first (remove #(or (= "--panel" %) (= panel %)) args)) default-sheet)]
              (score sheet panel))
    (println "usage: bb tools/s4/sheet.clj make [path] | score [path] [--panel docs/design/s4-panel]")))
