(ns clj-codegraph.record-test
  "From a recorded run to a draft walk: the parts, and bin/cg-record on a small project."
  (:require [clj-codegraph.jobs :as jobs]
            [clj-codegraph.record :as record]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(deftest class-owner-test
  (let [owner #(record/class-owner '#{my.app my.app-util} %)]
    (is (= '{:ns my.app :name run! :closure? false} (owner "my.app$run_BANG_")))
    (is (= '{:ns my.app-util :name f :closure? true} (owner "my.app_util$f$fn__12")))
    (is (= '{:ns my.app :name f :closure? true} (owner "my.app$f$reify__3$fn__4")))
    (is (= '{:ns my.app :closure? true} (owner "my.app$fn__7")) "a defmethod: the class doesn't name it")
    (is (= '{:ns my.app :closure? true} (owner "my.app.Rec")))
    (is (nil? (owner "clojure.core$map")))))

(deftest snippet-test
  (let [src "(defn f [x]\n  (g x)\n  (h (g x)))"
        v {:source src :row 10 :col 1 :usages '[[a/g 11 3 11 8] [a/h 12 3 12 12] [a/g 12 6 12 11]]}]
    (is (= "(g x)" (record/snippet v 11 'a/g)))
    (is (= "(h (g x))" (record/snippet v 12 'a/h)))
    (is (= "(h (g x))" (record/snippet v 12 'a/g)) "the same text comes earlier: take the list around it")
    (is (= "(h (g x))" (record/snippet v 12 'other/z)) "no such call in the graph: the list on that line")
    (is (nil? (record/snippet v nil 'a/g)))))

(def ^:private app
  "(ns mini.app
  (:require [clojure.string :as str]))

(defprotocol Store (-put [s k v]))

(defn tidy [s] (str/trim s))

(defn known? [m k] (contains? m k))

(defn with-lock [f]
  (try (f) (finally nil)))

(defn save! [a k v]
  (known? @a k)
  (swap! a assoc k (tidy v)))

(defn memory-store [a]
  (reify Store
    (-put [_ k v] (save! a k v))))

(defn check [x]
  (when (str/blank? x) (throw (ex-info \"blank\" {})))
  x)

(defn ^long fast [^long n] (inc n))

(defn put [store k v]
  (check v)
  (with-lock (fn [] (-put store k v))))

(defn put-all
  ([store m] (put-all store m nil))
  ([store m _]
   (doseq [[k v] m] (put store k v))
   (fast 1)
   (str/upper-case \"done\")))

(defn escape! [f] (spit f \"x\"))
")

(deftest record-end-to-end
  (let [repo (tu/temp-dir "cg-rec") out (tu/temp-dir "cg-rec-out") db-dir (tu/temp-dir "cg-recdb")
        sock (str (tu/temp-dir "cg-recsock") "/cg.sock")
        conn (store/open db-dir)
        {:keys [server queue]} (server/start! conn sock :background? true)
        mac? (.exists (io/file "/usr/bin/sandbox-exec"))
        bin (.getCanonicalPath (io/file "bin/cg-record"))
        record (fn [id & args]
                 (let [file (str (io/file out (str id ".edn")))
                       r (apply sh/sh (concat [bin "--id" id "--out" file] (when-not mac? ["--no-sandbox"]) args
                                              [:dir (str repo) :env (assoc (into {} (System/getenv)) "CG_SOCKET" sock)]))]
                   (assoc r :walk (when (.exists (io/file file)) (edn/read-string (slurp file))))))]
    (try
      (io/make-parents (io/file repo "src/mini/app.clj"))
      (spit (io/file repo "src/mini/app.clj") app)
      (spit (io/file repo "deps.edn") "{:paths [\"src\"] :deps {org.clojure/clojure {:mvn/version \"1.12.4\"}}}")
      (sh/sh "git" "init" "-q" :dir (str repo))
      (sh/sh "git" "add" "." :dir (str repo))
      (sh/sh "git" "-c" "user.name=t" "-c" "user.email=t@example.com" "commit" "-qm" "x" :dir (str repo))
      (let [escapee (str (io/file out "escaped.txt"))
            ;; independent runs, at the same time
            [good thrown escaped] (mapv deref [(future (record "good" "--setup" "(def a (atom {})) (def s (mini.app/memory-store a))"
                                                               "(mini.app/put-all s {:x \" 1 \" :y \" 2 \" :z \" 3 \"})"))
                                               (future (record "thrown" "(mini.app/check \" \")"))
                                               (future (record "escaped" (str "(mini.app/escape! " (pr-str escapee) ")")))])
            {:keys [steps recorded draft]} (:walk good)
            step (fn [f] (first (filter #(= f (:in %)) steps)))]
        (is (zero? (:exit good)) (:err good))
        (is draft)
        (testing "the path, with the protocol method and the closure the call graph can't follow"
          (is (= '[mini.app/put-all mini.app/put mini.app/check mini.app/with-lock mini.app/memory-store mini.app/save!]
                 (filterv '#{mini.app/put-all mini.app/put mini.app/check mini.app/with-lock mini.app/memory-store mini.app/save!}
                          (:order recorded))))
          (is (= [nil :call :call :dispatch] (mapv (comp :move step) '[mini.app/put-all mini.app/put mini.app/with-lock mini.app/memory-store])))
          (is (= ["(save! a k v)"] (:focus (step 'mini.app/memory-store)))))
        (testing "a loop is one step, a two-arity hop none, and a small helper is only named"
          (is (= 3 (:times (step 'mini.app/put))))
          (is (= ["(put store k v)"] (:focus (step 'mini.app/put-all))))
          (is (nil? (step 'mini.app/known?)))
          (is (some #{'mini.app/known?} (:helpers (step 'mini.app/save!))))
          (is (= '[clojure.string/trim] (:libraries (step 'mini.app/tidy))) "it calls a library, so it's a step")
          (is (= 1 (count (filter #(= 'mini.app/put (:in %)) (filter #(= :call (:move %)) steps))))))
        (testing "every focus is text of the source"
          (doseq [s steps f (:focus s)] (is (str/includes? app f) f)))
        (testing "arguments and results aren't recorded"
          (is (not (str/includes? (pr-str (dissoc (:walk good) :summary :recorded)) "DONE"))))
        (testing "an expression that throws still gives a path"
          (is (= "clojure.lang.ExceptionInfo" (get-in thrown [:walk :recorded :threw])))
          (is (= 'mini.app/check (:in (first (get-in thrown [:walk :steps]))))))
        (when mac?
          (testing "the sandbox keeps the run from writing outside its copy"
            (is (not (.exists (io/file escapee))))
            (is (get-in escaped [:walk :recorded :threw]))))
        (testing "a draft never overwrites a file"
          (let [again (record "good" "(mini.app/tidy \"x\")")]
            (is (= 1 (:exit again)))
            (is (str/includes? (:err again) "exists"))))
        (is (= "" (:out (sh/sh "git" "status" "--porcelain" :dir (str repo)))) "the project itself is untouched"))
      (finally
        (jobs/stop! queue)
        (.close ^java.nio.channels.ServerSocketChannel server)
        (store/close conn)
        (run! tu/delete-tree [db-dir out repo])))))
