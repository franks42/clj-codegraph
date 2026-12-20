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

### 1. claude-manager.registry/get-instance

Defined in `modules/claude-manager/src/claude_manager/registry.clj`:

```clojure
(defn get-instance
  "Get an instance by name.

   Returns:
     Instance map or nil if not found."
  [name]
  (get @instances name))
```

Project functions it calls, directly or indirectly (source):

`claude-manager.registry/instances` in `modules/claude-manager/src/claude_manager/registry.clj`:

```clojure
(defonce ^:private instances (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/deref`, `clojure.core/get`

---

### 2. script.scripts.test-pod-concurrency/conn

Defined in `scripts/test_pod_concurrency.clj`:

```clojure
(def conn (d/get-conn db-path schema))
```

Project functions it calls, directly or indirectly (source):

`script.scripts.test-pod-concurrency/db-path` in `scripts/test_pod_concurrency.clj`:

```clojure
(def db-path (str (fs/create-temp-dir {:prefix "pod-concurrency-test-"})))
```

`script.scripts.test-pod-concurrency/schema` in `scripts/test_pod_concurrency.clj`:

```clojure
(def schema {:item/name {:db/unique :db.unique/identity}
             :item/value {}})
```

Library functions it calls, directly or through the project functions above: `babashka.fs/create-temp-dir`, `clojure.core/str`, `pod.huahaiy.datalevin/get-conn`

---

### 3. code-browser.sources.runtime/runtime-info

Defined in `modules/code-browser-v2/src/code_browser/sources/runtime.clj`:

```clojure
(defmulti runtime-info
          "Fetch extended runtime information.

   Arguments:
     runtime-type - keyword (:babashka, :jvm-clojure, etc.)
     eval-fn      - (fn [code-string] -> parsed-result)
     opts         - options map

   Returns a map with runtime details:
     :clojure-version, :java-version, :java-vendor, :os,
     :processors, :max-memory-mb, :free-memory-mb,
     :loaded-lib-count, :namespace-count, :babashka-version"
          (fn [runtime-type _eval-fn _opts] runtime-type))
```

Project functions it calls, directly or indirectly (source):

`code-browser.sources.runtime.babashka/runtime-info-code` in `modules/code-browser-v2/src/code_browser/sources/runtime/babashka.clj`:

```clojure
(def ^:private runtime-info-code
     "Remote eval code for gathering extended runtime information."
     (str "{:clojure-version (str (:major *clojure-version*) \".\" (:minor *clojure-version*) \".\" (:incremental *clojure-version*))"
          " :java-version (System/getProperty \"java.version\")"
          " :java-vendor (System/getProperty \"java.vendor\")"
          " :os (str (System/getProperty \"os.name\") \" \" (System/getProperty \"os.version\") \" \" (System/getProperty \"os.arch\"))"
          " :processors (.availableProcessors (Runtime/getRuntime))"
          " :max-memory-mb (quot (.maxMemory (Runtime/getRuntime)) 1048576)"
          " :free-memory-mb (quot (.freeMemory (Runtime/getRuntime)) 1048576)"
          " :loaded-lib-count (count (loaded-libs))"
          " :namespace-count (count (all-ns))"
          " :babashka-version (System/getProperty \"babashka.version\")}"))
```

`code-browser.sources.runtime.scittle/runtime-info-code` in `modules/code-browser-v2/src/code_browser/sources/runtime/scittle.clj`:

```clojure
(def ^:private runtime-info-code
     "Remote eval code for gathering Scittle runtime information.
   Uses only SCI-safe constructs (no JVM interop)."
     (str "(let [ns-count (count (all-ns))]"
          " {:clojure-version (str (:major *clojure-version*) \".\" (:minor *clojure-version*) \".\" (:incremental *clojure-version*))"
          "  :namespace-count ns-count"
          "  :platform \"browser/scittle\""
          "  :scittle-version (try (str js/scittle.core.version) (catch :default _ \"unknown\"))"
          "  :user-agent (try (str js/navigator.userAgent) (catch :default _ \"unknown\"))"
          "  :location (try (str js/window.location.href) (catch :default _ \"unknown\"))})"))
```

Library functions it calls, directly or through the project functions above: `clojure.core/defmethod`, `clojure.core/fn`, `clojure.core/get-method`, `clojure.core/let`, `clojure.core/map?`, `clojure.core/str`, `clojure.core/when`, `taoensso.trove/log!`

