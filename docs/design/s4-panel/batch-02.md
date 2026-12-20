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

### 1. bb-mcp-server.port-registry/process-alive?

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn process-alive?
  "Check if a process with given PID is alive."
  [pid]
  (try
   (let [handle (java.lang.ProcessHandle/of pid)]
     (and (.isPresent handle)
          (.isAlive (.get handle))))
   (catch Exception _
          false)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/and`, `clojure.core/let`, `clojure.core/try`

---

### 2. bb-mcp-server.port-registry/read-port-file

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn read-port-file
  "Read port file for a nickname. Returns nil if not found."
  ([]
   (read-port-file default-nickname))
  ([nickname]
   (let [path (port-file-path nickname)]
     (when (.exists (io/file path))
       (try
        (json/parse-string (slurp path) true)
        (catch Exception e
               (log/log! {:level :warn
                          :id ::port-file-read-error
                          :msg "Failed to read port file"
                          :data {:path path :error (.getMessage e)}})
               nil))))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

`bb-mcp-server.port-registry/port-file-path` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn port-file-path
  "Get path to port file for a nickname."
  [nickname]
  (str ports-dir "/" (or nickname default-nickname) ".json"))
```

`bb-mcp-server.port-registry/ports-dir` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/.`, `clojure.core/let`, `clojure.core/or`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/try`, `clojure.core/when`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 3. bb-mcp-server.port-registry/register-port!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn register-port!
  "Register a service port. Called by modules during startup.

   service-key - keyword like :mcp-http, :nrepl-server, :http-server
   port        - port number (integer)"
  [service-key port]
  (when port
    (swap! !registry assoc service-key port)
    (log/log! {:level :debug
               :id ::port-registered
               :msg "Port registered"
               :data {:service service-key :port port}})))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!registry` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !registry (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/swap!`, `clojure.core/when`, `taoensso.trove/log!`

---

### 4. bb-mcp-server.port-registry/set-instance-info!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn set-instance-info!
  "Set instance metadata. Called once during startup."
  [{:keys [nickname config]}]
  (reset! !instance-info
          {:nickname (or nickname default-nickname)
           :config config
           :pid (.pid (java.lang.ProcessHandle/current))}))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!instance-info` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !instance-info (atom nil))
```

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/atom`, `clojure.core/or`, `clojure.core/reset!`

---

### 5. bb-mcp-server.port-registry/unregister-port!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn unregister-port!
  "Unregister a service port. Called by modules during shutdown."
  [service-key]
  (swap! !registry dissoc service-key)
  (log/log! {:level :debug
             :id ::port-unregistered
             :msg "Port unregistered"
             :data {:service service-key}}))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!registry` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !registry (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/dissoc`, `clojure.core/swap!`, `taoensso.trove/log!`

---

### 6. bb-mcp-server.port-registry/validate-port-file!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn validate-port-file!
  "Check if port file's PID is still alive. Delete if stale.
   Returns true if valid, false if stale (and deleted)."
  ([]
   (validate-port-file! default-nickname))
  ([nickname]
   (if-let [data (read-port-file nickname)]
           (if (process-alive? (:pid data))
             true
             (do
              (log/log! {:level :warn
                         :id ::stale-port-file
                         :msg "Stale port file detected (PID not running), deleting"
                         :data {:nickname nickname :pid (:pid data)}})
              (delete-port-file! nickname)
              false))
     ;; No file exists
           false)))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

`bb-mcp-server.port-registry/delete-port-file!` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn delete-port-file!
  "Delete port file for a nickname."
  ([]
   (delete-port-file! default-nickname))
  ([nickname]
   (let [path (port-file-path nickname)
         file (io/file path)]
     (when (.exists file)
       (.delete file)
       (log/log! {:level :info
                  :id ::port-file-deleted
                  :msg "Port file deleted"
                  :data {:path path}})))))
```

`bb-mcp-server.port-registry/process-alive?` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn process-alive?
  "Check if a process with given PID is alive."
  [pid]
  (try
   (let [handle (java.lang.ProcessHandle/of pid)]
     (and (.isPresent handle)
          (.isAlive (.get handle))))
   (catch Exception _
          false)))
