;; Writes docs/design/core-table-review.md from resources/effects/clojure.core.edn, for review in leaf.
;; Run from the repo root: bb tools/effects/core_table_review.clj
(require '[clojure.edn :as edn] '[clojure.string :as str])
(def path "resources/effects/clojure.core.edn")
(def raw (str/split-lines (slurp path)))
(def table (edn/read-string (slurp path)))

(defn fx [v]
  (letfn [(s [x] (if (empty? x) "none" (str/join " " (map #(str "`" % "`") (sort x)))))]
    (if (map? v)
      (str/join "; " (for [[k x] (sort-by (fn [[k]] (if (= k :else) 99 k)) v)]
                       (str (if (= k :else) "other counts" (str k (if (= k 1) " arg" " args"))) ": " (s x))))
      (s v))))

(defn calls-str [v]
  (cond (map? v) (str/join "; " (for [[k x] (sort-by (fn [[k]] (if (= k :else) 99 k)) v)]
                                  (str (if (= k :else) "other counts" (str k " args")) ": " (if (empty? x) "none" (str/join ", " x)))))
        (keyword? v) (name v)
        :else (str/join ", " v)))

;; Walk the lines between two markers, keeping group headings and comments.
(defn section [start end]
  (let [lines (->> (map-indexed (fn [i l] [(inc i) l]) raw)
                   (drop-while #(not (str/includes? (second %) start))) rest
                   (take-while #(not (str/includes? (second %) end))))]
    (loop [[[ln l] & more] lines group nil pending [] out []]
      (if (nil? l) out
          (let [t (str/replace (str/trim l) #"^\{" "")]
            (cond
              (re-find #"^;; ----" t) (recur more (-> t (str/replace #"^;; -+ *" "") (str/replace #" *-+$" "")) [] out)
              (str/starts-with? t ";;") (recur more group (conj pending (str/replace t #"^;; *" "")) out)
              (str/blank? t) (recur more group [] out)
              :else
              (let [[code tail] (str/split t #" ; " 2)
                    code (loop [c (str/trim code)]
                           (if (and (str/ends-with? c "}") (> (count (re-seq #"\}" c)) (count (re-seq #"\{" c))))
                             (recur (subs c 0 (dec (count c)))) c))
                    forms (edn/read-string (str "[" code "]"))
                    note (str/join " " (cond-> pending tail (conj tail)))]
                (recur more group []
                       (into out (for [[n v] (partition 2 forms) :when (symbol? n)] {:line ln :group group :name n :v v :note note}))))))))))

(def effects (section " :effects" " :calls"))
(def calls (section " :calls" " :macros"))

(defn line-of [sym & [start]]
  (let [re (re-pattern (str "(^|[\\s\\[{])" (java.util.regex.Pattern/quote (str sym)) "(?=[\\s\\]}]|$)"))]
    (some (fn [[i l]] (when (re-find re (first (str/split l #";" 2))) i)) (cond->> (map-indexed (fn [i l] [(inc i) l]) raw)
                                                                            start (drop-while #(not= (str/trim (second %)) (str/trim start)))))))
(defn review-line [sym]
  (some (fn [[i l]] (when (re-find (re-pattern (str "^ *\\{?" (java.util.regex.Pattern/quote (str sym)) " \"")) l) i))
        (drop-while #(not (str/includes? (second %) " :review")) (map-indexed (fn [i l] [(inc i) l]) raw))))
(def out (StringBuilder.))
(defn p [& xs] (.append out (str (apply str xs) "\n")))
(defn tbl [header rows]
  (let [all (cons header rows)
        w (apply map (fn [& cs] (apply max 3 (map count cs))) all)
        line (fn [cells] (p "| " (str/join " | " (map (fn [c n] (str c (apply str (repeat (- n (count c)) " ")))) cells w)) " |"))]
    (line header)
    (p "| " (str/join " | " (map #(apply str (repeat % "-")) w)) " |")
    (run! line rows)))

(p "# Review: effects of every `clojure.core` name")
(p)
(p "- **For:** Frank. **Generated** by `tools/effects/core_table_review.clj` from `resources/effects/clojure.core.edn` (draft, not loaded by the analysis). Background: `klara-lessons.md`, P0-a.")
(p "- **What it decides:** the effects each `clojure.core` name adds to a function that uses it. Anything not listed will become unknown, so a missing name is visible, but a name wrongly listed as pure is a silent false pure: that is the error to look for.")
(p "- **Rule used for doubtful cases:** list an effect.")
(def review-order (->> raw (drop-while #(not (str/includes? % " :review"))) rest
                       (keep #(second (re-find #"^ *\{?(\S+) \"" %))) (map symbol)))
(p "- **Numbers:** questions are numbered Q1, Q2, …; the **EDN** column is the entry's line in `clojure.core.edn` (the other pane).")
(p "- **How to comment:** note any line or section in leaf, or write in this file. Each table row and each line of the pure list can take its own note. I fold the answers into the EDN and regenerate this file, so notes belong in leaf or in chat, not in the file.")
(p)
(p "## Open questions")
(p)
(p "All questions answered (rounds 2–5, see Decisions). Notes on any row are still welcome.")
(p)
(doseq [rows (partition-by :group effects) :let [g (:group (first rows))]]
  (p "## Effects: " (if (str/starts-with? g "new: ") (str (str/replace (subs g 5) #" \(Frank[^)]*\)" "") " (new)") "already in the seed, unchanged"))
  (p)
  (tbl ["EDN" "Name" "Effects" "Note"] (for [{:keys [line name v note]} rows] [(str line) (str "`" name "`") (fx v) note]))
  (p))
(p "## Which arguments get called")
(p)
(p "A parameter passed in one of these positions adds `:unknown/param` (positions count from 0). This replaces `:hofs` in the seed.")
(p)
(tbl ["EDN" "Name" "Positions" "Note"] (for [{:keys [line name v note group]} calls] [(str line) (str "`" name "`") (calls-str v) (str/trim (str (when group (str "_" group "_ ")) note))]))
(p)
(let [{:keys [effects none defining]} (:macros table)]
  (p "## Macros")
  (p)
  (tbl ["EDN" "Name" "Effects"] (for [[n v] (sort-by #(line-of (key %) " :macros") effects)] [(str (line-of n " :macros")) (str "`" n "`") (fx v)]))
  (p)
  (p "- **Add nothing themselves** (the code inside is analysed as usual): " (str/join ", " (map #(str "`" % "`") none)) ".")
  (p "- **Define things** (fine at the top level; inside a function they mean `:state/define`): " (str/join ", " (map #(str "`" % "`") defining)) ".")
  (p))
(let [{:keys [effects none]} (:special-forms table)]
  (p "## Special forms")
  (p)
  (p "Not public names, but clj-kondo reports them as `clojure.core` calls, so they must be listed or every `if` turns unknown.")
  (p)
  (doseq [[n v] effects] (p "- `" n "`: " (fx v)))
  (p "- **Add nothing:** " (str/join ", " (map #(str "`" % "`") none)) ". `.` and `new` add nothing here because interop is recorded separately.")
  (p))
(p "## Pure (" (count (:pure table)) " names)")
(p)
(p "One line per first character. Note the line and name the function. In the EDN they are on lines " (line-of '* " :pure") "–" (line-of 'zipmap " :pure") ".")
(p)
(doseq [[c ns] (sort-by key (group-by #(let [f (first (str %))] (if (Character/isLetter f) (Character/toLowerCase f) \#)) (:pure table)))]
  (p "- **" (if (= c \#) "symbols" (str c)) ":** " (str/join ", " (map #(str "`" % "`") (sort-by str ns)))))
(p)
(p "## Decisions")
(p)
(doseq [[i n] (map-indexed vector review-order) :let [why (get (:review table) n)]]
  (let [[_ who text] (re-find #"^decided \(([^)]*)\): (.*)$" why)]
    (p "- **Q" (inc i) " `" n "`** (EDN " (review-line n) ", " who "): " text)))
(p "- **Q14 A function that returns a new mutable object** (Frank, 2026-12-22): not pure, though it changes nothing: it returns a different object every call, a class of its own. New effect `:state/new`, see Q16.")
(p "- **Q15 Writing to an argument** (Frank, 2026-12-22): plain `:state/write` for now.")
(p "- **Q16 Two new effects** (Frank, 2026-12-22): the names `:state/new` and `:nondet/run` stand. Neither changes anything, so both stay safe to run without approval (O6); neither counts as `:deterministic`. Design §7.2 lists them; `effects.clj` follows with P0.")
(p "- **Q17 Local objects stay pure** (Frank, 2026-12-22): what happens behind the curtain doesn't matter as long as the same input gives the same result. P0-b drops `:state/new` when the new object never leaves the function.")
(p "- **Q18 Second-look list** (Frank, 2026-12-22): OK as applied.")
(p "- **Q19 `:concurrency` for atom, ref and agent only** (Frank, 2026-12-22): OK; `volatile!` has `:state/new` alone.")
(p "- **Q20 Reading an argument** (Frank, 2026-12-22, round 4): pure means the same argument *values* give the same result, and an array's value is its contents at the call. So `nth`, `get`, `count`, `seq` and `aget` reading what they are given are pure; this reverses Q3. Making a mutable object that leaves the function (`:state/new`) or changing one (`:state/write`) is an effect, and so is reading state the function isn't given. The definition is in design §7.1.")
(p "- **Q21 The three signet functions** (Frank, 2026-12-22, round 4, settled by Q22): all three are pure. `le-bytes->bigint` reads its argument (Q20); the nonce functions return arrays, which are values (Q22).")
(p "- **Q22 Arrays are values** (Frank, 2026-12-22, round 5): judge by intent, not by Clojure's `=`, which compares arrays by identity: any function given two arrays with the same bytes returns the same result. Making or copying an array adds nothing (the array makers, `aclone`, `amap`); writing to one from outside the function is `:state/write`. `:state/new` stays for reference types, whose identity is the point (`atom`, `ref`, `agent`, `volatile!`, `promise`, `transient`, `re-matcher`, `chunk-buffer`). Narrows Q4. Written into design §7.1.")
(spit "docs/design/core-table-review.md" (str out))
(println "wrote docs/design/core-table-review.md")
