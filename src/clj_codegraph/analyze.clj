(ns clj-codegraph.analyze
  "Run clj-kondo (in-process) and edamame over a set of files given as
  {path content}. Files are written to a temporary directory first, so the
  same path works for commit snapshots and worktrees and nothing is ever
  written into an indexed repository. clj-kondo's cache goes to a scratch dir
  inside the temp dir; it holds the per-arity types read by clj-codegraph.sigs."
  (:require [clj-kondo.core :as kondo]
            [clojure.java.io :as io]
            [clj-codegraph.mapkeys :as mapkeys]
            [clj-codegraph.sigs :as sigs]
            [clojure.string :as str]
            [edamame.core :as e]
            [taoensso.trove :as log])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.security MessageDigest]))

(def kondo-analysis
  {:analysis {:locals true :keywords false :arglists true :protocol-impls true
              :java-class-usages true :instance-invocations true :symbols false :context true
              :var-definitions {:shallow false :meta true}
              :namespace-definitions {:meta true}}
   :output {:canonical-paths true}})

;; Overrides applied after the project's own config: analyze every platform.
(def kondo-overrides {:cljc {:features #{:clj :cljs}}})

(def analyzer-version
  "Bump when what normalize stores for a file changes. It is part of every file
  version key, so a new analyzer re-analyzes files instead of reusing facts made by
  an older one (found 2026-12-20 with the delay fix, D1). 5: the reviewed clojure.core
  table's call positions, force on a delay, objects that never leave the function (P0).
  6: a name is a local only where its scope covers the call (P0). 7: map keys read and
  added, format with a locale-free literal, names only cljs.core has. 8: calls whose value is thrown away (P1-b).
  9: dynamic vars, and code that swap! and its kin may run again."
  9)

(def edamame-opts
  {:all true :read-cond :preserve :end-location true :location? seq?
   :auto-resolve (fn [x] (if (= :current x) 'current-ns x))
   :readers (fn [_tag] identity)})

(defn sha256 [^String s]
  (let [d (.digest (MessageDigest/getInstance "SHA-256") (.getBytes s "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) d))))

(defn- temp-dir []
  (str (Files/createTempDirectory "cg-analyze" (make-array FileAttribute 0))))

(defn- delete-tree [dir]
  (doseq [f (reverse (file-seq (io/file dir)))] (io/delete-file f true)))

(defn- relativize [root filename]
  (let [root (str (.getCanonicalPath (io/file root)) "/")]
    (if (str/starts-with? filename root) (subs filename (count root)) filename)))

(defn span-text
  "Text between [row col] and [end-row end-col] (1-based; end-col exclusive)."
  [lines {:keys [row col end-row end-col]}]
  (when (and row end-row (<= 1 row end-row (count lines)))
    (if (= row end-row)
      (let [l (nth lines (dec row))] (subs l (min (count l) (dec col)) (min (count l) (max 0 (dec end-col)))))
      (str/join "\n"
                (concat [(let [l (nth lines (dec row))] (subs l (min (count l) (dec col))))]
                        (subvec lines row (dec end-row))
                        [(let [l (nth lines (dec end-row))] (subs l 0 (min (count l) (max 0 (dec end-col)))))])))))

(defn- form-kind [form]
  (cond
    (reader-conditional? form) :reader-conditional
    (not (seq? form)) :other
    :else (let [h (first form)]
            (if (symbol? h)
              (case (name h)
                "ns" :ns
                "comment" :comment
                ("def" "defn" "defn-" "defmacro" "defonce" "defmulti" "defprotocol" "defrecord" "deftype"
                       "definterface" "defstruct") :def
                "defmethod" :defmethod
                ("extend-protocol" "extend-type" "extend") :extend
                (if (str/starts-with? (name h) "def") :def :other))
              :other))))

(def ^:private fn-builders
  '#{fn fn* partial comp complement juxt constantly memoize some-fn every-pred fnil})

(defn- def-fn-like?
  "For (def name init) / (defonce name init): is init a function value?
  A symbol (another fn), or a fn-building form. Design §7.3: such defs count like defn."
  [form]
  (when (and (seq? form) (symbol? (first form)) (#{"def" "defonce"} (name (first form))) (>= (count form) 3))
    (let [init (last form)]
      (boolean (or (symbol? init)
                   (and (seq? init) (symbol? (first init)) (fn-builders (symbol (name (first init))))))))))

(defn parse-forms
  "Top-level forms with spans, kind, normalized hash, and for defs whether the value is a fn."
  [content]
  (try
    {:forms (->> (e/parse-string-all content edamame-opts)
                 (map-indexed (fn [i f]
                                (let [m (meta f)]
                                  {:index i
                                   :kind (form-kind f)
                                   :head (when (and (seq? f) (symbol? (first f))) (first f))
                                   :span (select-keys m [:row :col :end-row :end-col])
                                   :hash (sha256 (pr-str f))
                                   :def-fn-like? (def-fn-like? f)
                                   ;; kept in memory for the :unknown/param walk; not stored
                                   :form f})))
                 vec)}
    (catch Exception ex
      {:forms [] :error (ex-message ex)})))

(defn parse-key-forms
  "Top-level forms for the map-key walk when a file uses ::k or ::alias/k: the namespace
  part is marked (mapkeys/auto-ns-prefix), because parse-forms can't tell ::a/k from :a/k.
  A second parse, so the hashes of parse-forms don't change. nil: use parse-forms' own."
  [content]
  (when (str/includes? content "::")
    (try
      (vec (e/parse-string-all content (assoc edamame-opts :auto-resolve #(symbol (str mapkeys/auto-ns-prefix (name %))))))
      (catch Exception _ nil))))

(defn analyze-files
  "files: {path content}. config-dir: the project's .clj-kondo dir or nil.
  Returns {path {:analysis {...per-file clj-kondo analysis...} :forms [...] :lines [...] :error ...}}."
  [files config-dir]
  (if (empty? files)
    {}
    (let [tmp (temp-dir)
          dir (str tmp "/src")
          cache-dir (str tmp "/kondo-cache")
          ;; --cache-dir without a config dir throws (S0.2); use an empty one
          config-dir (or config-dir (doto (str tmp "/kondo-config") (-> io/file .mkdirs)))]
      (try
        (.mkdirs (io/file dir))
        (doseq [[path content] files]
          (let [f (io/file dir path)]
            (io/make-parents f)
            (spit f content)))
        (let [t0 (System/nanoTime)
              res (kondo/run! {:lint [dir]
                               :parallel true
                               :cache true
                               :cache-dir cache-dir
                               :config-dir config-dir
                               :config [kondo-analysis kondo-overrides]})
              types (try (sigs/read-kondo-cache cache-dir dir)
                         (catch Exception ex
                           (log/log! {:level :warn :id ::kondo-cache-unreadable :data {:error (ex-message ex)}})
                           {}))
              kondo-ms (/ (- (System/nanoTime) t0) 1e6)
              a (:analysis res)
              by-file (fn [k] (group-by #(relativize dir (str (:filename %))) (get a k)))
              groups (into {} (for [k [:namespace-definitions :namespace-usages :var-definitions :var-usages :protocol-impls
                                       :locals :local-usages :java-class-usages :instance-invocations]]
                                [k (by-file k)]))
              findings (group-by #(relativize dir (str (:filename %))) (:findings res))]
          (log/log! {:level :debug :id ::kondo-run
                     :data {:files (count files) :ms (Math/round ^double kondo-ms)
                            :var-usages (count (:var-usages a)) :findings (count (:findings res))}})
          (into {}
                (for [[path content] files]
                  (let [{:keys [forms error]} (parse-forms content)]
                    (when error
                      (log/log! {:level :warn :id ::parse-failed :data {:path path :error error}}))
                    [path {:analysis (into {} (for [[k g] groups] [k (get g path)]))
                           :findings (count (get findings path))
                           :kondo-types (get types path)
                           :forms forms
                           :key-forms (when-not error (parse-key-forms content))
                           :parse-error error
                           :lines (vec (str/split-lines content))}]))))
        (finally (delete-tree tmp))))))
