# clj-codegraph: a queryable code graph for Clojure, with effect (purity) propagation

**Status:** Draft for review, v0.6 (2026-12-19). v0.6: a FQN is a name, not an identity: var versions keyed by file version, snapshot-scoped queries, per-snapshot transitive effects, rename detection, annotations pinned to the var's source hash (§6, §6.5); logging requirements (§6.4). Successor to `franks42/code-expert` (v1); moved to its own repo `franks42/clj-codegraph`. v0.5: the daemon is JVM Clojure with Datalevin in-process (decided after spike S0.1); target is a reliable 24×7 service with many concurrent clients and background ingestion workers. v0.4: uncommitted work as live worktree snapshots and tree-SHA checkpoints; database-access options compared (pod, bb FFI, JVM daemon). v0.3: dependencies as immutable library snapshots indexed on demand; one bb daemon owns the database (the 2025 architecture). v0.2: Datalevin only (DataScript isn't available in stock bb), multi-version snapshots, concurrency model.
**Author:** Frank Siebenlist, drafted with Claude
**Audience:** the author, Claude Code (the implementer), and other LLMs asked for a second opinion. This document is meant to stand on its own. Reviewers: see §12 for what kind of feedback is wanted.

---

## 1. Problem

AI coding agents spend a large share of their turns and tokens just finding code: grepping, opening whole files, and guessing which `foo` a call refers to. For mainstream languages there are now code-graph tools that give agents structured answers instead, such as "who calls X" or "what does X depend on". Google's open-source SpannerCG (Dec 2026, MIT, derived from CodeGraph) is a recent example. Its vendor A/B claims up to 50% fewer tokens and 65% fewer tool calls.

None of these tools support Clojure. Generic parsers like tree-sitter see Clojure as nested lists. `defn`, `ns` aliases, `defmethod`, protocols and macros that create vars all look like plain lists to them, so the semantic layer, which is the valuable part, is missing.

Clojure has an unusually good foundation for building this ourselves:

- **clj-kondo's analysis output.** It emits resolved var definitions and usages (including from-namespace, to-namespace, from-var and arity), namespace usages with aliases, locals, keywords and protocol implementations, all as EDN with row/column spans.
- **Code is data.** Forms can be parsed with locations (edamame, rewrite-clj) and stored as values.
- **Babashka + Datalog.** A fast-starting runtime plus Datalevin (an LMDB-backed Datalog database, usable from bb as a pod or as a local server) makes a small, local, scriptable service cheap to build.

## 2. Goals

1. **G1. Structured code retrieval for agents.** Answer definition, source, caller, callee, namespace-dependency and impact questions about a Clojure codebase quickly, accurately and with few tokens, through a CLI and MCP.
2. **G2. Effect (purity) analysis that propagates.** Classify each var by the side effects it can cause, directly or transitively through what it calls. Explain each classification with a "why" chain, and separate *known impure* from *unknown*.
3. **G3. Always fresh.** The index follows file edits within about a second, so agents can trust it while they edit.
4. **G4. Measurable benefit.** Every stage has success and kill criteria tested against a baseline: Claude Code with native file tools plus a REPL.
5. **G5. Persistent and multi-version.** The graph is stored durably and keeps several versions of a repo side by side (commits, tags, the dirty working tree), so agents can ask "what changed between v1.2 and HEAD" or query an older release without re-indexing.
6. **G6. A foundation for later stages.** The schema and graph should support form-level editing gated by evaluation, and possibly a database-native workflow (§10), without committing to either now.

## 3. Non-goals (for stage 1)

- No editing of code through the tool. Files and git stay the single source of truth for code. Agents can write graph-only data (effect overrides, notes, labels, checkpoints, index jobs) concurrently through the daemon (§6.3).
- No UI work beyond what's needed for debugging. The earlier Mermaid viewer stays in `code-expert` (v1). _Exception (Frank, 2026-12-21): a read-only local browsing page for people; see `notes.md`._
- No runtime tracing, REPL-state capture or "staleness of the live image" tracking. That was clj-surveyor's scope; see §4.
- No macroexpansion engine. Macros are handled through clj-kondo configuration (`:lint-as`, hooks) and declared effect annotations.
- No cloud deployment. In stage 1 the daemon serves local clients only: it binds to a Unix domain socket or 127.0.0.1, and the MCP adapter uses stdio. The daemon is built as a long-running multi-client service so that network access (opt-in, authenticated) can be added later without a redesign (§6.2).

## 4. Lessons from earlier attempts (same author, 2025)

| Attempt | What it did | What went wrong / lesson |
|---|---|---|
| `scittle-nrepl-bb-dl-db` (Aug 2025) | bb nREPL + Datalevin pod + WebSocket↔nREPL bridge to a Scittle browser | Most of the effort went into transport plumbing, not the core idea. **Lesson: no transport or UI work before the core answers questions.** |
| `clj-surveyor` (Oct 2025) | Runtime-first entity graph: JVM nREPL middleware, clj-kondo, DataScript, temporal/confidence/intent entities | The design grew to over 1,700 lines with a 12-month roadmap. Three LLM reviews each *added* scope. Phase 0 stalled while verifying the clj-kondo API. **Lesson: keep scope narrow; ask reviewers to cut, not add.** |
| `code-expert` v1 (Nov 2025, `franks42/code-expert`) | bb + Datalevin pod 0.9.27 + edamame; per-form purity heuristic; Mermaid call graph; web viewer | It worked end to end, but call edges were unresolved raw symbols (locals and `clojure.core` fns mixed in, aliases resolved by guesswork at display time). Purity was checked per form and never propagated. The MCP server task pointed at a namespace that doesn't exist. **Lesson: take resolution from clj-kondo instead of re-deriving it; propagate effects over the resolved graph; ship the agent interface first.** |

## 5. Approach overview

```
 files (src/, test/, deps)          git = source of truth
        │  watch / hash
        ▼
 ┌───────────────────────┐   per-file   ┌──────────────────────────┐
 │ clj-kondo analysis    │──────────────│ edamame (locations, form │
 │ (resolution, usages)  │              │ text, call-position walk)│
 └──────────┬────────────┘              └────────────┬─────────────┘
            └──────────────┬─────────────────────────┘
                           ▼
                ┌─────────────────────┐
                │ normalizer → facts  │  file-scoped replace
                └─────────┬───────────┘
                          ▼
                ┌─────────────────────┐     ┌───────────────────────┐
                │ Datalog store       │◀────│ effect propagation    │
                │ Datalevin (dtlv)    │     │ (SCC fixpoint, in     │
                │ one writer          │────▶│  Clojure; derived)    │
                └─────────┬───────────┘     └───────────────────────┘
                          ▼
   JVM daemon (Unix socket / 127.0.0.1) ── bb CLI (EDN out) ── MCP adapter (stdio)
        ▲
        └── bb workers: file watchers, release monitor (submit jobs; never open the db)
```

A **long-running JVM daemon** holds the database, with Datalevin and clj-kondo as in-process libraries (decided after spike S0.1, §6.2). It runs 24×7 and is the only process that opens the database. **bb workers** (file watchers, a monitor that picks up new releases of GitHub repos and dependencies) submit indexing jobs to it. A **thin bb-script CLI** returns EDN, and an **MCP adapter** exposes the same operations to agents. This copies a pattern the author already uses in `bb-nrepl-cli` and `bb-a2a-cli`.

## 6. Data model (sketch, to be refined)

~~Entities are keyed by stable identities so files can be re-indexed one at a time.~~

**A FQN is a name, not an identity.** Like a file path in git, a FQN only means something within one version of the code. A refactoring can change everything about the var behind it: signature, body, dependencies, dependents, effects. So code facts attach to a **var version** (a FQN within one file version), never to a bare FQN, and every query is asked within a snapshot (§6.1). The FQN stays an indexed attribute: it's what agents type, and what usages point at.

**Namespace** (one per file version and `:lang`)
- `:ns/key` (unique: file version + ns name + `:lang`), `:ns/name` (symbol, indexed, not unique), `:ns/fv` (ref to the file version), `:ns/lang` (`:clj` / `:cljs` / `:cljc`), `:ns/doc`

