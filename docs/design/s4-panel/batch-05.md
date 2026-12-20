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

### 1. bb-mcp-server.protocol.errors/format-error-data

Defined in `src/bb_mcp_server/protocol/errors.clj`:

```clojure
(defn format-error-data
  "Format error data for JSON-RPC error response.

  Ensures consistent structure and includes available context.

  Args:
    error-info - Map with error details (:type, :tool, :cause, etc.)

  Returns: Map suitable for :data field of JSON-RPC error"
  [error-info]
  (let [{:keys [type tool cause validation-errors arguments
                expected actual exception]} error-info]
    (cond-> {}
            type (assoc :type type)
            tool (assoc :tool tool)
            cause (assoc :cause cause)
            validation-errors (assoc :validation-errors validation-errors)
            arguments (assoc :arguments arguments)
            expected (assoc :expected expected)
            actual (assoc :actual actual)
            exception (assoc :trace (simplify-stack-trace exception)))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.protocol.errors/simplify-stack-trace` in `src/bb_mcp_server/protocol/errors.clj`:

```clojure
(defn simplify-stack-trace
  "Extract simplified stack trace from exception.

  Filters to bb_mcp_server frames and takes top N.

  Args:
    e     - Exception
    limit - Max frames to return (default 5)

  Returns: Vector of strings like [\"ns.name:42\" ...]"
  ([^Throwable e] (simplify-stack-trace e 5))
  ([^Throwable e limit]
   (when e
     (->> (.getStackTrace e)
          (filter #(str/starts-with? (.getClassName ^StackTraceElement %) "bb_mcp_server"))
          (take limit)
          (mapv #(str (str/replace (.getClassName ^StackTraceElement %) "_" "-")
                      ":" (.getLineNumber ^StackTraceElement %)))))))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->`, `clojure.core/->>`, `clojure.core/.`, `clojure.core/assoc`, `clojure.core/cond->`, `clojure.core/filter`, `clojure.core/fn*`, `clojure.core/if`, `clojure.core/let`, `clojure.core/mapv`, `clojure.core/str`, `clojure.core/take`, `clojure.core/when`, `clojure.string/replace`, `clojure.string/starts-with?`

---

### 2. code-browser.core/!rescan-locks

Defined in `modules/code-browser-v2/src/code_browser/core.clj`:

```clojure
(defonce ^{:doc "Per-file locks to serialize concurrent rescans of the same file.
   Prevents race conditions where parallel retract/transact operations
   on the same file path interleave and produce empty results."}
 !rescan-locks
         (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`

---

### 3. mcp-nrepl.client.socket-connection/connect

Defined in `modules/mcp-nrepl/src/mcp_nrepl/client/socket_connection.clj`:

```clojure
(defn connect
  "Connect to nREPL server and return connection map with unified state tracking"
  [host port]
  (let [socket (Socket. host port)
        out (.getOutputStream socket)
        in (PushbackInputStream. (.getInputStream socket))
        ;; Register connection in unified state management
        conn-id (conn-state/register-connection! host port socket)
        conn {:socket socket
              :out out
              :in in
              :host host
              :port port
              :id conn-id
              :created-at (System/currentTimeMillis)
              :status :connected}]
    (log/log! {:level :info
               :id ::socket-connected
               :msg "Socket connected"
               :data {:host host :port port :connection-id conn-id}})
    conn))
```

Project functions it calls, directly or indirectly (source):

`mcp-nrepl.state.connection/register-connection!` in `modules/mcp-nrepl/src/mcp_nrepl/state/connection.clj`:

