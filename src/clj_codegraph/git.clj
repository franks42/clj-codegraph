(ns clj-codegraph.git
  "Read-only git access: snapshot entries (path → blob SHA) for a commit or a
  worktree, and blob contents. Never writes to the repository (no index, no refs)."
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayOutputStream InputStream]
           [java.nio.charset StandardCharsets]))

(def source-exts #{"clj" "cljc" "cljs" "bb"})

(defn source-path?
  "A Clojure source file outside dot-directories (.clj-kondo hooks, .lsp, … aren't project code)."
  [path]
  (let [ext (some-> (re-find #"\.([^./]+)$" path) second)]
    (and (contains? source-exts ext)
         (not (re-find #"(^|/)\.[^/]+/" path)))))

(defn- run
  "Run git with args in dir. Optional :in string is written to stdin.
  Returns stdout as a string; throws with stderr on a non-zero exit."
  [dir args & {:keys [in]}]
  (let [pb (doto (ProcessBuilder. ^java.util.List (into ["git"] args))
             (.directory (io/file dir)))
        p (.start pb)
        err-f (future (slurp (.getErrorStream p)))]
    (with-open [os (.getOutputStream p)]
      (when in (.write os (.getBytes ^String in StandardCharsets/UTF_8))))
    (let [out (slurp (.getInputStream p))
          code (.waitFor p)]
      (when-not (zero? code)
        (throw (ex-info (str "git " (first args) " failed: " (str/trim @err-f))
                        {:dir (str dir) :args args :exit code})))
      out)))

(defn repo-root [path]
  (str/trim (run path ["rev-parse" "--show-toplevel"])))

(defn resolve-commit [root rev]
  (str/trim (run root ["rev-parse" "--verify" (str rev "^{commit}")])))

(defn file-at
  "Contents of path at commit, or nil if it doesn't exist there."
  [root commit path]
  (try (run root ["show" (str commit ":" path)])
       (catch clojure.lang.ExceptionInfo _ nil)))

(defn commit-entries
  "Source files at a commit: [{:path :blob}]."
  [root commit]
  (->> (str/split (run root ["ls-tree" "-r" "-z" commit]) #"\u0000")
       (keep (fn [line]
               (when-let [[_ type sha path] (re-matches #"\d+ (\w+) ([0-9a-f]+)\t(.+)" line)]
                 (when (and (= "blob" type) (source-path? path))
                   {:path path :blob sha}))))
       vec))

(defn worktree-entries
  "Source files in the worktree (tracked and untracked, not ignored), with their
  blob SHAs computed by `git hash-object` (which only reads the files)."
  [root]
  (let [paths (->> (str/split (run root ["ls-files" "-z" "-co" "--exclude-standard"]) #"\u0000")
                   (remove str/blank?)
                   (filter source-path?)
                   (filter #(.isFile (io/file root %)))
                   distinct
                   vec)]
    (if (empty? paths)
      []
      (let [shas (str/split-lines (run root ["hash-object" "--stdin-paths"] :in (str (str/join "\n" paths) "\n")))]
        (mapv (fn [p s] {:path p :blob (str/trim s)}) paths shas)))))

(defn- read-line-bytes ^String [^InputStream in]
  (let [buf (ByteArrayOutputStream.)]
    (loop []
      (let [b (.read in)]
        (cond
          (= b -1) (when (pos? (.size buf)) (.toString buf "UTF-8"))
          (= b 10) (.toString buf "UTF-8")
          :else (do (.write buf b) (recur)))))))

(defn blob-contents
  "Contents of blobs by SHA, via one `git cat-file --batch` process: {sha text}."
  [root shas]
  (if (empty? shas)
    {}
    (let [pb (doto (ProcessBuilder. ^java.util.List ["git" "cat-file" "--batch"])
               (.directory (io/file root)))
          p (.start pb)
          writer (future
                   (with-open [os (.getOutputStream p)]
                     (doseq [s shas]
                       (.write os (.getBytes (str s "\n") StandardCharsets/UTF_8)))))
          in (.getInputStream p)
          result (loop [acc {} n (count shas)]
                   (if (zero? n)
                     acc
                     (let [header (read-line-bytes in)
                           [sha type size] (str/split (or header "") #" ")]
                       (if (not= "blob" type)
                         (recur acc (dec n))
                         (let [size (parse-long size)
                               bytes (.readNBytes in (int size))]
                           (.read in) ; trailing newline
                           (recur (assoc acc sha (String. bytes StandardCharsets/UTF_8)) (dec n)))))))]
      @writer
      (.waitFor p)
      result)))