**Var** (one var version per definition per file version; a `.cljc` file may produce one per `:lang`)
- `:var/key` (unique: file version blob SHA + FQN + `:lang`; a tuple or an encoded string, whichever Datalevin handles better, decided in M1)
- `:var/fqn` (symbol, indexed, ~~unique~~ not unique: the same FQN exists in many file versions), `:var/ns`, `:var/name`, `:var/fv` (ref to the file version), `:var/span` (`[row col end-row end-col]`)
- **Files without an `ns` form** (bb scripts) get a pseudo-namespace derived from their path, e.g. `script.<file-stem>` (with more path segments if stems collide), instead of the shared `user` namespace. Otherwise two scripts that both define `db` collide as `user/db` (S0.3 found 5 such collisions in `bb-mcp-server`).
- `:var/defined-by` (`clojure.core/defn`, `defmacro`, `defmulti`, `defprotocol`, …), `:var/private?`, `:var/macro?`
- `:var/arities` (fixed arities plus varargs minimum), `:var/doc`, `:var/source` (verbatim text, comments kept)
- `:var/hash`: hash of the normalized source (whitespace and comments stripped). Identical across file versions when the var itself didn't change, even if the rest of the file did. Used to link var versions across snapshots (§6.5) and to pin annotations (§6.3).

**Usage** (one per reference site, inside one file version)
- `:usage/from-var` (ref to the var version, may be absent for top-level forms), `:usage/from-ns`, `:usage/to` (target **FQN**, a symbol: resolved to a var version only within a snapshot)
- `:usage/kind`: `:call` | `:ref` (passed as a value) | `:defmethod` | `:protocol-impl`
- `:usage/arity`, `:usage/fv` (ref to the file version), `:usage/span`

**Top-level form** (non-def forms at file root: `(comment …)`, `(do …)`, side-effecting calls)
- `:form/ns`, `:form/index` (order in the file), `:form/span`, `:form/source`, `:form/kind`

**Effects** (see §7)
- `:var/effects-local` (set of effect keywords) on the var version: it depends only on the file's content.
- **Transitive effects can't live on the var version**, because one var version is shared by every snapshot containing that file version, and its callees differ between snapshots. They're separate entities: `:eff/scope` (a snapshot, or a dependency-closure hash for library vars, §6.1), `:eff/var` (ref to the var version), `:eff/effects`, `:eff/why` (for each effect, a witness: a primitive symbol or a callee FQN), `:eff/source` (`:inferred` | `:declared`).

**File version** (see §6.1)
- `:fv/blob` (unique: git blob SHA), `:fv/indexed-at`; the path lives in snapshot entries (path → file version), because the same content can sit at several paths.
- ~~Re-indexing a file retracts every fact that came from it and asserts the new ones.~~ File versions are immutable: a changed file is a new blob and a new file version, and the worktree snapshot's entry for that path moves to it (a CAS ref update, §6.3). The old file version stays until no snapshot references it, then GC removes it.

### 6.1 Versions: snapshots over content-addressed file versions

Git already gives every file content a hash (the blob SHA), and that's the dedupe key:

- **File version** (`:fv/blob`, unique: the git blob SHA, or `git hash-object` output for dirty files). This holds everything derived from that file's content alone: namespace, vars, usages, top-level forms, local effects. Indexing a new commit only analyzes blobs not seen before (`git ls-tree -r <commit>` → path → blob). Most commits touch a few files, so most analysis is reused.
- **Snapshot** (`:snap/repo`, `:snap/id` = commit SHA or `worktree:<path>`, `:snap/kind` `:commit` | `:worktree`, `:snap/parent`, `:snap/indexed-at`). It has entries `{path → file version}`.
- **Snapshot-level derived facts** depend on the whole graph, mainly the propagated effects and the resolved cross-file call edges. They're stored per snapshot, or computed on demand and cached for HEAD plus pinned snapshots.
- **Commit snapshots are immutable once written.** Only `:worktree` snapshots change, and each has exactly one owner (the indexer watching that worktree).

**Code under active development needs no commit or push.** Git can address uncommitted content:
- Every saved file gets its blob SHA from `git hash-object`, so file versions stay immutable even while being edited. A new save produces a new file version; the old one is kept until GC.
- **Live worktree snapshot:** one mutable pointer per worktree (path → file version), updated by the watcher on each save. Only the changed paths' entries change. Its snapshot-level derived facts (propagated effects) are recomputed on change, which takes milliseconds, and overwritten. This is safe because the worktree's indexer is its only writer.
- **Checkpoints:** an immutable snapshot of the current working state, keyed by a tree SHA computed without committing (`git add -A` into a temporary index via `GIT_INDEX_FILE`, then `git write-tree`; this includes untracked, non-ignored files). It's created on demand: at the start of an agent task, before and after an edit, when tests go green. This gives "what changed since the checkpoint" queries without touching git history. Checkpoints are pruned aggressively (keep the last N per worktree, or by age).
- **Commits** are immutable by commit SHA whether pushed or not. Pushing only matters for sharing across machines.
- **Local dependencies under development** (`:local/root`, e.g. signet → nacljc) are *not* library snapshots. They resolve to that repo's live worktree snapshot (or a checkpoint of it), so a project sees its sibling's current state. Immutable library snapshots are only for Maven-coordinate and git-SHA dependencies.
- **Retention:** keep tagged releases, `main`'s last N commits and live worktrees. Garbage-collect file versions that no snapshot references anymore.
- **Caveat:** clj-kondo resolves a file partly from knowledge of other namespaces (for example `:refer :all`, arity checks across namespaces). Facts that need that context are snapshot-level, not file-version-level. Spike S0.2 should list which ones these are.

