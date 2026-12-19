(ns sheet
  "S4 labeling helper (M3). A bb client of the codegraph server.
    bb tools/s4/sheet.clj make  [out.md]   write the labeling sheet
    bb tools/s4/sheet.clj score [in.md]    score labels against inferred effects
  Needs CG_SOCKET (or the default socket) and indexed commit snapshots of the 3 test repos."
  (:require [clojure.edn :as edn]
            [clojure.string :as str])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

(def default-sheet "docs/design/s4-labeling.md")
(def home (System/getProperty "user.home"))

(def vocabulary
  [:io/fs :io/net :io/process :io/console :io/log :state/write :state/read :state/define
   :nondet :concurrency :eval :unknown/java :unknown/external :unknown/param :unknown/dispatch])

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

;;; ---------------------------------------------------------------- make

(defn- fmt-set [xs] (str "#{" (str/join " " (sort-by str xs)) "}"))

(defn- section [i snap [fqn path row hash] reason]
  (let [{:keys [items]} (call {:op :effects :snap snap :args {:name (str fqn)}})
        e (first (filter #(= :clj (:lang %)) items))
        src (-> (call {:op :source :snap snap :args {:name (str fqn)}}) :items first :source (or ""))
        lines (str/split-lines src)
        src (if (> (count lines) 60) (str (str/join "\n" (take 60 lines)) "\n;; … (" (- (count lines) 60) " more lines)") src)]
    (str "### " i ". " fqn "\n\n"
         "- Where: `" path ":" row "` · snapshot `" (subs snap 0 (min 19 (count snap))) "` · hash `" (subs hash 0 12) "`"
         (when reason (str " · " reason)) "\n"
         "- Inferred: `" (fmt-set (:effects e)) "` (" (str/join ", " (map name (:views e)))
         (when (= :declared (:source e)) ", declared") ")\n"
         (str/join (for [[eff chain] (:why e)]
                     (str "  - `" eff "` ← " (str/join " → " chain) "\n")))
         "- [ ] inferred is right\n"
         "- Label: \n"
         "- Notes: \n\n"
         "```clojure\n" src "\n```\n")))

(defn make [out]
  (let [snaps (into {} (for [r ["stroopwafel" "signet" "bb-mcp-server"]] [r (commit-snap r)]))
        cand (into {} (for [[r s] snaps] [r (candidates s)]))
        by-fqn (into {} (for [[r cs] cand, c cs] [(first c) [r c]]))
        forced (concat [['signet.sign/verify-edn "T6"]]
                       (for [[f] (get cand "bb-mcp-server")
                             :when (= "bb-mcp-server.port-registry" (namespace f))]
                         [f "T8"]))
        forced-fqns (set (map first forced))
        randoms (concat (for [c (sample (get cand "signet") 30 4001)] [(first c) nil])
                        (for [c (sample (get cand "bb-mcp-server") 40 4002)] [(first c) nil])
                        (for [c (sample (get cand "stroopwafel") 13 4003)] [(first c) nil]))
        picks (concat forced (remove #(forced-fqns (first %)) randoms))
        sections (map-indexed (fn [i [f reason]]
                                (let [[r c] (by-fqn f)]
                                  (section (inc i) (snaps r) c reason)))
                              picks)]
    (spit out
          (str "# S4 effect labeling sheet\n\n"
               "**Status:** for Frank to label. Generated " (java.time.LocalDate/now) " by `bb tools/s4/sheet.clj make` from the pinned commit snapshots. Score with `bb tools/s4/sheet.clj score`.\n\n"
               "## How to label\n\n"
               "For each var, give its real effects (what calling it can do, directly or through what it calls):\n\n"
               "- If the inferred set is right, tick `- [x] inferred is right` and move on.\n"
               "- Otherwise write the correct set as EDN after `Label:`, e.g. `Label: #{:io/fs :state/read}`; `#{}` means pure.\n"
               "- `Notes:` is optional (why, or what the analysis missed).\n"
               "- Vocabulary (design §7.2): " (str/join ", " (map #(str "`" % "`") vocabulary)) ".\n"
               "- Label from the code as it is at the snapshot. The hash pins each label to that version of the var.\n"
               "- Effects of a `def` initializer happen at load time; label a value def by what *referencing* it does (usually pure).\n\n"
               "## Open questions\n\n- None yet.\n\n"
               "## Vars\n\n"
               (str/join "\n" sections)))
    (println "wrote" out "with" (count picks) "vars:" (count forced) "forced (T6, T8) +" (- (count picks) (count forced)) "random")))

;;; ---------------------------------------------------------------- score

(defn parse-sheet [text]
  (for [block (rest (str/split text #"\n### "))
        :let [[_ fqn] (re-find #"^\d+\. (\S+)" block)
              inferred (some-> (re-find #"- Inferred: `([^`]*)`" block) second edn/read-string)
              views (some-> (re-find #"- Inferred: `[^`]*` \(([^)]*)\)" block) second (str/split #",\s*") set)
              ticked (re-find #"- \[[xX]\] inferred is right" block)
              label (some-> (re-find #"- Label:[ \t]*(\S[^\n]*)" block) second str/trim not-empty
                            (str/replace #"^`|`$" "") edn/read-string)]
        :when fqn]
    {:fqn fqn :inferred inferred :views views
     :label (cond label (set label) ticked inferred :else nil)}))

(defn score [in]
  (let [rows (parse-sheet (slurp in))
        labeled (filter :label rows)
        n (count labeled)
        pure-inferred (filter #(contains? (:views %) "pure") labeled)
        false-pure (filter #(seq (remove (fn [e] (= "unknown" (namespace e))) (:label %))) pure-inferred)
        unknown-only (filter #(contains? (:views %) "unknown") rows)
        exact (filter #(= (:inferred %) (:label %)) labeled)
        effs (set (mapcat #(concat (:inferred %) (:label %)) labeled))
        per-eff (for [e (sort-by str effs)
                      :let [tp (count (filter #(and ((:inferred %) e) ((:label %) e)) labeled))
                            fp (count (filter #(and ((:inferred %) e) (not ((:label %) e))) labeled))
                            fn (count (filter #(and (not ((:inferred %) e)) ((:label %) e)) labeled))]]
                  [e tp fp fn])]
    (println (format "vars: %d  labeled: %d  exact: %d (%.0f%%)" (count rows) n (count exact) (* 100.0 (/ (count exact) (max 1 n)))))
    (println (format "false-pure: %d of %d labeled (%.1f%%; S4 target ≤ 2%%)" (count false-pure) n (* 100.0 (/ (count false-pure) (max 1 n)))))
    (println (format "unknown-only inferred: %d of %d (%.1f%%; S4 target ≤ 20%%)" (count unknown-only) (count rows) (* 100.0 (/ (count unknown-only) (max 1 (count rows))))))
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
    "score" (score (or path default-sheet))
    (println "usage: bb tools/s4/sheet.clj make|score [path]")))