---

### 4. expert-registry.curriculum/load-curriculum-file

Defined in `modules/expert-registry/src/expert_registry/curriculum.clj`:

```clojure
(defn- load-curriculum-file
  "Load a single curriculum file.

   Arguments:
     file-path - Path to curriculum file

   Returns:
     File content as string, or nil on error."
  [file-path]
  (try
   (log/log! {:level :debug
              :id    ::loading-curriculum-file
              :msg   "Loading curriculum file"
              :data  {:path file-path}})
   (slurp file-path)
   (catch Exception e
          (log/log! {:level :error
                     :id    ::curriculum-file-load-failed
                     :msg   "Failed to load curriculum file"
                     :error e
                     :data  {:path file-path}})
          nil)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/slurp`, `clojure.core/try`, `taoensso.trove/log!`

---

### 5. mcp-nrepl.tools.nrepl-introspect-ns/format-error-response

Defined in `modules/mcp-nrepl/src/mcp_nrepl/tools/nrepl_introspect_ns.clj`:

```clojure
(defn- format-error-response
  "Format error response."
  [error-message details]
  {:content [{:type "text"
              :text (json/generate-string
                     (merge {:status "error"
                             :operation "nrepl-introspect-ns"
                             :error error-message}
                            details)
                     {:pretty true})}]
   :isError true})
```

Library functions it calls, directly or through the project functions above: `cheshire.core/generate-string`, `clojure.core/merge`

---

### 6. bb-mcp-server.mcp-client/create-session!

Defined in `src/bb_mcp_server/mcp_client.clj`:

```clojure
(defn create-session!
  "Create a new MCP session on the given port"
  [port]
  (let [url (str "http://localhost:" port "/mcp")
        init-request {:jsonrpc "2.0"
                      :id 0
                      :method "initialize"
                      :params {:protocolVersion "2024-11-05"
                               :capabilities {:tools {:listChanged true}}
                               :clientInfo {:name "bb-mcp-client" :version "1.0.0"}}}
        response (http/post url {:body (json/generate-string init-request)
                                 :headers {"Content-Type" "application/json"}})]
    (when (= 200 (:status response))
      (let [session-id (get-in response [:headers "mcp-session-id"])]
        session-id))))
```

Library functions it calls, directly or through the project functions above: `babashka.http-client/post`, `cheshire.core/generate-string`, `clojure.core/=`, `clojure.core/get-in`, `clojure.core/let`, `clojure.core/str`, `clojure.core/when`

---

### 7. calculate.core/stop

Defined in `modules/calculate/src/calculate/core.clj`:

```clojure
(defn stop
  "Stop the calculate module. Unregisters the calculate tool."
  [_instance]
  (log/log! {:level :info
             :id ::calculate-stopping
             :msg "Stopping calculate module"})
  (registry/unregister! "calculate.calculate")
  nil)
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.registry/unregister!` in `src/bb_mcp_server/registry.clj`:

```clojure
(defn unregister!
  "Remove a tool from the registry.

  Args:
    full-name - Full tool name (module.shortname) to remove

  Returns: The removed tool record, or nil if not found"
  [full-name]
  (log/log! {:level :info
             :id ::unregister
             :msg "Unregistering tool"
             :data {:full-name full-name}})
  (let [removed (get @registry full-name)]
    (swap! registry dissoc full-name)
    (when removed
      (log/log! {:level :info
                 :id ::unregistered
                 :msg "Tool unregistered"
                 :data {:full-name full-name
                        :total-tools (count @registry)}})
      (notify-list-changed!))
    removed))
```

`bb-mcp-server.registry/notify-list-changed!` in `src/bb_mcp_server/registry.clj`:

```clojure
(defn- notify-list-changed!
  "Internal: trigger list changed callback if set."
  []
  (when-let [callback @list-changed-callback]
            (try
             (callback)
             (log/log! {:level :info
                        :id ::list-changed-notified
                        :msg "Tool list changed notification sent"})
             (catch Exception e
                    (log/log! {:level :warn
                               :id ::list-changed-error
                               :msg "Error sending list changed notification"
                               :data {:error (.getMessage e)}})))))
```

`bb-mcp-server.registry/registry` in `src/bb_mcp_server/registry.clj`:

