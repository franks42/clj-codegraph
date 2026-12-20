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

### 1. signet.impl.sodium/chacha20-poly1305-decrypt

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

### 2. signet.vault/vault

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

### 3. signet.session/map->EphemeralPublicKey

Defined in `src/signet/session.cljc`:

```clojure
(defrecord EphemeralPublicKey [type crv x])
```

---

### 4. signet.session/map->EphemeralKeyPair

Defined in `src/signet/session.cljc`:

```clojure
(defrecord EphemeralKeyPair [type crv x handle])
```

---

### 5. signet.vault/unregister-vault!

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

### 6. signet.impl.jvm/group-order

Defined in `src/signet/impl/jvm.clj`:

```clojure
(def ^:private ^BigInteger group-order
  "L = 2^252 + 27742317777372353535851937790883648493."
  (.add (.shiftLeft BigInteger/ONE 252) (BigInteger. "27742317777372353535851937790883648493")))
```

Library functions it calls, directly or through the project functions above: `clojure.core/.`

---

### 7. signet.chain/verify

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

### 8. signet.impl.sodium/sha-256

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

### 9. signet.chain/open?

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

### 10. signet.vault.file/start-timer!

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

### 11. signet.vault.file/symbol-value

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

### 12. signet.vault.file/nonce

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

### 13. signet.vault/blank?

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

### 14. signet.shared/commitment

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

### 15. signet.vault.file/save!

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

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