```

`bb-mcp-server.port-registry/read-port-file` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn read-port-file
  "Read port file for a nickname. Returns nil if not found."
  ([]
   (read-port-file default-nickname))
  ([nickname]
   (let [path (port-file-path nickname)]
     (when (.exists (io/file path))
       (try
        (json/parse-string (slurp path) true)
        (catch Exception e
               (log/log! {:level :warn
                          :id ::port-file-read-error
                          :msg "Failed to read port file"
                          :data {:path path :error (.getMessage e)}})
               nil))))))
```

`bb-mcp-server.port-registry/port-file-path` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn port-file-path
  "Get path to port file for a nickname."
  [nickname]
  (str ports-dir "/" (or nickname default-nickname) ".json"))
```

`bb-mcp-server.port-registry/ports-dir` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/.`, `clojure.core/and`, `clojure.core/do`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/let`, `clojure.core/or`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/try`, `clojure.core/when`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 7. bb-mcp-server.port-registry/write-port-file!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn write-port-file!
  "Write unified port file with all registered ports.
   Should be called after all modules have initialized."
  []
  (ensure-ports-dir!)
  (let [{:keys [nickname config pid]} @!instance-info
        nickname (or nickname default-nickname)
        ports @!registry
        data {:pid pid
              :nickname nickname
              :config config
              :timestamp (str (Instant/now))
              :ports (into {} (map (fn [[k v]] [(name k) v]) ports))}
        path (port-file-path nickname)]
    (spit path (json/generate-string data {:pretty true}))
    (log/log! {:level :info
               :id ::port-file-written
               :msg "Port file written"
               :data {:path path :ports (keys ports)}})
    path))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!instance-info` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !instance-info (atom nil))
```

`bb-mcp-server.port-registry/!registry` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !registry (atom {}))
```

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

`bb-mcp-server.port-registry/ensure-ports-dir!` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn- ensure-ports-dir!
  "Ensure .ports directory exists."
  []
  (let [dir (io/file ports-dir)]
    (when-not (.exists dir)
      (.mkdirs dir))))
```

`bb-mcp-server.port-registry/port-file-path` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn port-file-path
  "Get path to port file for a nickname."
  [nickname]
  (str ports-dir "/" (or nickname default-nickname) ".json"))
```

`bb-mcp-server.port-registry/ports-dir` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

Library functions it calls, directly or through the project functions above: `cheshire.core/generate-string`, `clojure.core/.`, `clojure.core/atom`, `clojure.core/deref`, `clojure.core/fn`, `clojure.core/into`, `clojure.core/keys`, `clojure.core/let`, `clojure.core/map`, `clojure.core/name`, `clojure.core/or`, `clojure.core/spit`, `clojure.core/str`, `clojure.core/when-not`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 8. signet.vault/hmac

Defined in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc hmac
  "INTERNAL: HMAC-SHA-256 tag (public bytes) of data under h's key (a key
   commitment, a derived kid, a MAC). Impure: reads the vault.
   Throws ::not-a-handle, ::unknown-vault, ::destroyed-key."
  [h data]
  (run-op h "hmac" (fn [p kid] (-hmac p kid data))))
```

Project functions it calls, directly or indirectly (source):

`signet.vault/-hmac` in `src/signet/vault.cljc`:

```clojure
(-hmac [p kid data] "HMAC-SHA-256 tag (public) of data under kid's key.")
```

`signet.vault/run-op` in `src/signet/vault.cljc`:

```clojure
(defn- run-op
  "(f provider kid) for h's key, holding its vault's gate for reading, after
   noting the use (auto-lock; not for a temporary or internal entry). Impure: reads the vault, and what f does.
   Throws ::not-a-handle, and what provider-of and f throw."
  [h what f]
  (check-handle h what)
  (let [v (vault (:vault h))]
    (when-not (quiet? v (:kid h)) (note-use! v))
    (with-read v #(f (provider-of h) (:kid h)))))
```