```clojure
(defonce ^{:doc "Global tool registry. Map of tool-name -> tool-record"}
 registry
         (atom {}))
```

`bb-mcp-server.registry/list-changed-callback` in `src/bb_mcp_server/registry.clj`:

```clojure
(defonce ^{:doc "Callback function called when tool list changes.
                Set via set-list-changed-callback! for notification support."}
 list-changed-callback
         (atom nil))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/atom`, `clojure.core/count`, `clojure.core/deref`, `clojure.core/dissoc`, `clojure.core/get`, `clojure.core/let`, `clojure.core/swap!`, `clojure.core/try`, `clojure.core/when`, `clojure.core/when-let`, `taoensso.trove/log!`

---

### 8. bb-mcp-server.modules.clojure-lsp.core/clj-status-tool

Defined in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/core.clj`:

```clojure
(def clj-status-tool
     "MCP tool for checking clojure-lsp status."
     {:name "clj-status"
      :module "clojure-lsp"
      :description "Get clojure-lsp server status and project info."
      :handler (fn [_args]
                 (json-response (assoc (server/status)
                                       :watcher {:watching (watcher/watching?)
                                                 :stats (watcher/stats)})))
      :inputSchema {:type "object"
                    :properties {}
                    :required []}})
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.modules.clojure-lsp.core/json-response` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/core.clj`:

```clojure
(defn- json-response
  "Wrap result in MCP content block with JSON."
  [result]
  {:content [{:type "text"
              :text (json/generate-string result {:pretty true})}]})
```

`bb-mcp-server.modules.clojure-lsp.server/status` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/server.clj`:

```clojure
(defn status
  "Get current clojure-lsp server status."
  []
  {:running (running?)
   :initialized (initialized?)})
```

`bb-mcp-server.modules.clojure-lsp.watcher/stats` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/watcher.clj`:

```clojure
(defn stats
  "Get watcher statistics."
  []
  (:stats @watcher-state))
```

`bb-mcp-server.modules.clojure-lsp.watcher/watching?` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/watcher.clj`:

```clojure
(defn watching?
  "Check if the watcher is currently running."
  []
  (:running? @watcher-state))
```

`bb-mcp-server.modules.clojure-lsp.server/initialized?` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/server.clj`:

```clojure
(def initialized? "Check if the LSP client has completed initialization." client/initialized?)
```

`bb-mcp-server.modules.clojure-lsp.server/running?` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/server.clj`:

```clojure
(def running? "Check if the clojure-lsp process is running." client/running?)
```

`bb-mcp-server.modules.clojure-lsp.watcher/watcher-state` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/watcher.clj`:

```clojure
(defonce ^:private watcher-state
         (atom {:watcher nil
                :running? false
                :stats {:events 0 :files-changed 0}}))
```

`bb-mcp-server.modules.clojure-lsp.client/initialized?` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/client.clj`:

```clojure
(defn initialized?
  "Check if the LSP client has completed initialization."
  []
  (:initialized? @state))
```

`bb-mcp-server.modules.clojure-lsp.client/running?` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/client.clj`:

```clojure
(defn running?
  "Check if the clojure-lsp process is running."
  []
  (boolean (:process @state)))
```

`bb-mcp-server.modules.clojure-lsp.client/state` in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/client.clj`:

```clojure
(defonce ^:private state
         (atom {:process nil
                :in nil
                :out nil
                :err nil
                :project-root nil
                :executable-path "clojure-lsp"
                :request-id 0
                :pending {}  ;; {id {:promise prom :method m :params p :retries n}}
                :initialized? false
                :diagnostics {}}))
```

Library functions it calls, directly or through the project functions above: `cheshire.core/generate-string`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/boolean`, `clojure.core/deref`, `clojure.core/fn`

---

### 9. mcp-nrepl.state.local-nrepl-server/format-connection

Defined in `modules/mcp-nrepl/src/mcp_nrepl/state/local_nrepl_server.clj`:

```clojure
(defn format-connection
  "Format host:port connection string."
  [host port]
  (str host ":" port))
```

Library functions it calls, directly or through the project functions above: `clojure.core/str`

---

### 10. sente-browser.bootstrap/stop!

Defined in `modules/sente-browser/src/sente_browser/bootstrap.clj`:

```clojure
(defn stop!
  "Stop the bootstrap HTTP server."
  []
  (when-let [server @!server]
            (log/log! {:level :info
                       :id ::stopping
                       :msg "Stopping bootstrap HTTP server"})
            (server) ; http-kit stop function
            (reset! !server nil)
            (log/log! {:level :info
                       :id ::stopped
                       :msg "Bootstrap server stopped"})))
```

Project functions it calls, directly or indirectly (source):

`sente-browser.bootstrap/!server` in `modules/sente-browser/src/sente_browser/bootstrap.clj`:

```clojure
(defonce ^:private !server (atom nil))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/deref`, `clojure.core/reset!`, `clojure.core/when-let`, `taoensso.trove/log!`

---

### 11. mcp-nrepl.client.connection/read-connection-file

Defined in `modules/mcp-nrepl/src/mcp_nrepl/client/connection.clj`:

```clojure
(defn read-connection-file
  "Read connection info from file"
  [file-path]
  (try
   (let [content (str/trim (slurp file-path))]
     (parse-host-port content))
   (catch Exception e
          {:error (str "Cannot read file: " file-path
                       " - " (.getMessage e))})))
```

Project functions it calls, directly or indirectly (source):

`mcp-nrepl.client.connection/parse-host-port` in `modules/mcp-nrepl/src/mcp_nrepl/client/connection.clj`:

```clojure
(defn parse-host-port
  "Parse host:port or just port string"
  [s]
  (let [s (str/trim s)]
    (cond
      ;; host:port format
      (str/includes? s ":")
      (let [[host port-str] (str/split s #":" 2)]
        (try
         {:hostname host
          :port (Integer/parseInt port-str)}
         (catch NumberFormatException _
                {:error (str "Invalid port number: " port-str)})))

      ;; Just port number
      (re-matches #"\d+" s)
      (try
       {:hostname "localhost"
        :port (Integer/parseInt s)}
       (catch NumberFormatException _
              {:error (str "Invalid port number: " s)}))

      ;; Unknown format
      :else
      {:error (str "Invalid connection format: " s
                   " (expected host:port or port)")})))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/cond`, `clojure.core/let`, `clojure.core/re-matches`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/try`, `clojure.string/includes?`, `clojure.string/split`, `clojure.string/trim`

---

### 12. mcp-nrepl.client.socket-connection/cleanup-closed-connections

Defined in `modules/mcp-nrepl/src/mcp_nrepl/client/socket_connection.clj`:

```clojure
(defn cleanup-closed-connections
  "Remove closed connections from state that are older than threshold-ms"
  [& {:keys [threshold-ms] :or {threshold-ms (* 60 60 1000)}}]
  (conn-state/cleanup-old-connections! :threshold-ms threshold-ms))
