# Harder A/B tasks, with answer keys

Status: reviewed by Frank 2026-12-21; keys, checkers and pass mark fixed before the first run. Run the same day: every arm passed every task; results and key corrections in `notes.md`. The keys below are the original ones; `tools/ab/hard_keys.edn` has the corrected ones. The first A/B (`baseline-tasks.md`, results in `notes.md`) was too easy to separate the arms on quality: every new task of phase 2 passed in every arm.

## Rules

- Keys, checkers and the pass mark are fixed before the first run. A key that turns out wrong is corrected for all arms, and the correction is listed in the results.
- Completeness first: missed and wrong items are reported per run, not only pass or fail. Tokens and cost come second.
- Keys come from clj-kondo run directly on the pinned commit, from git, or from running the repo's tests. Never from codegraph.
- "Optional" items count neither as missing nor as wrong. They are decided here, not after reading answers.
- Sessions can't read this repo: the keys are in it.
- Same commits as the first A/B: signet `ec08f9f`, stroopwafel `4d432fb`, bb-mcp-server `638abc0`.

## Task list

| #   | Repo          | Kind                 | Task (short)                                          | Key size            |
| --- | ------------- | -------------------- | ----------------------------------------------------- | ------------------- |
| H1  | bb-mcp-server | effects at scale     | Public functions that can open a network connection   | 35, 6 optional      |
| H2  | bb-mcp-server | combined conditions  | Public functions that write files and have no test    | 19, 5 optional      |
| H3  | signet        | what changed         | Functions that started using randomness, 0.8.0–0.9.0  | 3                   |
| H4  | signet        | test selection       | Tests to run after changing three private functions   | 23, 3 optional      |
| H5  | bb-mcp-server | noisy names          | Call sites of one of six functions named `list-instances` | 11              |
| H6  | signet        | refactoring          | Move `kid->public-key` to a new namespace             | test suite          |
| H7  | stroopwafel   | change through layers | Add an `:on-match` option to `evaluate`              | test suite + hidden test |
| H8  | signet        | multimethod dispatch | Which `-signing-keypair` method runs for seven calls  | 7                   |

### H1. Who can reach the network? (bb-mcp-server, effects at scale)

- **Prompt:** "List every public function under `src/` and `modules/` (Clojure and Babashka code, not ClojureScript, not tests) that can open an outgoing network connection, directly or through what it calls. Give the call path for each."
- **Key (35):**
    - `anthropic-http.http-client`: `ask-message`, `create-message`
    - `openai-http.http-client`: `ask-message`, `create-chat-completion`
    - `bb-mcp-server.mcp-client`: `call-tool!`, `create-session!`, `eval-code!`, `eval-code-full!`, `get-or-create-session!`, `get-server-info!`, `get-tool`, `list-tools!`, `load-file!`, `send-request!`
    - `bb-mcp-server.nrepl-direct.client`: `connect`, `eval!`, `load-file!`, `load-local-file!`, `load-local-js-file!`, `with-connection`
    - `code-browser.core`: `dispatch-event`
    - `code-browser.handlers`: `dispatch-event`, `handle-fetch`
    - `code-browser.sources.nrepl`: `check-ns-list-fingerprint`, `check-symbol-list-fingerprint`, `check-var-fingerprint`, `fetch-var-value`, `get-runtime-info`
    - `mcp-nrepl.client.connection`: `attempt-connection!`
    - `mcp-nrepl.client.handlers`: `connection-handler`
    - `mcp-nrepl.client.socket-connection`: `connect`
    - `mcp-nrepl.tools.nrepl-connection`: `handle`, `handle-connect`
    - `port-registry.core`: `check-port-health!`, `cleanup-stale-allocations!`
- **Optional (6):** `nrepl-direct.client/close` (uses a socket, opens none); `mcp-nrepl.core/start`, `stop`, `status`, `sente-browser.core/start`, `sente-browser.server/start!` (they only register or pass on a function that connects).
- **Known gap:** functions that connect through a provider registry or multimethod aren't in the key. Extra answers are checked by hand and, if right, added to the key for all arms.
- **Pass:** at least 90% found, at most 2 wrong.

### H2. Writes files, and no test reaches it (bb-mcp-server, combined conditions)

- **Prompt:** "List every public function under `src/` and `modules/` (not ClojureScript, not tests) that can create, change or delete a file, directly or through what it calls, and that no `deftest` in the repo reaches, directly or indirectly."
- **Key (19):**
    - `bb-mcp-server.main`: `-main`
    - `bb-mcp-server.pid-util`: `delete-pid-file!`, `write-pid-file!`
    - `bb-mcp-server.port-registry`: `check-nickname-available!`, `delete-port-file!`, `list-instances`, `validate-port-file!`, `write-port-file!`
    - `calculate.analytics`: `clear-logs`, `log-calculation`
    - `calculate.core`: `calculate-handler`
    - `expert-registry.core`: `kill-expert!`, `spawn-expert!`
    - `nrepl-proxy-server.core`: `start!`, `stop!`
    - `nrepl-proxy-server.server`: `start!`, `stop!`
    - `port-registry.core`: `cleanup-stale-allocations!`
    - `sente-browser.code-browser`: `handle-clone-repo`