`signet.vault/check-handle` in `src/signet/vault.cljc`:

```clojure
(defn- check-handle
  "h, if it is a KeyHandle; throws otherwise. Pure.
   Throws ex-info {:type ::not-a-handle} for anything else."
  [h what]
  (when-not (handle? h)
    (throw (ex-info (str what " needs a key handle")
                    {:type ::not-a-handle :got (str (type h))})))
  h)
```

`signet.vault/note-use!` in `src/signet/vault.cljc`:

```clojure
(defn- note-use!
  "A key use or a write on vault v: runs its file's :on-use (auto-lock:
   lock when due, else record the activity). Skipped inside an operation
   on v, which noted the use already (and must not lock under itself).
   Impure: whatever :on-use does (it may lock the vault)."
  [v]
  (when-not (get *held* (:gate v))
    (when-let [on-use (:on-use @(:file v))] (on-use))))
```

`signet.vault/provider-of` in `src/signet/vault.cljc`:

```clojure
(defn- provider-of
  "The provider holding h's key. Throws ::unknown-vault, or
   ::destroyed-key when the vault does not hold it (never held, or
   destroyed).
   Impure: reads the vault."
  [h]
  (let [v (vault (:vault h))
        p (:provider v)]
    (when (and (not (-has? p (:kid h))) (locked?* v))
      (throw-locked v))
    (when-not (-has? p (:kid h))
      (throw (ex-info "The vault does not hold this key (destroyed, or never held)"
                      {:type ::destroyed-key :kid (:kid h) :vault (:vault h)})))
    p))
```

`signet.vault/quiet?` in `src/signet/vault.cljc`:

```clojure
(defn- quiet?
  "Is kid one of vault v's own secrets or a temporary entry? Using one is
   a step inside an operation, not a key use of its own (no auto-lock
   check). Impure: reads the vault."
  [v kid] (or (contains? @(:internal v) kid) (contains? @(:temporary v) kid)))
```

`signet.vault/vault` in `src/signet/vault.cljc`:

```clojure
(defn- vault
  "The vault named id. Throws ::unknown-vault, never falls back.
   Impure: reads the vault registry."
  [id]
  (or (get @vaults id)
      (throw (ex-info (str "Unknown vault " (pr-str id)) {:type ::unknown-vault :vault id}))))
```

`signet.vault/with-read` in `src/signet/vault.cljc`:

```clojure
(defn- with-read
  "Call (f) holding vault v's gate for reading. Impure: takes the lock."
  [v f]
  #?(:clj  (let [^java.util.concurrent.Semaphore g (:gate v)]
             (if (get *held* g)
               (f)
               (do (.acquire g)
                   (try (binding [*held* (assoc *held* g :read)] (f))
                        (finally (.release g))))))
     :cljs (f)))
```

`signet.vault/*held*` in `src/signet/vault.cljc`:

```clojure
(def ^:private ^:dynamic *held*
  "The gates this thread holds: gate -> :read or :write."
  {})
```

`signet.vault/-has?` in `src/signet/vault.cljc`:

```clojure
(-has? [p kid] "Does this provider hold kid?")
```

`signet.vault/handle?` in `src/signet/vault.cljc`:

```clojure
(defn handle?
  "Is x a key handle? Pure."
  [x]
  (instance? KeyHandle x))
```

`signet.vault/locked?*` in `src/signet/vault.cljc`:

```clojure
(defn- locked?*
  "Is vault v a locked vault file? Impure: reads the vault."
  [v] (boolean (:locked? @(:file v))))
```

`signet.vault/throw-locked` in `src/signet/vault.cljc`:

```clojure
(defn- throw-locked
  "Never returns. Throws ex-info {:type ::vault-locked}."
  [v]
  (throw (ex-info (str "Vault " (pr-str (:id v)) " is locked: unlock it first")
                  {:type ::vault-locked :vault (:id v)})))
```

`signet.vault/vaults` in `src/signet/vault.cljc`:

