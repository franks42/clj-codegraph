;; A/B ground truth (M6): export each repo at its pinned commit and run clj-kondo on it directly.
;;   bb tools/ab/gt.clj [repo...]       (default: every repo in tools/ab/tasks.edn)
;; Writes ~/.clj-codegraph/ab/gt/<repo>-src (git archive, untouched otherwise) and
;; <repo>-analysis.edn. No arm's tool is involved; clj-kondo runs without a cache.
(require '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.edn :as edn])

(def home (System/getProperty "user.home"))
(def root (str (fs/canonicalize (fs/path (fs/parent *file*) "../.."))))
(def gt-dir (str home "/.clj-codegraph/ab/gt"))

;; the paths linted per repo: what an agent would treat as the repo's code
(def lint-paths
  {"signet"        ["src" "test" "scripts" "build.clj"]
   "stroopwafel"   ["src" "test" "build.clj"]
   "bb-mcp-server" ["src" "test" "scripts" "modules" "server.clj" "test_minimal.clj"]})

(def kondo-config
  {:output {:format :edn :canonical-paths true}
   :analysis {:protocol-impls true :java-class-usages true :instance-invocations true
              :arglists true :keywords false}})

(defn build! [repo commit]
  (let [src (str gt-dir "/" repo "-src")
        out (str gt-dir "/" repo "-analysis.edn")]
    (when-not (fs/exists? src)
      (fs/create-dirs src)
      (p/shell {:dir (str home "/Development/" repo)} "sh" "-c"
               (str "git archive " commit " | tar -x -C '" src "'")))
    (let [paths (filter #(fs/exists? (fs/path src %)) (lint-paths repo))
          r (apply p/shell {:dir src :out :string :err :string :continue true}
                   "clj-kondo" "--cache" "false" "--config" (pr-str kondo-config) "--lint" paths)]
      (spit out (:out r))
      (println repo commit "→" out (:summary (edn/read-string {:default tagged-literal} (:out r)))))))

(let [tasks (edn/read-string (slurp (str root "/tools/ab/tasks.edn")))
      commits (into {} (for [[_ {:keys [repo commit]}] tasks] [repo commit]))
      repos (or (seq *command-line-args*) (sort (keys commits)))]
  (fs/create-dirs gt-dir)
  (doseq [r repos] (build! r (commits r))))
