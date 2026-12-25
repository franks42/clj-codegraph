(ns clj-codegraph.browse.web
  "The browsing page: a read-only local web server in Babashka (bin/cg-browse).
  Content comes from clj-codegraph.browse.model; this namespace only talks to the
  daemon and turns that data into HTML. Listens on 127.0.0.1 only."
  (:require [clj-codegraph.browse.model :as model]
            [clj-codegraph.client :as client]
            [clj-codegraph.labels :as labels]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [hiccup2.core :as h]
            [org.httpkit.server :as http])
  (:import [java.net URLDecoder URLEncoder]))

;;; ---------------------------------------------------------------- the daemon

(def ^:private asker client/asker)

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
(defn- walk-url [id] (str *base* "/walk?name=" (enc id)))

(defn- ns-link [n] [:a {:href (ns-url n)} (str n)])
(defn- var-link
  "A var, shown without its namespace when that's the one you're in."
  ([f] [:a.mono {:href (var-url f)} (str f)])
  ([f here] [:a.mono {:href (var-url f)} (if (= (str here) (namespace f)) (name f) (str f))]))

(defn- counted [n word] (str n " " word (when (not= 1 n) "s")))

(defn- effect-text [e] (labels/label-name e))
(defn- unknown? [e] (= "unknown" (namespace e)))

(defn- label-link
  "A label that explains itself: its definition on hover or focus, and in full on the
  Labels page. here: what it's about in this place."
  ([id class text] (label-link id class text nil))
  ([id class text here]
   [:a.label {:class class :href (str "/labels#" (labels/anchor id))
              :title (str/join "\n" (remove nil? [(labels/explain id) here]))}
    text]))

(defn- by-text [by] (if (= :declared by) "declared by hand" (str "by " by)))

(defn- origin-text
  "One line for a hover: is this effect brought in here, inherited, or both?"
  [{:keys [by from]}]
  (let [some-of (fn [xs] (str (str/join ", " (take 3 xs)) (when (< 3 (count xs)) (str " and " (- (count xs) 3) " more"))))]
    (cond (and by (seq from)) (str "Introduced here, " (by-text by) ". Also inherited from " (some-of from) ".")
          by (str "Introduced here, " (by-text by) ".")
          (seq from) (str "Inherited from " (some-of from) "."))))

(defn- effect-class [origin] (str "badge effect" (when (:by origin) " introduced")))

(def ^:private restart-hint
  (list "Restart it with " [:code "bin/cg-daemon restart"] ", then reload this page."))

(defn- effect-badges
  "origins: {effect {:by :from}}. An effect that comes in here is filled, an inherited one
  only outlined."
  [summary effects origins]
  (let [because #(str "Here because of: " (str/join ", " (map effect-text (filter unknown? effects))))]
    (case summary
      :pure (label-link :pure "badge pure" "pure")
      :unknown (label-link :unknown "badge unknown" (labels/label-name :unknown) (because))
      :effects (list (for [e (remove unknown? effects)] (label-link e (effect-class (get origins e)) (effect-text e) (origin-text (get origins e))))
                     (when (some unknown? effects)
                       (label-link :maybe-more "badge unknown" (labels/label-name :maybe-more) (because))))
      nil)))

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
           [:a.labels-link {:href "/labels"} "What the labels mean"]
           (when project
             [:form {:action (str *base* "/search") :role "search"}
              [:input {:type "search" :name "q" :value (or search-text "") :placeholder "Search names and docs ( / )"
                       :aria-label "Search names and docs"}]])]
          [:main body]]])))

;;; ---------------------------------------------------------------- explanations

(def ^:private ^:dynamic *key-names*
  "The keys a walk has names for: name → {:kind :means}. Inline code with such a name
  is shown as a key, and explains itself."
  {})