**Dependencies are library snapshots, indexed on demand.**
- A dependency is identified by its coordinates and version: Maven `group/artifact@version` (plus the jar's SHA-256 as a guard), or a git dep's URL and SHA. Analysis covers the sources jar or the git tree.
- A library snapshot is **immutable**, like a commit snapshot. Once indexed, every project that uses that version reuses it.
- **Project snapshot = its own files + a set of library snapshots** (from the resolved classpath: `clojure -Spath` / `bb print-deps`).
- When a project snapshot is indexed, each dependency already in the database is just linked. Missing ones are queued for analysis. Until a library is done, edges into it resolve to `:unknown/external` with a `:pending` status, so queries never block on indexing.
- **Forward edges only, no stored back-pointers.** Usages live in the unit that contains the call site (a file version or a library snapshot), pointing at a target FQN. "Who uses X" is a query over the `:usage/to` index, scoped to a snapshot. So adding or changing a project never rewrites anything inside a library or another project. This avoids both write contention and cache invalidation.
- **The one cross-unit derived fact is propagated effects.** A library var's transitive effects depend on the versions of *its* dependencies, and those are chosen by the consuming project's resolution. So propagated effects are cached under a key made from the hash of the dependency closure (the lib plus resolved dep versions), and shared between projects that resolve the same closure.

### 6.2 Concurrency: many readers, many writers, one commit queue

LMDB (and therefore Datalevin) serializes writes: one write transaction at a time, while readers run concurrently, each on its own consistent snapshot. That fits a design where:

- ~~**Agents never write the graph directly in stage 1.** They change files and commits, and the indexer derives the facts. Two agents can't produce conflicting graph writes, because they don't produce graph writes at all.~~ Superseded 2026-12-19: concurrent agent writes are a requirement. See §6.3.
- ~~**Writers:** one indexer process per repo owns all writes. It updates the worktree snapshot(s) it watches and adds commit snapshots.~~ Superseded: indexers, ingestion jobs and agents are all writers, and they all follow the same write model (§6.3).
- **Writers:** many at once (agents, file indexers, several ingestion jobs). Their work runs in parallel; only the short commit step is serialized.
- **Readers:** any number of agents, through the CLI/MCP (and the read-only `q` escape hatch).
- **Deployment: one daemon owns the database; every client goes through it.** This was the 2025 architecture (`scittle-nrepl-bb-dl-db`). The daemon serializes writes in one queue, runs on-demand dependency indexing jobs (de-duplicated: two agents asking for the same library trigger one analysis), enforces read-only for agents in its API, and listens on a **Unix domain socket** (file-permission access control, no port) and/or 127.0.0.1. The CLI is a thin bb client; the MCP adapter is a thin stdio shim.
- **Writers submit jobs, the daemon writes.** File watchers, the release monitor and agents never open the database. They send jobs or write requests to the daemon, which de-duplicates them, runs the analysis, and commits through its single write queue with the optimistic-concurrency check below. A crashed worker can't damage the database.
- **Reliability (24×7).** Run the daemon under a supervisor (launchd on macOS) with a capped heap. Give every query a timeout and cancel queries that exceed it. Spike S0.1 had one unbounded recursive query exhaust memory, so a single bad query must not take the service down.
- **Network access later.** Off by default. When added, it's an explicit opt-in listener with authentication (and TLS beyond localhost), enforcing the same read-only/write roles as the socket API. Datalevin 1.2's client API also offers replication (`replica-status`, `ha-update-membership!`) if a second machine is ever needed.
- **How the daemon reaches Datalevin. Decided 2026-12-19 after spike S0.1: option (3), JVM in-process.** The options as compared (numbers in `notes.md`):
  - **(1) bb daemon + Datalevin pod.** Proven in 2025. Costs: every call is serialized over the pod's stdin/stdout, so chatty access patterns (many small queries, entity navigation) pay per round trip; the pod exposes only a subset of the API; transaction and query functions must be `inter-fn`/`defpodfn`; entities come back as copies, not lazy entities. Mitigation: push work into single Datalog queries and `pull` patterns, and do graph work (effect propagation) in the daemon on bulk-loaded edges.
  - **(2) bb FFI.** bb's FFI was merged in Aug 2026 and wasn't available in 2025. But Datalevin's Datalog engine and its storage encoding are Clojure/JVM code. Only the storage layer is native (`dlmdb`, an LMDB fork, plus `usearch`, used through JavaCPP/JNI). The Python binding goes through a JVM bridge for the same reason. So FFI from bb would only reach raw key-value storage, and we'd have to reimplement Datalevin's encoding and query engine. **Not viable for Datalevin.** FFI does make SQLite or DuckDB (both have bb FFI libraries) usable in-process, with recursive SQL for graph queries, but that gives up Datalog. That's a separate decision, listed as O8.
  - **(3) JVM daemon with Datalevin as a library (in-process).** Full API, no pod subset, no serialization hop, lazy entities, and clj-kondo can run in-process as a library too. JVM startup doesn't matter for a long-running daemon. Clients stay bb (fast start) over the Unix socket. Costs: JVM memory footprint, Java 21 `--add-opens` flags, and the daemon is no longer bb.
  - **(4) `dtlv serv` on 127.0.0.1, with RBAC** (daemon as the only `alter` user, agents as `view`). Full API on the server side, but a network hop plus client-side caching. A fallback only.
  - ~~Current leaning: **(3) if S0.1 shows the pod's round-trip cost or missing API matters for the real query mix; otherwise (1).**~~ The 2025 slowness came largely from the hop chain (browser → WebSocket → nREPL eval of code strings → bb → pod). Even with the pod, our path is two hops (CLI → daemon → pod); with (3) it's one.
  - **Why (3):** S0.1 showed agent queries are fast either way (< 10 ms p95), so the deciding factors are the 24×7 multi-client goal. The pod serializes requests (latency doubled with 3 clients), is 2–5× slower on bulk loads and large transactions, lacks transaction functions and remote `with-transaction`, and died outright on one out-of-memory query. The JVM gives parallel readers, the full API, heap control and monitoring. Its costs (about 3 s startup, about 1.7 GB RSS untuned) don't matter for a long-running service.
  - **Not:** several independent processes opening the same database files in embedded mode. LMDB itself allows multi-process access, but Datalevin keeps per-connection state in process memory (caches, entity-id counters), and two writing processes could step on each other. Until the Datalevin docs or a test say otherwise, treat this as unsafe. _Update 2026-12-19: Datalevin 1.2's WAL mode supports this explicitly (`{:wal? true :multi-process-writes? true}` in each JVM; see its `doc/wal.md`). We still keep one daemon as the only writer, because the write model (§6.3: job de-duplication, CAS checks, provenance) lives in the daemon, not in the database._
- ~~**Stage 2 writes by agents**~~ **Writes to mutable state** (by agents or jobs: effect overrides, notes, worktree pointers, later form edits) use **optimistic concurrency**. Each write carries the content hash of the version it was based on. Inside `with-transaction`, the writer re-reads the current hash and aborts if it changed, and the agent then re-reads and retries. LMDB's single writer rules out corruption; this rules out lost updates. §6.3 generalizes this to every writer.

### 6.3 Write model: immutable objects, CAS-updated refs (git's model)

Every writer (an agent, a file indexer, an ingestion job) does the same thing: it reads some state, does work, and proposes a change based on what it read. So there's one write path for all of them, and the question "is an ingestion job like an agent update?" has the answer: yes, structurally. They differ in duration and in how often they conflict, not in kind.

Every fact belongs to one of three classes:

| Class                                       | Examples                                                                                                                           | How it's written                                                                                                 | Conflicts                                                                                 |
| ------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| **Immutable objects** (content-addressed)   | file versions (key: blob SHA), library snapshots (key: coordinates + jar SHA), commit snapshots, checkpoints (key: tree SHA)       | put-if-absent; the key is derived from the content                                                               | none: two writers producing the same key produce the same facts, so the second is a no-op |
| **Refs** (mutable pointers and annotations) | worktree snapshot entries (path → file version), "repo X latest release", effect overrides, notes, agent labels; later, form edits | compare-and-set against the version the writer read                                                              | possible: the loser gets a conflict with the current value, re-reads and retries          |
| **Derived facts**                           | propagated effects, resolved cross-unit edges                                                                                      | written only by the daemon, recomputed after a commit, keyed by their inputs (snapshot, dependency-closure hash) | none: no client writes them                                                               |

**Write path in the daemon:**

1. A writer submits a job (ingest library L, re-index file F) or a write request (set override on var V, based on version h).
2. **Jobs are de-duplicated by the key of what they produce.** If a job for the same key is queued or running, the caller attaches to it and gets the same result. If the object already exists, the job finishes immediately.
3. **Work runs in parallel outside the write lock:** git and jar fetches, clj-kondo analysis, building tx data, in a bounded worker pool. A long ingestion job never blocks other writers or readers.
4. **One committer thread** applies proposals in order, each in its own short `with-transaction`: put-if-absent objects, then CAS ref updates. If any CAS fails, the whole proposal aborts and the conflict goes back to the writer.
5. After a commit, the daemon recomputes affected derived facts (for example, propagated effects for the snapshots whose inputs changed). Readers keep seeing the previous consistent state until that finishes.

**Consequences:**

- **Concurrent ingestion jobs** (two projects needing the same library, a release monitor and an agent both asking for `lib@1.2`) never conflict. The job registry de-duplicates the work and put-if-absent makes duplicate commits harmless. They only compete for worker-pool slots.
- **Concurrent agents** conflict only when they update the same ref from the same base. That's the case to surface to the agent ("someone changed this since you read it"), not to merge silently.
- **Annotations carry two bases.** The ref's own version (for the CAS check against other writers) and the `:var/hash` of the code they describe (so they go stale when the code changes, §6.5). The first protects against lost updates, the second against annotations outliving the code they were about.
- **An ingestion job and an agent** touch different classes (objects vs refs), except when a job's final step moves a ref (such as "repo X latest release"). That step uses CAS like any other ref write.
- **Files stay the source of truth for code.** Agents' graph writes are annotations and pointers, not code. Code changes go through files (stage 2: form edits written through to files, then re-indexed like any other save).
- Simple to reason about: objects can be cached forever and shared between projects, all mutation sits in a small set of refs, and every ref write is checked.

### 6.4 Logging: what happened when

During the first testing period (and the S4–S6 evaluations) we need to reconstruct, after the fact, why a fact is in the graph, why a query returned what it did, why a var's effect label changed, and what each agent did. Datalevin's transaction log can't answer that: it's a write-ahead log of encoded key-value operations, garbage-collected once snapshots cover it (checked 2026-12-19, see `notes.md`). So the daemon keeps its own event log at the level of code facts.

**Format**
- One structured event per line, EDN maps, append-only.
- Every event has `:ts` (wall clock, ms), `:level`, `:event` (namespaced keyword such as `:job/finished`), `:component`, and correlation ids where they apply: `:req-id` (one client request), `:job-id`, `:client` (agent or session id, process), `:snap`, and the subject (`:path`, `:blob`, `:fqn`).
- Durations as `:ms`, sizes as counts; errors with `:error` message, class, and stack trace at debug.
- Clients (CLI, MCP shim, workers) generate the `:req-id` and send it with each request, so client-side and daemon-side lines join on it.

**What gets logged** (debug level unless noted)

| Area             | Events                                                                                                                                                |
| ---------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------- |
| Daemon lifecycle | start/stop (info), config, versions (JVM, Datalevin, clj-kondo), db path, socket, heap limits                                                         |
| Requests         | every query/command: op, args (truncated), client, result count and bytes, truncated?, latency; errors and timeouts (info)                            |
| Writes           | every proposal: writer, base versions, outcome (committed, or CAS conflict with the current value), datoms, queue wait, commit latency, Datalevin LSN |
| Jobs             | submitted, attached to an existing job (de-duplicated), started, phase timings (fetch, clj-kondo, normalize, transact), finished, failed (info)       |
| File watching    | change seen (path, old → new blob), debounce batch, branch switch detected (many files at once)                                                       |
| Indexing quality | per file: clj-kondo findings, usages that couldn't be attributed, `:clj-kondo/unknown-namespace` count, edamame parse failures (warn)                 |
| Effects          | recompute trigger, vars recomputed, duration, and **every label change**: var, old → new effect set, new witness                                      |
| Annotations      | annotations marked stale because their var version changed (info)                                                                                     |
| Health           | slow queries over a threshold, cancelled queries, memory/GC pressure, queue depth (warn)                                                              |

**Levels and volume**
- **Verbose by default during testing:** debug everywhere. Info once things are stable.
- Levels adjustable at runtime per component, without a restart (a CLI command), so a problem can be traced as it happens.
- Logging is asynchronous so it doesn't distort latency measurements; its overhead is measured in M1.

**Storage and access: three places, by kind of event**
- **Provenance facts in the graph database.** Records the write model needs anyway and that answer "why is this here": job entities (key, status, writer, phase timings) and a write record per ref update (writer, base version, outcome). They're committed in the same transaction as the change they describe, so they can never disagree with it, and a single Datalog query can join them with the code facts ("who set this effect override, based on which version of the var?").
- **High-volume events in a separate Datalevin log database**, owned by the same daemon: requests, timings, watcher events, effect label changes, indexing-quality counts. Queryable with Datalog by time, `:req-id`, `:fqn` or `:client` ("what happened to var X between t1 and t2"). A separate database has its own LMDB environment and write lock, so batched log writes (one transaction per N events or 100 ms) never queue behind graph commits. Retention is cheap: a new log database per day or week, and old ones are deleted whole. This is the pattern Frank already uses in `bb-mcp-server`'s telemetry DB and `logs-cli`.
- **A plain EDN-lines file as the fallback**, at least for warn/error and daemon lifecycle. If the problem is the database itself (corruption, a full disk, a crash in a transaction), logs stored only in a database are lost exactly when they're needed. Rotated, in a daemon-owned directory outside every indexed repo, with size and age limits.
- Never log secrets. Source text isn't logged at info; at debug it's truncated.
- **Library: reuse `bb-mcp-server`'s proven setup.**
  - `taoensso.trove` as the logging API in the daemon and the bb clients: `(log/log! {:level :debug :id ::job-finished :data {…}})`. Trove adds namespace and line/column per call site and runs on bb and the JVM.
  - `taoensso.timbre` as the backend, wired once in a telemetry namespace (as `bb-mcp-server.telemetry` does): level from `LOG_LEVEL` or options, a stderr appender so stdout stays clean for the MCP stdio shim.
  - A log-fn wrapper like `telemetry-db.core`'s that captures the structured event (level, ns, line/col, `:id`, `:data`, uuidv7, timestamp) before Timbre stringifies it, forwards it to Timbre, and here writes it in batches to the log database and the fallback file instead of an in-memory atom.
  - Event ids are namespaced keywords, one per call site, so a catalog of every log point (like `bb-mcp-server`'s `telemetry:catalog`) can be generated. codegraph can produce that catalog itself: every `log!` call is a var usage of `taoensso.trove/log!` with an `:id` argument.
- The MCP shim logs every tool call with the agent session id. That's the raw material for S6 (did the agent pick the tools unprompted?).

### 6.5 Var versions across snapshots

**Queries are scoped to a snapshot.** A snapshot is a set of file versions (plus, for a project, its library snapshots). Resolving a FQN means finding the var version with that `:var/fqn` whose file version is in the snapshot's set. "Callers of X in snapshot S" means usages with `:usage/to X` whose `:usage/fv` is in S's set. The set is passed as a query input (or held by the daemon per snapshot). The default snapshot for a client is its worktree's live snapshot, so agents rarely name one. The cost of this join with many snapshots in the database is unmeasured (S0.1 used one snapshot); M1 measures it.

**Version dependence is a feature: diffs (G5).** "What changed about `signet.key/kid` between v1.2 and HEAD?" compares two var versions of one FQN: `:var/hash` (did it change at all?), arities, callees, callers, effects. A `diff` between two snapshots lists vars added, removed, changed (hash differs) and unchanged, and for changed ones which of signature, dependencies, dependents and effects moved.

**Renames and moves need their own signal.** After a refactoring the same function may live under a new FQN, and an old FQN may name something unrelated. Matching by name alone would claim "same function" where it isn't. Like git's rename detection:
- equal `:var/hash` under a different FQN → moved or renamed, unchanged;
- a FQN that disappeared and a new one with similar source (a similarity threshold over normalized tokens) → renamed and edited, reported as a candidate, not a fact;
- same FQN with a different hash → same name, changed function. Nothing about its old facts carries over.

Rename detection is computed on demand for diff queries, not stored, until a use case needs it stored.

**Annotations are pinned to the var version they were made against** (§6.3). An effect override, note or label records the `:var/hash` it was based on. When the FQN's var version changes (different hash), the annotation is marked **stale, needs review** and is not applied. It's shown alongside the var with its stale status until someone confirms it (re-pins to the new hash) or drops it. A stale "pure" override applied to rewritten code would be exactly the false-pure error §7.5 calls dangerous.

Open question O1: should usages be entities, or only `:var/calls` / `:var/refs` edges? Entities cost more storage but answer "show me the call sites with line numbers", which agents want for edits.

## 7. Effect (purity) analysis

### 7.1 Why it matters here

- **Agent safety.** Pure functions can be evaluated in a REPL without approval, which helps agents explore. Impure ones need care.
- **Refactoring and impact.** `:pure` is what makes moving, reordering, memoizing or caching possible, but none of them is safe on that alone: see "What `:pure` doesn't promise" below.
- **Testing.** Pure functions are the natural targets for generated property tests.
- **Later stages.** With evaluation-gated edits (§10), purity decides what a validation load is allowed to run.

**What `:pure` means** (Frank, 2026-12-22): calling the function changes nothing outside it, and the same argument values give the same result. An argument's value is its contents at the call, so reading an array or Java collection it is given is no effect. Making a mutable object that leaves the function is (`:state/new`), changing one is (`:state/write`), and so is reading state it isn't given (`:state/read`: atoms, dynamic vars, the default locale, loaded protocol extensions). **Arrays are values** (Frank, 2026-12-22): judge by intent, not by Clojure's `=`. `(= (byte-array [1]) (byte-array [1]))` is false, because `=` compares arrays by identity, yet any function given either array returns the same result. So making or copying an array adds nothing; writing to one that came from outside the function is `:state/write`, which catches arrays used as buffers where they are filled. `:state/new` is for reference types, whose identity is the point: `atom`, `ref`, `agent`, `volatile!`, `promise`, `transient`, a regex `Matcher`. A pure function may still throw or never return. A cached result stays right only while the arguments keep their values, which immutable values do; run even pure functions with time and output limits (O6).

**Two questions, not one** (P1-b, Frank, 2026-12-23). Does calling it change anything outside it? The effects say. Do the same argument values always give the same result? That is `:deterministic`. A function can be one without the other: logging and returning `(* x x)` is deterministic with an effect; reading the clock changes nothing and isn't deterministic. `:pure` is both: no effects, so also deterministic.

**What `:pure` doesn't promise** (P1-b):

| Not promised                       | Example                                               | So                                                                                                |
| ---------------------------------- | ----------------------------------------------------- | ------------------------------------------------------------------------------------------------- |
| that it returns a value            | `(/ a b)` with `b` 0; `(first (remove any? (range)))` | reordering can change which exception comes first; run it with a time limit and an output limit     |
| that the arguments stay the same   | `(aget a 0)` after someone wrote to `a`               | the result belongs to the contents at the call: don't move the call past a write to its argument   |
| that a cache will work             | `(memoize f)` with arrays as arguments                | arrays are found by identity, so equal ones miss and a changed one gives the old answer            |
| that the work is done              | `(map f xs)`                                          | a lazy result runs `f` later, maybe under other `binding`s; its effects are reported anyway (§7.5) |

So caching or reordering needs `:pure` _and_ arguments that are immutable and compare by value; reordering also needs functions that can't throw.

### 7.2 Effects are a set, not a flag

The short definition of every label, as the tools and the browsing page show it, is in `resources/labels.edn`. This section has the rules behind them.

Binary pure/impure doesn't hold up in real code. Each var gets a set of effect keywords:

| Effect | Examples (seed table, extensible) |
|---|---|
| `:io/fs` | `slurp`, `spit`, `clojure.java.io/*`, `babashka.fs` writes |
| `:io/net` | http clients, sockets |
| `:io/process` | `babashka.process/*`, `clojure.java.shell/sh` |
| `:io/console` | `println`, `print`, `prn`, `printf`, `flush`, `newline` |
| `:io/log` | `clojure.tools.logging/*`, `taoensso.timbre/*`, `taoensso.trove/*`, telemetry |
| `:state/write` | `swap!`, `reset!`, `compare-and-set!`, `vreset!`, `vswap!`, `alter`, `ref-set`, `commute`, `send`, `alter-var-root`, `set!` |
| `:state/read` | `deref`/`@` of an atom, ref or volatile (makes the result depend on time); also `swap!`, `swap-vals!`, `reset-vals!`, `compare-and-set!`, `vswap!`, `alter`, `commute`, `alter-var-root` and `alter-meta!` when the value they return is used, and `read-line` (P1-b) |
| `:state/settings` | depends on how the program or machine is set up: print settings (`pr-str`), locale (`format`), system properties and environment, the type hierarchy and method tables (`isa?`, `satisfies?`, `get-method`), and Clojure's own configuration vars (`*out*`, `*print-length*`, …). Not pure and not deterministic, but not program state either. Every other dynamic var, a project's own included, is `:state/read`. _Split off from `:state/read` 2026-12-23_ |
| `:state/define` | `intern`, runtime `def`, `create-ns`, `remove-ns` |
| `:nondet` | `rand`, `rand-int`, `rand-nth`, `shuffle`, `random-uuid`, `System/currentTimeMillis`, `System/nanoTime`, `java.time` "now" |
| `:nondet/run` | the same within one run, may differ between runs: `hash` (identity hashes). _Added 2026-12-22_ |
| `:state/new` | returns a new reference type on every call: `atom`, `ref`, `agent`, `volatile!`, `promise`, `transient`. Not arrays, which count as values (§7.1). Dropped when the object never leaves the function. _Added 2026-12-22_ |
| `:concurrency` | `future`, `thread`, `pmap`, `promise`/`deliver`, `core.async` puts/takes |
| `:eval` | `eval`, `load-string`, `load-file`, runtime `require` / `requiring-resolve` |
| `:unknown/java` | Java interop not on the allow-list (`Math/*` and `String` methods are allowed) |
| `:unknown/external` | a call into a library var with no analysis and no seed entry |
| `:unknown/param` | the function calls one of its own parameters or locals (higher-order) |
| `:unknown/declaration` | a declared function whose callees gained effects since it was pinned (§7.4), or one that calls it |
| `:unknown/dispatch` | a multimethod or protocol call where not all implementations are known |

**Derived views:** `:pure` = empty set. `:pure-modulo-logging` = only `:io/log` (and optionally `:io/console`). `:deterministic` = the same argument values give the same result: nothing but `:io/log`, `:io/console` and `:state/write`, which never decide a result (P1-b, Frank, 2026-12-23). It says nothing about being safe to run. An `:unknown/*` effect rules it out. `:nondet/run` and `:state/new` change nothing, so they don't need approval to run (O6), though they aren't `:pure`. `:unknown` = only `:unknown/*` effects. Views are queries, not stored labels.

### 7.3 Local effects

For each var:

- **Calls to seed primitives.** Each one adds its effect.
- **Calls or references to other vars.** These become graph edges, resolved by propagation (§7.4).
- ~~**Calls in call position on a local or parameter.** These add `:unknown/param`. They're detected by walking the form with locations, because clj-kondo's usage data doesn't mark call position for locals. (Verify this in Spike S2.)~~ Replaced by the `:unknown/param` rule below (S0.2 showed clj-kondo does mark direct call position, but that's only one of several cases).
- **Higher-order use of a parameter, local or expression adds `:unknown/param`** (rule below).
- **Interop.** Instance and static calls not on the allow-list add `:unknown/java`.
- **Top-level non-def forms** are not vars. They're reported separately as load-time effects of their namespace.
- **Value defs:** the initializer of a `def`/`defonce` whose value isn't a function (`(def db (create-db …))`, `(def config (load-config))`) runs once, at load time. Its effects are load-time effects of the namespace, like a top-level form, and the var itself is pure to reference. Effects of *using* the value are caught where they happen (`@counter` adds `:state/read` at the use site). A `def` whose value is a function (`(def f (fn …))`, `(def f (partial …))`, `(def f other-fn)`) is treated like `defn`. Without this rule, every function that merely referenced such a var inherited its init effects (S0.3: 32 of 129 value defs in `bb-mcp-server` had effects).

**The `:unknown/param` rule.** A function that calls a function it was handed has effects that depend on its caller: `(defn apply-twice [f x] (f (f x)))` is pure with `inc` and does I/O with `println`. Missing such a case gives a false "pure", the dangerous error. Where a handed-in function gets called (S0.2 tested rows 1–4 and 6):

| # | Code (`f` a parameter or local)                              | Is `f` called?               | Detection                                                                         |
| - | ------------------------------------------------------------ | ---------------------------- | --------------------------------------------------------------------------------- |
| 1 | `(f x)`                                                      | yes                          | clj-kondo local-usage: `:col/:end-col` span the call form, `:name-col` the symbol |
| 2 | `(-> x f)`, `(some-> x f)`                                   | yes                          | not by clj-kondo (looks like value position); walk the threading form             |
| 3 | `(map f xs)`, `(apply f xs)`, `(swap! a f)`, `(partial f 1)` | yes, by the core function    | value position; argument to a known higher-order fn                               |
| 4 | `(my-helper f xs)`                                           | maybe                        | value position; argument to a user or unresolved fn                               |
| 5 | `{:on-click f}`, `(assoc opts :f f)`, `(fn [] f)`            | later, elsewhere             | escapes; the place that calls it is caught by row 7                               |
| 6 | `(let [h f] (h x))`                                          | yes                          | local in call position (row 1)                                                    |
| 7 | `((:handler opts) req)`, `((get m k) x)`                     | yes, but no symbol is called | no clj-kondo usage at all; needs the edamame walk (call head is an expression)    |
| 8 | `(f :k)` where `f` is a map or keyword                       | not a fn call                | detected as a call; over-approximates                                             |

A var gets `:unknown/param` if any parameter, local or expression is:
1. in call position (rows 1, 6, 7), or
2. threaded into call position (row 2), or
3. passed as an argument to anything other than a known non-calling function: known higher-order fns, user fns and unresolved calls all count (rows 3, 4). The non-calling allow-list (`assoc`, `conj`, `str`, `=`, …) lives in the seed table.

**Refinement, only if S0.3/S4 data shows `:unknown/param` inflates the unknown share:** resolve it at call sites. Effects of a function passed as an argument already reach the caller through the `:ref` edge (§7.4: `(apply-twice println 1)` gives the caller `:io/console`). So `:unknown/param` on a callee is dropped at a call site where every function-valued argument is a known var or an inline `(fn …)`, and propagates only when the caller passes along its own parameter, a local or an expression result. The data is there: the call usage's span contains the argument usages. This is a light form of effect polymorphism.

Some cases can only be settled at runtime (which function actually flows in). Observing calls in a REPL is out of scope for stage 1 (§3), but REPL-observed effects could later be fed in as evidence alongside `effects.edn` declarations.

### 7.4 Propagation

1. Build a directed graph over vars. The edges are `:call` **and** `:ref` usages. Treating a reference as possible use over-approximates (a function stored in a map may never run), but it's sound for higher-order core functions like `(map f xs)`.
2. Compute strongly connected components (Tarjan) so that recursion and mutual recursion collapse into one node.
3. Process SCCs in reverse topological order: `effects(scc) = ⋃ local(v ∈ scc) ∪ ⋃ effects(callee scc)`.
4. For each var and effect, record one **witness**: either the primitive that introduced it, or the callee it came through. Following witnesses gives a "why" chain, such as `my.app/save-user → my.app.db/insert! → next.jdbc/execute!` (`:io/net`).
5. **Multimethods and protocols:** a call site joins the effects of every known implementation. If implementations could exist outside the analyzed code, add `:unknown/dispatch`.
6. **External libraries:** use the seed table entry if there is one. Otherwise use clj-kondo analysis of dependency jars if enabled (O4). Otherwise add `:unknown/external`.
7. **Declared effects win.** `^{:effects #{}}` metadata on a var, or an `effects.edn` override file, replaces the inferred local set and is marked `:declared`. This lets a human say "observationally pure" (for example, local transients or a memo cache) and handles library macros. Metadata lives in the source, so it's versioned with the var automatically. An `effects.edn` entry (or an agent's override) names a FQN and records the `:var/hash` it was made against; if the var's hash has changed, the declaration is stale and not applied (§6.5).
    - **Pinned to its context too (P1-a, 2026-12-22).** An entry can also record `:context`: the effects its direct project callees had, pure ones left out, so `{}` means all were pure. When a callee gains an effect, the declared set is kept, `:unknown/declaration` is added, and callers inherit it, so nobody sees a false "pure". `cg effects NAME` then shows what was gained (`:context-changed`) and what the code itself gives (`:inferred`). A lost effect doesn't count.
    - `cg effects NAME --pin` prints the `:hash` and `:context` to put next to `:effects`. An entry without `:effects` pins the var's metadata declaration.

