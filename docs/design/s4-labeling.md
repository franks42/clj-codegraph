# S4 effect labeling and purity survey

**Status:** for Frank to label. Generated 2026-12-19 by `bb tools/s4/sheet.clj make` from the pinned commit snapshots (labels already in the sheet are kept on regeneration). Score with `bb tools/s4/sheet.clj score`.

## How to label

For each var, give its real effects (what calling it can do, directly or through what it calls):

- If the inferred set is right, tick `- [x] inferred is right` and move on.
- Otherwise write the correct set as EDN after `Label:`, e.g. `Label: #{:io/fs :state/read}`; `#{}` means pure.
- Vocabulary (design §7.2): `:io/fs`, `:io/net`, `:io/process`, `:io/console`, `:io/log`, `:state/write`, `:state/read`, `:state/define`, `:nondet`, `:concurrency`, `:eval`, `:unknown/java`, `:unknown/external`, `:unknown/param`, `:unknown/dispatch`.
- Label from the code as it is at the snapshot. The hash pins each label to that version of the var.
- Effects of a `def` initializer happen at load time; label a value def by what *referencing* it does (usually pure).

## Shades of purity (design O10)

Each var shows its inferred shade; your label determines its real one:

1. **pure**: no effects; same arguments, same result.
2. **pure modulo logging**: only logging or console output.
3. **read-only**: only reads of mutable state or the clock (`:state/read`, `:nondet`); safe to call, but the result can change over time.
4. **impure**: writes state, does I/O, starts processes, evaluates code.
5. **unknown**: the analysis can't tell (unknown library, Java, handed-in functions), and nothing it does know already makes the var impure. (Broader than S4's "unknown only" metric, which counts vars whose effects are all unknown.)

## Purer by signature?

For each non-pure var the sheet asks whether a different signature would keep it purer: the caller passes in a *value* (the time, a store or db snapshot, config) instead of the function reading it. Passing a *function* instead (a clock or resolver callback) doesn't help: the function becomes higher-order (`:unknown/param`). The usual way to keep the convenience is two functions: a **pure core** that takes every input as a value, and a **convenience wrapper** that reads the defaults (clock, store, env) and calls the core. Callers who want purity call the core.

Tick what would apply, or `not worth it here`. A `←` marks what the analysis suggests and names the *reader* (the var that actually reads the clock or state), because that's where a split would go; `inherited` means this var only gets the effect from a callee.

## Convenience cost: how much purity the code gives up

Computed over all non-test, non-macro vars of the pinned snapshots. "Read-only" vars are impure only because they read state or the clock; they would become pure if the reader took that input as a value.

### stroopwafel (71 non-test vars)

| Shade | Vars | Share |
| ----- | ---- | ----- |
| pure | 43 | 61% |
| pure-modulo-logging | 0 | 0% |
| read-only | 5 | 7% |
| impure | 4 | 6% |
| unknown | 19 | 27% |

Read-only vars that would be pure if one reader took its input as a value (top readers):

| Reader | Reads | Read-only vars it accounts for |
| ------ | ----- | ------------------------------ |
| `stroopwafel.datalog/candidates` | state | 5 |

### signet (539 non-test vars)

| Shade | Vars | Share |
| ----- | ---- | ----- |
| pure | 220 | 41% |
| pure-modulo-logging | 0 | 0% |
| read-only | 26 | 5% |
| impure | 149 | 28% |
| unknown | 144 | 27% |

Read-only vars that would be pure if one reader took its input as a value (top readers):

| Reader | Reads | Read-only vars it accounts for |
| ------ | ----- | ------------------------------ |
| `signet.vault/public-key` | state | 4 |
| `signet.vault/shared-meta` | state | 3 |
| `signet.vault/vault` | state | 2 |
| `signet.vault/quiet?` | state | 2 |
| `signet.vault/lookup:2` | state | 2 |
| `signet.vault/locked?*` | state | 1 |
| `signet.vault/temp-entry-count:1` | state | 1 |
| `signet.vault/vault-ids` | state | 1 |

### bb-mcp-server (1947 non-test vars)

| Shade | Vars | Share |
| ----- | ---- | ----- |
| pure | 665 | 34% |
| pure-modulo-logging | 93 | 5% |
| read-only | 211 | 11% |
| impure | 910 | 47% |
| unknown | 68 | 3% |

Read-only vars that would be pure if one reader took its input as a value (top readers):

| Reader | Reads | Read-only vars it accounts for |
| ------ | ----- | ------------------------------ |
| `mcp-http.session/get-session` | state | 7 |
| `mcp-nrepl.state.connection/get-nickname-for-connection` | state | 6 |
| `http-core.util/current-time-ms` | time | 6 |
| `ai-orchestrator.registry/get-instance-info` | state | 5 |
| `sente-browser.server/all-connections` | state | 5 |
| `bb-mcp-server.modules.clojure-lsp.client/initialized?` | state | 5 |
| `mcp-http.server/server-status` | state | 4 |
| `bb-mcp-server.registry/get-tool` | state | 4 |

## Open questions

- None yet.

## Vars

### 1. signet.sign/verify-edn

- Where: `src/signet/sign.cljc:178` · snapshot `commit:ec08f9f81535` · hash `1b229cec1821` · T6
- Inferred: `#{:eval :nondet :state/read :unknown/external :unknown/param}` · shade **impure**
  - `:eval` ← signet.sign/verify-edn:1 → signet.sign/verify-edn:2 → signet.sign/verify → signet.sign/secp256k1-fn → clojure.core/requiring-resolve
  - `:nondet` ← signet.sign/verify-edn:1 → signet.sign/verify-edn:2 → java.lang.System/currentTimeMillis
  - `:state/read` ← signet.sign/verify-edn:1 → signet.sign/verify-edn:2 → signet.key/lookup:1 → signet.key/lookup:2 → clojure.core/deref
  - `:unknown/external` ← signet.sign/verify-edn:1 → signet.sign/verify-edn:2 → cedn.core/canonical-bytes
  - `:unknown/param` ← signet.sign/verify-edn:1 → signet.sign/verify-edn:2 → signet.sign/verify → local/expr/secp256k1-fn
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `signet.sign/verify-edn:2` (`java.lang.System/currentTimeMillis`), inherited
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.key/lookup:2` (`clojure.core/deref`), inherited
  - [ ] pass resolved fns/vars in instead of resolving them at runtime ← resolves at runtime in `signet.sign/secp256k1-fn` (`clojure.core/requiring-resolve`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.sign/verify` (`local/expr/secp256k1-fn`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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
;; … (16 more lines)
```

### 2. bb-mcp-server.port-registry/!instance-info

- Where: `src/bb_mcp_server/port_registry.clj:48` · snapshot `commit:638abc04eb6e` · hash `acf465a3b4c3` · T8
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defonce ^:private !instance-info (atom nil))
```

### 3. bb-mcp-server.port-registry/!registry

- Where: `src/bb_mcp_server/port_registry.clj:45` · snapshot `commit:638abc04eb6e` · hash `e3efe9140623` · T8
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defonce ^:private !registry (atom {}))
```

### 4. bb-mcp-server.port-registry/check-nickname-available!

- Where: `src/bb_mcp_server/port_registry.clj:228` · snapshot `commit:638abc04eb6e` · hash `ea79f2f666c8` · T8
- Inferred: `#{:io/fs :io/log :io/process :unknown/java}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/check-nickname-available! → bb-mcp-server.port-registry/read-port-file:1 → clojure.core/slurp
  - `:io/log` ← bb-mcp-server.port-registry/check-nickname-available! → taoensso.trove/log!
  - `:io/process` ← bb-mcp-server.port-registry/check-nickname-available! → bb-mcp-server.port-registry/process-alive? → ./isAlive
  - `:unknown/java` ← bb-mcp-server.port-registry/check-nickname-available! → bb-mcp-server.port-registry/process-alive? → ./get
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 5. bb-mcp-server.port-registry/clear-registry!