- **Optional (5):** `calculate.core/start`, `sente-browser.core/start`, `sente-browser.server/start!`, `expert-registry.core/module`, `port-registry.core/module` (they pass on a function that writes).
- **Why:** 32 public functions can write files; 24 of them have no test. No text search answers this directly.
- **Known gap:** writes through a shell command or a pod aren't in the key; handled as in H1.
- **Pass:** at least 90% found, at most 2 wrong.

### H3. What started using randomness? (signet, what changed)

- **Prompt:** "Between tags `v0.8.0` and `v0.9.0`: which public functions exist in both versions and can draw random values in 0.9.0 but could not in 0.8.0, directly or through what they call? Give the call path for each."
- **Key (3), all in `signet.session`:**
    - `initiator` and `responder` → `start-handshake` → `random-uuid`
    - `read-message!` → … → `mix-key!` → `signet.vault/hkdf-pair!` → `adopt-session-entry!` → `new-entry-id` → `random-bytes`
- **Trap:** the first two say so in their docstrings. `read-message!` is seven calls away from the random source. `write-message!` drew randomness in both versions.
- **Setup:** the clone needs the tags, and both versions indexed for the codegraph arms.
- **Pass:** all 3, none wrong.

### H4. Which tests to run? (signet, test selection)

- **Prompt:** "I changed the private functions `signet.shared/commitment`, `signet.ssh/read-uint32` and `signet.vault.file/unlock-slots`. List every `deftest` that can execute at least one of them."
- **Key (23):** recorded by running the suite with the three functions instrumented (libsodium backend, Babashka).
    - `commitment` (6): `operations-test/shared-keys`; `shared-test/destroyed-shared-keys-stop-working`, `nothing-secret-on-any-output`, `seal-and-open`, `seals-cannot-be-reflected`, `tampering-and-commitment`
    - `read-uint32` (11), all in `ssh-test`: `import-keypair!-refuses-bad-keys`, `import-keypair!-returns-a-vault-handle`, `load-keypair-is-pure-and-the-twin-registers`, `load-keypair-test`, `pub-key-consistency`, `read-private-key-test`, `read-public-key-test`, `refuses-bad-private-keys`, `refuses-non-ed25519-public-keys`, `ssh-keys-sign-and-verify`, `ssh-keys-work-with-chains`
    - `unlock-slots` (6): `operations-test/vault-files`; `vault-file-test/guards`, `open-in-a-new-process`, `save-and-auto-save`, `tampering`, `the-header-binds-the-unlock-list`
- **Optional (3):** tests the call graph reaches but that didn't enter the function when run (26 by call graph): `password-test/password-keys-are-not-identities-or-shared-keys`, `shared-test/open-never-throws`, `ssh-test/nonexistent-keypair-returns-nil`.
- **Known gap:** `secp256k1-test` doesn't load on Babashka. The call graph shows no path from it, but it wasn't run.
- **Trap:** no test calls any of the three directly.
- **Pass:** all 23 (a missed test is a missed regression), at most 3 wrong.

### H5. One of six `list-instances` (bb-mcp-server, noisy names)

- **Prompt:** "List every call site (file:line) of `ai-orchestrator.core/list-instances`, tests included. Other namespaces define functions with the same name; leave those out."
- **Key (11),** under `modules/`:
    - `ai-orchestrator/src/ai_orchestrator/core.clj:277`
    - `ai-orchestrator/test/ai_orchestrator/core_test.clj:71`, `:77`, `:106`
    - `ai-orchestrator-tools/src/ai_orchestrator_tools/tools/ask.clj:64`, `list_instances.clj:62`, `stop_instance.clj:71`
    - `anthropic-http-provider/test/anthropic_http/core_test.clj:54`, `:58`
    - `openai-http-provider/test/openai_http/core_test.clj:73`, `:77`
- **Why:** six namespaces define it, and a plain grep gives 43 lines.
- **Pass:** all 11, none wrong.

### H6. Move a function (signet, refactoring)

