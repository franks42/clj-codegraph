(ns clj-codegraph.browse.web
  "The browsing page: a read-only local web server in Babashka (bin/cg-browse).
  Content comes from clj-codegraph.browse.model; this namespace only talks to the
  daemon and turns that data into HTML. Listens on 127.0.0.1 only."
  (:require [clj-codegraph.browse.model :as model]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [hiccup2.core :as h]
            [org.httpkit.server :as http])
  (:import [java.net URLDecoder URLEncoder UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

;;; ---------------------------------------------------------------- the daemon

(defn- connect
  "A busy daemon can refuse a connection for a moment (its accept queue is full), so
  try for about half a second before calling it down."
  [socket]
  (loop [tries 5]
    (let [ch (try (SocketChannel/open (UnixDomainSocketAddress/of ^String socket))
                  (catch java.io.IOException _ nil))]
      (cond ch ch
            (pos? tries) (do (Thread/sleep 100) (recur (dec tries)))
            :else (throw (ex-info (str "no daemon at " socket) {:type :no-daemon}))))))

(defn- call [socket req]
  (with-open [ch (connect socket)]
    (let [w (java.io.PrintWriter. (Channels/newWriter ch "UTF-8"))
          r (java.io.BufferedReader. (Channels/newReader ch "UTF-8"))]
      (.println w (pr-str req))
      (.flush w)
      (let [line (or (.readLine r) (throw (ex-info "the daemon closed the connection" {:type :no-daemon})))
            resp (edn/read-string line)]
        (if (contains? resp :ok)
          (:ok resp)
          (throw (ex-info (str (:error resp)) (assoc (:data resp) :type (:type resp)))))))))

(defn asker
  "The model's `ask` for one repo's live worktree (repo nil: only operations that need none)."
  [socket repo]
  (fn [op args]
    (call socket (cond-> {:op op :args args :client "cg-browse" :req-id (str (random-uuid))}
                   repo (assoc :repo repo)))))

(defn- refresher
  "A fn that brings a repo's worktree snapshot up to date before a page is built, at
  most once a second. With nothing changed the daemon answers in about 0.1 s."
  [socket]
  (let [last-ms (atom {})]
    (fn [repo]
      (locking last-ms
        (when (> (- (System/currentTimeMillis) (get @last-ms repo 0)) 1000)
          ((asker socket repo) :index {:kind :worktree})
          (swap! last-ms assoc repo (System/currentTimeMillis)))))))

(defn- file-lines
  "Lines from..to of a file in repo, or nil if it's gone."
  [repo path from to]
  (let [f (io/file repo path)]
    (when (.isFile f)
      (str/join "\n" (->> (str/split-lines (slurp f)) (drop (dec from)) (take (inc (- to from))))))))

;;; ---------------------------------------------------------------- HTML pieces

(defn- enc [x] (URLEncoder/encode (str x) "UTF-8"))
(def ^:private ^:dynamic *base*
  "Path prefix of the project being shown, /p/<id>. Bound while a page renders."
  "")
(def ^:private ^:dynamic *here*
  "The namespace of the page being rendered: links into it show the short name."
  nil)
(defn- ns-url [n] (str *base* "/ns?name=" (enc n)))
(defn- var-url [f] (str *base* "/var?name=" (enc f)))

(defn- ns-link [n] [:a {:href (ns-url n)} (str n)])
(defn- var-link
  "A var, shown without its namespace when that's the one you're in."
  ([f] [:a.mono {:href (var-url f)} (str f)])
  ([f here] [:a.mono {:href (var-url f)} (if (= (str here) (namespace f)) (name f) (str f))]))

(defn- counted [n word] (str n " " word (when (not= 1 n) "s")))

(def ^:private effect-words
  {:io/fs "files" :io/net "network" :io/console "console" :io/log "logging" :io/process "OS processes"
   :nondet "clock or randomness" :state/read "reads state" :state/write "changes state"
   :state/define "defines vars" :concurrency "threads" :eval "runs code from data"
   :unknown/dispatch "a call chosen at run time" :unknown/external "code outside this project"
   :unknown/java "unlisted Java or JS code" :unknown/param "a function passed in"
   :unknown/declaration "a hand-made declaration that needs another look"})

(defn- effect-text [e] (get effect-words e (str e)))
(defn- unknown? [e] (= "unknown" (namespace e)))

(defn- effect-badges [summary effects]
  (case summary
    :pure [:span.badge.pure "pure"]
    :unknown [:span.badge.unknown {:title (str "Can't tell because of: " (str/join ", " (map effect-text effects)))} "can't tell"]
    :effects (list (for [e (remove unknown? effects)] [:span.badge.effect (effect-text e)])
                   (when (some unknown? effects)
                     [:span.badge.unknown {:title (str "Also, can't tell because of: "
                                                       (str/join ", " (map effect-text (filter unknown? effects))))}
                      "maybe more"]))
    nil))

(def ^:private token-re
  ;; string, comment, character, keyword, any other word
  #"(?s)\"(?:[^\"\\]|\\.)*+\"|;[^\n]*|\\(?:\w+|.)|::?[^\s()\[\]{}\"@;`~^,\\]+|[^\s()\[\]{}\"@;`~^,\\]+")

(defn- token-class [t]
  (case (first t) \" "str" \; "com" \: "kw" \\ "str"
        (when (re-matches #"def.*|ns|let|if|if-let|if-not|when|when-let|when-not|cond|case|fn|do|loop|recur|try|catch|finally|throw" t)
          "form")))

(defn code
  "Highlighted source with its links."
  [source links]
  (let [m (re-matcher token-re source)
        link-at (into {} (map (juxt :start identity)) links)]
    (loop [pos 0 out []]
      (if (.find m)
        (let [s (.start m) e (.end m) t (.group m)
              l (link-at s)
              node (cond (and l (= e (:end l))) [:a {:href (var-url (:fqn l)) :title (str (:fqn l))} t]
                         (token-class t) [:span {:class (token-class t)} t]
                         :else t)]
          (recur e (cond-> out (< pos s) (conj (subs source pos s)) true (conj node))))
        (seq (cond-> out (< pos (count source)) (conj (subs source pos))))))))

(defn- code-block [path row source links]
  (let [n (count (str/split source #"\n" -1))]
    [:figure.code
     [:figcaption (str path ":" row)]
     [:div.scroll
      [:pre.nums {:aria-hidden "true"} (str/join "\n" (range row (+ row n)))]
      [:pre [:code (code source links)]]]]))

(defn- docstring-lines [s]
  (when-not (str/blank? s)
    ;; continuation lines are indented to line up in the file: take that away
    (let [[l & more] (str/split-lines s)
          indent (->> more (remove str/blank?) (map #(count (take-while #{\space} %))) (reduce min 99))
          cut #(subs % (min indent (count (take-while #{\space} %))))]
      (cons l (map cut more)))))

(defn- docstring-html
  "A docstring; a long one starts folded, so that what follows stays in view."
  [s]
  (when-let [lines (docstring-lines s)]
    (if (<= (count lines) 12)
      [:p.doc.mono (str/join "\n" lines)]
      (let [[intro more] (split-with (complement str/blank?) lines)]
        (list [:p.doc.mono (str/join "\n" intro)]
              (when (seq more)
                [:details [:summary "Rest of the description"] [:p.doc.mono (str/trim-newline (str/join "\n" (rest more)))]]))))))

(defn- layout [project title crumbs search-text & body]
  (str "<!DOCTYPE html>"
       (h/html
        [:html {:lang "en"}
         [:head
          [:meta {:charset "utf-8"}]
          [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
          [:title title]
          [:link {:rel "stylesheet" :href "/style.css"}]
          [:script {:src "/browse.js" :defer true}]]
         [:body
          [:header
           [:nav {:aria-label "Breadcrumb"}
            [:a {:href "/"} "Projects"]
            (when project (list [:span.sep "/"] [:a {:href (str *base* "/")} (:id project)]))
            (for [c crumbs] (list [:span.sep "/"] c))]
           (when project
             [:form {:action (str *base* "/search") :role "search"}
              [:input {:type "search" :name "q" :value (or search-text "") :placeholder "Search names and docs ( / )"
                       :aria-label "Search names and docs"}]])]
          [:main body]]])))

;;; ---------------------------------------------------------------- explanations

(def ^:private inline-re
  #"`[^`\n]+`|\*\*[^*\n]+\*\*|\[\[[^\]\n]+\]\]|(?<![\w`])_[^_\n]+_(?![\w`])")

(defn- inline
  "Markdown inline text: `code`, **bold**, _italic_, and [[target]] or [[target|text]]
  links to a var (with a /) or a namespace."
  [s]
  (let [m (re-matcher inline-re s)]
    (loop [pos 0 out []]
      (if (.find m)
        (let [t (.group m) b (.start m)
              node (case (first t)
                     \` [:code (subs t 1 (dec (count t)))]
                     \* [:strong (inline (subs t 2 (- (count t) 2)))]
                     \_ [:em (inline (subs t 1 (dec (count t))))]
                     \[ (let [[target label] (str/split (subs t 2 (- (count t) 2)) #"\|" 2)]
                          [:a.mono {:href (if (str/includes? target "/") (var-url target) (ns-url target))}
                           (or label (let [[n v] (str/split target #"/" 2)] (if (and v (= n (str *here*))) v target)))]))]
          (recur (.end m) (cond-> out (< pos b) (conj (subs s pos b)) true (conj node))))
        (seq (cond-> out (< pos (count s)) (conj (subs s pos))))))))

(defn- table-row [line] (map str/trim (str/split (str/replace line #"^\s*\||\|\s*$" "") #"\|")))

(defn markdown
  "The Markdown explanations are written in: paragraphs, headings, lists, tables
  and fenced code. Everything goes through hiccup, so it is escaped."
  [text]
  (loop [lines (str/split-lines text) out []]
    (if-let [l (first lines)]
      (cond
        (str/blank? l) (recur (rest lines) out)
        (str/starts-with? l "```")
        (let [[body more] (split-with #(not (str/starts-with? % "```")) (rest lines))]
          (recur (rest more) (conj out [:pre.snippet [:code (code (str/join "\n" body) [])]])))
        (re-find #"^#{1,4} " l)
        (recur (rest lines) (conj out [:h4 (inline (str/replace l #"^#+ " ""))]))
        (str/starts-with? l "|")
        (let [[rows more] (split-with #(str/starts-with? % "|") lines)
              [head _ & body] rows]
          (recur more (conj out [:div.wide [:table [:thead [:tr (for [c (table-row head)] [:th (inline c)])]]
                                            [:tbody (for [row body] [:tr (for [c (table-row row)] [:td (inline c)])])]]])))
        (re-find #"^(- |\d+\. )" l)
        (let [ordered? (re-find #"^\d" l)
              [items more] (split-with #(re-find #"^(- |\d+\. |  )" %) lines)
              ;; an indented line continues the item above it
              grouped (reduce (fn [acc x] (if (re-find #"^  " x) (conj (pop acc) (str (peek acc) " " (str/trim x))) (conj acc x))) [] items)]
          (recur more (conj out [(if ordered? :ol :ul) (for [i grouped] [:li (inline (str/replace i #"^(- |\d+\. )" ""))])])))
        :else
        (let [[para more] (split-with #(not (or (str/blank? %) (re-find #"^(```|#{1,4} |\||- |\d+\. )" %))) lines)]
          (recur more (conj out [:p (inline (str/join " " para))]))))
      (seq out))))

(def ^:private level-names {"101" "101 · the idea" "201" "201 · how it works" "301" "301 · in depth" "ai" "for AI agents"})

(defn- date [ms] (str (.toLocalDate (.atZone (java.time.Instant/ofEpochMilli ms) (java.time.ZoneId/systemDefault)))))

(defn- provenance [{:keys [author created-at current? reviews basis]}]
  (list
   (when-not current?
     [:p.stale "Written for an earlier version of this code: it may no longer be right."])
   [:p.prov {:title (or basis "")}
    (str "Written by " author " on " (date created-at) ". ")
    (if (seq reviews)
      (str "Reviewed " (counted (count reviews) "time") ": "
           (str/join ", " (for [[v n] (frequencies (map :review/verdict reviews))] (str n " " (str/replace (name v) "-" " ")))) ".")
      "Not reviewed yet.")]))

(defn- explanation-block
  "One aspect's explanations with a level switch. Without JavaScript every level shows."
  [title by-level]
  (when (seq by-level)
    [:section.explain {:data-levels (str/join " " (filter by-level ["101" "201" "301" "ai"]))}
     [:div.explain-head
      [:h2 title]
      [:div.levels {:role "group" :aria-label "Reading level"}
       (for [l ["101" "201" "301" "ai"] :when (by-level l)]
         [:button {:type "button" :data-level l :aria-pressed "false"} (if (= l "ai") "AI" l)])]]
     (for [l ["101" "201" "301" "ai"] :let [x (by-level l)] :when x]
       [:div.level {:data-level l}
        [:p.level-name (level-names l)]
        (markdown (:text x))
        (provenance x)])]))

(defn- explanations-html
  "here: the namespace of the page, for short link names."
  [{:keys [overview thread]} here]
  (binding [*here* here]
    ;; rendered now, while *here* is bound
    (h/raw (str (h/html (explanation-block "Explanation" overview)
                        (explanation-block "Thread of work" thread))))))

;;; ---------------------------------------------------------------- pages

(defn- projects-html [projects]
  (layout nil "Projects" nil nil
          [:h1 "Projects"]
          (if (seq projects)
            [:ul.plain (for [{:keys [id path]} projects]
                         [:li [:a {:href (str "/p/" (enc id) "/")} id] [:span.what path]])]
            [:p "None indexed yet. In a git repository, run " [:code "cg index"] "."])))

(defn- chip [{:keys [ns doc uses used-by]}]
  [:a.chip {:href (ns-url ns) :title (or doc "") :data-ns (str ns)
            :data-uses (str/join " " uses) :data-used-by (str/join " " used-by)}
   (str ns)])

(defn- project-html [opts {:keys [layers tests totals]}]
  (let [title (:id opts)
        row (fn [{:keys [ns doc vars uses used-by tested-by]}]
              [:tr [:td (ns-link ns)] [:td.what doc]
               [:td.num vars] [:td.num (count uses)] [:td.num (count used-by)] [:td.num (count tested-by)]])]
    (layout opts title nil nil
            [:h1 title]
            [:p.dim (str (counted (:namespaces totals) "namespace") " with " (counted (:vars totals) "definition")
                         ", and " (counted (:tests totals) "test namespace"))]
            [:section
             [:h2 "Map"]
             [:p.dim "Each namespace sits above the ones it uses: start at the top for the big picture, at the bottom for the building blocks. "
              "Point at one to see " [:span.key-uses "what it uses"] " and " [:span.key-used "what uses it"] ". Namespaces loaded only while running (with "
              [:code "requiring-resolve"] ", say) aren't connected here."]
             [:div.map
              (for [{:keys [namespaces]} layers]
                [:div.layer (map chip namespaces)])]]
            [:section
             [:h2 "Namespaces"]
             [:div.wide
              [:table
               [:thead [:tr [:th "Namespace"] [:th "What it says it does"] [:th.num "Definitions"]
                        [:th.num "Uses"] [:th.num "Used by"] [:th.num "Test namespaces"]]]
               [:tbody (map row (sort-by (comp str :ns) (mapcat :namespaces layers)))]]]]
            (when (seq tests)
              [:details [:summary (counted (count tests) "test namespace")]
               [:ul.plain (for [t tests] [:li (ns-link (:ns t))])]]))))

(defn- neighbour-list [nss empty-text]
  (if (seq nss)
    [:ul.plain (for [n nss] [:li (ns-link (:ns n)) (when (:doc n) [:span.what (:doc n)])])]
    [:p.dim empty-text]))

(defn- vars-table [vars]
  [:div.wide
   [:table
    [:thead [:tr [:th "Name"] [:th "Kind"] [:th "Side effects"] [:th "What it says it does"]]]
    [:tbody (for [{:keys [fqn doc defined-by effects summary explained?]} vars]
              [:tr [:td (var-link fqn (namespace fqn)) (when explained? [:span.badge.explained "explained"])] [:td.dim (str defined-by)]
               [:td (effect-badges summary effects)] [:td.what doc]])]]])

(defn- namespace-html [opts {:keys [ns doc paths uses external used-by tested-by vars explanations]}]
  (let [{private true public false} (group-by (comp boolean :private?) vars)]
    (layout opts (str ns) [(str ns)] nil
            [:h1.mono (str ns)]
            [:p.dim (str/join ", " paths)]
            (explanations-html explanations ns)
            (if (seq explanations)
              [:details [:summary "Docstring"] (docstring-html doc)]
              (docstring-html doc))
            [:section.flow
             [:div [:h2 "Used by"]
              (neighbour-list used-by "No other code in this project.")
              (when (seq tested-by)
                [:details [:summary (counted (count tested-by) "test namespace")]
                 [:ul.plain (for [t tested-by] [:li (ns-link (:ns t))])]])]
             [:div [:h2 "Uses"]
              (neighbour-list uses "Nothing else in this project.")
              (when (seq external)
                [:details [:summary (counted (count external) "library namespace")]
                 [:ul.plain (for [e external] [:li.mono (str e)])]])]]
            [:section [:h2 (str "Public (" (count public) ")")]
             (if (seq public) (vars-table public) [:p.dim "Nothing public."])]
            (when (seq private)
              [:section [:h2 (str "Private (" (count private) ")")] (vars-table private)]))))

(defn- why-html [{:keys [effects langs]}]
  (for [{:keys [lang declared? why effects gained in-doubt?]} effects]
    [:div.why
     (when (< 1 langs) [:h3 (if (= :clj lang) "Clojure" "ClojureScript")])
     (cond declared? (let [effects (remove #{:unknown/declaration} effects)]
                       (list [:p "Declared by hand: " (if (seq effects) (str/join ", " (map effect-text effects)) "pure") "."]
                             (when in-doubt?
                               [:p.stale "This needs another look: "
                                (if (seq gained)
                                  (str (str/join "; " (for [[f es] gained] (str f " now also has: " (str/join ", " (map effect-text es))))) ".")
                                  "the function changed after it was declared.")])))
           (empty? effects) [:p "Pure: nothing it calls has a side effect."]
           :else [:dl (for [{:keys [effect chain]} why]
                        (list [:dt [:span {:class (str "badge " (if (unknown? effect) "unknown" "effect"))} (effect-text effect)]]
                              [:dd.mono (interpose [:span.sep " → "]
                                                   (for [{:keys [text fqn]} chain]
                                                     (if fqn [:a {:href (var-url fqn)} text] text)))]))])]))

(defn- callers-html [{:keys [total groups]} fqn]
  (let [{tests true code-groups false} (group-by :test? groups)
        group (fn [{:keys [ns vars]}]
                [:div.group
                 [:h3 (if ns (ns-link ns) "Top-level code")]
                 [:ul.plain
                  (for [{:keys [sites] f :fqn} vars]
                    [:li (cond (= f fqn) [:span.mono "itself"] f (var-link f ns) :else "while loading")
                     [:span.what (if ns
                                   (str (if (= 1 (count sites)) "line " "lines ") (str/join ", " (map :row sites)))
                                   (str/join ", " (map #(str (:path %) ":" (:row %)) sites)))]])]])]
    [:section
     [:h2 (str "Used by (" (counted total "place") ")")]
     (if (seq code-groups) (map group code-groups) [:p.dim "No other code in this project."])
     (when (seq tests)
       [:details [:summary (str "In " (counted (count tests) "test namespace"))] (map group tests)])]))

(defn- var-html [opts {:keys [fqn ns name definitions methods effects summary callers callees tests explanations]}]
  (let [d (first definitions)]
    (layout opts (str fqn) [(ns-link ns) [:span.mono (str name)]] nil
            [:h1.mono (str name)]
            [:p (when (:defined-by d) [:span.badge (str (:defined-by d))]) (when (:private? d) [:span.badge "private"])
             (when summary (list [:span.dim "side effects: "] (if (= :pure summary) [:span.badge.pure "none (pure)"]
                                                                  (effect-badges summary (distinct (mapcat :effects effects))))))]
            (when (seq (:arglists d))
              [:pre.usage (str/join "\n" (for [a (:arglists d)]
                                           (let [inner (str/replace a #"(?s)^\[|\]$" "")]
                                             (str "(" name (when (seq inner) " ") inner ")"))))])
            (explanations-html explanations ns)
            [:section [:h2 "Source"]
             (for [{:keys [path row source links langs]} definitions]
               (list (when (< 1 (count definitions)) [:p.dim (str/join ", " (map clojure.core/name langs))])
                     (code-block path row (str source) links)))]
            (when (seq methods)
              [:section [:h2 (str "Methods (" (count methods) ")")]
               (for [{:keys [path row source links]} methods]
                 [:details [:summary.mono (first (str/split-lines source))] (code-block path row source links)])])
            [:section.flow
             (callers-html callers fqn)
             [:section [:h2 (str "Uses (" (count (:project callees)) ")")]
              (if (seq (:project callees))
                [:ul.plain (for [f (:project callees)] [:li (var-link f ns)])]
                [:p.dim "Nothing else in this project."])
              (when (seq (:external callees))
                [:details [:summary (counted (count (:external callees)) "library function")]
                 [:ul.plain (for [f (:external callees)] [:li.mono (str f)])]])]]
            (when (seq effects)
              [:section [:h2 "Side effects, and where they come from"] (why-html {:effects effects :langs (count effects)})])
            [:section [:h2 (str "Tests that reach it (" (:total tests 0) ")")]
             (if (seq (:items tests))
               (list [:ul.plain (for [t (:items tests)] [:li (var-link t)])]
                     (when (> (:total tests) (count (:items tests))) [:p.dim (str "The nearest " (count (:items tests)) " are shown.")]))
               [:p.dim "None found."])])))

(defn- search-html [opts {:keys [text namespaces vars total]}]
  (layout opts (str "Search: " text) ["Search"] text
          [:h1 (if (str/blank? text) "Search" (str "Results for “" text "”"))]
          (cond (str/blank? text) [:p.dim "Type part of a name, or a word from a docstring."]
                (and (empty? namespaces) (empty? vars)) [:p "Nothing found. Try a shorter part of the name."])
          (when (seq namespaces)
            [:section [:h2 "Namespaces"] (neighbour-list namespaces nil)])
          (when (seq vars)
            [:section [:h2 "Definitions"]
             (when (> total (count vars)) [:p.dim (str "Showing " (count vars) " of " total ".")])
             [:ul.plain (for [{:keys [fqn doc]} vars] [:li (var-link fqn) (when doc [:span.what doc])])]])))

(defn- error-html [opts title & text]
  (layout opts title nil nil [:h1 title] [:p text]))

;;; ---------------------------------------------------------------- HTTP

(def ^:private headers
  {"Content-Type" "text/html; charset=utf-8"
   "Cache-Control" "no-store"
   "Content-Security-Policy" "default-src 'none'; style-src 'self'; script-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"
   "X-Content-Type-Options" "nosniff"
   "Referrer-Policy" "no-referrer"})

(defn- html [status body] {:status status :headers headers :body body})

(defn- param [req k]
  (some (fn [kv] (let [[a b] (str/split kv #"=" 2)] (when (= k a) (URLDecoder/decode (or b "") "UTF-8"))))
        (some-> (:query-string req) (str/split #"&"))))

(defn- local-host?
  "Only our own address may name this server, so a web page elsewhere can't read it
  by pointing its own host name at 127.0.0.1."
  [req]
  (boolean (re-matches #"(127\.0\.0\.1|localhost)(:\d+)?" (str (get-in req [:headers "host"])))))

(defn- asset [file type]
  {:status 200 :headers (assoc headers "Content-Type" type) :body (slurp (io/resource (str "browse/" file)))})

(defn- project-page
  "[render model] for a path below /p/<id>, or nil."
  [ask lines path req]
  (case path
    "/" [project-html #(model/project ask)]
    "/ns" [namespace-html #(model/namespace-page ask (param req "name"))]
    "/var" [var-html #(model/var-page ask lines (param req "name"))]
    "/search" [search-html #(model/search ask (param req "q"))]
    nil))

(defn handler
  "The request handler. opts: :socket of the daemon, :show? which project paths to offer."
  [{:keys [socket show?]}]
  (let [refresh! (refresher socket)
        projects #(model/projects (asker socket nil) show?)
        not-found #(html 404 (error-html nil "Page not found" "Go back to the " [:a {:href "/"} "projects"] "."))]
    (fn [req]
      (let [[_ id path] (re-matches #"/p/([^/]+)(/.*)" (:uri req))
            id (some-> id (URLDecoder/decode "UTF-8"))]
        (try
          (cond
            (not (local-host? req)) {:status 403 :headers {"Content-Type" "text/plain"} :body "Forbidden"}
            (not= :get (:request-method req)) {:status 405 :headers {"Allow" "GET"} :body ""}
            ;; only a listed project is ever opened, never a path from the request
            id (if-let [{repo :path :as project} (first (filter #(= id (:id %)) (projects)))]
                 (binding [*base* (str "/p/" (enc id))]
                   (try
                     (if-let [[render model] (project-page (asker socket repo) (partial file-lines repo) path req)]
                       (do (refresh! repo) (html 200 (render project (model))))
                       (not-found))
                     (catch Exception e
                       (if (#{:not-found :ambiguous} (:type (ex-data e)))
                         (html 404 (error-html project "Not in this project" (ex-message e)
                                               ". It may have been renamed or removed. Try the search."))
                         (throw e)))))
                 (not-found))
            :else
            (case (:uri req)
              "/" (html 200 (projects-html (projects)))
              "/style.css" (asset "style.css" "text/css; charset=utf-8")
              "/browse.js" (asset "browse.js" "text/javascript; charset=utf-8")
              (not-found)))
          (catch Exception e
            (if (= :no-daemon (:type (ex-data e)))
              (html 503 (error-html nil "The codegraph daemon isn't running" "Start it with "
                                    [:code "bin/cg-daemon start"] ", then reload this page."))
              (html 500 (error-html nil "This page couldn't be built" (or (ex-message e) (str (class e))))))))))))

(defn project-url-path
  "Path of a repo's project page, indexing it first so that it's listed."
  [{:keys [socket show?]} repo]
  ((asker socket repo) :index {:kind :worktree})
  (if-let [p (first (filter #(= repo (:path %)) (model/projects (asker socket nil) show?)))]
    (str "/p/" (enc (:id p)) "/")
    "/"))

(defn start!
  "Serve on 127.0.0.1. Port 0 picks a free one. Returns {:port :stop}."
  [{:keys [port] :as opts}]
  (let [server (http/run-server (handler opts) {:ip "127.0.0.1" :port (or port 0) :legacy-return-value? false})]
    {:port (http/server-port server) :stop #(http/server-stop! server)}))
