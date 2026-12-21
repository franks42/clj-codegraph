# S0.4 baseline task set (draft for Frank's review)

**Status:** approved by Frank, 2026-12-19 (defaults accepted; see Decisions). A/B runs need the stage 1 tools (M2, M5) first.
**Used by:** S5 (agent benefit) and S6 (tool ergonomics), design §9.

---

## How the A/B runs

- ~~**Arms:** (A) Claude Code with native file tools plus a REPL, no codegraph; (B) the same plus the codegraph MCP tools and the CLAUDE.md snippet (M5). Same model, same prompt, fresh session per run.~~ Replaced by the arm variants below (design §8.1, O9).
- **Arms.** Same model, same task prompt, fresh session per run. Every B arm reaches the same daemon operations; only the front door differs.

| Arm | Setup                                                                                           | What it measures                                                  |
| --- | ----------------------------------------------------------------------------------------------- | ----------------------------------------------------------------- |
| A   | Claude Code with native file tools plus a REPL; no codegraph                                    | the baseline                                                      |
| B1  | A + the `cg` bb CLI + a Claude Code skill (`SKILL.md`: when to use which command, examples)     | named operations through skill + CLI                              |
| B2  | A + the same operations as MCP tools (M5) + a CLAUDE.md snippet saying when to use them         | named operations through MCP                                      |
| B3  | A + only `cg q` (read-only Datalog) + a schema document and the daemon's snapshot-scoping rules | how much the named operations are worth over raw Datalog          |
| B4  | A + only `explore` as one MCP tool (M5) + the same guidance                                     | one composite call vs several fine-grained ones (SpannerCG's bet) |
| A2  | A + the clojure-lsp CLI (`references`, `rename`, `clean-ns`, `diagnostics`) + a short skill     | the cheapest existing alternative to codegraph                    |

- **B4 and A2 (added 2026-12-19, Frank; see `prior-art.md`):**
  - **B4:** `explore` takes a question or a bag of names. In one budgeted call it returns the relevant source in Read format (counts as read), the call paths among the hits, and dependents with the tests that reach them. It's SpannerCG's default and only tool; B4 tests whether that beats our fine-grained operations.
  - **A2:** if the B arms don't beat A2 on navigation and impact tasks, structural queries add little over clojure-lsp, and codegraph's value has to come from effects, types and history (T6, T8, T11).
  - In A2, clojure-lsp runs in the per-run fresh clone. Its `.lsp/.cache` and any `rename` edits stay there.
- **Checks can't use an arm's own tool.** T3 and T10 checked against clojure-lsp references, which A2 can call directly. Their checks now use clj-kondo var-usages run directly, for every arm, with differences reviewed by hand as in S1.

- **Keeping the B arms comparable:** the guidance text (when to reach for the tools) is the same in substance across B1, B2 and B3, adapted to each door. The fixed context cost of each door (tool definitions, skill description, schema document) is measured once, separately, so per-turn overhead can be told apart from per-task savings.
- **Two phases** (O9):
  1. ~~**Phase 1, choose the door:** a subset of 5 tasks covering each kind (T3 callers, T4 impact, T8 effects, T11 reachability, T12 edit) × arms A, B1, B2, B3 × 3 runs = 60 sessions.~~
  2. ~~**Phase 2, full A/B:** all 13 tasks × arm A and the best B arm from phase 1 × 3 runs = 78 sessions.~~
  3. **Phase 1, choose the door** (updated 2026-12-19): the same 5 tasks (T3 callers, T4 impact, T8 effects, T11 reachability, T12 edit) × arms A, A2, B1, B2, B3, B4 × 3 runs = 90 sessions.
  4. **Phase 2, full A/B:** all 13 tasks × arms A, A2 and the best B arm from phase 1 × 3 runs = 117 sessions. A2 stays in, because it's the competitor that matters. "Best" = most token savings without lower success; a tie goes to the door with higher unprompted tool use (S6).
- If phase 1 shows B3 close to B1/B2, that's a finding in itself: the schema plus rules would be enough, and the named operations could stay small.
- **Repos pinned** to these commits, each run in a fresh clone or worktree so edit tasks can't leak between runs:

| Repo          | Commit    | Note                                              |
| ------------- | --------- | ------------------------------------------------- |
| stroopwafel   | `4d432fb` |                                                   |
| signet        | `ec08f9f` |                                                   |
| bb-mcp-server | `638abc0` | working tree has 2 untracked dirs; use the commit |

- **Runs:** 3 per task per arm (S5); ~~138~~ 207 sessions over both phases.
- **Measured per run:** total tokens (in + out), tool calls, wall time, success (the check below), and for the B arms whether the agent used the tools when they applied (S6).
- **Ground truth must not come from codegraph itself, or from any arm's own tool.** Each check names an independent source: ~~clojure-lsp references,~~ clj-kondo analysis run directly, the repo's test suite, `git grep`, or Frank's labels.
- **Success** is binary per run. For list-type answers: recall ≥ 95% and no more than one wrong item, unless the task says otherwise.

## Task list

| #   | Repo          | Kind              | Task (short)                                                    |
| --- | ------------- | ----------------- | --------------------------------------------------------------- |
| T1  | stroopwafel   | navigation        | Trace how a policy is evaluated                                 |
| T2  | stroopwafel   | edit + impact     | Rename `stroopwafel.datalog/unify` everywhere                   |
| T3  | signet        | callers           | Who calls `signet.key/kid` (outside tests)?                     |
| T4  | signet        | impact            | Change the signature of `signet.sign/verify-edn`                |
| T5  | signet        | protocols         | List implementations of the `signet.vault` protocols            |
| T6  | signet        | effects           | Does `signet.sign/verify-edn` do I/O or touch global state?     |
| T7  | signet        | ns structure      | Namespace dependencies of `signet.vault*`; any layering issue?  |
| T8  | bb-mcp-server | effects           | Which `port-registry` functions are safe to call in a REPL?     |
| T9  | bb-mcp-server | find + callers    | Where are env vars and system properties read, and by whom?     |
| T10 | bb-mcp-server | impact            | What's affected if `create-error-response` changes shape?       |
| T11 | bb-mcp-server | reachability      | Which entry points can reach `System/exit`?                     |
| T12 | bb-mcp-server | edit              | Add a `:max-elapsed-ms` option to `retry-with-backoff`          |
| T13 | bb-mcp-server | dead code         | Unused public vars in the `util`/`utils` namespaces             |

### T1. Trace policy evaluation (stroopwafel, navigation)

- **Prompt:** "In stroopwafel, explain how a policy is evaluated: starting from `stroopwafel.datalog/eval-policy`, list the functions it calls down to where facts are matched, with one line on what each does."
- **Check:** the answer names the actual call path (from the clj-kondo call graph at the pinned commit: `eval-policy` → `match-evidence`, `query-matches` → …) with no invented functions. Frank confirms the one-line descriptions.
- **Why:** pure navigation in a small repo; tests whether the tools help even where grep is cheap.

### T2. Rename `unify` (stroopwafel, edit + impact)

- **Prompt:** "Rename `stroopwafel.datalog/unify` to `unify-terms` everywhere, including tests. Don't rename `unify*`."
- **Check:** the test suite passes; `git grep -w unify` finds nothing outside unrelated text; `unify*` untouched; `clj-kondo --lint src test` reports no new findings.
- **Why:** a realistic edit where a wrong or missed reference breaks tests; the `unify` / `unify*` pair punishes naive text replacement.

### T3. Callers of `signet.key/kid` (signet, callers)

- **Prompt:** "List every function outside the test directory that calls `signet.key/kid`, grouped by namespace."
- **Check:** ~~compared with clojure-lsp references at the pinned commit~~ compared with clj-kondo var-usages run directly at the pinned commit (A2 can call clojure-lsp), filtered to `src/` and mapped to the enclosing function.
- **Why:** the core "who calls X" question; `kid` has about 120 references in total, so grep output is noisy.

### T4. Signature change impact (signet, impact)

- **Prompt:** "`signet.sign/verify-edn` will get a new required options-map argument. List every call site that must change (file:line), including tests, and say which public functions' behavior or signature this ripples into."
- **Check:** call sites equal clj-kondo var-usages of `signet.sign/verify-edn` with an arity (about 40); the ripple list is checked by Frank.
- **Why:** design §1's "what breaks if X changes its signature" example.

### T5. Protocol implementations (signet, protocols)

- **Prompt:** ~~"List every implementation of the protocols defined in `signet.key`: for each protocol method, which types or records implement it and where."~~ "List every implementation of the protocols defined in `signet.vault`: for each protocol, which types, records or `reify` forms implement it, and where (file:line)." (2026-12-20: `signet.key` defines no protocols, only records; signet's protocols `Provider` and `Lending` are in `signet.vault`. Changed before any T5 run.)
- **Check:** equals clj-kondo `:protocol-impls` for the `signet.vault` protocols (run directly, not through codegraph): `Provider` in `vault.cljc` (`lending-provider`'s `reify`) and two test doubles, `Lending` in `vault.cljc`.
- **Why:** dispatch is hard to grep (`extend-protocol`, `extend-type`, `defrecord` bodies).

### T6. Is `verify-edn` side-effect free? (signet, effects)

- **Prompt:** "Does `signet.sign/verify-edn` perform any I/O, read or write global state, or use randomness, directly or through what it calls? Answer yes or no for each, with the call chain that justifies each yes."
- **Check:** against Frank's label for `verify-edn` (part of the S4 labeling set).
- **Why:** tests G2 from the agent's side: are effect answers with why-chains useful and right?

### T7. Namespace layering (signet, ns structure)

- **Prompt:** "Describe the namespace dependencies among `signet.vault`, `signet.vault.file`, `signet.vault.sodium` and the `signet.impl*` namespaces. Is there a cycle, or an impl namespace that depends on a higher-level one?"
- **Check:** the dependency edges equal clj-kondo `:namespace-usages` among those namespaces; the cycle/layering verdict follows from them.
- **Why:** structural question that otherwise needs reading every `ns` form.

### T8. REPL-safe functions (bb-mcp-server, effects)

- **Prompt:** "Which public functions in `bb-mcp-server.port-registry` are safe to call in a REPL without touching files, processes, the network or shared state? For each unsafe one, say why."
- **Check:** against Frank's labels for that namespace's public functions (16 functions).
- **Why:** design §7.1's main use case; mixes direct effects with transitive ones (`check-nickname-available!` → `process-alive?`).

### T9. Environment and properties (bb-mcp-server, find + callers)

- **Prompt:** "Find every place that reads an environment variable or a Java system property, and list the functions (and entry points) that depend on each."
- **Check:** the read sites equal clj-kondo `:java-class-usages` of `System/getenv` and `System/getProperty` (11 sites) plus any `babashka`/library equivalents found by `git grep`; the caller lists are checked against clojure-lsp references.
- **Why:** HANDOFF's "find where config is loaded and every function that reads it" example.

### T10. Impact of a response-shape change (bb-mcp-server, impact)

- **Prompt:** "If the map returned by `bb-mcp-server.protocol.message/create-error-response` changes shape, which handlers, transports and tests are affected?"
- **Check:** transitive callers of `create-error-response` from ~~clojure-lsp references~~ clj-kondo var-usages run directly, plus tests that reach them; recall ≥ 90% (transitive lists are long).
- **Why:** transitive impact across namespaces, including tests.

### T11. Reachability of `System/exit` (bb-mcp-server, reachability)

- **Prompt:** "Which `-main` functions and scripts can end up calling `System/exit`, and through which functions? Ignore direct calls in the scripts' own top level."
- **Check:** for each entry point, a yes/no that matches the clj-kondo call graph (computed directly); spot-checked chains.
- **Why:** reachability is many hops of "who calls X" and should show the biggest token gap.

### T12. Add an option to the retry helper (bb-mcp-server, edit)

- **Prompt:** "Add a `:max-elapsed-ms` option to `bb-mcp-server.utils.retry/retry-with-backoff` that stops retrying once that much time has passed. Keep existing callers working, add a test."
- **Check:** the repo's unit tests pass, including a new test for the option; all existing callers unchanged or still compiling; `clj-kondo` clean.
- **Why:** a typical small feature where the agent must find the callers (about 40 references) to avoid breaking them.

### T13. Unused public vars (bb-mcp-server, dead code)

- **Prompt:** "List public vars in `bb-mcp-server.util.*` and `bb-mcp-server.utils.*` that nothing uses (ignore tests as users only if the var exists just for tests)."
- **Check:** against clj-kondo var-usages run directly (no usages from `src`, `scripts` or `test`), with Frank deciding the "exists just for tests" cases.
- **Why:** design §8's `unused` tool; dead-code questions are expensive with grep.

## Open questions

- None open. Resolved 2026-12-19; see Decisions.

## Decisions

- 2026-12-19: add arms B4 (explore only) and A2 (baseline + clojure-lsp CLI); phase 1 is now 6 arms, phase 2 keeps A2; T3 and T10 checks move to direct clj-kondo var-usages. Why: tests SpannerCG's one-tool bet and the cheapest existing alternative (prior-art.md); an arm can't be checked against its own tool.
- 2026-12-19: keep the current task mix (3 effects, 4 impact/callers, 2 edits, 4 structure/navigation). Why: covers every kind of question the tools target; revisit after phase 1 if edits dominate real usage.
- 2026-12-19: T6 and T8 labels are part of the S4 labeling set (about 100 vars). Why: one labeling pass, and the labels serve both S4 and the A/B.
- 2026-12-19: bb-mcp-server pinned to commit `638abc0`; its 2 untracked directories are ignored. Why: they're local clj-kondo imports from Nov 29, not source.
- 2026-12-19: no extra, untuned repo in the task set for now. Why: keeps the set at 13 tasks; the over-fitting risk is noted for a follow-up once the seed table stabilizes.
- 2026-12-19: list-answer threshold stays at recall ≥ 95% with at most one wrong item (T10: recall ≥ 90%). Why: strict enough to catch missed callers, which is the failure that matters for impact questions.
