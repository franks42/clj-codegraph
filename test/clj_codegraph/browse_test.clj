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

(deftest the-reading-order-has-no-gaps
  (is (= [["dh" 1] ["box" 2] ["handshake" 3] ["mallory" 4]]
         (->> ["mallory" "handshake" "box" "dh"]
              (map #(edn/read-string (slurp (str "docs/design/walk-trial/hybrid-flightdeck-noise." % ".edn"))))
              (map (juxt :id (comp :nr :start-here)))
              (sort-by second)))))

(deftest an-exchange-is-well-formed
  (doseq [w ["hybrid-flightdeck-noise.dh" "hybrid-flightdeck-noise.box" "hybrid-flightdeck-noise.handshake" "hybrid-flightdeck-noise.mallory"]
          :let [{:keys [steps goals lanes pattern recorded]} (edn/read-string (slurp (str "docs/design/walk-trial/" w ".edn")))
                goal? (set (map :id goals)) lane? (set (map :id lanes)) token? (set (mapcat #(map first (rest %)) pattern))
                as-set (fn [x] (cond (nil? x) #{} (set? x) x (vector? x) (set x) :else #{x}))]]
    (is (apply distinct? (map :id steps)))
    (doseq [[i s] (map-indexed vector steps)]
      (testing (str w " " (:id s))
        (is (= #{"101" "201" "301" "ai"} (set (keys (:text s)))))
        (is (and (seq (as-set (:lane s))) (every? lane? (as-set (:lane s)))))
        (is (every? token? (as-set (:token s))))
        (is (every? goal? (keys (:pieces s))))
        (is (every? #{:part :done :fake :misfit} (map first (vals (:pieces s)))))
        (is (every? (fn [[side n]] (get-in recorded [:states side (dec n)])) (:at s)) "a recorded state")
        (when (:in s) (is (some #{(:in s)} (:order recorded)) "the recorded run went through it"))
        (when (:parent s) (is (some #{(:parent s)} (map :id (take i steps)))))))
    (let [done (fn [i] (set (keep #(when (= :done (:status %)) (:id %)) (nth (#'model/puzzles goals steps) i))))
          end (dec (count steps))]
      (if (str/ends-with? w "handshake")
        (do (is (= goal? (done end)) "the last message completes the puzzle")
            (is (= #{:bob :hybrid} (done (dec end))) "and nothing before it does")
            (is (apply = (map last (vals (:states recorded))))))
        (is (empty? (done end)) "Mallory completes nothing, and the walk without goals has nothing to complete")))))

(deftest mallory-has-the-right-fingerprint-and-the-wrong-key
  (let [{:keys [steps lanes recorded]} (edn/read-string (slurp "docs/design/walk-trial/hybrid-flightdeck-noise.mallory.edn"))
        i (first (keep-indexed (fn [i s] (when (= :misfit (:id s)) i)) steps))
        [mallory bob] (nth (#'model/held lanes (:states recorded) steps) i)]
    (is (= (:h mallory) (:h bob)) "what the text says about the table is in the table")
    (is (= [4 3] [(:key mallory) (:key bob)]))))

(deftest every-key-has-one-name
  (doseq [w ["dh" "box" "handshake" "mallory"]
          :let [{ks :keys :keys [key-names] :as walk} (edn/read-string (slurp (str "docs/design/walk-trial/hybrid-flightdeck-noise." w ".edn")))
                known (set (map :name ks))
                texts (filter string? (tree-seq coll? seq (select-keys walk [:summary :purpose :goals :steps :key-names])))
                numbered (set (keep :key (mapcat val (get-in walk [:recorded :states]))))]]
    (is (apply distinct? (map :name ks)))
    (is (every? #{:public :private :box :shared} (map :kind ks)))
    (is (= numbered (disj (set (keys key-names)) :session)) "every recorded key has a name")
    (doseq [t texts]
      (testing t
        (is (empty? (remove known (re-seq #"(?<![\w-])(?:(?:both-)?eph-|mlkem-|x25519-)?(?:pub|priv|sec)-key-(?:alice-bob|alice|bob|mallory|box-\d)\b|(?<![\w-])(?:mlkem-|x25519-)?(?:box|secret|cek)-(?:\d+|wrong|\w+-to-\w+)|(?<![\w-])pot-(?:empty|wrong|\d+(?:\+\d+)*)" t))))
        (is (every? #(.exists (io/file (str "docs/design/walk-trial/hybrid-flightdeck-noise." % ".edn")))
                    (map second (re-seq #"\[\[walk:([^|\]]+)" t))) "a link goes to a walk")
        (is (nil? (re-find #"(?i)\bone-time (?:secret|public|private)? ?key|\bkey \d\b|\bsecret \d\b|(?:his|her|own) long-term key\b" t))
            "a key is called by its name")))))

(deftest what-each-side-holds
  (let [states {:a [{:h "1"} {:h "2" :key 1}] :b [{:h "1"}]}
        rows (#'model/held [{:id :a} {:id :b}] states [{:at {:a 1} :has {:a ["x"]}} {} {:at {:a 2 :b 1}}])]
    (is (= ["1" "1" "2"] (map #(:h (first %)) rows)) "a state stays until it changes")
    (is (= [nil nil 1] (map #(:key (first %)) rows)))
    (is (= [["x"] ["x"] ["x"]] (map #(:has (first %)) rows)))
    (is (= [nil nil "1"] (map #(:h (second %)) rows)))))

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
                           :steps '[{:id :a :title "Start" :in fx.walked/a :focus ["(b x)"] :given "sunny weather" :limits ["not for use"] :text {"101" "Go."}}
                                    {:id :b :title "Then" :in fx.walked/b :move :call :parent :a :focus ["(dec x)"] :text {"101" "On."}}
                                    {:id :c :title "Odd" :in fx.walked/a :move :call :parent :b :focus ["(b x)"] :text {"101" "Hm."}}]}))
            (Thread/sleep 1100)
            (is (str/includes? (second (get* (str base "/"))) "walk?name=w"))
            (let [[status body] (get* (str base "/walk?name=w"))
                  times (fn [s] (count (re-seq (re-pattern s) body)))]
              (is (= 200 status))
              (is (str/includes? body "A &lt;walk&gt;"))
              (is (= [1 1] [(times "sunny weather") (times "not for use")]) "shown without a puzzle too")
              (is (= 1 (times "The code graph has this call")))
              (is (= 1 (times "Nothing confirms this step")))
              (is (= 1 (times "has changed since this step")))
              (is (re-find #"class=\"at-focus\">\(<a href=[^>]+>b</a> x\)" body) "links survive inside the lit part"))
            (is (= 404 (first (get* (str base "/walk?name=nope"))))))
          (testing "an exchange: lanes for people, the puzzle, and a step without code"
            (spit (io/file walks "x.edn")
                  (pr-str {:id "x" :project (last (str/split base #"/")) :title "X" :summary "s" :author "test"
                           :keys [{:name "pot-1" :kind :shared :means "one"} {:name "pot-1+2" :kind :shared :means "two"}]
                           :lanes [{:id :a :name "Ann"} {:id :b :name "Ben"}] :pattern [["Ann →" [:e "e"]]]
                           :goals [{:id :g :name "Goal <1>" :means "m"}]
                           :recorded {:order '[fx.walked/a] :states {:a [{:h "abc123" :key 1}] :b [{:h "abc123" :key 1}]}}
                           :steps '[{:id :s :lane [:a :b] :title "Start" :given "known keys" :not-yet "all"
                                     :text {"101" "```keys\npot-1+2  =X=>  pot-1  ; not pot-1 <b>\n```"}}
                                    {:id :t :lane :b :title "Then" :in fx.walked/a :move :message :token :e :focus ["(b x)"] :at {:a 1 :b 1}
                                     :attacks [["Swaps it:" "refused."]] :pieces {:g [:done "yes"]} :text {"101" "On."}}]}))
            (let [[status body] (get* (str base "/walk?name=x"))]
              (is (= 200 status))
              (doseq [s ["Goal &lt;1&gt;" "What must be true beforehand" "Not proven yet" "What if Mallory" "abc123" "Both sides have the same fingerprint" "A recorded run goes through here"]]
                (is (str/includes? body s) s))
              (is (= ["two" "one"] (map second (re-seq #"<span class=\"key shared\" title=\"(\w+)\"" body))) "key names in a block: the longest wins")
              (is (re-find #"class=\"dim\">; not pot-1 &lt;b&gt;<" body) "a comment stays a comment")
              (is (= ["not yet" "in place"] (map second (re-seq #"piece-status[^>]*>([^<]+)<" body))))
              (is (not (str/includes? body "has changed since")))))
          (testing "walks with a reading order come first, in that order"
            (doseq [[id nr] [["y1" 2] ["y2" 1]]]
              (spit (io/file walks (str id ".edn"))
                    (pr-str {:id id :project (last (str/split base #"/")) :title id :summary "s" :author "test" :steps []
                             :start-here {:nr nr :why (str "why <" id ">")}})))
            (spit (io/file walks (str (last (str/split base #"/")) ".intro.md"))
                  "# Why <this>\n\nSee [the _paper_](https://example.org/a_b_c), not [that](javascript:x) or [[fx.walked/a]].\n")
            (let [body (second (get* (str base "/")))]
              (is (str/includes? body "<h2>Why &lt;this&gt;</h2>"))
              (is (re-find #"<a href=\"https://example.org/a_b_c\"[^>]*>the _paper_</a>" body))
              (is (not (str/includes? body "href=\"javascript")))
              (is (re-find #"href=\"[^\"]+\">fx.walked/a</a>" body) "a link into the code still works")
              (is (< (str/index-of body "Why &lt;this") (str/index-of body "Start here")))
              (is (= ["y2" "y1" "w" "x"] (map second (re-seq #"walk\?name=(\w+)" body))))
              (is (str/includes? body "Start here"))
              (is (str/includes? body "why &lt;y1&gt;"))))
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
