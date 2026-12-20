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

### 1. signet.sign/verify-edn

Defined in `src/signet/sign.cljc`:

```clojure
(defn verify-edn
  "Check a signed EDN envelope. Never throws: malformed input yields
   {:valid? false :error <reason>}.

   Terms (see also signet.chain/verify):
     :valid?           well-formed, the signature checks out under the key
                       named in :signer, and not expired. Self-consistency
                       only — a stranger's envelope can be valid.
     :verified?        present only when opts has :signer: valid AND the
                       signer is the expected identity. With :signer given,
                       :valid? also requires it.
     authorization     whether that signer may do this — not signet's job
                       (a policy decision point, e.g. stroopwafel's).

   Impure: reads the key store (to resolve the signer's kid), and the clock
   unless opts has :now.

   opts (optional):
     :signer  expected signer: a kid URN string, or a set of acceptable kids
     :now     epoch-ms to judge expiry against (otherwise the system clock)

   Result keys: :valid? :signature-valid? :verified? (with :signer)
   :message :signer :request-id :timestamp :age-ms :expires :expired?
   :digest (SHA-256 of canonical envelope, unique per signer+time)
   :message-digest (SHA-256 of canonical message, same across signers)
   :error (when not valid): :not-signed (0.10.0: :type is not
   :signet/signed; the tag is outside the signed bytes, so it is checked,
   not authenticated), :malformed-envelope, :missing-signature,
   :bad-request-id, :bad-expires, :unknown-signer, :not-canonicalizable,
   :bad-signature, :expired, :unexpected-signer."
  ([signed-envelope] (verify-edn signed-envelope nil))
  ([signed-envelope {expected :signer now :now}]
   (let [invalid (fn [reason & [extra]] (merge {:valid? false :error reason} extra))
         {:keys [envelope signature]} (when (map? signed-envelope) signed-envelope)
         {:keys [message signer request-id expires]} (when (map? envelope) envelope)]
     (cond
       ;; the :type tag is outside the signed bytes: checked, not authenticated
       (not= :signet/signed (:type signed-envelope)) (invalid :not-signed)
       (not (map? envelope))            (invalid :malformed-envelope)
       (not (bytes? signature))         (invalid :missing-signature)
       (not (uuidv7/uuidv7? request-id)) (invalid :bad-request-id)
       (and (some? expires) (not (int? expires))) (invalid :bad-expires)
       :else
       (let [pub-key   (key/lookup signer)
             canonical (try (cedn/canonical-bytes envelope)
                            (catch #?(:clj Exception :cljs :default) _ nil))]
         (cond
           (nil? pub-key)   (invalid :unknown-signer {:signer signer})
           (nil? canonical) (invalid :not-canonicalizable {:signer signer})
           :else
           (let [sig-ok?  (boolean (try (verify pub-key canonical signature)
                                        (catch #?(:clj Exception :cljs :default) _ false)))
                 ts       (uuidv7/extract-ts request-id)
                 now      (or now #?(:clj  (System/currentTimeMillis)
                                     :cljs (.getTime (js/Date.))))
                 expired? (and (some? expires) (> now expires))
                 verified (when (some? expected)
                            (and sig-ok? (not expired?) (expected-kid? expected signer)))
                 valid?   (and sig-ok? (not expired?) (if (some? expected) verified true))]
             (cond-> {:valid?           valid?
                      :signature-valid? sig-ok?
                      :message          message
                      :signer           signer
                      :request-id       request-id
                      :timestamp        ts
                      :age-ms           (- now ts)
                      :digest           #?(:clj  (impl/sha-256 canonical)
                                           :cljs nil)
                      :message-digest   #?(:clj  (try (impl/sha-256 (cedn/canonical-bytes message))
                                                      (catch Exception _ nil))
                                           :cljs nil)}
               (some? expected) (assoc :verified? verified)
               (some? expires)  (assoc :expires expires :expired? expired?)
               (not valid?)     (assoc :error (cond (not sig-ok?) :bad-signature
                                                    expired?      :expired
                                                    :else         :unexpected-signer))))))))))
```

Project functions it calls, directly or indirectly (source):

`signet.impl/sha-256` in `src/signet/impl.clj`:

```clojure
(def sha-256 (f 'sha-256))
```

`signet.key/lookup` in `src/signet/key.cljc`:

```clojure
(defn lookup
  "Look up a key by kid URN string. Returns the best registered key record,
   else the public key the self-describing URN names, else nil.

   Impure: reads the key store. Never throws: a malformed kid gives nil.

   Never registers anything: the store holds only keys the caller put
   there deliberately. Parsing a kid from an untrusted envelope must not
   grow the verifier's memory. A parsed key is not a trusted key; see
   signet.sign/verify-edn's :signer option."
  ([kid-str] (lookup default-key-store kid-str))
  ([store kid-str]
   (or (get @store kid-str)
       (parse-kid kid-str))))
```

`signet.sign/expected-kid?` in `src/signet/sign.cljc`:

```clojure
(defn- expected-kid?
  "Does kid satisfy the caller's expectation: a kid string or a set of them?
   Pure."
  [expected kid]
  (if (set? expected) (contains? expected kid) (= expected kid)))
```

`signet.sign/verify` in `src/signet/sign.cljc`:

```clojure
(defn verify
  "Verify a signature against message bytes. Returns true if valid.
   k is any key record holding a public key, or a vault handle.
   For secp256k1, the signature may be raw 64-byte r||s OR DER —
   auto-detected on input.
   Pure for a key record; with a handle, impure: reads the vault's public
   side.

   Throws ex-info {:type ::unsupported-curve} for a curve that cannot
   verify, and :signet.vault/wrong-algorithm for a shared-key handle."
  [k message-bytes signature-bytes]
  (let [pub (key/public-key (if (vault/handle? k) (vault/public-key k) k))
        x (:x pub)]
    (case (:crv pub)
      :Ed25519
      #?(:clj  (impl/ed25519-verify x message-bytes signature-bytes)
         :cljs (throw (js/Error. "Not yet implemented for ClojureScript")))

      :secp256k1
      #?(:clj  ((secp256k1-fn 'signet.impl.jvm-secp256k1/secp256k1-verify)
                x message-bytes signature-bytes)
         :cljs (throw (js/Error. "secp256k1 not yet implemented for ClojureScript")))

      (throw (ex-info "Unsupported signing curve"
                      {:type ::unsupported-curve :crv (:crv pub) :key-type (:type pub)})))))
```

`signet.impl/ed25519-verify` in `src/signet/impl.clj`:

```clojure
(def ed25519-verify (f 'ed25519-verify))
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

`signet.key/default-key-store` in `src/signet/key.cljc`:

```clojure
(def default-key-store
  "Global key store: atom of {kid-string → key-record}. Keys get here only
   through register! (or a registering twin such as signing-keypair!).
   'Most info wins': keypair > private-key > public-key."
  (atom {}))
```

`signet.key/parse-kid` in `src/signet/key.cljc`:

```clojure
(defn- parse-kid
  "The public key record a self-describing kid URN names, or nil for
   anything malformed (unknown algorithm, bad base64, wrong length).
   Pure; never throws, never touches the store."
  [kid-str]
  (when (and (string? kid-str) (str/starts-with? kid-str "urn:signet:pk:"))
    (let [[_ _ _ alg b64 & more] (str/split kid-str #":")
          x (when (and b64 (empty? more))
              (try (enc/base64url->bytes b64) (catch #?(:clj Exception :cljs :default) _ nil)))]
      (when x
        (case [alg (alength ^bytes x)]
          ["ed25519" 32]   (->Ed25519PublicKey :signet/ed25519-public-key :Ed25519 x)
          ["x25519" 32]    (->X25519PublicKey :signet/x25519-public-key :X25519 x)
          ["secp256k1" 33] (->Secp256k1PublicKey :signet/secp256k1-public-key :secp256k1 x) ; compressed point
          nil)))))
```

`signet.key/public-key` in `src/signet/key.cljc`:

```clojure
(defn public-key
  "Same-curve public key of any key (keypair, private-only or public).
   Delegates to signing-public-key or encryption-public-key by curve. Pure."
  [k]
  (case (:crv k)
    :Ed25519   (signing-public-key k)
    :secp256k1 (signing-public-key k)
    :X25519    (encryption-public-key k)))
```

`signet.sign/secp256k1-fn` in `src/signet/sign.cljc`:

```clojure
(defn- secp256k1-fn
     "Lazy-resolve a function from signet.impl.jvm-secp256k1. Yields a
      clear error on bb (where BC isn't loadable) instead of the raw
      ClassNotFoundException.
      Impure: may load the namespace (requiring-resolve).
      Throws ex-info when Bouncy Castle cannot be loaded (bb)."
     [sym]
     (try
       (requiring-resolve sym)
       (catch Throwable t
         (throw (ex-info "secp256k1 requires BouncyCastle on the JVM. BC isn't loadable on bb (SCI class allowlist); use the JVM Clojure orchestrator, or shell out to clojure -M from a bb task."
                         {:symbol sym
                          :runtime (or (System/getProperty "babashka.version") :jvm)}
                         t)))))
```

`signet.vault/handle?` in `src/signet/vault.cljc`:

```clojure
(defn handle?
  "Is x a key handle? Pure."
  [x]
  (instance? KeyHandle x))
```

`signet.vault/public-key` in `src/signet/vault.cljc`:

```clojure
(defn public-key
  "The public key record of h's key, or nil if the vault does not know it.
   Impure: reads the vault's public side.
   Throws ex-info {:type ::wrong-algorithm} for a shared key (it has no
   public key), and ::not-a-handle or ::unknown-vault."
  [h]
  (check-handle h "public-key")
  (let [v (vault (:vault h))]
    (when (contains? @(:shared v) (:kid h))
      (throw (ex-info "A shared key has no public key"
                      {:type ::wrong-algorithm :kid (:kid h) :algorithm :shared})))
    (or (get @(:public v) (:kid h))
        (key/lookup (:kid h)))))
```

`signet.encoding/base64url->bytes` in `src/signet/encoding.cljc`:

```clojure
(defn base64url->bytes
  "Decode base64url string (with or without padding) to byte array.
   Pure.
   Throws IllegalArgumentException for a string that is not base64url."
  [^String s]
  #?(:clj  (.decode (Base64/getUrlDecoder) s)
     :cljs (throw (js/Error. "Not yet implemented for ClojureScript"))))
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

`signet.key/->Ed25519PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord Ed25519PublicKey [type crv x])
```

`signet.key/->Secp256k1PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord Secp256k1PublicKey [type crv x])
```

`signet.key/->X25519PublicKey` in `src/signet/key.cljc`:

```clojure
(defrecord X25519PublicKey [type crv x])
```

`signet.key/encryption-public-key` in `src/signet/key.cljc`:

```clojure
(defn encryption-public-key
  "The X25519 public key for any key: X25519 as-is, Ed25519 via the
   birational map. Always returns X25519PublicKey. Pure: never touches the
   key store."
  [k] (if (encryption-public-key? k) k (-encryption-public-key k)))
```

`signet.key/signing-public-key` in `src/signet/key.cljc`:

```clojure
(defn signing-public-key
  "The public key of a signing key (Ed25519 or secp256k1; the curve is
   preserved). Pure: never touches the key store."
  [k] (-signing-public-key k))
```

`signet.vault/KeyHandle` in `src/signet/vault.cljc`:

```clojure
(defrecord KeyHandle [type kid vault])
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

`signet.vault/vault` in `src/signet/vault.cljc`:

```clojure
(defn- vault
  "The vault named id. Throws ::unknown-vault, never falls back.
   Impure: reads the vault registry."
  [id]
  (or (get @vaults id)
      (throw (ex-info (str "Unknown vault " (pr-str id)) {:type ::unknown-vault :vault id}))))
```

`signet.key/-encryption-public-key` in `src/signet/key.cljc`:

```clojure
(defmulti -encryption-public-key :type)
```

`signet.key/-signing-public-key` in `src/signet/key.cljc`:

```clojure
(defmulti -signing-public-key :type)
```

More project functions it calls (source left out for space): `signet.key/encryption-public-key?`, `signet.vault/vaults`, `signet.impl/ed25519-pub->x25519-pub`, `signet.impl/ed25519-seed->public-key`, `signet.impl/ed25519-seed->x25519-private`, `signet.impl/x25519-private->public-key`

Library functions it calls, directly or through the project functions above: `cedn.core/canonical-bytes`, `cljs.core/-`, `cljs.core/.`, `cljs.core/=`, `cljs.core/>`, `cljs.core/alength`, `cljs.core/and`, `cljs.core/assoc`, `cljs.core/atom`, `cljs.core/boolean`, `cljs.core/case`, `cljs.core/cond`, `cljs.core/cond->`, `cljs.core/contains?`, `cljs.core/defmethod`, `cljs.core/deref`, `cljs.core/empty?`, `cljs.core/ex-info`, `cljs.core/fn`, `cljs.core/get`, `cljs.core/if`, `cljs.core/instance?`, `cljs.core/int?`, `cljs.core/let`, `cljs.core/map?`, `cljs.core/merge`, `cljs.core/nil?`, `cljs.core/not`, `cljs.core/not=`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/set?`, `cljs.core/some?`, `cljs.core/str`, `cljs.core/string?`, `cljs.core/throw`, `cljs.core/try`, `cljs.core/type`, `cljs.core/when`, `cljs.core/when-not`, `clojure.core/-`, `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/>`, `clojure.core/alength`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/boolean`, `clojure.core/bytes?`, `clojure.core/case`, `clojure.core/cond`, `clojure.core/cond->`, `clojure.core/contains?`, `clojure.core/defmethod`, `clojure.core/deref`, `clojure.core/empty?`, `clojure.core/ex-info`, `clojure.core/fn`, `clojure.core/get`, `clojure.core/if`, `clojure.core/instance?`, `clojure.core/int?`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/map?`, `clojure.core/merge`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not-empty`, `clojure.core/not=`, `clojure.core/ns-resolve`, `clojure.core/or`, `clojure.core/pr-str`, `clojure.core/requiring-resolve`, `clojure.core/set?`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/when`, `clojure.core/when-not`, `clojure.string/split`, `clojure.string/starts-with?`, `com.github.franks42.uuidv7.core/extract-ts`, `com.github.franks42.uuidv7.core/uuidv7?`

Calls the static analysis couldn't resolve to a namespace: `bytes?`, `js/Date.`, `js/Error.`

---

### 2. bb-mcp-server.port-registry/!instance-info

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !instance-info (atom nil))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`

---

### 3. bb-mcp-server.port-registry/!registry

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !registry (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`

---

### 4. bb-mcp-server.port-registry/check-nickname-available!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn check-nickname-available!
  "Check if a nickname is available for starting a new server.
   Cleans up stale port files if PID is not running.

   Returns:
   - {:available true} if nickname can be used
   - {:available false :pid N :ports {...}} if server already running"
  ([nickname]
   (if-let [data (read-port-file nickname)]
           (if (process-alive? (:pid data))
       ;; Server is running - not available
             {:available false
              :pid (:pid data)
              :ports (:ports data)
              :config (:config data)}
       ;; Stale port file - clean up and allow
             (do
              (log/log! {:level :info
                         :id ::stale-port-file-cleaned
                         :msg "Cleaned up stale port file"
                         :data {:nickname nickname :pid (:pid data)}})
              (delete-port-file! nickname)
              {:available true}))
     ;; No port file - available
           {:available true})))
```

Project functions it calls, directly or indirectly (source):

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

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/.`, `clojure.core/and`, `clojure.core/do`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/let`, `clojure.core/or`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/try`, `clojure.core/when`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 5. bb-mcp-server.port-registry/clear-registry!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn clear-registry!
  "Clear all registered ports. Used during shutdown."
  []
  (reset! !registry {}))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!registry` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !registry (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/reset!`

---

### 6. bb-mcp-server.port-registry/default-nickname

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

---

### 7. bb-mcp-server.port-registry/delete-port-file!

Defined in `src/bb_mcp_server/port_registry.clj`:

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

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/let`, `clojure.core/or`, `clojure.core/str`, `clojure.core/when`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 8. bb-mcp-server.port-registry/ensure-ports-dir!

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn- ensure-ports-dir!
  "Ensure .ports directory exists."
  []
  (let [dir (io/file ports-dir)]
    (when-not (.exists dir)
      (.mkdirs dir))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/ports-dir` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/let`, `clojure.core/when-not`, `clojure.java.io/file`

---

### 9. bb-mcp-server.port-registry/get-all-ports

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn get-all-ports
  "Get all ports from port file."
  ([]
   (get-all-ports default-nickname))
  ([nickname]
   (when-let [data (read-port-file nickname)]
             (:ports data))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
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

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/.`, `clojure.core/let`, `clojure.core/or`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/try`, `clojure.core/when`, `clojure.core/when-let`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 10. bb-mcp-server.port-registry/get-instance-info

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn get-instance-info
  "Get current instance metadata."
  []
  @!instance-info)
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!instance-info` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !instance-info (atom nil))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/deref`

---

### 11. bb-mcp-server.port-registry/get-port

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn get-port
  "Get a specific port from port file.

   service-key - keyword like :mcp-http, :nrepl-server
   nickname    - optional, defaults to \"bb-server\"

   Returns port number or nil if not found."
  ([service-key]
   (get-port service-key default-nickname))
  ([service-key nickname]
   (when-let [data (read-port-file nickname)]
             (get-in data [:ports (keyword service-key)]))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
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

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/.`, `clojure.core/get-in`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/or`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/try`, `clojure.core/when`, `clojure.core/when-let`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 12. bb-mcp-server.port-registry/get-registered-ports

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn get-registered-ports
  "Get all currently registered ports."
  []
  @!registry)
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/!registry` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defonce ^:private !registry (atom {}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/atom`, `clojure.core/deref`

