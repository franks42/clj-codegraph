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

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
