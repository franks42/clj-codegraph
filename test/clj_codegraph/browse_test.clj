(ns clj-codegraph.browse-test
  "The browsing page: the model on its own, and bin/cg-browse (bb) against a daemon on
  a temp socket."
  (:require [clj-codegraph.browse.model :as model]
            [clj-codegraph.effects :as fx]
            [clj-codegraph.explain :as explain]
            [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [datalevin.core :as d]
            [clj-codegraph.jobs :as jobs]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.net Socket]))

(deftest layers-test
  (is (= '{a 2 b 1 c 0 d 0} (model/layers '{a #{b c} b #{c} d #{}})))
  (testing "a cycle terminates and every namespace gets a layer"
    (is (= '#{a b c} (set (keys (model/layers '{a #{b} b #{a c} c #{}})))))))

(deftest effect-summary-test
  (is (= [nil :pure :unknown :effects :effects]
         (map model/effect-summary [nil [] [:unknown/java] [:io/fs] [:io/fs :unknown/java]]))))

(deftest source-links-test
  (let [src "(defn f [x]\n  (u/g x) (map h x)\n  \"g\")"
        text (fn [{:keys [start end]}] (subs src start end))
        ;; the source starts at file row 10, column 3; usages point at a call's paren or at a name
        links (model/source-links src 10 3 '[[n.u/g 11 3] [n/h 11 16] [n/z 11 3] [n/g 12 3] [n/g 40 1]])]
    (is (= '[["u/g" n.u/g] ["h" n/h]] (map (juxt text :fqn) links))
        "only where the text really is that name")))

;;; walks

(deftest paint-test
  (let [src "(defn f [x]\n  (g x)\n  (h x))"
        {:keys [spans missing]} (model/paint src ["(g x)" "(gone)"] ["(h x)"])
        text (fn [k] (mapv #(subs src (:start %) (:end %)) (filter #(= k (:kind %)) spans)))]
    (is (= src (apply str (map #(subs src (:start %) (:end %)) spans))) "nothing is lost")
    (is (= ["(g x)"] (text :focus)))
    (is (= ["(defn f [x]" "(h x)"] (text :path)))
    (is (= ["(gone)"] missing))))

(deftest walks-are-well-formed
  (doseq [w ["signing" "verifying"]
          :let [{:keys [steps recorded]} (edn/read-string (slurp (str "docs/design/walk-trial/signet." w ".edn")))
                order (:order recorded)]]
    (is (apply distinct? (map :id steps)))
    (doseq [[i s] (map-indexed vector steps)]
      (testing (:id s)
        (is (= #{"101" "201" "301" "ai"} (set (keys (:text s)))))
        (is (seq (:focus s)))
        (is (= (zero? i) (nil? (:move s))))
        (when (:parent s) (is (some #{(:parent s)} (map :id (take i steps))) "opened by an earlier step"))))
    (is (= (filter (set (map :in steps)) order) (distinct (map :in steps))) "functions are entered in the order of the recorded run")))

(defn- http-get
  "[status body], over a plain socket so that the Host header can be chosen."
  [port path host]
  (with-open [s (Socket. "127.0.0.1" (int port))]
    (let [w (io/writer (.getOutputStream s))]
      (.write w (str "GET " path " HTTP/1.1\r\nHost: " host "\r\nConnection: close\r\n\r\n"))
      (.flush w)
      (let [resp (slurp (.getInputStream s))]
        [(parse-long (second (re-find #"^HTTP/1.1 (\d+)" resp))) resp]))))

(deftest browse-end-to-end
  (let [repo (tu/fixture-repo)
        walks (tu/temp-dir "cg-walks")
        db-dir (tu/temp-dir "cg-bdb")
        sock (str (tu/temp-dir "cg-bsock") "/cg.sock")
        conn (store/open db-dir)
        {:keys [server queue]} (server/start! conn sock :background? true)
        pb (doto (ProcessBuilder. ["bb" "bin/cg-browse" repo "--port" "0" "--no-open" "--walks" walks]) (.redirectErrorStream true))
        _ (.put (.environment pb) "CG_SOCKET" sock)
        proc (.start pb)]
    (try
      (let [line (.readLine (io/reader (.getInputStream proc)))
            [_ port base] (re-find #"http://127\.0\.0\.1:(\d+)(/p/[^/]+)/" (str line))
            port (some-> port parse-long)
            get* (fn [path] (http-get port path (str "127.0.0.1:" port)))]
        (is port line)
        (when port
          (testing "projects → namespaces → one namespace → one var"
            (is (str/includes? (second (get* "/")) (str "href=\"" base "/\"")))
            (is (str/includes? (second (get* (str base "/"))) "ns?name=fx.util"))
            (is (str/includes? (second (get* (str base "/ns?name=fx.util"))) "var?name=fx.util%2Fhelper"))
            (let [[status body] (get* (str base "/var?name=fx.util%2Fhelper"))]
              (is (= 200 status))
              (is (str/includes? body "src/fx/util.clj:"))))
          (testing "a change on disk shows on the next load, escaped"
            (spit (io/file repo "src/fx/fresh.clj") "(ns fx.fresh \"<script>alert(1)</script>\")\n(defn brand-new [] 1)\n")
            (Thread/sleep 1100)
            (let [[status body] (get* (str base "/ns?name=fx.fresh"))]
              (is (= 200 status))
              (is (str/includes? body "brand-new"))
              (is (str/includes? body "&lt;script&gt;alert"))
              (is (not (str/includes? body "<script>alert")))))
          (testing "explanations: stored ones show, with Markdown rendered and escaped"
            (let [ctx (q/context (d/db conn) (:snap (index/index-snapshot! conn {:repo repo :kind :worktree})))]
              (explain/add! conn ctx {:items [{:target-kind :var :target "fx.util/helper" :level "201" :author "test"
                                               :text "Uses [[fx.util/helper|itself]] and [[fx.util]], `x<y` **b** _i_ snake_case.\n\n- one\n  more\n- two\n\n```clojure\n(f \"<s>\")\n```"}]}))
            (Thread/sleep 1100)
            (let [[status body] (get* (str base "/var?name=fx.util%2Fhelper"))]
              (is (= 200 status))
              (is (not (str/includes? body "Thread of work")) "only when there is one")
              (is (re-find #"href=\"/p/[^\"]+/var\?name=fx.util%2Fhelper\">itself</a>" body))
              (is (re-find #"href=\"/p/[^\"]+/ns\?name=fx.util\">fx.util</a>" body))
              (is (str/includes? body "<code>x&lt;y</code> <strong>b</strong> <em>i</em> snake_case"))
              (is (str/includes? body "<li>one more</li><li>two</li>"))
              (is (str/includes? body "&lt;s&gt;"))
              (is (str/includes? body "Written by test on"))
              (is (str/includes? body "Not reviewed yet."))))
          (testing "a walk: each step says how we know, and a snippet that's gone is reported"
            (spit (io/file repo "src/fx/walked.clj") "(ns fx.walked)\n(defn b [x] (inc x))\n(defn a [x]\n  (b x))\n")
            (spit (io/file walks "w.edn")
                  (pr-str {:id "w" :project (last (str/split base #"/")) :title "A <walk>" :summary "s" :author "test"
                           :steps '[{:id :a :title "Start" :in fx.walked/a :focus ["(b x)"] :text {"101" "Go."}}
                                    {:id :b :title "Then" :in fx.walked/b :move :call :parent :a :focus ["(dec x)"] :text {"101" "On."}}
                                    {:id :c :title "Odd" :in fx.walked/a :move :call :parent :b :focus ["(b x)"] :text {"101" "Hm."}}]}))
            (Thread/sleep 1100)
            (is (str/includes? (second (get* (str base "/"))) "walk?name=w"))
            (let [[status body] (get* (str base "/walk?name=w"))
                  times (fn [s] (count (re-seq (re-pattern s) body)))]
              (is (= 200 status))
              (is (str/includes? body "A &lt;walk&gt;"))
              (is (= 1 (times "The code graph has this call")))
              (is (= 1 (times "Nothing confirms this step")))
              (is (= 1 (times "has changed since this step")))
              (is (re-find #"class=\"at-focus\">\(<a href=[^>]+>b</a> x\)" body) "links survive inside the lit part"))
            (is (= 404 (first (get* (str base "/walk?name=nope"))))))
          (testing "a draft: no texts yet, so the docstring shows"
            (spit (io/file walks "d.edn")
                  (pr-str {:id "d" :project (last (str/split base #"/")) :title "D" :summary "s" :author "cg-record" :draft true
                           :steps '[{:id :a :title "a" :in fx.walked/a :focus ["(b x)"] :helpers [fx.walked/b]}]}))
            (let [[status body] (get* (str base "/walk?name=d"))]
              (is (= 200 status))
              (is (str/includes? body "A draft made from a recorded run"))
              (is (str/includes? body "no docstring"))
              (is (str/includes? body "Small helpers on the way"))))
          (testing "introduced and inherited effects look different, and say where from"
            (let [body (second (get* (str base "/ns?name=fx.origin")))]
              (is (re-find #"badge effect introduced[^>]*Introduced here, by clojure.core/swap!" body))
              (is (re-find #"badge effect(?! introduced)[^>]*Inherited from fx.origin/bump!" body)))
            (is (str/includes? (second (get* (str base "/var?name=fx.origin/bump-twice!"))) "Inherited from fx.origin/bump!")))
          (testing "the list of places where effects come in"
            (let [[status body] (get* (str base "/origins"))]
              (is (= 200 status))
              (is (str/includes? body "id=\"state-write\""))
              (is (str/includes? body "fx.origin/bump!"))))
          (testing "side effects that may happen again: the list, and on the function's own page"
            (let [[status body] (get* (str base "/retries"))]
              (is (= 200 status))
              (is (str/includes? body "fx.retry%2Fnamed-bad%21"))
              (is (not (str/includes? body "fx.retry%2Fnamed-good%21"))))
            (is (str/includes? (second (get* (str base "/var?name=fx.retry/named-bad!"))) "May run more than once"))
            (is (not (str/includes? (second (get* (str base "/var?name=fx.retry/named-good!"))) "May run more than once"))))
          (testing "a daemon from before the origins: the pages still work, and say what's missing"
            (with-redefs [fx/origin (constantly nil)
                          q/ops (dissoc q/ops :origins :retries)]
              (let [[status body] (get* (str base "/ns?name=fx.origin"))]
                (is (= 200 status))
                (is (str/includes? body "badge effect"))
                (is (str/includes? body "bin/cg-daemon restart")))
              (is (= 200 (first (get* (str base "/var?name=fx.origin/bump-twice!")))))
              (doseq [page ["/origins" "/retries"]
                      :let [[status body] (get* (str base page))]]
                (is (= 503 status))
                (is (str/includes? body "bin/cg-daemon restart")))))
          (testing "labels explain themselves"
            (let [[status body] (get* "/labels")]
              (is (= 200 status))
              (is (str/includes? body "id=\"state-read\"")))
            (is (re-find #"class=\"badge pure label\"|class=\"label badge pure\"" (second (get* (str base "/ns?name=fx.util")))))
            (is (str/includes? (second (get* (str base "/ns?name=fx.util"))) "Calling it changes nothing outside it")))
          (testing "what isn't there"
            (is (= 404 (first (get* (str base "/var?name=fx.util%2Fnope")))))
            (is (= 404 (first (get* "/p/nope/"))))
            (is (= 404 (first (get* "/etc/passwd")))))
          (testing "another host name is refused, so other sites can't read the page"
            (is (= 403 (first (http-get port "/" "example.com")))))))
      (finally
        (.destroy proc)
        (jobs/stop! queue)
        (.close ^java.nio.channels.ServerSocketChannel server)
        (store/close conn)
        (tu/delete-tree db-dir) (tu/delete-tree walks) (tu/delete-tree repo)))))