---

### 13. bb-mcp-server.port-registry/list-instances

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn list-instances
  "List all instances with port files. Validates each one."
  []
  (let [dir (io/file ports-dir)]
    (when (.exists dir)
      (->> (.listFiles dir)
           (filter #(.endsWith (.getName %) ".json"))
           (map #(let [nickname (subs (.getName %) 0 (- (count (.getName %)) 5))]
                   (when (validate-port-file! nickname)
                     (read-port-file nickname))))
           (remove nil?)
           (vec)))))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/ports-dir` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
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

`bb-mcp-server.port-registry/validate-port-file!` in `src/bb_mcp_server/port_registry.clj`:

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

`bb-mcp-server.port-registry/port-file-path` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn port-file-path
  "Get path to port file for a nickname."
  [nickname]
  (str ports-dir "/" (or nickname default-nickname) ".json"))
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

Library functions it calls, directly or through the project functions above: `cheshire.core/parse-string`, `clojure.core/-`, `clojure.core/->>`, `clojure.core/.`, `clojure.core/and`, `clojure.core/count`, `clojure.core/do`, `clojure.core/filter`, `clojure.core/fn*`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/let`, `clojure.core/map`, `clojure.core/nil?`, `clojure.core/or`, `clojure.core/remove`, `clojure.core/slurp`, `clojure.core/str`, `clojure.core/subs`, `clojure.core/try`, `clojure.core/vec`, `clojure.core/when`, `clojure.java.io/file`, `taoensso.trove/log!`

---

### 14. bb-mcp-server.port-registry/port-file-path

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(defn port-file-path
  "Get path to port file for a nickname."
  [nickname]
  (str ports-dir "/" (or nickname default-nickname) ".json"))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.port-registry/default-nickname` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

`bb-mcp-server.port-registry/ports-dir` in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

Library functions it calls, directly or through the project functions above: `clojure.core/or`, `clojure.core/str`

---

### 15. bb-mcp-server.port-registry/ports-dir

Defined in `src/bb_mcp_server/port_registry.clj`:

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

---

### 16. bb-mcp-server.port-registry/process-alive?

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

### 17. bb-mcp-server.port-registry/read-port-file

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

### 18. bb-mcp-server.port-registry/register-port!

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

### 19. bb-mcp-server.port-registry/set-instance-info!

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

### 20. bb-mcp-server.port-registry/unregister-port!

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

### 21. bb-mcp-server.port-registry/validate-port-file!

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

### 22. bb-mcp-server.port-registry/write-port-file!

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

### 23. signet.vault/hmac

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

### 24. signet.vault/public-key-record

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

### 25. signet.ssh/bytes->str

Defined in `src/signet/ssh.clj`:

```clojure
(defn- bytes->str
  "The UTF-8 string of byte vector v. Pure."
  [v] (String. (byte-array v) "UTF-8"))
```

Library functions it calls, directly or through the project functions above: `clojure.core/byte-array`

---

### 26. build/install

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

### 27. signet.vault/lending-provider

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

### 28. signet.vault.file/lock-options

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

### 29. signet.impl.sodium/split-bytes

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

### 30. signet.vault/-generate-secret!

Defined in `src/signet/vault.cljc`:

```clojure
(-generate-secret! [p kid alg n] "Create n random secret bytes inside the provider under kid, as alg (for symmetric keys).")
```

---

### 31. signet.impl.sodium/chacha20-poly1305-decrypt

Defined in `src/signet/impl/sodium.clj`:

```clojure
(defn chacha20-poly1305-decrypt
  "AEAD decrypt. Throws on auth failure or tampered AAD.
   Pure for a byte-array key; with a nacljc secret, impure: reads it."
  [key nonce ciphertext aad]
  (na/chacha20-poly1305-decrypt key nonce ciphertext aad))
```

Library functions it calls, directly or through the project functions above: `nacljc.core/chacha20-poly1305-decrypt`

---

### 32. signet.vault/vault

Defined in `src/signet/vault.cljc`:

```clojure
(defn- vault
  "The vault named id. Throws ::unknown-vault, never falls back.
   Impure: reads the vault registry."
  [id]
  (or (get @vaults id)
      (throw (ex-info (str "Unknown vault " (pr-str id)) {:type ::unknown-vault :vault id}))))
```

Project functions it calls, directly or indirectly (source):

`signet.vault/vaults` in `src/signet/vault.cljc`:

```clojure
(defonce ^:private vaults (atom {}))
```

Library functions it calls, directly or through the project functions above: `cljs.core/atom`, `cljs.core/deref`, `cljs.core/ex-info`, `cljs.core/get`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/str`, `cljs.core/throw`, `clojure.core/atom`, `clojure.core/deref`, `clojure.core/ex-info`, `clojure.core/get`, `clojure.core/or`, `clojure.core/pr-str`, `clojure.core/str`, `clojure.core/throw`

---

### 33. signet.session/map->EphemeralPublicKey

Defined in `src/signet/session.cljc`:

```clojure
(defrecord EphemeralPublicKey [type crv x])
```

---

### 34. signet.session/map->EphemeralKeyPair

Defined in `src/signet/session.cljc`:

```clojure
(defrecord EphemeralKeyPair [type crv x handle])
```

---

### 35. signet.vault/unregister-vault!

Defined in `src/signet/vault.cljc`:

```clojure
(defn unregister-vault!
  "Remove vault id from the registry, destroying every secret it holds.
   Impure: writes the registry and the provider. Returns nil."
  [id]
  (when-let [v (get @vaults id)]
    (with-write v #(doseq [kid (-kids (:provider v))]
                     (-destroy! (:provider v) kid)))
    (swap! vaults dissoc id))
  nil)
```

Project functions it calls, directly or indirectly (source):

`signet.vault/-destroy!` in `src/signet/vault.cljc`:

```clojure
(-destroy! [p kid] "Wipe and forget kid's material. Returns true if it held kid.")
```

`signet.vault/-kids` in `src/signet/vault.cljc`:

```clojure
(-kids [p] "The kids this provider holds.")
```

`signet.vault/vaults` in `src/signet/vault.cljc`:

```clojure
(defonce ^:private vaults (atom {}))
```

`signet.vault/with-write` in `src/signet/vault.cljc`:

```clojure
(defn- with-write
  "Call (f) holding vault v's gate for writing: after every operation in
   flight has returned. Impure: takes the lock.
   Throws ex-info {:type ::destroy-inside-operation} when this thread is
   inside an operation on v (waiting would deadlock)."
  [v f]
  #?(:clj  (let [^java.util.concurrent.Semaphore g (:gate v)]
             (case (get *held* g)
               :write (f)
               :read  (throw (ex-info "Cannot destroy a vault entry from inside an operation on the same vault"
                                      {:type ::destroy-inside-operation :vault (:id v)}))
               (do (.acquire g (int gate-permits))
                   (try (binding [*held* (assoc *held* g :write)] (f))
                        (finally (.release g (int gate-permits)))))))
     :cljs (f)))
```

`signet.vault/*held*` in `src/signet/vault.cljc`:

```clojure
(def ^:private ^:dynamic *held*
  "The gates this thread holds: gate -> :read or :write."
  {})
```

`signet.vault/gate-permits` in `src/signet/vault.cljc`:

```clojure
(def ^:private gate-permits 65536)
```

Library functions it calls, directly or through the project functions above: `cljs.core/atom`, `cljs.core/deref`, `cljs.core/dissoc`, `cljs.core/doseq`, `cljs.core/fn*`, `cljs.core/get`, `cljs.core/swap!`, `cljs.core/when-let`, `clojure.core/.`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/binding`, `clojure.core/case`, `clojure.core/deref`, `clojure.core/dissoc`, `clojure.core/do`, `clojure.core/doseq`, `clojure.core/ex-info`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/int`, `clojure.core/let`, `clojure.core/swap!`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/when-let`

---

### 36. signet.impl.jvm/group-order

Defined in `src/signet/impl/jvm.clj`:

```clojure
(def ^:private ^BigInteger group-order
  "L = 2^252 + 27742317777372353535851937790883648493."
  (.add (.shiftLeft BigInteger/ONE 252) (BigInteger. "27742317777372353535851937790883648493")))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`

---

### 37. signet.chain/verify

Defined in `src/signet/chain.cljc`:

```clojure
(defn verify
  "Verify a chain's integrity and all signatures.

   Checks:
     1. Block 0's signer matches the root authority
     2. Each block's signature is valid (via sign/verify-edn)
     3. Each block's prev-sig matches the previous block's signature
     4. Each block's signer matches the previous block's next-key
     5. Third-party blocks: external signature verified against external key
     6. If sealed: the seal signature verifies against the last block's next-key
     7. If open: the proof corresponds to the last block's next-key

   Terms (as in sign/verify-edn): :valid? means self-consistent — anyone
   can mint a valid chain rooted in their own key. Pass the expected root
   to also get :verified?. Whether the chain's facts authorize anything is
   policy, not signet's job.

   Never throws: a malformed token gives {:valid? false :error …}.
   Impure: reads the key store (to resolve kids), and the clock unless opts
   has :now.

   opts (optional):
     :root  expected root authority: a kid URN, or a set of acceptable kids.
            With :root given, :valid? also requires a match.
     :now   epoch-ms for block expiry (without it: reads the system clock)

   Returns:
     {:valid?    boolean
      :verified? boolean (only with :root)
      :sealed?   boolean
      :root      kid URN of root authority
      :blocks    the messages of the blocks verified (all of them when valid;
                 those before the failure when not), the same shape either way
      :error     a keyword when invalid (0.10.0; before, an English string):
                   :invalid-block             with :block and :cause (verify-edn's :error)
                   :signer-mismatch           with :block, :expected and :got
                   :prev-sig-mismatch         with :block
                   :external-signature-invalid with :block
                   :invalid-proof             the seal or open proof does not match
                   :unexpected-root           with :root given and not matched
                   :malformed                 not a chain token
      :message   a readable description of :error, for logs}"
  ([token] (verify token nil))
  ([token {expected-root :root :as opts}]
   (let [result (if-not (and (chain? token) (vector? (:blocks token)) (seq (:blocks token)))
                  {:valid? false :sealed? false :root (when (map? token) (:root token))
                   :blocks [] :error :malformed
                   :message "Not a chain token (a :signet/chain map with a non-empty vector of blocks)"}
                  (try (verify* token (select-keys opts [:now]))
                       (catch #?(:clj Exception :cljs :default) e
                         {:valid? false :sealed? false :root (when (map? token) (:root token))
                          :blocks [] :error :malformed
                          :message (str "Malformed token: " (ex-message e))})))]
     (if (some? expected-root)
       (let [verified? (boolean (and (:valid? result)
                                     (if (set? expected-root)
                                       (contains? expected-root (:root result))
                                       (= expected-root (:root result)))))]
         (cond-> (assoc result :verified? verified? :valid? verified?)
           (and (:valid? result) (not verified?))
           (assoc :error :unexpected-root
                  :message (str "Root " (:root result) " is not the expected root"))))
       result))))
```

Project functions it calls, directly or indirectly (source):

`signet.chain/chain?` in `src/signet/chain.cljc`:

```clojure
(defn chain?
  "Returns true if x is a chain token (open or sealed).
   Pure."
  [x]
  (and (map? x) (= :signet/chain (:type x))))
```

`signet.chain/verify*` in `src/signet/chain.cljc`:

```clojure
(defn- verify*
  "The chain checks behind verify. May throw on a malformed token.
   Impure: reads the clock unless :now is given (see sign/verify-edn)."
  [token verify-opts]
  (let [blocks (:blocks token)
        root   (:root token)

        ;; Verify each block's signature and check chain links
        block-results
        (reduce
         (fn [{:keys [results prev-sig prev-next-key error] :as acc} block]
           (if error
              ;; Short-circuit on first error
             acc
             (let [;; Verify this block's signature using sign/verify-edn
                   result (sign/verify-edn block verify-opts)

                    ;; Extract chain metadata from the block's message
                   msg         (:message result)
                   block-next  (:next-key msg)
                   block-prev  (:prev-sig msg)
                   signer      (:signer result)

                    ;; Block 0: signer must be root authority
                    ;; Block N: signer must match previous block's next-key
                   expected-signer (or prev-next-key root)

                    ;; Check chain integrity
                   sig-valid?   (:valid? result)
                   signer-ok?   (= signer expected-signer)
                   prev-sig-ok? (if prev-sig
                                   ;; Compare prev-sig in this block with
                                   ;; actual signature of previous block
                                  (java.util.Arrays/equals
                                   ^bytes block-prev
                                   ^bytes prev-sig)
                                   ;; Block 0: prev-sig should be nil
                                  (nil? block-prev))]
               (cond
                 (not sig-valid?)
                 (assoc acc :error {:error   :invalid-block
                                    :block   (count results)
                                    :cause   (or (:error result) :bad-signature)
                                    :message (str "Invalid block " (count results) ": "
                                                  (name (or (:error result) :bad-signature)))})

                 (not signer-ok?)
                 (assoc acc :error {:error    :signer-mismatch
                                    :block    (count results)
                                    :expected expected-signer
                                    :got      signer
                                    :message  (str "Signer mismatch on block " (count results)
                                                   ": expected " expected-signer ", got " signer)})

                 (not prev-sig-ok?)
                 (assoc acc :error {:error   :prev-sig-mismatch
                                    :block   (count results)
                                    :message (str "prev-sig mismatch on block " (count results))})

                 :else
                  ;; Check external signature if this is a third-party block
                 (let [ext-sig (:external-sig msg)
                       ext-ok? (if ext-sig
                                 #?(:clj
                                    (let [ext-pub (key/kid->public-key (:external-key msg))
                                          ext-payload {:data     (:data msg)
                                                       :prev-sig prev-sig}
                                          ext-canonical (cedn/canonical-bytes ext-payload)]
                                      (sign/verify ext-pub ext-canonical ext-sig))
                                    :cljs false)
                                 true)]
                   (if-not ext-ok?
                     (assoc acc :error {:error   :external-signature-invalid
                                        :block   (count results)
                                        :message (str "External signature invalid on block " (count results))})
                     {:results       (conj results result)
                      :prev-sig      (:signature block)
                      :prev-next-key block-next
                      :error         nil}))))))
         {:results [] :prev-sig nil :prev-next-key nil :error nil}
         blocks)

        ;; If blocks verified, check the proof (seal or open)
        proof-valid?
        (when-not (:error block-results)
          (let [last-block    (peek blocks)
                last-next-key (get-in last-block [:envelope :message :next-key])
                last-pub      (key/kid->public-key last-next-key)]
            (if (sealed? token)
              ;; Sealed: verify the seal signature against last block's next-key
              (let [seal-sig (get-in token [:proof :signature])
                    last-sig (:signature last-block)]
                (sign/verify last-pub last-sig seal-sig))
              ;; Open: the proof must be the key named by the last next-key.
              ;; A handle names it by kid; the sendable form's seed is
              ;; checked by deriving its public key.
              (let [p (:proof token)]
                (if (vault/handle? p)
                  (= (:kid p) last-next-key)
                  #?(:clj
                     (java.util.Arrays/equals
                      ^bytes (:x last-pub)
                      ^bytes (impl/ed25519-seed->public-key p))
                     :cljs false))))))]

    ;; :blocks is the messages of the blocks verified so far, the same shape
    ;; on success and on failure
    (if-let [error (:error block-results)]
      ;; Chain verification failed at some block
      (merge {:valid?  false
              :sealed? (sealed? token)
              :root    root
              :blocks  (mapv :message (:results block-results))}
             error)
      ;; All blocks verified — check proof
      (cond-> {:valid?  (boolean proof-valid?)
               :sealed? (sealed? token)
               :root    root
               :blocks  (mapv :message (:results block-results))}
        (not proof-valid?) (assoc :error :invalid-proof :message "Invalid proof")))))
