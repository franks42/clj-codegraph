(ns clj-codegraph.browse-test
  "The browsing page: the model on its own, and bin/cg-browse (bb) against a daemon on
  a temp socket."
  (:require [clj-codegraph.browse.model :as model]
            [clj-codegraph.explain :as explain]
            [clj-codegraph.index :as index]
            [clj-codegraph.query :as q]
            [datalevin.core :as d]
            [clj-codegraph.jobs :as jobs]
            [clj-codegraph.server :as server]
            [clj-codegraph.store :as store]
            [clj-codegraph.test-util :as tu]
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
        db-dir (tu/temp-dir "cg-bdb")
        sock (str (tu/temp-dir "cg-bsock") "/cg.sock")
        conn (store/open db-dir)
        {:keys [server queue]} (server/start! conn sock :background? true)
        pb (doto (ProcessBuilder. ["bb" "bin/cg-browse" repo "--port" "0" "--no-open"]) (.redirectErrorStream true))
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
        (tu/delete-tree db-dir) (tu/delete-tree repo)))))