```clojure
(defonce ^:private vaults (atom {}))
```

`signet.vault/KeyHandle` in `src/signet/vault.cljc`:

```clojure
(defrecord KeyHandle [type kid vault])
```

Library functions it calls, directly or through the project functions above: `cljs.core/and`, `cljs.core/atom`, `cljs.core/boolean`, `cljs.core/contains?`, `cljs.core/deref`, `cljs.core/ex-info`, `cljs.core/fn`, `cljs.core/fn*`, `cljs.core/get`, `cljs.core/instance?`, `cljs.core/let`, `cljs.core/not`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/str`, `cljs.core/throw`, `cljs.core/type`, `cljs.core/when`, `cljs.core/when-let`, `cljs.core/when-not`, `clojure.core/.`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/binding`, `clojure.core/boolean`, `clojure.core/contains?`, `clojure.core/deref`, `clojure.core/do`, `clojure.core/ex-info`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/if`, `clojure.core/instance?`, `clojure.core/let`, `clojure.core/not`, `clojure.core/or`, `clojure.core/pr-str`, `clojure.core/str`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`

---

### 9. signet.vault/public-key-record

Defined in `src/signet/vault.cljc`:

```clojure
(defn- public-key-record
  "The public key record for an Ed25519 seed or an X25519 secret key (bytes,
   or whatever the backend accepts in their place).
   Pure for byte material; with a nacljc secret, impure: reads it."
  [alg material]
  #?(:clj  (case alg
             :ed25519 (key/->Ed25519PublicKey :signet/ed25519-public-key :Ed25519
                                              (impl/ed25519-seed->public-key material))
             :x25519  (key/->X25519PublicKey :signet/x25519-public-key :X25519
                                             (impl/x25519-private->public-key material)))
     :cljs (throw (js/Error. "signet.vault not yet implemented for ClojureScript"))))
```

Project functions it calls, directly or indirectly (source):

`signet.impl/ed25519-seed->public-key` in `src/signet/impl.clj`:

```clojure
(def ed25519-seed->public-key (f 'ed25519-seed->public-key))
```

`signet.impl/x25519-private->public-key` in `src/signet/impl.clj`:

```clojure
(def x25519-private->public-key (f 'x25519-private->public-key))
```

`signet.key/->Ed25519PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord Ed25519PublicKey [type crv x])
```

`signet.key/->X25519PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord X25519PublicKey [type crv x])
```

`signet.impl/f` in `src/signet/impl.clj`:

```clojure
(defn- f
  "The selected backend's function named sym.
   Pure (the backend is fixed at load).
   Throws ex-info when the backend lacks sym."
  [sym]
  (or (some-> (ns-resolve backend-ns sym) deref)
      (throw (ex-info (str backend-ns " has no " sym) {:backend backend}))))
```

`signet.impl/backend` in `src/signet/impl.clj`:

```clojure
(def backend
  "The selected backend: :jca or :sodium."
  ;; an empty value counts as unset
  (keyword (or (not-empty (System/getProperty "signet.backend"))
               (not-empty (System/getenv "SIGNET_BACKEND"))
               "sodium")))
```

`signet.impl/backend-ns` in `src/signet/impl.clj`:

```clojure
(def ^:private backend-ns
  (case backend
    :jca    'signet.impl.jvm
    :sodium 'signet.impl.sodium
    (throw (ex-info (str "Unknown signet backend " backend " (expected jca or sodium)")
                    {:backend backend}))))
```

Library functions it calls, directly or through the project functions above: `cljs.core/throw`, `clojure.core/->`, `clojure.core/case`, `clojure.core/deref`, `clojure.core/ex-info`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/not-empty`, `clojure.core/ns-resolve`, `clojure.core/or`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/throw`, `clojure.core/when`

Calls the static analysis couldn't resolve to a namespace: `js/Error.`

---

### 10. signet.ssh/bytes->str

Defined in `src/signet/ssh.clj`:

