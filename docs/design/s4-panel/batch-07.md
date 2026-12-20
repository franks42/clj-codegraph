# Task: classify the side effects of Clojure functions

You are a senior Clojure engineer acting as an expert reviewer. For each function below, say which **side effects calling it can have**, including through everything it calls, directly or indirectly. Your answers will be compared with other experts' answers and with a static analysis tool, so please be precise and follow the rules exactly.

## Effect vocabulary (use exactly these names)

| Effect             | Meaning and typical examples                                                                                                     |
| ------------------ | -------------------------------------------------------------------------------------------------------------------------------- |
| `io/fs`            | file system: `slurp`, `spit`, `clojure.java.io`, `babashka.fs` reads or writes, `java.io.File` operations                         |
| `io/net`           | network: HTTP clients, sockets, nREPL connections                                                                                 |
| `io/process`       | starting or controlling OS processes: `babashka.process`, `clojure.java.shell/sh`, `System/exit`                                  |
| `io/console`       | printing to stdout/stderr: `println`, `prn`, `print`, `printf`, `pprint`, `flush`                                                 |
| `io/log`           | logging libraries: `taoensso.timbre`, `taoensso.trove`, `clojure.tools.logging`, telemetry calls                                  |
| `state/write`      | changing mutable state: `swap!`, `reset!`, `vreset!`, `alter`, `ref-set`, `send`, `alter-var-root`, `set!`, mutating a Java object that outlives the call |
| `state/read`       | reading mutable state, so the result can change over time: `deref`/`@` of an atom, ref, agent or volatile                          |
| `state/define`     | defining or removing vars or namespaces at runtime: `intern`, `def` inside a function, `create-ns`, `remove-ns`                    |
| `nondet`           | results that differ between calls: the clock (`System/currentTimeMillis`, `java.time` "now"), `rand`, `random-uuid`, `shuffle`, environment variables, system properties |
| `concurrency`      | threads and async: `future`, `thread`, `pmap`, `promise`/`deliver`, `core.async` puts and takes, agents                           |
| `eval`             | running code chosen at runtime: `eval`, `load-string`, `load-file`, runtime `require`, `requiring-resolve`, `resolve`              |
| `unknown/java`     | Java interop whose effects you can't determine                                                                                    |
| `unknown/external` | a call into a third-party library function whose behavior you don't know                                                          |
| `unknown/param`    | the function calls a function it received as an argument (or built from one), so its effects depend on the caller                |
| `unknown/dispatch` | a protocol or multimethod call where you can't see which implementation runs                                                     |

## Rules

1. **Transitive.** Include the effects of every function it calls, directly or indirectly. The source of the project's own callees is given under each function, as far as space allowed; callees whose source was left out are listed by name. For library functions, use what you know about them; if you don't know, use `unknown/external`.
2. **May-effects.** Report an effect if any path through the code can have it, not only the common path. A default like "use the clock unless `:now` is given" still counts as `nondet`.
3. **Not effects:** throwing exceptions, allocating data, pure Java methods (`String`, `Math`, immutable collections), reading immutable values, reading a dynamic var's binding, and calling pure functions.
4. **Higher-order.** If the function calls one of its own parameters (or a function derived from one, e.g. via `partial` or `comp`), add `unknown/param`, plus any effects it has itself. Passing a known function like `inc` or `println` to `map` is not `unknown/param`; it has that function's effects.
5. **Value definitions.** For `(def name expr)` whose value is not a function, report the effects of referencing the var, which is none: `expr` ran once when the namespace loaded. Mention any load-time effect in your reason. If the value is a function (`(def f (partial …))`), treat it like a `defn`.
6. **Multiple arities.** Report the union over all arities.
7. **Be honest about uncertainty.** Use the `unknown/*` effects when you genuinely can't tell, and set `confidence` accordingly. Don't add an effect just to be safe, and don't leave one out because it's unlikely.

8. **Use only this message.** Everything you need is in this message. Don't open files, browse the web, search code, run code or use any tools, even if you have them; don't look for the projects or for other people's answers. If the source given isn't enough, say so with an `unknown/*` effect and lower `confidence`.

## Output format

Reply with **only** JSON Lines: one JSON object per function, in the order given, nothing before or after (no prose, no code fences). Each object:

{"fqn": "my.ns/my-fn", "effects": ["io/fs", "state/read"], "confidence": "high", "reason": "slurps the config file; derefs the registry atom"}

- `fqn`: exactly as given in the function's heading.
- `effects`: a list of effect names from the vocabulary; `[]` for a pure function.
- `confidence`: `high`, `medium` or `low`.
- `reason`: one short sentence naming where each effect comes from.

## Functions

---

### 1. rest-api.docs/module-toc-html

Defined in `modules/rest-api/src/rest_api/docs.clj`:

```clojure
(defn- module-toc-html
  "Generate TOC section for a module."
  [module-name tools]
  (str "<div class=\"toc-module\">
    <h3><a href=\"#module-" (escape-html module-name) "\">" (escape-html module-name) "</a> <span class=\"count\">(" (count tools) ")</span></h3>
    <ul class=\"toc-list\">"
       (str/join ""
                 (for [tool tools]
                      (str "<li><a href=\"#" (escape-html (:name tool)) "\">" (escape-html (:name tool)) "</a></li>")))
       "</ul></div>"))
```

Project functions it calls, directly or indirectly (source):

`rest-api.docs/escape-html` in `modules/rest-api/src/rest_api/docs.clj`:

```clojure
(defn- escape-html
  "Escape HTML special characters."
  [s]
  (when s
    (-> (str s)
        (str/replace "&" "&amp;")
        (str/replace "<" "&lt;")
        (str/replace ">" "&gt;")
        (str/replace "\"" "&quot;"))))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->`, `clojure.core/count`, `clojure.core/for`, `clojure.core/str`, `clojure.core/when`, `clojure.string/join`, `clojure.string/replace`

---

### 2. bb-mcp-server.main/parse-args

Defined in `src/bb_mcp_server/main.clj`:

```clojure
(defn parse-args
  "Parse command line arguments into options map.

   Returns {:stdio bool, :http bool, :port int, :help bool, :config string, :nickname string}"
  [args]
  (loop [args args
         opts {:stdio false :http false :port 3000 :help false :config nil :nickname nil}]
        (if (empty? args)
      ;; Default to stdio if nothing specified
          (if (and (not (:stdio opts)) (not (:http opts)))
            (assoc opts :stdio true)
            opts)
          (let [arg (first args)
                rest-args (rest args)]
            (cond
              (= arg "--stdio")
              (recur rest-args (assoc opts :stdio true))

              (= arg "--http")
              (recur rest-args (assoc opts :http true))

              (= arg "--port")
              (let [port-str (first rest-args)
                    port (if port-str (Integer/parseInt port-str) 3000)]
                (recur (rest rest-args) (assoc opts :port port)))

              (or (= arg "-h") (= arg "--help"))
              (recur rest-args (assoc opts :help true))

              (= arg "--config")
              (let [config-path (first rest-args)]
                (if config-path
                  (recur (rest rest-args) (assoc opts :config config-path))
                  (do (println "Error: --config requires a value")
                      (assoc opts :help true))))

              (= arg "--nickname")
              (let [nickname (first rest-args)]
                (if nickname
                  (recur (rest rest-args) (assoc opts :nickname nickname))
                  (do (println "Error: --nickname requires a value")
                      (assoc opts :help true))))

              :else
              (do (println (str "Unknown argument: " arg))
                  (recur rest-args (assoc opts :help true))))))))
```

