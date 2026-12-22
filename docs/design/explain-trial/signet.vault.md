---
author: Claude Opus 5.5 (claude-opus-5-5)
basis: the source of signet.vault at signet ec08f9f, its callers in signet.sign, signet.chain and signet.vault.file, and the code graph (callers, callees, effects)
---

<!-- Explanation trial (notes.md, 2026-12-21). Load with: cd ~/Development/signet && cg explain-add <this file>
     Each "## " heading starts one explanation: ## <ns|var> <target> | <overview|thread> | <101|201|301|ai>
     Links: [[signet.vault/sign]], [[signet.vault/sign|text]], [[signet.vault.file]] for a namespace. -->

## ns signet.vault | overview | 101

**signet.vault is where signet keeps secret keys, and it has one rule: the rest of the program never holds a secret key, only a handle to it.**

Think of a safe-deposit room at a bank. You get a ticket that names your box. The ticket isn't valuable by itself: you can show it, write it in a log, or mail it. When you need something done with what's in the box, such as signing a document, you hand the ticket to the clerk. The clerk does the work in the back room, and you get the signed document back, never the key.

The players:

- **Handle:** the ticket. It names a key, by its public identifier (the _kid_), and the vault that holds it. It's safe to print, log and send.
- **Vault:** the room. It has two sides: a public side with everyone's public keys (yours and the people you talk to), and a secret side with the private keys you own. Vaults have names; one called `:default` always exists.
- **Provider:** the clerk. It holds the secret bytes and does the cryptography. One kind keeps keys in ordinary memory, another in libsodium's protected memory.
- **Vault file** ([[signet.vault.file]]): saves a vault to disk under a password, and can lock it again after a while without use.

Why it matters: a secret that never leaves the vault can't leak through a log line, an error message or a printed value. There is exactly one way out, [[signet.vault/export-secret]], and it makes you say, in code, that you understand you're exposing a secret.

Nine other namespaces use it: signing, encryption, shared keys, passwords, sessions, block chains, SSH import, the vault file and the libsodium provider.

## ns signet.vault | overview | 201

**How it works, on the common path.**

Vaults live in a registry: an atom that maps a vault's id to its state. [[signet.vault/register-vault!]] adds one; `:default` is registered when the namespace loads.

**Keys are born inside.** [[signet.vault/generate-signing-key!]] asks the provider to create an Ed25519 key, puts the public half on the public side and returns a handle. Importing existing bytes ([[signet.vault/import-signing-key!]]) copies them in and wipes the caller's array.

**Using a key always takes the same route,** through [[signet.vault/run-op]]:

1. check that it really is a handle,
2. note the use (a vault file may lock itself after a period without use),
3. take the vault's gate for reading, so the key can't be destroyed midway,
4. find the provider that holds the key ([[signet.vault/provider-of]]),
5. ask the provider to do the operation. The provider lends the secret to that one call.

```clojure
(require '[signet.vault :as vault] '[signet.sign :as sign])
(def h (vault/generate-signing-key!))   ; a handle: safe to print
(sign/sign h (.getBytes "hello"))        ; signs inside the vault
(vault/public-key h)                     ; what a verifier needs
(vault/destroy! h)                       ; wipes the secret; h fails from now on
```

**How the rest of signet builds on it:**

- [[signet.sign/sign]] checks whether it got a handle and, if so, calls [[signet.vault/sign]]. [[signet.sign/sign-edn!]] signs with "my identity", the default signing key, which [[signet.vault/ensure-default-signing-key!]] creates on first use.
- Encryption, shared keys and sessions call [[signet.vault/x25519-dh]] to agree on a secret with someone else's public key. The result stays inside the vault as a _temporary entry_; the next step ([[signet.vault/derive!]]) refers to it by handle, so the shared secret never appears in their code either.
- The public side answers "whose key is this?": [[signet.vault/lookup]] turns a kid into a public key. [[signet.vault/handle]] answers "do I own this key?" with a handle, or nil.

The vault's errors are `ex-info`s whose `:type` says what went wrong: an unknown vault, a destroyed key, a locked vault, or the wrong kind of key for the operation.

## ns signet.vault | overview | 301

**The branches and details that matter once you change this code.**

