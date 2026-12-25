# HANDOFF: clj-codegraph, stage 0 (spikes) and stage 1 (read-only code graph + effects)

**For:** Claude Code on Frank's laptop
**Repo:** `franks42/clj-codegraph`. Code goes under `src/clj_codegraph/`. The predecessor `franks42/code-expert` (v1) is a read-only reference: reuse ideas from it freely, but don't modify it.
**Design:** read `docs/design/architecture.md` first. This file covers *how to proceed*; the design doc covers *what and why*.
**Status:** the design is still being iterated. Do the spikes (stage 0), report back, and **stop before stage 1 milestones M3+** unless Frank says go.

**Next up:** The walk through the handshake of `hybrid-flightdeck-noise` is committed; its texts still need Frank's review (2026-12-24; `docs/design/walkthroughs.md`, "Walks through an exchange between two parties"). Every key in it now has one name (`pub-key-bob`, `cek-1`). A second walk, `dh`, explains Diffie-Hellman and is linked from it. A third, `box`, shows the inside of a box: X-Wing. The project page lists them under "Start here", in reading order, below Frank's introduction "Why hybrid?" (`hybrid-flightdeck-noise.intro.md`). A test run once broke the daemon's database connection; that's fixed (`notes.md`, "A test run can break the daemon's database connection"). Mallory's walk (`mallory`, 8 steps) is ready too, linked from the end of the handshake. Frank has ideas about the explanations and their UI (2026-12-23). In `docs/design/klara-lessons.md`, P1-c waits for his go. The recording tool and the verifying walk are done. Introduced and inherited effects, and the list of where effects come in, are done and committed, and the daemon has them (`notes.md`, "Where effects come in"). The label "depends on settings" and the `swap!` check are done and committed (2026-12-24); the daemon has them. Results: `notes.md`, "Settings apart from state".

**Where things stand (2026-12-22, before a reboot):**
- **P0 is done, tested, measured, and committed and pushed as `7e3dd81`.** All tests pass and clj-kondo is clean. Results and surprises: `notes.md`, "P0 wired in". New files: `src/clj_codegraph/coretable.clj`, `src/clj_codegraph/fresh.clj`, `test-resources/fixture-repo/src/probe/`, `tools/effects/measure.clj`; changes in `effects.clj`, `normalize.clj`, `params.clj`, `store.clj`, `delays.clj`, `analyze.clj` (analyzer version 6), `effects-seed.edn`, `effects_test.clj` and the docs.
- **P0 follow-ups and map keys are done, tested and committed on `m1-indexer`** (2026-12-22). `format` with a safe literal is pure, ClojureScript-only core names have a short list, and `cg keys NAME` shows the map keys a function reads and adds. Results: `notes.md`, "Map keys per function". New files: `src/clj_codegraph/mapkeys.clj`, `resources/effects/cljs.core.edn`, `test/clj_codegraph/mapkeys_test.clj`, and fixtures `probe/keys.cljc`, `fx/shapes.clj`, `fx/more.clj`.
- **P1-a is done, tested and committed** (2026-12-22): declarations are pinned to their callees' effects. Results and limits: `notes.md`, "P1-a".
- **P1-b is done, tested and committed** (2026-12-23): `:deterministic` redefined, `swap!` and its kin read state when their value is used, what `:pure` promises (design §7.1). Results: `notes.md`, "P1-b". New: `src/clj_codegraph/results.clj`. Analyzer version 8; the pinned commits are re-indexed.
- **Walks through the code: the prototype is committed, and Frank wants it as the foundation** (2026-12-23). Since 2026-12-23 also: `bin/cg-record` (a recorded run becomes a draft walk; `src/clj_codegraph/record.clj`, `client.clj`, `resources/record/cg_recorder.clj`), a verifying walk, and the label dictionary (`resources/labels.edn`, `src/clj_codegraph/labels.clj`). Results: `notes.md`, "Recording runs". Design and questions: `docs/design/walkthroughs.md`. Code: `browse/model.clj` (`walk-page`), `browse/web.clj` (`walk-html`), `browse.js`, `style.css`; the walk itself: `docs/design/walk-trial/signet.signing.edn`.
- **Other open items for Frank** (`notes.md` Open questions): his verdict on the `signet.vault` explanations trial, and how the review panel works.
- **Two untracked files aren't ours:** `docs/design/s4-panel/responses/qwen/run2-answers.jsonl` and `run3-answers.jsonl`. Leave them alone.
- **Resume:** the daemon is a launchd agent (`com.clj-codegraph.daemon`, starts at login); wait for `bin/cg ping`, or `bin/cg-daemon restart`. The three pinned commits are indexed under analyzer 9 (signet `ec08f9f`, bb-mcp-server `638abc0`, stroopwafel `4d432fb`). The browsing page doesn't restart by itself: `cd ../signet && ../clj-codegraph/bin/cg-browse --no-open` (http://127.0.0.1:7979). Measurement snapshots from before and after P0 are in `~/.clj-codegraph/measure/p0/`; compare with `bb tools/effects/measure.clj report NEW.edn ~/.clj-codegraph/measure/p0/before.edn`.
- **Tests:** `clojure -M:jvm:test`; lint with `clj-kondo --lint src test tools/effects`.