- Where: `src/bb_mcp_server/port_registry.clj:81` · snapshot `commit:638abc04eb6e` · hash `f57524526614` · T8
- Inferred: `#{:state/write}` · shade **impure**
  - `:state/write` ← bb-mcp-server.port-registry/clear-registry! → clojure.core/reset!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn clear-registry!
  "Clear all registered ports. Used during shutdown."
  []
  (reset! !registry {}))
```

### 6. bb-mcp-server.port-registry/default-nickname

- Where: `src/bb_mcp_server/port_registry.clj:32` · snapshot `commit:638abc04eb6e` · hash `482da0277b23` · T8
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def default-nickname
     "Default nickname when none specified."
     "bb-server")
```

### 7. bb-mcp-server.port-registry/delete-port-file!

- Where: `src/bb_mcp_server/port_registry.clj:156` · snapshot `commit:638abc04eb6e` · hash `497e2cedd8c5` · T8
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/delete-port-file!:0 → bb-mcp-server.port-registry/delete-port-file!:1 → ./exists
  - `:io/log` ← bb-mcp-server.port-registry/delete-port-file!:0 → bb-mcp-server.port-registry/delete-port-file!:1 → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 8. bb-mcp-server.port-registry/ensure-ports-dir!

- Where: `src/bb_mcp_server/port_registry.clj:107` · snapshot `commit:638abc04eb6e` · hash `dfee2c5cf01f` · T8
- Inferred: `#{:io/fs}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/ensure-ports-dir! → ./exists
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn- ensure-ports-dir!
  "Ensure .ports directory exists."
  []
  (let [dir (io/file ports-dir)]
    (when-not (.exists dir)
      (.mkdirs dir))))
```

### 9. bb-mcp-server.port-registry/get-all-ports

- Where: `src/bb_mcp_server/port_registry.clj:187` · snapshot `commit:638abc04eb6e` · hash `8defc0556e47` · T8
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/get-all-ports:0 → bb-mcp-server.port-registry/get-all-ports:1 → bb-mcp-server.port-registry/read-port-file:1 → clojure.core/slurp
  - `:io/log` ← bb-mcp-server.port-registry/get-all-ports:0 → bb-mcp-server.port-registry/get-all-ports:1 → bb-mcp-server.port-registry/read-port-file:1 → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn get-all-ports
  "Get all ports from port file."
  ([]
   (get-all-ports default-nickname))
  ([nickname]
   (when-let [data (read-port-file nickname)]
             (:ports data))))
```

### 10. bb-mcp-server.port-registry/get-instance-info

- Where: `src/bb_mcp_server/port_registry.clj:98` · snapshot `commit:638abc04eb6e` · hash `9ca72b1ac26a` · T8
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← bb-mcp-server.port-registry/get-instance-info → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `bb-mcp-server.port-registry/get-instance-info` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn get-instance-info
  "Get current instance metadata."
  []
  @!instance-info)
```

### 11. bb-mcp-server.port-registry/get-port

- Where: `src/bb_mcp_server/port_registry.clj:174` · snapshot `commit:638abc04eb6e` · hash `e028d229cdf8` · T8
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/get-port:1 → bb-mcp-server.port-registry/get-port:2 → bb-mcp-server.port-registry/read-port-file:1 → clojure.core/slurp
  - `:io/log` ← bb-mcp-server.port-registry/get-port:1 → bb-mcp-server.port-registry/get-port:2 → bb-mcp-server.port-registry/read-port-file:1 → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 12. bb-mcp-server.port-registry/get-registered-ports

- Where: `src/bb_mcp_server/port_registry.clj:76` · snapshot `commit:638abc04eb6e` · hash `a70a845d7e0a` · T8
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← bb-mcp-server.port-registry/get-registered-ports → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `bb-mcp-server.port-registry/get-registered-ports` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn get-registered-ports
  "Get all currently registered ports."
  []
  @!registry)
```

### 13. bb-mcp-server.port-registry/list-instances

- Where: `src/bb_mcp_server/port_registry.clj:258` · snapshot `commit:638abc04eb6e` · hash `d76c332de86c` · T8
- Inferred: `#{:io/fs :io/log :io/process :unknown/java}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/list-instances → ./listFiles
  - `:io/log` ← bb-mcp-server.port-registry/list-instances → bb-mcp-server.port-registry/read-port-file:1 → taoensso.trove/log!
  - `:io/process` ← bb-mcp-server.port-registry/list-instances → bb-mcp-server.port-registry/validate-port-file!:1 → bb-mcp-server.port-registry/process-alive? → ./isAlive
  - `:unknown/java` ← bb-mcp-server.port-registry/list-instances → bb-mcp-server.port-registry/validate-port-file!:1 → bb-mcp-server.port-registry/process-alive? → ./get
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 14. bb-mcp-server.port-registry/port-file-path

- Where: `src/bb_mcp_server/port_registry.clj:114` · snapshot `commit:638abc04eb6e` · hash `8e24fc11fc40` · T8
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn port-file-path
  "Get path to port file for a nickname."
  [nickname]
  (str ports-dir "/" (or nickname default-nickname) ".json"))
```

### 15. bb-mcp-server.port-registry/ports-dir

- Where: `src/bb_mcp_server/port_registry.clj:36` · snapshot `commit:638abc04eb6e` · hash `9097d30af6f3` · T8
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def ports-dir
     "Directory for port files."
     ".ports")
```

### 16. bb-mcp-server.port-registry/process-alive?

- Where: `src/bb_mcp_server/port_registry.clj:199` · snapshot `commit:638abc04eb6e` · hash `18f97672ed0b` · T8
- Inferred: `#{:io/process :unknown/java}` · shade **impure**
  - `:io/process` ← bb-mcp-server.port-registry/process-alive? → ./isAlive
  - `:unknown/java` ← bb-mcp-server.port-registry/process-alive? → ./get
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 17. bb-mcp-server.port-registry/read-port-file

- Where: `src/bb_mcp_server/port_registry.clj:140` · snapshot `commit:638abc04eb6e` · hash `aa7c700656bf` · T8
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/read-port-file:0 → bb-mcp-server.port-registry/read-port-file:1 → clojure.core/slurp
  - `:io/log` ← bb-mcp-server.port-registry/read-port-file:0 → bb-mcp-server.port-registry/read-port-file:1 → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 18. bb-mcp-server.port-registry/register-port!

- Where: `src/bb_mcp_server/port_registry.clj:54` · snapshot `commit:638abc04eb6e` · hash `2f6153db8561` · T8
- Inferred: `#{:io/log :state/write}` · shade **impure**
  - `:io/log` ← bb-mcp-server.port-registry/register-port! → taoensso.trove/log!
  - `:state/write` ← bb-mcp-server.port-registry/register-port! → clojure.core/swap!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 19. bb-mcp-server.port-registry/set-instance-info!

- Where: `src/bb_mcp_server/port_registry.clj:90` · snapshot `commit:638abc04eb6e` · hash `81bf1417dacc` · T8
- Inferred: `#{:io/process :state/write}` · shade **impure**
  - `:io/process` ← bb-mcp-server.port-registry/set-instance-info! → ./pid
  - `:state/write` ← bb-mcp-server.port-registry/set-instance-info! → clojure.core/reset!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn set-instance-info!
  "Set instance metadata. Called once during startup."
  [{:keys [nickname config]}]
  (reset! !instance-info
          {:nickname (or nickname default-nickname)
           :config config
           :pid (.pid (java.lang.ProcessHandle/current))}))
```

### 20. bb-mcp-server.port-registry/unregister-port!

- Where: `src/bb_mcp_server/port_registry.clj:67` · snapshot `commit:638abc04eb6e` · hash `1b7a4de921e4` · T8
- Inferred: `#{:io/log :state/write}` · shade **impure**
  - `:io/log` ← bb-mcp-server.port-registry/unregister-port! → taoensso.trove/log!
  - `:state/write` ← bb-mcp-server.port-registry/unregister-port! → clojure.core/swap!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 21. bb-mcp-server.port-registry/validate-port-file!

