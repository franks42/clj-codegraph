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

### 1. signet.impl.jvm/split-bytes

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

### 2. signet.impl.jvm-secp256k1/detect-sig-format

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

### 3. signet.vault/sign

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

### 4. signet.key/->Secp256k1KeyPair

Defined in `src/signet/key.cljc`:

```clojure
(defrecord Secp256k1KeyPair [type crv x d])
```

---

### 5. signet.password/derive!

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

### 6. signet.impl.jvm/bigint->le-bytes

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

### 7. signet.impl.jvm/ed25519-verify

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

### 8. mcp-http.session/cleanup-expired-sessions!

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

### 9. calculate.engine/enhance-error-message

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

### 10. bb-mcp-server.protocol.router/register-handler!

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

### 11. mcp-nrepl.state.results/deliver-error!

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

### 12. mcp-nrepl.state.watchers/start-connection-watchers!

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

### 13. bb-mcp-server.registry/Transport

Defined in `src/bb_mcp_server/registry.clj`:

```clojure
(def Transport
     "Valid transport identifiers"
     [:enum :rest :mcp-http :mcp-stdio])
```

---

### 14. streamable-http.util/json-rpc-error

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

### 15. http-core.core/module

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

Reply with the JSON Lines now: 15 objects, one per function, in the order above.
