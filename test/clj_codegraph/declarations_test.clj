(ns clj-codegraph.declarations-test
  "P1-a of docs/design/klara-lessons.md: a declaration is checked against the effects its
  function's callees had when it was pinned."
  (:require [clj-codegraph.effects :as fx]
            [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [datalevin.core :as d]))

(def files
  {"src/a/c.clj" "(ns a.c)\n(defn g [x] x)\n(defn w [x] (spit \"f\" x))\n(defn k ([x] x) ([x y] [x y]))\n"
   "src/a/b.clj" (str "(ns a.b (:require [a.c :as c]))\n"
                      "(defn f [x] (println x) (c/g x))\n"
                      "(defn top [x] (f x))\n"
                      "(defn outer [x] (top x))\n"
                      "(defn ^{:effects #{}} m [x] (c/g x))\n"
                      "(defn many ([x] (c/k x)) ([x y] (c/k x y)))\n"
                      "(defn even [n] (if (zero? n) (c/g n) (odd (dec n))))\n"
                      "(defn odd [n] (even (dec n)))\n")})

(def g-writes "(ns a.c)\n(defn g [x] (spit \"f\" x))\n(defn w [x] x)\n(defn k ([x] x) ([x y] (println x y)))\n")

(defn- with-repo
  "f gets {:write! (fn [path text]) :fx (fn [name & opts]) :pin (fn [name])}; :fx re-indexes first."
  [f]
  (let [repo (tu/temp-dir "cg-decl") db-dir (tu/temp-dir "cg-decldb") conn (store/open db-dir)
        write! (fn [path text] (let [x (io/file repo path)] (io/make-parents x) (spit x text)))
        ask (fn [args] (let [{:keys [snap]} (index/index-snapshot! conn {:repo repo :kind :worktree})]
                         (q/effects (q/context (d/db conn) snap) args)))]
    (try
      (tu/git! repo "init" "-q")
      (doseq [[p t] files] (write! p t))
      (f {:write! write! :repo repo :conn conn
          :fx (fn [nm] (first (:items (ask {:name nm}))))
          :pin (fn [nm] (:pin (ask {:name nm :pin true})))
          :declare! (fn [m] (write! "effects.edn" (pr-str m)))})
      (finally (store/close conn) (tu/delete-tree db-dir) (tu/delete-tree repo)))))

(defn- purity [e] (fx/purity (:effects e)))

(deftest the-review-example
  (with-repo
    (fn [{:keys [write! fx pin declare!]}]
      (declare! {'a.b/f (assoc (pin "a.b/f") :effects #{})})
      (testing "while nothing changed, the declaration holds"
        (is (= [] (:effects (fx "a.b/f")) (:effects (fx "a.b/top"))))
        (is (nil? (:context-changed (fx "a.b/f"))))
        (is (= [:io/console] (keys (:inferred (fx "a.b/f")))) "what the code gives is shown beside it"))
      (write! "src/a/c.clj" g-writes)
      (testing "a callee gained an effect: the declaration and its callers are in doubt"
        (is (= {:gained '{a.c/g #{:io/fs}}} (:context-changed (fx "a.b/f"))))
        (is (= [:unknown/declaration] (:effects (fx "a.b/f")) (:effects (fx "a.b/top"))))
        (is (= :unknown (purity (fx "a.b/f")) (purity (fx "a.b/top"))) "not pure")
        (is (= '[a.b/top a.b/f :declared/context-changed] (get-in (fx "a.b/top") [:why :unknown/declaration])))
        (is (= '{:io/console [a.b/f clojure.core/println] :io/fs [a.b/f a.c/g clojure.core/spit]}
               (:inferred (fx "a.b/f")))))
      (testing "pinned again after a look, it holds again"
        (declare! {'a.b/f (assoc (pin "a.b/f") :effects #{:io/fs})})
        (is (= [:io/fs] (:effects (fx "a.b/f")) (:effects (fx "a.b/top"))))))))

(deftest what-does-not-count
  (with-repo
    (fn [{:keys [write! fx pin declare!]}]
      (write! "src/a/c.clj" g-writes)
      (declare! {'a.b/f (assoc (pin "a.b/f") :effects #{})})
      (is (= '{a.c/g #{:io/fs}} (:context (pin "a.b/f"))))
      (testing "a callee that lost an effect leaves the declaration safe"
        (write! "src/a/c.clj" (files "src/a/c.clj"))
        (is (= [] (:effects (fx "a.b/f")))))
      (testing "without a context the declaration still wins, and says that nothing watches it"
        (declare! {'a.b/f {:effects #{}}})
        (write! "src/a/c.clj" g-writes)
        (is (= [] (:effects (fx "a.b/f"))))
        (is (:unpinned-context (fx "a.b/f")))
        (is (contains? (:inferred (fx "a.b/f")) :io/fs))))))

(deftest doubt-passes-through-declarations
  (with-repo
    (fn [{:keys [write! fx pin declare!]}]
      (let [f (assoc (pin "a.b/f") :effects #{})
            _ (declare! {'a.b/f f})
            top (assoc (pin "a.b/top") :effects #{})]
        (declare! {'a.b/f f 'a.b/top top})
        (is (= [] (:effects (fx "a.b/outer"))))
        (write! "src/a/c.clj" g-writes)
        (is (= [:unknown/declaration] (:effects (fx "a.b/outer"))) "top's declaration relied on f's")
        (is (= {} (:context (pin "a.b/top"))) "a pin never records the doubt itself")))))

(deftest metadata-can-be-pinned
  (with-repo
    (fn [{:keys [write! fx pin declare!]}]
      (is (:unpinned-context (fx "a.b/m")))
      (declare! {'a.b/m (pin "a.b/m")})
      (is (= [] (:effects (fx "a.b/m"))))
      (is (nil? (:unpinned-context (fx "a.b/m"))))
      (write! "src/a/c.clj" g-writes)
      (is (= [:unknown/declaration] (:effects (fx "a.b/m"))))
      (testing "its own source changed since"
        (write! "src/a/c.clj" (files "src/a/c.clj"))
        (declare! {'a.b/m (assoc (pin "a.b/m") :hash "0000")})
        (is (= "0000" (get-in (fx "a.b/m") [:context-changed :source :pinned]))))
      (testing "an entry with no :effects and no metadata declares nothing"
        (declare! {'a.b/f {}})
        (is (= [:io/console] (:effects (fx "a.b/f"))))
        (is (:override-without-effects (fx "a.b/f")))))))

(deftest arities-and-recursion
  (with-repo
    (fn [{:keys [write! fx pin declare!]}]
      (declare! {'a.b/many (assoc (pin "a.b/many") :effects #{}) 'a.b/even (assoc (pin "a.b/even") :effects #{})})
      (is (= [] (:effects (fx "a.b/many")) (:effects (fx "a.b/odd"))))
      (write! "src/a/c.clj" g-writes)
      (is (= '{a.c/k:2 #{:io/console}} (get-in (fx "a.b/many") [:context-changed :gained])))
      (is (= #{[:unknown/declaration]} (set (map :effects (vals (:arities (fx "a.b/many")))))))
      (is (= '{a.c/g #{:io/fs}} (get-in (fx "a.b/even") [:context-changed :gained])))
      (is (= [:unknown/declaration] (:effects (fx "a.b/odd")))))))

(deftest daemon-sees-effects-edn-edits
  (with-repo
    (fn [{:keys [conn repo fx declare!]}]
      (fx "a.b/f") ; indexed
      (let [ask #(-> (server/handle {:conn conn} (pr-str {:op :effects :repo repo :args {:name "a.b/f"}})) :ok :items first :effects)]
        (is (= [:io/console] (ask)))
        (declare! {'a.b/f {:effects #{}}})
        (is (= [] (ask)) "without re-indexing any source file")))))