- Where: `src/bb_mcp_server/port_registry.clj:209` · snapshot `commit:638abc04eb6e` · hash `3545dd964d5b` · T8
- Inferred: `#{:io/fs :io/log :io/process :unknown/java}` · shade **impure**
  - `:io/fs` ← bb-mcp-server.port-registry/validate-port-file!:0 → bb-mcp-server.port-registry/validate-port-file!:1 → bb-mcp-server.port-registry/read-port-file:1 → clojure.core/slurp
  - `:io/log` ← bb-mcp-server.port-registry/validate-port-file!:0 → bb-mcp-server.port-registry/validate-port-file!:1 → taoensso.trove/log!
  - `:io/process` ← bb-mcp-server.port-registry/validate-port-file!:0 → bb-mcp-server.port-registry/validate-port-file!:1 → bb-mcp-server.port-registry/process-alive? → ./isAlive
  - `:unknown/java` ← bb-mcp-server.port-registry/validate-port-file!:0 → bb-mcp-server.port-registry/validate-port-file!:1 → bb-mcp-server.port-registry/process-alive? → ./get
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 22. bb-mcp-server.port-registry/write-port-file!

- Where: `src/bb_mcp_server/port_registry.clj:119` · snapshot `commit:638abc04eb6e` · hash `07b835d450b9` · T8
- Inferred: `#{:io/fs :io/log :nondet :state/read}` · shade **impure**
  - `:nondet` ← bb-mcp-server.port-registry/write-port-file! → java.time.Instant/now
  - `:io/fs` ← bb-mcp-server.port-registry/write-port-file! → clojure.core/spit
  - `:io/log` ← bb-mcp-server.port-registry/write-port-file! → taoensso.trove/log!
  - `:state/read` ← bb-mcp-server.port-registry/write-port-file! → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `bb-mcp-server.port-registry/write-port-file!` (`java.time.Instant/now`)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `bb-mcp-server.port-registry/write-port-file!` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 23. signet.vault/hmac

- Where: `src/signet/vault.cljc:853` · snapshot `commit:ec08f9f81535` · hash `5b3131beba9a`
- Inferred: `#{:state/read :unknown/java :unknown/param}` · shade **unknown**
  - `:state/read` ← signet.vault/hmac → signet.vault/run-op → signet.vault/note-use! → clojure.core/deref
  - `:unknown/java` ← signet.vault/hmac → signet.vault/run-op → signet.vault/with-read → ./release
  - `:unknown/param` ← signet.vault/hmac → signet.vault/-hmac → local/with-material
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/note-use!` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-hmac` (`local/with-material`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn ^:no-doc hmac
  "INTERNAL: HMAC-SHA-256 tag (public bytes) of data under h's key (a key
   commitment, a derived kid, a MAC). Impure: reads the vault.
   Throws ::not-a-handle, ::unknown-vault, ::destroyed-key."
  [h data]
  (run-op h "hmac" (fn [p kid] (-hmac p kid data))))
```

### 24. signet.vault/public-key-record

- Where: `src/signet/vault.cljc:212` · snapshot `commit:ec08f9f81535` · hash `7327a90d77d2`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 25. signet.ssh/bytes->str

- Where: `src/signet/ssh.clj:54` · snapshot `commit:ec08f9f81535` · hash `737d79186174`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn- bytes->str
  "The UTF-8 string of byte vector v. Pure."
  [v] (String. (byte-array v) "UTF-8"))
```

### 26. build/install

- Where: `build.clj:60` · snapshot `commit:ec08f9f81535` · hash `0a1c5a62370e`
- Inferred: `#{:io/console :state/read :unknown/external}` · shade **impure**
  - `:io/console` ← build/install → clojure.core/println
  - `:state/read` ← build/install → clojure.core/deref
  - `:unknown/external` ← build/install → clojure.tools.build.api/install
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `build/install` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 27. signet.vault/lending-provider

- Where: `src/signet/vault.cljc:106` · snapshot `commit:ec08f9f81535` · hash `c9ae7680deb8`
- Inferred: `#{:unknown/param}` · shade **unknown**
  - `:unknown/param` ← signet.vault/lending-provider → local/f
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/lending-provider` (`local/f`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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
;; … (11 more lines)
```

### 28. signet.vault.file/lock-options

- Where: `src/signet/vault/file.clj:520` · snapshot `commit:ec08f9f81535` · hash `63bea961327e`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 29. signet.impl.sodium/split-bytes

- Where: `src/signet/impl/sodium.clj:161` · snapshot `commit:ec08f9f81535` · hash `e79673b0755a`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 30. signet.vault/-generate-secret!

- Where: `src/signet/vault.cljc:72` · snapshot `commit:ec08f9f81535` · hash `7f7a8b09be49`
- Inferred: `#{:unknown/param}` · shade **unknown**
  - `:unknown/param` ← signet.vault/-generate-secret! → local/generate-secret!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-generate-secret!` (`local/generate-secret!`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(-generate-secret! [p kid alg n] "Create n random secret bytes inside the provider under kid, as alg (for symmetric keys).")
```

### 31. signet.impl.sodium/chacha20-poly1305-decrypt

- Where: `src/signet/impl/sodium.clj:155` · snapshot `commit:ec08f9f81535` · hash `9542116f2653`
- Inferred: `#{:unknown/external}` · shade **unknown**
  - `:unknown/external` ← signet.impl.sodium/chacha20-poly1305-decrypt → nacljc.core/chacha20-poly1305-decrypt
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn chacha20-poly1305-decrypt
  "AEAD decrypt. Throws on auth failure or tampered AAD.
   Pure for a byte-array key; with a nacljc secret, impure: reads it."
  [key nonce ciphertext aad]
  (na/chacha20-poly1305-decrypt key nonce ciphertext aad))
```

### 32. signet.vault/vault

- Where: `src/signet/vault.cljc:377` · snapshot `commit:ec08f9f81535` · hash `33d0a44c98fd`
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← signet.vault/vault → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/vault` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn- vault
  "The vault named id. Throws ::unknown-vault, never falls back.
   Impure: reads the vault registry."
  [id]
  (or (get @vaults id)
      (throw (ex-info (str "Unknown vault " (pr-str id)) {:type ::unknown-vault :vault id}))))
```

### 33. signet.session/map->EphemeralPublicKey

- Where: `src/signet/session.cljc:325` · snapshot `commit:ec08f9f81535` · hash `f8b8fea4bf8d`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defrecord EphemeralPublicKey [type crv x])
```

### 34. signet.session/map->EphemeralKeyPair

- Where: `src/signet/session.cljc:324` · snapshot `commit:ec08f9f81535` · hash `1a0cf94876db`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defrecord EphemeralKeyPair [type crv x handle])
```

### 35. signet.vault/unregister-vault!

- Where: `src/signet/vault.cljc:362` · snapshot `commit:ec08f9f81535` · hash `062780ef533a`
- Inferred: `#{:state/read :state/write :unknown/java :unknown/param}` · shade **impure**
  - `:state/read` ← signet.vault/unregister-vault! → clojure.core/deref
  - `:state/write` ← signet.vault/unregister-vault! → clojure.core/swap!
  - `:unknown/java` ← signet.vault/unregister-vault! → signet.vault/with-write → ./acquire
  - `:unknown/param` ← signet.vault/unregister-vault! → signet.vault/-destroy! → local/destroy!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/unregister-vault!` (`clojure.core/deref`)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-destroy!` (`local/destroy!`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 36. signet.impl.jvm/group-order

- Where: `src/signet/impl/jvm.clj:199` · snapshot `commit:ec08f9f81535` · hash `04946ffa2e36`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def ^:private ^BigInteger group-order
  "L = 2^252 + 27742317777372353535851937790883648493."
  (.add (.shiftLeft BigInteger/ONE 252) (BigInteger. "27742317777372353535851937790883648493")))