```clojure
(defn- bytes->str
  "The UTF-8 string of byte vector v. Pure."
  [v] (String. (byte-array v) "UTF-8"))
```

Library functions it calls, directly or through the project functions above: `clojure.core/byte-array`

---

### 11. build/install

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

### 12. signet.vault/lending-provider

Defined in `src/signet/vault.cljc`:

```clojure
(defn lending-provider
  "A Provider (and Lending) over storage functions, given as a map of
     :generate! :import! :generate-secret! :adopt! :move! :has? :kids :alg
     :export :destroy!   the Provider methods of the same name, without p
     :with-material (fn [kid f]): call (f material), material valid only
                 during f
   Each operation runs signet's backend on material lent for that call
   only, and secret results go straight into new entries (:adopt!), so a
   software provider implements storage and gets the operations.
   Pure: returns a provider over the given functions' state."
  [{:keys [generate! import! generate-secret! adopt! move! has? kids alg export destroy! with-material]}]
  (let [;; an input: an entry id (lent) or public bytes (as they are)
        lend   (fn [x f] (if (string? x) (with-material x f) (f x)))
        ;; a secret result into entry [id alg]: the entry owns it, or it is
        ;; released when the entry cannot take it
        store! (fn [[id a] m]
                 #?(:clj  (try (adopt! id a m)
                               (catch Throwable t (impl/destroy-material! m) (throw t)))
                    :cljs (adopt! id a m))
                 nil)]
    (reify
      Provider
      (-generate! [_ a] (generate! a))
      (-import! [_ a secret-bytes] (import! a secret-bytes))
      (-generate-secret! [_ kid a n] (generate-secret! kid a n))
      (-adopt! [_ kid a material] (adopt! kid a material))
      (-move! [_ from to a] (move! from to a))
      (-has? [_ kid] (has? kid))
      (-kids [_] (kids))
      (-alg [_ kid] (alg kid))
      (-public-key [_ kid] (with-material kid #(public-key-record (alg kid) %)))
      (-export [_ kid] (export kid))
      (-destroy! [_ kid] (destroy! kid))
      (-sign [_ kid message]
        #?(:clj (with-material kid #(impl/ed25519-sign % message)) :cljs (throw-cljs)))
      (-x25519-dh [_ kid their-pub out]
        #?(:clj  (let [a (alg kid)]
                   (store! out (with-material
                                 kid (fn [m]
                                       (case a
                                         :x25519  (impl/x25519-dh m their-pub)
                                         :ed25519 (let [xsk (impl/ed25519-seed->x25519-private m)]
                                                    (try (impl/x25519-dh xsk their-pub)
                                                         (finally (impl/destroy-material! xsk))))
                                         (throw (ex-info "x25519-dh needs an X25519 or Ed25519 key"
                                                         {:type ::wrong-algorithm :kid kid :algorithm a})))))))
           :cljs (throw-cljs)))
      (-hkdf [_ ikm salt info outs]
        #?(:clj  (let [lens (mapv #(nth % 2) outs)
                       m    (lend ikm (fn [i] (lend salt (fn [s] (impl/hkdf-sha-256 i s info (reduce + lens))))))]
                   (if (= 1 (count outs))
                     (store! (first outs) m)
                     (let [parts (try (impl/split-material m lens)
                                      (finally (impl/destroy-material! m)))]
                       (doseq [[o part] (map vector outs parts)] (store! o part)))))
           :cljs (throw-cljs)))
      (-hmac [_ kid data]
        #?(:clj (with-material kid #(impl/hmac-sha-256 % data)) :cljs (throw-cljs)))
      (-aead-encrypt [_ kid nonce plaintext aad]
        #?(:clj (with-material kid #(impl/chacha20-poly1305-encrypt % nonce plaintext aad)) :cljs (throw-cljs)))
      (-aead-decrypt [_ kid nonce ciphertext aad]
        #?(:clj (with-material kid #(impl/chacha20-poly1305-decrypt % nonce ciphertext aad)) :cljs (throw-cljs)))
      (-argon2id [_ kid salt limits [id a n]]
        #?(:clj (store! [id a] (with-material kid #(impl/argon2id % salt n limits))) :cljs (throw-cljs)))
      (-wrap [_ kid key-id nonce aad]
        #?(:clj  (with-material key-id (fn [k] (with-material kid #(impl/wrap-material k nonce % aad))))
           :cljs (throw-cljs)))
      (-unwrap [_ key-id nonce wrapped aad out]
        #?(:clj (store! out (with-material key-id #(impl/unwrap-material % nonce wrapped aad))) :cljs (throw-cljs)))
      Lending
      (-with-material [_ kid f] (with-material kid f)))))
```

