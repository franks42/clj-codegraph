(ns s1
  "M2 acceptance (S1): compare `callers` (depth 1, commit snapshot) with
  clojure-lsp references on random vars. clojure-lsp runs on `git archive`
  exports in the scratchpad, never on the repos (it writes a .lsp cache).
  Run: CG_SOCKET=... bb spikes/m2/s1.clj <n-per-repo...>"
  (:require [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.string :as str])
  (:import [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

(def scratch "/private/tmp/claude-501/s/283566966466/scratchpad")
(def home (System/getProperty "user.home"))

(defn call [req]
  (let [ch (SocketChannel/open (UnixDomainSocketAddress/of ^String (System/getenv "CG_SOCKET")))
        w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
        r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
    (.println w (pr-str (assoc req :req-id (str (random-uuid)) :client "s1")))
    (.flush w)
    (let [resp (edn/read-string (.readLine r))]
      (.close ch)
      (if (contains? resp :ok) (:ok resp) (throw (ex-info (:error resp) resp))))))

(defn commit-snap [repo]
  (let [root (str home "/Development/" repo)]
    (->> (call {:op :snapshots})
         (filter #(and (= :commit (:snap/kind %)) (= root (get-in % [:snap/repo :repo/path]))))
         first :snap/id)))

(defn source-paths [export-dir]
  (let [out (:out (p/shell {:dir export-dir :out :string :err :string}
                           "clojure-lsp" "dump" "--project-root" "." "--output" "{:filter-keys [:source-paths]}"))]
    (mapv #(str (subs % (inc (count export-dir))) "/") (:source-paths (edn/read-string out)))))

(defn sample-vars [snap src-prefixes n seed]
  (let [rows (:items (call {:op :q :snap snap
                            :args {:limit 100000
                                   :query (str "[:find ?f ?p ?row ?end ?by :in $ % ?snap "
                                               ":where (in-snapshot ?snap ?fv) [?v :var/fv ?fv] [?v :var/fqn ?f] "
                                               "[?v :var/lang :clj] [?v :var/row ?row] [?v :var/end-row ?end] [?v :var/defined-by ?by] "
                                               "[?e :entry/fv ?fv] [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/path ?p]]")}}))
        in-src (filter (fn [[_ p]] (some #(str/starts-with? p %) src-prefixes)) rows)
        ;; FQNs defined more than once in the snapshot (vendored copies) are left out
        dup (set (keep (fn [[f c]] (when (> c 1) f)) (frequencies (map first rows))))
        cands (vec (sort-by (comp str first) (remove #(dup (first %)) in-src)))
        rnd (java.util.Random. seed)]
    (->> (repeatedly #(nth cands (.nextInt rnd (count cands)))) distinct (take n) vec)))

(defn lsp-refs [export-dir fqn def-path def-row def-end defined-by]
  (let [{:keys [out]} (p/shell {:dir export-dir :out :string :err :string :continue true}
                               "clojure-lsp" "references" "--from" (str fqn) "--project-root" "." "--raw")
        prefix (str "file://" export-dir "/")]
    (->> (str/split-lines out)
         (keep #(when-let [[_ path row col] (re-matches #"(.+):(\d+):(\d+)" %)]
                  (when (str/starts-with? path prefix)
                    [(subs path (count prefix)) (parse-long row) (parse-long col)])))
         ;; drop the definition itself: the name on the def line, after a (def… form
         (remove (fn [[path row col]]
                   (and (= path def-path) (= row def-row)
                        (let [line (nth (str/split-lines (slurp (str export-dir "/" path))) (dec row) "")]
                          (re-find #"\(\S*def\S*\s+(\^\S+\s+)*$" (subs line 0 (min (count line) (dec col))))))))
         ;; a protocol method's own signature inside defprotocol is its definition too
         (remove (fn [[path row col]]
                   (and (= path def-path) (<= def-row row def-end)
                        (= 'clojure.core/defprotocol defined-by)
                        (let [line (nth (str/split-lines (slurp (str export-dir "/" path))) (dec row) "")]
                          (re-matches #"\s*\(" (subs line 0 (min (count line) (dec col))))))))
         (map (fn [[path row]] [path row]))
         frequencies)))

(defn our-refs [snap fqn src-prefixes]
  (->> (:items (call {:op :callers :snap snap :args {:name (str fqn) :limit 100000 :include-comments true}}))
       (filter (fn [{:keys [path]}] (some #(str/starts-with? path %) src-prefixes)))
       (map (juxt :path :row))
       frequencies))

(defn overlap [a b] (reduce + (for [[k n] a] (min n (get b k 0)))))

(defn -main [& [n-stroop n-signet n-bb]]
  (let [plan [["stroopwafel" "lsp-stroop" (parse-long (or n-stroop "8"))]
              ["signet" "lsp-signet" (parse-long (or n-signet "17"))]
              ["bb-mcp-server" "lsp-bb-mcp-server" (parse-long (or n-bb "25"))]]
        results
        (vec (for [[repo export n] plan
                   :let [export-dir (str scratch "/" export)
                         snap (commit-snap repo)
                         prefixes (source-paths export-dir)]
                   [fqn path row end by] (sample-vars snap prefixes n (parse-long (or (System/getenv "S1_SEED") "20261219")))
                   :let [lsp (lsp-refs export-dir fqn path row end by)
                         ours (our-refs snap fqn prefixes)
                         both (overlap lsp ours)
                         nl (reduce + (vals lsp)) no (reduce + (vals ours))]]
               (do (println (format "%-62s lsp %3d  ours %3d  both %3d%s" fqn nl no both
                                    (if (and (= nl both) (= no both)) "" "   <-- differs")))
                   {:repo repo :fqn fqn :lsp nl :ours no :both both
                    :lsp-only (into {} (filter (fn [[k v]] (> v (get ours k 0))) lsp))
                    :ours-only (into {} (filter (fn [[k v]] (> v (get lsp k 0))) ours))})))
        tl (reduce + (map :lsp results)) to (reduce + (map :ours results)) tb (reduce + (map :both results))]
    (println (format "\nvars: %d  lsp refs: %d  ours: %d  matched: %d  recall: %.4f  precision: %.4f"
                     (count results) tl to tb (double (/ tb (max 1 tl))) (double (/ tb (max 1 to)))))
    (println "exact-match vars:" (count (filter #(= (:lsp %) (:ours %) (:both %)) results)) "of" (count results))
    (doseq [r (remove #(= (:lsp %) (:ours %) (:both %)) results)]
      (println "\n" (:fqn r) "\n   lsp-only:" (:lsp-only r) "\n   ours-only:" (:ours-only r)))))

(apply -main *command-line-args*)