```

### 37. signet.chain/verify

- Where: `src/signet/chain.cljc:539` · snapshot `commit:ec08f9f81535` · hash `3732a1835b87`
- Inferred: `#{:eval :nondet :state/read :unknown/external :unknown/param}` · shade **impure**
  - `:eval` ← signet.chain/verify:1 → signet.chain/verify:2 → signet.chain/verify* → signet.sign/verify → signet.sign/secp256k1-fn → clojure.core/requiring-resolve
  - `:nondet` ← signet.chain/verify:1 → signet.chain/verify:2 → signet.chain/verify* → signet.sign/verify-edn:2 → java.lang.System/currentTimeMillis
  - `:state/read` ← signet.chain/verify:1 → signet.chain/verify:2 → signet.chain/verify* → signet.sign/verify → signet.sign/secp256k1-fn → java.lang.System/getProperty
  - `:unknown/external` ← signet.chain/verify:1 → signet.chain/verify:2 → signet.chain/verify* → cedn.core/canonical-bytes
  - `:unknown/param` ← signet.chain/verify:1 → signet.chain/verify:2 → signet.chain/verify* → signet.sign/verify → local/expr/secp256k1-fn
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `signet.sign/verify-edn:2` (`java.lang.System/currentTimeMillis`), inherited
  - [ ] pass config/env values in instead of reading them ← reads config/env in `signet.sign/secp256k1-fn` (`java.lang.System/getProperty`), inherited
  - [ ] pass resolved fns/vars in instead of resolving them at runtime ← resolves at runtime in `signet.sign/secp256k1-fn` (`clojure.core/requiring-resolve`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.sign/verify` (`local/expr/secp256k1-fn`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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
;; … (3 more lines)
```

### 38. signet.impl.sodium/sha-256

- Where: `src/signet/impl/sodium.clj:47` · snapshot `commit:ec08f9f81535` · hash `7babacd5ac69`
- Inferred: `#{:unknown/external}` · shade **unknown**
  - `:unknown/external` ← signet.impl.sodium/sha-256 → nacljc.core/sha-256
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn sha-256
  "Compute SHA-256 hash of byte array. Returns 32-byte hash.
   Pure."
  [bs]
  (na/sha-256 bs))
```

### 39. signet.chain/open?

- Where: `src/signet/chain.cljc:195` · snapshot `commit:ec08f9f81535` · hash `adbf3b807248`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn open?
  "Returns true if the chain is open (can be extended).
   Pure."
  [token]
  (and (chain? token)
       (not (sealed? token))))
```

### 40. signet.vault.file/start-timer!

- Where: `src/signet/vault/file.clj:496` · snapshot `commit:ec08f9f81535` · hash `330227ab4c0c`
- Inferred: `#{:concurrency :io/process :nondet :state/read :state/write :unknown/external :unknown/java :unknown/param}` · shade **impure**
  - `:concurrency` ← signet.vault.file/start-timer! → java.lang.Thread/sleep
  - `:nondet` ← signet.vault.file/start-timer! → signet.vault.file/auto-lock! → signet.vault.file/now-ms → signet.vault.file/default-clock → java.lang.System/nanoTime
  - `:io/process` ← signet.vault.file/start-timer! → ./start
  - `:state/read` ← signet.vault.file/start-timer! → clojure.core/deref
  - `:state/write` ← signet.vault.file/start-timer! → clojure.core/swap!
  - `:unknown/external` ← signet.vault.file/start-timer! → signet.vault.file/auto-lock! → signet.vault.file/write-file! → cedn.core/canonical-bytes
  - `:unknown/java` ← signet.vault.file/start-timer! → ./setDaemon
  - `:unknown/param` ← signet.vault.file/start-timer! → signet.vault.file/auto-lock! → signet.vault.file/lock-now! → signet.vault/clear! → signet.vault/-kids → local/kids
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `signet.vault.file/default-clock` (`java.lang.System/nanoTime`), inherited
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault.file/start-timer!` (`clojure.core/deref`)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-kids` (`local/kids`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 41. signet.vault.file/symbol-value

- Where: `src/signet/vault/file.clj:279` · snapshot `commit:ec08f9f81535` · hash `386a54719b92`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 42. signet.vault.file/nonce

- Where: `src/signet/vault/file.clj:76` · snapshot `commit:ec08f9f81535` · hash `24fb48aceb36`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn- nonce
  "The 12-byte big-endian AEAD nonce for counter i. Pure."
  ^bytes [i]
  (let [n (byte-array 12)]
    (doseq [j (range 8)]
      (aset-byte n (- 11 j) (unchecked-byte (bit-shift-right i (* 8 j)))))
    n))
```

### 43. signet.vault/blank?

- Where: `src/signet/vault.cljc:1101` · snapshot `commit:ec08f9f81535` · hash `5a7d094a4bdf`
- Inferred: `#{:state/read :unknown/param}` · shade **unknown**
  - `:state/read` ← signet.vault/blank? → clojure.core/deref
  - `:unknown/param` ← signet.vault/blank? → signet.vault/-kids → local/kids
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/blank?` (`clojure.core/deref`)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-kids` (`local/kids`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn ^:no-doc blank?
  "INTERNAL: does vault-id hold nothing (no secrets, no public keys, no
   file)? Impure: reads the vault.
   Throws ex-info {:type ::unknown-vault}."
  [vault-id]
  (let [v (vault vault-id)]
    (and (empty? (-kids (:provider v))) (empty? @(:public v)) (nil? @(:file v)))))
```

### 44. signet.shared/commitment

- Where: `src/signet/shared.clj:125` · snapshot `commit:ec08f9f81535` · hash `293c0ab3fa87`
- Inferred: `#{:state/read :unknown/java :unknown/param}` · shade **unknown**
  - `:state/read` ← signet.shared/commitment → signet.vault/hmac → signet.vault/run-op → signet.vault/note-use! → clojure.core/deref
  - `:unknown/java` ← signet.shared/commitment → signet.vault/hmac → signet.vault/run-op → signet.vault/with-read → ./release
  - `:unknown/param` ← signet.shared/commitment → signet.vault/hmac → signet.vault/-hmac → local/with-material
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/note-use!` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-hmac` (`local/with-material`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn- commitment
  "The key commitment for message key k (a temporary entry): HMAC-SHA-256
   in the vault. Impure: reads the vault."
  ^bytes [k] (vault/hmac k (utf8 "signet/shared/v1/commit")))
