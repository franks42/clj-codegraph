(ns clj-codegraph.effects-test
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [datalevin.core :as d]))

(defn- with-snapshot [f & {:keys [effects-edn]}]
  (let [repo (tu/fixture-repo)
        db-dir (tu/temp-dir "cg-fxdb")
        conn (store/open db-dir)]
    (try
      (when effects-edn (spit (io/file repo "effects.edn") effects-edn))
      (let [{:keys [snap]} (index/index-snapshot! conn {:repo repo :kind :worktree})]
        (f (q/context (d/db conn) snap)))
      (finally (store/close conn) (tu/delete-tree db-dir) (tu/delete-tree repo)))))

(defn- effs [ctx nm] (-> (q/effects ctx {:name nm}) :items first :effects set))
(defn- entry [ctx nm] (-> (q/effects ctx {:name nm}) :items first))

(deftest local-and-propagated-effects
  (with-snapshot
    (fn [ctx]
      (testing "seed primitives"
        (is (= #{:state/read :state/write} (effs ctx "fx.core/deref-atom")))
        (is (= #{:io/console :state/settings} (effs ctx "fx.core/dyn")) "binding reads *err*, one of Clojure's settings"))
      (testing "pure code, including pure clojure.string calls"
        (is (= #{} (effs ctx "fx.core/uses-call")))
        (is (= [:pure :deterministic] (:views (entry ctx "fx.core/uses-call")))))
      (testing "interop: static nondet call, pure String/Math calls"
        (is (= #{:nondet} (effs ctx "fx.core/interop"))))
      (testing "read-only view: only state/clock reads (design O10)"
        (is (some #{:read-only} (:views (entry ctx "fx.core/interop"))))
        (is (not (some #{:read-only} (:views (entry ctx "fx.core/deref-atom")))) "it also writes"))
      (testing ":unknown/param rules"
        (is (contains? (effs ctx "fx.core/caller-of-param") :unknown/param) "rule 1: call position")
        (is (contains? (effs ctx "fx.core/passes-param") :unknown/param) "rule 3: passed to map")
        (is (contains? (effs ctx "fx.core/threaded") :unknown/param) "rule 2: threaded")
        (is (contains? (effs ctx "fx.core/apply-param") :unknown/param) "rule 3: passed to apply")
        (is (= #{} (effs ctx "fx.core/local-fn")) "a local bound to an inline fn is exempt"))
      (testing "value defs: init effects are load-time effects of the namespace"
        (is (= #{} (effs ctx "fx.core/config")))
        (is (= #{} (effs ctx "fx.core/handler-fn")) "fn-valued def counts like defn"))
      (testing "protocol and multimethod impl bodies feed the method var"
        (is (= #{} (effs ctx "fx.core/calls-protocol"))))
      (testing "calls into unknown code are unknown, not pure"
        (is (contains? (effs ctx "fx.core/in-unknown-macro") :unknown/external)))
      (testing "propagation with a why-chain"
        (let [e (entry ctx "fx.core/deref-atom")]
          (is (= '[fx.core/deref-atom clojure.core/swap!] (get-in e [:why :state/write])))))
      (testing ".cljc: effects per lang"
        (let [r (q/effects ctx {:name "fx.plat/now"})
              by-lang (into {} (map (juxt :lang (comp set :effects)) (:items r)))]
          (is (= #{:nondet} (by-lang :clj)))
          (is (= #{:unknown/external} (by-lang :cljs)))))
      (testing "declared metadata replaces the inferred set and stops propagation"
        (is (= :declared (:source (entry ctx "fx.core/quiet-log"))))
        (is (= #{} (effs ctx "fx.core/quiet-log")))
        (is (= #{} (effs ctx "fx.core/uses-quiet")))
        (is (= #{:io/console} (effs ctx "fx.core/noisy")))))))

(deftest effects-edn-overrides-are-pinned
  (testing "an unpinned override applies, and says so"
    (with-snapshot
      (fn [ctx]
        (let [e (entry ctx "fx.core/noisy")]
          (is (= #{} (set (:effects e))))
          (is (= :effects-edn (:declared-in e)))
          (is (:unpinned-override e))))
      :effects-edn "{fx.core/noisy {:effects #{}}}"))
  (testing "an override pinned to an old hash is stale and not applied"
    (with-snapshot
      (fn [ctx]
        (let [e (entry ctx "fx.core/noisy")]
          (is (= #{:io/console} (set (:effects e))))
          (is (= "0000" (get-in e [:stale-override :pinned])))))
      :effects-edn "{fx.core/noisy {:effects #{} :hash \"0000\"}}")))

(deftest where-effects-come-in
  (with-snapshot
    (fn [ctx]
      (testing "introduced here, or inherited from what it calls"
        (is (= '{:introduces {:state/write clojure.core/swap!} :inherits {}}
               (select-keys (entry ctx "fx.origin/bump!") [:introduces :inherits])))
        (is (= '{:introduces {} :inherits {:state/write [fx.origin/bump!]}}
               (select-keys (entry ctx "fx.origin/bump-twice!") [:introduces :inherits]))))
      (testing "both: it prints, and so does something it calls"
        (is (= '{:introduces {:io/console clojure.core/println}
                 :inherits {:io/console [fx.origin/bump-and-tell!] :state/write [fx.origin/bump-and-tell!]}}
               (select-keys (entry ctx "fx.origin/log-and-bump!") [:introduces :inherits]))))
      (testing "an own arity isn't an origin elsewhere"
        (is (= '{:nondet java.lang.System/currentTimeMillis} (:introduces (entry ctx "fx.arity/stamp"))))
        (is (= '{:nondet [fx.arity/stamp]} (:inherits (entry ctx "fx.arity/uses-clock")))))
      (testing "a hand-made declaration is an origin"
        (is (= {:io/net :declared} (:introduces (entry ctx "fx.origin/declared!"))))
        (is (= '{:io/net [fx.origin/declared!]} (:inherits (entry ctx "fx.origin/uses-declared!")))))
      (testing "in a circle of calls, only the one that does it introduces it, and the reason says so"
        (is (= {} (:introduces (entry ctx "fx.origin/tick"))))
        (is (= '[fx.origin/tick fx.origin/tock clojure.core/println] (:io/console (:why (entry ctx "fx.origin/tick")))))
        (is (= '[fx.origin/tock clojure.core/println] (:io/console (:why (entry ctx "fx.origin/tock"))))))
      (testing "a pure function has neither"
        (is (nil? (:introduces (entry ctx "fx.origin/plain"))))))))

(deftest every-effect-has-an-origin
  (with-snapshot
    (fn [ctx]
      (let [{:keys [result] :as computed} (q/snapshot-effects ctx)]
        (doseq [[node {:keys [effects]}] result :when (= :var (first node))
                :let [{:keys [introduces inherits]} (fx/origin computed node)]]
          (is (= (set (keys effects)) (into (set (keys introduces)) (keys inherits))) node))))))

(deftest origins-of-a-project
  (with-snapshot
    (fn [ctx]
      (let [{:keys [items totals]} (q/origins ctx {:name "state/write" :limit 1000})
            at (fn [f] (first (filter #(= f (:fqn %)) items)))]
        (is (= #{:state/write} (set (map :effect items))))
        (is (= '{:effect :state/write :fqn fx.origin/bump! :by clojure.core/swap! :inherited-by 3} (at 'fx.origin/bump!))
            "bump-twice!, bump-and-tell! and, through that one, log-and-bump!")
        (is (nil? (at 'fx.origin/bump-twice!)))
        (is (= (count items) (get-in totals [:state/write :introduce])))
        (is (<= 3 (get-in totals [:state/write :only-inherit]))))
      (testing "without a name: the known effects, not the unknowns"
        (let [es (set (map :effect (:items (q/origins ctx {:limit 1000}))))]
          (is (contains? es :io/console))
          (is (not-any? fx/unknown? es))))
      (testing "tests don't count"
        (is (not-any? #(re-find #"-test$" (namespace (:fqn %))) (:items (q/origins ctx {:limit 1000}))))))))

(deftest impact-reaches-tests
  (with-snapshot
    (fn [ctx]
      (let [r (q/impact ctx {:name "fx.util/helper"})]
        (is (= {:depth 2 :via 'fx.core/pm}
               (select-keys (first (filter #(= 'fx.core/calls-protocol (:fqn %)) (:items r))) [:depth :via]))
            "transitive through the protocol method")
        (is (= 2 (:max-depth r)))
        (is (contains? (:by-ns r) 'fx.core))))))

(deftest per-arity-effects
  (with-snapshot
    (fn [ctx]
      (testing "the var is the union of its arities (design O12)"
        (is (= #{:nondet} (effs ctx "fx.arity/stamp")))
        (is (= {1 [:nondet] 2 []} (update-vals (:arities (entry ctx "fx.arity/stamp")) :effects))))
      (testing "a call reaches the arity matching its argument count"
        (is (= #{} (effs ctx "fx.arity/uses-pure")) "2 args: the pure arity")
        (is (= #{:nondet} (effs ctx "fx.arity/uses-clock")) "1 arg: the arity that reads the clock"))
      (testing "a function passed as a value gets the union"
        (is (= #{:nondet} (effs ctx "fx.arity/passes-ref"))))
      (testing "varargs: calls with enough args reach the variadic arity"
        (is (= #{:io/console} (effs ctx "fx.arity/calls-va")))
        (is (= [:io/console] (get-in (entry ctx "fx.arity/va") [:arities 0 :effects])) "the 0-arity calls the variadic one"))
      (testing "protocol impls sit on the method's var node: every arity inherits them"
        (is (contains? (effs ctx "fx.arity/read-it") :io/fs)))
      (testing "why-chains name the arity"
        (is (= '[fx.arity/uses-clock fx.arity/stamp:1 java.lang.System/currentTimeMillis]
               (get-in (entry ctx "fx.arity/uses-clock") [:why :nondet])))))))

(deftest forcing-a-delay
  (with-snapshot
    (fn [ctx]
      (testing "a delay def's body runs at first force, so its effects reach the forcer (D1)"
        (is (= #{:io/fs} (effs ctx "fx.lazy/basis")))
        (is (= #{:io/fs} (effs ctx "fx.lazy/install"))))
      (testing "forcing a delay is not a state read"
        (is (= #{} (effs ctx "fx.lazy/candidates")) "a key that holds a delay, and elsewhere a plain value")
        (is (= #{} (effs ctx "fx.lazy/local-delay")) "a let-bound delay")
        (is (= #{} (effs ctx "fx.lazy/uses-source"))))
      (testing "other derefs still read state"
        (is (= #{:state/read} (effs ctx "fx.lazy/bump")))
        (is (= #{:state/read} (effs ctx "fx.lazy/shadowed")) "a parameter shadows the delay def")
        (is (= #{:state/read} (effs ctx "fx.lazy/read-cell")) "a key that also holds an atom")))))

(deftest calls-through-a-computed-var
  (with-snapshot
    (fn [ctx]
      (testing "calling a var whose value was computed: any function could run"
        (is (= #{:unknown/dispatch} (effs ctx "fx.facade/via-facade")))
        (is (= #{:unknown/dispatch} (effs ctx "fx.facade/passes-facade")) "passed to a known HOF"))
      (testing "calling literal data is a lookup"
        (is (= #{} (effs ctx "fx.facade/via-table")))))))

(deftest purity-label
  (testing "a function that only changes state isn't labelled deterministic (it was, in ns and cards)"
    (is (= :impure (fx/purity [:state/write]))))
  (is (= [:pure :pure-modulo-logging :read-only :unknown :impure :impure]
         (map fx/purity [[] [:io/log] [:state/read] [:unknown/java] [:io/fs :unknown/java] [:nondet :state/write]]))))

(deftest fact-cards
  (with-snapshot
    (fn [ctx]
      (let [c (:card (q/def* ctx {:name "fx.lazy/install"}))]
        (testing "effects with a short why, and purity"
          (is (= [:io/fs] (:effects c)))
          (is (= :impure (:purity c)))
          (is (= '[fx.lazy/basis clojure.core/slurp] (get-in c [:why :io/fs]))))
        (testing "callers, callees and tests"
          (is (= 0 (get-in c [:callers :total])))
          (is (= '[fx.lazy/basis] (get-in c [:callees :project])))
          (is (= 0 (get-in c [:tests :total])))))
      (testing ":card false leaves it out"
        (is (nil? (:card (q/def* ctx {:name "fx.lazy/install" :card false})))))
      (testing "ns publics carry their purity"
        (is (= :pure (:purity (first (filter #(= 'local-delay (:name %)) (get-in (q/ns* ctx {:name "fx.lazy"}) [:publics :items])))))))
      (testing "impact pages its tests"
        (is (map? (:tests (q/impact ctx {:name "fx.util/helper"}))))))))

(deftest explore-a-question
  (with-snapshot
    (fn [ctx]
      (let [r (q/explore ctx {:query "how does fx.lazy/install work"})
            fqns (map :fqn (:vars r))]
        (testing "the named var first, then what it calls"
          (is (= 'fx.lazy/install (first fqns)))
          (is (= 'fx.lazy/basis (second fqns))))
        (testing "call paths among the hits"
          (is (some #{'[fx.lazy/install fx.lazy/basis]} (:paths r))))
        (testing "source in Read format, and per var effects"
          (is (re-find #"(?m)^     8\t\(defn install" (:text r)))
          (is (re-find #"fx.lazy/install .*\n      effects \[:io/fs\]" (:text r)))))
      (testing "a budget of 0 lines shows no source but still lists the vars"
        (let [r (q/explore ctx {:query "fx.lazy/install" :lines 0})]
          (is (every? (complement :source-shown) (:vars r)))
          (is (re-find #"source not shown: budget" (:text r)))))
      (testing "a blank query is refused"
        (is (thrown? clojure.lang.ExceptionInfo (q/explore ctx {:query " "})))))))

(deftest no-false-pures
  ;; P0 of docs/design/klara-lessons.md (appendix A) and the 2026-12-22 decisions
  ;; (docs/design/core-table-review.md)
  (with-snapshot
    (fn [ctx]
      (let [e #(effs ctx (str "probe.core/" %))]
        (testing "writes to an argument, global state and I/O are not pure"
          (doseq [f ["w-aset" "w-aset-byte" "w-arrays-fill" "w-arrays-sort" "w-conj!" "w-assoc!"
                     "g-derive" "g-add-tap" "g-remove-method" "g-ensure" "g-var-get" "g-extend" "g-gensym"
                     "g-in-ns" "g-ns-map" "g-refer"
                     "io-file-seq" "io-line-seq" "io-read" "io-compile" "io-json-stream" "io-json-parse"]]
            (is (seq (e f)) f)))
        (testing "calling a function it was handed is :unknown/param"
          (doseq [f ["h-reductions" "h-tree-seq" "h-complement" "h-sort-cmp" "h-walk" "h-replace"
                     "h-sequence" "h-into"]]
            (is (contains? (e f) :unknown/param) f)))
        (testing "pure code stays pure, including writes to objects made in the function"
          (doseq [f ["c-pure" "c-sort" "l-local-array" "l-transient" "l-loop-transient" "l-fill-local"
                     "d-nonce" "d-aget" "d-re-find-2" "s-core-type"]]
            (is (= #{} (e f)) f)))
        (testing "sort of an object array argument is a documented exception"
          (is (= #{} (e "w-sort-array"))))
        (testing "the 2026-12-22 decisions"
          (is (= #{:state/settings} (e "d-format")) "the default locale")
          (is (= #{} (e "d-format-hex")) "a literal with locale-free conversions")
          (is (= #{} (e "d-format-last")))
          (is (= #{} (e "d-string-value-of")) "other String methods stay pure")
          (doseq [f ["d-format-upper" "d-format-arg" "d-format-threaded" "d-string-format"]]
            (is (= #{:state/settings} (e f)) f))
          (is (= #{:state/new :concurrency} (e "d-new-atom")))
          (is (= #{:state/write :state/read} (e "d-local-atom")) "a local atom: no :state/new")
          (is (contains? (e "d-closure-atom") :state/new) "leaves through the closure")
          (is (= #{:state/new} (e "d-returned-transient")))
          (is (= #{:nondet/run} (e "d-hash")))
          (is (= #{:state/read :state/write} (e "d-re-find-1")))
          (is (= #{:state/define} (e "d-inner-defn")))
          (is (= #{:unknown/core :unknown/param} (e "d-unlisted")) "and may call what it is given (§7.3)"))
        (testing "the safe effects: not pure, still read-only"
          (is (= :read-only (fx/purity (e "d-returned-transient"))))
          (is (= :impure (fx/purity (e "d-new-atom")))
              "an atom also carries :concurrency (Q13), which the views count as impure"))))))

(deftest cljs-only-names
  (with-snapshot
    (fn [ctx]
      (let [cljs #(->> (q/effects ctx {:name (str "probe.keys/" %)}) :items (filter (comp #{:cljs} :lang)) first :effects)]
        (is (= [] (cljs "js-names")) "listed in cljs.core.edn")
        (is (= [:unknown/core] (cljs "js-unlisted")) "anything else stays unknown")))))