```

`signet.chain/sealed?` in `src/signet/chain.cljc`:

```clojure
(defn sealed?
  "Returns true if the chain is sealed (no further extensions possible).
   Pure."
  [token]
  (and (chain? token)
       (map? (:proof token))
       (:sealed (:proof token))))
```

`signet.impl/ed25519-seed->public-key` in `src/signet/impl.clj`:

```clojure
(def ed25519-seed->public-key (f 'ed25519-seed->public-key))
```

`signet.key/kid->public-key` in `src/signet/key.cljc`:

```clojure
(defn kid->public-key
  "Parse a kid URN and return the public key record. The same parser as
   lookup: urn:signet:pk:<algorithm>:<base64url>, a known algorithm and the
   right length (32 bytes; 33 for secp256k1).
   Pure.
   Throws ex-info {:type ::malformed-kid} for anything else."
  [kid-str]
  (or (parse-kid kid-str)
      (throw (ex-info "Not a well-formed signet kid" {:type ::malformed-kid :kid kid-str}))))
```

`signet.sign/verify` in `src/signet/sign.cljc`:

```clojure
(defn verify
  "Verify a signature against message bytes. Returns true if valid.
   k is any key record holding a public key, or a vault handle.
   For secp256k1, the signature may be raw 64-byte r||s OR DER —
   auto-detected on input.
   Pure for a key record; with a handle, impure: reads the vault's public
   side.

   Throws ex-info {:type ::unsupported-curve} for a curve that cannot
   verify, and :signet.vault/wrong-algorithm for a shared-key handle."
  [k message-bytes signature-bytes]
  (let [pub (key/public-key (if (vault/handle? k) (vault/public-key k) k))
        x (:x pub)]
    (case (:crv pub)
      :Ed25519
      #?(:clj  (impl/ed25519-verify x message-bytes signature-bytes)
         :cljs (throw (js/Error. "Not yet implemented for ClojureScript")))

      :secp256k1
      #?(:clj  ((secp256k1-fn 'signet.impl.jvm-secp256k1/secp256k1-verify)
                x message-bytes signature-bytes)
         :cljs (throw (js/Error. "secp256k1 not yet implemented for ClojureScript")))

      (throw (ex-info "Unsupported signing curve"
                      {:type ::unsupported-curve :crv (:crv pub) :key-type (:type pub)})))))