Recomputing the whole fixpoint after every file change is fine. A few thousand vars take milliseconds, and full recompute is simpler and less bug-prone than incremental updates.

### 7.5 Known weaknesses (stated so reviewers can attack them)

- **False "pure" is the dangerous error.** Sources: interop missing from the deny-list; effects hidden inside macros clj-kondo can't see through; `binding` of dynamic vars; reflection; `eval`'d strings.
- **Over-approximation makes things look less pure than they are.** References that are never called, and local atoms that never escape.
- **Laziness.** `(map println xs)` only has an effect once realized. We ignore this and report the potential effect.
- **Exceptions** are not treated as effects (configurable later).
- **`.cljc` with reader conditionals** can have different effects per platform, so effects are computed per `:lang`.

## 8. Agent interface (MCP tools / CLI subcommands)

All outputs are compact EDN or JSON with hard size limits. They report counts ("47 callers, showing 20") and accept `:limit` and `:offset`.

| Tool | Input | Output |
|---|---|---|
| `def` | FQN or unqualified name (+ ns context) | location, arities, doc, effect summary, `:source` optional |
| `source` | FQN | verbatim source of the form |
| `callers` / `callees` | FQN, depth (default 1) | FQNs with file:line, grouped by ns |
| `impact` | FQN | transitive callers by ns, including the tests that reach it |
| `ns` | ns name | ns doc, requires and aliases, public vars with one-line docs and effect views |
| `ns-deps` | ns name, direction | namespace dependency edges |
| `effects` | FQN | effect set, view labels, why-chain per effect, inferred vs declared |
| `keys` | FQN | map keys read and added, per argument, as paths with lines; what it is passed on to, and what was missed (added 2026-12-22) |
| `origins` | effect? | where effects come in: the vars that introduce one themselves, what does it, and how many others inherit it from each (added 2026-12-23) |
| `retries` | | functions with side effects given to `swap!`, `swap-vals!`, `alter` or `commute`, which may run them again; `effects` has the ones of a single var as `:may-repeat` (added 2026-12-23) |
| `find` | text | name and docstring search (substring or full-text) |
| `unused` | ns prefix | vars with no usages (excluding entry points and tests) |
| `q` | Datalog query | escape hatch, read-only |
| `explore` | question or names, size budget | relevant source in Read format, call paths among the hits, dependents and reaching tests, in one capped call (added 2026-12-19, M5; A/B arm B4; see prior-art.md) |
| `at` | path, line (optional column) | enclosing var version and top-level form, with spans (added 2026-12-19, M5; see prior-art.md) |