Project functions it calls, directly or indirectly (source):

`signet.impl/argon2id` in `src/signet/impl.clj`:

```clojure
(def argon2id (f 'argon2id))
```

`signet.impl/chacha20-poly1305-decrypt` in `src/signet/impl.clj`:

```clojure
(def chacha20-poly1305-decrypt (f 'chacha20-poly1305-decrypt))
```

`signet.impl/chacha20-poly1305-encrypt` in `src/signet/impl.clj`:

```clojure
(def chacha20-poly1305-encrypt (f 'chacha20-poly1305-encrypt))
```

`signet.impl/destroy-material!` in `src/signet/impl.clj`:

```clojure
(def destroy-material! (f 'destroy-material!))
```

`signet.impl/ed25519-seed->x25519-private` in `src/signet/impl.clj`:

```clojure
(def ed25519-seed->x25519-private (f 'ed25519-seed->x25519-private))
```

`signet.impl/ed25519-sign` in `src/signet/impl.clj`:

```clojure
(def ed25519-sign (f 'ed25519-sign))
```

`signet.impl/hkdf-sha-256` in `src/signet/impl.clj`:

```clojure
(def hkdf-sha-256 (f 'hkdf-sha-256))
```

`signet.impl/hmac-sha-256` in `src/signet/impl.clj`:

```clojure
(def hmac-sha-256 (f 'hmac-sha-256))
```

`signet.impl/split-material` in `src/signet/impl.clj`:

```clojure
(def split-material (f 'split-material))
```

`signet.impl/unwrap-material` in `src/signet/impl.clj`:

```clojure
(def unwrap-material (f 'unwrap-material))
```

`signet.impl/wrap-material` in `src/signet/impl.clj`:

```clojure
(def wrap-material (f 'wrap-material))
```

`signet.impl/x25519-dh` in `src/signet/impl.clj`:

```clojure
(def x25519-dh (f 'x25519-dh))
```

`signet.vault/Lending` in `src/signet/vault.cljc`:

```clojure
(defprotocol Lending
  "INTERNAL: how a software provider holds material, for lending-provider,
   which builds every Provider operation from it. signet's crypto code
   calls the operations only; with-material (white-box tests) is the one
   caller."
  (-with-material [p kid f] "Call (f material) and return its result. material is valid only during f."))
```

`signet.vault/Provider` in `src/signet/vault.cljc`:

```clojure
(defprotocol Provider
  "Holds secret key material and runs operations on it. An entry's material
   never leaves, except through -export: a secret result (a DH output, a
   derived or unwrapped key) goes into a new entry the caller names with an
   output spec, [id alg], or [id alg n] for an n-byte result; the vault
   tracks and destroys those entries. Inputs that are entries are entry ids
   (strings); public inputs are byte arrays. Public results (signatures,
   tags, ciphertexts, plaintexts) are byte arrays. A provider that cannot
   run an operation throws."
  (-generate! [p alg] "Create a new key of alg (:ed25519 or :x25519) inside the provider. Returns its public key record.")
  (-import! [p alg secret-bytes] "Take a copy of secret-bytes as a key of alg. Returns its public key record.")
  (-generate-secret! [p kid alg n] "Create n random secret bytes inside the provider under kid, as alg (for symmetric keys).")
  (-adopt! [p kid alg material] "Take ownership of material from outside (bytes, or a nacljc secret) under kid.")
  (-move! [p from to alg] "File entry from under id to (not held yet), as alg.")
  (-has? [p kid] "Does this provider hold kid?")
  (-kids [p] "The kids this provider holds.")
  (-alg [p kid] "The algorithm of kid (:ed25519 or :x25519).")
  (-public-key [p kid] "The public key record of an :ed25519 or :x25519 entry.")
  (-export [p kid] "A copy of kid's secret bytes.")
  (-destroy! [p kid] "Wipe and forget kid's material. Returns true if it held kid.")
  (-sign [p kid message] "Ed25519 signature (public) of message bytes with kid's seed.")
  (-x25519-dh [p kid their-pub out] "X25519 of kid's key (X25519, or Ed25519 converted) and their X25519 public key bytes, into entry out [id alg].")
  (-hkdf [p ikm salt info outs] "HKDF-SHA-256 of ikm and salt (each an entry id or public bytes) with info, into the entries outs [[id alg n] …]: consecutive slices of one output of the summed length.")
  (-hmac [p kid data] "HMAC-SHA-256 tag (public) of data under kid's key.")
  (-aead-encrypt [p kid nonce plaintext aad] "ChaCha20-Poly1305 of plaintext under kid's key: the ciphertext.")
  (-aead-decrypt [p kid nonce ciphertext aad] "Inverse of -aead-encrypt: the plaintext. Throws what the backend throws on authentication failure.")
  (-argon2id [p kid salt limits out] "Argon2id of kid's material (a password) with salt and limits, into entry out [id alg n].")
  (-wrap [p kid key-id nonce aad] "kid's material encrypted (impl/wrap-material) under entry key-id's key: public bytes.")
  (-unwrap [p key-id nonce wrapped aad out] "Inverse of -wrap, into entry out [id alg]. Throws {:type :signet.impl/auth-failed} for a wrong key or a changed input."))
```

`signet.vault/public-key-record` in `src/signet/vault.cljc`:

```clojure
(defn- public-key-record
  "The public key record for an Ed25519 seed or an X25519 secret key (bytes,
   or whatever the backend accepts in their place).
   Pure for byte material; with a nacljc secret, impure: reads it."
  [alg material]
  #?(:clj  (case alg
             :ed25519 (key/->Ed25519PublicKey :signet/ed25519-public-key :Ed25519
                                              (impl/ed25519-seed->public-key material))
             :x25519  (key/->X25519PublicKey :signet/x25519-public-key :X25519
                                             (impl/x25519-private->public-key material)))
     :cljs (throw (js/Error. "signet.vault not yet implemented for ClojureScript"))))
```

`signet.vault/throw-cljs` in `src/signet/vault.cljc`:

```clojure
(defn- throw-cljs
     "Never returns. Throws: not yet implemented for ClojureScript."
     []
     (throw (js/Error. "signet.vault not yet implemented for ClojureScript")))
```

`signet.impl/ed25519-seed->public-key` in `src/signet/impl.clj`:

```clojure
(def ed25519-seed->public-key (f 'ed25519-seed->public-key))
```

`signet.impl/f` in `src/signet/impl.clj`:

```clojure
(defn- f
  "The selected backend's function named sym.
   Pure (the backend is fixed at load).
   Throws ex-info when the backend lacks sym."
  [sym]
  (or (some-> (ns-resolve backend-ns sym) deref)
      (throw (ex-info (str backend-ns " has no " sym) {:backend backend}))))
```

`signet.impl/x25519-private->public-key` in `src/signet/impl.clj`:

```clojure
(def x25519-private->public-key (f 'x25519-private->public-key))
```

`signet.key/->Ed25519PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord Ed25519PublicKey [type crv x])
```

`signet.key/->X25519PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord X25519PublicKey [type crv x])
```

`signet.impl/backend` in `src/signet/impl.clj`:

```clojure
(def backend
  "The selected backend: :jca or :sodium."
  ;; an empty value counts as unset
  (keyword (or (not-empty (System/getProperty "signet.backend"))
               (not-empty (System/getenv "SIGNET_BACKEND"))
               "sodium")))
```

