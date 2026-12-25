# clj-codegraph: spike notes

Running log of findings, measurements and surprises. Feeds the next design iteration.

---

## Stage 0 summary (report back, 2026-12-19)

- **O2 (how the daemon reaches Datalevin):** JVM daemon with Datalevin in-process (decided; see Decisions). Agent queries are fast either way; the 24×7 multi-client goal decided it.
- **O3 (clj-kondo invocation):** clj-kondo as an in-process library in the JVM daemon: about 13 ms per file and 165 ms per repo warm, 3× faster than the binary. Always pass a config dir (cache-dir bug) and override `:cljc :features`.
- **S2 feasibility (≤ 1 s freshness):** yes. Per-file analysis (13 ms) plus a re-index transaction (15–25 ms) plus effect propagation over a whole repo (well under 1 s in bb, milliseconds in the JVM once the graph is in memory).
- **G2 feasibility (effects):** yes on `bb-mcp-server`: no false pure in 35 checked vars, 2% unknown-only. Remaining errors are over-approximations (S0.3).
- **O7 (recursive queries):** BFS in Clojure; Datalevin recursive rules blew up (S0.1).
- **Design updates made during stage 0:** JVM daemon (§5, §6.2), write model for concurrent writers (§6.3), `:unknown/param` rule (§7.3), value-def and script-namespace rules (§6, §7.3).
- ~~**Needs Frank:** the var-identity question and the tx-log question under Open questions; review of the S0.4 task list in `baseline-tasks.md` (its own Open questions).~~ All resolved 2026-12-19 (see Decisions here and in `baseline-tasks.md`). Remaining: Frank's go for stage 1 (M1).

---

## Environment (2026-12-19)

- macOS arm64, bb v1.13.232, clj-kondo v2026.12.07, Clojure CLI 1.12.8.1686, OpenJDK 25.0.3.
- Test repos present under `~/Development/`: `bb-mcp-server`, `signet`, `stroopwafel`.
- Spike scripts live in `spikes/` (throwaway, not part of `src/`).

## S0.1 Datalevin setup and concurrency

### Versions

- Latest Datalevin release: **1.2.13** (2026-12-16). The pod registry has manifests up to 1.2.13, including `macos-aarch64`. The pod no longer lags releases.
- `(pods/load-pod 'huahaiy/datalevin "1.2.13")` works; load takes about 11 ms once cached.
- The registry download also provides the `dtlv` binary (`~/.babashka/pods/repository/huahaiy/datalevin/1.2.13/mac_os_x/aarch64/dtlv`).

### Pod basics (embedded)

- transact, `q`, `pull` with nested refs and full-text search (`:db/fulltext true` + `fulltext` fn in `q`) all work through the pod.
- The pod exports `create-snapshot!`, `list-snapshots`, `open-tx-log`, `txlog-watermarks` and `gc-txlog-segments!`. **Surprise:** Datalevin 1.2 seems to have a transaction log and snapshots. That contradicts the O2 note ("doesn't keep transaction history"). Not yet checked whether it gives as-of queries; it may simplify §6.1.

### `dtlv serv`

- `--host` defaults to **127.0.0.1**. Verified with `lsof`: `TCP 127.0.0.1:18898 (LISTEN)`.
- RBAC is not in the pod. It's done with `dtlv exec` and `datalevin.client` (`create-user`, `create-role`, `grant-permission`, `assign-role`).
- Pod `get-conn` on `dtlv://user:pass@127.0.0.1:port/db` works for query and transact.
- A view-only user (`:datalevin.server/view` on the database) can query; transact fails with "Don't have permission to alter the database"; a wrong password fails to authenticate. Errors arrive as normal exceptions in bb.

### Pod problems found

- **`with-transaction` macro hygiene bug:** it expands to an unqualified `open-transact`, so it fails with "Unable to resolve symbol" unless `open-transact close-transact abort-transact` are referred into the calling ns.
- **`with-transaction` against a server fails through the pod:** `ClassCastException: datalevin.remote.DatalogStore cannot be cast to datalevin.storage.Store`, and the bb process then hung until killed. So option (4) (`dtlv serv` through the pod) can't do the §6.2 optimistic-concurrency check.
- **`with-transaction` on an embedded pod db works** (with the refer workaround): a compare-and-set write succeeds, and a stale one sees the conflict and aborts.
- The transact report through the pod (remote) has empty `:tx-data`; `:tempids` is populated.

- Transaction functions through the pod failed in every form tried: `:db.fn/call` with a `defpodfn` value ("Expected number or lookup ref"), with a plain fn ("Not supported: class sci.impl.fns…"), and stored as `:db/fn` ("expected … fn? value"). `defpodfn` has the same macro hygiene bug (needs `pod-fn` referred), and it returns a value rather than defining a var. Not needed by the design: `with-transaction` on an embedded db covers read-check-write.
- Aggregates, `datoms` and `index-range` work through the pod. `entity` returns a plain map (no lazy navigation), as expected.

### Transaction log check (2026-12-19)

- Datalevin 1.2's "tx log" is its **write-ahead log** (`doc/wal.md`): records with `:lsn`, `:tx-time`, `:tx-kind`, `:ops`, read in order with `open-tx-log`; `create-snapshot!`/`list-snapshots` manage `current`/`previous` LMDB snapshots for crash recovery and retention; `gc-txlog-segments!` deletes segments once snapshots, replicas and backups no longer need them.
- Checked through the pod with a WAL-enabled db: each record holds raw key-value operations with encoded byte-array keys (`[:put "datalevin/eav" 1 #bytes …]`), not datoms. Overwriting `:var/doc` from "v1" to "v2" deletes the old index entry (`:del-list`), so the database keeps no old values.
- **No as-of or history queries.** Reconstructing a past state would mean replaying low-level operations into a fresh database, only while segments survive GC. The explicit snapshots of design §6.1 stay.
- Useful for: replication (HA), monitoring (`txlog-watermarks`: committed vs durable LSN, commit wait times), and linking a daemon write record to its LSN.
- Also found: WAL mode supports **multi-process writes** (`{:wal? true :multi-process-writes? true}`) and gives concurrent writer threads sub-linear throughput gains. Design §6.2 updated; we keep one daemon as the only writer anyway.

### Daemon comparison: pod vs JVM

Setup (`spikes/s0_1/bench/`): the same `ops.cljc` (reader conditional `:bb` → pod, `:clj` → `datalevin.core`) and the same Unix-socket server (newline-delimited EDN, one thread per connection) run in a bb daemon and in a JVM daemon (`clojure -M:daemon`, `-Xmx8g`). The bb client measures round trips, so the numbers include socket + EDN + (for bb) the pod hop. Synthetic graph: 20k vars, 100k usages, **740k datoms**, fixed seed. Daemons ran one at a time. Each benchmark ran twice on a fresh db; run 2 is after JIT warm-up.

Latency in ms, p50 / p95, single client:

| Op                               | bb + pod, run 1 | bb + pod, run 2 | JVM, run 1  | JVM, run 2  |
| -------------------------------- | --------------- | --------------- | ----------- | ----------- |
| `callers` depth 1                | 0.24 / 0.50     | 0.38 / 0.48     | 1.13 / 2.18 | 0.38 / 0.74 |
| `callers` depth 3 (BFS)          | 0.67 / 3.02     | 0.95 / 3.34     | 2.43 / 7.54 | 0.96 / 2.63 |
| `def` with source (`pull '[*]`)  | 0.14 / 0.16     | 0.13 / 0.16     | 0.09 / 0.37 | 0.05 / 0.11 |
| `pull-many` 50 vars              | 0.36 / 0.39     | 0.34 / 0.38     | 0.17 / 0.33 | 0.11 / 0.15 |
| full-text (uncached, run 1 only) | 2.16 / 2.36     | n/a             | 2.05 / 3.98 | n/a         |
| impact, unbounded BFS            | 239 / 250       | 250 / 291       | 174 / 195   | 152 / 157   |
| bulk-load all 100k edges         | 355 / 454       | 397 / 491       | 83 / 183    | 83 / 93     |
| re-index one file (~200 usages)  | 20.5 / 24.6     | 14.8 / 16.0     | 22.9 / 101  | 12.6 / 15.4 |
| 10k-datom transaction            | 23.3 / 25.3     | 25.7 / 30.0     | 11.8 / 13.1 | 11.2 / 11.9 |

3 parallel clients (run 2, read mix, p50 / p95):

| Op                | bb + pod    | JVM         |
| ----------------- | ----------- | ----------- |
| `callers` depth 1 | 0.65 / 1.19 | 0.47 / 1.01 |
| `callers` depth 3 | 2.27 / 9.36 | 1.12 / 3.84 |
| `def`             | 0.16 / 0.49 | 0.06 / 0.15 |
| `pull-many` 50    | 0.69 / 0.94 | 0.12 / 0.20 |

Other numbers:

| Measure                            | bb + pod                  | JVM                    |
| ---------------------------------- | ------------------------- | ---------------------- |
| Bulk load 52.5k datoms             | 95 ms                     | 63 ms                  |
| Bulk load 740k datoms              | 1.5 s                     | 0.74 s                 |
| Daemon startup                     | pod load ~11 ms           | ~3 s (deps cached)     |
| RSS after benchmark                | 82 MB (bb) + 612 MB (pod) | 1.66 GB (untuned heap) |
| One-shot CLI call (bb, end to end) | ~20 ms                    | ~20 ms                 |

Reading the numbers:

- **Interactive queries are fast on both.** Every agent-facing query is under 10 ms at p95, and a full CLI call costs about 20 ms, dominated by bb startup. The pod hop doesn't matter for G1.
- **The pod costs show up in bulk transfer and under parallel load.** Loading all edges is 4–5× slower (≈400 vs ≈85 ms), because 100k tuples cross the pod's stdin/stdout. Even a cached query result pays that, since the cache is inside the pod. 10k-datom transactions are about 2× slower. With 3 clients the pod's latency roughly doubles (it serializes requests); the JVM's doesn't.
- **S2 (≤ 1 s freshness) is feasible on both**, judging by the parts measured: re-index one file ≈ 15–25 ms, plus an edge reload (≈ 0.4 s pod, ≈ 0.09 s JVM), plus the fixpoint. The pod leaves less headroom. Better on either runtime: keep the edge graph in daemon memory and patch it per file instead of reloading it.
- **O7, recursive rules: don't use them for transitive callers.** On the 740k-datom graph, the recursive `caller` rule ran for about 4¾ minutes and then the pod died (`OutOfMemoryError: heap address space is exhausted`). On the 52.5k graph it took 3.5 s through the pod and 5.9 s on the JVM, against 15–20 ms for BFS, with the same results. So the cost is in Datalevin's rule engine, not the pod: it appears to evaluate the whole recursive relation even when `?t` is bound. Use per-level BFS in Clojure.
- Caveat: the synthetic graph is unrealistically connected (1,484 of 1,500 vars reach a hub, so there's one giant SCC). Impact and BFS numbers are a worst case; real repos should do better.
- Benchmark pitfall: Datalevin has a query result cache. The first pass cycled 50 inputs and showed inflated numbers. Every measured call now uses distinct inputs, and the edge query takes a dummy varying input.

### O2 recommendation (for Frank to decide)

_Superseded 2026-12-19: this recommendation assumed a local tool with few clients. With the 24×7 multi-client goal, the decision is the JVM daemon; see Decisions._

The data doesn't force the JVM. **Option (1), bb + pod, meets G1 and S2 on these numbers.** The JVM is 2–5× faster on bulk operations and scales with parallel clients, but costs about 2.4× the memory, about 3 s of startup and a non-bb daemon. The pod's real liabilities are API ones (macro hygiene bugs, no transaction functions, no remote `with-transaction`), and the design can avoid all of them. Suggestion: start with (1) and keep the query layer in `.cljc` as this spike does, so moving to (3) later is a deployment change rather than a rewrite. Revisit if parallel agent load or bulk propagation becomes the bottleneck.

## S0.2 clj-kondo analysis inventory

Scripts in `spikes/s0_2/` (`inventory.clj`, `probe*.clj`, `timing.clj`, `realstats.clj`, `jvm/`), a fixture project with one case per question in `spikes/s0_2/fixtures/`, and trimmed samples per key in `docs/design/samples/` (from signet, paths shown as `<repo>`). clj-kondo v2026.12.07 (binary, JVM library and pod are all the same version).

### Keys and sizes

All analysis options on (`:locals :keywords :arglists :protocol-impls :java-class-* :java-member-definitions :instance-invocations :symbols :context`, `:var-definitions {:shallow false :meta true}`, `:namespace-definitions {:meta true}`).

| Key                        | stroopwafel | signet | bb-mcp-server |
| -------------------------- | ----------- | ------ | ------------- |
| `:var-definitions`         | 62          | 880    | 870           |
| `:var-usages`              | 898         | 12389  | 12286         |
| `:namespace-definitions`   | 3           | 40     | 67            |
| `:namespace-usages`        | 4           | 191    | 267           |
| `:locals`                  | 445         | 3541   | 2816          |
| `:local-usages`            | 798         | 6772   | 5594          |
| `:keywords`                | 587         | 4423   | 6770          |
| `:protocol-impls`          | 0           | 61     | 29            |
| `:java-class-usages`       | 2           | 505    | 529           |
| `:instance-invocations`    | 1           | 222    | 233           |
| `:symbols`                 | 5           | 27     | 6             |
| `:java-class-definitions`  | 0           | 0      | 0             |
| `:java-member-definitions` | 0           | 0      | 0             |

Fields worth knowing (full field lists in the samples):
- `:var-usages`: `:from` (ns), `:from-var`, `:to` (resolved target ns), `:name`, `:arity`, `:row :col :end-row :end-col` (whole form) and `:name-row :name-col …` (the symbol), `:lang` (only in `.cljc`), `:macro`, `:private`, `:deprecated`, `:fixed-arities`, `:varargs-min-arity`, `:alias`, `:refer`, `:defmethod`, `:dispatch-val-str`, `:context` (only `clojure.test` `testing` strings).
- `:var-definitions`: `:ns :name :defined-by :defined-by->lint-as`, spans, `:fixed-arities :varargs-min-arity :arglist-strs :doc :private :macro :test :deprecated :protocol-ns :protocol-name :meta :lang`.
- `:protocol-impls`: `:protocol-ns :protocol-name :method-name :impl-ns :defined-by` and the impl's span.

### Answers

- **Call vs non-call reference.** A var-usage with `:arity` is a call; without `:arity` it's a reference (passed as a value, `(def f-alias helper)`, map values, `:refer` in the ns form). `:defmethod true` marks a `defmethod`. For arguments to higher-order core functions clj-kondo knows (`map`, `swap!`, …), it emits **both** a reference and a synthesized call with the arity it will be called with (`(map str/upper-case xs)` → ref + call arity 1). De-duplicate by position.
- **Call position for locals: yes, indirectly.** For a local in call position, the local-usage's `:col/:end-col` span the whole call form while `:name-col/:name-end-col` span the symbol: `(g x)` gives col 29–34, name-col 30–31. In value position the two spans are equal. So `:unknown/param` detection needs no edamame walk for direct calls. It **misses** a local called via threading (`(-> x inc g)` looks like value position) and a local passed to a higher-order fn (`(map g xs)`, `(apply f xs)`), which also gets called. Rule for §7.3: a parameter in call position, **or** passed as an argument to a known higher-order fn or to any unresolved/unknown fn, adds `:unknown/param`. Real repos: 6 / 181 / 17 call-position local usages (stroopwafel / signet / bb-mcp-server).
- **Usages inside unknown macros.** An unresolved or unknown macro call is analyzed as a function call. Calls in its body are recorded with the right `:from-var`. Its binding symbols show up as bogus usages with `:to :clj-kondo/unknown-namespace` (plus an unresolved-symbol finding). Filter those; 0 / 85 / 30 in the repos. A project macro (`defmacro` in the same code) is flagged `:macro true` and its arguments are analyzed the same way.
- **`comment` forms** are invisible as such: their contents are reported exactly like real top-level calls (no `:from-var`, no marker). Separating load-time effects from `comment` needs top-level form spans from edamame (keep edamame for that and for `:var/source`).
- **`.cljc` reader conditionals.** Every var and usage gets one entry per `:lang`; a branch-only usage appears under its `:lang` only (`slurp` `:clj`, `js/Date.now` `:cljs` with no `:to`). Per-lang effects are directly feasible.
- **Attribution gaps: no `:from-var`** on usages in `defmethod` bodies, `defrecord`/`deftype`/`extend-protocol`/`reify` impl bodies, `comment` and other top-level forms; 62 / 1,355 / 1,952 usages in the repos. Interop entries (`:instance-invocations`, `:java-class-usages`) never have `:from-var`, and `:instance-invocations` has no class. **Attribute by span containment:** `protocol-impls` and `var-definitions` carry spans; for `defmethod` bodies take the form span from edamame. Not a second resolver, just a position join.
- **82 usages in signet have no position** (`:row` missing): code clj-kondo generates when expanding built-in macros (e.g. `some->` in tests). They keep `:from-var`, so they count for effects.

### Which facts depend on other files (§6.1 caveat)

- File-local: `:to` resolution through explicit aliases and `:refer [..]`, `:arity`, `:from-var`, spans, locals.
- From other namespaces: `:fixed-arities`, `:varargs-min-arity`, `:macro`, `:private`, `:deprecated` on usages are copied from the target's definition, so they're absent when the target file isn't in the same run or the cache. Don't store them on usages; join them from the target `var-definition` at query time.
- `:refer :all` is resolved only when the referred namespace is in the same run (`:to fx.util` with both files, no usage at all when the file was analyzed alone with an empty cache). Rare in practice, but it makes such usages snapshot-level.

### Timing (macOS arm64)

| Run                                  | stroopwafel | signet  | bb-mcp-server |
| ------------------------------------ | ----------- | ------- | ------------- |
| Binary, full repo, no cache          | 64 ms       | 477 ms  | 477 ms        |
| Binary, full repo, warm cache        | 65 ms       | 471 ms  | 487 ms        |
| Binary, one file (~700–900 lines)    | 55 ms       | 40 ms   | 41 ms         |
| JVM library, full repo, cold JIT     | n/a         | 661 ms  | 598 ms        |
| JVM library, full repo, warm (p50)   | n/a         | 175 ms  | 165 ms        |
| JVM library, one file, warm (p50)    | n/a         | 13 ms   | 13 ms         |

- The cache doesn't speed anything up. It carries cross-namespace knowledge (target arities etc.), not skipped work.
- Per-file re-analysis (13 ms in-process) plus a re-index transaction (15–25 ms, S0.1) is well inside S2's 1 s. A full cold index of these repos takes well under a second, so S3 (≤ 15 s) has plenty of room.

### O3 answer

**clj-kondo as an in-process library in the JVM daemon** (`clj-kondo.core/run!`). It's about 3× faster than the binary once warm, avoids a process per file, and returns the analysis as data with no EDN round trip. The pod wasn't measured: with a JVM daemon it would only add a hop. The binary stays useful for bb-side scripts.

### clj-kondo surprises

- **`--cache-dir` crashes** (`NullPointerException` in `clj-kondo.impl.cache/skip-write?`) when no config dir is found. Passing an explicit `--config-dir` (the project's `.clj-kondo` or an empty one) avoids it. Worth reporting upstream. The JVM library behaves the same (`k/run!` with `:cache-dir` and no `:config-dir`: "Cannot invoke java.io.File.toPath() because config_dir is null"); with any `:config-dir`, or `:cache false`, it works. **Not a blocker:** the indexer always passes a config dir (project config plus our overrides), and it may not need the cache at all, since target attributes are joined from the database at query time.
- **A project's own config changes the analysis.** signet sets `:cljc {:features #{:clj}}`; with it, its 231 `:cljs` var definitions disappear. The indexer must load the project config (it needs `:lint-as` and hooks to understand the project's macros) but override `:cljc :features` and the analysis options itself.
- **Don't let clj-kondo write into indexed repos.** By default it writes its cache into the repo's `.clj-kondo/.cache`. Always pass `--cache false` or a cache dir outside the repo.

## S0.3 Effect propagation prototype

Scripts in `spikes/s0_3/`: `effects.clj` (pipeline), `effects-seed.edn` (seed table), `handcheck.clj` (20-var sample with source and why-chains), `audit.clj` (false-pure audit). Target: `bb-mcp-server` (`src scripts test`), 815 vars, 598 outside test namespaces.

### What the prototype does

1. clj-kondo analysis (S0.2 config, project config dir, `:clj` only) plus edamame top-level forms per file.
2. **Attribution** of every usage, interop call and local usage to a node: `:from-var` when present, otherwise by span containment: protocol impl span → protocol method var; var-definition span → var; edamame top-level form → `defmethod` (to the multimethod var), `comment` (dropped), anything else → the namespace's load node.
3. **Local effects** from the seed table (FQN entries, namespace-wide entries with pure exceptions, pure namespaces, static interop, instance methods by name), edges for `:call` and `:ref` usages of project vars (macros skipped), and `:unknown/param` per design §7.3 (rules 1/6 from clj-kondo spans, 2/3a/7 from an edamame walk).
4. **Propagation:** Tarjan SCCs, reverse topological union, one witness per effect; why-chains follow witnesses.

The whole pipeline (clj-kondo binary, edamame, propagation) runs in **0.9 s** in bb for the repo. Largest SCC: 2 vars.

### Results (non-test vars, after the fixes below)

| View                              | Vars | Share |
| --------------------------------- | ---- | ----- |
| `:pure`                           | 231  | 39%   |
| `:pure-modulo-logging`            | 49   | 8%    |
| `:impure`                         | 306  | 51%   |
| `:unknown` (only unknown effects) | 12   | 2%    |

Effect counts: `:state/read` 168, `:io/fs` 150, `:io/console` 149, `:state/write` 115, `:io/log` 103, `:io/process` 101, `:unknown/external` 81, `:io/net` 78, `:nondet` 71, `:unknown/param` 66, `:unknown/java` 50, `:eval` 44, `:concurrency` 21, `:state/define` 15.

### Hand-check (20 random vars) and false-pure audit

- **No false "pure" found.** The 20-var sample had none, and an audit of all 235 pure vars for effect-suggesting tokens (`@`, `!` calls, interop, `System/`, `binding`, `future`, `slurp`, `println`, …) flagged 15, all genuinely pure (tokens in strings or docstrings, pure Base64 interop, local builder mutation inside a returned `reify`, value defs).
- First pass: 15 of 20 effect sets exactly right. After fixing the first three causes below: 18 of 20, with the remaining two over-approximations (safe direction).

Mistakes by cause:

| # | Cause                                                                          | Scope in repo                                        | Direction                   | Status                    |
| - | ------------------------------------------------------------------------------ | ---------------------------------------------------- | --------------------------- | ------------------------- |
| 1 | **Value `def` init effects leak to every referencing var** (`(def db (create-db …))` runs once at load) | 32 of 129 value defs had effects       | over-approximation          | fixed: init → ns load node |
| 2 | **ns-less scripts collide as `user/x`**                                         | 5 FQNs defined in more than one file                 | wrong witnesses, merged sets | fixed: `script.<file>` pseudo-ns |
| 3 | Threading rule flagged `cond->` *tests* (prototype bug)                          | 18 vars locally, 36 more by inheritance              | over-approximation          | fixed                     |
| 4 | **Latent effects of returned or stored inline fns** attributed to the enclosing var (`(defn make-ctx [] {:send! (fn [m] (println m))})`) | e.g. `stderr-appender`, `make-stdio-ctx` | over-approximation | open |
| 5 | **Instance methods have no class** in clj-kondo (`.get` on `Optional` vs `Future`) | 50 vars with `:unknown/java`; `.get` the top witness | over-approximation (unknown) | open                 |
| 6 | A set or keyword used as a predicate counts as a called local (`(remove loaded xs)`) | 2 vars                                          | over-approximation          | open (easy: track set/keyword-bound locals) |

Not observed in this repo: missed interop, macro blindness (the project defines 2 macros), `binding`-based effects.

### Where `:unknown/param` comes from (66 vars)

| Origin                                                                                     | Vars | Verdict                                                     |
| ------------------------------------------------------------------------------------------ | ---- | ----------------------------------------------------------- |
| Runtime dispatch: handler registry (`route-request`), module lifecycle `((:stop module))`, callbacks, option fns, `requiring-resolve` | ~47 | correct: only knowable at runtime |
| User higher-order fns called with inline fns (`with-connection`, `retry-with-backoff`)      | 15   | correct; the deferred call-site refinement (§7.3) would clear these |
| Set used as predicate (cause 6)                                                             | 2    | over-approximation                                          |

Only 13 vars have a local `:unknown/param`; 53 inherit it. **No var has `:unknown/param` as its only unknown and no known effect**, so for this repo the refinement wouldn't change any var's view, just tidy the effect sets. That supports deferring it. The runtime-dispatch cases are where `effects.edn` declarations (or, later, REPL-observed effects) would help.

### G2 feasibility

Feasible. On a real bb codebase, propagation gives plausible effect sets with readable why-chains in under a second, no false pure in the checked set, and an unknown-only share of 2% (S4 target ≤ 20%). The real risks are over-approximations (causes 4–6), which make code look less pure than it is, not more. Caveats: one repo, a hand-written seed table tuned to that repo's dependencies, and 20 + 15 hand-checked vars; S4's ~100 labeled vars are the real test.

### Design changes suggested by S0.3

- **Value defs:** effects of a non-fn `def`/`defonce` init are load-time effects of the namespace; referencing the var is pure (design §7.3 / §7.4).
- **Script identity:** files without an `ns` form get a pseudo-namespace from their path (design §6, Var identity).
- **Latent fn effects (cause 4):** options are (a) keep the over-approximation, (b) attribute inline fns that escape (returned, stored in a map) to a latent pseudo-node that only callers who invoke the result inherit. (a) for stage 1.
- **Instance-method classes (cause 5):** in the JVM daemon, type hints and simple local inference could supply classes; otherwise keep the name-based allow-list.

## M1 Indexer (2026-12-19)

Code in `src/clj_codegraph/` (JVM): `git` (snapshot entries, batched blob reads), `analyze` (clj-kondo library + edamame, files copied to a temp dir), `normalize` (entities per file version), `store` (schema, single committer, put-if-absent, snapshots, provenance), `index` (orchestration, job logging), `telemetry` (Trove + Timbre + EDN event log), `cli` (M1 command line: `index`, `stats`, `snapshots`, `show`, `callers`). Tests in `test/` against a fixture repo (39 assertions). Acceptance helpers in `spikes/m1/acceptance.clj`.

### Acceptance

- **Full index of the 3 repos without errors**: commit and worktree snapshots of stroopwafel, signet and bb-mcp-server; 0 parse errors, 0 failed jobs. Test repos unchanged afterwards (`git status`).

| Repo          | Files | Var versions | Usages | Cold index (commit) | Worktree after commit |
| ------------- | ----- | ------------ | ------ | ------------------- | --------------------- |
| stroopwafel   | 7     | 215          | 2,461  | 1.3 s               | 42 ms, 0 analyzed     |
| signet        | 42    | 1,149        | 14,631 | 2.9 s               | 45 ms, 0 analyzed     |
| bb-mcp-server | 305   | 3,357        | 40,100 | 6.4 s               | 66 ms, 0 analyzed     |

  Cold times include JVM and JIT warm-up in a fresh process each; analysis and commit are about half each. S3 (≤ 15 s for the largest repo) holds.
- **Spot check of 10 random var versions**: 10/10 correct. For each, the stored source equals the blob text at the stored span; kind, arities, private/macro/value-def flags and docstrings checked by reading. Caller lists for 3 vars (`calculate.engine/invert-rate`, `mcp-nrepl.state.messages/enqueue-message-internal!`, `signet.vault/destroy-temp!`) match the source exactly: for `destroy-temp!`, 24 indexed call sites, and all 9 extra `git grep` hits are docstrings (8) or a `declare` (1).

### Content addressing works across commits

Indexing 7 older signet commits: commits 2–16 back changed no Clojure file and took about 130 ms each with nothing analyzed; 32–96 back re-analyzed only the 14–22 changed files. 13 snapshots share 407 file versions.

### Snapshot-scoped queries (the M1 measurement from design §6.5)

13 snapshots, query cache off (`datalog-index-cache-limit` 0; S0.1's cache pitfall showed up again), 8 signet FQNs per measurement:

| Query                                      | p50 per FQN |
| ------------------------------------------ | ----------- |
| Usages of a FQN, unscoped (mixes versions) | 0.11 ms     |
| Callers, snapshot join inside the query    | 1.2 ms      |
| Callers, file-version set passed as input  | 2.1 ms      |
| Resolve a FQN in a snapshot (+ pull)       | 0.43 ms     |

Scoping costs about 10× the bare lookup but stays around 1 ms. The join inside the query beats passing the set. The join visits a usage's entries in every snapshot that shares the file version, so it grows with the number of snapshots; the M4 daemon can keep each snapshot's file-version set in memory and filter unscoped results instead, near the 0.1 ms floor.

### Decisions and findings during M1

- **Keys are encoded strings** (`blob|fqn|lang`, `blob@path` for ns-less files), not tuples: simple, unique, and lookups go through `:var/fqn` anyway. Revisit only if key size matters.
- **Dot-directories are excluded** from indexing: bb-mcp-server's untracked `.clj-kondo/imports/**/hooks/*.clj` are clj-kondo hook code, not project source.
- **`(def f other-fn)` and `(def f (partial …))` count like `defn`** (design §7.3): edamame marks fn-like `def` initializers, since clj-kondo reports no arity for them.
- **Every job leaves a record**, also when the snapshot already exists; failed jobs log `::job-failed` with the error.
- **Limitation:** a commit snapshot is analyzed with the worktree's `.clj-kondo` config (lint-as, hooks), not the config at that commit.
- **Limitation:** bb-mcp-server's snapshot holds vendored modules whose FQNs can repeat within one snapshot. Resolving those needs classpath roots (M4b); `resolve-var` returns all matches for now.

## M2 Query core and CLI (2026-12-19)

Code: `src/clj_codegraph/query.clj` (named operations), `server.clj` (minimal read-only query server on a Unix socket; it also runs `index` so it stays the only process opening the database), `bin/cg` (bb client). The index now also stores namespace dependencies (`:nsdep/*`: from, to, alias), needed for `ns`, `ns-deps` and alias resolution. Tests: 70 assertions (fixture repo). S1 script: `spikes/m2/s1.clj`.

### Operations

- `def`, `source`, `callers` (depth 1: use sites with file:line, owner kind, langs, counts by ns; depth > 1: transitive calling vars with depth and the var they reach it through), `callees` (internal by default, `--external` adds library targets), `ns` (doc, requires with aliases, public vars), `ns-deps` (`--direction out|in`), `find` (name substring, then docstring full-text), `q` (read-only Datalog).
- Every operation is scoped to a snapshot: by default the live worktree snapshot of the git repo the client runs in, or `--snap`. Lists return `{:total :offset :limit :items}`.
- Name resolution accepts a FQN, an alias-qualified name (`key/kid --ns signet.sign`), or an unqualified name (own var, then how that file resolved it, then `clojure.core`; without context, a unique match or `:candidates`).
- `q` safety: queries are read with the EDN reader (no `#=` read-eval), and every function call in `:where` must be on an allow-list; Datalevin would otherwise call any qualified function (`clojure.java.shell/sh`, `slurp`). Queries declaring `:in $ % ?snap` get the provided rule `(in-snapshot ?snap ?fv)` and the current snapshot id.
- The server logs every request (`:req-id`, op, ms, total) and puts a 10 s timeout on queries.

### S1 acceptance: callers vs clojure-lsp references

clojure-lsp 2026.10.15 `references`, run on `git archive` exports in the scratchpad (it writes a `.lsp` cache), compared within clojure-lsp's source paths (`src`, `test`, and for bb-mcp-server `scripts`, `resources`; vendored `modules/` excluded), by (file, line), definitions excluded. Vars defined twice in a snapshot are left out of sampling.

| Sample (50 vars each) | clojure-lsp refs | ours | matched | recall | precision | exact-match vars |
| --------------------- | ---------------- | ---- | ------- | ------ | --------- | ---------------- |
| seed 20261219         | 261              | 263  | 261     | 100%   | 99.2%     | 49 / 50          |
| seed 42               | 76               | 73   | 73      | 96.1%  | 100%      | 47 / 50          |
| both (100 vars)       | 337              | 336  | 334     | 99.1%  | 99.4%     | 96 / 100         |

**S1 target met (≥ 98% each).** Every remaining difference was checked in the source, and none is a missed or invented use site:
- ours-only: 2 real calls of `loader/start-module!` in an ns-less bb script that aliases with a top-level `require`; clojure-lsp doesn't resolve those.
- clojure-lsp-only: a `defn` nested in a reader conditional (its own definition), a `declare`, and `(->MyRecord …)` which clojure-lsp also counts against the record type `MyRecord` (we attribute it to the constructor var `->MyRecord`).
- Caveat: clojure-lsp is built on clj-kondo, so it isn't a fully independent check; M1's `git grep` cross-check covers the same ground from another angle.

**Bug found by S1 and fixed:** merging a `.cljc` site's per-lang usages grouped by line, so two calls on one line (`(= (key/kid a) (key/kid b))`) collapsed into one. It cost 13 references on `signet.key/kid`. Now grouped by line and column; regression test added.

### Latency (end to end, bb client, signet worktree snapshot)

| Command                                            | ms  |
| -------------------------------------------------- | --- |
| `cg def signet.key/kid`                            | 58  |
| `cg callers signet.key/kid --limit 20` (117 sites) | 81  |
| `cg callers signet.key/kid --depth 3` (209 vars)   | 123 |
| `cg callees signet.sign/verify-edn --depth 3`      | 244 |
| `cg ns signet.vault`                               | 214 |
| `cg find vault`                                    | 94  |

About 20 ms of each is bb startup plus `git rev-parse`. Transitive callers went from 815 ms to 123 ms by querying a whole BFS level at once; `callees` and `ns` can get the same treatment if needed.

### Notes for M4 (daemon)

- The M2 server is deliberately minimal: no watcher, no write queue, no supervision, no per-snapshot cache. Each request recomputes the snapshot's file-version set.
- `index` through the server holds the committer for the whole run; M4's job queue should run analysis outside it (design §6.3).

## M3 Effects (2026-12-19 to 2026-12-20, done: report back)

Code: `src/clj_codegraph/effects.clj` (local effects, propagation, views, why-chains), `params.clj` (`:unknown/param` evidence, design §7.3 rules 1/2/3/6/7), `resources/effects-seed.edn` (seed table, ported from S0.3 unchanged), `query.clj` ops `effects` and `impact`, server cache. The index now also stores interop calls (`:interop/*`), `:unknown/param` evidence (`:param/*`) and `^{:effects …}` metadata (`:var/declared-effects`). Tests: 99 assertions. Labeling helper: `tools/s4/sheet.clj`.

### What M3 does

- **Local effects** per node `[:var fqn lang]` / `[:load ns lang]`: seed primitives (cljs.core looked up as clojure.core), static and instance interop (seed `:static`, `:pure-classes`, `:pure-methods`, `:method-effects`; otherwise `:unknown/java`), unresolved calls (`:unknown/external`), `:unknown/param` evidence, edges for `:call` and `:ref` usages of snapshot vars (macros skipped).
- **Attribution** extended: interop and param evidence have no `:from-var`, so ownership falls back to the innermost var-definition span; the defining macro itself (`defn` at the def's start) gets owner kind `:def` and is ignored.
- **Value defs** move to their namespace's load node; **declared effects** (`^{:effects #{…}}` metadata) replace a var's whole set and stop propagation through it; **`effects.edn`** in the repo root (`{fqn {:effects #{…} :hash "…"}}`) does the same, and an entry pinned to a hash that no longer matches the var is reported as `:stale-override` and not applied (design §6.5); an entry without a hash applies and is flagged `:unpinned-override`.
- **Propagation:** Tarjan SCCs + union, one witness per effect, why-chains per `:lang`.
- **Derived, not stored:** computed on demand per snapshot and cached in the server by snapshot id + `:snap/indexed-at`. A whole snapshot takes 28 ms (stroopwafel), 124 ms (signet), 235–382 ms (bb-mcp-server, 3,578 nodes). An `effects.edn` edit without a re-index isn't picked up yet (noted for M4's watcher).
- **`impact`**: transitive callers (to depth 50) grouped by namespace, with the test vars among them.

### Distribution (non-test, non-macro `:clj` vars, commit snapshots)

| Repo          | Vars  | Pure      | Pure modulo logging | Impure      | Unknown only |
| ------------- | ----- | --------- | ------------------- | ----------- | ------------ |
| stroopwafel   | 71    | 43 (61%)  | 0                   | 23 (32%)    | 5 (7%)       |
| signet        | 539   | 220 (41%) | 0                   | 219 (41%)   | 100 (19%)    |
| bb-mcp-server | 1,947 | 665 (34%) | 93 (5%)             | 1,153 (59%) | 36 (2%)      |

signet's unknown-only share sits just under S4's 20%. Its top sources: JDK crypto and byte interop (`System/arraycopy` 12, Base64 `withoutPadding` 8, `BigInteger.mod` 5, `MessageDigest`/`Cipher` calls), its sibling libraries `nacljc` and `cedn` (not indexed until M4b), and genuinely higher-order code (`with-material`). **The seed table was deliberately not tuned before labeling**, to avoid fitting it to the set it's scored on; M4b's dependency snapshots are the principled fix for the library part.

### S4 labeling sheet

`docs/design/s4-labeling.md`: 105 vars from the pinned commit snapshots: `signet.sign/verify-edn` (T6), all 21 vars of `bb-mcp-server.port-registry` (T8), plus 30 signet, 40 bb-mcp-server and 13 stroopwafel random non-test vars. Each entry: location, snapshot, var hash, inferred effects with why-chains, `- [ ] inferred is right`, `Label:`, `Notes:`, source. `bb tools/s4/sheet.clj score` computes false-pure rate, unknown-only share, per-effect agreement and the disagreement list (tested on a scratch copy).

- **Duplicate entry (found 2026-12-20, checking the first panel reply):** `build/install` is listed twice (#26 and #102). Both signet and stroopwafel define it in `build.clj`, and the sheet generator looked up picks by FQN alone, so stroopwafel's pick resolved to signet's var. No harm here: the two have the same body hash (`0a1c5a62370e`), so they are the same code, and ChatGPT gave both the same answer. Fixed: picks are keyed by repo and FQN, and `score` counts a repeated FQN once (104 vars). The sheet and packet are not regenerated, so the panel run isn't disturbed. Another case for the var-identity rule: a FQN is a name, not an identity.

### Purity survey (added to the S4 sheet)

After the `verify-edn` discussion (design O10) the sheet became a labeling *and* purity survey:

- a shade per var: pure, pure modulo logging, **read-only** (only `:state/read`/`:nondet`), impure, unknown; `:read-only` is also a derived view in `cg effects`;
- per non-pure var, "Purer by signature?" choices (pass time / randomness / state / config / resolved fns as values, replace a callback, split into pure core + convenience wrapper, not worth it), with the analysis's suggestion naming the *reader* var (where a split would go) and marking inherited effects;
- a convenience-cost summary: per repo, shares of each shade and the reader vars that account for the most read-only vars;
- `make` keeps labels, ticks and notes already in the sheet (tested); `score` adds shade shifts and purer-signature counts. The S4 unknown metric stays strict (only unknown effects).

Convenience cost on the pinned snapshots (non-test, non-macro vars):

| Repo          | Read-only | Top readers (read-only vars they account for)                                   |
| ------------- | --------- | ------------------------------------------------------------------------------- |
| stroopwafel   | 5 (7%)    | `stroopwafel.datalog/candidates` (5)                                            |
| signet        | 26 (5%)   | `signet.vault/public-key`, `lookup`, `shared-meta` (3 each)                     |
| bb-mcp-server | 211 (11%) | `mcp-http.session/get-session` (7), `http-core.util/current-time-ms` (6, clock) |

Read-only code is spread thin: no single reader accounts for more than 7 vars, so purifying signatures would be many small changes rather than a few big wins.

### Known gaps

- Constructor calls (`(FileOutputStream. f)`) aren't separable from type hints in clj-kondo's output, so they add no interop effect.
- Instance methods are judged by name only (no class), as in S0.3.
- Latent effects of returned or stored inline fns are attributed to the enclosing var (S0.3 cause 4).


### Type signatures (O11, 2026-12-19)

- Frank decided to capture as much type information as possible now and discuss its use later. Each var version gets `:var/sig`, an EDN value with each source kept apart:
  - `:inferred`: clj-kondo's per-arity `{:args … :ret …}`.
  - `:hints`.
  - `:pre-post`.
  - `:malli`: `:malli/schema` metadata or `(m/=> name schema)`.
  - `:arglists`.
- clj-kondo's analysis output has no types (it even drops `^String` from arglists), but its cache files store them per arity. The indexer now runs clj-kondo with `:cache true` and a cache dir inside its temp dir, then reads the transit files. The cache format is internal: the fixture test in `query_test.clj` (`signatures`) pins what we rely on.
- `--cache-dir` needs a config dir (S0.2), so when a project has none the indexer passes an empty one.
- Coverage, non-test functions with any type information, commit snapshots:

  | Repo          | Any type info     | With an inferred return type | Type hints |
  | ------------- | ----------------- | ---------------------------- | ---------- |
  | stroopwafel   | 58 of 71 (82%)    | 34                           |            |
  | bb-mcp-server | 841 of 2113 (40%) | 697                          | 11         |
  | signet        | 163 of 778 (21%)  | 78                           | 79         |

  Counts are per var version, so a `.cljc` var counts once per platform. signet is low because its functions mostly wrap crypto interop, where clj-kondo infers nothing. No Malli function schemas exist in the three repos; there is 1 `:pre`/`:post` map.
- Index time with the cache on: analyze phase 0.5 s (stroopwafel), 1.0 s (signet), 2.2 s (bb-mcp-server).
- Per-arity effects (O12): 131 of 143 multi-arity non-test functions have a shorter arity that calls the same var, the pattern where defaults are filled in before calling the full arity.


### Per-arity effects (O12, 2026-12-19)

- Implemented in M3: arity nodes, calls routed by argument count, the union on the var node, declared effects on every arity, and `:arities` in `effects` output. Design O12 has the details.
- **Surprise: a false pure in the first version.** Protocol impls attach to the protocol method's var node (owner kind `:impl`), not to an arity body. Callers of a multi-arity method (`code-browser.db.protocol/q`) were routed to its empty arity nodes, and 23 bb-mcp-server vars lost effects; 2 looked pure. Fix: arity nodes inherit their var node's own effects. Regression test: `fx.arity/read-it` in `effects_test`, which fails without the fix.
- **Result:**
  - Compared with the per-var model, no var's effects grew.
  - 3 of 104 multi-arity non-test vars have arities that differ, all in signet; none has a pure arity, and no caller changes.
  - The defaults in these repos are constants, so the shorter arities carry the same effects as the full ones.
- clj-kondo gives `(apply f xs)` no arity, so it goes to the union. `(map f xs ys)` gets arity 2.

### S4 result (2026-12-20)

Labels: 104 functions (the sheet's 105, `build/install` counted once). A blind panel answered all of them: ChatGPT, Gemini and swe voting, Qwen4 (local) observing. 88 were settled by the voters agreeing on real effects; Frank decided the other 16, partly through four definitions (D1 delays, D2 process observation, D3 locks, D3b thread control), and passed 3 spot checks of settled answers. Details: `s4-panel/results.md`.

| Measure                                     | Result          | Target  |
| ------------------------------------------- | --------------- | ------- |
| false pure                                  | 0 of 104 (0%)   | ≤ 2%    |
| unknown-only inferred                       | 12 of 104 (11.5%) | ≤ 20% |
| exact match                                 | 69 of 104 (66%) |         |
| real effects: precision                     | 113 of 118 (96%) |        |
| real effects: recall                        | 113 of 140 (81%) |        |
| functions missing a real effect             | 13              |         |
| ...of those, with no unknown flagged        | 0               |         |

Every missed real effect sits behind an unknown we do report, mostly `:unknown/param` for a callback whose installer is known (vault auto-lock hook, http-kit stop function) or a closure attributed to its definer. Exact matches are lower than precision suggests because the labels carry `unknown/*` effects that differ from ours.

What the panel changed in the analysis (all on 2026-12-20, each in Decisions): delays (D1), process observation as `:nondet` (D2), locks as no effect (D3), thread control as `:concurrency` (D3b), `tools.build` and reader seed entries, calls through a computed var as `:unknown/dispatch` (signet's backend facade had looked pure: the one false pure the panel found), and the analyzer version in file-version keys.

Follow-ups, not planned yet (Open questions): callbacks in keyword slots resolved closed-world; escape analysis and latent effects of returned closures; a nacljc seed block; Qwen4 as a local panel member (86% agreement with the voters, against their 99% with each other).

## M4 Daemon, watcher, job queue (2026-12-20, done: report back)

**Built** (branch `m1-indexer`):
- **Job queue** (`jobs.clj`): one worker thread, so the database sees one writer.
  - Jobs are de-duplicated by snapshot id: a queued job absorbs later submissions for the same snapshot, and a running one gets at most one rerun. A burst of changes therefore costs at most two index runs.
  - `:index` waits for its job; `:submit` returns at once; `:job` and `:jobs` report status and writer.
  - A worktree CAS conflict is retried up to 3 times.
- **Watcher** (`bin/cg-watch`): a bb worker that never opens the database.
  - It polls mtime and size of the repo's source files every 200 ms and relists files every 2 s, or whenever `.git/HEAD` or `.git/index` changes.
  - It submits after 100 ms of quiet.
  - Why polling: no fswatch, watchexec or entr is installed, and bb has no FSEvents API without a pod.
- **`diff`** between two snapshots: added, removed, changed, renamed or moved vars, changed files, and with `--effects` the vars whose transitive effects changed, including vars whose own code didn't change.
  - Renames are detected by a new name-independent `:var/body-hash`, the form with its name replaced by `_`. `:var/hash` includes the name, so it changes on a rename.
- **Caches:** snapshot contexts (file versions and paths) are cached by snapshot version, next to the effects cache.
- **Canonical repo paths:** the daemon resolves a client's repo path to git's top level. On macOS `/var` → `/private/var`, so a raw path missed the worktree snapshot.
- **Supervision** (`bin/cg-daemon start|stop|status|restart|run`):
  - It restarts the JVM with backoff (1 s, doubling to 60 s, reset after 5 min up).
  - The JVM runs with `-XX:+ExitOnOutOfMemoryError`, and a shutdown hook closes the db and removes the socket on SIGTERM.
  - A launchd agent for start-at-login is not installed yet; that needs Frank's OK.
- **Tests:** 21 tests, 136 assertions: queue de-dup and rerun, failed jobs, and the daemon end to end over its socket (index, query, edit, diff with rename and effect changes).

**Measured** on a scratch clone of bb-mcp-server (305 files), daemon and watcher running:

| Measurement                         | Result                                                   |
| ----------------------------------- | -------------------------------------------------------- |
| One-file re-index                   | ~90 ms (git 40, analyze 15, commit fvs 16, snapshot 5)   |
| **S2**, edit → queryable, 20 edits  | median 564 ms, p95 582 ms, max 596 ms (target ≤ 1 s) ✅  |
| Branch switch, 147 files differ     | current ~1.5 s after checkout; 1 index run (71 files analyzed, 1.05 s) |
| Switch back                         | 0 files analyzed (all versions stored), 63 ms run, current after 0.5 s |
| Switch, 55 files differ             | current after 1.3 s; 1 run                               |
| Correctness after each switch       | worktree snapshot = a fresh index of that commit: 0 added, removed, changed |
| Supervisor, JVM killed with SIGKILL | restarted, socket answering again within seconds; `stop` leaves no JVM and no socket |

**Surprises and fixes:**
- My `diff` first built its map from query triples (fixed).
- Renames were invisible to `:var/hash`; `:var/body-hash` fixes that.
- `bin/cg-daemon` passed command vectors to `babashka.process/process` as one argument; it needs `apply` (fixed, then the crash test passed).

**Finished 2026-12-20:**
- **Log database** (`logdb.clj`, design §6.4): every structured event also goes to a separate Datalevin database, `~/.clj-codegraph/logdb/<ISO week>`.
  - Writes are asynchronous and batched, with a 100k-event queue limit (dropped events are counted).
  - Correlation ids (`:req-id`, `:job`, `:snap`, `:client`, `:op`, `:fqn`, `:ms`) get their own attributes.
  - Retention: 4 weeks, deleted whole.
  - `cg events [--id] [--since 10m] [--level] [--req] [--job] [--client] [--limit]`; `cg stats` shows written and dropped counts.
  - The daemon's EDN fallback file now takes info and up, and rotates at 50 MB.
  - Checked on the live daemon: requests (op, ms, client) and effects computations read back in order.
- **launchd agent** installed (Frank's OK): `~/Library/LaunchAgents/com.clj-codegraph.daemon.plist`, `RunAtLoad` + `KeepAlive`.
  - It runs `bb bin/cg-daemon run` with PATH and JAVA_HOME set, on the default db `~/.clj-codegraph/db` and socket `~/.clj-codegraph/cg.sock`.
  - Tested: killing the supervisor and its JVM with SIGKILL → launchd restarted it, one JVM. `cg-daemon restart` goes through `launchctl kickstart`.
  - `cg-daemon stop` unloads the agent until `start`; `uninstall` removes it.
  - The live daemon holds commit snapshots of stroopwafel, signet and bb-mcp-server.
- Fixed the extra "restarting" log line after `stop`.

**Still open (small):**
- Query timeouts cancel the future, but a Datalevin query already running isn't interrupted.
- The hand-off's "per-file re-index (retract by file …)" wording predates design v0.6: file versions are immutable, and a change is a new file version plus a CAS update of the worktree snapshot.

## M5 MCP adapter, explore, at, fact cards (2026-12-20, done: report back)

### MCP adapter

`bin/cg-mcp`: a bb stdio MCP server (JSON-RPC, one message per line). 13 tools, one per daemon operation, no query logic of its own: `def`, `source`, `callers`, `callees`, `effects`, `impact`, `ns`, `ns_deps`, `find`, `q`, `diff`, `index`, `snapshots`. Arguments are the CLI's, in snake_case. Output is the daemon's EDN as text, as in the CLI.

- Snapshot: the live worktree of the repo the server starts in (`CG_REPO` overrides; every tool also takes `repo` or `snap`). If the worktree has no snapshot yet, the first call indexes it and retries (checked from stroopwafel, which had none).
- Errors: a daemon error is a tool result with `isError`; an unknown tool likewise; an unknown method is JSON-RPC -32601; no daemon gives a message naming `bin/cg-daemon start`.
- Register with Claude Code: `claude mcp add codegraph -- bb /path/to/clj-codegraph/bin/cg-mcp`.
- Test: `mcp_test.clj` runs the adapter against a daemon on a temp socket (auto-index, initialize, tools/list, calls, errors).
- Real client (2026-12-20): registered at user scope (`claude mcp add --scope user codegraph -- bb …/bin/cg-mcp`; connected). A headless Claude Code session in signet loaded the tools through tool search (they're deferred, so near-zero per-turn cost until used), called `callers` and `effects`, and answered correctly in 4 turns: 117 use sites of `signet.key/kid`, split 31 src / 86 test from the `:by-ns` summary although only 50 items were returned; for `hmac` it read `:unknown/param` as "not proven absent".

### at

`at PATH LINE [COL]` (daemon op, `cg at`, MCP tool): the enclosing var version (fqn, langs, span, hash) and top-level form (index, kind, span), plus the file's blob; `source` adds the var's or form's source. The path may be relative to the repo root or absolute inside it. A line between forms or in a comment block returns neither; a column outside the form on its line returns no var. Checked live: `vault.cljc:857` → `signet.vault/hmac` (clj and cljs), `vault/file.clj:490` → `on-use`, `:495` (blank) → nothing.

### Fact cards (O14)

`def` now carries `:card` (`card false` leaves it out): effects and purity with short why-chains (first hop … primitive), callers (total, namespaces, top 5), project callees (up to 12, plus a count of external ones), and the nearest tests that reach it (total, first 5 by distance). Assembled from stored facts on each request. `ns` publics carry `:purity`, the most specific view. Live on signet: `def` with card 125 ms (`hmac`), 170 ms (`kid`, 117 use sites); about 1.5–2 KB of EDN.

- `impact`'s `:tests` is now `{:total :items}`, nearest first, paged by `:limit`: it listed all 200+ test names for `signet.key/kid`.

### explore (A/B arm B4)

`explore QUERY [--limit 8] [--lines 400]` (daemon op, `cg explore`, MCP tool, first in the tool list): ranked vars for a question or bag of names, their source in Claude Code's Read layout grouped by file (`⋯` between spans), call paths among the hits (direct and through one intermediate), and per var its effects, purity, callers and the nearest tests. Returns data plus `:text`; the CLI and MCP print the text. The text says the spans count as read for understanding, and that Claude Code still needs a Read before an Edit (its Edit tool checks).

Ranking, tuned on signet and bb-mcp-server queries (each step fixed a bad result):
1. identifier-shaped tokens (`verify-edn`, `key/kid`, `lock!`) that resolve to a var: 100; a plain word that happens to be a var name (`check`, `vault`): 4 (otherwise three test helpers named `check` topped "how does verify-edn check…");
2. the project vars a named var calls: 30, so "how does X…" gets X's own steps next (`verify-edn` → `verify`, `expected-kid?`, `key/lookup`, `sha-256`);
3. query words weighted by rarity (IDF) on name segments (3), namespace segments (1) and docstrings (1): "vault" says little in a vault library, "semaphore" a lot (the gate query now finds `new-gate`, `with-read`, `with-write`, `run-op`); the pieces of an identifier that already resolved don't count again;
4. vars under `test/` only when the query mentions tests.

Live: about 1.5 s for 8 vars with cards. Known limits: prefix matching only (no stemming of irregular forms: "written" misses `write-port-file!`), no semantic search, ranking constants tuned on a handful of queries; the A/B will tell whether it's good enough.

### Agent guidance (front doors B1, B2)

- `agent/claude-md-snippet.md`: a `CLAUDE.md` section for projects with the MCP server (arm B2).
- `agent/skills/codegraph/SKILL.md`: the same guidance for the `cg` CLI through Bash (arm B1). Every example in it was run against signet.
- Both name the anti-patterns (grep for definitions or callers, rebuilding call chains file by file, re-verifying answers with grep), per SpannerCG lesson 4. Neither is installed anywhere yet; M6 sets up the arms.

### Acceptance run (2026-12-20)

Headless Claude Code in signet, no snippet or skill installed, allowed `explore`, `at`, `def`, `effects`, `callers`. 8 turns, $0.41, both answers correct (how `verify-edn` picks the key; the var at `vault.cljc:857` and its effects). Observations for M6:
- It didn't pick `explore`, despite the "start here" description: it went for `source`, `callees`, `at`, `effects`, then `def` when two weren't allowed. Whether the snippet or skill changes that is S6's question.
- For `hmac` it read `:state/read` + `:unknown/param` as "writes nothing, matching the docstring". That's wrong: the auto-lock hook can write the file and clear the vault. An agent over-reads a missing effect even when told unknown ≠ absent; the keyword-slot follow-up (closed-world callbacks) matters for agents, not just for S4 numbers.
- Output sizes: `def` with card 1.5–2 KB; `explore` capped by its line budget (default 400); `impact` caps its test list.

## M6 A/B evaluation (2026-12-20, phases 1 and 2 done; go/kill decision open)

### Harness

`bb tools/ab/run.clj TASK ARM N [--model claude-opus-5-5] [--max-turns 40] [--budget 5]`: one headless Claude Code session. Prompts in `tools/ab/tasks.edn`, generated from `baseline-tasks.md`. Per run:
- a fresh `git clone` of the pinned commit under `~/.clj-codegraph/ab/work/<run-id>/`, with the remote removed and the repo's committed `.claude/` deleted (signet's pre-approves `git push`, web fetches and an MCP memory server);
- the arm's door installed into the clone: A nothing; A2 the clojure-lsp skill; B1 the codegraph skill plus a `cg` wrapper on PATH; B2 the CLAUDE.md snippet plus the MCP server; B3 the `codegraph-q` skill (schema document) plus a `cg` wrapper that allows only `q`; B4 the B4 snippet plus the MCP server with `CG_TOOLS=explore`;
- `--strict-mcp-config` with the arm's servers only, `--setting-sources project` (no user settings, plugins or hooks), `--permission-mode acceptEdits` with Bash, Read, Grep, Glob, Edit, Write, Skill (plus `mcp__codegraph` for B2/B4); `--bare` would isolate more but needs an API key;
- the B arms' worktree indexed before the clock starts;
- transcript, answer and summary in `~/.clj-codegraph/ab/runs/<run-id>/`, one summary line per run in `~/.clj-codegraph/ab/runs.edn`: turns, tool calls by tool, cost, time, tokens, codegraph / clojure-lsp / grep calls (S6), MCP servers and tools seen.

Two bugs caught in the first run: the command was passed to `p/shell` as one list, so Claude got the whole command line as its prompt and ran with the user's normal config (discarded); and a check of mine ran clojure-lsp in the real signet repo, creating `.lsp/` and `.clj-kondo/imports` there (removed; clojure-lsp now runs only in clones).

Not measured yet: the fixed per-turn context cost of each door (§ "Keeping the B arms comparable"). B3 can't see effects: they're computed on request, not stored, so `q` can't reach them.

### Setup times and checkers (2026-12-20)

- Both kinds of tool start set up, before the clock, and the time is recorded as `:setup-ms`: codegraph's worktree index (B arms; about 0.2 s in a fresh clone, because the daemon already holds these file versions; the one-time cold index is 1.3–6.4 s per repo, M1) and clojure-lsp's cache (A2; about 2 s). clojure-lsp's per-query cost with a warm cache (1.7–3 s) stays in A2's numbers: it's inherent to the CLI.
- `tools/ab/check.clj`: success per run against ground truth no arm's tool produces: clj-kondo run directly on an export of the pinned commit (`~/.clj-codegraph/ab/gt/`), the S4 panel labels (T8), the repo's tests (T12). A small model (Haiku, structured output, about $0.001) turns the free-text answer into a list; the comparison is code.
  - T3: 19 functions (18 plus the `-raw-shared-secret` multimethod, defmethod bodies attributed to the nearest defmethod).
  - T4: 40 call sites of `verify-edn` with an arity; the ripple list isn't checked automatically.
  - T8: 16 public `port-registry` functions; unsafe = the panel label has `io/fs`, `io/process`, `io/net`, `state/write` or `state/define` (4 safe, 12 unsafe; `process-alive?` counts as safe, by D2). At most one misclassification.
  - T11: 54 entry points (-main vars keyed by file, scripts under `scripts/`), 25 can reach `System/exit` through functions; `System/exit` sites attributed to their enclosing var by position (clj-kondo gives interop no owner); ns-less scripts' vars keyed by file so they don't merge.
  - T12: the retry test namespace passes, a new test mentions `max-elapsed-ms`, clj-kondo has no errors on the two files, nothing outside them changed. The repo's own `test-many-retries` backs off up to 60 s per attempt (about 30 min) and is left out of the check; agents that run the full namespace will hit it.
- `tools/ab/batch.clj phase1 [--parallel 3]`: task × arm × run in a fixed shuffled order, skipping runs already recorded, checking each as it finishes.

### Dry run: T3 in every arm (claude-opus-5-5, 1 run each)

Ground truth: clj-kondo run directly on an export of the pinned commit: 31 usages in 18 functions plus the `-raw-shared-secret` multimethod (5 methods) = 19.

| Arm | Turns | Tool calls | Cost $ | Secs | Output tokens | Cache read | Door calls      | Grep | Recall |
| --- | ----- | ---------- | ------ | ---- | ------------- | ---------- | --------------- | ---- | ------ |
| A   | 9     | 8          | 0.39   | 31   | 2930          | 298k       | –               | 4    | 19/19  |
| A2  | 6     | 4          | 0.33   | 22   | 1593          | 171k       | clojure-lsp 2   | 2    | 18/19  |
| B1  | 4     | 2          | 0.25   | 10   | 920           | 83k        | cg 1            | 0    | 19/19  |
| B2  | 3     | 2          | 0.30   | 9    | 818           | 85k        | callers 1       | 0    | 19/19  |
| B3  | 5     | 3          | 0.27   | 14   | 1404          | 121k       | cg q 2          | 0    | 19/19  |
| B4  | 11    | 10         | 0.38   | 33   | 2911          | 399k       | explore 2       | 5    | 18/19  |

A2 and B4 attributed `expected-set`'s use (encryption.cljc:162) to `box`: 18/19 is 94.7%, just under the 95% success line. B4 fell back to grep: `explore` isn't a callers tool. One run per arm says nothing statistically; it shows the arms behave as intended and what a run costs.

### Phase 1: 5 tasks × 6 arms × 3 runs (claude-opus-5-5, 2026-12-20)

90 sessions, 3 at a time, in about 75 minutes. Tasks T3, T4, T8, T11, T12; produced by `bb tools/ab/batch.clj phase1`, tables by `bb tools/ab/report.clj`.

| Arm | Success | Cost $ | Tokens | Turns | Median s | Greps | Door calls | Used door | Setup ms |
| --- | ------- | ------ | ------ | ----- | -------- | ----- | ---------- | --------- | -------- |
| A   | 14/15   | 0.45   | 274k   | 8.8   | 32       | 4.2   | –          | –         | 0        |
| A2  | 13/15   | 0.44   | 283k   | 8.4   | 29       | 3.4   | 0.7        | 7/15      | 2156     |
| B1  | 15/15   | 0.48   | 284k   | 9.5   | 27       | 2.9   | 1.8        | 10/15     | 186      |
| B2  | 15/15   | 0.49   | 365k   | 11.5  | 32       | 1.8   | 5.1        | 15/15     | 186      |
| B3  | 15/15   | 0.37   | 200k   | 7.7   | 33       | 1.9   | 1.4        | 9/15      | 192      |
| B4  | 14/15   | 0.46   | 332k   | 10.1  | 39       | 3.5   | 1.5        | 15/15     | 186      |

| Task | A   | A2  | B1  | B2  | B3  | B4  |
| ---- | --- | --- | --- | --- | --- | --- |
| T3   | 2/3 | 1/3 | 3/3 | 3/3 | 3/3 | 3/3 |
| T4   | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 |
| T8   | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 |
| T11  | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | 2/3 |
| T12  | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 | 3/3 |

| Mean cost $ | A    | A2   | B1   | B2   | B3   | B4   |
| ----------- | ---- | ---- | ---- | ---- | ---- | ---- |
| T3          | 0.36 | 0.34 | 0.31 | 0.30 | 0.27 | 0.41 |
| T4          | 0.47 | 0.48 | 0.49 | 0.46 | 0.49 | 0.41 |
| T8          | 0.20 | 0.24 | 0.21 | 0.27 | 0.20 | 0.31 |
| T11         | 0.65 | 0.46 | 0.80 | 0.73 | 0.37 | 0.64 |
| T12         | 0.56 | 0.69 | 0.61 | 0.68 | 0.53 | 0.54 |

Tokens are input + output + cache read + cache write per session. "Setup ms" is the one-time cost before the clock: `cg index` of a fresh clone, or clojure-lsp's cache build.

What it shows:
- **Accuracy:** every codegraph arm is at least as accurate as the baseline. The only task that separates them is T3 (who uses `signet.key/kid`): baseline and clojure-lsp missed `expected-set` in 4 of 6 runs, the codegraph arms never did (B4's one T3 miss was in the dry run).
- ~~**Cost:** only B3 (schema skill, `cg q` only) is clearly cheaper: −27% tokens, −18% cost, fewest turns. B1 and B4 cost about the same as baseline, B2 the most.~~ Not confirmed by phase 2: over 13 tasks B3's saving is 6% and could be chance.
- ~~**Why B2 costs more:** not a fixed overhead. Mean first-turn context: A 30.8k, B2 31.7k, B4 31.3k (Claude Code defers MCP tool schemas behind ToolSearch). B2's agents use the tools in every run (5.1 calls) but also take more turns (11.5), and results come back as extra context. The snippet sends them to the tools; it doesn't make them stop sooner.~~ Wrong: Claude Code's turn count includes every parallel tool call. Counted as model requests, B2 makes 6.2 per session against A's 5.4 (all 13 tasks).
- **Grep:** all B arms grep less (1.8–3.5 against 4.2); B2 and B3 the least.
- **Unprompted use:** B2 and B4 15/15 (MCP), B1 10/15, B3 9/15, ~~A2 7/15~~ (A2's count included paths that contain `clojure-lsp`; corrected counts are under phase 2).
- **T12** (an edit plus a test) doesn't separate the arms: all 18 pass, the cost spread is noise.

Checker fixes after the batch (all were checker faults, not agent faults; every run rechecked with the final version):
- T11: a script with a `-main` was two ids (`main:` and `script:`); now one per file. Scripts that exit only through a top-level `load-file` accept either answer: "ignore direct calls in the scripts' own top level" can be read both ways.
- T8: "without touching … shared state" fairly includes reading an atom or looking at a process, so `get-instance-info`, `get-registered-ports` and `process-alive?` accept either verdict. Reading a file stays unsafe ("touching files").
- T12: the arm's snippet the harness appends to CLAUDE.md isn't an edit outside the retry files.
- T4: docstrings, docs and call sites in other repos aren't scored as wrong.
- Extraction: a Haiku call turns each answer into a list, and it flipped 5 of 90 verdicts between two identical rechecks. Each answer is now extracted three times and the majority wins: 4 of 78 split, 74 unanimous. The T11 list shows each file's namespace, since answers name `mcp-cli/-main`, not `scripts/mcp_cli.clj`.
- Still one known extraction miss: T11 B4 run 3 says `pprint/-main` and two others "only call `System/exit` directly in their own bodies", which is a yes. Read by hand, B4 is 15/15 too. Left as scored.

Surprises:
- **Sessions aren't sealed off from the disk.** A2 run 3 of T4 grepped all of `~/Development` for downstream users of `verify-edn` and listed real call sites in stroopwafel and stroopwafel-pdp. Read-only, but the clone isn't a sandbox. Phase 2 should either allow it in every arm (it's realistic) or point `HOME` elsewhere.
- **bb-mcp-server's own retry test takes 30 minutes** (`test-many-retries`, 50 attempts, 60 s cap). The T12 check leaves it out; agents that run the whole namespace wait on it in every arm alike.

Best B arm by the hand-off's rule (most token savings without lower success; tie → more unprompted use): **B3**. Caveats: B3's door can't show effects or fact cards (T8 passed anyway, from source), it used its door in only 9 of 15 runs, and 3 runs per cell can't separate B1, B2 and B4 from each other on success.

### Phase 2: 13 tasks × A, A2, B1, B2, B3 × 3 runs (claude-opus-5-5, 2026-12-20)

195 sessions: 120 new ones plus phase 1's runs of its five tasks; $104 for all of them. 16 sessions were cut off by a usage limit and rerun (the originals are in `~/.clj-codegraph/ab/runs-cutoff/`). Tables: `bb tools/ab/report.clj A A2 B1 B2 B3`.

Ratio to the baseline: per task, the arm's mean over A's mean, then the geometric mean over the 13 tasks. The interval covers run-to-run noise only.

| Arm | Cost             | Tokens           | Requests         | Time             |
| --- | ---------------- | ---------------- | ---------------- | ---------------- |
| A2  | 0.98 (0.93-1.04) | 0.96 (0.87-1.06) | 1.02 (0.93-1.10) | 0.96 (0.85-1.05) |
| B1  | 0.98 (0.92-1.04) | 1.01 (0.91-1.11) | 1.05 (0.95-1.16) | 1.03 (0.85-1.15) |
| B2  | 1.00 (0.95-1.06) | 1.08 (0.98-1.19) | 1.12 (1.00-1.22) | 0.89 (0.81-0.97) |
| B3  | 0.94 (0.89-0.99) | 0.91 (0.83-1.00) | 0.95 (0.88-1.04) | 0.94 (0.85-1.03) |

| Arm | Success | Cost $ | Tokens | Requests | Median s | Greps | Tool calls | Used tool | Setup ms |
| --- | ------- | ------ | ------ | -------- | -------- | ----- | ---------- | --------- | -------- |
| A   | 38/39   | 0.54   | 294k   | 5.4      | 29       | 4.8   | 0.0        | 0/39      | 0        |
| A2  | 37/39   | 0.49   | 263k   | 5.7      | 25       | 4.2   | 0.6        | 14/39     | 2096     |
| B1  | 39/39   | 0.49   | 267k   | 5.6      | 27       | 4.2   | 1.6        | 29/39     | 173      |
| B2  | 39/39   | 0.50   | 292k   | 6.2      | 26       | 2.9   | 7.2        | 37/39     | 173      |
| B3  | 39/39   | 0.47   | 240k   | 4.9      | 33       | 3.2   | 1.6        | 30/39     | 175      |

"Requests" are model round trips (distinct assistant messages). Claude Code's own turn count is not used: it counts parallel tool calls one by one (B2 on T9: 51–67 "turns").

Mean cost $ by task:

| Task | A    | A2   | B1   | B2   | B3   |
| ---- | ---- | ---- | ---- | ---- | ---- |
| T1   | 0.22 | 0.26 | 0.22 | 0.25 | 0.30 |
| T10  | 0.97 | 0.90 | 0.84 | 0.79 | 0.96 |
| T11  | 0.65 | 0.46 | 0.80 | 0.73 | 0.37 |
| T12  | 0.56 | 0.69 | 0.61 | 0.68 | 0.53 |
| T13  | 0.25 | 0.30 | 0.29 | 0.26 | 0.27 |
| T2   | 0.23 | 0.18 | 0.22 | 0.23 | 0.23 |
| T3   | 0.36 | 0.34 | 0.31 | 0.30 | 0.27 |
| T4   | 0.47 | 0.48 | 0.49 | 0.46 | 0.49 |
| T5   | 0.35 | 0.35 | 0.34 | 0.36 | 0.32 |
| T6   | 0.70 | 0.70 | 0.68 | 0.65 | 0.81 |
| T7   | 0.36 | 0.37 | 0.41 | 0.35 | 0.41 |
| T8   | 0.20 | 0.24 | 0.21 | 0.27 | 0.20 |
| T9   | 1.64 | 1.14 | 0.94 | 1.21 | 0.94 |

What it shows:

- **S5 is not met.** The target was at least 25% fewer tokens. B3 is at 9% fewer, B1 at 1% more, B2 at 8% more. Under the 10% line of design §9's kill criterion.
- **No arm is reliably cheaper than the baseline.** If the 13 tasks are treated as a sample too, every cost interval includes 1.0 (B3: 0.80–1.08). B3's 6% drops to 2% without T11.
- **Success hardly differs:** A 38/39, A2 37/39, codegraph arms 39/39. All three misses are T3, each one function short of 19. That is too few to call a quality gain.
- **S6 (≥ 80% unprompted use):** met by B2 (37/39), not by B1 (29/39) or B3 (30/39), counted over all sessions, not only the relevant moments.
- **A pattern worth testing, not a result:** on the four wide-search tasks (T3, T9, T10, T11) tokens against A are A2 0.80, B1 0.77, B2 0.79, B3 0.62; on the other nine 1.05, 1.14, 1.25, 1.08. This split was made after seeing the data, and clojure-lsp gains about as much as B1 and B2.

Limits:

- Several checkers were loosened after reading answers (T1, T6, T7, T8, T9, T10, T11). Each change has a reason in the code, but a 100% pass rate on the eight new tasks also means these tasks are too easy to separate the arms on quality.
- Not checked: T1's one-line descriptions, T4's ripple list, T9's dependent-function lists.
- Three small to medium repos, one model, 3 runs per cell.
- Sessions could read the whole disk. Two T4 sessions searched `~/Development`; one (A2 run 3) saw this repo's task prompts and checker source, no answer lists. T4 passes in every arm.

Findings about codegraph from the answers:

- **T6:** agents found that `verify-edn` can change JVM-wide state: `requiring-resolve` loads `signet.impl.jvm-secp256k1`, which calls `Security/addProvider`. The S4 label (`:eval`) doesn't say so, and neither does our output.
- **T7:** agents found runtime namespace loads that `ns_deps` doesn't show, including a runtime cycle between `signet.vault` and `signet.vault.sodium`.

## Prior art (2026-12-19)

- See `prior-art.md`. SpannerCG (Google, MIT, no Clojure) exposes one composite `explore` tool by default; its schema keeps one current version per file, with provenance on edges.
- clojure-lsp CLI `references` on an exported signet: 3.8 s cold, 1.0 s warm.
- Seed gap found via the state and async catalog in `mcp-server-tree-sitter-clj`: 7 effectful `clojure.core` functions were missing and counted as pure, and 6 more turned up nearby, for 12 in `clojure.core` and 1 in `clojure.pprint`. They're added to the seed. Only use in the test repos: one `with-redefs` in a signet test helper. It writes `.lsp/.cache` into the project, so it was run on a copy.

## Browsing page, first version (2026-12-21)

- `bin/cg-browse [REPO]`: a read-only web page on 127.0.0.1 (default port 7979). Projects → a project's namespaces in dependency layers → one namespace (used by, uses, definitions with side effects) → one definition (linked source, defmethods, callers, callees, side effects with where they come from, tests) → search. Any indexed project and namespace can be picked in the page (Frank's request). Scratch copies and A/B runs are left out of the list.
- **Structure:** `clj-codegraph.browse.model` returns plain data and `browse.web` turns it into HTML, so a terminal version can reuse the model. No daemon changes: it uses the existing operations, mostly `q`.
- **Always current:** each page load re-indexes the worktree first (about 0.1 s when nothing changed).
- **Speed:** median 0.2 s per page over 847 pages in the four local projects, requested four at a time. The slowest took 3.2 s.
- **Safety:** GET only, other `Host` names refused, everything escaped, a strict content security policy, and only listed projects can be opened. The page does write to the graph database, by submitting index jobs; never to source files.
- **Gaps:** namespaces loaded only at run time (`requiring-resolve`) look unused in the map, for example `signet.impl.jvm`; protocol implementations aren't listed on the protocol method's page, defmethods are.
- **Found on the way:** the `ns` operation's `:purity` calls a function that only changes state `:deterministic` (`signet.key/clear-key-store!`), because it shows the first matching view. That misleads agents too. The page works from the effect set instead. _Fixed the same day:_ `ns` and fact cards now use `effects/purity` (`:pure`, `:pure-modulo-logging`, `:read-only`, `:unknown`, `:impure`), so `clear-key-store!` is `:impure`.
- **Follow-ups:** the terminal version; a trial walkthrough.

## False pures from the core default (2026-12-22)

- Found while comparing with Klara's effect analysis; details and proposed fixes in `klara-lessons.md`. A `clojure.core` var missing from the seed counts as pure. On signet that makes `signet.vault/wipe!` and `signet.impl.jvm/destroy-material!` `:pure`, though both overwrite key material.
- signet's docstrings (`Pure.` / `Impure: …`) are 337 free labels to check against: 4 documented as impure are inferred pure.
- An `effects.edn` entry pinned to a var's hash stays valid when a callee changes, so the var and its callers can be wrongly pure.
- Draft table for all of `clojure.core`: `resources/effects/clojure.core.edn`, not loaded yet. **Surprise:** clj-kondo reports special forms (`if`, `throw`, `fn*`, `.`) as `clojure.core` calls, so a table of public names isn't enough.
- **Review, round 2 (2026-12-22):** Frank answered the draft's 13 choices in leaf (`core-table-review.md`, generated by `tools/effects/core_table_review.clj`). The rule behind most answers: a function that relies on state that can change, or returns a new object every call, isn't pure; changes nobody outside can see don't count. 36 names moved from pure to effects. Two new effect keywords in the draft only: `:state/new` and `:nondet/run`. New questions Q16–Q20 there.
- **Round 3 (2026-12-22):** the two names stand and are in design §7.2; local objects stay pure (P0-b). Still open: generic readers on arrays (`nth` works on arrays and Java lists, and `seq` over an array shows later changes, checked by running it), and whether the three signet functions P0 requires to be pure (`le-bytes->bigint`, the nonce functions) are impure under the new rules. Both come down to knowing what a function does with each parameter.
- **Round 4 (2026-12-22):** settled in chat. Pure means the same argument values give the same result, an argument's value being its contents at the call. So reading what a function is given is never an effect; `aget` is pure again, and so is `le-bytes->bigint`. The nonce functions keep `:state/new`. Definition in design §7.1.
- **Round 5 (2026-12-22):** arrays are values. Clojure's `=` compares arrays by identity (`(= (byte-array [1]) (byte-array [1]))` is false, checked by running it), but any function given either returns the same result, so intent decides: the array makers are pure, the nonce functions too, and writes to an outside array stay `:state/write`. `:state/new` is for reference types only.

## P0 wired in (2026-12-22, done: report back)

What changed (`klara-lessons.md` P0-a, P0-b, P0-c; decisions in `core-table-review.md`):

- **Core table in use** (`clj-codegraph.coretable`): every `clojure.core` name goes through `resources/effects/clojure.core.edn`, by argument count; an unlisted name is `:unknown/core`. `clojure.core` left `:pure-namespaces`; `java.util.Arrays` left `:pure-classes` (in-place methods are `:state/write`, the rest listed pure); cheshire's stream functions, `clojure.walk` and `clojure.string/replace` got entries. Defining macros (`defn` …) inside a function are `:state/define`.
- **Parameters:** the table's `:calls` replace `:hofs` for core; a parameter passed to an unlisted core name counts (§7.3). `force` on a known delay is handled like `deref` (D1).
- **Local objects** (`clj-codegraph.fresh`): writes to an array or transient the function made itself drop; making a reference type drops when it never leaves the function. Conservative: returned, passed on, stored, recurred elsewhere or captured by a closure counts as leaving.
- **New effects in the views:** `:state/new` and `:nondet/run` count as read-only (safe to call), not deterministic. Analyzer version 6.
- **Tests:** appendix A plus a case per decision (`probe.core` in the fixture, `effects-test/no-false-pures`). **Tool:** `tools/effects/measure.clj` (distribution, signet docstrings, changes, S4 against live effects); snapshots from before and after are kept in `~/.clj-codegraph/measure/p0/`.

Measured on the pinned commits (non-test, non-macro `:clj` vars), before → after:

| Repo          | Vars  | Pure      | Read-only | Unknown only | Impure     | Changed |
| ------------- | ----- | --------- | --------- | ------------ | ---------- | ------- |
| signet        | 539   | 199 → 185 | 23 → 34   | 167 → 162    | 150 → 158  | 40      |
| bb-mcp-server | 1,947 | 665 → 652 | 218 → 231 | 69 → 64      | 995 → 1000 | 202     |
| stroopwafel   | 71    | 47 → 47   | 0 → 0     | 19 → 19      | 5 → 5      | 6       |

- **Added effects** (248 vars): `:state/new` 119 (`promise` 62, `atom` 54, `volatile!` 3), `:state/read` 90 (`format` 30, `pr-str` 25, dynamic vars 21, `get-method` 7, `isa?` 3, iterator and enumeration seqs 4), `:concurrency` 35 (`atom`), `:eval` 23 (`read-string`), `:nondet/run` 21 (`hash`), `:state/write` 9 (`Arrays/fill` 3, reader seqs 5, `print-method` 1). Removed: `:concurrency` twice (a local `promise`), one false `:unknown/param`.
- **signet docstrings:** documented impure but inferred pure 4 → 1 (`wipe!`, `destroy-material!`, `fresh-marker` fixed; `new-gate` left, see below). Documented pure but inferred pure 60 → 50: the 10 now read state through `format`, `pr-str` or `isa?`, as decided.
- **S4, scored against the live effects:** false pure 0 → 0, unknown-only 12 → 11 (10.6%), exact 69 → 67 (two labels lack the newly decided reads).
- **`:unknown/core`:** 0 on the `:clj` side of all three. On the `:cljs` side, bb-mcp-server has 30 vars with cljs-only names (`clj->js` 27, `array-seq` 3), as expected.
- **Acceptance (klara-lessons.md):** all met. Appendix A's must-not groups aren't pure (`w-sort-array` is the documented exception), the must-stay group is; `wipe!` and `destroy-material!` have `:state/write`; `le-bytes->bigint`, `aead-nonce`, `vault.file/nonce` are pure; S4 at 0 false pure and ≤ 20% unknown-only; no `:unknown/core` on the three repos' `:clj` vars.

Surprises:

- **Rule 3 never fired in `.cljc` files when clj-kondo recorded the ClojureScript usage** (`cljs.core/comp` wasn't in `:hofs`). The new lookup maps `cljs.core` to the table, which exposed the next one.
- **A name was a local anywhere in its file:** signet's records have a field `type`, so `(comp str type)` looked like calling a parameter. Fixed: a local counts only where its scope (from clj-kondo) covers the call.
- **The S4 sheet keeps the inferred effects from when it was made,** so `sheet.clj score` can't see an analyzer change. `measure.clj s4` scores against live effects; on the old analysis it reproduces the sheet's numbers exactly.
- **`new-gate` stays pure:** it calls a Java constructor (`Semaphore.`), and constructors are a known gap (clj-kondo doesn't report them apart from type hints).
- **`format` is coarse:** `(format "%02x" b)` isn't locale-sensitive in Java (only `%d`, `%f` and the like are), but the table goes by name, so `bytes->hex` and its callers read state.

## Map keys per function, and two P0 follow-ups (2026-12-22, done: report back)

**Map keys** (`clj-codegraph.mapkeys`; `cg keys NAME`, MCP tool `keys`, daemon op `:keys`). For each argument, the key paths a function reads and adds, with lines: `[:user :id]` is `:id` of the map under `:user`.

- **Covers:** `(:k m)`, `get`, `get-in`, `find`, every destructuring form, `assoc`, `assoc-in`, `update`, `update-in`, the same through `swap!`, and threading macros. `::k` and `::alias/k` are resolved. A default (`:or`, `(get m :k d)`) marks a key `:optional?`.
- **A local keeps its place:** `(let [u (:user req)] (:id u))` reads `[:user :id]` of `req`. A key the function wrote itself isn't read from the argument. `@x` counts as `x`.
- **Says what it misses:** per argument `:passed-on` (to which function, and what that function itself reads and adds, one level) and `:missed` (computed keys, `select-keys`, `merge`, `contains?` …). A fixed `:not-covered` text lists what it can't see at all: `(map :id xs)`, `(m :k)`, map literals, `dissoc`, macros that rewrite their body.
- **`:others`** lists other maps in the body (a local, a dereferenced atom, a call's result). For those it doesn't say what it missed.
- Stored per file version as `:mapkey/*` facts, so `q` can ask the reverse question (who reads `:user/id`). Analyzer version 7.

Coverage on the pinned commits (the same vars as in P0). "With key facts" counts any map in the body; the contract of an argument is the next two columns, so reads cover 22–28% of the functions:

| Repo          | Vars  | With key facts | Argument reads | Argument adds | Passed on | Missed |
| ------------- | ----- | -------------- | -------------- | ------------- | --------- | ------ |
| signet        | 539   | 225 (42%)      | 134            | 23            | 123       | 30     |
| bb-mcp-server | 1,947 | 879 (45%)      | 420            | 39            | 144       | 93     |
| stroopwafel   | 71    | 43 (61%)       | 20             | 5             | 8         | 22     |

- **Checked by hand** (by Claude, against the source): 46 random functions in two samples (`measure.clj keys N SEED`). The first 24 showed three faults, now fixed: `contains?` on a set reported as a map key, protocol methods mixing lines from several files, and a useless label for `(cond-> {} …)`. The next 22, drawn after the fixes, showed none. Not a labelled set, and nobody else has checked it.
- **Cost:** about 1 ms per file when indexing (normalize, warm JVM, median of 9: signet 92 → 143 ms, bb-mcp-server 264 → 352 ms).

**`format` with a literal** (follow-up 2): pure when every conversion is one of `%s %x %X %o %b %B %c %%`; anything else still reads state. An allow-list, checked by running it under Arabic, Hindi, Turkish and German locales.

**ClojureScript names** (follow-up 3): `resources/effects/cljs.core.edn`, 48 names only `cljs.core` has. JavaScript arrays and objects are treated as values, like Clojure arrays (Q22). The rest stay `:unknown/core`.

Effects, compared with P0's results: 15 vars changed, and all of them only lost `:state/read`. Pure went from 185 to 187 in signet and from 652 to 653 in bb-mcp-server; stroopwafel is unchanged. S4: still 0 false pure, unknown-only 11 (10.6%), exact 67 → 68.

Surprises:

- **`%S` and `%C` depend on the locale** (Turkish `i` becomes `İ`); they weren't on the list in the question.
- **In `(-> x (format "abc"))` the literal isn't the format string.** Looking only at the call would have made a false pure; steps of `->` and its kin don't count.
- **Few functions gain a label:** only 3 become pure, because most callers of `format` also print or read files.

## P1-a: declarations pinned to their context (2026-12-22, done: report back)

The error it closes: a function declared pure stayed pure, and so did its callers, when something it calls started writing files. How it works now: design §7.4, item 7.

- **Acceptance met:** the `a.b` / `a.c` example flags both `f` and `top`, as `:unknown/declaration`, with the callee and the effect it gained. Tests: `declarations_test.clj` (also several arities, mutual recursion, declarations that rely on other declarations, pinned metadata).
- **Differs from the review's design:** the pin holds the callees' effect sets, not a hash of them. That is readable in `effects.edn`, says what changed, and lets a callee become purer without raising an alarm.
- **Also fixed:** the daemon didn't notice an edited `effects.edn` until a source file changed.
- **No effect on the three repos today:** none of them declares effects. Results on the pinned commits are identical (0 vars changed, S4 the same).
- **Limits:** only project callees are watched, not library updates or changes to our own effect tables. A `.cljc` function has one context for both languages, so an effect already recorded for one hides the same effect appearing in the other.
- **Not done:** sharing this with explanations (O14), which are still pinned only to the code they describe.

## Walks through the code, prototype (2026-12-22, for Frank to try)

Frank's idea: explain an operation, such as signing in signet, as a directed path through the code. Thinking, format, limits and questions: `walkthroughs.md`. The walk: `walk-trial/signet.signing.edn`. The page: `bin/cg-browse`, project page, "Signing a message".

- **The call graph alone isn't enough.** 3 of the 14 steps go through a protocol method or a closure (`-sign`, `with-material`, the backend function), and those are the steps where the secret key is used. A recorded run gave their order and exact lines.
- **It takes a small part of the project:** 11 of 541 definitions and 4 of 19 namespaces have a step.
- **Time order isn't file order:** `vault/sign` and `sign-edn` are each in more than one step, with other functions in between.
- No daemon or database change: a walk is a file, joined with the current code when the page loads (1.8 s, not optimized).

## P1-b: deterministic, and what :pure promises (2026-12-23, done: report back)

From Frank's list of function properties. The definitions are in design §7.1 and §7.2.

- **`:deterministic` was wrong in both directions.** Any I/O ruled it out, logging included. And `(swap! counter inc)` passed as deterministic, because the table said that `swap!` changes state but not that its result depends on that state. `:eval`, `:concurrency` and `:state/define` passed too.
- **Now:** only logging, printing and changing state are allowed. `swap!` and 8 others also get `:state/read` when their value is used (`clj-codegraph.results`, `:result-reads-state` in the core table). `read-line` reads: it was filed under console. `System/setProperty` returns the old value, so it reads too.
- **A value counts as thrown away only where that is certain** (not last in a body, in `doseq`, bound to `_` and so on). Everything else counts as used, unknown macros included.

| Repo          | Vars | Pure | Deterministic before | After | Gained | Lost |
| ------------- | ---- | ---- | -------------------- | ----- | ------ | ---- |
| signet        | 539  | 187  | 191                  | 191   | 0      | 0    |
| bb-mcp-server | 1947 | 653  | 702                  | 792   | 119    | 29   |
| stroopwafel   | 71   | 47   | 47                   | 47    | 0      | 0    |

- **Effects changed for 40 vars, all in bb-mcp-server, all by gaining `:state/read`.** No var became or stopped being pure. S4: 0 false pure, unknown-only 11, exact 67 (was 68): `code-browser.sync/select-namespace!`, which the panel labelled by what it changes, not by what it returns.
- **Many of the 29 lost ones return state by accident:** `(defn configure! [opts] (swap! config merge opts))` returns the whole config. True, but probably not meant; ending with `nil` would make it deterministic.
- **Limits:** a caller that throws away the result of `configure!` still inherits `:state/read`. File and network I/O always rule out `:deterministic`, also when only writing. `tap>` counts as logging, though it returns whether the queue had room.

## Recording runs, the verifying walk, and the label dictionary (2026-12-23, done: report back)

- **`bin/cg-record`** turns a run into a draft walk (`walkthroughs.md`, "Recording a run"). Recording signing or verifying takes 2 to 3 s when the dependencies are already there.
- **Signing, against the hand-made walk:** the draft has all 11 of its functions in the same order, including the three calls the graph can't see, plus two lighter ones (`default-signing-key`, `check-handle`). 16 steps against 14.
- **Verifying:** the draft had 10 steps, the finished walk has 9. Two draft steps were dropped (`public-key`, `sha-256`), and the checks on time and on the signer became steps of their own. They call nothing in the project, so a recording can't show them.
- **stroopwafel's `evaluate`** (40 functions, nearly all in one namespace) gives a usable list of 17 steps with 34 lighter ones left out, but the picture says little when everything is in one lane.
- **Surprise:** checking the verifying texts against the source found a wrong count ("four checks", there are five). No tool would have caught it; it's the kind of mistake a review has to find.
- **Label dictionary:** `resources/labels.edn` defines every label we show (35: summaries, effects, reasons for unknown, moves of a walk, reading levels). The browsing page shows a definition on hover or keyboard focus and lists them all at `/labels`; `cg labels [LABEL]` prints them. `labels_test` fails when an effect, a summary or a move has no definition.

## Where effects come in (2026-12-23, done: report back)

- **Per function:** `cg effects NAME` has `:introduces` (effect and what does it) and `:inherits` (effect and the callees it comes from). An effect can be in both. On the page an introduced effect is a filled label and an inherited one an outlined label; the hover says from where.
- **Per project:** `cg origins [EFFECT]`, the MCP tool `origins`, and the page "Where side effects come in". Each place has the number of definitions that inherit the effect from it. Tests are left out. Clojure and ClojureScript are taken together, so the counts are a little higher than in the first measurement.
- **What counts as introducing:** calling a library function or Java method with the effect, reading a dynamic var, a call the analysis can't follow, or a declaration by hand.
- **Fixed on the way:** for functions that call each other in a circle, the reason could name a library function that only another member calls. The reason now goes through the member that does it. Effect sets didn't change on the three pinned commits.
- **Checked:** every effect of all 4,691 entries in the three repos (one per definition and language) is introduced or inherited, and the first step of its reason agrees. The list takes under 0.7 s for bb-mcp-server (2,059 places), including the analysis.
- **Surprise:** a new page with an old daemon crashed on most pages, because the origins were missing from the answer. The page now works without them and says when the daemon needs a restart. Tests had only covered new with new.
- **What it shows in signet:** 48 places change state, and 74 more definitions only inherit that. Of the places that read state on the JVM and in ClojureScript, 38 dereference something, but 10 only use `pr-str`, which depends on the `*print-…*` settings, and 3 only `isa?`, which reads the global hierarchy. `signet.vault/throw-locked` is one of them, and 114 definitions inherit from it. Right by our rules (decided 2026-12-22), but not what you look for when you trace state.

## Settings apart from state, and side effects that may happen again (2026-12-23, done: report back)

- **New label `:state/settings`, "depends on settings"** (Frank): print settings, locale, environment, type hierarchy and method tables, and Clojure's own configuration vars. Such a function still isn't pure.
- **Effect:** definitions that read state went from 206 to 191 in signet, 851 to 772 in bb-mcp-server and 3 to 0 in stroopwafel (pinned commits). In signet the places where reading state comes in went from 64 to 52. No function became or stopped being pure; S4 still has 0 false pures (exact matches 67 → 66, because the S4 labels were made before the split).
- **Bug fixed:** a project's own dynamic vars weren't seen as state, although the rule said so since 2026-12-22. Three functions in signet gained `:state/read` (`with-read`, `with-write`, `created!`). None had counted as pure.
- **The `swap!` check:** `cg retries`, the page "Side effects that may happen again", and `:may-repeat` in `cg effects NAME`. It looks at the function given to `swap!`, `swap-vals!`, `alter` or `commute`, also inside `partial`, `comp` and `fnil`, in `->`, and passed on to `update` and the like. What runs only once, such as the arguments, doesn't count.
- **Found in the three repos:** 5 places out of about 360 calls, each read in the source: 1 bug, 2 that may log twice, 1 harmless (`wrap-rate-limit` writes its value again on every attempt), 1 false alarm. In 13 more the function can't be seen.
- **The bug:** `mcp-nrepl.state.messages/dequeue-message!` in bb-mcp-server can hand the same message to two callers. The first attempt keeps the message; if another thread takes the last one in between, the retry finds an empty queue but still returns the kept message. Shown with a simulation of the same logic. `swap-vals!` would avoid it: take the message from the old value it returns. _Fixed in bb-mcp-server that way (2026-12-24, `0e36169`), with a test that forces the retry through the atom's validator: it gave both callers the same message before, and passes now._
- **The false alarm:** `signet.vault.file/on-use` only *makes* a function, but has the effects of the one it makes. That's a limit of the effect analysis in general, not only of this check.
- **Analyzer version 9:** files are analyzed again when their project is next indexed.

## A walk through a protocol between two parties (2026-12-24, done: report back)

- **What:** a walk through the post-quantum handshake in `hybrid-flightdeck-noise`, 18 steps. Format and reasons: `walkthroughs.md`, "Walks through an exchange between two parties".
- **Found:** a call graph says little about a protocol. What helps is each side's state over time, and a list of what is proven when. Both sides' states matched after all 12 operations of a recorded run.
- **Forward secrecy completes last too:** until Alice is proven, Bob can't know whose one-time key he used. If it was a stranger's who later gets Alice's long-term key, his message 2 can be opened. Tested.
- **Recorder limit:** `cg-record` drafts far too many steps when a project has a generated C binding, and the drafting step got stuck on the whole handshake. Not fixed.
- **Surprise:** inline styles don't work on the page, because its security policy blocks them. Use classes.

## A test run can break the daemon's database connection (2026-12-24, fixed)

- **What happened:** at 18:28 every read and write of the daemon failed with "Invalid argument" from LMDB, until a restart. No data was lost.
- **Cause:** on macOS, LMDB locks with System V semaphores. Their key is made from the lock file's device and the last 16 bits of its inode number. A second database with the same 16 bits gets the same semaphore, and deletes it when it closes. The first database then fails.
- **Shown** with two throwaway databases whose lock files share the 16 bits: closing one breaks the other, with the same error. Closing one with another key doesn't. The daemon's key, as calculated, was missing from `ipcs -s` and came back with the restart.
- **Likely trigger:** our test suite, which was running then and opens and closes many temporary databases. Not proven, because those files were deleted.
- **How likely:** about 1 in 65,536 for each new database, so rare, but any program that uses LMDB on this Mac can do it.
- **Fixed, in three parts** (`src/clj_codegraph/lmdb.clj`, `server.clj`, `logdb.clj`):
  - A new database of ours gets a lock file whose key no semaphore on the computer uses (`ipcs -s`). LMDB keeps a lock file that is already there.
  - After an error that may come from the database, the daemon tries an empty write, 3 times. If all fail, it exits with code 75, and `cg-daemon` starts a new one.
  - The log database closes and opens again by itself, and writes the events that failed once more.
- **Tried for real:** a separate daemon with its own home folder, whose semaphore was deleted. The request failed, the daemon ended with 75, and 13 s later a new one answered and indexed the change.
- **Surprise:** with the semaphore gone, some reads go on working while every write fails. That's why the check writes.
- **Not covered:** a database that already exists keeps its lock file, so another program could still take away the daemon's semaphore. Then the restart helps.

## Open questions

- **More function properties (raised 2026-12-23, Frank).** From Frank's two lists, and what they could mean for us:
  - **Can throw** (partial): report explicit throws with their place and condition, and otherwise "no throw found", never "total". Agreed as the next property in outline; not started. For Clojure, "accepts nil" is a useful special case: `(first nil)` is fine, `(inc nil)` throws.
  - **Requirements where a function is passed in.** Some core functions need a property from the function they're given: `swap!`, `alter` and `commute` may run it more than once, so it needs no effects; `memoize` needs it deterministic, and without effects unless they may be skipped; `reducers/fold` needs it associative, with an identity. We already know the effects of a named function, so `(swap! a f)` with an `f` that logs or does I/O can be flagged. Suggestion: build this one, starting with `swap!`. _Done for `swap!`, `swap-vals!`, `alter` and `commute` (2026-12-23), see "Settings apart from state". Not started: `memoize` and `fold`, which the three repos don't use._
  - **Safe to repeat** (idempotent): simple cases can be recognized (`(swap! a assoc :status :active)` yes, `(swap! a update :retries inc)` no); the rest declared.
  - **Associative, commutative, inverse of:** declared, and tested with generated inputs. Later.

- **Where effects come in, and where they're only inherited (raised 2026-12-23, Frank).** Show how a function got its labels, so that you can trace where state is changed, and see where a function could be split into a pure `foo` and a thin `foo!` around it.
  - **We have the facts:** for each effect the graph keeps the next call on the way to its origin (`cg effects NAME`, `:why`). It doesn't yet say plainly "introduced here" or "inherited", and there is no list of origins.
  - **Measured on the live worktrees, 2026-12-23** (JVM side, no tests, all definitions):

    | Repo          | Definitions | Known effect | Introduces one itself | Only inherits | Changes state | Introduces that itself |
    | ------------- | ----------- | ------------ | --------------------- | ------------- | ------------- | ---------------------- |
    | signet        | 540         | 235          | 107                   | 128           | 122           | 48                     |
    | bb-mcp-server | 1980        | 1284         | 1001                  | 283           | 550           | 262                    |
    | stroopwafel   | 71          | 8            | 5                     | 3             | 0             | 0                      |

  - **Suggestion:** (1) tell introduced and inherited labels apart on the page and in `cg effects`; (2) a list per project of the functions that introduce an effect, with how many inherit it from each; (3) later, point out long functions that introduce an effect as candidates for a split. As a hint, never as a score.
  - _Done 2026-12-23: (1) and (2), see "Where effects come in". Settings such as `pr-str` and `isa?` got their own label the same day. Open: (3)._

- **Walks through the code** (2026-12-22): does stepping through signing help you, is the picture right, and what comes next? The questions are in `walkthroughs.md`, Open questions.

- **Go or kill after M6? (raised 2026-12-20)** S5 failed its own criterion: at best 9% fewer tokens, no clear quality gain. Design §9 says to stop at "useful CLI for humans" then. Recommendation: follow it, so no M4b and no M7 on the strength of token savings. The one thing that could change this is a small follow-up, with the criterion fixed beforehand: wide-search tasks only, on a much larger repo, A against B3 and A2.
    - _Answer (Frank, 2026-12-21):_ "Keep going - one use case is for humans to be able to browse the code thru namespaces and dependencies, and get helpful walkthroughs of code." See Decisions.

- **Explanations for people: a story one level above the code (raised 2026-12-21, Frank).** Frank's ask, after trying the page: without reading the code, get a summary of each namespace, function or macro that says how it fits the bigger picture and what it contributes. Not only who depends on it, but _how_: how this function is used to build the ones that call it. Tell it as a story: who the players are, what each is responsible for, what it is for.
    - **Levels:** let the reader choose 101, 201 or 301. Proposal: 101 is the role in plain words, no code; 201 is how it works, the common path, and how callers use it, with a short example; 301 adds the branches, edge cases, side effects and the assumptions it relies on, with code.
    - **Thread of work:** how execution flows from an entry point. Usually there is a common path; some conditions send it down another branch. Show the common path first, and each branch as "usually X; when this condition holds, Y". Branch conditions come from the source (`cond`, `case`, `if`, multimethod dispatch values); see the selection criteria question below.
    - **Ingredients the graph already has:** callers and callees, namespace layers, effects with reasons, tests, docstrings. A model writes the prose from these plus the source, bottom-up as in O14 (design §11): callees before callers, so each explanation builds on the ones below it.
    - **Trust:** an explanation is pinned to the code it describes (`:var/hash`), says which model wrote it and when, cites lines, and shows as out of date when the code changes.
    - **First step (proposal):** a trial on one namespace (`signet.vault`): its story, and a few of its functions at all three levels, shown in the page. Frank judges whether it helps before anything is generated automatically.
    - **To settle:** which model writes them (local or Claude), and whether agents get them too.
    - _Answer (Frank, 2026-12-21):_ store the 101, 201, 301 and AI levels in the database, and have them vetted by another panel of AIs, to make sure they're correct and to offer alternative, possibly better narratives. Then: write the `signet.vault` trial and add it to the page. See Decisions.
    - **Trial, done 2026-12-21:** `docs/design/explain-trial/signet.vault.md`, 29 explanations written by Claude (this session) from the source, a few callers and the graph: the namespace at four levels; `sign`, `run-op`, `lending-provider`, `generate-signing-key!` and `destroy!` at four levels; threads of work for signing (`sign`) and a key's life (`generate-signing-key!`). Shown on the namespace and definition pages with a 101/201/301/AI switch, remembered across pages; definitions with explanations are marked in the namespace's list. Waiting for Frank's verdict.

- **How should the review panel work? (raised 2026-12-21)** Proposal, modeled on the S4 panel: each reviewer gets the explanation, the source it cites and the graph facts, blind to the other reviewers, and answers per claim: correct, imprecise or wrong, with a line number. It may also write its own version at the same level. Stored as reviews (verdict, notes) and as alternative explanations with their own author. Questions: which models (ChatGPT, Gemini, a local Qwen as observer, as in S4)? Show the best-reviewed version by default, or the newest? Who settles disagreements: Frank, as in S4, or a majority?

- **What does the first version for human readers look like? (raised 2026-12-21, after Frank's go)** Proposal, not started:
    - **Browse:** a read-only local web page: namespaces and their dependencies, then a namespace's vars, then one var with source, callers, callees and effects, all linked. Served by a Babashka client on 127.0.0.1 that queries the daemon, so the daemon stays on its Unix socket. This lifts the "no UI work" rule (design §3, `HANDOFF.md`) for this page only.
    - **Walkthroughs:** pick a var or namespace and get an ordered reading path, callees and types before what uses them, with a short explanation per step. The order and facts come from the graph; the prose is O14's written summary, pinned to `:var/hash` so it goes stale when the code changes.
    - **Order:** browsing first, then one trial walkthrough to see if it helps, then generation.
    - **To settle:** web page or terminal/Markdown output? Which model writes the prose (local or Claude)? How do we tell it helps? Suggested test: Frank uses it on one namespace they don't remember well and says whether they'd use it again.
    - **Existing milestones:** M4b would let readers follow links into libraries, so it fits after browsing; M7 waits until there is something worth installing.
    - _Answer (Frank, 2026-12-21):_ web page is fine; staying in the terminal is a great use case too, so keep it in mind as a follow-up. Still open: the test namespace, and which model writes the prose.

- **Start the agent with an `explore` packet instead of a search phase? (raised 2026-12-20, Frank)** Before the agent's first request, the harness runs `explore` on the task and puts the result in the context: exact source with line numbers, call paths, effects, callers and tests. The agent starts reading or editing at once and searches only for what is missing. The A/B didn't test this: its agents had to decide to call the tool themselves.
    - Why it could pay off: a session's fixed context (about 30k tokens in the A/B) is re-read on every request, so saving requests matters more than shorter search output.
    - Related: a pruned agent. A short prompt with only Bash and Read starts at 3.5k tokens, or 16.7k with signet's 29 KB `CLAUDE.md`. Projected from the A/B, not tested: pruning alone takes the grep baseline from 291k to 157k tokens at a 5k start.
    - To settle first: does `explore` pick the right vars from a task's wording (packet recall against the code the A/B agents ended up using)? That can be measured without running agents.
    - Limits: a wrong or oversized packet costs tokens on every request. As far as we know, Claude Code's Edit still wants a Read in the same session, so for edits the second read only goes away with our own agent loop.
    - A test would compare, all pruned: grep, `q`, and packet + grep; pass mark fixed beforehand.

- **Store the selection criteria with each implementation? (raised 2026-12-20, Frank)** The dispatch value for a `defmethod`, the type for a protocol implementation. Then an `implementations` query can list them, and calls whose criteria are visible in the source can be resolved to one method; the rest keep the union of all implementations. Not stored today. For multimethods the dispatch function matters too: `signet.key/classify-args` computes its value from argument count, a leading keyword and `:type` in a map. Related: destructured arguments (`[& [_ x d]]`, `{:keys [now]}`) carry the real signature, so optional keys and their defaults could be listed per arity. See H8 in `harder-tasks.md`.

- **Should `:eval` inherit load-time effects? (raised 2026-12-20, A/B T6)** When `requiring-resolve` or `require` names a namespace of the same project as a literal, its load-time effects could be added to the caller, and the load shown as a runtime edge in `ns_deps` (T7).

- **Closures are attributed to the function that defines them (raised 2026-12-20, S4 `lending-provider`).** A call inside a function literal counts for the enclosing var, as if the closure ran when the var is called: `(defn make-handler [] (fn [] (println "x")))` gets `:io/console`. `signet.vault/lending-provider` gets `:unknown/param` from its `store!` helper calling the `adopt!` parameter, though calling the constructor runs nothing. Safe (extra unknowns or effects, never a false pure) but imprecise. Escape analysis would fix it: a closure that's only returned or stored, never called in the body, contributes nothing to the definer; its effects belong to whoever calls it. Not planned yet. Also S4 `create-rest-router` (a Ring handler factory). Frank's follow-up: the returned closure is as pure as what it captures: `(defn make [f] (fn [x] (f x)))` is pure, and the fn it returns has `f`'s effects. Escape analysis alone would lose that; the full model gives a var a second set, the latent effects of the function it returns (its own body's effects plus those of the captured parameters), so `((make println) 1)` gets `:io/console` at the call site.

- **Callbacks stored in keyword slots (raised 2026-12-20, S4 vault functions).** `signet.vault/note-use!` calls `(:on-use @(:file v))`, a hook only `signet.vault.file/on-use` ever installs (auto-lock: clock check, may save the file and clear the vault). We report `:unknown/param`; the panel label is closed-world `#{:io/fs :nondet :state/read :state/write}`. Like the delay keys (D1), a keyword slot that only ever holds functions made by known constructors could give `(:slot …)` calls those functions' effects. Not planned yet.

- ~~S4 labels by a model panel (raised 2026-12-20, Frank).~~ Decided; moved to Decisions.

- ~~None open here;~~ The S0.4 task list has its own in `baseline-tasks.md`, the S4 sheet in `s4-labeling.md`.

- ~~**`deref` of a delay, future or promise (raised 2026-12-20, from the swe panel reply).**~~ Decided (D1); see Decisions. Our seed gives `clojure.core/deref` `:state/read` whatever it derefs. swe argues that forcing a `delay` (`@basis` in `build.clj`, the fact-store index in `stroopwafel.datalog`) memoizes a value and isn't a state read; a `future` or `promise` deref blocks on another thread, closer to `:concurrency`. Where clj-kondo or a local binding shows the deref'd value comes from `delay`, `future` or `promise`, we could give that deref its own effect (none, or `:concurrency`). Wait for the panel's verdict on those functions before changing the seed.
- **Which map keys does a function read and add? (raised 2026-12-22, Frank)** Clojure code passes maps along and adds keys on the way, and many functions look at only a few keys. That doesn't touch purity (the same input still gives the same output), but it is the implicit data contract: `authorize` needs `:user/id` and `:roles`, `enrich` adds `:session/expires`. Uses: impact of renaming a key, the thread of work in explanations (what each step reads and adds), cache keys. clj-kondo already reports keyword uses and `{:keys …}` destructuring, so a first version covering direct lookups, destructuring, `assoc` and `update` is cheap; keys passed on to other functions, computed keys and `select-keys` are the rabbit hole. Proposal: after P0, a first version that says what it doesn't cover. Worth it?
  - _Frank, 2026-12-22:_ yes, after P0.
  - Done 2026-12-22; see "Map keys per function" above.
- **What should a declaration without a pin mean? (raised 2026-12-22)** `^{:effects #{}}` in the source, or an entry with only `:effects`, still wins forever; `cg effects` just marks it `:unpinned-context`. So the error P1-a closes stays open for these. Options: keep it (the author is trusted), or treat it as doubtful whenever the code itself gives more effects than declared. Suggestion: keep it, but list unpinned declarations somewhere visible once a repo uses them.
- **Three follow-ups from P0 (raised 2026-12-22):**
  1. A function returning a new atom is labelled `:impure`, because `atom` carries `:concurrency` (Q13) and the views count `:concurrency` as impure; one returning a transient is `:read-only`. Keep, or count `:concurrency` from making an atom, ref or agent as safe, like `:state/new`? Suggestion: keep; a factory of shared state deserves a look.
  2. `format` by name: refine it to pure when the format string is a literal without locale-sensitive conversions (`%d`, `%f`, `%e`, `%g`, `%,`)? It makes 30 vars read state, `signet.encoding/bytes->hex` among them. Suggestion: yes, small.
  3. A short ClojureScript list (`clj->js`, `js->clj`, `array-seq`, …) so cljs-only names aren't `:unknown/core`. Suggestion: yes, with the map-keys work.
  - _Frank, 2026-12-22:_ 1: keep `:impure`. 2: yes. 3: yes. 2 and 3 are done; see Decisions.
- **`String/format` is still pure (raised 2026-12-22).** `(String/format "%d" …)` goes by the pure class `java.lang.String`, and the `.format` method is listed pure too, though both can use the default locale like `clojure.core/format`. The three test repos never call `String/format`. Give `String/format` `:state/read`? Suggestion: yes; leave `.format`, which is usually a `DateTimeFormatter`.
  - _Frank, 2026-12-22:_ yes, "read state" sounds right. Done; see Decisions.

## Decisions

- 2026-12-24: a new database avoids semaphore keys in use, and the daemon exits for a restart when its database can't be written any more. Why: on macOS another database can delete its semaphore (Frank agreed to both).
- 2026-12-24: a walk through a protocol starts with its goals and prerequisites, and shows what is proven at each step as a puzzle (Frank). Why: the goals are only reached together, with the last message. First the honest exchange; the attacker gets a walk later.
- 2026-12-24: a walk gives every key one name, used at all levels: `[eph-](pub|priv)-key-OWNER` for key pairs, `cek-N` for shared content-encryption keys (Frank asked for clear names and suggested `cek`). Why: "long-term key", "secret key" and "key 1" got mixed up, and the code's `sk` is a different key on each side.
- 2026-12-23: reading settings (`pr-str`, `format`, `isa?` and the like) gets its own label, `:state/settings`, apart from `:state/read` (Frank). Why: "reads state" should point to real program state. Changes the decisions of 2026-12-22 on `pr-str`, `satisfies?`, `format` and `*out*`; they still aren't pure.
- 2026-12-23: when we suggest splitting a function into a pure part and a thin `foo!`, the pure part is a `defn-` with a plain name, or `foo*`, not `-foo` (Frank). Why: a leading dash already marks protocol methods, as in signet.
- 2026-12-23: one data dictionary for all classification labels, shown on hover in the UIs (Frank). Why: a label is only useful when everybody reads it the same way.
- 2026-12-23: `:deterministic` means that the same argument values give the same result; logging, printing to the console and changing state don't rule it out (Frank). Why: they are side effects, but never decide the result. Safety to run is a separate question, answered by the effects.
- 2026-12-23: walks (one operation, step by step through the code) are the foundation for explaining a project (Frank, after trying the signing prototype). Why: a purpose gives the call graph a direction.
- 2026-12-22: `String/format` is `:state/read`, like `clojure.core/format` (Frank). Why: it uses the default locale too. By name only: a literal format string doesn't make it pure, and the `.format` method stays pure.
- 2026-12-22: the three P0 follow-ups (Frank): a function returning a new atom stays `:impure`; `format` with a literal, locale-insensitive format string is pure; a short list of ClojureScript-only core names. Why: a factory of shared state deserves a look; the other two remove noise without risking a false pure.
- 2026-12-22: go for P0 of `klara-lessons.md` (the reviewed `clojure.core` table, unlisted means unknown, local objects, false-pure tests), then a first version of map keys read and added per function. Why: Frank.
- 2026-12-22: arrays are values (design §7.1): making or copying one adds nothing; `:state/new` is only for reference types (`atom`, `ref`, `agent`, `volatile!`, `promise`, `transient`, `Matcher`). Why: Frank: judge by intent, not by `=`; a function given two arrays with the same bytes returns the same result. Writes to an outside array are still `:state/write`, so buffers are caught where they are filled.
- 2026-12-22: `:pure` means calling it changes nothing outside it and the same argument values give the same result (design §7.1); reading an argument, array or not, is no effect, and `aget` is pure (reverses round 2's Q3). Why: mutability is charged where it starts, at `:state/new` or `:state/write`, so callers that pass a private copy stay pure without per-parameter effects.
- 2026-12-22: `clojure.core` table, round 3 (Frank): `:state/new` and `:nondet/run` are the names; neither needs approval to run, neither is `:deterministic`; P0-b drops `:state/new` when the new object never leaves the function. Why: the same input must give the same result; what happens behind the curtain doesn't matter.
- 2026-12-22: `clojure.core` table, round 2 (Frank): relying on mutable or runtime state is `:state/read` (`aget`, `satisfies?`, `pr-str`, any dynamic var); a factory returning a new mutable object is not pure (new `:state/new`; atom, ref and agent also `:concurrency`); `hash` is the same only within one run (new `:nondet/run`); `sort` stays pure; writing to an argument is plain `:state/write`. Why: the result must depend only on the arguments, but changes invisible to the caller don't count. Details: `core-table-review.md`.
- 2026-12-21: explanations live in the graph database (`clj-codegraph.explain`): immutable, keyed by content, per target (namespace or var), aspect (overview or thread of work) and level (101, 201, 301, ai), with author and basis. Pinned to the code they describe (the var's source hashes, or the namespace's file blobs); when the code changes they are kept but shown as written for an earlier version. Reviews are separate records with a verdict (correct, minor issues, wrong) and notes. Daemon commands `explain`, `explain-add`, `explain-review`; `cg explain-add` reads Markdown. Why: Frank; explanations are graph-only data (design §6.3), and a panel of AIs should vet them and offer alternatives.
- 2026-12-21: go after M6, with human readers as a use case: browsing code through namespaces and dependencies, and helpful walkthroughs. Why: Frank; the A/B only measured agents, where codegraph gave no quality gain and saved few tokens, so the case for going on is what it does for people. Order of the next milestones is still open.
- 2026-12-21: browsing starts as a read-only local web page (bb client on 127.0.0.1); a terminal version is the follow-up, so what a page shows is kept apart from its HTML. Why: Frank; following links suits a page, but staying in the terminal is a great use case.
- 2026-12-20: packaging is milestone M7, after M6 and only on a go: clients and the MCP server as bbin-installed namespaces, the daemon as a release uberjar fetched by `cg-daemon install`, a Claude Code plugin for the MCP registration and skill, a version handshake in `ping`. Why: Frank; today everything runs from a checkout, which only works on this machine. If M6 says kill, it isn't needed.
- 2026-12-20: milestone order M5, M6, then M4b. Why: Frank: M6's go/kill answer comes first, and M4b is the more involved milestone; 11 of 13 A/B tasks stay on the repos' own code (T6 and T8 cross into libraries, so their effect answers will show `unknown/external` where M4b would analyze the library). M4b will include `clojure.core` as a library snapshot for navigation and signatures, with the seed kept authoritative for effects at the Java boundary.
- 2026-12-20: D3b, controlling other threads (stopping, interrupting, cancelling them, shutting down a pool) is `:concurrency`, mirroring "starting or controlling" processes for `:io/process`; being blocked by other threads stays no effect (D3). Seed: `interrupt`, `cancel`, `shutdown`, `shutdownNow`, `org.httpkit.server/server-stop!`. Why: Frank, on S4 `sente-browser stop!`: http-kit's stop closes every connection (sente's WebSockets) and shuts down the worker pool, ending other threads' work, which is more than closing a server. It also adds `:concurrency` to the four vault decisions (`hmac`, `sign`, `commitment`, `derive!`): the auto-lock's `lock-now!` interrupts the timer thread.
- 2026-12-20: instance methods `read` and `readLine` are `#{:state/read :state/write :unknown/java}` (were `:io/fs` and `:io/console`): they consume and advance a caller-owned reader, and what's behind it is unknown; `clojure.core/read-line` stays `:io/console`. Why: S4 `read-message!` reads a subprocess pipe; the name-only seed called it console and file I/O. In the sample only `read-message!` changed, now an exact match.
- 2026-12-20: calling a var whose value was computed, not literal data, adds `:unknown/dispatch` (`:var/value-literal?`, analyzer version 4). Why: S4 panel case `signet.vault/public-key-record`. Frank's test, same arguments, same answer?, gave `#{:state/read}`: byte material always yields the same key, but a nacljc secret is read in its current state, which destroy and wipe change. Our analysis said pure because `signet.impl` builds its backend facade as `(def ed25519-seed->public-key (f 'ed25519-seed->public-key))`: a value def, so calls through it looked effect-free. A false pure, and a gap in the same family as D1. Effect on the S4 sample: 7 functions gain `:unknown/dispatch`; `public-key-record` is no longer pure; 92 labeled, 67 exact, 0 false pure, unknown-only 11.5%.
- 2026-12-20: D2, looking up or observing an OS process (`ProcessHandle/of`, `current`, `isAlive`, `pid`) is `:nondet`; only starting or controlling one is `:io/process`. D3, locks and semaphores (`locking`, `Semaphore` acquire/release) carry no effect: the continuation gets no value from another thread; "may block" is not tracked. Both in `effects-seed.edn`, plus `clojure.tools.build.api` entries (`create-basis` `:io/fs :io/net`, the file tasks `:io/fs`). Why: Frank, on the S4 panel's definition questions. Effect on the S4 sample: 6 functions `:io/process` → `:nondet`, 5 vault functions lose the semaphore's `:unknown/java`, `save!` loses `:concurrency`, 3 build tasks get real effects instead of `:unknown/external`; 3 contested functions settled; 91 labeled, 67 exact, 0 false pure, unknown-only 10.6%.
- 2026-12-20: D1, forcing a delay has the effects of its body, at first force; it is never a state read by itself. Implemented in `clj-codegraph.delays`: `(def x (delay …))` keeps its body's effects on the var (not load time); `@x` on a known delay (delay def, let-bound delay, or a keyword that holds a delay in a map literal and never a state cell in that file) adds no `:state/read`. The keyword rule is a heuristic. Why: Frank, after reading both cases (`@basis` in `build.clj` does dependency resolution; `@(:index src)` in stroopwafel is a pure memoized index). Effect on the S4 sample: 6 functions lost a false `:state/read` (4 stroopwafel, 2 `build/install`); no other change; still 0 false pure; unknown-only 8 → 11 (10.6%), because 3 stroopwafel functions are now only `:unknown/param`.
- 2026-12-20: file-version keys carry the analyzer version (`analyze/analyzer-version`, now 3), and a re-indexed commit snapshot is re-pointed to the new file versions (`:reanalyzed`). Why: found while fixing D1: file versions were keyed by blob alone, so an analyzer change never reached files already stored. Bump the version whenever normalize's output changes.
- 2026-12-20: S4 panel voters are ChatGPT, Gemini and swe; Qwen4 (local) is an observer, recorded and compared but not voting. A function is settled when all voters agree on its real effects (`unknown/*` differences don't count); Frank answers three definition questions (D1–D3 in `results.md`) first, then the remaining disagreements. Why: Qwen4 matched the hosted models' agreed answers on 86% of functions against their 99% with each other; its run was a benchmark of the local model. Result: 88 of 104 settled, 16 contested, 0 false pure.
- 2026-12-20: S4 labels come from a blind model panel (Gemini, ChatGPT, Qwen via Devin; unanimous answer = label), with Frank deciding disagreements and spot-checking 3 unanimous answers. Why: 105 hand labels are too many for one person (5–10 is realistic); models agreeing blind is a reasonable proxy, and the spot checks estimate their shared blind spots. Packet: `docs/design/s4-panel/` (`bb tools/s4/panel.clj make|merge`; `sheet.clj score --panel docs/design/s4-panel`). The S4 report must say the labels are panel consensus, not the author's.
- 2026-12-19: daemon is JVM Clojure with Datalevin in-process (O2 → option 3). Why: the target is a reliable 24×7 service with many concurrent clients and ingestion workers, where the pod's request serialization, bulk slowness, API gaps and crash-on-OOM matter; agent query latency was fine either way.
- 2026-12-19: bb stays for CLI, MCP shim and workers; workers submit jobs and only the daemon opens the database. Why: fast client start, and a crashed worker can't damage the database.
- 2026-12-19: concurrent agent writes are a requirement; one write model for all writers (design §6.3): immutable content-addressed objects (put-if-absent), CAS-updated refs, daemon-only derived facts; jobs de-duplicated by output key, parallel work, one committer. Why: makes ingestion jobs, indexers and agents the same case, and confines conflicts to refs.
- 2026-12-19: `:unknown/param` uses the sound rule in design §7.3 (call position, threading, or passed to anything but a known non-calling fn); call-site resolution only if S0.3/S4 show it inflates the unknown share. Why: false "pure" is the dangerous error; measure before adding the most intricate part of propagation.
- 2026-12-19: value-def init effects are load-time effects of the namespace, and ns-less scripts get a path-based pseudo-namespace (design §6 Var, §7.3). Why: S0.3 showed both as sources of wrong effect sets (32 leaking value defs, 5 FQN collisions).
- 2026-12-19: snapshots stay explicit (design §6.1); Datalevin's WAL is not a history store. Why: its records are encoded key-value operations, old values aren't kept, and segments are garbage-collected.
- 2026-12-19: a FQN is a name, not an identity. Var versions are keyed by file version + FQN + `:lang`; `:var/fqn` is indexed, not unique; queries are snapshot-scoped; transitive effects are per snapshot entities; renames detected by source hash for diffs; annotations pinned to `:var/hash` and marked stale when it changes (design §6, §6.3, §6.5, §7.4). Why: a refactoring can change everything about the var behind a FQN, and multiple snapshots coexist.
- 2026-12-20: A/B checkers extract each answer three times and take the majority; ambiguous prompt readings accept either answer instead of being rewritten mid-phase. Why: one extraction flipped 5 of 90 verdicts; changing a prompt after runs exist would make them incomparable.

## Harder tasks: results (2026-12-21)

72 sessions, $60: eight tasks (`harder-tasks.md`) × grep (`PA`), `cg` (`PB1`), `cg q` (`PB3`) × 3, all with a pruned start and sandboxed. Tables: `bb tools/ab/report_hard.clj`.

| Arm | Success | Missed items | Tokens vs grep | Cost vs grep | Cost, tasks resampled | Time vs grep |
| --- | ------- | ------------ | -------------- | ------------ | --------------------- | ------------ |
| PA  | 24/24   | 1            | 1.00           | 1.00         | -                     | 1.00         |
| PB1 | 24/24   | 1            | 0.96           | 0.90         | 0.80–1.02             | 0.94         |
| PB3 | 24/24   | 0            | 0.98           | 0.89         | 0.80–0.99             | 1.13         |

**Verdict: no quality gain.** Grep missed 1 item in 18 list answers, so "at most half as many missed" has nothing to measure. `cg` fails it (1 against 1); `q` passes it only on paper (0 against 1). Tokens and H6/H7 success are within the mark for both. Token savings of 2–4% are also below the design's 10% kill line.

- **Why grep kept up:** in all 6 grep runs of H1 and H2 the agent wrote its own call graph from clj-kondo's analysis, then read the source for multimethods and protocols. What codegraph offers is a graph the agent can rebuild when it needs one.
- **Where codegraph is cheaper:** on those two tasks, cost was 20–33% lower and tokens 20–45% lower. A lead only: picked after the fact, two tasks, one repo.
- **Limits:** three small repos, one strong model, clj-kondo installed and on the PATH. A weaker model, no clj-kondo, or a repo too big to analyse on the spot wasn't tested.
- **codegraph gaps seen:** `cg diff --effects` misses H3's `read-message!`, because `SecureRandom` is `:unknown/java`; Java constructors aren't indexed (one `q` run on H1 said so and used a text search instead).

Corrections made after reading answers, for all arms:

- H1's key grew from 35 to 46: 11 functions that connect through a multimethod or protocol, confirmed in the source. Only an answer's main list counts; functions it sets apart as conditional (subprocess, DNS, whichever tool is registered) are left out.
- H2: `log-calculation` and `calculate-handler` became optional, because an end-to-end test reaches them over HTTP. Grep had set them aside for that reason, so the first pass's "grep misses two" was my key's mistake. Eight functions that write database files through Datalevin became optional too.
- H8: the checker matched calls by their code instead of file and line. No answer was wrong.

These corrections decide the outcome: under the first keys and checkers most H1, H2 and H8 runs failed, in every arm.

Run notes: 6 sessions cut off by the usage limit were rerun (originals in `runs-cutoff/`). No transcript mentions the keys or this repo's docs. Sessions shared `/tmp` and reused some file names; each wrote its files before reading them.