Name resolution must accept what agents actually type: an unqualified name inside a namespace context, an alias-qualified name (`str/join`), or a full FQN.

### 8.1 One set of operations, three front doors

**The query logic lives in the daemon as named operations** (the table above), next to the schema and the snapshot scoping (§6.5). Agents and clients don't build Datalog for routine questions, for three reasons:
- every query must be scoped to the caller's snapshot, and a hand-written query that forgets the join silently mixes versions;
- the schema will change (var keys, per-snapshot effect entities); named operations absorb that, prompts and agent habits don't;
- writing ad-hoc Datalog costs tokens: the schema must be in context, and the first attempt is often wrong.

`q` stays as the escape hatch for questions no operation covers. The daemon provides ready-made Datalog rules (for example "this file version is in my snapshot") so ad-hoc queries can't forget the scoping either.

The same operations are reachable through three front doors, all thin:

| Front door        | How the agent uses it                                                      | Context cost                                       | Notes                                              |
| ----------------- | -------------------------------------------------------------------------- | -------------------------------------------------- | -------------------------------------------------- |
| bb CLI            | `cg callers signet.key/kid --limit 20` through Bash; EDN out               | none until used                                    | M2; also what humans use; output can be piped      |
| Claude Code skill | a short `SKILL.md`: when to use which command, with examples; runs the CLI | the skill's one-line description until it's loaded | Claude Code only; Bash permission prompts possible |
| MCP adapter       | the operations as MCP tools (M5)                                           | every tool definition, on every turn               | works in any MCP client; structured arguments      |

