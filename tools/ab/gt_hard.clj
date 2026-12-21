;; Recomputes the harder tasks' keys from clj-kondo's analysis and compares them with hard_keys.edn.
;;   bb tools/ab/gt_hard.clj
;; H1, H2, H5: the pinned commit's analysis (tools/ab/gt.clj). H3: exports of both tags, analysed here.
;; H4's key came from running signet's suite with the three functions instrumented; the call graph is
;; an upper bound, so the difference is what the key calls optional.
(require '[babashka.fs :as fs] '[babashka.process :as p] '[clojure.edn :as edn] '[clojure.set :as set] '[clojure.string :as str])

(def home (System/getProperty "user.home"))
(def gt-dir (str home "/.clj-codegraph/ab/gt"))
(def hard-keys (edn/read-string (slurp (str (fs/path (fs/parent *file*) "hard_keys.edn")))))

(defn load-analysis [file] (:analysis (edn/read-string {:default tagged-literal} (slurp file))))
(defn relative [f] (str/replace (str f) #"^.*/gt/[^/]+-src/" ""))
(defn test-file? [f] (boolean (re-find #"(^|/)test/|^test_|run_tests|mock_" f)))
(defn fq [ns nm] (str ns "/" nm))

(defn rev-graph "callee → #{caller}, any reference counts" [a keep-file?]
  (reduce (fn [m u] (if (and (:from-var u) (keep-file? (relative (:filename u))))
                      (update m (fq (:to u) (:name u)) (fnil conj #{}) (fq (:from u) (:from-var u))) m))
          {} (:var-usages a)))
(defn reach [g starts]
  (loop [seen (set starts) todo (vec starts)]
    (if-let [v (peek todo)]
      (let [new (remove seen (g v))] (recur (into seen new) (into (pop todo) new)))
      seen)))
(defn owners "the vars whose definitions contain the given usages" [a usages]
  (let [by-file (group-by :filename (:var-definitions a))]
    (set (for [u usages :let [row (or (:row u) (:name-row u))
                              d (->> (by-file (:filename u)) (filter #(and (:end-row %) (<= (:row %) row (:end-row %))))
                                     (sort-by #(- (:end-row %) (:row %))) first)] :when d]
           (fq (:ns d) (:name d))))))
(defn publics [a pred]
  (set (for [d (:var-definitions a) :let [f (relative (:filename d))]
             :when (and (not (:private d)) (or (:fixed-arities d) (:varargs-min-arity d)) (not (test-file? f)) (pred f))]
         (fq (:ns d) (:name d)))))
(defn tests [a] (set (for [d (:var-definitions a) :when (= 'clojure.test/deftest (:defined-by d))] (fq (:ns d) (:name d)))))
(defn used "fqns used in the analysis that satisfy pred" [a pred]
  (set (for [u (:var-usages a) :let [f (fq (:to u) (:name u))] :when (pred f)] f)))

(defn report [task computed expected]
  (println task (if (= computed expected) "ok" "DIFFERS") (count computed)
           (if (= computed expected) "" {:not-in-key (sort (set/difference computed expected))
                                         :not-computed (sort (set/difference expected computed))})))

(let [a (load-analysis (str gt-dir "/bb-mcp-server-analysis.edn"))
      clj? #(not (str/ends-with? % ".cljs"))
      g (rev-graph a clj?)
      own-code (publics a #(and (clj? %) (or (str/starts-with? % "src/") (str/starts-with? % "modules/"))))
      net (into (used a #(re-find #"^(babashka\.http-client|org\.httpkit\.client)/(get|post|put|delete|request|head|patch)$" %))
                (owners a (filter #(re-find #"java\.net\.(Socket|URL|HttpURLConnection|http)" (str (:class %))) (:java-class-usages a))))
      writes (into (used a #(re-find #"^(clojure\.core/spit|clojure\.java\.io/(delete-file|make-parents|copy|output-stream|writer)|babashka\.fs/(create-dirs?|delete|delete-tree|delete-if-exists|copy|move|write-lines|write-bytes))$" %))
                   (owners a (filter #(#{"delete" "mkdirs" "mkdir" "renameTo" "createNewFile"} (str (:method-name %))) (:instance-invocations a))))
      forward (reduce (fn [m [callee callers]] (reduce #(update %1 %2 (fnil conj #{}) callee) m callers)) {} g)
      tested (reach forward (tests a))
      expected (fn [t] (set/union (get-in hard-keys [t :key]) (get-in hard-keys [t :optional])))]
  (report "H1" (set/intersection own-code (reach g net)) (expected :H1))
  (report "H2" (set/difference (set/intersection own-code (reach g writes)) tested) (expected :H2))
  (report "H5" (set (for [u (:var-usages a) :when (and (= 'ai-orchestrator.core (:to u)) (= 'list-instances (:name u)))]
                      (str (relative (:filename u)) ":" (:row u))))
          (expected :H5)))

(let [a (load-analysis (str gt-dir "/signet-analysis.edn"))
      reached (set/intersection (tests a) (reach (rev-graph a any?) ["signet.shared/commitment" "signet.ssh/read-uint32" "signet.vault.file/unlock-slots"]))
      k (get-in hard-keys [:H4 :key])]
  (println "H4" (if (set/subset? k reached) "ok" "KEY NOT IN CALL GRAPH") (count k) "of" (count reached)
           "reached; optional:" (sort (set/difference reached k)) (if (= (set/difference reached k) (get-in hard-keys [:H4 :optional])) "ok" "DIFFERS")))

(let [version (fn [tag]
                (let [src (str gt-dir "/signet-" tag "-src") out (str gt-dir "/signet-" tag "-analysis.edn")]
                  (when-not (fs/exists? out)
                    (fs/create-dirs src)
                    (p/shell {:dir (str home "/Development/signet")} "sh" "-c" (str "git archive " tag " | tar -x -C '" src "'"))
                    (spit out (:out (p/shell {:dir src :out :string :err :string :continue true}
                                             "clj-kondo" "--cache" "false" "--config" (pr-str {:output {:format :edn :canonical-paths true} :analysis {:java-class-usages true :arglists true}})
                                             "--lint" "src"))))
                  (let [a (load-analysis out)
                        random (into (owners a (filter #(re-find #"SecureRandom" (str (:class %))) (:java-class-usages a)))
                                     (used a #(re-find #"/(randombytes|random-bytes|rand|random-uuid|uuidv7|gen)" %)))
                        pub (publics a any?)]
                    {:pub pub :random (set/intersection pub (reach (rev-graph a any?) random))})))
      old (version "v0.8.0") new (version "v0.9.0")]
  (report "H3" (set/intersection (:pub old) (set/difference (:random new) (:random old))) (get-in hard-keys [:H3 :key])))
