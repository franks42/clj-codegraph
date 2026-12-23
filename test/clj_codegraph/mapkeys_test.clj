(ns clj-codegraph.mapkeys-test
  "Map keys read and added per function (clj-codegraph.mapkeys), on probe.keys."
  (:require [clj-codegraph.index :as index]
            [clj-codegraph.params :as params]
            [clj-codegraph.query :as q]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [datalevin.core :as d]))

(def ^:dynamic *ctx* nil)

(use-fixtures :once
  (fn [t]
    (let [repo (tu/fixture-repo) db-dir (tu/temp-dir "cg-kdb") conn (store/open db-dir)]
      (try
        (let [{:keys [snap]} (index/index-snapshot! conn {:repo repo :kind :commit})]
          (binding [*ctx* (q/context (d/db conn) snap)] (t)))
        (finally (store/close conn) (tu/delete-tree db-dir) (tu/delete-tree repo))))))

(defn- items [nm] (:items (q/map-keys *ctx* {:name (str "probe.keys/" nm)})))
(defn- arg [nm i] (first (filter #(= i (:arg %)) (:args (first (items nm))))))
(defn- paths [nm op] (mapv :path (get (arg nm 0) op)))

(deftest reads
  (testing "destructuring, with :keys, :ns/keys and :as"
    (is (= [[:roles] [:session] [:user/id]] (paths "authorize" :reads)))
    (is (= "req" (:name (arg "authorize" 0)))))
  (testing "direct lookups, get with a default, get-in, threading"
    (is (= #{[:a] [:b] [:c] ["s"] [:d :e] [:f :g]} (set (paths "lookups" :reads))))
    (is (= [[:c]] (mapv :path (filter :optional? (:reads (arg "lookups" 0)))))))
  (testing "a local keeps its place; nested patterns; :or makes a key optional"
    (is (= [[:server :port] [:user :name]] (paths "nested" :reads)))
    (is (:optional? (first (:reads (arg "nested" 0))))))
  (testing "a key the function wrote itself isn't read from the argument"
    (is (= [[:n]] (paths "own-key" :reads)))
    (is (= [[:tmp]] (paths "own-key" :adds)))
    (is (= [[:z]] (paths "branchy" :reads)) "written on one branch only: still read"))
  (testing "keyword arguments, an fn in a def, an atom's content"
    (is (= {:path [:deep] :optional? true} (dissoc (first (:reads (arg "kwargs" 1))) :lines)))
    (is (= [[:v]] (paths "as-value" :reads)))
    (is (= [[:mm]] (paths "dispatched" :reads)) "a defmethod with a vector dispatch value")
    (is (= [[[:first]] [[:last]]] [(paths "in-atom" :reads) (paths "in-atom" :adds)]))))

(deftest adds
  (is (= [[:probe.keys/seen] [:session/expires]] (paths "enrich" :adds)) "::k is resolved")
  (is (= [[:by :day] [:hits] [:x :y]] (paths "counted" :adds)))
  (is (= [[:by :day] [:hits]] (paths "counted" :reads)) "update reads what it changes"))

(deftest per-arity-and-language
  (is (= [[1 [[:one]] nil] [2 nil [[:two]]]]
         (for [a (:args (first (items "arities")))]
           [(:arity a) (some->> (:reads a) (mapv :path)) (some->> (:adds a) (mapv :path))])))
  (is (= [[[:clj] [:jvm]] [[:cljs] [:js]]]
         (for [i (items "per-lang")] [(:langs i) (-> i :args first :reads first :path)])))
  (is (= [[:clj :cljs]] (mapv :langs (items "enrich"))) "the same in both: one item"))

(deftest aliased-keywords
  (is (= [[:clojure.set/k] [:probe.keys/own]] (paths "aliased" :reads))))

(deftest says-what-it-misses
  (testing "passed on, with what the callee itself reads or adds"
    (let [p (:passed-on (arg "passes" 0))]
      (is (= '[probe.keys/authorize probe.keys/enrich] (mapv :to p)))
      (is (= [[:roles] [:session] [:user/id]] (mapv :path (:reads (first p)))))
      (is (= [[:probe.keys/seen] [:session/expires]] (mapv :path (:adds (second p)))))))
  (testing "a computed key and the whole map used"
    (is (= [:computed-key :select-keys] (mapv :why (:missed (arg "incomplete" 0))))))
  (testing "contains? may ask a set: not a key read"
    (is (= [{:why :contains? :path [:roles :admin]}] (mapv #(dissoc % :lines) (:missed (arg "authorize" 0))))))
  (is (string? (:not-covered (q/map-keys *ctx* {:name "probe.keys/no-maps"})))))

(deftest one-item-per-file
  (is (= [["src/fx/more.clj" [[:b]]] ["src/fx/shapes.clj" [[:a]]]]
         (for [i (:items (q/map-keys *ctx* {:name "fx.shapes/shape"}))]
           [(:path i) (mapv :path (:reads (first (:args i))))]))))

(deftest other-maps-and-none
  (is (= ["{…}"] (mapv :on (:others (first (items "built"))))))
  (is (= [{:on "x" :path [:id]}]
         (for [o (:others (first (items "others"))) r (:reads o)] {:on (:on o) :path (:path r)})))
  (is (= [] (items "no-maps")))
  (is (= [] (items "cased")) "a list of case constants isn't a lookup")
  (is (thrown? clojure.lang.ExceptionInfo (items "no-such-var"))))

(deftest locale-free-formats
  (is (every? params/locale-free-format? ["" "%02x" "%s: %s" "%-10s|%%" "%1$s" "%08X"]))
  (is (not-any? params/locale-free-format? ["%d" "%05d" "%.2f" "%,x" "%S" "%tY" "%h" "%n" "%" nil 'f])))