```clojure
(defn register-connection!
  "Register a new connection with human-readable ID and set as active.
   Returns the connection ID."
  [hostname port socket]
  (let [conn-id (generate-human-readable-connection-id hostname port)
        resolved-ip (resolve-ip-address hostname)
        connection-data {:connection-id conn-id
                         :hostname hostname
                         :resolved-ip resolved-ip
                         :port port
                         :socket socket
                         :status :connected
                         :created-at (System/currentTimeMillis)
                         :closed-at nil
                         :error nil}]
    (swap! connection-state
           (fn [state]
             (-> state
                 (assoc-in [:connections conn-id] connection-data)
                 (assoc :active-connection conn-id)
                 (update :connection-counter inc))))
    (log/log! {:level :info
               :id ::connection-registered
               :msg "Registered nREPL connection"
               :data {:connection-id conn-id :hostname hostname :port port :resolved-ip resolved-ip}})
    conn-id))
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

`mcp-nrepl.state.connection/generate-human-readable-connection-id` in `modules/mcp-nrepl/src/mcp_nrepl/state/connection.clj`:

```clojure
(defn generate-human-readable-connection-id
  "Generate human-readable connection ID in format: IP:port-UUIDv7
   Example: 192.168.1.10:7890-01234567-abcd-89ef-ghij-klmnopqrstuv"
  [hostname port]
  (let [resolved-ip (resolve-ip-address hostname)
        uuid-suffix (str (uuidv7/uuidv7))]
    (str resolved-ip ":" port "-" uuid-suffix)))