```

### 45. signet.vault.file/save!

- Where: `src/signet/vault/file.clj:548` · snapshot `commit:ec08f9f81535` · hash `ed986fc98126`
- Inferred: `#{:concurrency :state/read :state/write :unknown/external :unknown/java :unknown/param}` · shade **impure**
  - `:concurrency` ← signet.vault.file/save! → clojure.core/locking
  - `:state/read` ← signet.vault.file/save! → signet.vault.file/unlocked-state → clojure.core/deref
  - `:state/write` ← signet.vault.file/save! → signet.vault.file/write-file! → clojure.core/swap!
  - `:unknown/external` ← signet.vault.file/save! → signet.vault.file/write-file! → cedn.core/canonical-bytes
  - `:unknown/java` ← signet.vault.file/save! → signet.vault.file/write-file! → signet.vault/aead-encrypt → signet.vault/run-op → signet.vault/with-read → ./release
  - `:unknown/param` ← signet.vault.file/save! → signet.vault.file/write-file! → signet.vault/destroy-temp! → signet.vault/-destroy! → local/destroy!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault.file/unlocked-state` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-destroy!` (`local/destroy!`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 46. signet.impl.jvm/split-bytes

- Where: `src/signet/impl/jvm.clj:430` · snapshot `commit:ec08f9f81535` · hash `e79673b0755a`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 47. signet.impl.jvm-secp256k1/detect-sig-format

- Where: `src/signet/impl/jvm_secp256k1.clj:115` · snapshot `commit:ec08f9f81535` · hash `e5c4f6303ca2`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 48. signet.vault/sign

- Where: `src/signet/vault.cljc:828` · snapshot `commit:ec08f9f81535` · hash `536a5ede6d45`
- Inferred: `#{:state/read :unknown/java :unknown/param}` · shade **unknown**
  - `:state/read` ← signet.vault/sign → signet.vault/run-op → signet.vault/note-use! → clojure.core/deref
  - `:unknown/java` ← signet.vault/sign → signet.vault/run-op → signet.vault/with-read → ./release
  - `:unknown/param` ← signet.vault/sign → signet.vault/-sign → local/with-material
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/note-use!` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-sign` (`local/with-material`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 49. signet.key/->Secp256k1KeyPair

- Where: `src/signet/key.cljc:64` · snapshot `commit:ec08f9f81535` · hash `22246ea748eb`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defrecord Secp256k1KeyPair [type crv x d])
```

### 50. signet.password/derive!

- Where: `src/signet/password.clj:60` · snapshot `commit:ec08f9f81535` · hash `95dafc9397e6`
- Inferred: `#{:state/read :state/write :unknown/java :unknown/param}` · shade **impure**
  - `:state/read` ← signet.password/derive! → signet.password/kid-of → signet.vault/hmac → signet.vault/run-op → signet.vault/note-use! → clojure.core/deref
  - `:state/write` ← signet.password/derive! → signet.vault/destroy-temp! → clojure.core/swap!
  - `:unknown/java` ← signet.password/derive! → signet.password/kid-of → signet.vault/hmac → signet.vault/run-op → signet.vault/with-read → ./release
  - `:unknown/param` ← signet.password/derive! → signet.password/kid-of → signet.vault/hmac → signet.vault/-hmac → local/with-material
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `signet.vault/note-use!` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `signet.vault/-hmac` (`local/with-material`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 51. signet.impl.jvm/bigint->le-bytes

- Where: `src/signet/impl/jvm.clj:155` · snapshot `commit:ec08f9f81535` · hash `01ab6d352933`
- Inferred: `#{:unknown/java}` · shade **unknown**
  - `:unknown/java` ← signet.impl.jvm/bigint->le-bytes → java.lang.System/arraycopy
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 52. signet.impl.jvm/ed25519-verify

- Where: `src/signet/impl/jvm.clj:89` · snapshot `commit:ec08f9f81535` · hash `fad6dc99b8a8`
- Inferred: `#{:unknown/java}` · shade **unknown**
  - `:unknown/java` ← signet.impl.jvm/ed25519-verify → ./update
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 53. mcp-http.session/cleanup-expired-sessions!

- Where: `modules/mcp-http/src/mcp_http/session.clj:229` · snapshot `commit:638abc04eb6e` · hash `a5c1f441d796`
- Inferred: `#{:io/log :nondet :state/read :state/write :unknown/external}` · shade **impure**
  - `:nondet` ← mcp-http.session/cleanup-expired-sessions! → mcp-http.session/expired? → http-core.util/current-time-ms → java.lang.System/currentTimeMillis
  - `:io/log` ← mcp-http.session/cleanup-expired-sessions! → taoensso.trove/log!
  - `:state/read` ← mcp-http.session/cleanup-expired-sessions! → clojure.core/deref
  - `:state/write` ← mcp-http.session/cleanup-expired-sessions! → mcp-http.session/destroy-session! → clojure.core/swap!
  - `:unknown/external` ← mcp-http.session/cleanup-expired-sessions! → mcp-http.session/destroy-session! → org.httpkit.server/close
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `http-core.util/current-time-ms` (`java.lang.System/currentTimeMillis`), inherited
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `mcp-http.session/cleanup-expired-sessions!` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 54. calculate.engine/enhance-error-message

- Where: `modules/calculate/src/calculate/engine.clj:1229` · snapshot `commit:638abc04eb6e` · hash `1c4ecf6355e2`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

;; … (5 more lines)
```

### 55. bb-mcp-server.protocol.router/register-handler!

- Where: `src/bb_mcp_server/protocol/router.clj:11` · snapshot `commit:638abc04eb6e` · hash `9df13b23bdfa`
- Inferred: `#{:io/log :state/read :state/write}` · shade **impure**
  - `:io/log` ← bb-mcp-server.protocol.router/register-handler! → taoensso.trove/log!
  - `:state/read` ← bb-mcp-server.protocol.router/register-handler! → clojure.core/deref
  - `:state/write` ← bb-mcp-server.protocol.router/register-handler! → clojure.core/swap!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `bb-mcp-server.protocol.router/register-handler!` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 56. mcp-nrepl.state.results/deliver-error!

- Where: `modules/mcp-nrepl/src/mcp_nrepl/state/results.clj:90` · snapshot `commit:638abc04eb6e` · hash `72d945ed98e9`
- Inferred: `#{:concurrency :state/read :state/write :unknown/param}` · shade **impure**
  - `:concurrency` ← mcp-nrepl.state.results/deliver-error! → clojure.core/deliver
  - `:state/read` ← mcp-nrepl.state.results/deliver-error! → clojure.core/deref
  - `:state/write` ← mcp-nrepl.state.results/deliver-error! → clojure.core/swap!
  - `:unknown/param` ← mcp-nrepl.state.results/deliver-error! → local/message-id
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `mcp-nrepl.state.results/deliver-error!` (`clojure.core/deref`)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `mcp-nrepl.state.results/deliver-error!` (`local/message-id`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 57. mcp-nrepl.state.watchers/start-connection-watchers!

- Where: `modules/mcp-nrepl/src/mcp_nrepl/state/watchers.clj:357` · snapshot `commit:638abc04eb6e` · hash `8394da45e2b0`
- Inferred: `#{:concurrency :eval :io/log :io/net :io/process :nondet :state/read :state/write :unknown/java :unknown/param}` · shade **impure**
  - `:concurrency` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → ./start
  - `:io/net` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → mcp-nrepl.state.watchers/receive-loop! → bencode.core/read-bencode
  - `:nondet` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → mcp-nrepl.state.watchers/receive-loop! → mcp-nrepl.state.watchers/process-nrepl-response! → java.lang.System/currentTimeMillis
  - `:unknown/java` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → ./setDaemon
  - `:unknown/param` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → mcp-nrepl.state.watchers/receive-loop! → mcp-nrepl.state.watchers/process-nrepl-response! → mcp-nrepl.state.results/deliver-result! → local/message-id
  - `:io/process` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → ./start
  - `:io/log` ← mcp-nrepl.state.watchers/start-connection-watchers! → taoensso.trove/log!
  - `:state/read` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → clojure.core/deref
  - `:state/write` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → clojure.core/swap!
  - `:eval` ← mcp-nrepl.state.watchers/start-connection-watchers! → mcp-nrepl.state.watchers/start-receive-watcher! → mcp-nrepl.state.watchers/receive-loop! → mcp-nrepl.client.messaging/convert-bencode-response → mcp-nrepl.client.messaging/bytes-to-string → java.lang.Class/forName
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `mcp-nrepl.state.watchers/process-nrepl-response!` (`java.lang.System/currentTimeMillis`), inherited
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `mcp-nrepl.state.watchers/start-receive-watcher!` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `mcp-nrepl.state.results/deliver-result!` (`local/message-id`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 58. bb-mcp-server.registry/Transport

- Where: `src/bb_mcp_server/registry.clj:59` · snapshot `commit:638abc04eb6e` · hash `5ea0b0405bc9`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def Transport
     "Valid transport identifiers"
     [:enum :rest :mcp-http :mcp-stdio])
```

### 59. streamable-http.util/json-rpc-error

- Where: `modules/streamable-http/src/streamable_http/util.clj:16` · snapshot `commit:638abc04eb6e` · hash `a42ad76cbbef`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def json-rpc-error "See http-core.util/json-rpc-error" core-util/json-rpc-error)
```

### 60. http-core.core/module

- Where: `modules/http-core/src/http_core/core.clj:51` · snapshot `commit:638abc04eb6e` · hash `f59b92b18a1b`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def module
     "http-core module lifecycle implementation."
     {:start start
      :stop stop
      :status status})
```

### 61. bb-mcp-server.protocol.errors/format-error-data

- Where: `src/bb_mcp_server/protocol/errors.clj:219` · snapshot `commit:638abc04eb6e` · hash `3c82ca6fde8d`
- Inferred: `#{:unknown/java}` · shade **unknown**
  - `:unknown/java` ← bb-mcp-server.protocol.errors/format-error-data → bb-mcp-server.protocol.errors/simplify-stack-trace:1 → bb-mcp-server.protocol.errors/simplify-stack-trace:2 → ./getStackTrace
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 62. code-browser.core/!rescan-locks

- Where: `modules/code-browser-v2/src/code_browser/core.clj:43` · snapshot `commit:638abc04eb6e` · hash `d51d77635d2c`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defonce ^{:doc "Per-file locks to serialize concurrent rescans of the same file.
   Prevents race conditions where parallel retract/transact operations
   on the same file path interleave and produce empty results."}
 !rescan-locks
         (atom {}))
```

### 63. mcp-nrepl.client.socket-connection/connect

- Where: `modules/mcp-nrepl/src/mcp_nrepl/client/socket_connection.clj:8` · snapshot `commit:638abc04eb6e` · hash `82c7a9c4644a`
- Inferred: `#{:io/log :nondet :state/write :unknown/external :unknown/java}` · shade **impure**
  - `:nondet` ← mcp-nrepl.client.socket-connection/connect → java.lang.System/currentTimeMillis
  - `:io/log` ← mcp-nrepl.client.socket-connection/connect → taoensso.trove/log!
  - `:state/write` ← mcp-nrepl.client.socket-connection/connect → mcp-nrepl.state.connection/register-connection! → clojure.core/swap!
  - `:unknown/external` ← mcp-nrepl.client.socket-connection/connect → mcp-nrepl.state.connection/register-connection! → mcp-nrepl.state.connection/generate-human-readable-connection-id → com.github.franks42.uuidv7.core/uuidv7
  - `:unknown/java` ← mcp-nrepl.client.socket-connection/connect → ./getInputStream
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `mcp-nrepl.client.socket-connection/connect` (`java.lang.System/currentTimeMillis`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 64. clojure-lsp-cli/resolve-server

- Where: `scripts/clojure_lsp_cli.clj:93` · snapshot `commit:638abc04eb6e` · hash `dc99d1d035c2`
- Inferred: `#{:io/fs}` · shade **impure**
  - `:io/fs` ← clojure-lsp-cli/resolve-server → bb-mcp-server.mcp-client/find-port-by-nickname → clojure.core/slurp
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 65. message-bus.teams/get-team

- Where: `modules/message-bus/src/message_bus/teams.clj:76` · snapshot `commit:638abc04eb6e` · hash `23c17cb2fda0`
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← message-bus.teams/get-team → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `message-bus.teams/get-team` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 66. bb-mcp-server.registry/list-tools-for-module

- Where: `src/bb_mcp_server/registry.clj:429` · snapshot `commit:638abc04eb6e` · hash `91786a3f91a9`
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← bb-mcp-server.registry/list-tools-for-module → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `bb-mcp-server.registry/list-tools-for-module` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 67. claude-subprocess.process/process-alive?

- Where: `modules/claude-subprocess-provider/src/claude_subprocess/process.clj:39` · snapshot `commit:638abc04eb6e` · hash `236755f27ba5`
- Inferred: `#{:io/process :state/read}` · shade **impure**
  - `:io/process` ← claude-subprocess.process/process-alive? → ./isAlive
  - `:state/read` ← claude-subprocess.process/process-alive? → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `claude-subprocess.process/process-alive?` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn process-alive?
  "Check if process is still running."
  [proc-map]
  (and @(:alive? proc-map)
       (.isAlive (:proc (:process proc-map)))))
```

### 68. mcp-nrepl.state.results/ensure-connection-result-queue!

- Where: `modules/mcp-nrepl/src/mcp_nrepl/state/results.clj:24` · snapshot `commit:638abc04eb6e` · hash `7754e51d10c6`
- Inferred: `#{:state/write}` · shade **impure**
  - `:state/write` ← mcp-nrepl.state.results/ensure-connection-result-queue! → clojure.core/swap!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 69. rest-api.core/create-rest-router

- Where: `modules/rest-api/src/rest_api/core.clj:29` · snapshot `commit:638abc04eb6e` · hash `1f52685c78cb`
- Inferred: `#{:io/fs :io/log :unknown/param}` · shade **impure**
  - `:io/fs` ← rest-api.core/create-rest-router → rest-api.handlers/create-rest-router → rest-api.handlers/handle-call-module-tool → rest-api.handlers/parse-json-body → clojure.core/slurp
  - `:io/log` ← rest-api.core/create-rest-router → rest-api.handlers/create-rest-router → rest-api.handlers/handle-openapi → taoensso.trove/log!
  - `:unknown/param` ← rest-api.core/create-rest-router → rest-api.handlers/create-rest-router → rest-api.handlers/handle-openapi → local/list-tools-fn
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `rest-api.handlers/handle-openapi` (`local/list-tools-fn`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(def create-rest-router
     "Create a router for REST API endpoints.
   See rest-api.handlers/create-rest-router for details."
     handlers/create-rest-router)
```

### 70. bb-mcp-server.modules.clojure-lsp.jsonrpc/read-message!

- Where: `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/jsonrpc.clj:20` · snapshot `commit:638abc04eb6e` · hash `60760dc9b1f6`
- Inferred: `#{:io/console :io/fs :io/log}` · shade **impure**
  - `:io/console` ← bb-mcp-server.modules.clojure-lsp.jsonrpc/read-message! → ./readLine
  - `:io/fs` ← bb-mcp-server.modules.clojure-lsp.jsonrpc/read-message! → ./read
  - `:io/log` ← bb-mcp-server.modules.clojure-lsp.jsonrpc/read-message! → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 71. datalevin-pod.core/get-schema

- Where: `modules/datalevin-pod/src/datalevin_pod/core.clj:170` · snapshot `commit:638abc04eb6e` · hash `6a4536e7da4b`
- Inferred: `#{:state/read :unknown/param}` · shade **unknown**
  - `:state/read` ← datalevin-pod.core/get-schema → clojure.core/deref
  - `:unknown/param` ← datalevin-pod.core/get-schema → local/schema-fn
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `datalevin-pod.core/get-schema` (`clojure.core/deref`)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `datalevin-pod.core/get-schema` (`local/schema-fn`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn get-schema
  "Get all user-defined attributes in the database."
  []
  (when-let [schema-fn (d-fn "schema")]
            (schema-fn @conn)))
```

### 72. script.scripts.statechart-validate/print-result

- Where: `scripts/statechart_validate.clj:60` · snapshot `commit:638abc04eb6e` · hash `d2a8100b545d`
- Inferred: `#{:io/console :io/process}` · shade **impure**
  - `:io/console` ← script.scripts.statechart-validate/print-result → clojure.core/println
  - `:io/process` ← script.scripts.statechart-validate/print-result → java.lang.System/exit
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 73. code-browser.sources.directory/clojure-file?

- Where: `modules/code-browser-v2/src/code_browser/sources/directory.clj:58` · snapshot `commit:638abc04eb6e` · hash `8cc6eeef3988`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn- clojure-file?
  "Return true if the path has a Clojure-related extension."
  [path]
  (let [p (str path)]
    (some #(str/ends-with? p %) clojure-extensions)))
```

### 74. clojure-lsp-cli/output-value

- Where: `scripts/clojure_lsp_cli.clj:86` · snapshot `commit:638abc04eb6e` · hash `8db97913ffd3`
- Inferred: `#{:io/console}` · shade **pure-modulo-logging**
  - `:io/console` ← clojure-lsp-cli/output-value → clojure.pprint/pprint
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn output-value
  "Output a value as EDN (default) or JSON."
  [value json?]
  (if json?
    (println (json/generate-string value {:pretty true}))
    (pp/pprint value)))
```

### 75. nrepl-proxy-server.server/delete-port-file!

- Where: `modules/nrepl-proxy-server/src/nrepl_proxy_server/server.clj:39` · snapshot `commit:638abc04eb6e` · hash `4d0d36e6b25e`
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← nrepl-proxy-server.server/delete-port-file! → ./exists
  - `:io/log` ← nrepl-proxy-server.server/delete-port-file! → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 76. claude-manager.registry/get-instance

- Where: `modules/claude-manager/src/claude_manager/registry.clj:62` · snapshot `commit:638abc04eb6e` · hash `6ce464cd97db`
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← claude-manager.registry/get-instance → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `claude-manager.registry/get-instance` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn get-instance
  "Get an instance by name.

   Returns:
     Instance map or nil if not found."
  [name]
  (get @instances name))
```

### 77. script.scripts.test-pod-concurrency/conn

- Where: `scripts/test_pod_concurrency.clj:34` · snapshot `commit:638abc04eb6e` · hash `7a3ce1a51436`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(def conn (d/get-conn db-path schema))
```

### 78. code-browser.sources.runtime/runtime-info

- Where: `modules/code-browser-v2/src/code_browser/sources/runtime.clj:64` · snapshot `commit:638abc04eb6e` · hash `e411c39e36e7`
- Inferred: `#{:io/log :unknown/param}` · shade **impure**
  - `:io/log` ← code-browser.sources.runtime/runtime-info → taoensso.trove/log!
  - `:unknown/param` ← code-browser.sources.runtime/runtime-info → local/expr/get-method
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `code-browser.sources.runtime/runtime-info` (`local/expr/get-method`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 79. expert-registry.curriculum/load-curriculum-file

- Where: `modules/expert-registry/src/expert_registry/curriculum.clj:54` · snapshot `commit:638abc04eb6e` · hash `04a44397633d`
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← expert-registry.curriculum/load-curriculum-file → clojure.core/slurp
  - `:io/log` ← expert-registry.curriculum/load-curriculum-file → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 80. mcp-nrepl.tools.nrepl-introspect-ns/format-error-response

- Where: `modules/mcp-nrepl/src/mcp_nrepl/tools/nrepl_introspect_ns.clj:28` · snapshot `commit:638abc04eb6e` · hash `98371c312825`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 81. bb-mcp-server.mcp-client/create-session!

- Where: `src/bb_mcp_server/mcp_client.clj:83` · snapshot `commit:638abc04eb6e` · hash `415f6eedc9d2`
- Inferred: `#{:io/net}` · shade **impure**
  - `:io/net` ← bb-mcp-server.mcp-client/create-session! → babashka.http-client/post
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 82. calculate.core/stop

- Where: `modules/calculate/src/calculate/core.clj:124` · snapshot `commit:638abc04eb6e` · hash `488d220290b8`
- Inferred: `#{:io/log :state/read :state/write :unknown/param}` · shade **impure**
  - `:io/log` ← calculate.core/stop → taoensso.trove/log!
  - `:state/read` ← calculate.core/stop → bb-mcp-server.registry/unregister! → clojure.core/deref
  - `:state/write` ← calculate.core/stop → bb-mcp-server.registry/unregister! → clojure.core/swap!
  - `:unknown/param` ← calculate.core/stop → bb-mcp-server.registry/unregister! → bb-mcp-server.registry/notify-list-changed! → local/callback
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `bb-mcp-server.registry/unregister!` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `bb-mcp-server.registry/notify-list-changed!` (`local/callback`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 83. bb-mcp-server.modules.clojure-lsp.core/clj-status-tool

- Where: `modules/clojure-lsp/src/bb_mcp_server/modules/clojure_lsp/core.clj:321` · snapshot `commit:638abc04eb6e` · hash `39159f904015`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 84. mcp-nrepl.state.local-nrepl-server/format-connection

- Where: `modules/mcp-nrepl/src/mcp_nrepl/state/local_nrepl_server.clj:141` · snapshot `commit:638abc04eb6e` · hash `7a1c5462526f`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn format-connection
  "Format host:port connection string."
  [host port]
  (str host ":" port))
```

### 85. sente-browser.bootstrap/stop!

- Where: `modules/sente-browser/src/sente_browser/bootstrap.clj:736` · snapshot `commit:638abc04eb6e` · hash `751ef9acfacb`
- Inferred: `#{:io/log :state/read :state/write :unknown/param}` · shade **impure**
  - `:io/log` ← sente-browser.bootstrap/stop! → taoensso.trove/log!
  - `:state/read` ← sente-browser.bootstrap/stop! → clojure.core/deref
  - `:state/write` ← sente-browser.bootstrap/stop! → clojure.core/reset!
  - `:unknown/param` ← sente-browser.bootstrap/stop! → local/server
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `sente-browser.bootstrap/stop!` (`clojure.core/deref`)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `sente-browser.bootstrap/stop!` (`local/server`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 86. mcp-nrepl.client.connection/read-connection-file

- Where: `modules/mcp-nrepl/src/mcp_nrepl/client/connection.clj:43` · snapshot `commit:638abc04eb6e` · hash `dd1909b6b5d4`
- Inferred: `#{:io/fs}` · shade **impure**
  - `:io/fs` ← mcp-nrepl.client.connection/read-connection-file → clojure.core/slurp
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 87. mcp-nrepl.client.socket-connection/cleanup-closed-connections

- Where: `modules/mcp-nrepl/src/mcp_nrepl/client/socket_connection.clj:66` · snapshot `commit:638abc04eb6e` · hash `99b1fec3cf69`
- Inferred: `#{:io/log :nondet :state/write}` · shade **impure**
  - `:nondet` ← mcp-nrepl.client.socket-connection/cleanup-closed-connections → mcp-nrepl.state.connection/cleanup-old-connections! → java.lang.System/currentTimeMillis
  - `:io/log` ← mcp-nrepl.client.socket-connection/cleanup-closed-connections → mcp-nrepl.state.connection/cleanup-old-connections! → taoensso.trove/log!
  - `:state/write` ← mcp-nrepl.client.socket-connection/cleanup-closed-connections → mcp-nrepl.state.connection/cleanup-old-connections! → clojure.core/swap!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass the time as a value (the caller reads the clock) ← reads the clock in `mcp-nrepl.state.connection/cleanup-old-connections!` (`java.lang.System/currentTimeMillis`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn cleanup-closed-connections
  "Remove closed connections from state that are older than threshold-ms"
  [& {:keys [threshold-ms] :or {threshold-ms (* 60 60 1000)}}]
  (conn-state/cleanup-old-connections! :threshold-ms threshold-ms))
```

### 88. code-browser.sync/select-namespace!

- Where: `modules/code-browser-v2/src/code_browser/sync.clj:117` · snapshot `commit:638abc04eb6e` · hash `4726de6c5bbc`
- Inferred: `#{:io/log :state/write}` · shade **impure**
  - `:io/log` ← code-browser.sync/select-namespace!:2 → code-browser.sync/select-namespace!:4 → taoensso.trove/log!
  - `:state/write` ← code-browser.sync/select-namespace!:2 → code-browser.sync/select-namespace!:4 → clojure.core/swap!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 89. script.scripts.statechart-validate/print-issues

- Where: `scripts/statechart_validate.clj:51` · snapshot `commit:638abc04eb6e` · hash `f2101c5694bf`
- Inferred: `#{:io/console}` · shade **pure-modulo-logging**
  - `:io/console` ← script.scripts.statechart-validate/print-issues → clojure.core/println
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 90. sente-browser.code-browser/fetch-file-content

- Where: `modules/sente-browser/src/sente_browser/code_browser.clj:1325` · snapshot `commit:638abc04eb6e` · hash `002630d4949e`
- Inferred: `#{:io/fs :io/log}` · shade **impure**
  - `:io/fs` ← sente-browser.code-browser/fetch-file-content → clojure.core/slurp
  - `:io/log` ← sente-browser.code-browser/fetch-file-content → taoensso.trove/log!
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 91. rest-api.docs/module-toc-html

- Where: `modules/rest-api/src/rest_api/docs.clj:92` · snapshot `commit:638abc04eb6e` · hash `229277bd128d`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 92. bb-mcp-server.main/parse-args

- Where: `src/bb_mcp_server/main.clj:28` · snapshot `commit:638abc04eb6e` · hash `d522da90bea0`
- Inferred: `#{:io/console}` · shade **pure-modulo-logging**
  - `:io/console` ← bb-mcp-server.main/parse-args → clojure.core/println
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 93. stroopwafel.core/check-arity

- Where: `src/stroopwafel/core.clj:120` · snapshot `commit:4d432fbb843b` · hash `2daa5570c4a8`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 94. stroopwafel.datalog/value=

- Where: `src/stroopwafel/datalog.clj:14` · snapshot `commit:4d432fbb843b` · hash `86a0e3946b0d`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 95. stroopwafel.datalog/eval-expr

- Where: `src/stroopwafel/datalog.clj:307` · snapshot `commit:4d432fbb843b` · hash `812963ec56a5`
- Inferred: `#{:unknown/param}` · shade **unknown**
  - `:unknown/param` ← stroopwafel.datalog/eval-expr → local/f
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `stroopwafel.datalog/eval-expr` (`local/f`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 96. stroopwafel.core/evaluate

- Where: `src/stroopwafel/core.clj:13` · snapshot `commit:4d432fbb843b` · hash `740625886e52`
- Inferred: `#{:state/read :unknown/param}` · shade **unknown**
  - `:state/read` ← stroopwafel.core/evaluate → stroopwafel.datalog/eval-token → stroopwafel.datalog/eval-token* → stroopwafel.datalog/eval-checks:5 → stroopwafel.datalog/eval-check:5 → stroopwafel.datalog/query-matches → stroopwafel.datalog/eval-body → stroopwafel.datalog/join → stroopwafel.datalog/candidates → clojure.core/deref
  - `:unknown/param` ← stroopwafel.core/evaluate → stroopwafel.datalog/check-keys → local/allowed
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `stroopwafel.datalog/candidates` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `stroopwafel.datalog/check-keys` (`local/allowed`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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
;; … (46 more lines)
```

### 97. build/clean

- Where: `build.clj:26` · snapshot `commit:ec08f9f81535` · hash `8c80e9bfe53b`
- Inferred: `#{:io/console :unknown/external}` · shade **impure**
  - `:io/console` ← build/clean → clojure.core/println
  - `:unknown/external` ← build/clean → clojure.tools.build.api/delete
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

```clojure
(defn clean [_]
  (println "Cleaning target directory...")
  (b/delete {:path "target"})
  (println "Done."))
```

### 98. stroopwafel.datalog/arity-mismatches

- Where: `src/stroopwafel/datalog.clj:950` · snapshot `commit:4d432fbb843b` · hash `68073c72eb09`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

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

### 99. stroopwafel.datalog/block-states

- Where: `src/stroopwafel/datalog.clj:478` · snapshot `commit:4d432fbb843b` · hash `6bc317357438`
- Inferred: `#{:state/read}` · shade **read-only**
  - `:state/read` ← stroopwafel.datalog/block-states → stroopwafel.datalog/join → stroopwafel.datalog/candidates → clojure.core/deref
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `stroopwafel.datalog/candidates` (`clojure.core/deref`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 100. stroopwafel.datalog/visible?

- Where: `src/stroopwafel/datalog.clj:110` · snapshot `commit:4d432fbb843b` · hash `cf307d90b9d6`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn visible?
  "Returns true if a fact with the given origin set is visible
   to a block with the given trusted origin set.

   A fact is visible when its origin is a subset of trusted origins."
  [fact-origin trusted]
  (set/subset? fact-origin trusted))
```

### 101. stroopwafel.datalog/variable?

- Where: `src/stroopwafel/datalog.clj:6` · snapshot `commit:4d432fbb843b` · hash `70e3914732ed`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn variable?
  "Returns true if the given value represents a logic variable.

   A variable is defined as a symbol whose name starts with '?'."
  [var]
  (and (symbol? var)
       (str/starts-with? (name var) "?")))
```

### 102. build/install

- Where: `build.clj:60` · snapshot `commit:ec08f9f81535` · hash `0a1c5a62370e`
- Inferred: `#{:io/console :state/read :unknown/external}` · shade **impure**
  - `:io/console` ← build/install → clojure.core/println
  - `:state/read` ← build/install → clojure.core/deref
  - `:unknown/external` ← build/install → clojure.tools.build.api/install
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `build/install` (`clojure.core/deref`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 103. stroopwafel.datalog/derive-round

- Where: `src/stroopwafel/datalog.clj:503` · snapshot `commit:4d432fbb843b` · hash `661247ba0290`
- Inferred: `#{:state/read :unknown/param}` · shade **unknown**
  - `:state/read` ← stroopwafel.datalog/derive-round → stroopwafel.datalog/block-states → stroopwafel.datalog/join → stroopwafel.datalog/candidates → clojure.core/deref
  - `:unknown/param` ← stroopwafel.datalog/derive-round → local/fact
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `stroopwafel.datalog/candidates` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `stroopwafel.datalog/derive-round` (`local/fact`)
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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

### 104. stroopwafel.datalog/adds-origin?

- Where: `src/stroopwafel/datalog.clj:62` · snapshot `commit:4d432fbb843b` · hash `4f9ee33502b5`
- Inferred: `#{}` · shade **pure**
- [ ] inferred is right
- Label: 
- Notes: 

```clojure
(defn adds-origin?
  "True when inserting `fact` with `origin` would make it visible somewhere
   it isn't yet: no origin set already kept for it is a subset of `origin`."
  [store fact origin]
  (not-any? #(set/subset? % origin) (get store fact)))
```

### 105. stroopwafel.datalog/fire-rule

- Where: `src/stroopwafel/datalog.clj:403` · snapshot `commit:4d432fbb843b` · hash `ea288afea467`
- Inferred: `#{:state/read :unknown/param}` · shade **unknown**
  - `:state/read` ← stroopwafel.datalog/fire-rule:2 → stroopwafel.datalog/fire-rule:3 → stroopwafel.datalog/eval-body → stroopwafel.datalog/join → stroopwafel.datalog/candidates → clojure.core/deref
  - `:unknown/param` ← stroopwafel.datalog/fire-rule:2 → stroopwafel.datalog/fire-rule:3 → stroopwafel.datalog/fire-states → stroopwafel.datalog/eval-let → stroopwafel.datalog/eval-expr → local/f
- [ ] inferred is right
- Label: 
- Purer by signature? (tick what applies; `←` marks the analysis's suggestion)
  - [ ] pass state as a value (a store/db snapshot, or the atom's current value) ← reads state in `stroopwafel.datalog/candidates` (`clojure.core/deref`), inherited
  - [ ] replace a callback parameter with a value ← calls a handed-in fn in `stroopwafel.datalog/eval-expr` (`local/f`), inherited
  - [ ] split into a pure core + a convenience wrapper that supplies the defaults
  - [ ] not worth it here
  - [ ] other: 
- Notes: 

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