```

`signet.sign/verify-edn` in `src/signet/sign.cljc`:

```clojure
(defn verify-edn
  "Check a signed EDN envelope. Never throws: malformed input yields
   {:valid? false :error <reason>}.

   Terms (see also signet.chain/verify):
     :valid?           well-formed, the signature checks out under the key
                       named in :signer, and not expired. Self-consistency
                       only — a stranger's envelope can be valid.
     :verified?        present only when opts has :signer: valid AND the
                       signer is the expected identity. With :signer given,
                       :valid? also requires it.
     authorization     whether that signer may do this — not signet's job
                       (a policy decision point, e.g. stroopwafel's).

   Impure: reads the key store (to resolve the signer's kid), and the clock
   unless opts has :now.

   opts (optional):
     :signer  expected signer: a kid URN string, or a set of acceptable kids
     :now     epoch-ms to judge expiry against (otherwise the system clock)

   Result keys: :valid? :signature-valid? :verified? (with :signer)
   :message :signer :request-id :timestamp :age-ms :expires :expired?
   :digest (SHA-256 of canonical envelope, unique per signer+time)
   :message-digest (SHA-256 of canonical message, same across signers)
   :error (when not valid): :not-signed (0.10.0: :type is not
   :signet/signed; the tag is outside the signed bytes, so it is checked,
   not authenticated), :malformed-envelope, :missing-signature,
   :bad-request-id, :bad-expires, :unknown-signer, :not-canonicalizable,
   :bad-signature, :expired, :unexpected-signer."
  ([signed-envelope] (verify-edn signed-envelope nil))
  ([signed-envelope {expected :signer now :now}]
   (let [invalid (fn [reason & [extra]] (merge {:valid? false :error reason} extra))
         {:keys [envelope signature]} (when (map? signed-envelope) signed-envelope)
         {:keys [message signer request-id expires]} (when (map? envelope) envelope)]
     (cond
       ;; the :type tag is outside the signed bytes: checked, not authenticated
       (not= :signet/signed (:type signed-envelope)) (invalid :not-signed)
       (not (map? envelope))            (invalid :malformed-envelope)
       (not (bytes? signature))         (invalid :missing-signature)
       (not (uuidv7/uuidv7? request-id)) (invalid :bad-request-id)
       (and (some? expires) (not (int? expires))) (invalid :bad-expires)
       :else
       (let [pub-key   (key/lookup signer)
             canonical (try (cedn/canonical-bytes envelope)
                            (catch #?(:clj Exception :cljs :default) _ nil))]
         (cond
           (nil? pub-key)   (invalid :unknown-signer {:signer signer})
           (nil? canonical) (invalid :not-canonicalizable {:signer signer})
           :else
           (let [sig-ok?  (boolean (try (verify pub-key canonical signature)
                                        (catch #?(:clj Exception :cljs :default) _ false)))
                 ts       (uuidv7/extract-ts request-id)
                 now      (or now #?(:clj  (System/currentTimeMillis)
                                     :cljs (.getTime (js/Date.))))
                 expired? (and (some? expires) (> now expires))
                 verified (when (some? expected)
                            (and sig-ok? (not expired?) (expected-kid? expected signer)))
                 valid?   (and sig-ok? (not expired?) (if (some? expected) verified true))]
             (cond-> {:valid?           valid?
                      :signature-valid? sig-ok?
                      :message          message
                      :signer           signer
                      :request-id       request-id
                      :timestamp        ts
                      :age-ms           (- now ts)
                      :digest           #?(:clj  (impl/sha-256 canonical)
                                           :cljs nil)
                      :message-digest   #?(:clj  (try (impl/sha-256 (cedn/canonical-bytes message))
                                                      (catch Exception _ nil))
                                           :cljs nil)}
               (some? expected) (assoc :verified? verified)
               (some? expires)  (assoc :expires expires :expired? expired?)
               (not valid?)     (assoc :error (cond (not sig-ok?) :bad-signature
                                                    expired?      :expired
                                                    :else         :unexpected-signer))))))))))
```

`signet.vault/handle?` in `src/signet/vault.cljc`:

```clojure
(defn handle?
  "Is x a key handle? Pure."
  [x]
  (instance? KeyHandle x))
```

`signet.impl/ed25519-verify` in `src/signet/impl.clj`:

```clojure
(def ed25519-verify (f 'ed25519-verify))
```

`signet.impl/sha-256` in `src/signet/impl.clj`:

```clojure
(def sha-256 (f 'sha-256))
```

`signet.vault/KeyHandle` in `src/signet/vault.cljc`:

```clojure
(defrecord KeyHandle [type kid vault])
```

More project functions it calls (source left out for space): `signet.impl/f`, `signet.key/lookup`, `signet.key/parse-kid`, `signet.key/public-key`, `signet.sign/expected-kid?`, `signet.sign/secp256k1-fn`, `signet.vault/public-key`, `signet.encoding/base64url->bytes`, `signet.impl/backend`, `signet.impl/backend-ns`, `signet.key/->Ed25519PublicKey`, `signet.key/->Secp256k1PublicKey`, `signet.key/->X25519PublicKey`, `signet.key/default-key-store`, `signet.key/encryption-public-key`, `signet.key/signing-public-key`, `signet.vault/check-handle`, `signet.vault/vault`, `signet.key/-encryption-public-key`, `signet.key/-signing-public-key`, `signet.key/encryption-public-key?`, `signet.vault/vaults`, `signet.impl/ed25519-pub->x25519-pub`, `signet.impl/ed25519-seed->x25519-private`, `signet.impl/x25519-private->public-key`

Library functions it calls, directly or through the project functions above: `cedn.core/canonical-bytes`, `cljs.core/-`, `cljs.core/->`, `cljs.core/.`, `cljs.core/=`, `cljs.core/>`, `cljs.core/alength`, `cljs.core/and`, `cljs.core/assoc`, `cljs.core/atom`, `cljs.core/boolean`, `cljs.core/case`, `cljs.core/cond`, `cljs.core/cond->`, `cljs.core/conj`, `cljs.core/contains?`, `cljs.core/count`, `cljs.core/defmethod`, `cljs.core/deref`, `cljs.core/empty?`, `cljs.core/ex-info`, `cljs.core/ex-message`, `cljs.core/fn`, `cljs.core/get`, `cljs.core/get-in`, `cljs.core/if`, `cljs.core/if-let`, `cljs.core/if-not`, `cljs.core/instance?`, `cljs.core/int?`, `cljs.core/let`, `cljs.core/map?`, `cljs.core/mapv`, `cljs.core/merge`, `cljs.core/name`, `cljs.core/nil?`, `cljs.core/not`, `cljs.core/not=`, `cljs.core/or`, `cljs.core/peek`, `cljs.core/pr-str`, `cljs.core/reduce`, `cljs.core/select-keys`, `cljs.core/seq`, `cljs.core/set?`, `cljs.core/some?`, `cljs.core/str`, `cljs.core/string?`, `cljs.core/throw`, `cljs.core/try`, `cljs.core/type`, `cljs.core/vector?`, `cljs.core/when`, `cljs.core/when-not`, `clojure.core/-`, `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/>`, `clojure.core/alength`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/boolean`, `clojure.core/bytes?`, `clojure.core/case`, `clojure.core/cond`, `clojure.core/cond->`, `clojure.core/conj`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/defmethod`, `clojure.core/deref`, `clojure.core/empty?`, `clojure.core/ex-info`, `clojure.core/ex-message`, `clojure.core/fn`, `clojure.core/get`, `clojure.core/get-in`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/if-not`, `clojure.core/instance?`, `clojure.core/int?`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/map?`, `clojure.core/mapv`, `clojure.core/merge`, `clojure.core/name`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not-empty`, `clojure.core/not=`, `clojure.core/ns-resolve`, `clojure.core/or`, `clojure.core/peek`, `clojure.core/pr-str`, `clojure.core/reduce`, `clojure.core/requiring-resolve`, `clojure.core/select-keys`, `clojure.core/seq`, `clojure.core/set?`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/vector?`, `clojure.core/when`, `clojure.core/when-not`, `clojure.string/split`, `clojure.string/starts-with?`, `com.github.franks42.uuidv7.core/extract-ts`, `com.github.franks42.uuidv7.core/uuidv7?`

Calls the static analysis couldn't resolve to a namespace: `bytes?`, `js/Date.`, `js/Error.`

---

### 38. signet.impl.sodium/sha-256

Defined in `src/signet/impl/sodium.clj`:

```clojure
(defn sha-256
  "Compute SHA-256 hash of byte array. Returns 32-byte hash.
   Pure."
  [bs]
  (na/sha-256 bs))
```

Library functions it calls, directly or through the project functions above: `nacljc.core/sha-256`

---

### 39. signet.chain/open?

Defined in `src/signet/chain.cljc`:

```clojure
(defn open?
  "Returns true if the chain is open (can be extended).
   Pure."
  [token]
  (and (chain? token)
       (not (sealed? token))))
```

Project functions it calls, directly or indirectly (source):

`signet.chain/chain?` in `src/signet/chain.cljc`:

```clojure
(defn chain?
  "Returns true if x is a chain token (open or sealed).
   Pure."
  [x]
  (and (map? x) (= :signet/chain (:type x))))
```

`signet.chain/sealed?` in `src/signet/chain.cljc`:

```clojure
(defn sealed?
  "Returns true if the chain is sealed (no further extensions possible).
   Pure."
  [token]
  (and (chain? token)
       (map? (:proof token))
       (:sealed (:proof token))))
```

Library functions it calls, directly or through the project functions above: `cljs.core/=`, `cljs.core/and`, `cljs.core/map?`, `cljs.core/not`, `clojure.core/=`, `clojure.core/and`, `clojure.core/map?`, `clojure.core/not`

---

### 40. signet.vault.file/start-timer!

Defined in `src/signet/vault/file.clj`:

```clojure
(defn- start-timer!
  "Start the daemon thread that locks vault-id when due, if it has a
   timeout. It ends when the vault locks, or when its file state is no
   longer a (the vault was unregistered). Impure: starts a thread."
  [vault-id a]
  (when (or (:idle-timeout @a) (:max-unlocked @a))
    (let [current? #(and (identical? a (try (vault/file-state vault-id) (catch Throwable _ nil)))
                         (not (:locked? @a)))
          t (Thread.
             ^Runnable
             (fn []
               (loop []
                 (when (current?)
                   (let [wait (ms-until-due @a (now-ms @a))]
                     (when wait
                       (if (pos? wait)
                         (try (Thread/sleep (long wait)) (catch InterruptedException _ nil))
                         (notify! a vault-id (auto-lock! vault-id a)))
                       (recur))))))
             (str "signet-vault-auto-lock-" vault-id))]
      (.setDaemon t true)
      (swap! a assoc :timer t)
      (.start t))))
```

Project functions it calls, directly or indirectly (source):

`signet.vault.file/auto-lock!` in `src/signet/vault/file.clj`:

```clojure
(defn- auto-lock!
  "Lock vault-id if it is (still) due, following :on-dirty for unsaved
   changes. Returns the event for :on-lock ([reason], e.g. [:idle]), or
   nil. Postponing (dirty and :stay-unlocked, or a failed save) restarts
   both periods. Impure: may write the file and destroy the vault's
   secrets."
  [vault-id a]
  (locking a
    (let [s @a]
      (when-let [reason (lock-due s (now-ms s))]
        (let [postpone! (fn [why]
                          (let [t (now-ms s)] (swap! a assoc :last-used t :unlocked-at t))
                          [why])]
          (if (and (:dirty? s) (not= :discard (:on-dirty s)))
            (if (= :stay-unlocked (:on-dirty s))
              (postpone! :dirty)
              (if (try (write-file! vault-id a) true (catch Throwable _ false))
                (do (lock-now! vault-id a) [reason])
                (postpone! :save-failed)))
            (do (lock-now! vault-id a) [reason])))))))
```

`signet.vault.file/ms-until-due` in `src/signet/vault/file.clj`:

```clojure
(defn- ms-until-due
  "Milliseconds until s is due to lock (0 when due), or nil when it never
   is. Pure."
  [{:keys [locked? last-used unlocked-at idle-timeout max-unlocked]} now]
  (when-not locked?
    (let [ds (remove nil? [(when (and idle-timeout last-used) (- (+ last-used idle-timeout) now))
                           (when (and max-unlocked unlocked-at) (- (+ unlocked-at max-unlocked) now))])]
      (when (seq ds) (max 0 (apply min ds))))))
```

`signet.vault.file/notify!` in `src/signet/vault/file.clj`:

```clojure
(defn- notify!
  "Call :on-lock with vault-id and the event's reason, ignoring its
   errors (it runs on the timer thread, or inside a key use).
   Impure: whatever :on-lock does."
  [a vault-id event]
  (when-let [f (and event (:on-lock @a))]
    (try (f vault-id (first event)) (catch Throwable _ nil))))
```

`signet.vault.file/now-ms` in `src/signet/vault/file.clj`:

```clojure
(defn- now-ms
  "Now, on file state s's clock (:clock, for tests). Impure: reads it."
  [s]
  ((or (:clock s) default-clock)))
```

`signet.vault/file-state` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc file-state
  "INTERNAL: the atom holding vault-id's file state (nil: no file).
   Impure: reads the vault registry.
   Throws ex-info {:type ::unknown-vault}."
  [vault-id]
  (:file (vault vault-id)))
```

`signet.vault.file/default-clock` in `src/signet/vault/file.clj`:

```clojure
(defn- default-clock
  "Milliseconds on a monotonic clock. Impure: reads the clock."
  []
  (quot (System/nanoTime) 1000000))
```

`signet.vault.file/lock-due` in `src/signet/vault/file.clj`:

```clojure
(defn- lock-due
  "Why file state s should lock at time now: :idle, :max-unlocked, or nil.
   Pure."
  [{:keys [locked? last-used unlocked-at idle-timeout max-unlocked]} now]
  (when-not locked?
    (cond
      (and max-unlocked unlocked-at (>= (- now unlocked-at) max-unlocked)) :max-unlocked
      (and idle-timeout last-used (>= (- now last-used) idle-timeout))      :idle)))
```

`signet.vault.file/lock-now!` in `src/signet/vault/file.clj`:

```clojure
(defn- lock-now!
  "Clear vault-id and mark its file state locked. Call inside (locking a).
   Impure: destroys the vault's secrets, writes the file state, stops the
   timer."
  [vault-id a]
  (vault/clear! vault-id)
  (let [t (:timer @a)]
    (swap! a assoc :locked? true :dirty? false :mk nil :unlocked-by nil :timer nil
           :unlocked-at nil :last-used nil :unlock (:unlock (:file @a)))
    (when (and t (not= t (Thread/currentThread))) (.interrupt ^Thread t))))
```

`signet.vault.file/write-file!` in `src/signet/vault/file.clj`:

```clojure
(defn- write-file!
  "Snapshot the vault, encrypt it and write the file. Impure: reads the
   vault, draws a salt, writes the file and the file state."
  [vault-id a]
  (let [{:keys [path unlock mk]} @a
        salt (impl/random-bytes 24)
        k    (save-key vault-id mk salt)]
    (try
      (let [content (vault/snapshot vault-id (fn [i kid alg]
                                               {:key k :nonce (nonce (inc i)) :aad (secret-aad kid alg)}))
            header  {:type :signet/vault-file :v 1 :unlock unlock :salt salt}
            f       (assoc header :body (vault/aead-encrypt
                                         k (nonce 0) (cedn/canonical-bytes content)
                                         (cedn/canonical-bytes header)))]
        (write-atomically! path (cedn/canonical-str f))
        (swap! a assoc :file f :dirty? false)
        nil)
      (finally (vault/destroy-temp! k)))))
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

`signet.impl/random-bytes` in `src/signet/impl.clj`:

```clojure
(def random-bytes (f 'random-bytes))
```

`signet.vault.file/nonce` in `src/signet/vault/file.clj`:

```clojure
(defn- nonce
  "The 12-byte big-endian AEAD nonce for counter i. Pure."
  ^bytes [i]
  (let [n (byte-array 12)]
    (doseq [j (range 8)]
      (aset-byte n (- 11 j) (unchecked-byte (bit-shift-right i (* 8 j)))))
    n))
```

`signet.vault.file/save-key` in `src/signet/vault/file.clj`:

```clojure
(defn- save-key
  "k = HKDF(MK, salt, \"signet/vault-file/v1/save\"), in the vault: a
   temporary entry, which the caller destroys (vault/destroy-temp!).
   Impure: reads the master key, writes the vault.
   Throws :signet.vault/vault-locked when the vault no longer holds MK."
  [vault-id mk salt]
  (vault/derive! vault-id (vault/internal-handle vault-id mk) salt (utf8 "signet/vault-file/v1/save") 32))
```

`signet.vault.file/secret-aad` in `src/signet/vault/file.clj`:

```clojure
(defn- secret-aad ^bytes [kid alg] (cedn/canonical-bytes {:kid kid :alg alg}))
```

`signet.vault.file/write-atomically!` in `src/signet/vault/file.clj`:

```clojure
(defn- write-atomically!
  "Write text to path: to a temporary file in the same directory (mode
   0600 where the file system has POSIX permissions), then an atomic
   rename over path. Impure: writes files."
  [path ^String text]
  (let [target (.toAbsolutePath (.toPath (io/file path)))
        dir    (.getParent target)
        attrs  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                           (PosixFilePermissions/fromString "rw-------"))])
        tmp    (try (Files/createTempFile dir ".signet-vault-" ".tmp" attrs)
                    (catch UnsupportedOperationException _
                      (Files/createTempFile dir ".signet-vault-" ".tmp" (into-array FileAttribute []))))]
    (try
      (Files/write tmp (utf8 text) (into-array OpenOption []))
      (Files/move tmp target (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE
                                                     StandardCopyOption/REPLACE_EXISTING]))
      (finally (Files/deleteIfExists tmp)))))
```

`signet.vault/aead-encrypt` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc aead-encrypt
  "INTERNAL to signet.session: ChaCha20-Poly1305 of plaintext under h's key
   with the caller's nonce (12 bytes) and aad (nil for none). The caller
   owns nonce uniqueness. Impure: reads the vault."
  [h nonce plaintext aad]
  (run-op h "aead-encrypt" (fn [p kid] (-aead-encrypt p kid nonce plaintext aad))))
```

`signet.vault/clear!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc clear!
  "INTERNAL: destroy every secret vault-id holds (identity keys, shared
   and password keys, session entries, its own secrets) and empty its
   public side, defaults and metadata. The file state stays.
   Impure: writes the vault."
  [vault-id]
  (let [v (vault vault-id)]
    (with-write v #(doseq [kid (-kids (:provider v))] (-destroy! (:provider v) kid)))
    (reset! (:public v) {})
    (reset! (:defaults v) {})
    (reset! (:shared v) {})
    (reset! (:session v) {})
    (reset! (:internal v) #{})
    (reset! (:temporary v) #{})
    nil))
```

`signet.vault/destroy-temp!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc destroy-temp!
  "INTERNAL: destroy temporary entry t (nil: nothing). Only its creator
   knows it, so this takes no gate. Impure: writes the vault. Returns nil."
  [t]
  (when t
    (let [v (vault (:vault t))]
      (-destroy! (:provider v) (:kid t))
      (swap! (:temporary v) disj (:kid t))))
  nil)
```

`signet.vault/snapshot` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc snapshot
  "INTERNAL: what a vault file saves, as
     {:public [kid …] :secrets [{:kid :alg :wrapped} …] :default-signing kid}
   Each identity key is wrapped inside the provider with the parameters
   (wrap-params i kid alg) gives, {:key handle :nonce :aad}, the key an
   entry of the same vault;
   the result is stored as :wrapped. Impure: reads the vault."
  [vault-id wrap-params]
  (let [v    (vault vault-id)
        p    (:provider v)
        kids (sort (filter #(and (not (hidden? v %)) (#{:ed25519 :x25519} (-alg p %))) (-kids p)))]
    (with-read v (fn [] {:public          (vec (sort (keys @(:public v))))
                         :secrets         (vec (map-indexed (fn [i kid]
                                                              (let [alg (-alg p kid)]
                                                                {:kid kid :alg alg
                                                                 :wrapped (let [{k :key :keys [nonce aad]} (wrap-params i kid alg)]
                                                                            (-wrap p kid (entry-or-bytes v k) nonce aad))}))
                                                            kids))
                         :default-signing (:kid (:signing @(:defaults v)))}))))
```

`signet.vault/vaults` in `src/signet/vault.cljc`:

```clojure
(defonce ^:private vaults (atom {}))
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

`signet.vault.file/utf8` in `src/signet/vault/file.clj`:

```clojure
(defn- utf8 ^bytes [^String s] (.getBytes s "UTF-8"))
```

`signet.vault/-aead-encrypt` in `src/signet/vault.cljc`:

```clojure
(-aead-encrypt [p kid nonce plaintext aad] "ChaCha20-Poly1305 of plaintext under kid's key: the ciphertext.")
```

`signet.vault/-alg` in `src/signet/vault.cljc`:

```clojure
(-alg [p kid] "The algorithm of kid (:ed25519 or :x25519).")
```

`signet.vault/-destroy!` in `src/signet/vault.cljc`:

```clojure
(-destroy! [p kid] "Wipe and forget kid's material. Returns true if it held kid.")
```

More project functions it calls (source left out for space): `signet.vault/-kids`, `signet.vault/-wrap`, `signet.vault/derive!`, `signet.vault/entry-or-bytes`, `signet.vault/hidden?`, `signet.vault/internal-handle`, `signet.vault/run-op`, `signet.vault/with-read`, `signet.vault/with-write`, `signet.impl/backend`, `signet.impl/backend-ns`, `signet.vault/*held*`, `signet.vault/->handle`, `signet.vault/-hkdf`, `signet.vault/check-handle`, `signet.vault/gate-permits`, `signet.vault/handle?`, `signet.vault/internal-op`, `signet.vault/note-inputs!`, `signet.vault/note-use!`, `signet.vault/provider-of`, `signet.vault/quiet?`, `signet.vault/session-entry?`, `signet.vault/with-new-temps`, `signet.vault/->KeyHandle`, `signet.vault/-has?`, `signet.vault/KeyHandle`, `signet.vault/locked?*`, `signet.vault/new-entry-id`, `signet.vault/throw-locked`

Library functions it calls, directly or through the project functions above: `cedn.core/canonical-bytes`, `cedn.core/canonical-str`, `cljs.core/=`, `cljs.core/and`, `cljs.core/atom`, `cljs.core/contains?`, `cljs.core/deref`, `cljs.core/disj`, `cljs.core/do`, `cljs.core/doseq`, `cljs.core/ex-info`, `cljs.core/filter`, `cljs.core/first`, `cljs.core/fn`, `cljs.core/fn*`, `cljs.core/get`, `cljs.core/if`, `cljs.core/instance?`, `cljs.core/into`, `cljs.core/keys`, `cljs.core/let`, `cljs.core/map-indexed`, `cljs.core/mapv`, `cljs.core/not`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/reduce`, `cljs.core/repeatedly`, `cljs.core/reset!`, `cljs.core/some`, `cljs.core/sort`, `cljs.core/str`, `cljs.core/swap!`, `cljs.core/throw`, `cljs.core/try`, `cljs.core/type`, `cljs.core/vec`, `cljs.core/when`, `cljs.core/when-let`, `cljs.core/when-not`, `clojure.core/*`, `clojure.core/+`, `clojure.core/-`, `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/>=`, `clojure.core/and`, `clojure.core/apply`, `clojure.core/aset-byte`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/binding`, `clojure.core/bit-shift-right`, `clojure.core/byte-array`, `clojure.core/case`, `clojure.core/cond`, `clojure.core/contains?`, `clojure.core/deref`, `clojure.core/disj`, `clojure.core/do`, `clojure.core/doseq`, `clojure.core/ex-info`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/identical?`, `clojure.core/if`, `clojure.core/inc`, `clojure.core/instance?`, `clojure.core/int`, `clojure.core/into`, `clojure.core/into-array`, `clojure.core/keys`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/locking`, `clojure.core/long`, `clojure.core/loop`, `clojure.core/map-indexed`, `clojure.core/mapv`, `clojure.core/max`, `clojure.core/min`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not-empty`, `clojure.core/not=`, `clojure.core/ns-resolve`, `clojure.core/or`, `clojure.core/pos?`, `clojure.core/pr-str`, `clojure.core/quot`, `clojure.core/range`, `clojure.core/recur`, `clojure.core/reduce`, `clojure.core/remove`, `clojure.core/repeatedly`, `clojure.core/reset!`, `clojure.core/seq`, `clojure.core/some`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/sort`, `clojure.core/str`, `clojure.core/swap!`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/unchecked-byte`, `clojure.core/vec`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`, `clojure.java.io/file`

---

### 41. signet.vault.file/symbol-value

Defined in `src/signet/vault/file.clj`:

```clojure
(defn- symbol-value
  "The Crockford value of ASCII byte c (case-insensitive; O is 0, I and L
   are 1), :skip for a separator, nil for anything else. Pure."
  [c]
  (let [ch (Character/toUpperCase (char (bit-and c 0xff)))]
    (cond
      (#{\- \space} ch) :skip
      (= \O ch)         0
      (#{\I \L} ch)     1
      :else             (let [i (.indexOf ^String crockford (str ch))] (when-not (neg? i) i)))))
```

Project functions it calls, directly or indirectly (source):

`signet.vault.file/crockford` in `src/signet/vault/file.clj`:

```clojure
(def ^:private crockford "0123456789ABCDEFGHJKMNPQRSTVWXYZ")
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/=`, `clojure.core/bit-and`, `clojure.core/char`, `clojure.core/cond`, `clojure.core/let`, `clojure.core/neg?`, `clojure.core/str`, `clojure.core/when-not`

---

### 42. signet.vault.file/nonce

Defined in `src/signet/vault/file.clj`:

```clojure
(defn- nonce
  "The 12-byte big-endian AEAD nonce for counter i. Pure."
  ^bytes [i]
  (let [n (byte-array 12)]
    (doseq [j (range 8)]
      (aset-byte n (- 11 j) (unchecked-byte (bit-shift-right i (* 8 j)))))
    n))
```

Library functions it calls, directly or through the project functions above: `clojure.core/*`, `clojure.core/-`, `clojure.core/aset-byte`, `clojure.core/bit-shift-right`, `clojure.core/byte-array`, `clojure.core/doseq`, `clojure.core/let`, `clojure.core/range`, `clojure.core/unchecked-byte`

---

### 43. signet.vault/blank?

Defined in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc blank?
  "INTERNAL: does vault-id hold nothing (no secrets, no public keys, no
   file)? Impure: reads the vault.
   Throws ex-info {:type ::unknown-vault}."
  [vault-id]
  (let [v (vault vault-id)]
    (and (empty? (-kids (:provider v))) (empty? @(:public v)) (nil? @(:file v)))))
```

Project functions it calls, directly or indirectly (source):

`signet.vault/-kids` in `src/signet/vault.cljc`:

```clojure
(-kids [p] "The kids this provider holds.")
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

`signet.vault/vaults` in `src/signet/vault.cljc`:

```clojure
(defonce ^:private vaults (atom {}))
```

Library functions it calls, directly or through the project functions above: `cljs.core/and`, `cljs.core/atom`, `cljs.core/deref`, `cljs.core/empty?`, `cljs.core/ex-info`, `cljs.core/get`, `cljs.core/let`, `cljs.core/nil?`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/str`, `cljs.core/throw`, `clojure.core/and`, `clojure.core/atom`, `clojure.core/deref`, `clojure.core/empty?`, `clojure.core/ex-info`, `clojure.core/get`, `clojure.core/let`, `clojure.core/nil?`, `clojure.core/or`, `clojure.core/pr-str`, `clojure.core/str`, `clojure.core/throw`

---

### 44. signet.shared/commitment

Defined in `src/signet/shared.clj`:

```clojure
(defn- commitment
  "The key commitment for message key k (a temporary entry): HMAC-SHA-256
   in the vault. Impure: reads the vault."
  ^bytes [k] (vault/hmac k (utf8 "signet/shared/v1/commit")))
```

Project functions it calls, directly or indirectly (source):

`signet.shared/utf8` in `src/signet/shared.clj`:

```clojure
(defn- utf8
  "The UTF-8 bytes of s. Pure."
  ^bytes [^String s] (.getBytes s "UTF-8"))
```

`signet.vault/hmac` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc hmac
  "INTERNAL: HMAC-SHA-256 tag (public bytes) of data under h's key (a key
   commitment, a derived kid, a MAC). Impure: reads the vault.
   Throws ::not-a-handle, ::unknown-vault, ::destroyed-key."
  [h data]
  (run-op h "hmac" (fn [p kid] (-hmac p kid data))))
```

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

### 45. signet.vault.file/save!

Defined in `src/signet/vault/file.clj`:

```clojure
(defn save!
  "Write vault-id's vault file: its identity keys, public side and default
   signing key, encrypted (see the namespace docstring). Atomic: a crash
   leaves the old file or the new one.
   Impure: reads the vault, draws from the CSPRNG, writes the file.
   Throws ex-info {:type ::no-file} when the vault has no file,
   {:type :signet.vault/vault-locked} when it is locked, and I/O errors."
  [vault-id]
  (let [a (unlocked-state vault-id)]
    (locking a (write-file! vault-id a))
    nil))
```

Project functions it calls, directly or indirectly (source):

`signet.vault.file/unlocked-state` in `src/signet/vault/file.clj`:

```clojure
(defn- unlocked-state
  "vault-id's file state atom, which must be unlocked. Impure: reads the vault.
   Throws ex-info {:type ::no-file} or {:type :signet.vault/vault-locked}."
  [vault-id]
  (let [a (state vault-id)]
    (when (:locked? @a)
      (throw (ex-info (str "Vault " (pr-str vault-id) " is locked: unlock it first")
                      {:type :signet.vault/vault-locked :vault vault-id})))
    a))
```

`signet.vault.file/write-file!` in `src/signet/vault/file.clj`:

```clojure
(defn- write-file!
  "Snapshot the vault, encrypt it and write the file. Impure: reads the
   vault, draws a salt, writes the file and the file state."
  [vault-id a]
  (let [{:keys [path unlock mk]} @a
        salt (impl/random-bytes 24)
        k    (save-key vault-id mk salt)]
    (try
      (let [content (vault/snapshot vault-id (fn [i kid alg]
                                               {:key k :nonce (nonce (inc i)) :aad (secret-aad kid alg)}))
            header  {:type :signet/vault-file :v 1 :unlock unlock :salt salt}
            f       (assoc header :body (vault/aead-encrypt
                                         k (nonce 0) (cedn/canonical-bytes content)
                                         (cedn/canonical-bytes header)))]
        (write-atomically! path (cedn/canonical-str f))
        (swap! a assoc :file f :dirty? false)
        nil)
      (finally (vault/destroy-temp! k)))))
```

`signet.impl/random-bytes` in `src/signet/impl.clj`:

```clojure
(def random-bytes (f 'random-bytes))
```

`signet.vault.file/nonce` in `src/signet/vault/file.clj`:

```clojure
(defn- nonce
  "The 12-byte big-endian AEAD nonce for counter i. Pure."
  ^bytes [i]
  (let [n (byte-array 12)]
    (doseq [j (range 8)]
      (aset-byte n (- 11 j) (unchecked-byte (bit-shift-right i (* 8 j)))))
    n))
```

`signet.vault.file/save-key` in `src/signet/vault/file.clj`:

```clojure
(defn- save-key
  "k = HKDF(MK, salt, \"signet/vault-file/v1/save\"), in the vault: a
   temporary entry, which the caller destroys (vault/destroy-temp!).
   Impure: reads the master key, writes the vault.
   Throws :signet.vault/vault-locked when the vault no longer holds MK."
  [vault-id mk salt]
  (vault/derive! vault-id (vault/internal-handle vault-id mk) salt (utf8 "signet/vault-file/v1/save") 32))
```

`signet.vault.file/secret-aad` in `src/signet/vault/file.clj`:

```clojure
(defn- secret-aad ^bytes [kid alg] (cedn/canonical-bytes {:kid kid :alg alg}))
```

`signet.vault.file/state` in `src/signet/vault/file.clj`:

```clojure
(defn- state
  "vault-id's file state atom. Impure: reads the vault.
   Throws ex-info {:type ::no-file} when the vault has no file, and
   :signet.vault/unknown-vault."
  [vault-id]
  (let [a (vault/file-state vault-id)]
    (when-not @a
      (throw (ex-info (str "Vault " (pr-str vault-id) " has no file (see create! and open!)")
                      {:type ::no-file :vault vault-id})))
    a))
```

`signet.vault.file/write-atomically!` in `src/signet/vault/file.clj`:

```clojure
(defn- write-atomically!
  "Write text to path: to a temporary file in the same directory (mode
   0600 where the file system has POSIX permissions), then an atomic
   rename over path. Impure: writes files."
  [path ^String text]
  (let [target (.toAbsolutePath (.toPath (io/file path)))
        dir    (.getParent target)
        attrs  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                                           (PosixFilePermissions/fromString "rw-------"))])
        tmp    (try (Files/createTempFile dir ".signet-vault-" ".tmp" attrs)
                    (catch UnsupportedOperationException _
                      (Files/createTempFile dir ".signet-vault-" ".tmp" (into-array FileAttribute []))))]
    (try
      (Files/write tmp (utf8 text) (into-array OpenOption []))
      (Files/move tmp target (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE
                                                     StandardCopyOption/REPLACE_EXISTING]))
      (finally (Files/deleteIfExists tmp)))))
```

`signet.vault/aead-encrypt` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc aead-encrypt
  "INTERNAL to signet.session: ChaCha20-Poly1305 of plaintext under h's key
   with the caller's nonce (12 bytes) and aad (nil for none). The caller
   owns nonce uniqueness. Impure: reads the vault."
  [h nonce plaintext aad]
  (run-op h "aead-encrypt" (fn [p kid] (-aead-encrypt p kid nonce plaintext aad))))
```

`signet.vault/destroy-temp!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc destroy-temp!
  "INTERNAL: destroy temporary entry t (nil: nothing). Only its creator
   knows it, so this takes no gate. Impure: writes the vault. Returns nil."
  [t]
  (when t
    (let [v (vault (:vault t))]
      (-destroy! (:provider v) (:kid t))
      (swap! (:temporary v) disj (:kid t))))
  nil)
```

`signet.vault/snapshot` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc snapshot
  "INTERNAL: what a vault file saves, as
     {:public [kid …] :secrets [{:kid :alg :wrapped} …] :default-signing kid}
   Each identity key is wrapped inside the provider with the parameters
   (wrap-params i kid alg) gives, {:key handle :nonce :aad}, the key an
   entry of the same vault;
   the result is stored as :wrapped. Impure: reads the vault."
  [vault-id wrap-params]
  (let [v    (vault vault-id)
        p    (:provider v)
        kids (sort (filter #(and (not (hidden? v %)) (#{:ed25519 :x25519} (-alg p %))) (-kids p)))]
    (with-read v (fn [] {:public          (vec (sort (keys @(:public v))))
                         :secrets         (vec (map-indexed (fn [i kid]
                                                              (let [alg (-alg p kid)]
                                                                {:kid kid :alg alg
                                                                 :wrapped (let [{k :key :keys [nonce aad]} (wrap-params i kid alg)]
                                                                            (-wrap p kid (entry-or-bytes v k) nonce aad))}))
                                                            kids))
                         :default-signing (:kid (:signing @(:defaults v)))}))))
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

`signet.vault.file/utf8` in `src/signet/vault/file.clj`:

```clojure
(defn- utf8 ^bytes [^String s] (.getBytes s "UTF-8"))
```

`signet.vault/-aead-encrypt` in `src/signet/vault.cljc`:

```clojure
(-aead-encrypt [p kid nonce plaintext aad] "ChaCha20-Poly1305 of plaintext under kid's key: the ciphertext.")
```

`signet.vault/-alg` in `src/signet/vault.cljc`:

```clojure
(-alg [p kid] "The algorithm of kid (:ed25519 or :x25519).")
```

`signet.vault/-destroy!` in `src/signet/vault.cljc`:

```clojure
(-destroy! [p kid] "Wipe and forget kid's material. Returns true if it held kid.")
```

`signet.vault/-kids` in `src/signet/vault.cljc`:

```clojure
(-kids [p] "The kids this provider holds.")
```

`signet.vault/-wrap` in `src/signet/vault.cljc`:

```clojure
(-wrap [p kid key-id nonce aad] "kid's material encrypted (impl/wrap-material) under entry key-id's key: public bytes.")
```

`signet.vault/derive!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc derive!
  "INTERNAL: HKDF-SHA-256 (n bytes) inside vault-id's provider. ikm and
   salt are handles of entries in vault-id, or public bytes. The output is
   a new temporary entry; returns its handle (release with destroy-temp!).
   Works on a locked vault for the entries it holds (unlocking needs it).
   Impure: reads and writes the vault.
   Throws ::unknown-vault, ::wrong-vault, ::destroyed-key, ::vault-locked."
  [vault-id ikm salt info n]
  (let [v (vault vault-id)]
    (note-inputs! v [ikm salt])
    (first (with-new-temps v 1 (fn [[id]]
                                 (with-read v #(-hkdf (:provider v) (entry-or-bytes v ikm) (entry-or-bytes v salt)
                                                      info [[id :temporary n]])))))))
```

`signet.vault/entry-or-bytes` in `src/signet/vault.cljc`:

```clojure
(defn- entry-or-bytes
  "An operation input in vault v: a handle's entry id (the entry must be
   in v and held), or public bytes as they are. Impure: reads the vault.
   Throws ex-info {:type ::wrong-vault} for a handle of another vault, and
   what provider-of throws."
  [v x]
  (if (handle? x)
    (do (when-not (= (:id v) (:vault x))
          (throw (ex-info "An operation's entries must all be in one vault"
                          {:type ::wrong-vault :vault (:id v) :got (:vault x)})))
        (provider-of x)
        (:kid x))
    x))
```

`signet.vault/file-state` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc file-state
  "INTERNAL: the atom holding vault-id's file state (nil: no file).
   Impure: reads the vault registry.
   Throws ex-info {:type ::unknown-vault}."
  [vault-id]
  (:file (vault vault-id)))
```

`signet.vault/hidden?` in `src/signet/vault.cljc`:

```clojure
(defn- hidden?
  "Is kid a session entry, one of the vault's own secrets or a temporary
   entry? Such entries never get a handle. Impure: reads the vault."
  [v kid] (or (session-entry? v kid) (quiet? v kid)))
```

`signet.vault/internal-handle` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc internal-handle
  "INTERNAL: a handle to the vault's own secret id, for operations
   (derive!); never given out. Impure: reads the vault.
   Throws ex-info {:type ::vault-locked} when the vault does not hold it."
  [vault-id id]
  (internal-op vault-id id (fn [_ _] (->handle vault-id id))))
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

`signet.vault/vault` in `src/signet/vault.cljc`:

```clojure
(defn- vault
  "The vault named id. Throws ::unknown-vault, never falls back.
   Impure: reads the vault registry."
  [id]
  (or (get @vaults id)
      (throw (ex-info (str "Unknown vault " (pr-str id)) {:type ::unknown-vault :vault id}))))
```

More project functions it calls (source left out for space): `signet.vault/with-read`, `signet.impl/backend`, `signet.impl/backend-ns`, `signet.vault/*held*`, `signet.vault/->handle`, `signet.vault/-hkdf`, `signet.vault/check-handle`, `signet.vault/handle?`, `signet.vault/internal-op`, `signet.vault/note-inputs!`, `signet.vault/note-use!`, `signet.vault/provider-of`, `signet.vault/quiet?`, `signet.vault/session-entry?`, `signet.vault/vaults`, `signet.vault/with-new-temps`, `signet.vault/->KeyHandle`, `signet.vault/-has?`, `signet.vault/KeyHandle`, `signet.vault/locked?*`, `signet.vault/new-entry-id`, `signet.vault/throw-locked`, `signet.encoding/bytes->base64url`

Library functions it calls, directly or through the project functions above: `cedn.core/canonical-bytes`, `cedn.core/canonical-str`, `cljs.core/=`, `cljs.core/and`, `cljs.core/atom`, `cljs.core/boolean`, `cljs.core/contains?`, `cljs.core/deref`, `cljs.core/disj`, `cljs.core/do`, `cljs.core/doseq`, `cljs.core/ex-info`, `cljs.core/filter`, `cljs.core/first`, `cljs.core/fn`, `cljs.core/fn*`, `cljs.core/get`, `cljs.core/if`, `cljs.core/instance?`, `cljs.core/into`, `cljs.core/keys`, `cljs.core/let`, `cljs.core/map-indexed`, `cljs.core/mapv`, `cljs.core/not`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/reduce`, `cljs.core/repeatedly`, `cljs.core/some`, `cljs.core/sort`, `cljs.core/str`, `cljs.core/swap!`, `cljs.core/throw`, `cljs.core/try`, `cljs.core/type`, `cljs.core/vec`, `cljs.core/when`, `cljs.core/when-let`, `cljs.core/when-not`, `clojure.core/*`, `clojure.core/-`, `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/and`, `clojure.core/aset-byte`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/binding`, `clojure.core/bit-shift-right`, `clojure.core/boolean`, `clojure.core/byte-array`, `clojure.core/case`, `clojure.core/contains?`, `clojure.core/deref`, `clojure.core/disj`, `clojure.core/do`, `clojure.core/doseq`, `clojure.core/ex-info`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/if`, `clojure.core/inc`, `clojure.core/instance?`, `clojure.core/into`, `clojure.core/into-array`, `clojure.core/keys`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/locking`, `clojure.core/map-indexed`, `clojure.core/mapv`, `clojure.core/not`, `clojure.core/not-empty`, `clojure.core/ns-resolve`, `clojure.core/or`, `clojure.core/pr-str`, `clojure.core/range`, `clojure.core/reduce`, `clojure.core/repeatedly`, `clojure.core/some`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/sort`, `clojure.core/str`, `clojure.core/swap!`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/unchecked-byte`, `clojure.core/vec`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`, `clojure.java.io/file`

Calls the static analysis couldn't resolve to a namespace: `js/Error.`

---

### 46. signet.impl.jvm/split-bytes

Defined in `src/signet/impl/jvm.clj`:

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

### 47. signet.impl.jvm-secp256k1/detect-sig-format

Defined in `src/signet/impl/jvm_secp256k1.clj`:

```clojure
(defn detect-sig-format
  "Heuristic on signature length + first byte:
   64 bytes ⇒ :raw; starts with 0x30 + plausible length ⇒ :der; else :unknown.
   Pure."
  [^bytes sig]
  (let [n (alength sig)]
    (cond
      (= n 64)
      :raw

      (and (>= n 8) (= 0x30 (bit-and (aget sig 0) 0xff)))
      :der

      :else
      :unknown)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/=`, `clojure.core/>=`, `clojure.core/aget`, `clojure.core/alength`, `clojure.core/and`, `clojure.core/bit-and`, `clojure.core/cond`, `clojure.core/let`

---

### 48. signet.vault/sign

Defined in `src/signet/vault.cljc`:

```clojure
(defn sign
  "Ed25519 signature (64 bytes) of message bytes with h's key. The seed is
   lent to the signing call only. Impure: reads the vault.
   Throws ::not-a-handle, ::unknown-vault, ::destroyed-key, or
   ::wrong-algorithm for a non-signing key."
  [h message-bytes]
  (run-op h "sign" (fn [p kid]
                     (when-not (= :ed25519 (-alg p kid))
                       (throw (ex-info "sign needs an Ed25519 signing key" {:type ::wrong-algorithm :kid kid})))
                     (-sign p kid message-bytes))))
```

Project functions it calls, directly or indirectly (source):

`signet.vault/-alg` in `src/signet/vault.cljc`:

```clojure
(-alg [p kid] "The algorithm of kid (:ed25519 or :x25519).")
```

`signet.vault/-sign` in `src/signet/vault.cljc`:

```clojure
(-sign [p kid message] "Ed25519 signature (public) of message bytes with kid's seed.")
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

Library functions it calls, directly or through the project functions above: `cljs.core/=`, `cljs.core/and`, `cljs.core/atom`, `cljs.core/boolean`, `cljs.core/contains?`, `cljs.core/deref`, `cljs.core/ex-info`, `cljs.core/fn`, `cljs.core/fn*`, `cljs.core/get`, `cljs.core/instance?`, `cljs.core/let`, `cljs.core/not`, `cljs.core/or`, `cljs.core/pr-str`, `cljs.core/str`, `cljs.core/throw`, `cljs.core/type`, `cljs.core/when`, `cljs.core/when-let`, `cljs.core/when-not`, `clojure.core/.`, `clojure.core/=`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/atom`, `clojure.core/binding`, `clojure.core/boolean`, `clojure.core/contains?`, `clojure.core/deref`, `clojure.core/do`, `clojure.core/ex-info`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/if`, `clojure.core/instance?`, `clojure.core/let`, `clojure.core/not`, `clojure.core/or`, `clojure.core/pr-str`, `clojure.core/str`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`

---

### 49. signet.key/->Secp256k1KeyPair

Defined in `src/signet/key.cljc`:

```clojure
(defrecord Secp256k1KeyPair [type crv x d])
```

---

### 50. signet.password/derive!

Defined in `src/signet/password.clj`:

```clojure
(defn- derive!
  "The password key for password, salt and limits, kept in vault-id;
   returns its handle. Argon2id's output stays in the vault (a temporary
   entry until it becomes the key). Impure: writes the vault, consumes
   password."
  [vault-id ^bytes password ^bytes salt {:keys [opslimit memlimit] :as limits}]
  (let [root (vault/argon2id! vault-id password salt limits)
        kid  (try (kid-of root) (catch Throwable t (vault/destroy-temp! root) (throw t)))]
    (vault/promote! root kid :password {:salt (aclone salt) :opslimit opslimit :memlimit memlimit})))
```

Project functions it calls, directly or indirectly (source):

`signet.password/kid-of` in `src/signet/password.clj`:

```clojure
(defn- kid-of
  "The kid of root key h (a handle: a password key, or a temporary entry):
   HKDF-Expand with the kid label, in the vault. Impure: reads the vault."
  [h]
  (str "urn:signet:password:"
       (enc/bytes->base64url (vault/hmac h (byte-array (concat (utf8 "signet/password/v1/kid") [1]))))))
```

`signet.vault/argon2id!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc argon2id!
  "INTERNAL to signet.password and signet.vault.file: Argon2id (32 bytes)
   of password with salt and limits, as a new temporary entry of vault-id;
   returns its handle (release with destroy-temp!). password is a byte
   array or a nacljc secret, which becomes a temporary entry of vault-id
   (under :sodium in guarded memory) and is consumed; or a password handle
   (import-password!), used inside its own vault, one use taken (the entry
   is destroyed after its last), the result moved to vault-id.
   Impure: writes and reads the providers, consumes password.
   Throws what impl/argon2id throws (:signet.impl/unsupported on the JCA
   backend), and ::destroyed-key for a used-up handle."
  [vault-id password salt limits]
  (if (handle? password)
    (let [claim (claim-password-use! password)]
      (try
        (let [t (first (with-new-temps (vault (:vault password)) 1
                         (fn [[id]] (run-op password "argon2id!"
                                            (fn [p kid] (-argon2id p kid salt limits [id :temporary 32]))))))]
          (transfer! t vault-id))
        (finally (when (= :last claim) (destroy! password)))))
    (let [pt (adopt-temp! vault-id password)
          v  (vault vault-id)]
      (try (first (with-new-temps v 1 (fn [[id]] (with-read v #(-argon2id (:provider v) (:kid pt) salt limits
                                                                          [id :temporary 32])))))
           (finally (destroy-temp! pt))))))
```

`signet.vault/destroy-temp!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc destroy-temp!
  "INTERNAL: destroy temporary entry t (nil: nothing). Only its creator
   knows it, so this takes no gate. Impure: writes the vault. Returns nil."
  [t]
  (when t
    (let [v (vault (:vault t))]
      (-destroy! (:provider v) (:kid t))
      (swap! (:temporary v) disj (:kid t))))
  nil)
```

`signet.vault/promote!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc promote!
  "INTERNAL to signet.shared and signet.password: make temporary entry t
   (a derived root key) the key kid of kind (:shared or :password) in its
   vault, with its public metadata (which records the kind). If the vault
   already holds kid, t is destroyed instead (the same inputs derive the
   same key). Returns kid's handle. Impure: writes the vault.
   Throws ex-info {:type ::unknown-vault} or {:type ::vault-locked} (t is
   destroyed either way)."
  [t kid kind meta]
  (let [vault-id (:vault t)
        v (try (unlocked vault-id)
               (catch #?(:clj Throwable :cljs :default) e (destroy-temp! t) (throw e)))
        p (:provider v)]
    (if (-has? p kid)
      (destroy-temp! t)
      (do (-move! p (:kid t) kid kind)
          (swap! (:temporary v) disj (:kid t))))
    (swap! (:shared v) assoc kid (assoc meta :kind kind))
    (->handle vault-id kid)))
```

`signet.encoding/bytes->base64url` in `src/signet/encoding.cljc`:

```clojure
(defn bytes->base64url
  "Encode byte array to base64url string (no padding).
   Pure."
  [^bytes bs]
  #?(:clj  (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) bs)
     :cljs (throw (js/Error. "Not yet implemented for ClojureScript"))))
```

`signet.password/utf8` in `src/signet/password.clj`:

```clojure
(defn- utf8 ^bytes [^String s] (.getBytes s "UTF-8"))
```

`signet.vault/->handle` in `src/signet/vault.cljc`:

```clojure
(defn- ->handle
  "A KeyHandle for kid in vault-id. Pure."
  [vault-id kid]
  (->KeyHandle :signet/key-handle kid vault-id))
```

`signet.vault/-argon2id` in `src/signet/vault.cljc`:

```clojure
(-argon2id [p kid salt limits out] "Argon2id of kid's material (a password) with salt and limits, into entry out [id alg n].")
```

`signet.vault/-destroy!` in `src/signet/vault.cljc`:

```clojure
(-destroy! [p kid] "Wipe and forget kid's material. Returns true if it held kid.")
```

`signet.vault/-has?` in `src/signet/vault.cljc`:

```clojure
(-has? [p kid] "Does this provider hold kid?")
```

`signet.vault/-move!` in `src/signet/vault.cljc`:

```clojure
(-move! [p from to alg] "File entry from under id to (not held yet), as alg.")
```

`signet.vault/adopt-temp!` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc adopt-temp!
  "INTERNAL: material from outside (a byte array, or a nacljc secret; a
   password, a recovery key, a key record's DH output) as a new temporary
   entry of vault-id, which takes ownership (under :sodium an array moves
   into guarded memory and is wiped at once). Returns its handle; release
   it with destroy-temp!. Works on a locked vault (unlocking needs it).
   Impure: writes the vault, consumes material (also when the vault is
   unknown). Throws ex-info {:type ::unknown-vault}."
  [vault-id material]
  (let [v (try (vault vault-id)
               (catch #?(:clj Throwable :cljs :default) t
                 #?(:clj (impl/destroy-material! material)) (throw t)))]
    (first (with-new-temps v 1 (fn [[id]] (-adopt! (:provider v) id :temporary material))))))
```

`signet.vault/claim-password-use!` in `src/signet/vault.cljc`:

```clojure
(defn- claim-password-use!
  "Take one use of password handle h: :last when it was the last (the
   caller destroys the entry after using it), :more, or :keep (unlimited).
   Atomic, so concurrent callers never share the last use.
   Impure: writes the vault's metadata.
   Throws ex-info {:type ::destroyed-key} when no use is left."
  [h]
  (let [v   (vault (:vault h))
        kid (:kid h)
        [old _] (swap-vals! (:shared v)
                            (fn [m] (let [u (get-in m [kid :uses])]
                                      (if (and u (pos? u)) (assoc-in m [kid :uses] (dec u)) m))))
        u   (get-in old [kid :uses] ::none)]
    (cond
      (nil? u)                   :keep
      (and (number? u) (> u 1))  :more
      (= 1 u)                    :last
      :else (throw (ex-info "This password handle has no use left (destroyed, or used up)"
                            {:type ::destroyed-key :kid kid :vault (:vault h)})))))
```

`signet.vault/destroy!` in `src/signet/vault.cljc`:

```clojure
(defn destroy!
  "Wipe and remove h's secret from its vault. The public key stays on the
   public side. Later use of h throws ::destroyed-key; destroying again is
   a no-op. Impure: writes the vault. Returns nil."
  [h]
  (check-handle h "destroy!")
  (let [v        (vault (:vault h))
        saved?   (and (not (hidden? v (:kid h)))
                      (#{:ed25519 :x25519} (-alg (:provider v) (:kid h))))
        existed? (with-write v #(-destroy! (:provider v) (:kid h)))]
    (swap! (:session v) dissoc (:kid h))
    (swap! (:temporary v) disj (:kid h))
    (swap! (:defaults v) (fn [d] (into {} (remove (fn [[_ x]] (= x h)) d))))
    (when (and existed? saved?) (changed! (:vault h))))
  nil)
```

`signet.vault/handle?` in `src/signet/vault.cljc`:

```clojure
(defn handle?
  "Is x a key handle? Pure."
  [x]
  (instance? KeyHandle x))
```

`signet.vault/hmac` in `src/signet/vault.cljc`:

```clojure
(defn ^:no-doc hmac
  "INTERNAL: HMAC-SHA-256 tag (public bytes) of data under h's key (a key
   commitment, a derived kid, a MAC). Impure: reads the vault.
   Throws ::not-a-handle, ::unknown-vault, ::destroyed-key."
  [h data]
  (run-op h "hmac" (fn [p kid] (-hmac p kid data))))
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

`signet.vault/transfer!` in `src/signet/vault.cljc`:

```clojure
(defn- transfer!
  "Temporary entry t as a temporary entry of vault-id: t itself when it is
   there already, else its material copied across (-export, adopted, and
   wiped on the way) and t destroyed. Impure: reads and writes both vaults."
  [t vault-id]
  (if (= vault-id (:vault t))
    t
    (let [m (try (-export (:provider (vault (:vault t))) (:kid t))
                 (finally (destroy-temp! t)))]
      (adopt-temp! vault-id m))))
```

`signet.vault/unlocked` in `src/signet/vault.cljc`:

```clojure
(defn- unlocked
  "The vault named id, for a write: throws when it is a locked vault file.
   Notes the use (auto-lock). Impure: reads the vault registry, notes a
   use. Throws ex-info {:type ::unknown-vault} or {:type ::vault-locked}."
  [id]
  (let [v (vault id)]
    (note-use! v)
    (when (locked?* v) (throw-locked v))
    v))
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

`signet.vault/with-new-temps` in `src/signet/vault.cljc`:

```clojure
(defn- with-new-temps
  "Register n fresh temporary entry ids in vault v, call (f ids) so the
   provider fills them, and return their handles. On failure the entries
   are destroyed and forgotten. Impure: writes the vault, and what f does.
   Throws what f throws."
  [v n f]
  (let [ids (vec (repeatedly n new-entry-id))]
    ;; tagged first, so the entries are never visible as handles
    (swap! (:temporary v) into ids)
    (try (f ids)
         (mapv #(->handle (:id v) %) ids)
         (catch #?(:clj Throwable :cljs :default) t
           (doseq [id ids] (-destroy! (:provider v) id))
           (swap! (:temporary v) #(reduce disj % ids))
           (throw t)))))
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

`signet.impl/destroy-material!` in `src/signet/impl.clj`:

```clojure
(def destroy-material! (f 'destroy-material!))
```

`signet.vault/*held*` in `src/signet/vault.cljc`:

```clojure
(def ^:private ^:dynamic *held*
  "The gates this thread holds: gate -> :read or :write."
  {})
```

`signet.vault/->KeyHandle` in `src/signet/vault.cljc`:

```clojure
(defrecord KeyHandle [type kid vault])
```

More project functions it calls (source left out for space): `signet.vault/-adopt!`, `signet.vault/-alg`, `signet.vault/-export`, `signet.vault/-hmac`, `signet.vault/KeyHandle`, `signet.vault/changed!`, `signet.vault/check-handle`, `signet.vault/hidden?`, `signet.vault/locked?*`, `signet.vault/new-entry-id`, `signet.vault/note-use!`, `signet.vault/provider-of`, `signet.vault/quiet?`, `signet.vault/throw-locked`, `signet.vault/vaults`, `signet.vault/with-write`, `signet.impl/f`, `signet.impl/random-bytes`, `signet.vault/gate-permits`, `signet.vault/session-entry?`, `signet.impl/backend`, `signet.impl/backend-ns`

Library functions it calls, directly or through the project functions above: `cljs.core/=`, `cljs.core/>`, `cljs.core/and`, `cljs.core/assoc`, `cljs.core/assoc-in`, `cljs.core/atom`, `cljs.core/boolean`, `cljs.core/cond`, `cljs.core/contains?`, `cljs.core/dec`, `cljs.core/deref`, `cljs.core/disj`, `cljs.core/dissoc`, `cljs.core/do`, `cljs.core/doseq`, `cljs.core/ex-info`, `cljs.core/first`, `cljs.core/fn`, `cljs.core/fn*`, `cljs.core/get`, `cljs.core/get-in`, `cljs.core/if`, `cljs.core/instance?`, `cljs.core/into`, `cljs.core/let`, `cljs.core/mapv`, `cljs.core/nil?`, `cljs.core/not`, `cljs.core/number?`, `cljs.core/or`, `cljs.core/pos?`, `cljs.core/pr-str`, `cljs.core/reduce`, `cljs.core/remove`, `cljs.core/repeatedly`, `cljs.core/str`, `cljs.core/swap!`, `cljs.core/swap-vals!`, `cljs.core/throw`, `cljs.core/try`, `cljs.core/type`, `cljs.core/vec`, `cljs.core/when`, `cljs.core/when-let`, `cljs.core/when-not`, `clojure.core/->`, `clojure.core/.`, `clojure.core/=`, `clojure.core/>`, `clojure.core/aclone`, `clojure.core/and`, `clojure.core/assoc`, `clojure.core/assoc-in`, `clojure.core/atom`, `clojure.core/binding`, `clojure.core/boolean`, `clojure.core/byte-array`, `clojure.core/case`, `clojure.core/concat`, `clojure.core/cond`, `clojure.core/contains?`, `clojure.core/dec`, `clojure.core/deref`, `clojure.core/disj`, `clojure.core/dissoc`, `clojure.core/do`, `clojure.core/doseq`, `clojure.core/ex-info`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/get-in`, `clojure.core/if`, `clojure.core/instance?`, `clojure.core/int`, `clojure.core/into`, `clojure.core/keyword`, `clojure.core/let`, `clojure.core/mapv`, `clojure.core/nil?`, `clojure.core/not`, `clojure.core/not-empty`, `clojure.core/ns-resolve`, `clojure.core/number?`, `clojure.core/or`, `clojure.core/pos?`, `clojure.core/pr-str`, `clojure.core/reduce`, `clojure.core/remove`, `clojure.core/repeatedly`, `clojure.core/some->`, `clojure.core/some?`, `clojure.core/str`, `clojure.core/swap!`, `clojure.core/swap-vals!`, `clojure.core/throw`, `clojure.core/try`, `clojure.core/type`, `clojure.core/vec`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/when-not`

Calls the static analysis couldn't resolve to a namespace: `js/Error.`

---

### 51. signet.impl.jvm/bigint->le-bytes

Defined in `src/signet/impl/jvm.clj`:

```clojure
(defn- bigint->le-bytes
  "Convert a non-negative BigInteger to 32 little-endian bytes.
   Pure."
  [^BigInteger n]
  (let [be (.toByteArray n)
        result (byte-array 32)
        ;; BigInteger.toByteArray may have leading sign byte or be shorter than 32
        be-len (alength be)
        ;; Skip leading sign byte if present (when high bit is set, BigInteger adds 0x00)
        src-offset (if (and (> be-len 32) (zero? (aget be 0))) 1 0)
        src-len (- be-len src-offset)
        dst-offset (- 32 (min src-len 32))]
    ;; Copy big-endian bytes into result, then reverse
    (System/arraycopy be src-offset result dst-offset (min src-len 32))
    ;; Reverse in-place → little-endian
    (dotimes [i 16]
      (let [j (- 31 i)
            tmp (aget result i)]
        (aset result i (aget result j))
        (aset result j tmp)))
    result))
```

Library functions it calls, directly or through the project functions above: `clojure.core/-`, `clojure.core/.`, `clojure.core/>`, `clojure.core/aget`, `clojure.core/alength`, `clojure.core/and`, `clojure.core/aset`, `clojure.core/byte-array`, `clojure.core/dotimes`, `clojure.core/if`, `clojure.core/let`, `clojure.core/min`, `clojure.core/zero?`

---

### 52. signet.impl.jvm/ed25519-verify

Defined in `src/signet/impl/jvm.clj`:

```clojure
(defn ed25519-verify
  "Verify an Ed25519 signature. Returns true if valid, false otherwise.

   Catches any JCA exception and returns false — a tampered bit can
   land on an invalid Ed25519 curve point, which JCA reports as
   SignatureException; verifying untrusted input must never crash.
   We catch the broadest Exception class here so this works both on
   JVM Clojure and under babashka's SCI (which doesn't have every
   java.security exception class in its built-in class list).
   Pure. Never throws: a malformed key or signature gives false."
  [pub-bytes message-bytes signature-bytes]
  (try
    (let [;; Reconstruct X.509 DER encoding from raw public key
          x509-header (byte-array [0x30 0x2a 0x30 0x05 0x06 0x03 0x2b 0x65
                                   0x70 0x03 0x21 0x00])
          x509-bytes  (byte-array 44)
          _           (System/arraycopy x509-header 0 x509-bytes 0 12)
          _           (System/arraycopy pub-bytes 0 x509-bytes 12 32)
          key-spec    (java.security.spec.X509EncodedKeySpec. x509-bytes)
          kf          (java.security.KeyFactory/getInstance "Ed25519")
          public-key  (.generatePublic kf key-spec)
          sig         (Signature/getInstance "Ed25519")]
      (.initVerify sig public-key)
      (.update sig ^bytes message-bytes)
      (.verify sig ^bytes signature-bytes))
    (catch Exception _ false)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/byte-array`, `clojure.core/let`, `clojure.core/try`

---

### 53. mcp-http.session/cleanup-expired-sessions!

Defined in `modules/mcp-http/src/mcp_http/session.clj`:

```clojure
(defn cleanup-expired-sessions!
  "Remove all expired sessions.

   Arguments:
     timeout-ms - Session timeout in milliseconds

   Returns:
     Number of sessions cleaned up."
  [timeout-ms]
  (let [all-sessions @sessions
        expired-ids (->> all-sessions
                         (filter (fn [[_ session]] (expired? session timeout-ms)))
                         (map first))]
    (when (seq expired-ids)
      (log/log! {:level :info
                 :id    ::cleanup-expired
                 :msg   "Cleaning up expired sessions"
                 :data  {:count (count expired-ids)}}))
    (doseq [session-id expired-ids]
           (destroy-session! session-id))
    (count expired-ids)))
```

Project functions it calls, directly or indirectly (source):

`mcp-http.session/destroy-session!` in `modules/mcp-http/src/mcp_http/session.clj`:

```clojure
(defn destroy-session!
  "Destroy a session and close all its SSE channels.

   Arguments:
     session-id - Session identifier string

   Returns:
     true if session was destroyed, false if not found."
  [session-id]
  (if-let [session (get-session session-id)]
          (do
      ;; Close all SSE channels for this session
           (doseq [channel (:sse-channels session)]
                  (try
                   (http/close channel)
                   (catch Exception e
                          (log/log! {:level :warn
                                     :id    ::channel-close-failed
                                     :msg   "Failed to close SSE channel"
                                     :error e}))))
           (swap! sessions dissoc session-id)
           (log/log! {:level :info
                      :id    ::session-destroyed
                      :msg   "Session destroyed"
                      :data  {:session-id session-id}})
           true)
          false))
```

`mcp-http.session/expired?` in `modules/mcp-http/src/mcp_http/session.clj`:

```clojure
(defn- expired?
  "Check if session has expired based on timeout.

   Arguments:
     session    - Session data map
     timeout-ms - Timeout in milliseconds

   Returns:
     true if session has expired."
  [session timeout-ms]
  (let [last-activity (:last-activity session)
        now (util/current-time-ms)]
    (>= (- now last-activity) timeout-ms)))
```

`mcp-http.session/sessions` in `modules/mcp-http/src/mcp_http/session.clj`:

```clojure
(defonce ^:private sessions (atom {}))
```

`http-core.util/current-time-ms` in `modules/http-core/src/http_core/util.clj`:

```clojure
(defn current-time-ms
  "Current time in milliseconds since epoch."
  []
  (System/currentTimeMillis))
```

`mcp-http.session/get-session` in `modules/mcp-http/src/mcp_http/session.clj`:

```clojure
(defn get-session
  "Get session by ID.

   Arguments:
     session-id - Session identifier string

   Returns:
     Session data map or nil if not found."
  [session-id]
  (get @sessions session-id))
```

Library functions it calls, directly or through the project functions above: `clojure.core/-`, `clojure.core/->>`, `clojure.core/>=`, `clojure.core/atom`, `clojure.core/count`, `clojure.core/deref`, `clojure.core/dissoc`, `clojure.core/do`, `clojure.core/doseq`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/get`, `clojure.core/if-let`, `clojure.core/let`, `clojure.core/map`, `clojure.core/seq`, `clojure.core/swap!`, `clojure.core/try`, `clojure.core/when`, `org.httpkit.server/close`, `taoensso.trove/log!`

---

### 54. calculate.engine/enhance-error-message

Defined in `modules/calculate/src/calculate/engine.clj`:

```clojure
(defn- enhance-error-message
  "Enhance error messages with contextual hints based on error patterns"
  [error-msg expr]
  (let [msg (.toLowerCase error-msg)]
    (cond
      ;; Division by zero
      (or (re-find #"divide.*zero" msg)
          (re-find #"infinity" msg))
      {:error error-msg
       :hint "Division by zero detected. Check denominator values."
       :suggestion "Use conditional logic: (if (zero? x) 0 (/ y x))"}

      ;; Undefined symbol
      (re-find #"unable to resolve symbol" msg)
      (let [symbol (second (re-find #"symbol: (\S+)" msg))]
        {:error error-msg
         :hint (str "Function '" symbol "' not found.")
         :suggestion "Check available functions or use 'let' to define variables."
         :available-help "Common functions: +, -, *, /, sqrt, pow, sin, cos, mean, etc."})

      ;; Wrong number of arguments
      (re-find #"wrong number of args" msg)
      {:error error-msg
       :hint "Function called with incorrect number of arguments."
       :suggestion "Check function signature. Example: (pow base exponent) needs 2 args."}

      ;; Type casting errors
      (or (re-find #"cannot be cast" msg)
          (re-find #"class.*cannot be cast" msg))
      {:error error-msg
       :hint "Type mismatch - trying to use incompatible types."
       :suggestion "Ensure numeric values: use (double x) or check input types."}

      ;; Invalid vector/sequence operations
      (re-find #"don't know how to create" msg)
      {:error error-msg
       :hint "Invalid data structure syntax."
       :suggestion "Use vectors [1 2 3] or sequences with functions: (mean [1 2 3])"}

      ;; Date/time parsing errors
      (re-find #"parse" msg)
      {:error error-msg
       :hint "Date/time parsing failed."
       :suggestion "Use ISO format 'YYYY-MM-DD' or unix timestamps (number)."}

      ;; Negative sqrt/log errors
      (re-find #"nan" msg)
      {:error error-msg
       :hint "Mathematical operation resulted in NaN (Not a Number)."
       :suggestion "Check for negative sqrt/log arguments or invalid operations."}

      ;; DeFi specific errors
      (and (re-find #"zero" msg)
           (or (re-find #"pool" expr)
               (re-find #"reserve" expr)
               (re-find #"liquidity" expr)))
      {:error error-msg
       :hint "DeFi calculation error - likely zero pool reserves."
       :suggestion "Ensure pool reserves and liquidity values are non-zero."}

      ;; Generic fallback
      :else
      {:error error-msg
       :hint "Expression evaluation failed."
       :suggestion "Check syntax: use prefix notation like (+ 1 2) not (1 + 2)."})))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`, `clojure.core/and`, `clojure.core/cond`, `clojure.core/let`, `clojure.core/or`, `clojure.core/re-find`, `clojure.core/second`, `clojure.core/str`

---

### 55. bb-mcp-server.protocol.router/register-handler!

Defined in `src/bb_mcp_server/protocol/router.clj`:

```clojure
(defn register-handler!
  "Register a handler function for a JSON-RPC method.

  Args:
  - method-name: String name of the method (e.g., \"initialize\", \"tools/list\")
  - handler-fn: Function that takes a request map and returns a response map

  The handler function should:
  - Accept one argument: the parsed request map
  - Return either:
    - A success response map (use msg/create-response)
    - An error response map (use msg/create-error-response)"
  [method-name handler-fn]
  (log/log! {:level :info :msg "Registering handler" :data {:method method-name}})
  (swap! server-state assoc-in [:handlers method-name] handler-fn)
  (log/log! {:level :debug :msg "Handler registered successfully"
             :data {:method method-name
                    :total-handlers (count (:handlers @server-state))}}))
```

Project functions it calls, directly or indirectly (source):

`bb-mcp-server.protocol.router/server-state` in `src/bb_mcp_server/protocol/router.clj`:

```clojure
(defonce ^:private server-state
         (atom {:initialized false
                :handlers {}}))
```

Library functions it calls, directly or through the project functions above: `clojure.core/assoc-in`, `clojure.core/atom`, `clojure.core/count`, `clojure.core/deref`, `clojure.core/swap!`, `taoensso.trove/log!`

---

### 56. mcp-nrepl.state.results/deliver-error!

Defined in `modules/mcp-nrepl/src/mcp_nrepl/state/results.clj`:

```clojure
(defn deliver-error!
  "Deliver an error for a message."
  [message-id error]
  (when-let [connection-id (find-message-result-connection message-id)]
            (when-let [result-promise (get-in @connection-result-queues [connection-id :result-promises message-id])]
      ;; Deliver error to waiting promise
                      (deliver result-promise {:status :error :error error})
      ;; Store in error results and remove promise
                      (swap! connection-result-queues
                             (fn [queues]
                               (-> queues
                                   (assoc-in [connection-id :error-results message-id]
                                             {:error error})
                                   (update-in [connection-id :result-promises] dissoc message-id))))
                      true)))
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

`mcp-nrepl.state.results/find-message-result-connection` in `modules/mcp-nrepl/src/mcp_nrepl/state/results.clj`:

```clojure
(defn find-message-result-connection
  "Find which connection a message-id belongs to for results.
   Returns connection-id or nil if message not found."
  [message-id]
  (let [queues @connection-result-queues]
    (->> queues
         (filter (fn [[_conn-id queue-state]]
                   (or (contains? (:result-promises queue-state) message-id)
                       (contains? (:completed-results queue-state) message-id)
                       (contains? (:error-results queue-state) message-id))))
         first
         first)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->`, `clojure.core/->>`, `clojure.core/assoc-in`, `clojure.core/atom`, `clojure.core/contains?`, `clojure.core/deliver`, `clojure.core/deref`, `clojure.core/dissoc`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/get-in`, `clojure.core/let`, `clojure.core/or`, `clojure.core/swap!`, `clojure.core/update-in`, `clojure.core/when-let`

---

### 57. mcp-nrepl.state.watchers/start-connection-watchers!

Defined in `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj`:

```clojure
(defn start-connection-watchers!
  "Start watchers for a specific connection (typically called after successful connection)"
  [connection-id]
  (start-receive-watcher! connection-id)
  (log/log! {:level :info
             :id ::connection-watchers-started
             :msg "Started watchers for connection"
             :data {:connection-id connection-id}}))
```

Project functions it calls, directly or indirectly (source):

`mcp-nrepl.state.watchers/start-receive-watcher!` in `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj`:

```clojure
(defn start-receive-watcher!
  "Start the receive watcher for a specific connection.
   Runs in a background thread and listens for incoming responses."
  [connection-id]
  ;; Always stop any existing watcher for this connection first
  (when (get-in @receive-watcher-state [connection-id :running])
    (log/log! {:level :debug
               :id ::receive-stopping-existing
               :msg "Stopping existing watcher for connection"
               :data {:connection-id connection-id}})
    (stop-receive-watcher! connection-id))

  (if-let [raw-connection (conn-state/get-connection-by-id connection-id)]
          (if-let [connection (msg-state/adapt-connection-for-messaging raw-connection)]
                  (do
        ;; Start the background receive thread for this connection
                   (swap! receive-watcher-state assoc connection-id {:running true :connection connection :thread nil})
                   (let [receive-thread (Thread. #(receive-loop! connection-id connection))]
                     (.setDaemon receive-thread true)  ; Daemon thread for clean shutdown
                     (.setName receive-thread (str "nREPL-Receive-Watcher-" connection-id))
                     (.start receive-thread)
                     (swap! receive-watcher-state assoc-in [connection-id :thread] receive-thread)
                     (log/log! {:level :info
                                :id ::receive-watcher-started
                                :msg "Started background receive thread"
                                :data {:connection-id connection-id}})))

                  (log/log! {:level :error
                             :id ::receive-adapt-failed
                             :msg "Failed to adapt connection"
                             :data {:connection-id connection-id}}))

          (log/log! {:level :error
                     :id ::receive-connection-not-found
                     :msg "Connection not found"
                     :data {:connection-id connection-id}})))
```

`mcp-nrepl.state.connection/get-connection-by-id` in `modules/mcp-nrepl/src/mcp_nrepl/state/connection.clj`:

```clojure
(defn get-connection-by-id
  "Get connection details by ID"
  [connection-id]
  (get-in @connection-state [:connections connection-id]))
```

`mcp-nrepl.state.messages/adapt-connection-for-messaging` in `modules/mcp-nrepl/src/mcp_nrepl/state/messages.clj`:

```clojure
(defn adapt-connection-for-messaging
  "Convert connection state format to messaging client format.
   Wraps socket InputStream with PushbackInputStream for bencode compatibility.
   Returns nil for browser connections (they use WebSocket, not socket)."
  [connection]
  (when (and connection (not= :browser (:type connection)))
    (when-let [socket (:socket connection)]
              {:out (.getOutputStream socket)
               :in (java.io.PushbackInputStream. (.getInputStream socket))
               :id (:connection-id connection)
               :socket socket})))
```

`mcp-nrepl.state.watchers/receive-loop!` in `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj`:

```clojure
(defn- receive-loop!
  "Background receive loop that listens for nREPL responses.

   Uses surgically extracted bencode reading logic from messaging.clj
   instead of duplicating the conversion logic."
  [connection-id connection]
  (log/log! {:level :info
             :id ::receive-loop-starting
             :msg "Starting receive loop"
             :data {:connection-id connection-id}})

  (try
   (let [input-stream (:in connection)]
     (while (get-in @receive-watcher-state [connection-id :running])
            (try
          ;; USING EXTRACTED LOGIC: Use messaging/convert-bencode-response (private, but available via namespace)
          ;; Read bencode response from nREPL
             (let [raw-response (bencode.core/read-bencode input-stream)
                ;; Use the same conversion logic as the extracted result-processing-async
                   converted-response (#'messaging/convert-bencode-response raw-response)]
               (log/log! {:level :debug
                          :id ::receive-raw-response
                          :msg "Raw response received"
                          :data {:response converted-response}})

            ;; Process the response
               (process-nrepl-response! converted-response))

             (catch java.io.EOFException _e
                    (log/log! {:level :info
                               :id ::receive-eof
                               :msg "EOF - connection closed"
                               :data {:connection-id connection-id}})
                    (swap! receive-watcher-state assoc-in [connection-id :running] false))

             (catch Exception e
                    (log/log! {:level :error
                               :id ::receive-read-error
                               :msg "Error reading response"
                               :data {:connection-id connection-id :error (.getMessage e) :exception (str e)}})
            ;; Continue the loop unless it's a fatal error
                    (Thread/sleep 100)))))

   (catch Exception e
          (log/log! {:level :error
                     :id ::receive-fatal-error
                     :msg "Fatal error in receive loop"
                     :data {:connection-id connection-id :error (.getMessage e)}})
          (swap! receive-watcher-state assoc-in [connection-id :running] false))

   (finally
    (log/log! {:level :info
               :id ::receive-loop-terminated
               :msg "Receive loop terminated"
               :data {:connection-id connection-id}}))))
```

`mcp-nrepl.state.watchers/receive-watcher-state` in `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj`:

```clojure
(defonce ^{:doc "Per-connection receive watcher state.
                Structure: {connection-id {:running boolean
                                          :thread Thread
                                          :connection connection-object}}"}
 receive-watcher-state
         (atom {}))
```

`mcp-nrepl.state.watchers/stop-receive-watcher!` in `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj`:

```clojure
(defn stop-receive-watcher!
  "Stop the receive watcher background thread for a specific connection"
  [connection-id]
  (when (get-in @receive-watcher-state [connection-id :running])
    (log/log! {:level :info
               :id ::receive-stopping
               :msg "Stopping background receive thread"
               :data {:connection-id connection-id}})

    ;; Signal stop
    (swap! receive-watcher-state assoc-in [connection-id :running] false)

    ;; Wait for thread to finish (with timeout)
    (when-let [thread (get-in @receive-watcher-state [connection-id :thread])]
              (try
               (.join thread 5000)  ; Wait up to 5 seconds
               (when (.isAlive thread)
                 (log/log! {:level :warn
                            :id ::receive-thread-interrupt
                            :msg "Thread didn't stop gracefully, interrupting"
                            :data {:connection-id connection-id}})
                 (.interrupt thread))
               (catch Exception e
                      (log/log! {:level :error
                                 :id ::receive-stop-error
                                 :msg "Error stopping thread"
                                 :data {:connection-id connection-id :error (.getMessage e)}}))))

    ;; Remove connection from state
    (swap! receive-watcher-state dissoc connection-id)
    (log/log! {:level :info
               :id ::receive-watcher-stopped
               :msg "Stopped watcher for connection"
               :data {:connection-id connection-id}})))
```

`mcp-nrepl.client.messaging/convert-bencode-response` in `modules/mcp-nrepl/src/mcp_nrepl/client/messaging.clj`:

```clojure
(defn- convert-bencode-response
  "Convert bencode byte arrays to strings recursively, using keyword keys for maps"
  [obj]
  (cond
    (map? obj) (into {} (map (fn [[k v]] [(keyword (bytes-to-string k)) (convert-bencode-response v)]) obj))
    (vector? obj) (mapv convert-bencode-response obj)
    (seq? obj) (map convert-bencode-response obj)
    :else (bytes-to-string obj)))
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

`mcp-nrepl.state.watchers/process-nrepl-response!` in `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj`:

```clojure
(defn- process-nrepl-response!
  "Process a single nREPL response and deliver to the appropriate promise.
   Accumulates responses per message-id and merges them when 'done' status received."
  [response]
  (let [message-id (:id response)]
    (log/log! {:level :debug
               :id ::receive-processing-response
               :msg "Processing response for message"
               :data {:message-id message-id}})

    (if message-id
      ;; Try to find the pending message
      (if-let [pending-msg (msg-state/get-pending-message message-id)]
        ;; Add this response to the accumulated responses for this message
              (let [current-responses (get pending-msg :accumulated-responses [])
                    updated-responses (conj current-responses response)]

          ;; Update the pending message with accumulated responses
                (msg-state/update-message-status! message-id :partial-response
                                                  :accumulated-responses updated-responses)

          ;; Check if this is a final response (has "done" status)
                (if (and (:status response)
                         (some #(= "done" %) (:status response)))
            ;; Final response - merge all accumulated responses and deliver
                  (let [merged-response (#'messaging/merge-responses updated-responses)]
                    (log/log! {:level :debug
                               :id ::receive-merging-responses
                               :msg "Merging responses"
                               :data {:message-id message-id
                                      :response-count (count updated-responses)
                                      :merged-response merged-response}})

                    (msg-state/update-message-status! message-id :completed
                                                      :completed-at (System/currentTimeMillis))
                    (results/deliver-result! message-id {:status :success :response merged-response})
                    (msg-state/remove-pending-message! message-id)
                    (log/log! {:level :debug
                               :id ::receive-final-delivered
                               :msg "Final merged response delivered"
                               :data {:message-id message-id}}))

            ;; Partial response - just log and continue accumulating
                  (log/log! {:level :debug
                             :id ::receive-accumulated-partial
                             :msg "Accumulated partial response"
                             :data {:message-id message-id :response-count (count updated-responses)}})))

        ;; No pending message found - orphaned response
              (log/log! {:level :warn
                         :id ::receive-orphaned-response
                         :msg "Orphaned response (no pending message)"
                         :data {:message-id message-id}}))

      ;; No message ID in response
      (log/log! {:level :warn
                 :id ::receive-missing-id
                 :msg "Response missing :id field"
                 :data {:response response}}))))
```

`mcp-nrepl.state.messages/get-pending-message` in `modules/mcp-nrepl/src/mcp_nrepl/state/messages.clj`:

```clojure
(defn get-pending-message
  "Get a pending message by ID without removing it."
  [message-id]
  (when-let [connection-id (find-message-connection message-id)]
            (get-in @connection-message-queues [connection-id :pending-messages message-id])))
```

More project functions it calls (source left out for space): `mcp-nrepl.client.messaging/bytes-to-string`, `mcp-nrepl.client.messaging/merge-responses`, `mcp-nrepl.state.messages/remove-pending-message!`, `mcp-nrepl.state.messages/update-message-status!`, `mcp-nrepl.state.results/deliver-result!`, `mcp-nrepl.state.messages/connection-message-queues`, `mcp-nrepl.state.messages/find-message-connection`, `mcp-nrepl.state.results/connection-result-queues`, `mcp-nrepl.state.results/find-message-result-connection`

Library functions it calls, directly or through the project functions above: `bencode.core/read-bencode`, `clojure.core/->`, `clojure.core/->>`, `clojure.core/.`, `clojure.core/=`, `clojure.core/and`, `clojure.core/apply`, `clojure.core/assoc`, `clojure.core/assoc-in`, `clojure.core/atom`, `clojure.core/cond`, `clojure.core/cond->`, `clojure.core/conj`, `clojure.core/contains?`, `clojure.core/count`, `clojure.core/deliver`, `clojure.core/deref`, `clojure.core/dissoc`, `clojure.core/do`, `clojure.core/empty?`, `clojure.core/filter`, `clojure.core/first`, `clojure.core/fn`, `clojure.core/fn*`, `clojure.core/get`, `clojure.core/get-in`, `clojure.core/if`, `clojure.core/if-let`, `clojure.core/instance?`, `clojure.core/into`, `clojure.core/keep`, `clojure.core/keys`, `clojure.core/keyword`, `clojure.core/last`, `clojure.core/let`, `clojure.core/map`, `clojure.core/map?`, `clojure.core/mapcat`, `clojure.core/mapv`, `clojure.core/name`, `clojure.core/not-empty`, `clojure.core/not=`, `clojure.core/or`, `clojure.core/reduce`, `clojure.core/seq?`, `clojure.core/some`, `clojure.core/sort`, `clojure.core/str`, `clojure.core/string?`, `clojure.core/swap!`, `clojure.core/try`, `clojure.core/update-in`, `clojure.core/vector?`, `clojure.core/when`, `clojure.core/when-let`, `clojure.core/while`, `clojure.set/difference`, `taoensso.trove/log!`

---

### 58. bb-mcp-server.registry/Transport

Defined in `src/bb_mcp_server/registry.clj`:

```clojure
(def Transport
     "Valid transport identifiers"
     [:enum :rest :mcp-http :mcp-stdio])
```

---

### 59. streamable-http.util/json-rpc-error

Defined in `modules/streamable-http/src/streamable_http/util.clj`:

```clojure
(def json-rpc-error "See http-core.util/json-rpc-error" core-util/json-rpc-error)
```

Project functions it calls, directly or indirectly (source):

`http-core.util/json-rpc-error` in `modules/http-core/src/http_core/util.clj`:

```clojure
(defn json-rpc-error
  "Create a JSON-RPC 2.0 error response map."
  [{:keys [id code message data]}]
  (cond-> {:jsonrpc "2.0"
           :error {:code code
                   :message message}
           :id id}
          data (assoc-in [:error :data] data)))
```

Library functions it calls, directly or through the project functions above: `clojure.core/->`, `clojure.core/assoc-in`, `clojure.core/cond->`, `clojure.core/if`, `clojure.core/let`

---

### 60. http-core.core/module

Defined in `modules/http-core/src/http_core/core.clj`:

```clojure
(def module
     "http-core module lifecycle implementation."
     {:start start
      :stop stop
      :status status})
```

Project functions it calls, directly or indirectly (source):

`http-core.core/start` in `modules/http-core/src/http_core/core.clj`:

```clojure
(defn start
  "Start the http-core module.
   This is an infrastructure module - no tools to register."
  [_deps config]
  (log/log! {:level :info
             :id    ::http-core-starting
             :msg   "Starting http-core module"
             :data  {:config config}})
  (log/log! {:level :info
             :id    ::http-core-started
             :msg   "http-core module started (infrastructure only)"})
  {:status :running})
```

`http-core.core/status` in `modules/http-core/src/http_core/core.clj`:

```clojure
(defn status
  "Get http-core module status."
  [_instance]
  {:status :ok
   :type :infrastructure
   :provides ["http-core.util" "http-core.sse" "http-core.middleware"]})
```

`http-core.core/stop` in `modules/http-core/src/http_core/core.clj`:

```clojure
(defn stop
  "Stop the http-core module."
  [_instance]
  (log/log! {:level :info
             :id    ::http-core-stopping
             :msg   "Stopping http-core module"})
  nil)
```

Library functions it calls, directly or through the project functions above: `taoensso.trove/log!`

---

### 61. bb-mcp-server.protocol.errors/format-error-data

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

### 62. code-browser.core/!rescan-locks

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

### 63. mcp-nrepl.client.socket-connection/connect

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

### 64. clojure-lsp-cli/resolve-server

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

### 65. message-bus.teams/get-team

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

### 66. bb-mcp-server.registry/list-tools-for-module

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

### 67. claude-subprocess.process/process-alive?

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

### 68. mcp-nrepl.state.results/ensure-connection-result-queue!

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

### 69. rest-api.core/create-rest-router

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

### 70. bb-mcp-server.modules.clojure-lsp.jsonrpc/read-message!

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

### 71. datalevin-pod.core/get-schema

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

### 72. script.scripts.statechart-validate/print-result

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

### 73. code-browser.sources.directory/clojure-file?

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

### 74. clojure-lsp-cli/output-value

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

### 75. nrepl-proxy-server.server/delete-port-file!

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

### 76. claude-manager.registry/get-instance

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

### 77. script.scripts.test-pod-concurrency/conn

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

### 78. code-browser.sources.runtime/runtime-info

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

### 79. expert-registry.curriculum/load-curriculum-file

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

### 80. mcp-nrepl.tools.nrepl-introspect-ns/format-error-response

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

### 81. bb-mcp-server.mcp-client/create-session!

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

### 82. calculate.core/stop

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

### 83. bb-mcp-server.modules.clojure-lsp.core/clj-status-tool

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

### 84. mcp-nrepl.state.local-nrepl-server/format-connection

Defined in `modules/mcp-nrepl/src/mcp_nrepl/state/local_nrepl_server.clj`:

```clojure
(defn format-connection
  "Format host:port connection string."
  [host port]
  (str host ":" port))
```

Library functions it calls, directly or through the project functions above: `clojure.core/str`

---

### 85. sente-browser.bootstrap/stop!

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

### 86. mcp-nrepl.client.connection/read-connection-file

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

### 87. mcp-nrepl.client.socket-connection/cleanup-closed-connections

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

### 88. code-browser.sync/select-namespace!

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

### 89. script.scripts.statechart-validate/print-issues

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

### 90. sente-browser.code-browser/fetch-file-content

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

### 91. rest-api.docs/module-toc-html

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

### 92. bb-mcp-server.main/parse-args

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

### 93. stroopwafel.core/check-arity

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

### 94. stroopwafel.datalog/value=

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

### 95. stroopwafel.datalog/eval-expr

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

### 96. stroopwafel.core/evaluate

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

### 97. build/clean

Defined in `build.clj`:

```clojure
(defn clean [_]
  (println "Cleaning target directory...")
  (b/delete {:path "target"})
  (println "Done."))
```

Library functions it calls, directly or through the project functions above: `clojure.core/println`, `clojure.tools.build.api/delete`

---

### 98. stroopwafel.datalog/arity-mismatches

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

### 99. stroopwafel.datalog/block-states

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

### 100. stroopwafel.datalog/visible?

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

### 101. stroopwafel.datalog/variable?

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

### 102. build/install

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

### 103. stroopwafel.datalog/derive-round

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

### 104. stroopwafel.datalog/adds-origin?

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

### 105. stroopwafel.datalog/fire-rule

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

Reply with the JSON Lines now: 105 objects, one per function, in the order above.