**The gate.** Each vault has a fair `Semaphore` with 65,536 permits, used as a read/write lock (babashka has no `ReadWriteLock`). An operation takes one permit, so operations run in parallel; destroying an entry takes all of them, so it waits for operations in flight and blocks new ones. A thread-local map, `*held*`, makes both reentrant. One case would deadlock, destroying a key from inside an operation on the same vault, so it throws `::destroy-inside-operation` instead. Before the gate existed, a destroy could free a key while an operation was using it.

**More than identity keys.** Besides your Ed25519 and X25519 keys, a vault holds entries that never get a handle and can't be exported ([[signet.vault/hidden?]]):

| Entry      | What it is                                                     | Who cleans it up                                    |
| ---------- | -------------------------------------------------------------- | --------------------------------------------------- |
| temporary  | a secret result of an operation in progress (a DH output)      | its creator, with [[signet.vault/destroy-temp!]]    |
| session    | a Noise session's keys, tagged with the session id             | [[signet.vault/destroy-session!]]                   |
| internal   | the vault's own secrets, such as a vault file's master key     | the vault file code                                 |
| shared     | metadata for shared keys and password inputs (with use counts) | [[signet.vault/destroy!]]                           |

Temporary and internal entries are also _quiet_: using them is a step inside an operation, so it doesn't count as a use for auto-lock.

**Locked or destroyed?** [[signet.vault/provider-of]] turns a missing key into one of two errors. If the vault is a locked vault file, the key is merely unavailable: `::vault-locked`. Otherwise it's gone: `::destroyed-key`.

```clojure
(when (and (not (-has? p (:kid h))) (locked?* v)) (throw-locked v))
(when-not (-has? p (:kid h)) (throw (ex-info "…" {:type ::destroyed-key …})))
```

**Auto-lock and auto-save are hooks.** The vault doesn't know about files. [[signet.vault/note-use!]] calls the vault file's `:on-use` hook, which locks the vault when it's due, except when this thread is already inside an operation on the vault, where locking would pull the key out from under itself. Writes go through [[signet.vault/unlocked]], which refuses a locked vault, and [[signet.vault/changed!]], which marks the file dirty and runs its `:on-change` hook (auto-save). Only what a file saves counts as a change: identity keys, the public side and the default key.

**Providers lend.** [[signet.vault/lending-provider]] builds every cryptographic operation from a handful of storage functions. Each operation borrows the material for one call, and secret results go straight into new entries. If storing a result fails, the result is destroyed before the error propagates. [[signet.vault/memory-provider]] hands out a copy and wipes it when the call returns.

**Races handled on purpose:**

- [[signet.vault/ensure-default-signing-key!]] may run in several threads at once. Each generates a key, one wins the `swap-vals!`, and the others destroy theirs and return the winner's.
- [[signet.vault/claim-password-use!]] counts down a password's uses atomically, so two callers never both get the last use.

**Vault files** save a [[signet.vault/snapshot]]: identity keys wrapped inside the provider, the public side and the default key. [[signet.vault/restore!]] is all or nothing: every secret must derive its own kid, and on any failure the vault is cleared.

**ClojureScript** gets handles and the registry; the cryptographic operations throw "not yet implemented".

## ns signet.vault | overview | ai

Purpose: secrets by reference. Code holds `KeyHandle {:type :signet/key-handle :kid :vault}`; providers hold material. A handle is a name, not a capability.

Invariant: secret bytes leave a provider only through `export-secret` (needs `{:i-understand :exposes-secret}`), `-export` inside `transfer!` (moving a temporary entry between vaults), and `as-bytes` (the :memory provider adopting a nacljc secret). Anything else that returns secret bytes is a bug.

State: private atom `vaults`: id → `{:provider :public :defaults :shared :session :internal :temporary :file :gate}`, every field an atom except provider and gate. `:default` is registered at load (`:memory`, or `:sodium` on the libsodium backend).

Paths:
- Operation on a handle: `run-op` = `check-handle` → `note-use!` (unless `quiet?`) → `with-read` gate → `provider-of` → provider fn. `sign`, `hmac`, `aead-*`, `x25519-dh`, `argon2id!` all go this way.
- Write: `unlocked` (note-use!, throws `::vault-locked`) → mutate → `changed!` (dirty and `:on-change`, only for saved state).
- Destroy: `with-write` (all permits). Never from inside an operation on the same vault: throws `::destroy-inside-operation`. `destroy-temp!` takes no gate (only the creator knows the entry).

