(ns clj-codegraph.sigs
  "Type information per var (design O11): capture first, use later.
  Sources, kept apart so later stages can rank them:
  - :inferred  clj-kondo's per-arity types from its cache files (internal,
               undocumented format: pinned by a test)
  - :hints     type hints in the source (^String x, ^long [..], ^Foo name)
  - :pre-post  :pre/:post condition maps, per arity
  - :malli     a :malli/schema in the var's metadata, or a (m/=> name schema) form"
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [cognitect.transit :as transit]))

(defn- relativize [root filename]
  (let [root (str (.getCanonicalPath (io/file root)) "/")
        filename (str (.getCanonicalPath (io/file filename)))]
    (if (str/starts-with? filename root) (subs filename (count root)) filename)))

(defn read-kondo-cache
  "Reads clj-kondo's cache dir. Returns {path {[ns name lang] arities}}, paths
  relative to root (the directory that was linted)."
  [cache-dir root]
  (let [base (io/file cache-dir "v1")]
    (reduce
     (fn [acc lang]
       (let [dir (io/file base (name lang))]
         (reduce
          (fn [acc f]
            (let [m (with-open [in (io/input-stream f)]
                      (transit/read (transit/reader in :json)))
                  path (some-> (:filename m) (->> (relativize root)))]
              (reduce-kv (fn [acc k v]
                           (if (and path (symbol? k) (map? v) (seq (:arities v)))
                             (assoc-in acc [path [(:ns v) k lang]]
                                       ;; arglists are stored separately
                                       (update-vals (:arities v) #(dissoc % :arglist-str)))
                             acc))
                         acc m)))
          acc
          (filter #(str/ends-with? (.getName ^java.io.File %) ".transit.json")
                  (when (.isDirectory dir) (.listFiles dir))))))
     {} [:clj :cljs])))

;; ---- from the source form ------------------------------------------------

(def ^:private defn-heads #{"defn" "defn-" "defmacro"})

(defn- tag-of [x] (:tag (meta x)))

(defn- arity-key [params]
  (if (some #{'&} params) :varargs (count params)))

(defn- bodies
  "The ([params] body…) arities of a defn form, after name, docstring and attr-map."
  [form]
  (let [more (drop-while #(or (string? %) (map? %)) (drop 2 form))]
    (cond
      (vector? (first more)) [more]
      :else (filter #(and (seq? %) (vector? (first %))) more))))

(defn arity-bodies
  "For a defn form with two or more arity bodies: [{:arity k :span {...}}], where
  k is the param count or :varargs and span is the body list's location (design O12)."
  [form]
  (when (and (seq? form) (symbol? (first form)) (defn-heads (name (first form)))
             (symbol? (second form)))
    (let [bs (bodies form)]
      (when (and (>= (count bs) 2) (every? #(:row (meta %)) bs))
        (vec (for [b bs]
               {:arity (arity-key (first b))
                :span (select-keys (meta b) [:row :col :end-row :end-col])}))))))

(defn encode-arity
  "Stored form of an arity key: the param count, or -1 for :varargs."
  [a]
  (if (= :varargs a) -1 a))

(defn decode-arity [n] (if (= -1 n) :varargs n))

(defn form-sig
  "Hints, :pre/:post and arglists from a top-level defn form, or nil."
  [form]
  (when (and (seq? form) (symbol? (first form)) (defn-heads (name (first form)))
             (symbol? (second form)))
    (let [name-tag (tag-of (second form))
          arities (for [[params & body] (bodies form)
                        :let [ak (arity-key params)
                              arg-tags (mapv #(when (symbol? %) (tag-of %)) (remove #{'&} params))
                              ret (or (tag-of params) name-tag)
                              cond-map (when (and (map? (first body)) (next body)
                                                  (some #{:pre :post} (keys (first body))))
                                         (select-keys (first body) [:pre :post]))]]
                    {:arity ak
                     :hint (when (or ret (some some? arg-tags))
                             (cond-> {:args arg-tags} ret (assoc :ret ret)))
                     :pre-post cond-map})
          hints (into {} (for [a arities :when (:hint a)] [(:arity a) (:hint a)]))
          pp (into {} (for [a arities :when (:pre-post a)] [(:arity a) (:pre-post a)]))]
      (cond-> {}
        (seq hints) (assoc :hints hints)
        (seq pp) (assoc :pre-post pp)))))

(defn malli-arrows
  "(m/=> name schema) forms among top-level forms → {name-symbol schema}."
  [forms]
  (into {}
        (for [f forms
              :let [form (:form f)]
              :when (and (seq? form) (symbol? (first form)) (= "=>" (name (first form)))
                         (namespace (first form)) (symbol? (second form)) (= 3 (count form)))]
          [(second form) (nth form 2)])))

(defn var-sig
  "Combines the sources into one map (only keys with data), or nil."
  [{:keys [inferred form arrow meta-schema arglists]}]
  (let [m (cond-> (or (form-sig form) {})
            (seq arglists) (assoc :arglists (vec arglists))
            (seq inferred) (assoc :inferred inferred)
            meta-schema (assoc :malli meta-schema)
            (and arrow (not meta-schema)) (assoc :malli arrow))]
    (when (seq m) m)))