(def ^:private inline-re
  #"`[^`\n]+`|\*\*[^*\n]+\*\*|\[\[[^\]\n]+\]\]|\[[^\[\]\n]+\]\(https://[^()\s]+\)|(?<![\w`])_[^_\n]+_(?![\w`])")

(defn- inline
  "Markdown inline text: `code`, **bold**, _italic_, [text](https://...), and [[target]] or
  [[target|text]] links to a var (with a /), a namespace, or with walk:ID a walk of this project."
  [s]
  (let [m (re-matcher inline-re s)]
    (loop [pos 0 out []]
      (if (.find m)
        (let [t (.group m) b (.start m)
              node (case (first t)
                     \` (let [c (subs t 1 (dec (count t)))]
                          (if-let [{:keys [kind means]} (*key-names* c)]
                            [:code.key {:class (name kind) :title means} c]
                            [:code c]))
                     \* [:strong (inline (subs t 2 (- (count t) 2)))]
                     \_ [:em (inline (subs t 1 (dec (count t))))]
                     \[ (if-let [[_ label url] (re-matches #"\[([^\[\]]+)\]\((.+)\)" t)]
                          [:a {:href url :rel "noopener noreferrer"} label]
                          (let [[target label] (str/split (subs t 2 (- (count t) 2)) #"\|" 2)]
                            [:a.mono {:class (when (str/starts-with? target "walk:") "walk-link")
                                      :href (cond (str/starts-with? target "walk:") (walk-url (subs target 5))
                                                  (str/includes? target "/") (var-url target)
                                                  :else (ns-url target))}
                             (or label (let [[n v] (str/split target #"/" 2)] (if (and v (= n (str *here*))) v target)))])))]
          (recur (.end m) (cond-> out (< pos b) (conj (subs s pos b)) true (conj node))))
        (seq (cond-> out (< pos (count s)) (conj (subs s pos))))))))

(defn- key-lines
  "A ```keys block: lines about the keys of a walk. The names are coloured and explained
  as in the text, and what follows a ; is a comment."
  [text]
  (let [names (sort-by (comp - count) (keys *key-names*))
        re (re-pattern (str "(?<![\\w+-])(?:" (str/join "|" (map #(java.util.regex.Pattern/quote %) names)) ")(?![\\w+-])|;[^\n]*"))
        m (re-matcher re text)]
    (loop [pos 0 out []]
      (if (.find m)
        (let [t (.group m) {:keys [kind means]} (*key-names* t)]
          (recur (.end m) (conj out (subs text pos (.start m))
                                (if kind [:span.key {:class (name kind) :title means} t] [:span.dim t]))))
        (seq (conj out (subs text pos)))))))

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
          (recur (rest more) (conj out [:pre.snippet [:code (let [text (str/join "\n" body)]
                                                              (if (and (= l "```keys") (seq *key-names*)) (key-lines text) (code text [])))]])))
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

(defn- level-button [l]
  (let [id (keyword "level" (if (= l "ai") l (str "l" l)))]
    [:button.label {:type "button" :data-level l :aria-pressed "false" :title (labels/explain id)} (labels/label-name id)]))

(defn- explanation-block
  "One aspect's explanations with a level switch. Without JavaScript every level shows."
  [title by-level]
  (when (seq by-level)
    [:section.explain {:data-levels (str/join " " (filter by-level ["101" "201" "301" "ai"]))}
     [:div.explain-head
      [:h2 title]
      [:div.levels {:role "group" :aria-label "Reading level"}
       (for [l ["101" "201" "301" "ai"] :when (by-level l)]
         (level-button l))]]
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

(defn- walk-list
  "The walks of a project. Those with a :start-here come first, in their reading order."
  [walks]
  (let [{ordered true others false} (group-by (comp some? :nr :start-here) walks)
        link (fn [{:keys [id title draft]}]
               (list [:a {:href (walk-url id)} title] (when draft [:span.badge.explained "draft"])))]
    (when (seq walks)
      [:section [:h2 "Walks through the code"]
       (when (seq ordered)
         [:div.start-here
          [:p [:strong "Start here"] [:span.what "Each walk builds on the ones before it."]]
          [:ol (for [{{:keys [why]} :start-here :as walk} (sort-by (comp :nr :start-here) ordered)]
                 [:li (link walk) [:div.dim why]])]])
       (when (seq others)
         [:ul.plain (for [{:keys [summary] :as walk} others]
                      [:li (link walk) [:span.what summary]])])])))

(defn- project-html [opts {:keys [layers tests totals walks intro]}]
  (let [title (:id opts)
        row (fn [{:keys [ns doc vars uses used-by tested-by]}]
              [:tr [:td (ns-link ns)] [:td.what doc]
               [:td.num vars] [:td.num (count uses)] [:td.num (count used-by)] [:td.num (count tested-by)]])]
    (layout opts title nil nil
            [:h1 title]
            [:p.dim (str (counted (:namespaces totals) "namespace") " with " (counted (:vars totals) "definition")
                         ", and " (counted (:tests totals) "test namespace"))]
            (when intro
              (let [[_ title text] (re-matches #"(?s)# ([^\n]+)\n(.*)" intro)]
                [:section.intro [:h2 (or title "Introduction")] (markdown (or text intro))]))
            (walk-list walks)
            [:p [:a {:href (str *base* "/origins")} "Where side effects come in"]
             [:span.what "The definitions that introduce one themselves, and how many others inherit it."]]
            [:p [:a {:href (str *base* "/retries")} "Side effects that may happen again"]
             [:span.what "Functions with side effects given to swap!, which may run them more than once."]]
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
    [:tbody (for [{:keys [fqn doc defined-by effects origins summary explained?]} vars]
              [:tr [:td (var-link fqn (namespace fqn)) (when explained? [:span.badge.explained "explained"])] [:td.dim (str defined-by)]
               [:td (effect-badges summary effects origins)] [:td.what doc]])]]])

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
            (if (every? #(or (empty? (:effects %)) (:origins %)) vars)
              [:p.dim [:span.badge.effect.introduced "filled"] "The side effect comes in here. "
               [:span.badge.effect "outlined"] "It's inherited from something this one calls. "
               [:a {:href (str *base* "/origins")} "All places where side effects come in"]]
              [:p.dim "Where the side effects come in isn't shown: the codegraph daemon is older than this page. " restart-hint])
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
           :else [:dl (for [{:keys [effect chain by from]} why]
                        (list [:dt (label-link effect (if (unknown? effect) "badge unknown" (effect-class {:by by})) (effect-text effect))]
                              (when (or by (seq from)) [:dd.origin (origin-text {:by by :from from})])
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

(defn- repeat-html
  "One call of swap! or the like: what may happen again, and through what."
  [{:keys [op effects]}]
  (list [:code op] " may run its function again, and that function has side effects:"
        [:ul.plain (for [[e chain] effects]
                     [:li (label-link e "badge effect" (effect-text e)) " " [:span.mono (str/join " → " chain)]])]))

(defn- var-html [opts {:keys [fqn ns name definitions methods effects summary callers callees tests explanations origins may-repeat]}]
  (let [d (first definitions)]
    (layout opts (str fqn) [(ns-link ns) [:span.mono (str name)]] nil
            [:h1.mono (str name)]
            [:p (when (:defined-by d) [:span.badge (str (:defined-by d))]) (when (:private? d) [:span.badge "private"])
             (when summary (list [:span.dim "side effects: "] (if (= :pure summary) (label-link :pure "badge pure" "none (pure)")
                                                                  (effect-badges summary (distinct (mapcat :effects effects)) origins))))]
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
            (when (seq may-repeat)
              [:section [:h2 "May run more than once"]
               (for [{:keys [path row] :as r} may-repeat]
                 [:div.why [:p.dim (str path ":" row)] (repeat-html r)])
               [:p [:a {:href (str *base* "/retries")} "Why that matters, and all such places"]]])
            (when (seq effects)
              [:section [:h2 "Side effects, and where they come from"] (why-html {:effects effects :langs (count effects)})])
            [:section [:h2 (str "Tests that reach it (" (:total tests 0) ")")]
             (if (seq (:items tests))
               (list [:ul.plain (for [t (:items tests)] [:li (var-link t)])]
                     (when (> (:total tests) (count (:items tests))) [:p.dim (str "The nearest " (count (:items tests)) " are shown.")]))
               [:p.dim "None found."])])))

(defn- retries-html [opts {:keys [items unclear]}]
  (layout opts "Side effects that may happen again" ["May run more than once"] nil
          [:h1 "Side effects that may happen again"]
          [:p [:code "swap!"] " gives the current value to a function and stores the result. When another thread changed the value in between, it runs the function again. "
           [:code "swap-vals!"] ", " [:code "alter"] " and " [:code "commute"] " do the same. So a side effect in that function can happen more than once."]
          [:p.dim "Look at each one before you change it. Logging twice is usually fine. A value kept from a first attempt that didn't count can be a real mistake. "
           "Now and then this is a false alarm: a function that only makes another function gets the effects of the one it makes."]
          (if (seq items)
            (for [{:keys [fqn path row] :as r} items]
              [:section [:h2 (if fqn (var-link fqn) "While loading")] [:p.dim (str path ":" row)] (repeat-html r)])
            [:p "None found."])
          (when (pos? unclear)
            [:p.dim (str "In " (counted unclear "more place") " the function can't be seen well enough to tell.")])))

(defn- origins-html [opts {:keys [effects]}]
  (layout opts "Where side effects come in" ["Side effects"] nil
          [:h1 "Where side effects come in"]
          [:p "A side effect starts somewhere, and everything that calls that place inherits it. These are the places where one starts, without the tests. To find out where state is changed, look here first."]
          [:p.dim "\"Inherited by\" counts the definitions that have the effect because they call this one, directly or through others. Side effects are often what a program is for, so a long list isn't a bad mark."]
          [:div.wide
           [:table
            [:thead [:tr [:th "Side effect"] [:th.num "Comes in at"] [:th.num "Only inherited by"]]]
            [:tbody (for [{:keys [effect introduce only-inherit]} effects]
                      [:tr [:td (label-link effect "badge effect introduced" (effect-text effect))]
                       [:td.num [:a {:href (str "#" (labels/anchor effect))} introduce]] [:td.num only-inherit]])]]]
          (for [{:keys [effect introduce vars]} effects]
            [:section {:id (labels/anchor effect)}
             [:h2 (str (str/capitalize (effect-text effect)) " (" introduce ")")]
             (let [row (fn [{:keys [fqn by inherited-by]}]
                         [:tr [:td (var-link fqn)] [:td.mono.dim (if (= :declared by) "declared by hand" (str by))] [:td.num inherited-by]])
                   table (fn [vs] [:div.wide [:table [:thead [:tr [:th "Definition"] [:th "What does it"] [:th.num "Inherited by"]]]
                                              [:tbody (map row vs)]]])
                   [top more] (split-at 15 vars)]
               (list (table top) (when (seq more) [:details [:summary (str (count more) " more")] (table more)])))])))

;;; ---------------------------------------------------------------- walks

(def ^:private levels ["101" "201" "301" "ai"])

(defn- marked-code
  "Source in spans: what's happening now, the rest of this walk's path, everything else."
  [{:keys [source links spans]}]
  (for [{:keys [start end kind]} spans
        :let [inside (for [l links :when (<= start (:start l) (:end l) end)]
                       (-> l (update :start - start) (update :end - start)))]]
    [:span {:class (str "at-" (name kind))} (code (subs source start end) inside)]))

(defn- wrap-name
  "A label in lines of at most about n characters, broken after a space, - or /."
  [s n]
  (reduce (fn [lines part]
            (let [l (peek lines)]
              (if (<= (count (str/trimr (str l part))) n) (conj (pop lines) (str l part)) (conj lines part))))
          [""] (re-seq #"[^ /-]*[ /-]?" (str s))))

(defn- walk-map
  "The path as a picture: a lane per namespace or party, time from left to right. A step
  that two parties do has a stop in both lanes."
  [{:keys [lanes steps]}]
  (let [col (if (< (count steps) 15) 94 84) lane 76 top 22
        lane-ids (mapv #(if (map? %) (:id %) %) lanes)
        x (fn [i] (+ 48 (* col i)))
        ys (fn [s] (mapv #(+ top (* lane (.indexOf ^java.util.List lane-ids %))) (:on s)))
        nearest (fn [a b] (first (sort-by (fn [[p q]] (abs (- p q))) (for [p (ys a) q (ys b)] [p q]))))
        width (* col (count steps)) height (* lane (count lanes))
        r 13]
    [:div.walk-map
     [:svg {:viewBox (str "0 0 " width " " height) :role "group" :class (if (< width 1040) "short" "long") :aria-label "The path, step by step"}
      [:defs [:marker {:id "tip" :viewBox "0 0 8 8" :refX 7 :refY 4 :markerWidth 7 :markerHeight 7 :orient "auto"}
              [:path {:d "M0 0 L8 4 L0 8 z"}]]]
      (for [i (range (count lanes))]
        [:rect {:class (str "lane" (when (odd? i) " odd")) :x 0 :y (* i lane) :width width :height lane}])
      (for [[i [a b]] (map-indexed vector (partition 2 1 steps))
            :let [x1 (+ (x i) r) x2 (- (x (inc i)) r 2) mid (/ (+ x1 x2) 2.0) [ya yb] (nearest a b)]]
        [:path {:class (str "hop" (when (= :return (:move b)) " return") (when (= :recorded (:evidence b)) " recorded"))
                :data-to (inc i) :marker-end "url(#tip)"
                :d (str "M" x1 " " ya " C" mid " " ya " " mid " " yb " " x2 " " yb)}])
      (for [[i s] (map-indexed vector steps)
            :let [label (fn [class text]
                          [:text {:class class :x (x i) :y (+ (first (ys s)) r 13)}
                           (for [[j l] (map-indexed vector (wrap-name text (if (= col 94) 15 13)))]
                             [:tspan {:x (x i) :dy (if (zero? j) 0 12)} (str/trim l)])])]]
        [:a {:class "stop" :href (str "#step-" (:number s)) :data-step i :aria-label (str "Step " (:number s) ": " (:title s))}
         (when (next (ys s)) [:path {:class "both" :d (str "M" (x i) " " (first (ys s)) " V" (peek (ys s)))}])
         (for [y (ys s)]
           [:g [:circle {:cx (x i) :cy y :r r}]
            [:text {:class "stop-number" :x (x i) :y (+ y 4)} (:number s)]])
         (label "in-words" (or (:short s) (:title s)))
         (label "in-code" (if (:in s) (name (:in s)) (or (:short s) (:title s))))])
      (for [[i n] (map-indexed vector lanes)]
        [:text {:class "lane-name" :x 8 :y (- (* (inc i) lane) 7)} (if (map? n) (str (:name n) (when (:what n) (str " – " (:what n)))) (str n))])]]))

(def ^:private piece-words
  {:open "not yet" :part "begun" :done "in place" :fake "Mallory's piece" :misfit "doesn't fit"})

(defn- proofs-html
  "What a step takes for granted, what it does to the pieces of the puzzle, if there is
  one, and what stays open."
  [puzzle {:keys [given not-yet limits]}]
  (when (or given not-yet limits (some :change puzzle))
    [:div.proofs
     (when given [:p.gain.given [:strong "What must be true beforehand: "] (inline given)])
     (for [{:keys [name status change]} puzzle :when change]
       [:p {:class (str "gain " (clojure.core/name status))}
        [:strong name] [:span.status " " (piece-words status) ". "] (inline change)])
     (when not-yet [:p.gain.open [:strong "Not proven yet: "] (inline not-yet)])
     (when limits [:div.gain.open [:strong (if (seq puzzle) "What the finished puzzle doesn't give you" "What to keep in mind")]
                   [:ul (for [l limits] [:li (inline l)])]])]))

(defn- puzzle-html
  "The goals as pieces of one puzzle."
  [puzzle]
  (let [w 192 h 74 n (count puzzle) gap 18
        ;; pieces close up when both neighbours are in place
        xs (vec (reductions (fn [x [a b]] (+ x w (if (= :done (:status a) (:status b)) 0 gap))) 0 (partition 2 1 puzzle)))]
    [:div.puzzle
     [:div.pieces
      [:svg {:viewBox (str "-6 -10 " (+ (* n w) (* (dec n) gap) 12) " " (+ h 32)) :role "img"
             :aria-label (str "The puzzle: " (str/join "; " (for [{:keys [name status]} puzzle] (str name " – " (piece-words status)))))}
       (for [[i {:keys [name status change means]}] (map-indexed vector puzzle)
             :let [first? (zero? i) last? (= i (dec n)) cx (/ (+ w (if first? 0 22)) 2)
                   lines (wrap-name name 23) y0 (if (next lines) 22 30)]]
         [:g {:transform (str "translate(" (xs i) " 0)")}
          [:g {:class (str "piece " (clojure.core/name status) (when change " changed"))}
           [:title (str/replace means "`" "")]
           [:path {:d (str "M0 0 H" w (if last? (str " V" h) (str " V27 A12 12 0 1 1 " w " 47 V" h)) " H0"
                           (if first? " Z" " V47 A12 12 0 1 0 0 27 Z"))}]
           [:text {:class "piece-name" :x cx :y y0}
            (for [[j l] (map-indexed vector lines)] [:tspan {:x cx :dy (if (zero? j) 0 16)} (str/trim l)])]
           [:text {:class "piece-status" :x cx :y 61} (piece-words status)]]])]]]))

(defn- pattern-html
  "The protocol in its own notation, with the part this step is about marked."
  [pattern token]
  (let [on? (if (set? token) token #{token})]
    [:p.pattern.not-101 {:aria-label "The protocol's notation"}
     (for [[arrow & parts] pattern]
       [:span.message [:span.dim arrow " "]
        (interpose ", " (for [[id text] parts] (if (on? id) [:mark text] [:span text])))])]))

(defn- parties-html
  "What each side holds after this step. key-names says what the numbered keys of the
  recorded run are called."
  [key-names parties]
  (when (some #(or (:has %) (:h %)) parties)
    (let [same? (fn [k] (and (every? k parties) (apply = (map k parties))))]
      [:div {:class (when-not key-names "not-101")}
       [:h3 "What each side holds now"]
       [:div.wide [:table.holds
                   [:thead [:tr [:th] (for [p parties] [:th (:name p)])]]
                   [:tbody
                    [:tr [:th "Has"] (for [{:keys [has]} parties] [:td (interpose [:br] (map inline has))])]
                    ;; only a recorded run knows these, and only after a step of its own
                    (when (some :h parties)
                      (list
                       [:tr [:th (if key-names "Shared key" "Key")]
                        (for [{:keys [key session]} parties]
                          [:td (cond session (inline (:session key-names "the two session keys"))
                                     key (inline (get key-names key (str "key " key)))
                                     :else [:span.dim "none yet"])])]
                       [:tr.not-101 [:th "Fingerprint of everything said"]
                        (for [{:keys [h]} parties] [:td (when h [:code h])])]))]]]
       (when (some :h parties)
         [:p.dim.not-101 (if (same? :h) "Both sides have the same fingerprint." "The fingerprints differ: the two sides haven't seen the same things.")
          " From a recorded run with throwaway keys."])])))

(def ^:private evidence-words
  {:start "Where the walk starts." :same "Continues in a function that is already open."
   :graph "The code graph has this call."
   :recorded "The code graph can't see where this call lands; a recorded run shows it."
   :ran "No function on the walk makes this call: the program or the other side does. A recorded run goes through here."
   :none "Nothing confirms this step: neither the code graph nor a recorded run."})

(defn- key-list-html
  "Every key of the walk with its meaning, for who can't point at a name."
  [ks]
  [:details.key-list
   [:summary "All the names, and what they mean"]
   [:div.wide
    [:table [:tbody (for [{:keys [means] k :name} ks] [:tr [:td (inline (str "`" k "`"))] [:td means]])]]]])

(defn- walk-step
  [{:keys [pattern key-names]} {:keys [id number title in ns move text branches carrying stack evidence code times helpers
                                       puzzle parties token sees attacks names] :as step}]
  [:article.step {:class (when-not in "no-code") :id (str "step-" number) :data-ns (str ns) :data-id (name id)}
   (when (seq puzzle) (puzzle-html puzzle))
   (proofs-html puzzle step)
   [:div.step-text
    (when pattern (pattern-html pattern token))
    [:p.not-101.stack (interpose [:span.sep "›"] (for [f stack] [:span {:title (str f)} (name f)]))]
    [:h2 (str number ". " title)]
    (when in
      [:p.not-101.dim (if move (label-link move "move" (labels/label-name move)) "Starts in") " " (var-link in)
       (when times (str " (" times " times)"))])
    (when (and in (or (nil? code) (seq (:missing code))))
      [:p.stale "The code here has changed since this step was written."])
    (for [l levels :when (get text l)]
      [:div.level {:data-level l} [:p.level-name (level-names l)] (markdown (get text l))])
    (when (and in (empty? text))
      (if (str/blank? (:doc code)) [:p.dim "No explanation yet, and no docstring."] (docstring-html (:doc code))))
    (when (seq helpers)
      [:p.not-101.dim "Small helpers on the way: " (interpose ", " (for [h helpers] (var-link h ns))) "."])
    (when carrying [:p.carrying [:strong "In hand: "] (inline carrying)])
    (when (seq sees)
      [:div.sees [:h3 "What anyone on the network can see"] [:ul (for [s sees] [:li (inline s)])]])
    (when (seq attacks)
      [:div.attacks [:h3 "What if Mallory swaps a piece here?"]
       [:ul (for [[what then] attacks] [:li [:strong (inline what)] " " (inline then)])]])
    (parties-html key-names parties)
    (when (seq branches)
      [:div.not-101 [:h3 "It can also go another way"]
       [:ul (for [[when-text then-text] branches] [:li [:strong (inline when-text)] " " (inline then-text)])]])
    (when evidence [:p.prov.not-101 (evidence-words evidence)])]
   (when code
     [:figure.code.not-101
      [:figcaption (str (:path code) ":" (:row code))]
      (when (seq names)
        [:div.code-names [:strong "In this code"]
         [:ul (for [[in-code means] names] [:li [:code in-code] " is " (inline means)])]])
      [:div.scroll [:pre.nums {:aria-hidden "true"}
                    (str/join "\n" (range (:row code) (+ (:row code) (count (str/split (:source code) #"\n" -1)))))]
       [:pre [:code (marked-code code)]]]])])

(defn- walk-html [opts {:keys [title purpose steps functions lanes project recorded author draft] :as walk}]
  (let [on? (set lanes) parties? (map? (first lanes))
        {:keys [namespaces vars]} (:totals project)]
    (binding [*key-names* (into {} (map (juxt :name identity)) (:keys walk))]
      (layout opts title ["Walks" title] nil
              [:div.walk.explain {:data-levels (str/join " " levels)}
               [:div.explain-head [:h1 title]
                [:div.levels {:role "group" :aria-label "Reading level"}
                 (for [l levels] (level-button l))]]
               (when draft
                 [:p.stale "A draft made from a recorded run. The steps haven't been chosen or explained by anyone yet; where there is a docstring, you see that."])
               (for [l levels :when (get purpose l)] [:div.level {:data-level l} (markdown (get purpose l))])
               (walk-map walk)
               [:div.walk-nav
                [:button {:type "button" :data-go "-1"} "← Back"] [:button {:type "button" :data-go "1"} "Next →"]
                [:span.dim.walk-count {:aria-live "polite"}] [:span.dim.not-101 "Arrow keys work too."]]
               [:div.steps (map #(walk-step walk %) steps)]
               (when (seq (:keys walk)) (key-list-html (:keys walk)))
               (when-not parties? [:section.not-101
                                   [:h2 "The parts of the project that take part"]
                                   [:p.dim (str functions " of " vars " definitions, in " (count (filter on? (mapcat #(map :ns (:namespaces %)) (:layers project))))
                                                " of " namespaces " namespaces, have a step on this path. Small helpers they call aren't counted.")]
                                   [:div.walk-parts
                                    (for [{:keys [namespaces]} (:layers project)]
                                      [:div.layer (for [{:keys [ns]} namespaces]
                                                    [:a.chip {:href (ns-url ns) :data-part (str ns) :class (if (on? ns) "on" "off")} (str ns)])])]])
               [:p.prov (str (if draft "Made" "Written") " by " author ". Not reviewed yet. "
                             (when recorded (str "Checked against a run recorded on " (:on recorded) " at commit " (:commit recorded) ".")))]]))))

(defn- walks-in
  "The walks written for a project: the .edn files in dir whose :project is id."
  [dir id]
  (when dir
    (->> (.listFiles (io/file dir))
         (filter #(str/ends-with? (.getName ^java.io.File %) ".edn"))
         sort
         (map #(edn/read-string (slurp %)))
         (filterv #(= id (:project %))))))

(defn- intro-in
  "The introduction written for a project: <id>.intro.md in dir, or nil."
  [dir id]
  (when dir
    (some-> (first (filter #(= (str id ".intro.md") (.getName ^java.io.File %)) (.listFiles (io/file dir)))) slurp)))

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

(defn- labels-html []
  (layout nil "Labels" ["Labels"] nil
          [:h1 "What the labels mean"]
          [:p.dim "Point at a label anywhere to see its definition. How the analysis decides which code gets which label is in docs/design/architecture.md, section 7."]
          (for [{:keys [title about] defs :labels} @labels/groups]
            [:section [:h2 title] [:p.dim about]
             [:div.wide
              [:table.labels
               [:thead [:tr [:th "Label"] [:th "In the tools"] [:th "What it means"] [:th "Example"]]]
               [:tbody (for [{:keys [id name means eg] no :not} defs]
                         [:tr {:id (labels/anchor id)}
                          [:td name] [:td.mono.dim (if (= "level" (namespace id)) "" (str id))]
                          [:td means (when no [:span.dim " " no])] [:td.mono eg]])]]]])))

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
  [ask lines walks intro path req]
  (case path
    "/" [project-html #(assoc (model/project ask) :walks (walks) :intro (intro))]
    "/walk" (when-let [w (first (filter #(= (param req "name") (:id %)) (walks)))]
              [walk-html #(model/walk-page ask w)])
    "/ns" [namespace-html #(model/namespace-page ask (param req "name"))]
    "/var" [var-html #(model/var-page ask lines (param req "name"))]
    "/retries" [retries-html #(model/retries-page ask)]
    "/origins" [origins-html #(model/origins-page ask)]
    "/search" [search-html #(model/search ask (param req "q"))]
    nil))

(defn handler
  "The request handler. opts: :socket of the daemon, :show? which project paths to offer,
  :walks the directory with walks."
  [{:keys [socket show? walks]}]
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
                     (if-let [[render model] (project-page (asker socket repo) (partial file-lines repo)
                                                           #(walks-in walks id) #(intro-in walks id) path req)]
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
              "/labels" (html 200 (labels-html))
              "/style.css" (asset "style.css" "text/css; charset=utf-8")
              "/browse.js" (asset "browse.js" "text/javascript; charset=utf-8")
              (not-found)))
          (catch Exception e
            (case (:type (ex-data e))
              :old-daemon (html 503 (error-html nil "The codegraph daemon is older than this page" restart-hint))
              :no-daemon (html 503 (error-html nil "The codegraph daemon isn't running" "Start it with "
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