---

## Ground rules

- Babashka for everything except the daemon: CLI, MCP shim, file watchers and other workers run with `bb`. **The daemon is JVM Clojure with Datalevin (and clj-kondo) as in-process libraries**, decided 2026-12-19 after S0.1 (see `docs/design/notes.md`, Decisions). No other JVM processes without asking.
- Servers bind to **127.0.0.1** by default (never 0.0.0.0). The MCP adapter uses stdio.
- Files and git are the source of truth. Nothing in stage 1 writes to source files.
- CLI output is EDN, following the style of `bb-nrepl-cli` / `bb-a2a-cli` (Frank's repos). Look at one of them for the daemon + thin-client pattern before writing your own.
- Run `clj-kondo --lint src` after every change. v1 had a `name`-shadowing bug that this would have caught.
- Test repos for every measurement: `bb-mcp-server`, `signet`, `stroopwafel` (all under `~/Development/` — confirm paths with Frank if they aren't there).
- Keep a running `docs/design/notes.md` with findings, numbers and surprises. It feeds the next design iteration.

---

## Stage 0: spikes (each ≤ ½ day; report results, don't polish)

**S0.1 Datalevin setup and concurrency.** _Done 2026-12-19; result: JVM daemon (option 3). Details in `notes.md`._ v1 pinned pod 0.9.27 (the 2025 server used 0.9.22). Current Datalevin version is unclear (PyPI shows 0.10.18; a Nov 2026 digest mentioned 1.2.2): check, and note which version the pod supports. Pod releases have lagged. Find out:
- the newest version that loads as a bb pod (registry `'huahaiy/datalevin "<ver>"`, or a local `dtlv` binary with `(pods/load-pod "dtlv")`), and whether full-text search works through it
- whether `dtlv serv` can bind to **127.0.0.1 only** (if it can't, report it; don't expose it on 0.0.0.0)
- whether the pod can `get-conn` a `dtlv://user:pass@localhost/db` URI against a local server, and whether RBAC view-only users can query but not transact
- two or three concurrent reader processes plus one writer against the server: correctness and latency. And with the embedded pod in one daemon: does the pod serialize requests?
- transact/query timings at about 50k and about 500k datoms (several snapshots' worth)
- whether `with-transaction` works through the pod against a server (needed for the optimistic-concurrency check in design §6.2)

Priority: decide pod (option 1) vs JVM in-process (option 3), design §6.2:
- Build the same tiny daemon twice (bb + pod, and JVM Clojure + Datalevin library), both serving over a Unix socket to a bb CLI client.
- Load the same data (v1's indexed `bb-mcp-server` or a synthetic graph of about 20k vars and 100k usages).
- Measure p50/p95 latency for: `callers` depth 1 and depth 3, `def` with source, a `pull` of 50 vars, bulk-loading all edges for propagation, and a 10k-datom transaction. Also measure with 3 parallel clients.
- List every Datalevin function the design needs (full-text search, `with-transaction`, `pull`, recursive rules, aggregates, `datoms`/index ranges, transaction functions) and mark which ones the pod lacks or restricts.

`dtlv serv` is only the fallback. Don't build anything on bb FFI for Datalevin (the Datalog engine isn't native; see the design doc).

**S0.2 clj-kondo analysis inventory.** Run analysis with everything enabled on the three test repos, using both the pod and the binary with `--config '{:analysis {...all...} :output {:format :edn}}'`. Record:
- which keys are present (`:var-definitions`, `:var-usages`, `:namespace-definitions`, `:namespace-usages`, `:locals`, `:local-usages`, `:protocol-impls`, `:java-class-usages`, `:instance-invocations`, `:keywords`, …) and their fields, especially `:from-var`, `:arity`, `:defmethod`, `:lang`, and how non-call references look compared with calls
- how usages inside unknown macros, `comment` forms and `.cljc` reader conditionals show up
- timing for a full repo versus a single file, and whether the cache helps
- **does anything identify call position for locals?** (needed for `:unknown/param`)

Save one trimmed sample of the EDN output per key in `docs/design/samples/`.

**S0.3 Effect propagation prototype.** A throwaway script: take S0.2's var-usages for `bb-mcp-server`, apply the seed table from design §7.2, run SCC + fixpoint, and print each var's effect set with one why-chain. Then hand-check 20 vars and list every mistake by cause (missed interop, macro blindness, over-approximation, …). This is the most important spike, because it tests whether G2 is feasible.

**S0.4 Baseline task set.** Draft 10–15 realistic agent tasks across the test repos for the S5 A/B, for example: "what breaks if `signet.x/foo` changes its signature", "find where config is loaded and every function that reads it", "which functions in ns Y are safe to call in a REPL". Write each with a success check. **Frank reviews this list before any A/B runs.**

**Report back:** a short summary in `notes.md` plus answers to O2, O3 and S2-feasibility. Then commit and push, and stop.

---

## Stage 1: milestones (only after Frank approves the spike results)

| M | Deliverable | Acceptance |
|---|---|---|
| M1 | Indexer: clj-kondo + edamame → normalized facts → store (Datalevin; content-addressed file versions keyed by git blob SHA + snapshots, per design §6.1) | full index of the 3 repos without errors; spot-check 10 vars |
| M2 | Query core + CLI: `def`, `source`, `callers`, `callees`, `ns`, `ns-deps`, `find`, `q` | S1 accuracy check against clojure-lsp references on 50 random vars |
| M3 | Effects: local effects, propagation, witnesses, `effects.edn` overrides, `effects` + `impact` commands | S4 labeled set (Frank labels about 100 vars; build a small labeling helper that prints var + source + inferred effects) _Done 2026-12-20: S4 met on 104 functions labeled by a model panel plus Frank's decisions: 0 false pure, unknown-only 11.5% (notes.md)._ |
| M4 | JVM daemon (supervised, capped heap, query timeouts) + bb file watchers submitting jobs (worktree snapshot) + `index-commit <sha>` for commit snapshots + `diff <snap-a> <snap-b>` query + ~~per-file re-index (retract by file, re-assert, recompute effects)~~ new file versions + CAS snapshot update (design v0.6) + log database (§6.4) | S2 ≤ 1 s; survives branch switches (many files changing at once). _Done 2026-12-20: S2 median 564 ms; branch switches correct, current in 0.5–1.5 s (notes.md)._ |
| M4b | Dependency library snapshots: resolve classpath, link already-indexed libs, queue and de-duplicate missing ones, `:pending` status (design §6.1) | a second project sharing deps indexes in a fraction of the first one's time _Moved after M5 and M6 (Frank, 2026-12-20). Scope note: also library snapshots of `clojure.core` (and `cljs.core`, bb built-ins) per version, for navigation, signatures and docstrings; for effects the seed stays authoritative at the Java boundary._ |
| M5 | MCP adapter (stdio) + CLAUDE.md snippet telling agents when to use the tools; also (added 2026-12-19) `explore`, `at`, and fact cards (O14) in `def`/`explore`/`ns` | the tools work from Claude Code; output size limits respected _Done 2026-12-20: 15 MCP tools incl. `explore` and `at`, fact cards in `def`, purity in `ns`; snippet and skill in `agent/`; acceptance run from headless Claude Code (notes.md)._ |
| M6 | A/B evaluation (S5, S6) on the approved task set | a results table in `notes.md`; go/kill recommendation against design §9 _Measured 2026-12-20: S5 not met (best arm 9% fewer tokens), recommendation in notes.md; Frank decides. Harder tasks 2026-12-21: 24/24 in every arm, 2–4% fewer tokens, so still no go on those numbers. Decided 2026-12-21 (Frank): keep going, for human readers (browsing, walkthroughs); see notes.md._ |
| M7 | Packaging (added 2026-12-20; after M6, only on a go): bb clients `cg`, `cg-watch`, `cg-daemon` and the MCP server `cg-mcp` as namespaces with `-main`, installed with bbin from a git tag (`:bbin/bin` in `bb.edn`), uberscripts as fallback; the daemon as a release uberjar that `cg-daemon install` fetches by version and checks; a Claude Code plugin bundling the MCP server registration and the skill (optionally an MCP registry entry); `ping` returns version and protocol for a client/daemon handshake | a fresh machine with bb and Java installs clients, daemon and MCP server from a release, and an agent uses the tools; no checkout path in any config |

Notes:
- Effect seed table goes in `resources/effects-seed.edn`, keyed by FQN symbol. Each entry is an effect keyword set. Include the allow-list for pure interop (`Math/*`, common `String` methods).
- ~~Var identity is the FQN symbol. For `.cljc`, include `:lang` until O5 is decided.~~ Var identity is a var version: file version (blob SHA) + FQN + `:lang` (design §6, §6.5). The FQN is an indexed lookup attribute, not unique; every query is scoped to a snapshot. Annotations are pinned to the var's source hash and go stale when it changes.
- Every command takes `--limit` / `--offset` and returns `{:total n :items [...]}`.
- Logging per design §6.4 from M1 on: structured EDN events with correlation ids, verbose (debug) by default during testing, provenance facts in the graph db, high-volume events in a separate log db, plus a fallback file.
- All writes follow design §6.3 (immutable objects put-if-absent, CAS on refs, one committer thread, jobs de-duplicated by output key). Concurrent agent writes of graph-only data are a requirement, so build the write path for it from M1 on, even before agents use it.
- No UI work. The v1 Mermaid viewer stays in `code-expert`, untouched. _Exception (Frank, 2026-12-21): the read-only local browsing page._

---

## Things to flag to Frank instead of deciding alone

- Any JVM use beyond the daemon, or a client-side dependency that won't run in bb.
- A clj-kondo limitation that forces a second resolver.
- Datalevin pod problems that would push the store choice one way or the other.
- Any spike result that makes a success criterion in design §9 look wrong. Propose a corrected target with the data.