Entry kinds: identity (`:ed25519`, `:x25519`), temporary, session, internal, shared/password (metadata in `:shared`). `hidden?` = session, internal or temporary: no handle, not in `handles`, not exportable, not saved.

Errors (`ex-info :type`, all in `signet.vault`): `::unknown-vault`, `::vault-exists`, `::not-a-handle`, `::destroyed-key`, `::vault-locked`, `::wrong-algorithm`, `::wrong-vault`, `::bad-secret`, `::bad-key-type`, `::bad-password`, `::bad-option`, `::export-not-acknowledged`, `::not-exportable`, `::not-lending`, `::corrupt-entry`, `::destroy-inside-operation`.

Pitfalls:
- `x25519-dh` and `derive!` return a temporary handle: the caller must `destroy-temp!` it or hand it to something that consumes it (`hkdf-pair!` consumes its ikm). `temp-entry-count` is 0 between operations; `operations_test.clj` checks it.
- Session entries stay until `destroy-session!`: an unclosed session leaks them (`session-entry-count`).
- `import-signing-key!` on babashka needs the libsodium backend (JCA there can't derive a public key from a seed); generation uses the backend's keypair generators for the same reason.
- `:memory` keeps keys on the JVM heap by design; `:sodium` keeps them in guarded memory.

Tests: `signet.vault-test`, `signet.vault-file-test`, `signet.concurrency-test`, `signet.operations-test`.

## var signet.vault/sign | overview | 101

Signs a message with a key the vault holds, without the key ever leaving the vault. You give it a handle and the message bytes, and it gives you back a 64-byte signature that anyone with your public key can check.

## var signet.vault/sign | overview | 201

`sign` is the vault's side of signing: [[signet.sign/sign]] calls it whenever it's given a handle instead of a key record. It runs as an operation on the handle's key ([[signet.vault/run-op]]), so it gets the usual checks, the auto-lock bookkeeping and the read gate. It then asks the provider to sign.

The one check of its own: the key must be an Ed25519 signing key. An X25519 key can only agree on secrets, so asking it to sign throws `::wrong-algorithm`.

```clojure
(def h (vault/generate-signing-key!))
(vault/sign h (.getBytes "hello"))   ; → 64 bytes
```

## var signet.vault/sign | overview | 301

The work happens in three layers, and each one adds something:

1. [[signet.vault/run-op]]: is it a handle; note the use (unless the key is temporary or internal); hold the vault's read gate; find the provider. A destroyed key fails here with `::destroyed-key`, a locked vault file with `::vault-locked`.
2. `sign`'s own function: checks the algorithm *inside* the gate, so the answer can't change between the check and the signature.
3. The provider's `-sign`: for software providers built by [[signet.vault/lending-provider]], `with-material` lends the seed to `impl/ed25519-sign` for this call only. [[signet.vault/memory-provider]] lends a copy and wipes it in a `finally`.

Ed25519 signatures are deterministic, so signing the same message twice gives the same bytes. Even so, `sign` has side effects: it reads vault state, and noting the use may lock a vault file that has been idle too long. In that case this call still succeeds; the next one fails with `::vault-locked`.

## var signet.vault/sign | overview | ai

`(sign h message-bytes)` → 64-byte Ed25519 signature. Called from `signet.sign/sign` when `(vault/handle? k)`. Path: `run-op` → `(-alg p kid)` must be `:ed25519`, else `::wrong-algorithm` → `(-sign p kid message-bytes)`. Throws `::not-a-handle`, `::unknown-vault`, `::destroyed-key`, `::vault-locked`, `::wrong-algorithm`. Side effects: reads vault state; `note-use!` may run a vault file's auto-lock. No secret leaves the provider.

## var signet.vault/sign | thread | 201

**Signing a message, from the top.** The common path when a script calls [[signet.sign/sign-edn!]]:

1. [[signet.sign/sign-edn!]] needs an identity: [[signet.vault/ensure-default-signing-key!]] returns the default vault's default signing key, creating one the first time.
2. [[signet.sign/sign-edn]] builds an envelope (message, signer's kid, a request id, maybe an expiry) and turns it into canonical bytes.
3. [[signet.sign/sign]] sees a handle and calls [[signet.vault/sign]].
4. [[signet.vault/run-op]] checks the handle, notes the use, takes the read gate and finds the provider.
5. The provider signs, with the seed lent for this one call.

The signature travels back up, and the envelope is returned with it. The secret key never left step 5.

**Where it branches:**

- **Given a key record instead of a handle** (at step 3): [[signet.sign/sign]] signs with the record's own private key, and the vault isn't involved. This is the older way.
- **The vault file is locked** (at step 4): `::vault-locked`. Unlock it, or let the program ask for the password.
- **The key was destroyed** (at step 4): `::destroyed-key`.
- **Not an Ed25519 key** (at step 5): `::wrong-algorithm`.
- **Two threads ask for the default key at once** (at step 1): both generate a key, one wins, and the loser's key is destroyed.

## var signet.vault/sign | thread | 301

The same thread, with the locks and hooks visible:

```clojure
(sign/sign-edn! {:hello "world"})
;; → (vault/ensure-default-signing-key!)      ; swap-vals! on :defaults; loser destroy!s its key
;; → (sign/sign-edn h payload nil)            ; cedn/canonical-bytes of the envelope
;; → (sign/sign h canonical)                  ; (vault/handle? h) → true
;; → (vault/sign h canonical)
;;   → (run-op h "sign" f)
;;     → (note-use! v)                        ; vault file :on-use: lock when due, else record last-used
;;     → (with-read v …)                      ; one gate permit; destroy! must wait for us
;;       → (provider-of h)                    ; ::vault-locked or ::destroyed-key when missing
;;       → (-alg p kid) = :ed25519 ?          ; else ::wrong-algorithm
;;       → (-sign p kid bytes)                ; lending-provider: (with-material kid #(impl/ed25519-sign % bytes))
```

Two details are easy to miss. `note-use!` runs *before* the gate is taken, and does nothing on a thread that already holds the gate, so a vault can't lock in the middle of its own operation. And if the use is the one that makes the vault due to lock, `note-use!` locks it right there, and `provider-of` then reports `::vault-locked`.

## var signet.vault/sign | thread | ai

Thread: `signet.sign/sign-edn!` → `vault/ensure-default-signing-key!` → `signet.sign/sign-edn` → `signet.sign/sign` → `vault/sign` → `run-op` (`note-use!`, `with-read`, `provider-of`) → provider `-sign` → `impl/ed25519-sign` on lent material. Branches: key record instead of handle → `sign-with-keypair` (no vault); locked → `::vault-locked`; destroyed → `::destroyed-key`; not Ed25519 → `::wrong-algorithm`; concurrent first use of the default → one `swap-vals!` winner, the losers `destroy!` their keys.

## var signet.vault/run-op | overview | 101

The doorway every use of a secret key passes through. Whatever you ask a key to do (sign, decrypt, agree on a secret), `run-op` makes sure it's a real handle, keeps the vault's activity clock up to date, stops the key from being destroyed while it's in use, and then hands the job to whoever holds the key.

## var signet.vault/run-op | overview | 201

`run-op` is private: it's the shared part of the vault's public operations. [[signet.vault/sign]], [[signet.vault/hmac]], [[signet.vault/aead-encrypt]], [[signet.vault/aead-decrypt]], [[signet.vault/x25519-dh]] and [[signet.vault/argon2id!]] each pass it a small function that does the one thing specific to them.

```clojure
(defn sign [h message-bytes]
  (run-op h "sign" (fn [p kid] (-sign p kid message-bytes))))   ; simplified
```

In order, it checks that `h` is a handle (the `what` argument names the caller in the error), notes the use unless the key is a temporary or internal entry, takes the read gate, and calls the function with the provider and the key's id.

## var signet.vault/run-op | overview | 301

Why each step is where it is:

- **The use is noted outside the gate.** [[signet.vault/note-use!]] may lock the vault. Locking destroys entries, which needs the write side of the gate. Done inside the read gate, it would wait for itself.
- **Quiet entries skip the note.** Temporary and internal entries are steps inside a larger operation that already noted its use, such as the DH output inside an encryption.
- **The provider is looked up inside the gate.** [[signet.vault/provider-of]] runs under the read permit, so between "the vault holds this key" and "use it", no destroy can slip in.
- **The gate is reentrant.** An operation that calls another operation on the same vault doesn't take a second permit; the `*held*` binding tells it this thread already holds one.

## var signet.vault/run-op | overview | ai

`(run-op h what f)` → `(f provider kid)`. Private. Order: `check-handle` (`::not-a-handle`, message uses `what`) → `(when-not (quiet? v kid) (note-use! v))` outside the gate → `(with-read v #(f (provider-of h) (:kid h)))`. Callers: `sign`, `hmac`, `aead-encrypt`, `aead-decrypt`, `x25519-dh`, `argon2id!`. Not used by `export-secret` or `with-material` (same steps inlined), nor by `derive!` (its inputs may be bytes; it uses `note-inputs!` and `entry-or-bytes`).

## var signet.vault/lending-provider | overview | 101

A kit for building a provider, the "clerk" that holds secret keys. Someone who only knows how to *store* keys (in memory, in protected memory) supplies a few storage functions, and the kit adds all the cryptography on top. Each operation borrows the key for that one call only.

## var signet.vault/lending-provider | overview | 201

A provider has to do two jobs: store keys, and run about a dozen cryptographic operations with them. `lending-provider` splits the jobs. You pass a map of storage functions (`:generate!`, `:import!`, `:adopt!`, `:has?`, `:with-material`, …) and get back a full provider.

Every operation follows one pattern: borrow the material with `:with-material`, run signet's backend function on it, and put any _secret_ result straight into a new entry with `:adopt!`. Public results, such as a signature, are returned as bytes.

[[signet.vault/memory-provider]] is built this way, and so is the libsodium provider in [[signet.vault.sodium]]. A provider that can't lend its material, such as hardware or an agent, implements the operations itself instead.

## var signet.vault/lending-provider | overview | 301

The two local helpers carry the design:

```clojure
lend   (fn [x f] (if (string? x) (with-material x f) (f x)))   ; entry id → borrow; bytes → as they are
store! (fn [[id a] m] (try (adopt! id a m)
                           (catch Throwable t (impl/destroy-material! m) (throw t))))
```

`lend` lets one operation take either an entry (by id) or public bytes. HKDF uses it for both its key material and its salt. `store!` makes sure a secret result is never orphaned: if the provider refuses it, it's destroyed before the error propagates.

Converting an Ed25519 key to X25519 for a DH creates a second secret; it's destroyed in a `finally`. HKDF with several outputs splits one result into parts and destroys the whole before storing the parts.

Note for the code graph: calls to the storage functions passed in, and the closures, are why many of these operations show `unknown/param` (a function passed in) as their side effect. The real effects depend on the provider.

## var signet.vault/lending-provider | overview | ai

`(lending-provider {:generate! :import! :generate-secret! :adopt! :move! :has? :kids :alg :export :destroy! :with-material})` → `reify Provider, Lending`. Ops borrow material through `with-material` for the call; secret outputs go to new entries through `store!` (`adopt!`, destroying the material if adopt throws); public outputs are returned as bytes. `-x25519-dh` on an `:ed25519` entry converts the seed to X25519 and destroys the converted key in `finally`. `-hkdf` with several outs splits the output (`impl/split-material`) and destroys the whole. CLJS: every op throws. Users: `memory-provider`, `signet.vault.sodium/sodium-provider`. Codegraph shows `:unknown/param` here (closure attribution; see notes.md, open questions).

## var signet.vault/generate-signing-key! | overview | 101

Creates a new signing identity inside the vault and gives you a handle to it. The secret half is born inside and never leaves; the public half goes on the vault's public side, so others can check your signatures.

## var signet.vault/generate-signing-key! | overview | 201

The normal way to get a signing key. It refuses a locked vault file ([[signet.vault/unlocked]]), asks the provider to generate an Ed25519 key, and records the result with [[signet.vault/add-key!]]: the public key goes on the public side, the vault file is marked changed (so it's saved if auto-save is on), and you get a handle back.

```clojure
(def me (vault/generate-signing-key!))            ; in :default
(def bot (vault/generate-signing-key! :service))  ; in a vault you registered as :service
```

[[signet.vault/ensure-default-signing-key!]] calls it the first time a program signs without choosing a key.

## var signet.vault/generate-signing-key! | overview | 301

Under the libsodium provider the seed is created in guarded memory and never touches the Clojure heap. Under `:memory`, the backend's keypair generator creates it, and the provider keeps a copy and wipes the original.

Generation deliberately uses the backend's keypair generator, not "make a seed, then derive its public key", because the JCA backend can't derive an Ed25519 public key from a seed on babashka.

Branches: an unknown vault id throws `::unknown-vault`; a locked vault file throws `::vault-locked`. Noting the use may lock a vault that has been idle too long, and then this call fails as locked.

## var signet.vault/generate-signing-key! | overview | ai

`(generate-signing-key! [vault-id])` → handle. `unlocked` (note-use!, `::unknown-vault`, `::vault-locked`) → `(-generate! provider :ed25519)` → `add-key!` (public side, `changed!` → vault file dirty and `:on-change` auto-save) → `->handle`. Side effects: CSPRNG, vault state, possibly the file. Callers: `ensure-default-signing-key!`, `signet.chain/make-proof!`, tests.

## var signet.vault/generate-signing-key! | thread | 201

**The life of a key.**

1. **Born:** [[signet.vault/generate-signing-key!]] creates it in the provider and returns a handle.
2. **Known:** its public key is on the public side, so [[signet.vault/lookup]] finds it by kid and [[signet.vault/public-key]] gives it to verifiers.
3. **Used:** each [[signet.vault/sign]] runs through [[signet.vault/run-op]]; the secret is lent for the call.
4. **Saved** (only for a vault file): [[signet.vault/changed!]] triggers auto-save; the file stores the key wrapped under a key derived from the vault's master key.
5. **Destroyed:** [[signet.vault/destroy!]] waits for operations in flight, wipes the secret, drops it from the defaults, and marks the file changed. The public key stays on the public side, so old signatures can still be checked.

**Branches along the way:** the vault file locks after a period without use (steps 3 and 5 then fail with `::vault-locked` until it's unlocked). [[signet.vault/export-secret]] can copy the secret out, with an explicit acknowledgement. Destroying from inside an operation on the same vault throws instead of deadlocking.

## var signet.vault/generate-signing-key! | thread | ai

Lifecycle: `generate-signing-key!` (`unlocked` → `-generate!` → `add-key!` → `changed!`) → use through `run-op` → optional save (`snapshot` wraps identity keys; `signet.vault.file` writes) → `destroy!` (`with-write` → `-destroy!` → clear from `:session` `:temporary` `:defaults` → `changed!` if it existed and was an identity key). The public key survives destroy (verification of old signatures). Export: `export-secret` with the acknowledgement; refused for hidden entries.

## var signet.vault/destroy! | overview | 101

Throws a key away for good: the secret is wiped from memory and can't be used again. The public half stays known, so signatures made earlier can still be checked.

## var signet.vault/destroy! | overview | 201

Destroying waits until nobody is using the key: it takes the vault's gate for writing, which means every operation in flight finishes first and no new one starts. It then wipes the secret, forgets the key in the vault's bookkeeping (session entries, temporary entries, the default signing key) and, if it was a saved identity key, marks the vault file changed.

Destroying twice is harmless. Using the handle afterwards throws `::destroyed-key`.

## var signet.vault/destroy! | overview | 301

`saved?` is computed *before* destroying, while the vault can still say what the key was: only identity keys (Ed25519, X25519) that aren't hidden entries are saved in a vault file, so only those make the file dirty.

The write gate is all 65,536 permits of the vault's semaphore. If the calling thread is inside an operation on the same vault (it holds a read permit), waiting would deadlock, so [[signet.vault/destroy!]] throws `::destroy-inside-operation` instead.

Temporary entries don't come through here: their creator calls [[signet.vault/destroy-temp!]], which takes no gate, because nobody else knows the entry.

## var signet.vault/destroy! | overview | ai

`(destroy! h)` → nil. `check-handle` → `saved?` (not hidden, alg `:ed25519`/`:x25519`) → `(with-write v #(-destroy! p kid))` → dissoc from `:session`, disj from `:temporary`, remove from `:defaults` where the value = h → `changed!` when it existed and was saved. Idempotent. Throws `::destroy-inside-operation` from inside an operation on the same vault. Public side unchanged.