```

Project functions it calls, directly or indirectly (source):

`mcp-nrepl.state.connection/cleanup-old-connections!` in `modules/mcp-nrepl/src/mcp_nrepl/state/connection.clj`:

```clojure
(defn cleanup-old-connections!
  "Remove old closed connections older than threshold-ms"
  [& {:keys [threshold-ms] :or {threshold-ms (* 60 60 1000)}}] ; Default 1 hour
  (let [now (System/currentTimeMillis)
        cutoff (- now threshold-ms)]
    (swap! connection-state
           (fn [state]
             (update state :connections
                     (fn [conns]
                       (into {}
                             (remove (fn [[_ conn]]
                                       (and (#{:closed :failed} (:status conn))
                                            (<= (:closed-at conn 0) cutoff)))
                                     conns))))))
    (log/log! {:level :debug
               :id ::connections-cleaned-up
               :msg "Cleaned up old connections"
               :data {:threshold-ms threshold-ms}})))
```

`mcp-nrepl.state.connection/connection-state` in `modules/mcp-nrepl/src/mcp_nrepl/state/connection.clj`:

```clojure
(def connection-state
     "Unified nREPL connection state with registry and active connection tracking.
   
   This is the SINGLE SOURCE OF TRUTH for all connection state - eliminates 
   duplication between application layer and transport layer.
   
   Connection Status values:
   - :connecting       Connection attempt in progress
   - :connected        Active connection established
   - :closing          Disconnection in progress  
   - :closed           Connection closed cleanly
   - :failed           Connection attempt failed
   
   Structure:
   {:active-connection nil                      ; Current active connection ID or nil
    :connections {\"IP:port-UUID\" {            ; Human-readable connection registry
                   :connection-id \"...\",      ; Human-readable ID
                   :hostname \"localhost\",     ; Original hostname
                   :resolved-ip \"192.168.1.10\", ; Resolved IP address
                   :port 7890,                  ; Port number
                   :socket #<Socket>,           ; Actual socket object
                   :status :connected,          ; Connection status
                   :created-at 1641234567,      ; Creation timestamp
                   :closed-at nil,              ; Close timestamp
                   :error nil}}                 ; Error information
    :nicknames {}                              ; NEW: nickname -> connection-id mapping
    :connection-counter 0}                      ; Counter for unique connection IDs"
     (atom {:active-connection nil
            :connections {}
            :nicknames {}
            :connection-counter 0}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/*`, `clojure.core/-`, `clojure.core/<=`, `clojure.core/and`, `clojure.core/atom`, `clojure.core/fn`, `clojure.core/into`, `clojure.core/let`, `clojure.core/remove`, `clojure.core/swap!`, `clojure.core/update`, `taoensso.trove/log!`

---

### 13. code-browser.sync/select-namespace!

Defined in `modules/code-browser-v2/src/code_browser/sync.clj`:

```clojure
(defn select-namespace!
  "Select a namespace and update symbols, aliases, and refers.
   Clears downstream selections (symbol, source).
   Can be called with 2 args (ns-uri, symbols) for backwards compatibility,
   or with a map of all data."
  ([ns-uri symbols]
   (select-namespace! ns-uri symbols [] []))
  ([ns-uri symbols aliases refers]
   (log/log! {:level :debug
              :id ::select-namespace
              :msg "Selecting namespace"
              :data {:uri ns-uri
                     :symbol-count (count symbols)
                     :alias-count (count aliases)
                     :refer-count (count refers)}})
   (swap! !state assoc
          :selected-ns ns-uri
          :symbols (vec symbols)
          :aliases (vec aliases)
          :refers (vec refers)
          :selected-symbol nil
          :source nil
          :loading? false
          :error nil)))
```

Project functions it calls, directly or indirectly (source):

`code-browser.sync/!state` in `modules/code-browser-v2/src/code_browser/sync.clj`:

```clojure
(defonce ^{:doc "The synced state atom for code-browser-v2.
   Registered with atom-sync when enabled."}
 !state
         (atom {:projects []
                :selected-project nil
                :namespaces []
                :selected-ns nil
                :symbols []
                :aliases []
                :refers []
                :selected-symbol nil
                :source nil
                :sort-mode :file-order
                :loading? false
                :error nil}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/count`, `clojure.core/swap!`, `clojure.core/vec`, `taoensso.trove/log!`

---

### 14. script.scripts.statechart-validate/print-issues

Defined in `scripts/statechart_validate.clj`:

```clojure
(defn- print-issues
  "Print a list of issues with appropriate colors."
  [label color issues]
  (when (seq issues)
    (println)
    (println (colorize color (str label ":")))
    (doseq [{:keys [type message]} issues]
           (println (str "  [" (name type) "] " message)))))
```

Project functions it calls, directly or indirectly (source):

`script.scripts.statechart-validate/colorize` in `scripts/statechart_validate.clj`:

```clojure
(defn- colorize
  "Apply ANSI color to text."
  [color text]
  (str color text reset))
```

`script.scripts.statechart-validate/reset` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private reset "\u001b[0m")
```

Library functions it calls, directly or through the project functions above: `clojure.core/doseq`, `clojure.core/name`, `clojure.core/println`, `clojure.core/seq`, `clojure.core/str`, `clojure.core/when`

---

### 15. sente-browser.code-browser/fetch-file-content

Defined in `modules/sente-browser/src/sente_browser/code_browser.clj`:

```clojure
(defn fetch-file-content
  "Read file content from disk.
   uri should be file:// URI."
  [uri]
  (try
   (let [path (str/replace uri "file://" "")
         file (io/file path)]
     (when (.exists file)
       (slurp file)))
   (catch Exception e
          (log/log! {:level :error
                     :id ::read-file-error
                     :msg "Failed to read file"
                     :data {:uri uri :error (.getMessage e)}})
          nil)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/let`, `clojure.core/slurp`, `clojure.core/try`, `clojure.core/when`, `clojure.java.io/file`, `clojure.string/replace`, `taoensso.trove/log!`

---

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