**Which door works best is an empirical question, and part of the A/B** (S5, S6): token savings depend on the fixed per-turn cost of tool definitions, and whether agents pick the tools unprompted depends on how the skill text or tool descriptions are written. See O9.

## 9. Success criteria (stage 1)

Proposed targets. **These are exactly what should be revisited in review.**

| # | Criterion | How measured | Proposed target |
|---|---|---|---|
| S1 | Caller accuracy | 50 random vars across 3 repos, compared with clojure-lsp references | recall ≥ 98%, precision ≥ 98% |
| S2 | Freshness | save a file, then query | index updated ≤ 1 s for a typical file |
| S3 | Cold index | full index of the author's largest bb repo | ≤ 15 s (measure first, then set) |
| S4 | Purity soundness | ~~hand-labeled set of ~100 vars~~ ~100 vars labeled by a blind model panel (unanimous answers), Frank deciding disagreements and spot-checking unanimous ones (2026-12-20; `notes.md`) | false-pure ≤ 2%; `:unknown` ≤ 20% _Met 2026-12-20: 0 of 104 false pure; unknown-only 11.5%._ |
| S5 | Agent benefit | fixed task set (10–15 tasks across 3 repos), Claude Code with vs without the tools, 3 runs each | ≥ 25% fewer tokens **and** no drop in task success |
| S6 | Tool ergonomics | transcript review | the agent picks the tools unprompted (via CLAUDE.md guidance) in ≥ 80% of relevant moments |

**Kill / rethink criteria:** if S5 shows less than 10% savings with no quality gain, stop at "useful CLI for humans" and don't build later stages on it. That result is still worth having: it would say that for compact Clojure codebases, grep plus a REPL is already close to optimal. If S4 can't get false-pure under 5%, demote purity from "safe to eval" to "advisory hint".

## 10. Later stages (context only, not designed here)