```

`mcp-nrepl.state.connection/resolve-ip-address` in `modules/mcp-nrepl/src/mcp_nrepl/state/connection.clj`:

```clojure
(defn resolve-ip-address
  "Resolve hostname to actual IP address for human-readable connection IDs.
   Converts 'localhost' to actual local IP address."
  [hostname]
  (try
   (if (= "localhost" hostname)
      ;; Get actual local IP address instead of 127.0.0.1
     (let [local-host (InetAddress/getLocalHost)]
       (.getHostAddress local-host))
      ;; Resolve other hostnames to IP
     (let [inet-addr (InetAddress/getByName hostname)]
       (.getHostAddress inet-addr)))
   (catch Exception e
      ;; Fallback to original hostname if resolution fails
          (log/log! {:level :warn
                     :id ::ip-resolution-failed
                     :msg "IP resolution failed, using hostname"
                     :data {:hostname hostname :error (.getMessage e)}})
          hostname)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/assoc`, `clojure.core/assoc-in`, `clojure.core/atom`, `clojure.core/fn`, `clojure.core/if`, `clojure.core/inc`, `clojure.core/let`, `clojure.core/str`, `clojure.core/swap!`, `clojure.core/try`, `clojure.core/update`, `com.github.franks42.uuidv7.core/uuidv7`, `taoensso.trove/log!`

---

### 4. clojure-lsp-cli/resolve-server

Defined in `scripts/clojure_lsp_cli.clj`:

```clojure
(defn resolve-server
  "Resolve server from options: --port > --mcp > auto-detect"
  [{:keys [port mcp]}]
  (cond
    port port
    mcp (or (client/find-port-by-nickname mcp)
            (throw (ex-info "Server not found" {:nickname mcp})))
    :else (let [servers (client/find-any-ports)]
            (cond
              (= 1 (count servers)) (:port (first servers))
              (empty? servers) (throw (ex-info "No MCP servers running. Start one with: bb server --http" {}))
              :else (throw (ex-info "Multiple servers running, specify --mcp or --port"
                                    {:servers (mapv :nickname servers)}))))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.mcp-client/find-any-ports` in `src/bb_mcp_server/mcp_client.clj`:

```clojure
(defn find-any-ports
  "Find all running servers and their ports"
  []
  (let [dir (io/file (ports-dir))]
    (when (.exists dir)
      (->> (.listFiles dir)
           (filter #(.isFile %))
           (filter #(str/ends-with? (.getName %) ".json"))
           (mapcat (fn [f]
                     (try
                      (let [content (slurp f)
                            data (json/parse-string content true)
                            nickname (str/replace (.getName f) ".json" "")]
                        [{:nickname nickname
                          :port (or (get-in data [:ports :mcp-http]) (:port data))
                          :data data}])
                      (catch Exception _
                             []))))))))
```

`bb-mcp-server.mcp-client/find-port-by-nickname` in `src/bb_mcp_server/mcp_client.clj`:

```clojure
(defn find-port-by-nickname
  "Find the port number for a server by nickname"
  [nickname]
  (let [port-file (io/file (ports-dir) (str nickname ".json"))]
    (when (.exists port-file)
      (try
       (let [content (slurp port-file)
             data (json/parse-string content true)]
         (or (get-in data [:ports :mcp-http])
             (:port data)))
       (catch Exception _
              nil)))))
```

`bb-mcp-server.mcp-client/ports-dir` in `src/bb_mcp_server/mcp_client.clj`:

```clojure
(defn ports-dir
  "Get the ports directory path. Public for testing override."
  []
  ".ports")
```

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/->>`, `clojure.core/.`, `clojure.core/=`, `clojure.core/cond`, `clojure.core/count`, `clojure.core/empty?`, `clojure.core/ex-info`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get-in`, `clojure.core/let`, `clojure.core/mapcat`, `clojure.core/mapv`, `clojure.core/or`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/when`, `clojure.java.io/file`, `clojure.string/ends-with?`, `clojure.string/replace`

---

### 5. message-bus.teams/get-team

Defined in `modules/message-bus/src/message_bus/teams.clj`:

```clojure
(defn get-team
  "Get a team by ID.

   Arguments:
     team-id - Team identifier keyword

   Returns:
     Team map or nil if not found."
  [team-id]
  (get @teams team-id))
```

Project functions it calls, directly or indirectly (source):

`message-bus.teams/teams` in `modules/message-bus/src/message_bus/teams.clj`:

```clojure
(defonce ^:private teams (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/deref`, `clojure.core/get`

---

### 6. bb-mcp-server.registry/list-tools-for-module

Defined in `src/bb_mcp_server/registry.clj`:

```clojure
(defn list-tools-for-module
  "Get tool definitions for a specific module.

  Args:
    module-name - String name of module

  Returns: Sequence of tool definitions belonging to the module"
  [module-name]
  (->> @registry
       vals
       (filter #(= module-name (:module %)))
       (map #(select-keys % [:name :description :inputSchema :module :transports]))
       (sort-by :name)))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.registry/registry` in `src/bb_mcp_server/registry.clj`:

```clojure
(defonce ^{:doc "Global tool registry. Map of tool-name -> tool-record"}
 registry
         (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->>`, `clojure.core/=`, `clojure.core/atom`, `clojure.core/deref`, `clojure.core/filter`, `clojure.core/fn*`, `clojure.core/map`, `clojure.core/select-keys`, `clojure.core/sort-by`, `clojure.core/vals`

---

### 7. claude-subprocess.process/process-alive?

Defined in `modules/claude-subprocess-provider/src/claude_subprocess/process.clj`:

```clojure
(defn process-alive?
  "Check if process is still running."
  [proc-map]
  (and @(:alive? proc-map)
       (.isAlive (:proc (:process proc-map)))))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/and`, `clojure.core/deref`

---

### 8. mcp-nrepl.state.results/ensure-connection-result-queue!

Defined in `modules/mcp-nrepl/src/mcp_nrepl/state/results.clj`:

```clojure
(defn ensure-connection-result-queue!
  "Ensure a result queue exists for the given connection-id.
   Creates an empty queue structure if it doesn't exist."
  [connection-id]
  (swap! connection-result-queues
         (fn [queues]
           (if (contains? queues connection-id)
             queues
             (assoc queues connection-id
                    {:result-promises {}
                     :completed-results {}
                     :error-results {}}))))
  connection-id)
```

Project functions it calls, directly or indirectly (source):

`mcp-nrepl.state.results/connection-result-queues` in `modules/mcp-nrepl/src/mcp_nrepl/state/results.clj`:

```clojure
(def connection-result-queues
     "Per-connection result queues for async nREPL responses.
   
   Structure:
   {connection-id {:result-promises {}      ; Map of message-id -> promise
                   :completed-results {}    ; Map of message-id -> {:result data}
                   :error-results {}}       ; Map of message-id -> {:error data}
    ...}"
     (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/contains?`, `clojure.core/fn`, `clojure.core/if`, `clojure.core/swap!`

---

### 9. rest-api.core/create-rest-router

Defined in `modules/rest-api/src/rest_api/core.clj`:

```clojure
(def create-rest-router
     "Create a router for REST API endpoints.
   See rest-api.handlers/create-rest-router for details."
     handlers/create-rest-router)
```

Project functions it calls, directly or indirectly (source):

`rest-api.handlers/create-rest-router` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn create-rest-router
  "Create a router for REST API endpoints.

   Arguments:
     config - Map with:
       :list-tools-fn            - (fn [transport]) -> seq of tool definitions (for docs/OpenAPI)
       :get-handler-fn           - (fn [name]) -> handler fn or nil
       :list-modules-fn          - (fn []) -> seq of module names
       :list-tools-for-module-fn - (fn [module-name]) -> seq of tool definitions
       :get-tool-in-module-fn    - (fn [module-name tool-name]) -> tool or nil
       :server-info-fn           - (fn []) -> server info map (optional)
       :openapi-opts             - Optional OpenAPI config (server-url, title, etc.)

   Returns:
     Function (fn [request]) -> response or nil
     Returns nil if request doesn't match /api/* path"
  [{:keys [list-tools-fn
           list-modules-fn list-tools-for-module-fn get-tool-in-module-fn
           server-info-fn openapi-opts]}]
  (fn [request]
    (let [uri (:uri request)
          method (:request-method request)]

      (cond
        ;; GET /api/docs - HTML documentation
        (and (= uri "/api/docs") (= method :get))
        (handle-docs request list-tools-fn openapi-opts)

        ;; GET /api/openapi.json - OpenAPI specification
        (and (= uri "/api/openapi.json") (= method :get))
        (handle-openapi request list-tools-fn openapi-opts)

        ;; GET /api/server - server info for introspection
        (and (= uri "/api/server") (= method :get) server-info-fn)
        (handle-server-info request server-info-fn)

        ;; =================================================================
        ;; Module-based routes
        ;; =================================================================

        ;; GET /api/modules - list all modules
        (and (= uri "/api/modules") (= method :get))
        (handle-list-modules request list-modules-fn)

        ;; GET /api/modules/:module/tools - list module tools
        (and (re-matches #"/api/modules/[^/]+/tools" uri) (= method :get))
        (when-let [module (extract-module-name uri)]
                  (handle-list-module-tools request module list-tools-for-module-fn))

        ;; POST /api/modules/:module/tools/:name - call a tool in module
        (and (re-matches #"/api/modules/[^/]+/tools/[^/]+" uri) (= method :post))
        (when-let [{:keys [module tool]} (extract-module-tool uri)]
                  (handle-call-module-tool request module tool get-tool-in-module-fn))

        ;; GET /api/modules/:module/tools/:name - get tool metadata in module
        (and (re-matches #"/api/modules/[^/]+/tools/[^/]+" uri) (= method :get))
        (when-let [{:keys [module tool]} (extract-module-tool uri)]
                  (handle-get-module-tool request module tool get-tool-in-module-fn))

        ;; =================================================================
        ;; Common routes
        ;; =================================================================

        ;; OPTIONS for CORS preflight
        (and (re-matches #"/api/.*" uri) (= method :options))
        {:status 204
         :headers {"Access-Control-Allow-Origin" "*"
                   "Access-Control-Allow-Methods" "GET, POST, OPTIONS"
                   "Access-Control-Allow-Headers" "Content-Type, Accept"
                   "Access-Control-Max-Age" "86400"}
         :body ""}

        ;; Method not allowed for known paths
        (= uri "/api/modules")
        (method-not-allowed-response "GET, OPTIONS")

        (re-matches #"/api/modules/[^/]+/tools" uri)
        (method-not-allowed-response "GET, OPTIONS")

        (re-matches #"/api/modules/[^/]+/tools/[^/]+" uri)
        (method-not-allowed-response "GET, POST, OPTIONS")

        ;; Not an API path - return nil to let other handlers try
        :else
        nil))))
```

`rest-api.handlers/extract-module-name` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn- extract-module-name
  "Extract module name from URI path.

   /api/modules/nrepl/tools/... -> 'nrepl'"
  [uri]
  (when-let [[_ module] (re-matches #"/api/modules/([^/]+)(?:/.*|$)" uri)]
            module))
```

`rest-api.handlers/extract-module-tool` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn- extract-module-tool
  "Extract module and tool name from URI path.

   /api/modules/nrepl/tools/nrepl-eval -> {:module 'nrepl', :tool 'nrepl-eval'}"
  [uri]
  (when-let [[_ module tool] (re-matches #"/api/modules/([^/]+)/tools/([^/]+)" uri)]
            {:module module :tool tool}))
```

`rest-api.handlers/handle-call-module-tool` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn handle-call-module-tool
  "Handle POST /api/modules/:module/tools/:name - call a tool.

   Arguments:
     request                  - Ring request
     module-name              - Name of module
     tool-name                - Short name of tool (from URL)
     get-tool-in-module-fn   - Function to get tool by module and short name

   Returns:
     Ring response with tool result or error"
  [request module-name tool-name get-tool-in-module-fn]
  (log/log! {:level :info
             :id    ::call-module-tool
             :msg   "Calling tool via module REST"
             :data  {:module module-name :tool-name tool-name}})

  ;; Get the tool (includes handler) by module + short name
  (if-let [tool (get-tool-in-module-fn module-name tool-name)]
    ;; Parse body
          (let [[params error] (parse-json-body request)]
            (if error
              (bad-request-response error)

        ;; Call handler from tool record
              (if-let [handler (:handler tool)]
                      (try
                       (let [result (handler params)]
                         (log/log! {:level :info
                                    :id    ::module-tool-success
                                    :msg   "Module tool call succeeded"
                                    :data  {:module module-name :tool-name tool-name}})
                         (created-response {:result result
                                            :module module-name
                                            :tool tool-name}))
                       (catch Exception e
                              (log/log! {:level :error
                                         :id    ::module-tool-error
                                         :msg   "Module tool call failed"
                                         :data  {:module module-name
                                                 :tool-name tool-name
                                                 :error (.getMessage e)}})
                              (internal-error-response
                               "Tool execution failed"
                               {:module module-name
                                :tool tool-name
                                :message (.getMessage e)})))
                      (internal-error-response "Tool handler not found"))))

    ;; Tool not found
          (not-found-response (str "Tool '" tool-name "' not found in module '" module-name "'"))))
```

`rest-api.handlers/handle-docs` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn handle-docs
  "Handle GET /api/docs - return HTML documentation page.

   Arguments:
     request       - Ring request
     list-tools-fn - Function to list tools for :rest transport
     opts          - Options (title, server-url, etc.)

   Returns:
     Ring response with HTML documentation"
  [_request list-tools-fn opts]
  (log/log! {:level :debug
             :id    ::docs-html
             :msg   "Generating HTML documentation"})
  (let [tools (list-tools-fn :rest)
        html (docs/generate-html tools opts)]
    {:status 200
     :headers {"Content-Type" "text/html; charset=utf-8"}
     :body html}))
```

`rest-api.handlers/handle-get-module-tool` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn handle-get-module-tool
  "Handle GET /api/modules/:module/tools/:name - get tool metadata.

   Arguments:
     request                  - Ring request
     module-name              - Name of module
     tool-name                - Name of tool
     get-tool-in-module-fn   - Function to get tool by module and name

   Returns:
     Ring response with tool info or 404"
  [_request module-name tool-name get-tool-in-module-fn]
  (log/log! {:level :debug
             :id    ::get-module-tool
             :msg   "Getting module tool metadata"
             :data  {:module module-name :tool-name tool-name}})
  (if-let [tool (get-tool-in-module-fn module-name tool-name)]
          (success-response (tool-to-rest-format
                             (select-keys tool [:name :description :inputSchema :module])))
          (not-found-response (str "Tool '" tool-name "' not found in module '" module-name "'"))))
```

`rest-api.handlers/handle-list-module-tools` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn handle-list-module-tools
  "Handle GET /api/modules/:module/tools - list tools for a module.

   Arguments:
     request                      - Ring request
     module-name                  - Name of module
     list-tools-for-module-fn    - Function to list tools for a module

   Returns:
     Ring response with tool list or 404"
  [_request module-name list-tools-for-module-fn]
  (log/log! {:level :debug
             :id    ::list-module-tools
             :msg   "Listing module tools"
             :data  {:module module-name}})
  (let [tools (list-tools-for-module-fn module-name)]
    (if (empty? tools)
      (not-found-response (str "Module '" module-name "' not found or has no tools"))
      (success-response {:module module-name
                         :tools (map tool-to-rest-format tools)
                         :count (count tools)}))))
```

`rest-api.handlers/handle-list-modules` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn handle-list-modules
  "Handle GET /api/modules - list all modules.

   Arguments:
     request          - Ring request
     list-modules-fn  - Function to list all module names

   Returns:
     Ring response with module list"
  [_request list-modules-fn]
  (log/log! {:level :debug
             :id    ::list-modules
             :msg   "Listing modules"})
  (let [modules (list-modules-fn)]
    (success-response {:modules (map (fn [m] {:name m :href (str "/api/modules/" m "/tools")})
                                     modules)
                       :count (count modules)})))
```

`rest-api.handlers/handle-openapi` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn handle-openapi
  "Handle GET /api/openapi.json - return OpenAPI specification.

   Arguments:
     request       - Ring request
     list-tools-fn - Function to list tools for :rest transport
     opts          - OpenAPI generation options (server-url, etc.)

   Returns:
     Ring response with OpenAPI JSON"
  [_request list-tools-fn opts]
  (log/log! {:level :debug
             :id    ::openapi-spec
             :msg   "Generating OpenAPI specification"})
  (let [tools (list-tools-fn :rest)
        spec (openapi/generate-spec tools opts)]
    (success-response spec)))
```

`rest-api.handlers/bad-request-response` in `modules/rest-api/src/rest_api/handlers.clj`:

```clojure
(defn- bad-request-response
  "Create bad request response (400)."
  [message & [details]]
  (json-response 400 (cond-> {:error "Bad Request"
                              :message message}
                             details (assoc :details details))))
```

More project functions it calls (source left out for space): `rest-api.handlers/handle-server-info`, `rest-api.handlers/method-not-allowed-response`, `http-core.util/generate-json`, `rest-api.docs/generate-html`, `rest-api.handlers/created-response`, `rest-api.handlers/internal-error-response`, `rest-api.handlers/not-found-response`, `rest-api.handlers/parse-json-body`, `rest-api.handlers/success-response`, `rest-api.handlers/tool-to-rest-format`, `rest-api.openapi/generate-spec`, `http-core.util/parse-json`, `rest-api.docs/escape-html`, `rest-api.docs/group-by-module`, `rest-api.docs/module-section-html`, `rest-api.docs/module-toc-html`, `rest-api.handlers/json-response`, `rest-api.openapi/openapi-version`, `rest-api.openapi/tool-to-path-item`, `rest-api.docs/tool-card-html`, `rest-api.openapi/json-schema-to-openapi`, `rest-api.docs/schema-to-html`

Library functions it calls, directly or through the project functions above: `cheshire.core/generate-string`, `cheshire.core/parse-string`, `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/cond`, `clojure.core/cond->`, `clojure.core/count`, `clojure.core/empty?`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/for`, `clojure.core/group-by`, `clojure.core/identity`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/instance?`, `clojure.core/into`, `clojure.core/let`, `clojure.core/map`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/or`, `clojure.core/re-matches`, `clojure.core/select-keys`, `clojure.core/seq`, `clojure.core/sequential?`, `clojure.core/slurp`, `clojure.core/sorted-map`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/try`, `clojure.core/type`, `clojure.core/vec`, `clojure.core/vector?`, `clojure.core/when`, `clojure.core/when-let`, `clojure.string/join`, `clojure.string/replace`, `taoensso.trove/log!`

---

### 10. bb-mcp-server.modules.clojure-lsp.jsonrpc/read-message!

Defined in `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/jsonrpc.clj`:

```clojure
(defn read-message!
  "Read a JSON-RPC message from input stream.
   Parses Content-Length header and reads exact byte count.
   Returns parsed JSON map, nil on EOF, or {:parse-error ...} on JSON error."
  [^java.io.BufferedReader in]
  (loop [headers {}]
        (let [line (.readLine in)]
          (cond
        ;; EOF
            (nil? line)
            nil

        ;; Empty line = end of headers, read body
            (str/blank? line)
            (when-let [len-str (get headers "Content-Length")]
                      (let [len (parse-long len-str)
                            buf (char-array len)
                            ;; IMPORTANT: BufferedReader.read() may return fewer chars than requested!
                            ;; Must loop until all chars are read, especially for responses > 64KB
                            ;; (macOS pipe buffer size is 64KB)
                            _ (loop [offset 0]
                                    (when (< offset len)
                                      (let [n (.read in buf offset (- len offset))]
                                        (when (pos? n)
                                          (recur (+ offset n))))))
                            body (String. buf)]
                        (try
                         (json/parse-string body true)
                         (catch Exception e
                                (log/log! {:level :error
                                           :id ::parse-error
                                           :msg "JSON parse failed"
                                           :data {:error (.getMessage e)
                                                  :length len
                                                  :preview (subs body 0 (min 200 (count body)))}})
                                {:parse-error {:message (.getMessage e)
                                               :length len
                                               :preview (subs body 0 (min 200 (count body)))}}))))

        ;; Parse header line
            :else
            (let [[k v] (str/split line #": " 2)]
              (recur (assoc headers k v)))))))
```

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/+`, `clojure.core/-`, `clojure.core/.`, `clojure.core/<`, `clojure.core/assoc`, `clojure.core/char-array`, `clojure.core/cond`, `clojure.core/count`, `clojure.core/get`, `clojure.core/let`, `clojure.core/loop`, `clojure.core/min`, `clojure.core/nil?`, `clojure.core/parse-long`, `clojure.core/pos?`, `clojure.core/recur`, `clojure.core/subs`, `clojure.core/try`, `clojure.core/when`, `clojure.core/when-let`, `clojure.string/blank?`, `clojure.string/split`, `taoensso.trove/log!`

---

### 11. datalevin-pod.core/get-schema

Defined in `modules/datalevin-pod/src/datalevin_pod/core.clj`:

```clojure
(defn get-schema
  "Get all user-defined attributes in the database."
  []
  (when-let [schema-fn (d-fn "schema")]
            (schema-fn @conn)))
```

Project functions it calls, directly or indirectly (source):

`datalevin-pod.core/conn` in `modules/datalevin-pod/src/datalevin_pod/core.clj`:

```clojure
(defonce ^:private conn (atom nil))
```

`datalevin-pod.core/d-fn` in `modules/datalevin-pod/src/datalevin_pod/core.clj`:

```clojure
(defn- d-fn
  "Get a function from the datalevin namespace."
  [fn-name]
  (when @d-ns
    (ns-resolve @d-ns (symbol fn-name))))
```

`datalevin-pod.core/d-ns` in `modules/datalevin-pod/src/datalevin_pod/core.clj`:

```clojure
(defonce ^:private d-ns (atom nil))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/deref`, `clojure.core/ns-resolve`, `clojure.core/symbol`, `clojure.core/when`, `clojure.core/when-let`

---

### 12. script.scripts.statechart-validate/print-result

Defined in `scripts/statechart_validate.clj`:

```clojure
(defn- print-result
  "Print the full validation result."
  [var-name result]
  (let [{:keys [errors warnings info conventions summary graph]} result
        pass? (zero? (:errors summary))]
    (println (str (colorize bold "Validating: ") var-name))
    (println (str "Machine: " (:id graph)
                  " (" (:states summary) " states, "
                  (:edges summary) " edges)"))

    (print-graph graph)

    (print-issues "Errors" red errors)
    (print-issues "Warnings" yellow warnings)
    (print-issues "Conventions" magenta conventions)
    (print-issues "Info" blue info)

    (println)
    (if pass?
      (println (colorize green
                         (str "Validation: PASS ("
                              (:errors summary) " errors, "
                              (:warnings summary) " warnings, "
                              (:conventions summary) " conventions)")))
      (println (colorize red
                         (str "Validation: FAIL ("
                              (:errors summary) " error"
                              (when (not= 1 (:errors summary)) "s")
                              ", "
                              (:warnings summary) " warning"
                              (when (not= 1 (:warnings summary)) "s")
                              ")"))))

    (when-not pass?
      (System/exit 1))))
```

Project functions it calls, directly or indirectly (source):

`script.scripts.statechart-validate/blue` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private blue "\u001b[34m")
```

`script.scripts.statechart-validate/bold` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private bold "\u001b[1m")
```

`script.scripts.statechart-validate/colorize` in `scripts/statechart_validate.clj`:

```clojure
(defn- colorize
  "Apply ANSI color to text."
  [color text]
  (str color text reset))
```

`script.scripts.statechart-validate/green` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private green "\u001b[32m")
```

`script.scripts.statechart-validate/magenta` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private magenta "\u001b[35m")
```

`script.scripts.statechart-validate/print-graph` in `scripts/statechart_validate.clj`:

```clojure
(defn- print-graph
  "Print the transition graph."
  [{:keys [edges]}]
  (println)
  (println (colorize bold "Graph:"))
  (doseq [edge (sort-by (juxt :source :event) edges)]
         (println (format-edge edge))))
```

`script.scripts.statechart-validate/print-issues` in `scripts/statechart_validate.clj`:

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

`script.scripts.statechart-validate/red` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private red "\u001b[31m")
```

`script.scripts.statechart-validate/yellow` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private yellow "\u001b[33m")
```

`script.scripts.statechart-validate/format-edge` in `scripts/statechart_validate.clj`:

```clojure
(defn- format-edge
  "Format a single edge for display."
  [{:keys [source target event]}]
  (let [src-str  (str source)
        evt-str  (str event)
        pad-src  (apply str (repeat (max 0 (- 12 (count src-str))) " "))
        pad-evt  (apply str (repeat (max 0 (- 12 (count evt-str))) " "))]
    (str "  " src-str pad-src " --" evt-str pad-evt "--> " target)))
```

`script.scripts.statechart-validate/reset` in `scripts/statechart_validate.clj`:

```clojure
(def ^:private reset "\u001b[0m")
```

Library functions it calls, directly or through the project functions above: `clojure.core/-`, `clojure.core/apply`, `clojure.core/count`, `clojure.core/doseq`, `clojure.core/if`, `clojure.core/juxt`, `clojure.core/let`, `clojure.core/max`, `clojure.core/name`, `clojure.core/not=`, `clojure.core/println`, `clojure.core/repeat`, `clojure.core/seq`, `clojure.core/sort-by`, `clojure.core/str`, `clojure.core/when`, `clojure.core/when-not`, `clojure.core/zero?`

---

### 13. code-browser.sources.directory/clojure-file?

Defined in `modules/code-browser-v2/src/code_browser/sources/directory.clj`:

```clojure
(defn- clojure-file?
  "Return true if the path has a Clojure-related extension."
  [path]
  (let [p (str path)]
    (some #(str/ends-with? p %) clojure-extensions)))
```

Project functions it calls, directly or indirectly (source):

`code-browser.sources.directory/clojure-extensions` in `modules/code-browser-v2/src/code_browser/sources/directory.clj`:

```clojure
(def ^:private clojure-extensions
     "File extensions to watch for changes."
     #{".clj" ".cljs" ".cljc" ".edn"})
```

Library functions it calls, directly or through the project functions above: `clojure.core/fn*`, `clojure.core/let`, `clojure.core/some`, `clojure.core/str`, `clojure.string/ends-with?`

---

### 14. clojure-lsp-cli/output-value

Defined in `scripts/clojure_lsp_cli.clj`:

```clojure
(defn output-value
  "Output a value as EDN (default) or JSON."
  [value json?]
  (if json?
    (println (json/generate-string value {:pretty true}))
    (pp/pprint value)))
```

Library functions it calls, directly or through the project functions above: `cheshire.core/generate-string`, `clojure.core/if`, `clojure.core/println`, `clojure.pprint/pprint`

---

### 15. nrepl-proxy-server.server/delete-port-file!

Defined in `modules/nrepl-proxy-server/src/nrepl_proxy_server/server.clj`:

```clojure
(defn- delete-port-file!
  "Delete port file."
  [port-file]
  (when (.exists (io/file port-file))
    (.delete (io/file port-file))
    (log/log! {:level :debug
               :id ::port-file-deleted
               :msg "Port file deleted"
               :data {:port-file port-file}})))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/when`, `clojure.java.io/file`, `taoensso.trove/log!`

---

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