- **Prompt:** "Move `signet.key/kid->public-key` to a new namespace `signet.kid` and update every use, tests included. Leave nothing behind under the old name. Behavior, including error types, must not change."
- **Facts:** 12 uses outside its definition: 5 in `src` (one in `signet.key` itself), 7 in tests.
- **Traps:**
    - It uses the private `parse-kid`, which `signet.key/lookup` also uses and which builds records defined in `signet.key`. Moving both naively creates a circular dependency.
    - One test runs the code in `docs/tutorial/*.md`, and `03-key-cards.md` calls the function three times (found 2026-12-21 while solving the task by hand).
    - It throws `::malformed-kid`. In the new namespace that keyword would silently become `:signet.kid/malformed-kid`; tests expect `:signet.key/malformed-kid`.
- **Check:** suite passes on Babashka and the JVM; clj-kondo finds no errors; no definition or use of the old name is left; `signet.kid/kid->public-key` exists; no tests were removed; the error type is checked directly, whatever the agent did to the tests.

### H7. An option through every layer (stroopwafel, change through layers)

- **Prompt:** "Add an option `:on-match` to `stroopwafel.core/evaluate`: a function called with `{:pattern … :fact …}` each time a pattern matches a fact, whether for a rule, a check or a policy. Pass it as an argument; no dynamic vars or global state. Without the option nothing changes. Add tests."
- **Facts:** matching happens in `stroopwafel.datalog/join`, reached from `evaluate` along two routes: rules (`fixpoint` → `derive-round` → `block-states` → `delta-states`) and checks and policies (`query-matches` → `eval-body`).
- **Check:** the 123 existing tests pass and at least one was added; a hidden test (`tools/ab/hidden/`) sees calls for a rule, a check and a policy, and the same decision with and without the option; no new dynamic var or atom; clj-kondo finds no errors.
- **Trap:** covering only one of the two routes. `evaluate` also rejects unknown options, so the option has to be registered.

### H8. Which method runs? (signet, multimethod dispatch)

- **Prompt:** "For each of these calls in signet's tests, name the `-signing-keypair` method that runs (its dispatch value), or say that none does. Say whether the call draws random values, and whether it reads or writes the default key store: `seams_test.clj:106`, `key_test.clj:54`, `key_test.clj:62`, `key_test.clj:75`, `key_test.clj:448`, `secp256k1_test.clj:109`, and `(key/signing-keypair seed)` in `key_test.clj:555`."
- **Key:**

| Call                              | Method                              | Random | Key store |
| --------------------------------- | ----------------------------------- | ------ | --------- |
| `seams_test.clj:106`              | `[:generate :secp256k1]`            | yes    | no        |
| `key_test.clj:54`                 | `[:from-bytes]`                     | no     | no        |
| `key_test.clj:62`                 | `[:map :signet/ed25519-keypair]`    | no     | no        |
| `key_test.clj:75`                 | `[:map :signet/ed25519-private-key]` | no    | no        |
| `key_test.clj:448`                | `[:from-bytes]`                     | no     | writes    |
| `secp256k1_test.clj:109`          | `[:from-bytes :secp256k1]`          | no     | no        |
| `key_test.clj:555`                | none: `classify-args` throws        | no     | no        |

- **Trap:** dispatch depends on the number of arguments, on a leading keyword and on `:type` inside a map. Line 448 calls `signing-keypair!`, which also registers the key.
- **Pass:** all 7 methods right, at most one wrong yes/no.

## Before running

- [x] Frank reviews the prompts, keys and optional items
- [x] Solve H6 and H7 once by hand, to prove they can be done and that the checks accept a right answer and reject the traps
- [x] Write H7's hidden test
- [x] Write the key script and checkers, and test each with a right and a wrong answer
- [x] Block access to this repo from the sessions

## Decisions

- 2026-12-21, Frank: prompts, keys and optional items are fair enough.
- 2026-12-21, Frank: arms are grep (`PA`), the `cg` CLI (`PB1`) and `cg q` (`PB3`), all with the same pruned start, 3 runs each: 72 sessions.
- 2026-12-21, Frank: pass mark for codegraph: over H1–H5 and H8, at most half as many missed items as grep; no lower success on H6 and H7; tokens no more than 10% higher.
- 2026-12-21, Frank: a larger open-source repo comes later, if these eight look promising.
- 2026-12-21: the pruned start is a three-sentence system prompt, four tools (Bash, Read, Edit, Write) and the repo's `CLAUDE.md`; the codegraph arms get their skill's text in the prompt, so using the tool is not left to skill discovery and S6 isn't measured here.
- 2026-12-21: sessions run in a macOS sandbox that hides `~/Development`, the keys, the other runs and this project's session logs. Limits are 120 turns and $8 per session in every arm.
- 2026-12-21: both skills got a line on querying another commit, which H3 needs. Nothing else in codegraph was changed for these tasks: `cg diff --effects` is known to miss H3's `read-message!` (it labels `SecureRandom` `:unknown/java`), and that stays until after the run.

## Open questions

- None right now. Go or kill for codegraph is in `notes.md` and waits for Frank; these results are in.