Library functions it calls, directly or through the project functions above: `clojure.core/=`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/cond`, `clojure.core/do`, `clojure.core/empty?`, `clojure.core/first`, `clojure.core/if`, `clojure.core/let`, `clojure.core/loop`, `clojure.core/not`, `clojure.core/or`, `clojure.core/println`, `clojure.core/recur`, `clojure.core/rest`, `clojure.core/str`

---

### 3. stroopwafel.core/check-arity

Defined in `src/stroopwafel/core.clj`:

```clojure
(defn check-arity
  "Finds predicates used with more than one length in `token` and the
   `:authorizer` — facts, rule heads and bodies, checks and policies.
   A pattern only matches facts of its own length, so a mismatch is
   almost always a typo; in a reject check or deny policy it silently
   never fires.

   Run it on a policy set before storing it (`{:blocks []}` plus the
   authorizer), so a typo is caught before it reaches evaluation.

   Returns `[]` when consistent, otherwise a vector of
   `{:predicate p :arities {length [location …]}}` — see
   `datalog/arity-mismatches`."
  [token & {:keys [authorizer]}]
  (datalog/arity-mismatches
   (mapv #(select-keys % [:facts :rules :checks]) (:blocks token))
   (dissoc authorizer :trusted-external-keys)))
```

Project functions it calls, directly or indirectly (source):

`stroopwafel.datalog/arity-mismatches` in `src/stroopwafel/datalog.clj`:

```clojure
(defn arity-mismatches
  "Predicates used with more than one length across `blocks` and the
   `authorizer` — facts, rule heads, rule bodies, checks and policies. A
   pattern only matches facts of its own length, so a mismatch is almost
   always a typo (a reject check or deny policy that can never fire).

   Returns a vector, sorted by predicate, of
   `{:predicate p :arities {length [location …]}}`, each location listed
   once. A location is a map:
   |||
   |:-|:-|
   | `:block` | the block index, or `:authorizer`
   | `:in`    | `:facts`, `:rule-head`, `:rule-body`, `:check` or `:policy`
   | `:id`    | the rule's or check's `:id` (absent when it has none, and for `:facts`);
   |          | a policy's `:id` when it has one
   | `:index` | a policy without an `:id`: its position in `:policies`

   For example `{:block 0 :in :rule-body :id :can}` or
   `{:block :authorizer :in :policy :index 1}`.

   Only patterns that start with a keyword count: a predicate is a
   keyword. Positional records that start with a value (say, a signer's
   key id) and patterns that start with a variable are skipped, since
   their first element doesn't name a relation. Empty when consistent."
  [blocks authorizer]
  (let [uses
        (for [[block src] (concat (map-indexed vector blocks)
                                  (when authorizer [[:authorizer authorizer]]))
              [in id-of patterns]
              (concat
               [[:facts nil (:facts src)]]
               (mapcat (fn [{:keys [id head body]}]
                         [[:rule-head id [head]] [:rule-body id body]])
                       (:rules src))
               (map (fn [{:keys [id query]}] [:check id query]) (:checks src))
               (map-indexed (fn [i {:keys [id query]}]
                              [:policy (if id [:id id] [:index i]) query])
                            (:policies src)))
              pattern patterns
              :when (and (sequential? pattern) (keyword? (first pattern)))]
          [(first pattern) (count pattern)
           (cond-> {:block block :in in}
             (and id-of (not= in :policy)) (assoc :id id-of)
             (= in :policy) (assoc (first id-of) (second id-of)))])
        add-loc (fn [locs loc] (if (some #{loc} locs) locs (conj (or locs []) loc)))
        by-pred (reduce (fn [m [p n loc]] (update-in m [p n] add-loc loc))
                        {} uses)]
    (->> by-pred
         (filter (fn [[_ arities]] (> (count arities) 1)))
         (sort-by (comp str key))
         (mapv (fn [[p arities]]
                 {:predicate p :arities (into (sorted-map) arities)})))))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->>`, `clojure.core/=`, `clojure.core/>`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/comp`, `clojure.core/concat`, `clojure.core/cond->`, `clojure.core/conj`, `clojure.core/count`, `clojure.core/dissoc`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/for`, `clojure.core/if`, `clojure.core/into`, `clojure.core/key`, `clojure.core/keyword?`, `clojure.core/let`, `clojure.core/map`, `clojure.core/map-indexed`, `clojure.core/mapcat`, `clojure.core/mapv`, `clojure.core/not=`, `clojure.core/or`, `clojure.core/reduce`, `clojure.core/second`, `clojure.core/select-keys`, `clojure.core/sequential?`, `clojure.core/some`, `clojure.core/sort-by`, `clojure.core/sorted-map`, `clojure.core/str`, `clojure.core/update-in`, `clojure.core/vector`, `clojure.core/when`

---

### 4. stroopwafel.datalog/value=

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn value=
  "Value equality that handles byte arrays.

   Clojure's = compares byte arrays by identity, not content.
   This function uses java.util.Arrays/equals for byte arrays
   and falls back to = for everything else."
  [a b]
  (if (and (bytes? a) (bytes? b))
    (java.util.Arrays/equals ^bytes a ^bytes b)
    (= a b)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/=`, `clojure.core/and`, `clojure.core/bytes?`, `clojure.core/if`

---

### 5. stroopwafel.datalog/eval-expr

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-expr
  "Evaluates a single expression form in the given variable environment.

   - Variables (`?`-prefixed symbols) are looked up in `env`; throws if unbound.
   - Sequential forms `(f arg1 arg2 ...)` resolve `f` from `built-in-fns`,
     recursively evaluate args, then apply.
   - All other values (numbers, strings, keywords) are returned as literals.

   Error data never includes `env`: bound values may be identifiers or
   secrets, and ex-data tends to end up in logs."
  [form env]
  (cond
    (variable? form)
    (let [v (get env form ::unbound)]
      (when (= v ::unbound)
        (throw (ex-info (str "Unbound variable in expression: " form)
                        {:variable form})))
      v)

    (sequential? form)
    (let [[op & args] form
          f (get built-in-fns op)]
      (when-not f
        (throw (ex-info (str "Unknown function in expression: " op)
                        {:function op})))
      (apply f (map #(eval-expr % env) args)))

    :else form))
```

Project functions it calls, directly or indirectly (source):

`stroopwafel.datalog/built-in-fns` in `src/stroopwafel/datalog.clj`:

```clojure
(def built-in-fns
  "Whitelisted functions for :when guard expressions.

   Security-critical: only registered functions can be called. No eval,
   no resolve, no namespace lookup, no I/O. String functions use the
   str/ prefix matching clojure.string namespace."
  {;; Comparison
   '<          <
   '>          >
   '<=         <=
   '>=         >=
   '=          =
   'not=       not=
   ;; Arithmetic
   '+          +
   '-          -
   '*          *
   '/          /
   'mod        mod
   'rem        rem
   ;; String
   'str/starts-with?  str/starts-with?
   'str/ends-with?    str/ends-with?
   'str/includes?     str/includes?
   'str/lower-case    str/lower-case
   'str/upper-case    str/upper-case
   'subs              subs
   'str               str
   ;; Logic
   'not        not
   'and        (fn [& args] (every? identity args))
   'or         (fn [& args] (some identity args))
   ;; Collections
   'contains?  contains?
   'empty?     empty?
   'count      count
   ;; Type predicates
   'string?    string?
   'number?    number?
   'keyword?   keyword?
   'int?       int?
   'nil?       nil?
   'some?      some?
   ;; Regex
   're-matches re-matches
   're-find    re-find})
```

`stroopwafel.datalog/variable?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn variable?
  "Returns true if the given value represents a logic variable.

   A variable is defined as a symbol whose name starts with '?'."
  [var]
  (and (symbol? var)
       (str/starts-with? (name var) "?")))
```

Library functions it calls, directly or through the project functions above: `clojure.core/*`, `clojure.core/+`, `clojure.core/-`, `clojure.core//`, `clojure.core/<`, `clojure.core/<=`, `clojure.core/=`, `clojure.core/>`, `clojure.core/>=`, `clojure.core/and`, `clojure.core/apply`, `clojure.core/cond`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/empty?`, `clojure.core/every?`, `clojure.core/ex-info`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/identity`, `clojure.core/int?`, `clojure.core/keyword?`, `clojure.core/let`, `clojure.core/map`, `clojure.core/mod`, `clojure.core/name`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not=`, `clojure.core/number?`, `clojure.core/re-find`, `clojure.core/re-matches`, `clojure.core/rem`, `clojure.core/sequential?`, `clojure.core/some`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/subs`, `clojure.core/symbol?`, `clojure.core/throw`, `clojure.core/when`, `clojure.core/when-not`, `clojure.string/ends-with?`, `clojure.string/includes?`, `clojure.string/lower-case`, `clojure.string/starts-with?`, `clojure.string/upper-case`

---

### 6. stroopwafel.core/evaluate

Defined in `src/stroopwafel/core.clj`:

```clojure
(defn evaluate
  "Evaluates a token (collection of fact blocks) against Datalog policy.

   This is the single entry point for authorization decisions. The token
   must already be cryptographically verified — this function performs
   only logical evaluation.

   Arguments:
     - `token` : map with `:blocks` — a vector of block maps, each containing:
         `:facts`  — vector of fact tuples
         `:rules`  — vector of rule maps (optional)
         `:checks` — vector of check maps (optional)
         `:external-key` — (optional) byte array identifying third-party signer
     - keyword args:
         `:explain?`   (true or :all) — include the decision explain in result
         `:authorizer` (map)     — authorizer context with:
           `:policies` — ordered allow/deny policies (first match wins).
             Only a matching `:allow` allows: with no policies (or no
             authorizer) the result is deny, with a `{:type :no-policies}`
             warning. To allow whatever passes the checks, use
             `{:kind :allow :query []}`
           `:facts`    — additional authorizer facts
           `:checks`   — additional authorizer checks
           `:rules`    — additional authorizer rules
           `:trusted-external-keys` — vector of trusted third-party key bytes
         `:limits`     (map)     — fixpoint limits over `datalog/default-limits`:
           `:max-iterations` (100) and `:max-facts` (1000). Reaching a
           limit before the fixpoint denies (fail closed); unknown keys or
           non-positive values throw. `:max-derivations` (10000) only caps
           explain data
         `:arity-check` — `:error` (default), `:warn` or `:off`: whether
           predicates used with different lengths deny (`:reason
           :arity-mismatch`), only add `:warnings`, or are ignored (see
           `check-arity`)

   Returns:
     ```clojure
     {:valid?  boolean
      :explain decision map (when :explain?)
      :error   {:type :limit-exceeded …} or {:type :arity-mismatch …}
               (only when a limit was reached, or on an arity mismatch)
      :warnings [{:type :arity-mismatch …} (only with :arity-check :warn)
                 {:type :no-policies}]}         (when there are no policies)
     ```

   The decision is binary and closed-world: whenever no policy allows —
   none matches, none exists, a check failed, a limit was reached — it is
   deny, and `:reason` (in the explain) and `:warnings` say why. The
   caller never gets a third outcome to interpret; one that treats a
   missing policy set as an error can check the warnings and throw.

   Throws only on a malformed call (ex-data `:stroopwafel/error`):
   `:unknown-keys` (a misspelled option or authorizer key, which would
   otherwise be silently ignored), and invalid `:limits` or `:arity-check`.

   Block scope isolation:
     - Block 0 checks see: #{0 :authorizer}
     - Block N checks see: #{0 N :authorizer}
     - Authorizer policies see: #{0 :authorizer} (+ trusted third-party indices)"
  [token & {:keys [explain? authorizer limits arity-check]
            :or   {arity-check :error}
            :as   opts}]
  (datalog/check-keys "evaluate options" opts
                      #{:explain? :authorizer :limits :arity-check})
  (datalog/check-keys "authorizer keys" authorizer
                      #{:facts :rules :checks :policies :trusted-external-keys})
  (let [blocks (:blocks token)

        ;; Extract logical content from each block
        core-token
        {:blocks
         (mapv (fn [block]
                 (select-keys block [:facts :rules :checks]))
               blocks)}

        ;; Compute trusted third-party block indices and signer attribution
        trusted-keys (:trusted-external-keys authorizer)

        trusted-info
        (when (seq trusted-keys)
          (keep-indexed
           (fn [idx block]
             (when-let [ext-key (:external-key block)]
               (when (some #(datalog/value= ext-key %) trusted-keys)
                 {:idx idx :external-key ext-key})))
           blocks))

        trusted-block-indices (when (seq trusted-info)
                                (into #{} (map :idx) trusted-info))

        ;; Auto-inject [:block-signed-by <block-idx> <external-key-bytes>]
        ;; for each trusted third-party block — enables Datalog delegation chains
        signer-facts (mapv (fn [{:keys [idx external-key]}]
                             [:block-signed-by idx external-key])
                           trusted-info)

        authorizer-with-signers
        (update (dissoc authorizer :trusted-external-keys)
                :facts into signer-facts)]

    (datalog/eval-token core-token
                        :explain? explain?
                        :authorizer authorizer-with-signers
                        :trusted-block-indices trusted-block-indices
                        :limits limits
                        :arity-check arity-check)))
```

Project functions it calls, directly or indirectly (source):

`stroopwafel.datalog/check-keys` in `src/stroopwafel/datalog.clj`:

```clojure
(defn check-keys
  "Throws `:stroopwafel/error :unknown-keys` when map `m` (named `what` in
   the message) has keys outside `allowed`: a misspelled option or
   authorizer key would otherwise be silently ignored — `:authoriser`
   dropped every deny policy."
  [what m allowed]
  (let [unknown (vec (remove allowed (keys m)))]
    (when (seq unknown)
      (throw (ex-info (str "Unknown " what ": " (pr-str unknown)
                           "; expected some of " (pr-str (sort allowed)))
                      {:stroopwafel/error :unknown-keys
                       :in                what
                       :unknown           unknown
                       :allowed           allowed})))))
```

`stroopwafel.datalog/eval-token` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-token
  "Evaluates an authorization token with per-block scope isolation.

   Each block's facts are tagged with their block index as origin.
   Rules fire with scope filtering — a rule in block N only sees
   authority facts (#{0}), its own block facts (#{N}), and authorizer
   facts (#{:authorizer}).

   Checks are evaluated per-block with appropriate scope:
     - Block 0 checks: scope #{0 :authorizer}
     - Block N checks: scope #{0 N :authorizer}
     - Authorizer checks: scope #{0 :authorizer}

   Accepts an `:authorizer` map with:
     - `:policies` — ordered allow/deny policies. With none (or no
       authorizer) nothing can allow: the result is deny, with `:reason
       :no-policies` and a `{:type :no-policies}` warning
     - `:facts`  — additional authorizer facts
     - `:checks` — additional authorizer checks
     - `:rules`  — additional authorizer rules

   Unknown options or authorizer keys throw (see `check-keys`).

   Accepts optional `:limits` (`:max-iterations`, `:max-facts`,
   `:max-derivations`) over `default-limits`. Reaching `:max-iterations` or
   `:max-facts` before the fixpoint denies; `:max-derivations` only
   truncates explain data.

   `:explain?` is `true` (one derivation per fact, the first found) or
   `:all` (every derivation, circular ones included). Both produce the same
   flat shape: see `eval-check`.

   Returns:
   |||
   |:-|:-|
   | `:valid?`  | boolean authorization decision
   | `:explain` | with :explain?, the decision map (below)

   The decision map is `{:type :decision :result :allow|:deny :reason …
   :checks [...] :policies [...] :facts {...}}`: every check with its
   `:block`, every evaluated policy (up to the deciding one) with its
   `:index`, and one fact table for all of them. `:reason` is
   `:check-failed`, `:policy`, `:no-matching-policy`, `:no-policies`
   or `:limit-exceeded` (then with `:error` instead of checks).
   | `:error`   | when a limit was reached: `{:type :limit-exceeded :limit :max :facts :iterations}`,
   |            | or on a length mismatch (`:arity-check :error`, the default): `{:type :arity-mismatch :mismatches [...]}`
   | `:warnings`| `{:type :arity-mismatch …}` with `:arity-check :warn`, when
   |            | patterns disagree on length; `{:type :no-policies}` when there are no policies

   `:arity-check` (`:error` default, `:warn`, `:off`) checks that every use of a
   predicate — facts, rule heads and bodies, checks, policies — has the same
   length (see `arity-mismatches`). A mismatched pattern never matches, so a
   reject check or deny policy with a typo silently never fires. `:error`
   denies before evaluating; `:warn` only adds `:warnings` and leaves the
   decision alone."
  [token & {:keys [explain? authorizer arity-check]
            :or   {arity-check :error}
            :as   opts}]
  (check-keys "eval-token options" opts
              #{:explain? :authorizer :trusted-block-indices :limits :arity-check})
  (check-keys "authorizer keys" authorizer #{:facts :rules :checks :policies})
  (when-not (#{:warn :error :off} arity-check)
    (throw (ex-info "Invalid :arity-check: must be :warn, :error or :off"
                    {:arity-check arity-check})))
  (let [mismatches  (when-not (= :off arity-check)
                      (arity-mismatches (:blocks token) authorizer))
        no-policies (when (empty? (:policies authorizer))
                      [{:type :no-policies}])
        with-warnings (fn [result warnings]
                        (cond-> result
                          (seq warnings) (assoc :warnings (vec warnings))))]
    (if (and (seq mismatches) (= :error arity-check))
      (let [error {:type :arity-mismatch :mismatches mismatches}]
        (with-warnings
          (cond-> {:valid? false :error error}
            explain? (assoc :explain {:type   :decision
                                      :result :deny
                                      :reason :arity-mismatch
                                      :error  error}))
          no-policies))
      (with-warnings
        (apply eval-token* token (mapcat identity (dissoc opts :arity-check)))
        (concat (map #(assoc % :type :arity-mismatch) mismatches) no-policies)))))
```

`stroopwafel.datalog/value=` in `src/stroopwafel/datalog.clj`:

```clojure
(defn value=
  "Value equality that handles byte arrays.

   Clojure's = compares byte arrays by identity, not content.
   This function uses java.util.Arrays/equals for byte arrays
   and falls back to = for everything else."
  [a b]
  (if (and (bytes? a) (bytes? b))
    (java.util.Arrays/equals ^bytes a ^bytes b)
    (= a b)))
```

`stroopwafel.datalog/arity-mismatches` in `src/stroopwafel/datalog.clj`:

```clojure
(defn arity-mismatches
  "Predicates used with more than one length across `blocks` and the
   `authorizer` — facts, rule heads, rule bodies, checks and policies. A
   pattern only matches facts of its own length, so a mismatch is almost
   always a typo (a reject check or deny policy that can never fire).

   Returns a vector, sorted by predicate, of
   `{:predicate p :arities {length [location …]}}`, each location listed
   once. A location is a map:
   |||
   |:-|:-|
   | `:block` | the block index, or `:authorizer`
   | `:in`    | `:facts`, `:rule-head`, `:rule-body`, `:check` or `:policy`
   | `:id`    | the rule's or check's `:id` (absent when it has none, and for `:facts`);
   |          | a policy's `:id` when it has one
   | `:index` | a policy without an `:id`: its position in `:policies`

   For example `{:block 0 :in :rule-body :id :can}` or
   `{:block :authorizer :in :policy :index 1}`.

   Only patterns that start with a keyword count: a predicate is a
   keyword. Positional records that start with a value (say, a signer's
   key id) and patterns that start with a variable are skipped, since
   their first element doesn't name a relation. Empty when consistent."
  [blocks authorizer]
  (let [uses
        (for [[block src] (concat (map-indexed vector blocks)
                                  (when authorizer [[:authorizer authorizer]]))
              [in id-of patterns]
              (concat
               [[:facts nil (:facts src)]]
               (mapcat (fn [{:keys [id head body]}]
                         [[:rule-head id [head]] [:rule-body id body]])
                       (:rules src))
               (map (fn [{:keys [id query]}] [:check id query]) (:checks src))
               (map-indexed (fn [i {:keys [id query]}]
                              [:policy (if id [:id id] [:index i]) query])
                            (:policies src)))
              pattern patterns
              :when (and (sequential? pattern) (keyword? (first pattern)))]
          [(first pattern) (count pattern)
           (cond-> {:block block :in in}
             (and id-of (not= in :policy)) (assoc :id id-of)
             (= in :policy) (assoc (first id-of) (second id-of)))])
        add-loc (fn [locs loc] (if (some #{loc} locs) locs (conj (or locs []) loc)))
        by-pred (reduce (fn [m [p n loc]] (update-in m [p n] add-loc loc))
                        {} uses)]
    (->> by-pred
         (filter (fn [[_ arities]] (> (count arities) 1)))
         (sort-by (comp str key))
         (mapv (fn [[p arities]]
                 {:predicate p :arities (into (sorted-map) arities)})))))
```

`stroopwafel.datalog/decide` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- decide
  "The authorization decision from check results and evaluated policy
   entries: `{:result :allow|:deny :reason … :decider entry}`.

   The result is binary and closed-world: only a matching `:allow` policy
   allows. When no policy applies — none matches (XACML's NotApplicable),
   or there are none at all — the result is deny, and `:reason` says which.
   The engine never hands the caller a third outcome to interpret.

   Reasons: `:check-failed`, `:policy` (the first matching policy's kind),
   `:no-matching-policy` (deny), `:no-policies` (deny: nothing can allow).
   Callers that treat a missing policy set as an error can check for
   `:no-policies` (also in `eval-token`'s `:warnings`) and throw."
  [check-results policies evaluated]
  (let [decider (some #(when (= :matched (:result %)) %) evaluated)]
    (cond
      (some #(= :fail (:result %)) check-results) {:result :deny :reason :check-failed}
      (empty? policies)                           {:result :deny :reason :no-policies}
      decider                                     {:result  (:kind decider)
                                                   :reason  :policy
                                                   :decider decider}
      :else                                       {:result :deny :reason :no-matching-policy})))
```

`stroopwafel.datalog/eval-checks` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-checks
  "Evaluates all checks on the fact store with optional scope filtering.
   When explain? is true, all matches are realized for audit visibility."
  ([checks store]
   (map (fn [c] (eval-check c store nil false)) checks))
  ([checks store scope]
   (map (fn [c] (eval-check c store scope false)) checks))
  ([checks store scope explain?]
   (eval-checks checks store scope explain? nil))
  ([checks store scope explain? ctx]
   (map (fn [c] (eval-check c store scope explain? ctx)) checks)))
```

`stroopwafel.datalog/explain-facts` in `src/stroopwafel/datalog.clj`:

```clojure
(defn explain-facts
  "The explain fact table for `roots`: every fact reachable from them
   through derivation proofs, each once, as
   `{fact {:origins #{o …} :stated? true
           :derivations [{:rule :block :origin :env :proof}]}}`.
   `:origins` are the minimal origin sets the fact was found with.
   `:stated?` is present when a block or the authorizer stated the fact;
   `:derivations` when a rule derived it. Proofs may refer back to facts
   already in the table — that is how circular derivations appear."
  [roots fact-store derivations stated]
  (loop [todo  (vec roots)
         table {}]
    (if-let [fact (peek todo)]
      (if (contains? table fact)
        (recur (pop todo) table)
        (let [ds    (get derivations fact)
              entry (cond-> {:origins (get fact-store fact)}
                      (contains? stated fact) (assoc :stated? true)
                      (seq ds)                (assoc :derivations ds))]
          (recur (into (pop todo) (mapcat :proof) ds)
                 (assoc table fact entry))))
      table)))
```

`stroopwafel.datalog/insert-facts` in `src/stroopwafel/datalog.clj`:

```clojure
(defn insert-facts
  "Inserts multiple facts into the store, all with the same origin set."
  [store facts origin]
  (reduce (fn [s f] (insert-fact s f origin)) store facts))
```

`stroopwafel.datalog/make-fact-store` in `src/stroopwafel/datalog.clj`:

```clojure
(defn make-fact-store
  "Creates an empty fact store.

   A fact store maps each fact to the set of origin sets it was found with:
     `{fact -> #{origin-set ...}}`

   Origin model:
     - Authority facts: `#{0}`
     - Block N facts: `#{n}`
     - Authorizer facts: `#{:authorizer}`
     - Derived facts: union of input origins + rule block index

   A fact can hold several origin sets, because it can be stated or derived
   in more than one way, and each way is visible to different scopes. A
   scope sees the fact if _any_ of its origin sets is visible. Keeping only
   one (the first found, or a union) would let an appended block hide a fact
   from the authorizer — and a hidden fact behind a reject check or deny
   policy fails open."
  []
  {})
```

`stroopwafel.datalog/run-policies` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- run-policies
  "Evaluates policies in order up to and including the first match.
   Returns the evaluated entries, each with its `:index`."
  [policies fact-store scope explain? ctx]
  (loop [i 0, ps (seq policies), acc []]
    (if-let [p (first ps)]
      (let [r   (eval-policy p fact-store scope explain? ctx)
            acc (conj acc (assoc (:explain r) :index i))]
        (if (:matched? r)
          acc
          (recur (inc i) (next ps) acc)))
      acc)))
```

More project functions it calls (source left out for space): `stroopwafel.datalog/eval-token*`, `stroopwafel.datalog/fixpoint`, `stroopwafel.datalog/trusted-origins`, `stroopwafel.datalog/derive-round`, `stroopwafel.datalog/eval-check`, `stroopwafel.datalog/eval-policy`, `stroopwafel.datalog/insert-fact`, `stroopwafel.datalog/limit-exceeded`, `stroopwafel.datalog/origin-count`, `stroopwafel.datalog/validate-limits`, `stroopwafel.datalog/adds-origin?`, `stroopwafel.datalog/block-states`, `stroopwafel.datalog/default-limits`, `stroopwafel.datalog/fire-states`, `stroopwafel.datalog/match-evidence`, `stroopwafel.datalog/query-matches`, `stroopwafel.datalog/record-derivation`, `stroopwafel.datalog/delta-states`, `stroopwafel.datalog/eval-body`, `stroopwafel.datalog/eval-let`, `stroopwafel.datalog/eval-when`, `stroopwafel.datalog/fact-source`, `stroopwafel.datalog/facts-for-scope`, `stroopwafel.datalog/instantiate`, `stroopwafel.datalog/join`, `stroopwafel.datalog/scope-visible-facts`, `stroopwafel.datalog/visible?`

Library functions it calls, directly or through the project functions above: `clojure.core/+`, `clojure.core/->`, `clojure.core/->>`, `clojure.core/=`, `clojure.core/>`, `clojure.core/>=`, `clojure.core/and`, `clojure.core/apply`, `clojure.core/assoc`, `clojure.core/assoc-in`, `clojure.core/bytes?`, `clojure.core/comp`, `clojure.core/concat`, `clojure.core/cond`, `clojure.core/cond->`, `clojure.core/cond->>`, `clojure.core/conj`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/dissoc`, `clojure.core/distinct`, `clojure.core/doall`, `clojure.core/empty?`, `clojure.core/ex-data`, `clojure.core/ex-info`, `clojure.core/filter`, `clojure.core/filterv`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/for`, `clojure.core/get`, `clojure.core/get-in`, `clojure.core/identical?`, `clojure.core/identity`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/inc`, `clojure.core/into`, `clojure.core/keep`, `clojure.core/keep-indexed`, `clojure.core/key`, `clojure.core/keys`, `clojure.core/keyword?`, `clojure.core/let`, `clojure.core/loop`, `clojure.core/map`, `clojure.core/map-indexed`, `clojure.core/mapcat`, `clojure.core/mapv`, `clojure.core/merge`, `clojure.core/next`, `clojure.core/nil?`, `clojure.core/not-any?`, `clojure.core/not=`, `clojure.core/nth`, `clojure.core/number?`, `clojure.core/or`, `clojure.core/peek`, `clojure.core/pop`, `clojure.core/pos-int?`, `clojure.core/pos?`, `clojure.core/pr-str`, `clojure.core/range`, `clojure.core/recur`, `clojure.core/reduce`, `clojure.core/reduce-kv`, `clojure.core/remove`, `clojure.core/repeat`, `clojure.core/second`, `clojure.core/select-keys`, `clojure.core/seq`, `clojure.core/sequential?`, `clojure.core/set`, `clojure.core/some`, `clojure.core/sort`, `clojure.core/sort-by`, `clojure.core/sorted-map`, `clojure.core/str`, `clojure.core/subvec`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/update`, `clojure.core/update-in`, `clojure.core/vec`, `clojure.core/vector`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`, `clojure.set/subset?`

---

### 7. build/clean

Defined in `build.clj`:

```clojure
(defn clean [_]
  (println "Cleaning target directory...")
  (b/delete {:path "target"})
  (println "Done."))
```

Library functions it calls, directly or through the project functions above: `clojure.core/println`, `clojure.tools.build.api/delete`

---

### 8. stroopwafel.datalog/arity-mismatches

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn arity-mismatches
  "Predicates used with more than one length across `blocks` and the
   `authorizer` — facts, rule heads, rule bodies, checks and policies. A
   pattern only matches facts of its own length, so a mismatch is almost
   always a typo (a reject check or deny policy that can never fire).

   Returns a vector, sorted by predicate, of
   `{:predicate p :arities {length [location …]}}`, each location listed
   once. A location is a map:
   |||
   |:-|:-|
   | `:block` | the block index, or `:authorizer`
   | `:in`    | `:facts`, `:rule-head`, `:rule-body`, `:check` or `:policy`
   | `:id`    | the rule's or check's `:id` (absent when it has none, and for `:facts`);
   |          | a policy's `:id` when it has one
   | `:index` | a policy without an `:id`: its position in `:policies`

   For example `{:block 0 :in :rule-body :id :can}` or
   `{:block :authorizer :in :policy :index 1}`.

   Only patterns that start with a keyword count: a predicate is a
   keyword. Positional records that start with a value (say, a signer's
   key id) and patterns that start with a variable are skipped, since
   their first element doesn't name a relation. Empty when consistent."
  [blocks authorizer]
  (let [uses
        (for [[block src] (concat (map-indexed vector blocks)
                                  (when authorizer [[:authorizer authorizer]]))
              [in id-of patterns]
              (concat
               [[:facts nil (:facts src)]]
               (mapcat (fn [{:keys [id head body]}]
                         [[:rule-head id [head]] [:rule-body id body]])
                       (:rules src))
               (map (fn [{:keys [id query]}] [:check id query]) (:checks src))
               (map-indexed (fn [i {:keys [id query]}]
                              [:policy (if id [:id id] [:index i]) query])
                            (:policies src)))
              pattern patterns
              :when (and (sequential? pattern) (keyword? (first pattern)))]
          [(first pattern) (count pattern)
           (cond-> {:block block :in in}
             (and id-of (not= in :policy)) (assoc :id id-of)
             (= in :policy) (assoc (first id-of) (second id-of)))])
        add-loc (fn [locs loc] (if (some #{loc} locs) locs (conj (or locs []) loc)))
        by-pred (reduce (fn [m [p n loc]] (update-in m [p n] add-loc loc))
                        {} uses)]
    (->> by-pred
         (filter (fn [[_ arities]] (> (count arities) 1)))
         (sort-by (comp str key))
         (mapv (fn [[p arities]]
                 {:predicate p :arities (into (sorted-map) arities)})))))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->>`, `clojure.core/=`, `clojure.core/>`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/comp`, `clojure.core/concat`, `clojure.core/cond->`, `clojure.core/conj`, `clojure.core/count`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/for`, `clojure.core/if`, `clojure.core/into`, `clojure.core/key`, `clojure.core/keyword?`, `clojure.core/let`, `clojure.core/map`, `clojure.core/map-indexed`, `clojure.core/mapcat`, `clojure.core/mapv`, `clojure.core/not=`, `clojure.core/or`, `clojure.core/reduce`, `clojure.core/second`, `clojure.core/sequential?`, `clojure.core/some`, `clojure.core/sort-by`, `clojure.core/sorted-map`, `clojure.core/str`, `clojure.core/update-in`, `clojure.core/vector`, `clojure.core/when`

---

### 9. stroopwafel.datalog/block-states

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn- block-states
  "Body matches for each of `rules` in one block's turn, as `[rule states]`.

   `pos` is where the insertion `log` stood at this block's previous turn
   (nil on its first turn). The first turn matches every rule against every
   visible pair. Later turns are semi-naive: only matches that use a pair
   inserted since `pos` and still kept (`delta`) — any other match was
   already found in an earlier turn. With no delta the block derives nothing
   new and is skipped."
  [rules store log pos trusted]
  (let [visible (facts-for-scope store trusted)]
    (if (nil? pos)
      (let [full (fact-source visible)]
        (map (fn [rule] [rule (join (:body rule) (repeat full))]) rules))
      (let [delta (filterv (fn [[origin fact]]
                             (and (visible? origin trusted)
                                  (contains? (get store fact) origin)))
                           (subvec log pos))]
        (when (seq delta)
          (let [in-delta (set delta)
                old      (fact-source (into [] (remove in-delta) visible))
                new      (fact-source delta)
                full     (fact-source visible)]
            (map (fn [rule] [rule (delta-states rule old new full)]) rules)))))))
```

Project functions it calls, directly or indirectly (source):

`stroopwafel.datalog/delta-states` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- delta-states
  "Semi-naive body matches of `rule`: those using at least one pair from
   `delta`, each found once. Pass i matches pattern i against `delta`,
   earlier patterns against `old` (pairs not in delta) and later ones against
   `full`. A rule with an empty body has no delta matches; it fired in its
   block's first, full pass."
  [{:keys [body]} old delta full]
  (let [n (count body)]
    (mapcat (fn [i]
              (join body (concat (repeat i old) [delta] (repeat (- n i 1) full))))
            (range n))))
```

`stroopwafel.datalog/fact-source` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- fact-source
  "Wraps `[origin fact]` pairs for `join`, with a lazily built index by
   predicate and length."
  [pairs]
  {:pairs pairs
   :index (delay (group-by (fn [[_ fact]] [(first fact) (count fact)]) pairs))})
```

`stroopwafel.datalog/facts-for-scope` in `src/stroopwafel/datalog.clj`:

```clojure
(defn facts-for-scope
  "Returns a vector of `[origin fact]` pairs visible in the given scope:
   one pair per origin set of a fact that is a subset of `trusted`. A fact
   visible through two incomparable origin sets appears twice, since a
   derivation from it carries whichever origin it used."
  [store trusted]
  (into []
        (mapcat (fn [[fact origins]]
                  (keep (fn [origin]
                          (when (visible? origin trusted)
                            [origin fact]))
                        origins)))
        store))
```

`stroopwafel.datalog/join` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- join
  "Matches `body` pattern by pattern, pattern i against the pairs of the i-th
   of `sources` (see `fact-source`). Returns a lazy sequence of `{:env :proof
   :origin}` states, as `eval-body` describes."
  [body sources]
  (reduce
   (fn [states [pattern src]]
     (for [state states
           [fact-origin fact] (candidates src pattern)
           :let  [result (unify pattern fact fact-origin (:env state))]
           :when result]
       {:env    (:env result)
        :proof  (into (:proof state) (:proof result))
        :origin (set/union (:origin state) (:origin result))}))
   [{:env {} :proof [] :origin #{}}]
   (map vector body sources)))
```

`stroopwafel.datalog/visible?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn visible?
  "Returns true if a fact with the given origin set is visible
   to a block with the given trusted origin set.

   A fact is visible when its origin is a subset of trusted origins."
  [fact-origin trusted]
  (set/subset? fact-origin trusted))
```

`stroopwafel.datalog/candidates` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- candidates
  "The pairs of `src` that `pattern` can unify with: those with the same
   predicate and length, when the predicate is a constant that compares by
   `=`. A variable or byte-array predicate scans every pair."
  [src pattern]
  (let [pred (first pattern)]
    (if (or (variable? pred) (bytes? pred))
      (:pairs src)
      (get @(:index src) [pred (count pattern)]))))
```

`stroopwafel.datalog/unify` in `src/stroopwafel/datalog.clj`:

```clojure
(defn unify
  "Attempts to unify a pattern with a concrete fact, producing
   variable bindings, proof metadata, and origin tracking.

   Accepts an optional `fact-origin` (default `#{0}`) which
   records where the matched fact came from.

   On success, returns a map with:
    |||
    |:-|:-|
    | `:env`    | variable bindings
    | `:proof`  | evidence showing which fact enabled the match
    | `:origin` | accumulated origin set

   On failure, returns `nil`."
  ([pattern fact]
   (unify pattern fact #{0}))
  ([pattern fact fact-origin]
   (unify pattern fact fact-origin {}))
  ([pattern fact fact-origin env]
   (when-let [result (unify* {:env env :proof []} pattern fact)]
     (-> result
         (update :proof conj
                 {:type   :fact
                  :fact   fact
                  :origin fact-origin})
         (assoc :origin fact-origin)))))
```

`stroopwafel.datalog/unify*` in `src/stroopwafel/datalog.clj`:

```clojure
(defn unify*
  "Pure structural pattern matching — no origin or proof tracking.

   Attempts to unify a pattern with a concrete fact given an
   accumulator state `{:env ... :proof ...}`.

   Pattern and fact must have the same arity; a mismatch never unifies.
   (Zipping alone would truncate to the shorter one and fail open.)

   Returns updated state on success, nil on failure."
  [state pattern fact]
  (when (= (count pattern) (count fact))
    (reduce (fn [state [pt ft]]
              (if-not state
                (reduced nil)
                (let [{:keys [env proof]} state]
                  (cond
                    (variable? pt)
                    (when-let [new-env (bind env pt ft)]
                      {:env   new-env
                       :proof proof})

                    (value= pt ft)
                    state

                    :else nil))))
            state
            (map vector pattern fact))))
```

`stroopwafel.datalog/variable?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn variable?
  "Returns true if the given value represents a logic variable.

   A variable is defined as a symbol whose name starts with '?'."
  [var]
  (and (symbol? var)
       (str/starts-with? (name var) "?")))
```

`stroopwafel.datalog/bind` in `src/stroopwafel/datalog.clj`:

```clojure
(defn bind
  "Attempts to bind a logic variable to a concrete value.

   If the variable is unbound, associates it with the given value.
   If the variable is already bound, ensures the existing binding
   matches the value (using value= for byte-array-aware comparison).

   Returns the updated environment map if successful,
   or nil if the binding would cause a conflict."
  [env var value]
  (if-let [existing (get env var)]
    (when (value= existing value) env)
    (assoc env var value)))
```

`stroopwafel.datalog/value=` in `src/stroopwafel/datalog.clj`:

```clojure
(defn value=
  "Value equality that handles byte arrays.

   Clojure's = compares byte arrays by identity, not content.
   This function uses java.util.Arrays/equals for byte arrays
   and falls back to = for everything else."
  [a b]
  (if (and (bytes? a) (bytes? b))
    (java.util.Arrays/equals ^bytes a ^bytes b)
    (= a b)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/-`, `clojure.core/->`, `clojure.core/=`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/bytes?`, `clojure.core/concat`, `clojure.core/cond`, `clojure.core/conj`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/delay`, `clojure.core/deref`, `clojure.core/filterv`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/for`, `clojure.core/get`, `clojure.core/group-by`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/if-not`, `clojure.core/into`, `clojure.core/keep`, `clojure.core/let`, `clojure.core/map`, `clojure.core/mapcat`, `clojure.core/name`, `clojure.core/nil?`, `clojure.core/or`, `clojure.core/range`, `clojure.core/reduce`, `clojure.core/reduced`, `clojure.core/remove`, `clojure.core/repeat`, `clojure.core/seq`, `clojure.core/set`, `clojure.core/subvec`, `clojure.core/symbol?`, `clojure.core/update`, `clojure.core/vector`, `clojure.core/when`, `clojure.core/when-let`, `clojure.set/subset?`, `clojure.set/union`, `clojure.string/starts-with?`

---

### 10. stroopwafel.datalog/visible?

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn visible?
  "Returns true if a fact with the given origin set is visible
   to a block with the given trusted origin set.

   A fact is visible when its origin is a subset of trusted origins."
  [fact-origin trusted]
  (set/subset? fact-origin trusted))
```

Library functions it calls, directly or through the project functions above: `clojure.set/subset?`

---

### 11. stroopwafel.datalog/variable?

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn variable?
  "Returns true if the given value represents a logic variable.

   A variable is defined as a symbol whose name starts with '?'."
  [var]
  (and (symbol? var)
       (str/starts-with? (name var) "?")))
```

Library functions it calls, directly or through the project functions above: `clojure.core/and`, `clojure.core/name`, `clojure.core/symbol?`, `clojure.string/starts-with?`

---

### 12. build/install

Defined in `build.clj`:

```clojure
(defn install [_]
  (jar nil)
  (println (format "Installing %s to local Maven repository..." lib))
  (b/install {:basis     @basis
              :lib       lib
              :version   version
              :jar-file  jar-file
              :class-dir class-dir})
  (println (format "Installed %s/%s to ~/.m2/repository" lib version))
  (println)
  (println "To use in deps.edn:")
  (println (format "  %s {:mvn/version \"%s\"}" lib version)))
```

Project functions it calls, directly or indirectly (source):

`build/basis` in `build.clj`:

```clojure
(def basis
  (delay (b/create-basis {:project "deps.edn"
                          :root    nil
                          :extra   {:mvn/repos {"central" {:url "https://repo1.maven.org/maven2/"}
                                                "clojars" {:url "https://repo.clojars.org/"}}}})))
```

`build/class-dir` in `build.clj`:

```clojure
(def class-dir "target/classes")
```

`build/jar` in `build.clj`:

```clojure
(defn jar [_]
  (clean nil)
  (println (format "Building %s version %s..." lib version))
  (println (format "JAR file: %s" jar-file))

  (b/copy-dir {:src-dirs   ["src"]
               :target-dir class-dir})

  (b/write-pom
   {:class-dir class-dir
    :lib       lib
    :version   version
    :basis     @basis
    :src-dirs  ["src"]
    :pom-data  [[:description "Ed25519/X25519/secp256k1 crypto primitives, authenticated encryption, capability chains, and SSH key import for Clojure"]
                [:url "https://github.com/franks42/signet"]
                [:licenses
                 [:license
                  [:name "EPL-2.0"]
                  [:url "https://www.eclipse.org/legal/epl-2.0/"]]]
                [:scm
                 [:url "https://github.com/franks42/signet"]
                 [:connection "scm:git:https://github.com/franks42/signet.git"]
                 [:developerConnection "scm:git:ssh://git@github.com/franks42/signet.git"]
                 [:tag (str "v" version)]]]})

  (b/jar {:class-dir class-dir :jar-file jar-file})
  (println (format "Created: %s" jar-file)))
```

`build/jar-file` in `build.clj`:

```clojure
(def jar-file (format "target/%s-%s.jar" (name lib) version))
```

`build/lib` in `build.clj`:

```clojure
(def lib 'com.github.franks42/signet)
```

`build/version` in `build.clj`:

```clojure
(def version "0.11.0-SNAPSHOT")
```

`build/clean` in `build.clj`:

```clojure
(defn clean [_]
  (println "Cleaning target directory...")
  (b/delete {:path "target"})
  (println "Done."))
```

Library functions it calls, directly or through the project functions above: `clojure.core/delay`, `clojure.core/deref`, `clojure.core/format`, `clojure.core/name`, `clojure.core/println`, `clojure.core/str`, `clojure.tools.build.api/copy-dir`, `clojure.tools.build.api/create-basis`, `clojure.tools.build.api/delete`, `clojure.tools.build.api/install`, `clojure.tools.build.api/jar`, `clojure.tools.build.api/write-pom`

---

### 13. stroopwafel.datalog/derive-round

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn- derive-round
  "One round of the fixpoint: each block's turn in order, then the
   authorizer's, threading the store so later blocks see earlier blocks'
   facts from this round. A turn sees the store as it was when the turn
   began. A derivation is inserted only when it adds an origin set (see
   `insert-fact`), so the same fact can be found again with an origin that
   makes it visible to more scopes.

   Evaluation is semi-naive (see `block-states`): `log` records every
   inserted `[origin fact]` pair and `pos` where it stood at each block's
   last turn (keyed by the block's position in `indexed-rules`). Each round
   derives exactly what re-firing every rule over every visible fact would.

   `ex` is explain state (nil when explain is off). In `:first` mode it
   records each derivation that added an origin set. In `:all` mode it
   records every distinct derivation, including of facts already in the
   store; each match of a rule body is found in some turn, so over all
   rounds that is every derivation."
  [indexed-rules state authorizer-scope]
  (reduce
   (fn [acc [k [block-idx rules]]]
     (let [trusted (if (and (= block-idx :authorizer) authorizer-scope)
                     authorizer-scope
                     (trusted-origins block-idx))
           log     (:log acc)
           matches (block-states rules (:store acc) log (get-in acc [:pos k]) trusted)]
       (reduce
        (fn [acc [rule states]]
          (reduce
           (fn [acc {:keys [fact origin env proof] rule-id :rule}]
             (let [new? (adds-origin? (:store acc) fact origin)
                   ex   (:ex acc)]
               (cond-> acc
                 new?
                 (-> (update :store insert-fact fact origin)
                     (update :log conj [origin fact]))

                 (and ex (or new? (= :all (:mode ex))))
                 (update :ex record-derivation fact
                         {:rule   rule-id
                          :block  block-idx
                          :origin origin
                          :env    env
                          :proof  (mapv :fact proof)}))))
           acc
           (fire-states rule states block-idx)))
        (assoc-in acc [:pos k] (count log))
        matches)))
   state
   (map-indexed vector indexed-rules)))
```

Project functions it calls, directly or indirectly (source):

`stroopwafel.datalog/adds-origin?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn adds-origin?
  "True when inserting `fact` with `origin` would make it visible somewhere
   it isn't yet: no origin set already kept for it is a subset of `origin`."
  [store fact origin]
  (not-any? #(set/subset? % origin) (get store fact)))
```

`stroopwafel.datalog/block-states` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- block-states
  "Body matches for each of `rules` in one block's turn, as `[rule states]`.

   `pos` is where the insertion `log` stood at this block's previous turn
   (nil on its first turn). The first turn matches every rule against every
   visible pair. Later turns are semi-naive: only matches that use a pair
   inserted since `pos` and still kept (`delta`) — any other match was
   already found in an earlier turn. With no delta the block derives nothing
   new and is skipped."
  [rules store log pos trusted]
  (let [visible (facts-for-scope store trusted)]
    (if (nil? pos)
      (let [full (fact-source visible)]
        (map (fn [rule] [rule (join (:body rule) (repeat full))]) rules))
      (let [delta (filterv (fn [[origin fact]]
                             (and (visible? origin trusted)
                                  (contains? (get store fact) origin)))
                           (subvec log pos))]
        (when (seq delta)
          (let [in-delta (set delta)
                old      (fact-source (into [] (remove in-delta) visible))
                new      (fact-source delta)
                full     (fact-source visible)]
            (map (fn [rule] [rule (delta-states rule old new full)]) rules)))))))
```

`stroopwafel.datalog/fire-states` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- fire-states
  "The derivations of `rule` from body-match `states` (see `fire-rule`)."
  [{:keys [id head] guards :when let-bindings :let} states rule-block-idx]
  (keep (fn [{:keys [env proof origin]}]
          (let [env (eval-let let-bindings env)]
            (when (eval-when guards env)
              (when-let [fact (instantiate head env)]
                {:fact   fact
                 :origin (if rule-block-idx
                           (conj (or origin #{}) rule-block-idx)
                           :derived)
                 :rule   id
                 :env    env
                 :proof  proof}))))
        states))
```

`stroopwafel.datalog/insert-fact` in `src/stroopwafel/datalog.clj`:

```clojure
(defn insert-fact
  "Inserts a fact into the store with the given origin set.

   Keeps only minimal origin sets: visibility is `subset?`, so an origin set
   that contains a kept one adds no visibility and is dropped, and kept
   supersets of a new origin set are replaced by it. Never unions origins.
   Returns `store` itself when nothing changes."
  [store fact origin]
  (if (adds-origin? store fact origin)
    (assoc store fact (conj (into #{} (remove #(set/subset? origin %)) (get store fact))
                            origin))
    store))
```

`stroopwafel.datalog/record-derivation` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- record-derivation
  "Adds derivation `d` of `fact` to explain state `ex`
   `{:derivations :count :max :truncated?}` unless already recorded or the
   cap is reached (which flags `:truncated?`)."
  [ex fact d]
  (let [ds (get-in ex [:derivations fact] [])]
    (cond
      (some #{d} ds)          ex
      (>= (:count ex) (:max ex)) (assoc ex :truncated? true)
      :else                   (-> ex
                                  (assoc-in [:derivations fact] (conj ds d))
                                  (update :count inc)))))
```

`stroopwafel.datalog/trusted-origins` in `src/stroopwafel/datalog.clj`:

```clojure
(defn trusted-origins
  "Returns the set of origin indices trusted by the given block.

   - Authority block (0): trusts `#{0 :authorizer}`
   - Block N (positive int): trusts `#{0 N :authorizer}`
   - Authorizer (nil or :authorizer): trusts `#{0 :authorizer}`"
  [block-index]
  (if (and (number? block-index) (pos? block-index))
    #{0 block-index :authorizer}
    #{0 :authorizer}))
```

`stroopwafel.datalog/delta-states` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- delta-states
  "Semi-naive body matches of `rule`: those using at least one pair from
   `delta`, each found once. Pass i matches pattern i against `delta`,
   earlier patterns against `old` (pairs not in delta) and later ones against
   `full`. A rule with an empty body has no delta matches; it fired in its
   block's first, full pass."
  [{:keys [body]} old delta full]
  (let [n (count body)]
    (mapcat (fn [i]
              (join body (concat (repeat i old) [delta] (repeat (- n i 1) full))))
            (range n))))
```

`stroopwafel.datalog/eval-let` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-let
  "Evaluates `:let` bindings, extending the environment with computed variables.

   Each binding is `[?var expr]`. Bindings are evaluated sequentially — later
   bindings can reference earlier ones. Returns the extended env.
   Returns env unchanged when `let-bindings` is nil or empty."
  [let-bindings env]
  (if (seq let-bindings)
    (reduce (fn [env [var expr]]
              (assoc env var (eval-expr expr env)))
            env let-bindings)
    env))
```

`stroopwafel.datalog/eval-when` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-when
  "Evaluates `:when` guard clauses against a variable environment.

   All clauses must return truthy. Returns true when `when-clauses` is
   nil or empty (backward compatible — no guards means always passes)."
  [when-clauses env]
  (if (seq when-clauses)
    (every? #(eval-expr % env) when-clauses)
    true))
```

`stroopwafel.datalog/fact-source` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- fact-source
  "Wraps `[origin fact]` pairs for `join`, with a lazily built index by
   predicate and length."
  [pairs]
  {:pairs pairs
   :index (delay (group-by (fn [[_ fact]] [(first fact) (count fact)]) pairs))})
```

`stroopwafel.datalog/facts-for-scope` in `src/stroopwafel/datalog.clj`:

```clojure
(defn facts-for-scope
  "Returns a vector of `[origin fact]` pairs visible in the given scope:
   one pair per origin set of a fact that is a subset of `trusted`. A fact
   visible through two incomparable origin sets appears twice, since a
   derivation from it carries whichever origin it used."
  [store trusted]
  (into []
        (mapcat (fn [[fact origins]]
                  (keep (fn [origin]
                          (when (visible? origin trusted)
                            [origin fact]))
                        origins)))
        store))
```

`stroopwafel.datalog/instantiate` in `src/stroopwafel/datalog.clj`:

```clojure
(defn instantiate
  "Instantiates a rule head using a variable environment.

   Replaces all variables in the head with their bound values
   from the environment.

   If any variable in the head is unbound, returns nil."
  [head env]
  (let [result (mapv (fn [arg]
                       (cond
                         (variable? arg) (get env arg ::unbound)
                         :else arg))
                     head)]
    (when-not (some #{::unbound} result)
      result)))
```

`stroopwafel.datalog/join` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- join
  "Matches `body` pattern by pattern, pattern i against the pairs of the i-th
   of `sources` (see `fact-source`). Returns a lazy sequence of `{:env :proof
   :origin}` states, as `eval-body` describes."
  [body sources]
  (reduce
   (fn [states [pattern src]]
     (for [state states
           [fact-origin fact] (candidates src pattern)
           :let  [result (unify pattern fact fact-origin (:env state))]
           :when result]
       {:env    (:env result)
        :proof  (into (:proof state) (:proof result))
        :origin (set/union (:origin state) (:origin result))}))
   [{:env {} :proof [] :origin #{}}]
   (map vector body sources)))
```

`stroopwafel.datalog/visible?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn visible?
  "Returns true if a fact with the given origin set is visible
   to a block with the given trusted origin set.

   A fact is visible when its origin is a subset of trusted origins."
  [fact-origin trusted]
  (set/subset? fact-origin trusted))
```

`stroopwafel.datalog/candidates` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- candidates
  "The pairs of `src` that `pattern` can unify with: those with the same
   predicate and length, when the predicate is a constant that compares by
   `=`. A variable or byte-array predicate scans every pair."
  [src pattern]
  (let [pred (first pattern)]
    (if (or (variable? pred) (bytes? pred))
      (:pairs src)
      (get @(:index src) [pred (count pattern)]))))
```

`stroopwafel.datalog/eval-expr` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-expr
  "Evaluates a single expression form in the given variable environment.

   - Variables (`?`-prefixed symbols) are looked up in `env`; throws if unbound.
   - Sequential forms `(f arg1 arg2 ...)` resolve `f` from `built-in-fns`,
     recursively evaluate args, then apply.
   - All other values (numbers, strings, keywords) are returned as literals.

   Error data never includes `env`: bound values may be identifiers or
   secrets, and ex-data tends to end up in logs."
  [form env]
  (cond
    (variable? form)
    (let [v (get env form ::unbound)]
      (when (= v ::unbound)
        (throw (ex-info (str "Unbound variable in expression: " form)
                        {:variable form})))
      v)

    (sequential? form)
    (let [[op & args] form
          f (get built-in-fns op)]
      (when-not f
        (throw (ex-info (str "Unknown function in expression: " op)
                        {:function op})))
      (apply f (map #(eval-expr % env) args)))

    :else form))
```

`stroopwafel.datalog/unify` in `src/stroopwafel/datalog.clj`:

```clojure
(defn unify
  "Attempts to unify a pattern with a concrete fact, producing
   variable bindings, proof metadata, and origin tracking.

   Accepts an optional `fact-origin` (default `#{0}`) which
   records where the matched fact came from.

   On success, returns a map with:
    |||
    |:-|:-|
    | `:env`    | variable bindings
    | `:proof`  | evidence showing which fact enabled the match
    | `:origin` | accumulated origin set

   On failure, returns `nil`."
  ([pattern fact]
   (unify pattern fact #{0}))
  ([pattern fact fact-origin]
   (unify pattern fact fact-origin {}))
  ([pattern fact fact-origin env]
   (when-let [result (unify* {:env env :proof []} pattern fact)]
     (-> result
         (update :proof conj
                 {:type   :fact
                  :fact   fact
                  :origin fact-origin})
         (assoc :origin fact-origin)))))
```

`stroopwafel.datalog/variable?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn variable?
  "Returns true if the given value represents a logic variable.

   A variable is defined as a symbol whose name starts with '?'."
  [var]
  (and (symbol? var)
       (str/starts-with? (name var) "?")))
```

`stroopwafel.datalog/value=` in `src/stroopwafel/datalog.clj`:

```clojure
(defn value=
  "Value equality that handles byte arrays.

   Clojure's = compares byte arrays by identity, not content.
   This function uses java.util.Arrays/equals for byte arrays
   and falls back to = for everything else."
  [a b]
  (if (and (bytes? a) (bytes? b))
    (java.util.Arrays/equals ^bytes a ^bytes b)
    (= a b)))
```

More project functions it calls (source left out for space): `stroopwafel.datalog/built-in-fns`, `stroopwafel.datalog/unify*`, `stroopwafel.datalog/bind`

Library functions it calls, directly or through the project functions above: `clojure.core/*`, `clojure.core/+`, `clojure.core/-`, `clojure.core/->`, `clojure.core//`, `clojure.core/<`, `clojure.core/<=`, `clojure.core/=`, `clojure.core/>`, `clojure.core/>=`, `clojure.core/and`, `clojure.core/apply`, `clojure.core/assoc`, `clojure.core/assoc-in`, `clojure.core/bytes?`, `clojure.core/concat`, `clojure.core/cond`, `clojure.core/cond->`, `clojure.core/conj`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/delay`, `clojure.core/deref`, `clojure.core/empty?`, `clojure.core/every?`, `clojure.core/ex-info`, `clojure.core/filterv`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/for`, `clojure.core/get`, `clojure.core/get-in`, `clojure.core/group-by`, `clojure.core/identity`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/if-not`, `clojure.core/inc`, `clojure.core/int?`, `clojure.core/into`, `clojure.core/keep`, `clojure.core/keyword?`, `clojure.core/let`, `clojure.core/map`, `clojure.core/map-indexed`, `clojure.core/mapcat`, `clojure.core/mapv`, `clojure.core/mod`, `clojure.core/name`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not-any?`, `clojure.core/not=`, `clojure.core/number?`, `clojure.core/or`, `clojure.core/pos?`, `clojure.core/range`, `clojure.core/re-find`, `clojure.core/re-matches`, `clojure.core/reduce`, `clojure.core/reduced`, `clojure.core/rem`, `clojure.core/remove`, `clojure.core/repeat`, `clojure.core/seq`, `clojure.core/sequential?`, `clojure.core/set`, `clojure.core/some`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/subs`, `clojure.core/subvec`, `clojure.core/symbol?`, `clojure.core/throw`, `clojure.core/update`, `clojure.core/vector`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`, `clojure.set/subset?`, `clojure.set/union`, `clojure.string/ends-with?`, `clojure.string/includes?`, `clojure.string/lower-case`, `clojure.string/starts-with?`, `clojure.string/upper-case`

---

### 14. stroopwafel.datalog/adds-origin?

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn adds-origin?
  "True when inserting `fact` with `origin` would make it visible somewhere
   it isn't yet: no origin set already kept for it is a subset of `origin`."
  [store fact origin]
  (not-any? #(set/subset? % origin) (get store fact)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/fn*`, `clojure.core/get`, `clojure.core/not-any?`, `clojure.set/subset?`

---

### 15. stroopwafel.datalog/fire-rule

Defined in `src/stroopwafel/datalog.clj`:

```clojure
(defn fire-rule
  "Applies a rule to a set of facts and produces derived facts
   along with full explanation metadata.

   Accepts either:
     - bare facts (backward compatible)
     - `[origin fact]` pairs with `rule-block-idx` for scoped derivation

   Derived fact origin = union of matched origins + rule block index.

   For each successful match of the rule body, generates a map with:
   |||
   |:-|:-|
   | `:fact`   | the derived fact
   | `:origin` | origin set (or :derived for legacy)
   | `:rule`   | the rule identifier
   | `:env`    | variable bindings used
   | `:proof`  | evidence from the rule body"
  ([rule facts]
   (fire-rule rule facts nil))
  ([rule facts rule-block-idx]
   (fire-states rule (eval-body (:body rule) facts) rule-block-idx)))
```

Project functions it calls, directly or indirectly (source):

`stroopwafel.datalog/eval-body` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-body
  "Evaluates a rule or query body against a set of facts.

   The body is a sequence of patterns that must all be satisfied
   simultaneously (logical AND).

   `facts` can be either:
     - a sequence of bare facts (backward compatible)
     - a sequence of `[origin fact]` pairs (origin-aware)

   Returns a lazy sequence of states, where each state contains:
   |||
   |:-|:-|
   | `:env`    | the combined variable bindings
   | `:proof`  | all facts that contributed to satisfying the body
   | `:origin` | accumulated origin set (union of matched fact origins)"
  [body facts]
  (let [src (fact-source (normalize-facts facts))]
    (join body (repeat src))))
```

`stroopwafel.datalog/fire-states` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- fire-states
  "The derivations of `rule` from body-match `states` (see `fire-rule`)."
  [{:keys [id head] guards :when let-bindings :let} states rule-block-idx]
  (keep (fn [{:keys [env proof origin]}]
          (let [env (eval-let let-bindings env)]
            (when (eval-when guards env)
              (when-let [fact (instantiate head env)]
                {:fact   fact
                 :origin (if rule-block-idx
                           (conj (or origin #{}) rule-block-idx)
                           :derived)
                 :rule   id
                 :env    env
                 :proof  proof}))))
        states))
```

`stroopwafel.datalog/eval-let` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-let
  "Evaluates `:let` bindings, extending the environment with computed variables.

   Each binding is `[?var expr]`. Bindings are evaluated sequentially — later
   bindings can reference earlier ones. Returns the extended env.
   Returns env unchanged when `let-bindings` is nil or empty."
  [let-bindings env]
  (if (seq let-bindings)
    (reduce (fn [env [var expr]]
              (assoc env var (eval-expr expr env)))
            env let-bindings)
    env))
```

`stroopwafel.datalog/eval-when` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-when
  "Evaluates `:when` guard clauses against a variable environment.

   All clauses must return truthy. Returns true when `when-clauses` is
   nil or empty (backward compatible — no guards means always passes)."
  [when-clauses env]
  (if (seq when-clauses)
    (every? #(eval-expr % env) when-clauses)
    true))
```

`stroopwafel.datalog/fact-source` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- fact-source
  "Wraps `[origin fact]` pairs for `join`, with a lazily built index by
   predicate and length."
  [pairs]
  {:pairs pairs
   :index (delay (group-by (fn [[_ fact]] [(first fact) (count fact)]) pairs))})
```

`stroopwafel.datalog/instantiate` in `src/stroopwafel/datalog.clj`:

```clojure
(defn instantiate
  "Instantiates a rule head using a variable environment.

   Replaces all variables in the head with their bound values
   from the environment.

   If any variable in the head is unbound, returns nil."
  [head env]
  (let [result (mapv (fn [arg]
                       (cond
                         (variable? arg) (get env arg ::unbound)
                         :else arg))
                     head)]
    (when-not (some #{::unbound} result)
      result)))
```

`stroopwafel.datalog/join` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- join
  "Matches `body` pattern by pattern, pattern i against the pairs of the i-th
   of `sources` (see `fact-source`). Returns a lazy sequence of `{:env :proof
   :origin}` states, as `eval-body` describes."
  [body sources]
  (reduce
   (fn [states [pattern src]]
     (for [state states
           [fact-origin fact] (candidates src pattern)
           :let  [result (unify pattern fact fact-origin (:env state))]
           :when result]
       {:env    (:env result)
        :proof  (into (:proof state) (:proof result))
        :origin (set/union (:origin state) (:origin result))}))
   [{:env {} :proof [] :origin #{}}]
   (map vector body sources)))
```

`stroopwafel.datalog/normalize-facts` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- normalize-facts
  "Normalize facts: bare facts become [#{0} fact] pairs.
   Already-normalized pairs `[origin-set fact-vector]` pass through. A
   bare fact starts with its predicate, never a set, so the two can't be
   confused; requiring the second element to be a vector also keeps an
   odd fact like `[#{0} :x]` from being taken for a pair."
  [facts]
  (into []
        (map (fn [f]
               (if (and (vector? f) (= 2 (count f))
                        (set? (first f)) (vector? (second f)))
                 f
                 [#{0} f])))
        facts))
```

`stroopwafel.datalog/candidates` in `src/stroopwafel/datalog.clj`:

```clojure
(defn- candidates
  "The pairs of `src` that `pattern` can unify with: those with the same
   predicate and length, when the predicate is a constant that compares by
   `=`. A variable or byte-array predicate scans every pair."
  [src pattern]
  (let [pred (first pattern)]
    (if (or (variable? pred) (bytes? pred))
      (:pairs src)
      (get @(:index src) [pred (count pattern)]))))
```

`stroopwafel.datalog/eval-expr` in `src/stroopwafel/datalog.clj`:

```clojure
(defn eval-expr
  "Evaluates a single expression form in the given variable environment.

   - Variables (`?`-prefixed symbols) are looked up in `env`; throws if unbound.
   - Sequential forms `(f arg1 arg2 ...)` resolve `f` from `built-in-fns`,
     recursively evaluate args, then apply.
   - All other values (numbers, strings, keywords) are returned as literals.

   Error data never includes `env`: bound values may be identifiers or
   secrets, and ex-data tends to end up in logs."
  [form env]
  (cond
    (variable? form)
    (let [v (get env form ::unbound)]
      (when (= v ::unbound)
        (throw (ex-info (str "Unbound variable in expression: " form)
                        {:variable form})))
      v)

    (sequential? form)
    (let [[op & args] form
          f (get built-in-fns op)]
      (when-not f
        (throw (ex-info (str "Unknown function in expression: " op)
                        {:function op})))
      (apply f (map #(eval-expr % env) args)))

    :else form))
```

`stroopwafel.datalog/unify` in `src/stroopwafel/datalog.clj`:

```clojure
(defn unify
  "Attempts to unify a pattern with a concrete fact, producing
   variable bindings, proof metadata, and origin tracking.

   Accepts an optional `fact-origin` (default `#{0}`) which
   records where the matched fact came from.

   On success, returns a map with:
    |||
    |:-|:-|
    | `:env`    | variable bindings
    | `:proof`  | evidence showing which fact enabled the match
    | `:origin` | accumulated origin set

   On failure, returns `nil`."
  ([pattern fact]
   (unify pattern fact #{0}))
  ([pattern fact fact-origin]
   (unify pattern fact fact-origin {}))
  ([pattern fact fact-origin env]
   (when-let [result (unify* {:env env :proof []} pattern fact)]
     (-> result
         (update :proof conj
                 {:type   :fact
                  :fact   fact
                  :origin fact-origin})
         (assoc :origin fact-origin)))))
```

`stroopwafel.datalog/variable?` in `src/stroopwafel/datalog.clj`:

```clojure
(defn variable?
  "Returns true if the given value represents a logic variable.

   A variable is defined as a symbol whose name starts with '?'."
  [var]
  (and (symbol? var)
       (str/starts-with? (name var) "?")))
```

`stroopwafel.datalog/built-in-fns` in `src/stroopwafel/datalog.clj`:

```clojure
(def built-in-fns
  "Whitelisted functions for :when guard expressions.

   Security-critical: only registered functions can be called. No eval,
   no resolve, no namespace lookup, no I/O. String functions use the
   str/ prefix matching clojure.string namespace."
  {;; Comparison
   '<          <
   '>          >
   '<=         <=
   '>=         >=
   '=          =
   'not=       not=
   ;; Arithmetic
   '+          +
   '-          -
   '*          *
   '/          /
   'mod        mod
   'rem        rem
   ;; String
   'str/starts-with?  str/starts-with?
   'str/ends-with?    str/ends-with?
   'str/includes?     str/includes?
   'str/lower-case    str/lower-case
   'str/upper-case    str/upper-case
   'subs              subs
   'str               str
   ;; Logic
   'not        not
   'and        (fn [& args] (every? identity args))
   'or         (fn [& args] (some identity args))
   ;; Collections
   'contains?  contains?
   'empty?     empty?
   'count      count
   ;; Type predicates
   'string?    string?
   'number?    number?
   'keyword?   keyword?
   'int?       int?
   'nil?       nil?
   'some?      some?
   ;; Regex
   're-matches re-matches
   're-find    re-find})
```

`stroopwafel.datalog/bind` in `src/stroopwafel/datalog.clj`:

```clojure
(defn bind
  "Attempts to bind a logic variable to a concrete value.

   If the variable is unbound, associates it with the given value.
   If the variable is already bound, ensures the existing binding
   matches the value (using value= for byte-array-aware comparison).

   Returns the updated environment map if successful,
   or nil if the binding would cause a conflict."
  [env var value]
  (if-let [existing (get env var)]
    (when (value= existing value) env)
    (assoc env var value)))
```

`stroopwafel.datalog/value=` in `src/stroopwafel/datalog.clj`:

```clojure
(defn value=
  "Value equality that handles byte arrays.

   Clojure's = compares byte arrays by identity, not content.
   This function uses java.util.Arrays/equals for byte arrays
   and falls back to = for everything else."
  [a b]
  (if (and (bytes? a) (bytes? b))
    (java.util.Arrays/equals ^bytes a ^bytes b)
    (= a b)))
```

More project functions it calls (source left out for space): `stroopwafel.datalog/unify*`

Library functions it calls, directly or through the project functions above: `clojure.core/*`, `clojure.core/+`, `clojure.core/-`, `clojure.core/->`, `clojure.core//`, `clojure.core/<`, `clojure.core/<=`, `clojure.core/=`, `clojure.core/>`, `clojure.core/>=`, `clojure.core/and`, `clojure.core/apply`, `clojure.core/assoc`, `clojure.core/bytes?`, `clojure.core/cond`, `clojure.core/conj`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/delay`, `clojure.core/deref`, `clojure.core/empty?`, `clojure.core/every?`, `clojure.core/ex-info`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/for`, `clojure.core/get`, `clojure.core/group-by`, `clojure.core/identity`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/if-not`, `clojure.core/int?`, `clojure.core/into`, `clojure.core/keep`, `clojure.core/keyword?`, `clojure.core/let`, `clojure.core/map`, `clojure.core/mapv`, `clojure.core/mod`, `clojure.core/name`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not=`, `clojure.core/number?`, `clojure.core/or`, `clojure.core/re-find`, `clojure.core/re-matches`, `clojure.core/reduce`, `clojure.core/reduced`, `clojure.core/rem`, `clojure.core/repeat`, `clojure.core/second`, `clojure.core/seq`, `clojure.core/sequential?`, `clojure.core/set?`, `clojure.core/some`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/subs`, `clojure.core/symbol?`, `clojure.core/throw`, `clojure.core/update`, `clojure.core/vector`, `clojure.core/vector?`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`, `clojure.set/union`, `clojure.string/ends-with?`, `clojure.string/includes?`, `clojure.string/lower-case`, `clojure.string/starts-with?`, `clojure.string/upper-case`

---

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