- **Stage 2: form-level edits, written through to files.** Agents replace or insert whole top-level forms by FQN. The proposed namespace is loaded in a fresh SCI context (and optionally tests are run). On success, the form is written back into the file with rewrite-clj (formatting and comments kept) and the change is recorded with per-form history. Files stay the source of truth.
- **Stage 3: database as source of truth, files exported.** This happens only if stage 2 shows a clear, measured win that is blocked by the file round-trip. The most likely case is small local models, where checked, atomic form transactions make up for a sloppier editor.

- **Runtime facts from a REPL (decided 2026-12-19).** A later stage imports what a running REPL observes as another fact source, with provenance `:runtime` and pinned to the var hash like annotations. Examples: which functions a registry holds (resolving `:unknown/param`), actual argument and return types (O11), and vars created at runtime. The model is `franks42/clj-surveyor`; see `prior-art.md`.

Stage 1's schema choices that keep these doors open: ~~stable var identity~~ var versions keyed by file version + FQN + `:lang` with a source hash (§6, §6.5), verbatim `:var/source` with spans, ordered top-level forms, and per-file provenance.

## 11. Open questions

- **O1.** Usages as entities versus plain edges (see §6).
- **O2. How the daemon reaches Datalevin:** pod (1) vs JVM in-process (3), decided by S0.1 measurements (§6.2). **Decided 2026-12-19: (3), JVM in-process.** Datalevin doesn't keep transaction history or as-of views as far as we know, which is why versions are modeled explicitly in §6.1 (verify this).
- **O3. clj-kondo invocation.** Use the pod (`pod.borkdude.clj-kondo`) or shell out to the binary with EDN output? This affects incremental speed and the use of the cache.
- **O4. Dependencies.** Analyze dependency jars (clj-kondo `--dependencies` with cache) to cut `:unknown/external`, or keep a curated seed table? Possibly both.
- **O5. `.cljc` and ClojureScript.** Per-`:lang` var entities, or one entity with per-lang attributes?
- **O6. Pure-function auto-eval.** Should agents be allowed to evaluate `:pure` functions without approval? That depends on S4 results and on the effect lattice being right.
- **O8. Datalog vs SQL.** bb FFI makes SQLite/DuckDB usable in-process from a bb daemon. Is Datalog (rules, recursive queries, schema-free facts) worth the pod or JVM cost compared with recursive SQL CTEs? The current answer is yes (Datalog fits the fact model and the author's stack), but a reviewer could argue otherwise.
- **O9. Front door: skill + CLI vs MCP** (§8.1). Proposal: test both in the A/B on a subset of tasks first (arm B1: skill + CLI, arm B2: MCP), then run the better one on the full task set. Optional arm B3: `q` plus a schema document only, to measure how much the named operations themselves are worth. _Update 2026-12-19:_ arms B4 (`explore` only) and A2 (baseline + clojure-lsp CLI) added; phase 1 now has 6 arms. See `baseline-tasks.md`.
- **O7. Recursive queries.** Use Datalog recursive rules for transitive callers, or precompute closures in Clojure? Datalog rules are more elegant; Clojure is more predictable for performance.
- **O10. Reads vs writes, and the price of purity.** Raised while labeling `signet.sign/verify-edn` (its docstring: "Impure: reads the key store … and the clock unless opts has :now").
  - A read of mutable state (`:state/read`) or the clock (`:nondet`) makes a function impure in the strict sense: the same arguments can give a different result later (a key not registered yet, a different time). But a read only observes the world; a write changes it. For agents the most useful distinction may be "safe to call" rather than "pure".
  - Proposal: a **`:read-only` view**: only `:state/read`, `:nondet` and reads, no writes, I/O that changes anything, processes or `:eval`. Possibly split `:io/fs` (and maybe `:io/net`) into read and write effects, since `slurp` and `spit` count the same today. A `:read-only` view would also be the natural target if O6's auto-evaluation were extended from pure to safe-to-call functions.
  - Purity is relative to what counts as an input. Passing the time, or an immutable snapshot of the key store, as a **value** makes `verify-edn` deterministic: the effect moves to the caller, the "imperative shell". Passing a **function** instead (a clock or resolver callback) doesn't: the function becomes higher-order and its effect depends on what it's handed (`:unknown/param`, §7.3).
  - The cost: keeping functions as pure as possible means giving up convenience (defaults like "use the system clock when `:now` is absent"); callers must pass in values that preserve purity. Also, the analysis can't express "`:nondet` unless `:now` is given" (it doesn't follow branches), so a convenience default makes the whole function look non-deterministic.
  - Known ways to soften the trade-off, none clearly better: (a) a **pure core plus a thin convenience wrapper** (`verify-edn*` takes the time, `verify-edn` supplies the clock), which keeps the API convenient and lets the analysis report each part accurately; (b) **conditional declared effects** (e.g. `{:effects #{:nondet} :unless-arg :now}`), more precise but more machinery and a new way to be wrong; (c) treating **monotonic reads** (append-only stores, where a hit never changes) as a milder kind of `:state/read`. Open: whether to add the `:read-only` view in stage 1, whether to split reads and writes in the vocabulary, and whether any of (a)–(c) belongs in the design or only in guidance for code authors.
  - _Update 2026-12-19:_ `:read-only` is implemented as a derived view (M3; a query over the effect set, cheap to drop). The S4 survey shows each var's shade (pure, pure modulo logging, read-only, impure, unknown), asks per non-pure var whether a different signature would keep it purer (with the analysis naming the reader var that does the read), and summarizes per repo how many vars are read-only and which readers account for them. The vocabulary split stays open.
- **O11. Type signatures per var version (raised 2026-12-19).** Should the graph store a signature per arity (argument and return types), derived heuristically where nobody declared one?
  - **Prior art:**
    - clj-kondo's type system: built-in types for 268 `clojure.core` vars plus `clojure.set` and `clojure.test`; it also infers types for user functions to drive its `:type-mismatch` linter.
    - Typed Clojure: full annotations for `clojure.core`, plus an annotator that infers types from runtime traces.
    - speculative: `clojure.spec` specs for much of `clojure.core`.
    - Malli function schemas: `:malli/schema` or `m/=>`, which Malli can export as clj-kondo type config.
    - `core.specs.alpha` covers macro syntax only.
  - **Measured:** clj-kondo's analysis output has no types (it even drops `^String` hints from arglists). Its cache files do store inferred types per arity: `(defn f [^String s n] (inc n))` gives `{:args [#{:string :nil} :number] :ret :number}`.
    - signet: 123 typed arities across 281 functions, 81 with a return type.
    - bb-mcp-server: 862 typed arities across 1848 functions, 719 with a return type.
    - Types are coarse (`:vector`, `:string`, `:number`, `:nil`, unions as sets), with no map shapes. No function schemas exist yet in the three test repos; they use Malli only for data.
  - **Proposal:** a signature per arity on each var version, with its source, using the same layering and hash pinning as effects. A declared Malli schema or type hint wins over clj-kondo's inference, which wins over a seed table. Typed Clojure and speculative are references for that seed table, not dependencies. `def` shows the signature next to the arglists; `impact` flags callers whose expected type no longer matches after an edit changes a return type.
  - **Uses beyond navigation (Frank):**
    - Debugging.
    - Generating type assertions that throw or log in detail when a value doesn't match.
    - Guiding REPL debugging by checking vars, parameters and return values against their signatures automatically, e.g. Malli instrumentation driven from the graph.

    This pairs with O10: a pure core with explicit value parameters is where a declared signature belongs.
  - **Risks:**
    - The clj-kondo cache format is internal and undocumented; it needs a version pin and a test.
    - The indexer runs clj-kondo with `:cache false` today, so this would switch it to a scratch cache directory per run.
    - Inference is shallow: map- and interop-heavy code stays untyped.
    - Generated assertions write to source files, so they belong in stage 2 or later, or in a REPL session only. Stage 1 doesn't write to indexed sources.
  - ~~Open: whether signatures belong in stage 1 (M3/M4) or later, and whether assertion and REPL checking is a stage 2 feature.~~
  - _Decided 2026-12-19 (Frank):_ capture as much type information as possible now (M3); how to use it is discussed later. Implemented as `:var/sig`, one EDN value per var version with each source kept apart:
    - `:inferred`: clj-kondo's per-arity types from its cache.
    - `:hints`: per arity, argument and return.
    - `:pre-post`: per arity.
    - `:malli`: metadata, or `m/=>`.
    - `:arglists`.

    `def` shows it. Coverage on commit snapshots, of non-test functions with any type information:

    | Repo          | Coverage           |
    | ------------- | ------------------ |
    | stroopwafel   | 58 of 71 (82%)     |
    | bb-mcp-server | 841 of 2113 (40%)  |
    | signet        | 163 of 778 (21%)   |

    signet is mostly crypto interop. Use of the information stays open.
