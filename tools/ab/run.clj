;; A/B harness (M6): one headless Claude Code session for one task in one arm.
;;   bb tools/ab/run.clj T3 B2 1 [--model claude-opus-5-5] [--max-turns 40] [--budget 5]
;; Each run gets a fresh clone of the pinned commit (no git remote, no committed
;; .claude settings), the arm's door installed into it, and only the arm's MCP
;; servers. Transcript and summary go to ~/.clj-codegraph/ab/runs/<run-id>/; the
;; clone stays in ~/.clj-codegraph/ab/work/<run-id>/ for checking edit tasks.
(require '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[cheshire.core :as json]
         '[clojure.edn :as edn]
         '[clojure.pprint :as pp]
         '[clojure.string :as str])

(def home (System/getProperty "user.home"))
(def root (str (fs/canonicalize (fs/path (fs/parent *file*) "../.."))))
(def ab-dir (str home "/.clj-codegraph/ab"))
(def claude-bin (str home "/.local/bin/claude")) ; not the shell alias
(def repos-dir (str home "/Development"))
(def tasks (edn/read-string (slurp (str root "/tools/ab/tasks.edn"))))
;; PA, PB1, PB3: the harder tasks' arms (docs/design/harder-tasks.md). Same pruned start for all
;; (short system prompt, four tools, the repo's CLAUDE.md), the skill text in the prompt, and a
;; sandbox that hides this repo, the ground truth and the other runs
(def pruned #{"PA" "PB1" "PB3"})
(def arms (into #{"A" "A2" "B1" "B2" "B3" "B4"} pruned))
(def short-prompt
  (str "You are a coding agent working in a Clojure repository, in the current directory. "
       "Do the task you are given with the tools you have, without asking questions. "
       "Finish with a complete answer: when a list is asked for, give every item, with full names."))

(defn skill-body [dir] (str/trim (nth (str/split (slurp (str dir "/SKILL.md")) #"(?m)^---\n" 3) 2)))

(defn system-prompt [arm]
  (case arm
    "PA" short-prompt
    "PB1" (str short-prompt "\n\n" (skill-body (str root "/agent/skills/codegraph")))
    "PB3" (str short-prompt "\n\n" (skill-body (str root "/agent/b3/skills/codegraph-q")))))

(defn cg-copy!
  "The sandbox hides this repo, so the cg client is copied next to the clone. Returns the PATH entry."
  [arm work]
  (let [dir (str work "/bin")
        q? (= "PB3" arm)]
    (fs/create-dirs dir)
    (fs/copy (str root "/bin/cg") (str dir "/cg-client"))
    (spit (str dir "/cg")
          (str "#!/bin/sh\n"
               (when q? (str "if [ \"$1\" != \"q\" ]; then\n"
                             "  echo \"cg: only 'cg q' is available here (read-only Datalog)\" >&2\n  exit 2\nfi\n"))
               "exec bb \"$(dirname \"$0\")/cg-client\" \"$@\"\n"))
    (fs/set-posix-file-permissions (str dir "/cg") "rwxr-xr-x")
    dir))

(defn sandbox-profile
  "macOS sandbox: everything allowed except reading or writing the user's repos, the A/B data and
   this project's sessions; the run's own work directory is open."
  [work]
  (str "(version 1)\n(allow default)\n(deny file-read-data file-write*\n"
       "  (subpath \"" repos-dir "\")\n  (subpath \"" ab-dir "\")\n"
       ;; other sessions' scratch directories that exist now; the run may make its own
       (str/join (for [d (sort (map str (fs/glob "/private/tmp/claude-501/s" "*")))] (str "  (subpath \"" d "\")\n")))
       "  (regex #\"^" home "/\\.claude/projects/-Users-[^/]*-Development\"))\n"
       "(allow file-read-data file-write* (subpath \"" work "\"))\n"))

(defn sh! [opts & args]
  (let [r (apply p/shell (merge {:out :string :err :string :continue true} opts) args)]
    (when-not (zero? (:exit r))
      (throw (ex-info (str "command failed: " (str/join " " args) "\n" (:err r)) {})))
    (:out r)))

(defn snippet-body
  "The part of a snippet file after its first --- line: what goes into CLAUDE.md."
  [f]
  (second (str/split (slurp f) #"\n---\n" 2)))

(defn copy-skill! [clone skill-dir]
  (let [dest (fs/path clone ".claude" "skills" (fs/file-name skill-dir))]
    (fs/create-dirs (fs/parent dest))
    (fs/copy-tree skill-dir dest)))

(defn append-claude-md! [clone text]
  (let [f (fs/file clone "CLAUDE.md")]
    (spit f (str (when (fs/exists? f) (str (slurp f) "\n\n")) text))))

(defn setup-arm!
  "Installs the arm's door into the clone. Returns {:mcp {...} :path-prefix dir-or-nil}."
  [arm clone]
  (let [mcp (fn [env] {"codegraph" {"command" "bb" "args" [(str root "/bin/cg-mcp")]
                                    "env" (merge {"CG_REPO" clone} env)}})]
    (case arm
      "PA" {:mcp {}}
      ("PB1" "PB3") {:mcp {} :path-prefix (cg-copy! arm (str (fs/parent clone)))}
      "A" {:mcp {}}
      "A2" (do (copy-skill! clone (str root "/agent/a2/skills/clojure-lsp")) {:mcp {}})
      "B1" (do (copy-skill! clone (str root "/agent/skills/codegraph"))
               {:mcp {} :path-prefix (str root "/tools/ab/bin-cg")})
      "B2" (do (append-claude-md! clone (snippet-body (str root "/agent/claude-md-snippet.md")))
               {:mcp (mcp {})})
      "B3" (do (copy-skill! clone (str root "/agent/b3/skills/codegraph-q"))
               {:mcp {} :path-prefix (str root "/tools/ab/bin-q")})
      "B4" (do (append-claude-md! clone (snippet-body (str root "/agent/claude-md-snippet-b4.md")))
               {:mcp (mcp {"CG_TOOLS" "explore"})}))))

(defn summarize
  "Stream-json transcript → summary: tokens, cost, turns, time, tool calls, answer."
  [lines]
  (let [msgs (keep #(try (json/parse-string % true) (catch Exception _ nil)) lines)
        uses (for [m msgs :when (= "assistant" (:type m))
                   c (get-in m [:message :content]) :when (= "tool_use" (:type c))]
               {:name (:name c) :input (:input c)})
        result (last (filter #(= "result" (:type %)) msgs))
        init (first (filter #(and (= "system" (:type %)) (= "init" (:subtype %))) msgs))
        bash-cmds (keep #(when (= "Bash" (:name %)) (str (get-in % [:input :command]))) uses)
        u (:usage result)]
    {:turns (:num_turns result) ; counts parallel tool calls one by one: compare :requests instead
     :requests (count (distinct (keep #(when (= "assistant" (:type %)) (get-in % [:message :id])) msgs)))
     :cost-usd (:total_cost_usd result)
     :duration-ms (:duration_ms result)
     :is-error (:is_error result)
     :subtype (:subtype result)
     :tokens {:input (:input_tokens u) :output (:output_tokens u)
              :cache-read (:cache_read_input_tokens u) :cache-write (:cache_creation_input_tokens u)}
     :tool-calls (count uses)
     :tools (into (sorted-map) (frequencies (map :name uses)))
     ;; S6: did the agent use the door it was given?
     :codegraph-calls (+ (count (filter #(str/starts-with? (:name %) "mcp__codegraph__") uses))
                         (count (filter #(re-find #"(^|[\s;&|(])cg\s" %) bash-cmds)))
     :clojure-lsp-calls (count (filter #(re-find #"(^|[;&|(`\n]|time )\s*clojure-lsp\s+[a-z-]" %) bash-cmds)) ; not a path that contains the name
     :grep-calls (+ (get (frequencies (map :name uses)) "Grep" 0)
                    (count (filter #(re-find #"(^|[\s;&|(])(git grep|grep|rg)\s" %) bash-cmds)))
     :mcp-servers (mapv :name (:mcp_servers init))
     :mcp-tools (count (filter #(str/starts-with? % "mcp__") (:tools init)))
     :skills (vec (:skills init))
     :answer (:result result)}))

(defn run-one! [task-id arm n {:keys [model max-turns budget]}]
  (let [{:keys [repo commit prompt index-revs] :as task} (get tasks (keyword task-id))
        _ (when-not task (throw (ex-info (str "unknown task " task-id) {})))
        _ (when-not (arms arm) (throw (ex-info (str "unknown arm " arm) {})))
        stamp (.format (java.text.SimpleDateFormat. "yyyyMMdd-HHmmss") (java.util.Date.))
        run-id (str task-id "-" arm "-" n "-" stamp)
        work (str ab-dir "/work/" run-id)
        clone (str work "/" repo)
        out-dir (str ab-dir "/runs/" run-id)]
    (fs/create-dirs work) (fs/create-dirs out-dir)
    ;; fresh clone at the pinned commit; nothing in it can reach the real repo
    (sh! {} "git" "clone" "--quiet" "--no-hardlinks" (str repos-dir "/" repo) clone)
    (sh! {:dir clone} "git" "checkout" "--quiet" "--detach" commit)
    (sh! {:dir clone} "git" "remote" "remove" "origin")
    (fs/delete-tree (fs/path clone ".claude"))
    (let [{:keys [mcp path-prefix]} (setup-arm! arm clone)
          mcp-file (str out-dir "/mcp.json")
          _ (spit mcp-file (json/generate-string {"mcpServers" mcp}))
          ;; every tool starts set up, as in daily use: codegraph's worktree indexed,
          ;; clojure-lsp's cache built; both before the clock, both recorded
          setup-t0 (System/currentTimeMillis)
          _ (cond
              (re-find #"^P?B" arm) (do (sh! {:dir clone} "bb" (str root "/bin/cg") "index")
                                        (doseq [rev index-revs]
                                          (sh! {:dir clone} "bb" (str root "/bin/cg") "index" "--commit" "--rev" rev)))
              (= "A2" arm) (p/shell {:dir clone :out :string :err :string :continue true}
                                    "clojure-lsp" "diagnostics" "--raw"))
          setup-ms (- (System/currentTimeMillis) setup-t0)
          allowed (cond-> ["Bash" "Read" "Grep" "Glob" "Edit" "Write" "Skill" "TodoWrite"]
                    (seq mcp) (conj "mcp__codegraph"))
          tools (if (pruned arm) ["Bash" "Read" "Edit" "Write"] allowed)
          profile (str out-dir "/sandbox.sb")
          _ (when (pruned arm) (spit profile (sandbox-profile work)))
          cmd [claude-bin "-p" prompt
               "--model" model
               "--output-format" "stream-json" "--verbose"
               "--strict-mcp-config" "--mcp-config" (if (pruned arm) "{\"mcpServers\":{}}" mcp-file) ; the sandbox hides out-dir
               "--setting-sources" "project"
               "--permission-mode" "acceptEdits"
               "--allowedTools" (str/join "," tools)
               "--max-turns" (str max-turns)
               "--max-budget-usd" (str budget)
               "--no-session-persistence"]
          cmd (if (pruned arm)
                (vec (concat ["sandbox-exec" "-f" profile] cmd
                             ["--system-prompt" (system-prompt arm) "--tools" (str/join "," tools)]))
                cmd)
          env (cond-> {} path-prefix (assoc "PATH" (str path-prefix ":" (System/getenv "PATH"))))
          t0 (System/currentTimeMillis)
          r (apply p/shell {:dir clone :out :string :err :string :continue true
                            :extra-env env :in ""} cmd)
          wall (- (System/currentTimeMillis) t0)
          lines (str/split-lines (:out r))
          summary (merge {:run-id run-id :task task-id :arm arm :n n :repo repo :commit commit
                          :model model :wall-ms wall :setup-ms setup-ms :exit (:exit r) :clone clone}
                         (summarize lines))]
      (spit (str out-dir "/transcript.jsonl") (:out r))
      (when (seq (:err r)) (spit (str out-dir "/stderr.txt") (:err r)))
      (spit (str out-dir "/answer.md") (str (:answer summary)))
      (spit (str out-dir "/summary.edn") (with-out-str (pp/pprint (dissoc summary :answer))))
      (spit (str ab-dir "/runs.edn") (str (pr-str (dissoc summary :answer)) "\n") :append true)
      summary)))

(let [[task arm n & more] *command-line-args*
      opts (loop [[k v & rest] more acc {:model "claude-opus-5-5" :max-turns 40 :budget 5}]
             (if k (recur rest (assoc acc (keyword (subs k 2)) (if (#{"--max-turns"} k) (parse-long v) v))) acc))]
  (if-not (and task arm n)
    (println "usage: bb tools/ab/run.clj TASK ARM N [--model M] [--max-turns 40] [--budget 5]")
    (let [s (run-one! task arm (parse-long n) opts)]
      (pp/pprint (dissoc s :answer))
      (println "\n--- answer ---\n" (:answer s)))))