`signet.impl/backend-ns` in `src/signet/impl.clj`:

```clojure
(def ^:private backend-ns
  (case backend
    :jca    'signet.impl.jvm
    :sodium 'signet.impl.sodium
    (throw (ex-info (str "Unknown signet backend " backend " (expected jca or sodium)")
                    {:backend backend}))))
```

Library functions it calls, directly or through the project functions above: `cljs.core/fn`, `cljs.core/fn*`, `cljs.core/if`, `cljs.core/let`, `cljs.core/reify`, `cljs.core/string?`, `cljs.core/throw`, `clojure.core/+`, `clojure.core/->`, `clojure.core/=`, `clojure.core/case`, `clojure.core/count`, `clojure.core/deref`, `clojure.core/doseq`, `clojure.core/ex-info`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/if`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/map`, `clojure.core/mapv`, `clojure.core/not-empty`, `clojure.core/ns-resolve`, `clojure.core/nth`, `clojure.core/or`, `clojure.core/reduce`, `clojure.core/reify`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/vector`, `clojure.core/when`

Calls the static analysis couldn't resolve to a namespace: `js/Error.`

---

### 13. signet.vault.file/lock-options

Defined in `src/signet/vault/file.clj`:

```clojure
(defn- lock-options
  "The auto-lock options of opts, checked. Pure.
   Throws ex-info {:type ::bad-option} for a bad value."
  [{:keys [idle-timeout max-unlocked on-lock on-dirty clock] :as opts}]
  (let [bad #(throw (ex-info (str "Vault file option " % " " (pr-str (get opts %)))
                             {:type ::bad-option :option %}))]
    (when-not (or (nil? idle-timeout) (pos-int? idle-timeout)) (bad :idle-timeout))
    (when-not (or (nil? max-unlocked) (pos-int? max-unlocked)) (bad :max-unlocked))
    (when-not (or (nil? on-lock) (fn? on-lock)) (bad :on-lock))
    (when-not (contains? #{nil :save :discard :stay-unlocked} on-dirty) (bad :on-dirty))
    (when-not (or (nil? clock) (fn? clock)) (bad :clock))
    {:idle-timeout idle-timeout :max-unlocked max-unlocked :on-lock on-lock
     :on-dirty (or on-dirty :save) :clock clock}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/contains?`, `clojure.core/ex-info`, `clojure.core/fn*`, `clojure.core/fn?`, `clojure.core/get`, `clojure.core/let`, `clojure.core/nil?`, `clojure.core/or`, `clojure.core/pos-int?`, `clojure.core/pr-str`, `clojure.core/str`, `clojure.core/throw`, `clojure.core/when-not`

---

### 14. signet.impl.sodium/split-bytes

Defined in `src/signet/impl/sodium.clj`:

```clojure
(defn- split-bytes
  "Pure.
   Throws ex-info {:type :signet.impl/bad-split} unless the lengths add up
   to m's size."
  [^bytes m lengths]
  (when-not (= (alength m) (reduce + lengths))
    (throw (ex-info "split-material: lengths must add up to the material's size"
                    {:type :signet.impl/bad-split :size (alength m) :lengths (vec lengths)})))
  (mapv (fn [off n] (java.util.Arrays/copyOfRange m (int off) (int (+ off n))))
        (reductions + 0 lengths) lengths))
```

Library functions it calls, directly or through the project functions above: `clojure.core/+`, `clojure.core/=`, `clojure.core/alength`, `clojure.core/ex-info`, `clojure.core/fn`, `clojure.core/int`, `clojure.core/mapv`, `clojure.core/reduce`, `clojure.core/reductions`, `clojure.core/throw`, `clojure.core/vec`, `clojure.core/when-not`

---

### 15. signet.vault/-generate-secret!

Defined in `src/signet/vault.cljc`:

```clojure
(-generate-secret! [p kid alg n] "Create n random secret bytes inside the provider under kid, as alg (for symmetric keys).")
```

---

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