- **O12. Effects per arity (raised 2026-12-19, Frank).** The arities of one function often split along purity: the shorter arities fill in defaults (the clock, a config value, a store lookup) and call the full arity, which takes everything as values. That's O10's pure-core-plus-wrapper pattern inside a single var. Today effects are per var, so one convenience arity makes the whole var look impure.
  - **Proposal:** effect nodes per arity: `[:var fqn lang arity]`, with `:varargs` for the variadic arity.
    - A usage inside a defn is attributed to the arity body whose span contains it; edamame gives each body's span.
    - A call usage already carries its arity (`:usage/arity`), so a caller of `(verify x t)` inherits only that arity's effects.
    - References that aren't calls (`#'f`, `f` passed as a value) inherit the union over all arities, which is the sound fallback.
    - The var's effect set stays as the union, so existing queries and the S4 labels (per var) keep working.
  - **Measured:** 131 of 143 multi-arity non-test functions have a shorter arity that calls the same var, the default-filling pattern:

    | Repo          | Self-calling |
    | ------------- | ------------ |
    | stroopwafel   | 5 of 5       |
    | signet        | 76 of 83     |
    | bb-mcp-server | 50 of 55     |

    How many of those differ in effects between arities isn't measurable until effects are per arity.
  - **Signatures pair with it (O11):** with both stored per arity, "this arity is pure and takes these types" becomes one answer. That's the information a caller needs to stay pure.
  - **Open:**
    - ~~Whether to add it in M3, after S4 scoring, or later.~~ _Decided 2026-12-19 (Frank):_ M3, now.
    - ~~Whether S4 should ask for labels per arity on multi-arity vars.~~ _Decided 2026-12-19 (Frank):_ no; labels stay per var. Only 3 vars have arities that differ, and per-var labels still measure what S4 measures.
    - ~~How to handle `apply` (unknown arity: use the union).~~ Resolved: clj-kondo reports `(apply f xs)` as a reference without arity, so it reaches the union with no special case. `(map f xs ys)` reports arity 2, which is correct.
  - _Implemented 2026-12-19 (M3):_
    - **Attribution:** each usage, interop call and `:unknown/param` hit inside an arity body records `:…/from-arity` (param count, -1 = varargs), from the body spans edamame gives.
    - **Nodes:** effects get `[:arity fqn lang k]` nodes for multi-arity vars, and the `[:var …]` node is their union.
    - **Calls:** a call goes to the matching fixed arity, or the variadic one when it has enough arguments; anything else goes to the union.
    - **Inheritance:** each arity node inherits what sits on the var node outside the arity bodies. That covers protocol implementations, which attach to the method's var, and any usage that couldn't be placed. Without it, callers of a multi-arity protocol method looked pure (a false pure, caught by the three-repo comparison, now a regression test).
    - **Declarations:** effects declared on the var apply to every arity.
    - **Output:** `effects` returns `:arities {k {:effects :views :why}}`, and why-chains name arities as `fqn:k` (`fqn:&` for varargs).
  - _Measured 2026-12-19:_ against the per-var model on the three repos' commit snapshots, no var's effects grew, so the change is sound. But the precision gain is small here:
    - Only 3 of 104 multi-arity non-test vars have arities with different effects, all in signet: `signet.ssh/load-keypair` (only the 0-arity reads state), `signet.chain/close`, and `signet.vault/register-vault!` (2-arity `#{:state/write}` vs a long list for the 1-arity).
    - None has a pure arity behind an impure union, and no caller's effect set changes.
    - The reason: a shorter arity calls the full one, so it carries all of the full arity's effects plus whatever its defaults add, and in these repos the defaults are almost always constants.

    The payoff comes in code that fills defaults from the clock, config or a store, which is exactly the pattern O10's purity guidance asks authors to make explicit.

- **O13. Learning from SpannerCG (raised 2026-12-19, Frank).** Google's open-source code graph for agents (Spanner-backed, 26 languages, no Clojure) is compared in `docs/design/prior-art.md`, which also compares clojure-lsp and tree-sitter (no tree-sitter in stage 1: syntactic only, as found in mcp-nrepl-joyride in 2025). clojure-lsp suggests an A/B arm A2, baseline + clojure-lsp CLI, and reusing its classpath analysis for M4b. Its main bet is one composite tool by default, `explore`: verbatim Read-format source + call paths + blast radius in one budgeted call; the fine-grained tools are hidden. That challenges our §8 operation set. Proposed:
  - an `explore` operation, plus an A/B arm B4 "explore only" (O9);
  - Read-format source output;
  - per-result staleness;
  - anti-pattern guidance in the skill text;
  - provenance on usages;
  - tests reached through callers in `impact`;
  - unresolved-reference stats.

  Later: Clojure dispatch synthesizers (registries, routes, re-frame, Integrant), natural-language search. Open: which of these go into stage 1.

- **O14. Var summaries: what a function does, in context (raised 2026-12-19, Frank).** A plain-language explanation of a var version, written for humans and agents. It describes what the function does as its callers use it, what it relies on, and what its effects mean, not only its own body. Neither SpannerCG nor clojure-lsp has this.
  - **Two layers:**
    1. **Fact card (deterministic, no model):** signature per arity (O11), docstring, effects with their why-chains (§7), callers (count, top namespaces), callees, the tests that reach it, and the namespace's role. This is assembled from stored facts at query time and is always current.
    2. **Written summary:** a few sentences from an agent or a local model, given the source plus the fact card plus the summaries of its callees.
  - **Bottom-up generation:** summarize callees before callers, in the SCC order effect propagation already computes (§7.4). Each summary then builds on its dependencies' summaries rather than their full source, which keeps the prompt small. Mutually recursive groups are summarized together.
  - **Storage and staleness:** a summary is graph-only data, like annotations (§6.3). It's pinned to the var's hash and records the hashes of the callee summaries it used. It goes stale when the var's code changes, and is marked "context changed" when a callee's summary changes.
  - **Who writes them:** any agent that reads a var can leave or refresh a summary as it works, which is the concurrent write model in action. A batch job can backfill with a local model (oMLX), cheapest first: public and most-called vars.
  - **Uses:**
    - `def`, `explore` and `ns` show the summary next to the source, so an agent may not need the source at all (an S5 token lever).
    - Humans browse a namespace as prose.
    - Comparing the summaries of two var versions explains a change.
  - **Risks:**
    - A wrong summary misleads with authority. Mitigations: show provenance (model, date, inputs); never show a stale summary as current; let S4-style spot checks by Frank measure accuracy.
    - Generation costs tokens, which counts against the A/B's savings unless it's done offline or reused across many sessions.
  - **Open:**
    - ~~Fact cards in M5 alongside `explore`, and written summaries in a later milestone?~~ _Decided 2026-12-19 (Frank):_ fact cards in M5 (shown by `def`, `explore` and `ns`); written summaries in a later milestone.
    - Which model writes the backfill?
    - Should the A/B get a variant with summaries shown?

## 12. Instructions for reviewers (other LLMs)

Please be critical. In particular:

1. **Cut scope.** What in stage 1 is unnecessary for G1–G4? Earlier reviews of a sibling design only added features, and that project stalled.
2. **Attack the effect analysis (§7).** Where will it say "pure" when the function isn't? What Clojure idioms break the propagation rules? Is the effect vocabulary right?
3. **Challenge the success criteria (§9).** Are the targets meaningful, measurable and set at the right level? Is the A/B design (S5) sound, and what would confound it?
4. **Name prior art** for Clojure specifically that this duplicates (clojure-lsp features, existing MCP servers, purity analyzers) and say what it would take to build on it instead.
5. **Answer the open questions (§11)** where you have a grounded opinion. Say how confident you are and why.

Please don't propose UI, cloud deployment or multi-user features.
