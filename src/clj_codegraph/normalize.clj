(ns clj-codegraph.normalize
  "Per-file clj-kondo + edamame output → entity maps for one file version
  (design §6). Keys are strings: file version key, then FQN/ns/index, then :lang."
  (:require [clj-codegraph.analyze :as an]
            [clj-codegraph.coretable :as core]
            [clj-codegraph.delays :as delays]
            [clj-codegraph.fresh :as fresh]
            [clj-codegraph.mapkeys :as mapkeys]
            [clj-codegraph.params :as params]
            [clj-codegraph.results :as results]
            [clj-codegraph.retries :as retries]
            [clj-codegraph.sigs :as sigs]
            [clojure.string :as str]
            [taoensso.trove :as log]))

(defn file-lang [path]
  (cond (str/ends-with? path ".cljs") :cljs
        (str/ends-with? path ".cljc") :cljc
        :else :clj))

(defn entry-lang
  "Language of one clj-kondo entry: its :lang in .cljc files, else the file's."
  [flang entry]
  (or (:lang entry) (if (= :cljc flang) :clj flang)))

(defn script-ns
  "Pseudo-namespace for a file without an ns form (design §6): from its path."
  [path]
  (symbol (str "script." (-> path (str/replace #"\.[^./]+$" "") (str/replace "/" ".") (str/replace "_" "-")))))

(defn fqn [ns nm] (symbol (str ns) (str nm)))

(defn fv-key
  "A file version's key: blob, plus @path for ns-less files (their var names come
  from the path, design §6), plus the analyzer version."
  [blob path ns-less?]
  (str blob (when ns-less? (str "@" path)) "#a" an/analyzer-version))

(defn- k [& parts] (str/join "|" parts))

(defn- pos<= [[r1 c1] [r2 c2]] (or (< r1 r2) (and (= r1 r2) (<= c1 c2))))

(defn- contains-pos? [{:keys [row col end-row end-col]} p]
  (and row end-row (pos<= [row col] p) (pos<= p [end-row end-col])))

(defn- span-size [{:keys [row col end-row end-col]}]
  (+ (* 100000 (- end-row row)) (- end-col col)))

(defn- span-of [x] (select-keys x [:row :col :end-row :end-col]))

(defn- span-attrs [prefix x]
  (into {} (for [f [:row :col :end-row :end-col] :when (get x f)]
             [(keyword prefix (name f)) (get x f)])))

(defn- value-def? [d]
  (and (#{'clojure.core/def 'clojure.core/defonce 'cljs.core/def 'cljs.core/defonce} (:defined-by d))
       (not (:fixed-arities d))
       (not (:varargs-min-arity d))))

(defn- literal-value-def?
  "(def name lit) whose value is literal data (map, set, vector, keyword, string, number,
  nil, boolean, quoted form): calling it is a lookup. Any other value is computed, and
  a call through the var could run any function (signet.impl's backend facade)."
  [form]
  (let [init (when (seq? form) (last (drop 2 form)))]
    (boolean (or (map? init) (set? init) (vector? init) (keyword? init) (string? init)
                 (number? init) (nil? init) (boolean? init) (char? init)
                 (and (seq? init) (= 'quote (first init)))))))

(defn- body-hash
  "Hash of a (defn name …) / (def name …) form with the name replaced by _, so a
  renamed or moved var keeps it. nil for forms that don't define `nm` directly."
  [form nm]
  (when (and (seq? form) (symbol? (second form)) (= (name (second form)) (name nm)))
    (an/sha256 (pr-str (list* (first form) '_ (drop 2 form))))))

(defn normalize-file
  "One file version → {:fv {...} :nss [...] :nsdeps [...] :vars [...] :forms [...] :usages [...]}.
  blob is the git blob SHA; the file version key adds @path for ns-less files,
  because their var names come from the path (design §6)."
  [path blob {:keys [analysis forms lines key-forms findings parse-error kondo-types]}]
  (let [flang (file-lang path)
        lang-of (partial entry-lang flang)
        ns-defs (:namespace-definitions analysis)
        ns-less? (empty? ns-defs)
        fv-key (fv-key blob path ns-less?)
        sns (script-ns path)
        ;; clj-kondo calls an ns-less file's namespace `user`
        canon-ns (fn [ns] (if (and ns-less? (= 'user ns)) sns ns))
        top-at (fn [p] (first (filter #(contains-pos? (:span %) p) forms)))
        var-defs (:var-definitions analysis)
        arrows (sigs/malli-arrows forms)
        ;; D1: forcing a delay has its body's effects, at first force (clj-codegraph.delays)
        eforms (keep :form forms)
        delay-defs (delays/delay-def-names eforms)
        dkeys (delays/delay-keys eforms)
        force-at (into #{} (mapcat #(delays/force-positions % delay-defs dkeys)) eforms)
        ;; P0-b: writes to, and the making of, objects that never leave the function
        fresh-res (map fresh/analyze eforms)
        local-calls (into #{} (mapcat :calls) fresh-res)
        local-refs (vec (mapcat :refs fresh-res))
        literal-formats (into #{} (mapcat params/literal-format-positions) eforms)
        ;; P1-b: calls whose value is thrown away
        discarded (into #{} (mapcat results/discarded-calls) eforms)
        ;; what swap! and its kin may run more than once (clj-codegraph.retries): innermost first
        retried (into [] (mapcat retries/analyze) eforms)
        unclear-at (into #{} (comp (filter :unclear?) (map :pos)) retried)
        ->span (fn [[r c er ec]] {:row r :col c :end-row er :end-col ec})
        retry-spans (sort-by (comp span-size :span)
                             (for [{:keys [op pos spans]} retried {nm :name :keys [span not-in]} spans]
                               {:span (->span span) :name nm :not-in (map ->span not-in)
                                :text (str op " " (first pos) " " (second pos))}))
        retry-at (fn [p nm]
                   (some #(when (and (contains-pos? (:span %) p)
                                     (or (nil? (:name %))
                                         (and (= (:name %) nm) (not-any? (fn [s] (contains-pos? s p)) (:not-in %)))))
                            (:text %))
                         retry-spans))
        core-target? (fn [t] (and (symbol? t) (#{"clojure.core" "cljs.core"} (namespace t))))
        local-only? (fn [target kind p]
                      (and (core-target? target)
                           (or (and (= :call kind) (contains? local-calls p))
                               (some (fn [{[r c er ec] :span to :to}]
                                       (and (= (name to) (name target)) (contains-pos? {:row r :col c :end-row er :end-col ec} p)))
                                     local-refs))))
        vars (vec (for [d var-defs
                        :let [lang (lang-of d)
                              ns (canon-ns (:ns d))
                              f (fqn ns (:name d))
                              top (top-at [(:row d) (:col d)])
                              src (an/span-text lines (span-of d))
                              sig (sigs/var-sig {:inferred (get kondo-types [(:ns d) (:name d) lang])
                                                 :form (:form top)
                                                 :arglists (:arglist-strs d)
                                                 :meta-schema (get-in d [:meta :malli/schema])
                                                 :arrow (or (get arrows (:name d)) (get arrows f))})]]
                    (cond-> (merge {:var/key (k fv-key f (name lang))
                                    :var/fqn f
                                    :var/ns ns
                                    :var/name (:name d)
                                    :var/lang lang
                                    :var/defined-by (:defined-by d)
                                    :var/private? (boolean (:private d))
                                    :var/macro? (boolean (or (:macro d) (#{'clojure.core/defmacro 'cljs.core/defmacro} (:defined-by d))))
                                    ;; a delay def's body runs at first force, not at load: keep it on the var
                                    :var/value-def? (boolean (and (value-def? d) (not (:def-fn-like? top))
                                                                  (not (contains? delay-defs (:name d)))))
                                    :var/hash (or (:hash top) (an/sha256 (or src "")))}
                                   (span-attrs "var" d))
                      (and (value-def? d) (literal-value-def? (:form top))) (assoc :var/value-literal? true)
                      (:fixed-arities d) (assoc :var/fixed-arities (set (:fixed-arities d)))
                      (:varargs-min-arity d) (assoc :var/varargs-min (:varargs-min-arity d))
                      (:doc d) (assoc :var/doc (:doc d))
                      src (assoc :var/source src)
                      ;; the form with its name blanked: equal across a rename or move (design §6.5)
                      (body-hash (:form top) (:name d)) (assoc :var/body-hash (body-hash (:form top) (:name d)))
                      sig (assoc :var/sig (pr-str sig))
                      (:test d) (assoc :var/test? true)
                      (get-in d [:meta :dynamic]) (assoc :var/dynamic? true)
                      ;; ^{:effects #{…}} declares the var's local effects (design §7.4)
                      (set? (get-in d [:meta :effects])) (assoc :var/declared-effects (pr-str (get-in d [:meta :effects])))
                      (:deprecated d) (assoc :var/deprecated? true))))
        var-key-of (into {} (map (juxt (juxt :var/fqn :var/lang) :var/key) vars))
        impls (:protocol-impls analysis)
        defmethod-usages (filter :defmethod (:var-usages analysis))
        ;; the defining macro (defn, def, defprotocol …) sits at the var definition's start
        def-starts (set (map (juxt :row :col) var-defs))
        pos-of (fn [u] [(or (:row u) (:name-row u) 0) (or (:col u) (:name-col u) 0)])
        ;; multi-arity defns: the span of each arity body, to attribute usages per arity (O12)
        arity-bodies (into {} (for [d var-defs
                                    :let [bs (sigs/arity-bodies (:form (top-at [(:row d) (:col d)])))]
                                    :when bs]
                                [(fqn (canon-ns (:ns d)) (:name d)) bs]))
        arity-of (fn [ofqn u]
                   (let [p (pos-of u)]
                     (some (fn [{:keys [arity span]}] (when (contains-pos? span p) (sigs/encode-arity arity)))
                           (get arity-bodies ofqn))))
        owner-of
        (fn [u]
          (let [p (pos-of u)]
            (cond
              (:from-var u) [:var (fqn (canon-ns (:from u)) (:from-var u))]
              (def-starts p) [:def nil]
              :else
              (let [impl (->> impls (filter #(contains-pos? % p)) (sort-by span-size) first)
                    vdef (->> var-defs
                              (remove #(#{"defrecord" "deftype"} (name (:defined-by %))))
                              (filter #(contains-pos? % p)) (sort-by span-size) first)
                    top (top-at p)]
                (cond
                  impl [:impl (fqn (:protocol-ns impl) (:method-name impl))]
                  vdef [:var (fqn (canon-ns (:ns vdef)) (:name vdef))]
                  (nil? top) [:load nil]
                  :else
                  (case (:kind top)
                    :comment [:comment nil]
                    :ns [:ns nil]
                    :defmethod (if-let [dm (first (filter #(contains-pos? (:span top) [(:row %) (:col %)]) defmethod-usages))]
                                 [:defmethod (fqn (canon-ns (:to dm)) (:name dm))]
                                 [:load nil])
                    [:load nil]))))))
        usages
        (->> (:var-usages analysis)
             (keep (fn [u]
                     (let [lang (lang-of u)
                           to (:to u)
                           unknown? (= :clj-kondo/unknown-namespace to)]
                       (when-not (and unknown? (not (:arity u)))
                         (let [target (if (and (symbol? to) (not unknown?))
                                        (fqn (canon-ns to) (:name u))
                                        (symbol "?" (str (:name u))))
                               [okind ofqn] (owner-of u)
                               kind (cond (:defmethod u) :defmethod (:arity u) :call :else :ref)]
                           (cond-> (merge {:usage/to target
                                           :usage/kind kind
                                           :usage/lang lang
                                           :usage/from-ns (canon-ns (:from u))
                                           :usage/owner-kind okind}
                                          (span-attrs "usage" u))
                             (:arity u) (assoc :usage/arity (:arity u))
                             (and (#{'clojure.core/deref 'clojure.core/force} target) (force-at (pos-of u))) (assoc :usage/delay-force? true)
                             (local-only? target kind (pos-of u)) (assoc :usage/local-only? true)
                             (and (= 'clojure.core/format target) (= :call kind) (literal-formats (pos-of u)))
                             (assoc :usage/pure-literal? true)
                             (and (= :call kind) (core-target? target) (core/result-reads-state? (symbol (name target)))
                                  (discarded (pos-of u)))
                             (assoc :usage/discarded? true)
                             (or unknown? (nil? to)) (assoc :usage/unresolved? true)
                             (retry-at (pos-of u) (str (:name u))) (assoc :usage/retry (retry-at (pos-of u) (str (:name u))))
                             (and (core-target? target) (retries/retrying (name target)) (unclear-at (pos-of u)))
                             (assoc :usage/retry-unclear? true)
                             ofqn (assoc :usage/from-fqn ofqn)
                             (and ofqn (= :var okind) (arity-of ofqn u)) (assoc :usage/from-arity (arity-of ofqn u))
                             (and ofqn (var-key-of [ofqn lang])) (assoc :usage/from-var (var-key-of [ofqn lang]))))))))
             ;; clj-kondo reports a ref plus a synthesized call for args of known HOFs: keep one, prefer the call
             (group-by (juxt :usage/row :usage/col :usage/to :usage/lang))
             vals
             (map (fn [g] (or (first (filter #(= :call (:usage/kind %)) g)) (first g))))
             vec)
        owned (fn [prefix x]
                (let [[okind ofqn] (owner-of x)]
                  (cond-> {(keyword prefix "owner-kind") okind}
                    ofqn (assoc (keyword prefix "from-fqn") ofqn)
                    (and ofqn (= :var okind) (arity-of ofqn x)) (assoc (keyword prefix "from-arity") (arity-of ofqn x)))))
        ;; interop: static calls and instance method calls (constructors aren't separable from
        ;; type hints in clj-kondo's output: a known gap)
        interops (vec (concat
                       (for [u (:java-class-usages analysis)
                             :when (and (:call u) (:method-name u) (:row u))]
                         (cond-> (merge {:interop/kind :static :interop/class (str (:class u))
                                         :interop/method (str (:method-name u)) :interop/lang (lang-of u)
                                         :interop/row (:row u) :interop/col (:col u)}
                                        (owned "interop" u))
                           (contains? local-calls [(:row u) (:col u)]) (assoc :interop/local-only? true)
                           (retry-at [(:row u) (:col u)] nil) (assoc :interop/retry (retry-at [(:row u) (:col u)] nil))))
                       (for [u (:instance-invocations analysis)
                             :when (:name-row u)]
                         (cond-> (merge {:interop/kind :instance :interop/method (str (:method-name u))
                                         :interop/lang (lang-of u)
                                         :interop/row (:name-row u) :interop/col (:name-col u)}
                                        (owned "interop" u))
                           (retry-at [(:name-row u) (:name-col u)] nil)
                           (assoc :interop/retry (retry-at [(:name-row u) (:name-col u)] nil))))))
        ;; :unknown/param evidence (design §7.3)
        local-scopes (params/local-scopes (:locals analysis))
        call-at (into {} (for [u (:var-usages analysis) :when (and (:arity u) (:row u) (symbol? (:to u)))]
                           [[(:row u) (:col u)] (fqn (:to u) (:name u))]))
        exempt-for (memoize (fn [p] (if-let [t (top-at p)] (params/exempt-locals (:form t)) #{})))
        param-hits (concat (params/call-position-hits (:local-usages analysis) exempt-for)
                           (mapcat #(params/walk-hits (:form %) local-scopes call-at) (filter :form forms)))
        params (vec (for [h param-hits]
                      (cond-> (merge {:param/name (symbol (str (:name h))) :param/rule (:rule h)
                                      :param/lang (or (:lang h) (if (= :cljc flang) :clj flang))
                                      :param/row (:row h) :param/col (:col h)}
                                     (owned "param" h))
                        (and (:row h) (retry-at [(:row h) (:col h)] nil)) (assoc :param/retry (retry-at [(:row h) (:col h)] nil)))))
        ;; map keys read and added (clj-codegraph.mapkeys), once per language
        mapkeys
        (vec (for [lang (if (= :cljc flang) [:clj :cljs] [flang])
                   :let [in-lang #(= lang (lang-of %))
                         names (into {} (for [u (:var-usages analysis)
                                              :when (and (symbol? (:to u)) (in-lang u) (not= :clj-kondo/unknown-namespace (:to u)))]
                                          [(symbol (some-> (:alias u) str) (str (:name u))) (fqn (canon-ns (:to u)) (:name u))]))
                         opts {:resolve-fn names
                               :current-ns (or (:name (first ns-defs)) sns)
                               :aliases (into {} (for [u (:namespace-usages analysis) :when (and (:alias u) (in-lang u))]
                                                   [(:alias u) (:to u)]))}]
                   form (or key-forms eforms)
                   fact (try
                          (mapkeys/analyze (mapkeys/resolve-reader-conditionals form lang) opts)
                          ;; a form the walk can't handle loses its key facts, not the file
                          (catch Exception ex
                            (log/log! {:level :warn :id ::map-keys-failed :data {:path path :error (ex-message ex)}})
                            nil))
                   :let [{:keys [op path pos row arg on default? why to to-arg]} fact
                         p {:row (first pos) :col (second pos)}]]
               (cond-> (merge {:mapkey/op op :mapkey/lang lang :mapkey/path (pr-str path)
                               :mapkey/row row :mapkey/col (second pos)}
                              (owned "mapkey" p))
                 (seq path) (assoc :mapkey/key (pr-str (peek path)))
                 arg (assoc :mapkey/arg arg)
                 on (assoc :mapkey/on on)
                 default? (assoc :mapkey/default? true)
                 why (assoc :mapkey/why why)
                 to (assoc :mapkey/to to)
                 to-arg (assoc :mapkey/to-arg to-arg))))
        nss (vec (for [n (or (seq ns-defs) [{:name sns}])
                       :let [lang (lang-of n)]]
                   (cond-> (merge {:ns/key (k fv-key (:name n) (name lang))
                                   :ns/name (:name n)
                                   :ns/lang lang}
                                  (span-attrs "ns" n))
                     (:doc n) (assoc :ns/doc (:doc n)))))
        nsdeps (vec (for [u (:namespace-usages analysis)
                          :let [lang (lang-of u)]]
                      (cond-> {:nsdep/from (canon-ns (:from u))
                               :nsdep/to (:to u)
                               :nsdep/lang lang}
                        (:alias u) (assoc :nsdep/alias (:alias u))
                        (:row u) (assoc :nsdep/row (:row u)))))
        fforms (vec (for [f forms]
                      (cond-> (merge {:form/key (k fv-key (:index f))
                                      :form/index (:index f)
                                      :form/kind (:kind f)
                                      :form/hash (:hash f)}
                                     (span-attrs "form" (:span f)))
                        (#{:comment :other :extend :reader-conditional} (:kind f))
                        (assoc :form/source (or (an/span-text lines (:span f)) "")))))]
    {:fv (cond-> {:fv/key fv-key :fv/blob blob :fv/lang flang
                  :fv/findings (or findings 0)
                  :fv/status (if parse-error :parse-error :ok)}
           parse-error (assoc :fv/parse-error parse-error))
     :nss nss
     :nsdeps nsdeps
     :interops interops
     :params params
     :mapkeys mapkeys
     :vars vars
     :forms fforms
     :usages usages}))
