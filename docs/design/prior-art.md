# Prior art: SpannerCG, clojure-lsp, tree-sitter, clj-surveyor and clj-codegraph

Status: draft for Frank's review, 2026-12-19. Requirement (Frank): compare with Google's Spanner code graph, clojure-lsp and tree-sitter (used for Clojure before), and learn from their feature sets.

Sources for SpannerCG:
- Blog post, 2026-12-18: "Cut AI coding agent token costs with code graphs on Spanner".
- Repo `cloudspannerecosystem/spannercg` at its 2026-12-17 state:
  - Read: README, plugin skill and rules, MCP tool definitions (`src/mcp/tools.ts`), server instructions, SQL schema, evaluation cases, CHANGELOG.
  - Not read: the extraction and resolution code in depth.

## What SpannerCG is

- **Basics:** an open-source (MIT) code-graph indexer plus MCP server, written in TypeScript. It's derived from Colby McHenry's CodeGraph and was published 2026-11-30.
- **Indexing:** a platform team indexes each repo once, usually in CI. Indexing uses tree-sitter for 26 languages, plus optional SCIP files for compiler-verified references in 9 of them.
- **Serving:** the graph is pushed to a shared Cloud Spanner instance, and every engineer's agent reads it. A local mode uses SQLite or Spanner Omni.
- **Clojure:** not supported.
- **Data model:**
  - `nodes`: kind, name, qualified name, file, span, docstring, signature, visibility, flags, decorators, type parameters, return type.
  - `edges`: source, target, kind, line/col, metadata, **provenance**.
  - `files`: path, content hash, errors.
  - `unresolved_refs`: with candidates.
  - Full-text search over name, qualified name, docstring and signature, plus an identifier-segment vocabulary (camelCase pieces).
  - Files are keyed by path: **one current version per repo**, no history.
- **Agent interface:** nine MCP tools are defined (`explore`, `node`, `search`, `callers`, `callees`, `impact`, `files`, `status`, `list_repos`), but **the default surface is `spannercg_explore` alone**. The others are hidden unless an environment variable lists them, and the server instructions are written to name only `explore`.
- **`spannercg_explore`:**
  - Takes a natural-language question or a bag of symbol and file names.
  - Returns, in one capped call (default 12 files):
    - the verbatim, line-numbered source of the relevant symbols grouped by file, in the same format as Claude Code's Read tool, so it's safe to Edit from;
    - the call paths among them, including dynamic dispatch;
    - a blast-radius summary of dependents and test coverage.
  - The instructions tell the agent to treat that source as already read and never re-verify it with grep.
- **Claims:**
  - "Up to 50% fewer tokens and up to 65% fewer tool calls", from internal A/B tests against standard file search on open-source repos.
  - No task list, success rates, run counts or variance are published.

## SpannerCG side by side

Sources for clojure-lsp: version 2026.10.15 (bundling clj-kondo 2026.08.05) as installed here, its CLI help, and our own use of it in S1.

| Area                | SpannerCG                                                                    | clj-codegraph                                                                                              |
| ------------------- | ---------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------- |
| Languages           | 26 via tree-sitter; SCIP for 9                                               | Clojure only (clj, cljs, cljc), via clj-kondo, which resolves aliases, macros (`lint-as`) and reader conditionals |
| Accuracy check      | Search-precision eval cases; "refs resolved" and SCIP-coverage metrics        | S1: 99.1% recall, 99.4% precision of callers against clojure-lsp                                          |
| Versions            | One current state per repo, synced on merge; staleness banners for local edits | Commit and worktree snapshots, var versions keyed by content, snapshot-scoped queries, diffs (§6.5)        |
| Semantics           | Structure and calls; return type and signature as text                         | Effects and purity with witnesses (§7), types per arity from several sources (O11)                        |
| Agent writes        | None; agents only read                                                        | Concurrent annotations and overrides with a write model (§6.3)                                             |
| Query surface       | One composite tool by default; 8 more on request                               | About 10 named operations plus read-only Datalog (`q`), as CLI, skill and MCP (§8.1)                       |
| Natural-language    | FTS + identifier segments; NL questions go straight into `explore`            | `find` by name; docstring full-text in the schema; no NL entry point                                       |
| Dynamic dispatch    | "Synthesizers" per framework (callbacks, routes, event buses, DI)             | `:unknown/param` evidence; protocol impls and multimethods from clj-kondo; no registry resolution yet       |
| Cross-repo          | Shared instance; query repos you haven't cloned (source storage opt-in)       | Planned: dependency snapshots (M4b)                                                                         |
| Deployment          | Cloud Spanner (Enterprise, autoscaling 1–3 nodes) or local                     | One local JVM daemon, Unix socket, 127.0.0.1 only                                                          |
| Evaluation          | Internal A/B, headline numbers only                                           | Planned A/B with 13 tasks, independent success checks, 3 runs per arm, four front-door arms (baseline-tasks.md) |

## What to learn from SpannerCG

Ordered by expected value for G1–G4 and the A/B.

1. **A composite `explore` operation, and test it as its own arm.**
   - Their design bet is that one call returning the source, the paths among the hits and the dependents beats several fine-grained calls. They went as far as hiding the fine-grained tools.
   - That's a direct challenge to our §8 operation set. It's also cheap for us to build on top of the existing operations: resolve names, pull `source` for each hit, `callers`/`callees` among the hits, `impact` summarized, under a size budget.
   - Proposal: add `explore` as an operation and an arm **B4: explore only** in the front-door phase of the A/B (O9). The phase answers which door works; B4 answers whether fewer, bigger tools beat more, smaller ones.
2. **Read-equivalent source output.** Return source in the same line-numbered format Claude Code's Read tool uses, and say in the instructions that it counts as read. Re-reading the same file is the token leak they're closing. Our `source` returns plain text today, so this is a change to output format only. (Not to be confused with plain-language summaries of what a function does; those are a separate proposal, O14 in the design doc.)
3. **Staleness, stated per result.** They flag files edited since the last sync. Our snapshots can do better: every result already belongs to a file version, so a response can say "this file changed in the worktree after snapshot X" or point to the live snapshot. That falls out of M4's watcher.
4. **Instructions that name anti-patterns.** Their server instructions say what not to do: grep first, re-verify results, reconstruct a flow by hand. That's worth copying into our skill text and tool descriptions, which feed S6 (do agents pick the tools unprompted?).
5. **Provenance on edges.** Each edge records where it came from (tree-sitter, SCIP, synthesized). We record sources for effects and types already. Usages should get the same: clj-kondo, span attribution, protocol or multimethod dispatch, a synthesized registry edge. Then an agent can weigh an edge, and the S1-style checks can be split by source.
6. **Synthesizers for Clojure's dynamic dispatch.** Their per-framework synthesizers are the counterpart of our `:unknown/param` problem. S0.3 found about 47 of 66 `:unknown/param` vars in bb-mcp-server come from runtime dispatch (the handler registry, module lifecycle maps, callbacks). Clojure candidates:
   - registries built with `swap!` / `assoc` of fn values under keyword keys
   - Ring and Reitit route tables
   - re-frame events and subscriptions
   - Integrant and Mount systems

   Each would add synthesized call edges with provenance `:synthesized`, and could turn many `:unknown/param` results into concrete effects.
7. **Tests in the blast radius.** `impact` could report which tests reach a var, directly or through callers up to a few hops. They found that checking only direct test callers wrongly flagged about 40% of helpers as untested, and fixed it with a 3-hop search. We already have `:var/test?` and transitive callers, so this is a small addition.
8. **Unresolved references as a quality number.** Their status page explains its unresolved count and lists the top contributing names. Our `?/name` targets and `:unknown/external` effects deserve the same treatment in `stats`, which also helps decide which dependency snapshots (M4b) to index first.
9. **Natural-language entry.** Identifier segments (`verify-edn` → `verify`, `edn`), full-text over docstrings, and ranking by "corroboration", meaning several query terms hitting connected symbols. Ours: `find` matches names only.
10. **Cross-repo without a checkout.** This confirms the M4b direction. Their opt-in source storage is a reminder that a dependency snapshot should store source too, so `source` works for a library you never cloned.

## What we do that SpannerCG doesn't

- **History and branches:** snapshots per commit and worktree, var versions keyed by content, and diffs between versions. SpannerCG keeps one current graph and warns about drift.
- **Effects and purity, and types per arity:** the core of G2. SpannerCG has structure only.
- **Agents as writers:** annotations, effect overrides and job records, with a concurrent write model.
- **Ad-hoc Datalog (`q`)** for questions no named operation covers.
- **Clojure accuracy:** clj-kondo resolves macros, aliases and reader conditionals. Tree-sitter-based tools see Clojure as lists of symbols, which is likely why Clojure isn't on their language list.

## clojure-lsp

**What it is.** The standard Clojure language server, built on clj-kondo's analysis, the same engine our indexer uses. It runs in two ways:
- **As an editor server:** definition, references, incoming and outgoing call hierarchy, hover (docstring, arglists), document and workspace symbols, reference-count code lenses, diagnostics including unused public vars, and many refactorings (rename, clean-ns, extract function, threading, add missing require, …).
- **As a CLI:** `references`, `rename`, `clean-ns`, `diagnostics`, `format`, and `dump`, an experimental export of classpath, source paths, the namespace dependency graph and clj-kondo's analysis.

It also analyzes the project's dependencies from the classpath, so references into jars work.

| Area                | clojure-lsp                                                                       | clj-codegraph                                                                     |
| ------------------- | --------------------------------------------------------------------------------- | --------------------------------------------------------------------------------- |
| Engine and accuracy | clj-kondo analysis                                                                | clj-kondo analysis plus edamame; S1 matched clojure-lsp's references at 99%       |
| Dependencies        | Analyzed from the classpath, cached per jar                                       | Planned (M4b)                                                                     |
| State               | The working tree now, in memory, updated as files change; no history               | Commit and worktree snapshots, var versions, diffs                                |
| Clients             | One editor (or one CLI run) per project                                           | One daemon shared by many agents and processes                                    |
| Query surface       | Fixed LSP requests; CLI covers references, rename, diagnostics, dump; no query language | Named operations plus Datalog                                                     |
| Semantics           | Structure; types only as clj-kondo diagnostics                                    | Effects, purity, types per arity                                                  |
| Writes source       | Yes: rename, clean-ns, format and other refactorings                              | No (stage 1 rule); agents write graph data only                                   |
| Cache location      | `.lsp/.cache` inside the project                                                  | Outside indexed repos; nothing written there                                      |
| Latency (CLI)       | `references` on signet: 3.8 s cold, 1.0 s with its cache (measured on an export)  | 60–120 ms per `cg` call (M2)                                                      |

**What to learn from it:**
1. **Dependency analysis.** clojure-lsp solved classpath discovery (deps.edn, Leiningen, bb.edn, shadow-cljs) and per-jar caching. That's exactly M4b. Read its approach before designing ours, and consider reading its `dump` output, rather than re-deriving everything. Its cache lives in the project, though, so it would have to run on a copy, as in S1.
2. **It's the edit tool agents already have.** For rename and namespace cleanup, `clojure-lsp rename` and `clean-ns` are mature. clj-codegraph shouldn't reimplement them; its role in edit tasks is telling the agent what an edit will affect (impact, effects, types), then letting clojure-lsp or the agent make the change.
3. **A fair A/B needs it as a competitor.** Design §12 asks what it would take to build on existing tools instead. The cheapest alternative to clj-codegraph is giving the agent the clojure-lsp CLI. Proposal: add arm **A2: A + clojure-lsp CLI** (references, rename, diagnostics, through a short skill) to the front-door phase. If B arms don't beat A2 on the navigation and impact tasks, our structural operations add little, and the value has to come from effects, types and history.
4. **Its gaps are our scope.**
   - It has no history: no "what did this var look like at commit X", no diffs.
   - It isn't built for many concurrent clients.
   - It has no effects or purity.
   - It has no query language.
   - It costs 1–4 s per CLI call, against our ~0.1 s.

   Those are exactly what G1–G4 and the daemon add.

## tree-sitter

**Earlier use.** In `franks42/mcp-nrepl-joyride` (Aug 2025), Claude Code used an MCP tree-sitter server with the Clojure grammar (`sogaiu/tree-sitter-clojure`). The findings, in `docs/TREE-SITTER-*.md` and `docs/CLOJURE-TREESITTER-QUERIES.md` there:
- Parsing worked.
- The server's symbol, usage and dependency tools had no Clojure templates, so `get_symbols` failed.
- The grammar is deliberately syntactic: `list_lit`, `sym_lit`, `vec_lit` and so on, with no notion of function or namespace.
- Hand-written queries, borrowed from nvim-treesitter's `highlights.scm` (a list starting with `defn`, `ns` and so on), gave pattern matches with known false positives: macros, redefinitions, a `defn` in a quoted list.
- Conclusion then: tree-sitter for quick syntactic patterns, clojure-lsp for semantics; don't replicate LSP features.

**The Clojure layer we added: `franks42/mcp-server-tree-sitter-clj`** (Aug 2025, a fork of `wrale/mcp-server-tree-sitter`, 10 commits ahead). It made the results more useful for Clojure in three ways:
- **Nine Clojure query templates** (`language/templates/clojure.py`): functions (`defn`, `defn-`, `fn`), namespaces, imports (`require`, `import`), macros, protocols and types, and more. `get_symbols` and the template tools then worked for Clojure.
- **A Clojure analyzer** (`clojure_analyzer.py`, about 3,400 lines of Python over tree-sitter nodes, partly regex on node text):
  - functions with arities and docstrings; namespaces and their dependencies, including transitive trees;
  - macros, threading forms, protocols and types with their methods;
  - destructuring patterns and their complexity;
  - core.async patterns (go blocks, channel operations);
  - **atom, ref, agent, var, volatile and transient operations, classified as mutating or not**;
  - call tracing per function with simple call-graph metrics;
  - an idiom summary (threading, nil handling, collection and control-flow idioms).
- **S-expression navigation:** the s-expression at a position, its matching paren, and moving to parent, child or sibling forms, with context and suggestions for that form. This is the structural editing aid an agent needs and text tools lack.

It was validated on the mcp-nrepl-joyride codebase: a 79,427-character file parsed instantly, all 16 `tool-*` functions were found, and queries ran under 50 ms.

**What this means for clj-codegraph:**
- The fork reached for semantics the grammar doesn't have: which call mutates state, which namespace depends on which. clj-kondo gives us those resolved (aliases, macros via `lint-as`, reader conditionals), where the fork matched names. Its regex detectors can't tell `swap!` from a local named `swap!`, or see through an alias.
- **Its state and async catalog is a useful cross-check for our effect seed table.** Our seed didn't list 7 functions from its catalog, so they fell through to "clojure.core is pure": `await`, `agent-error`, `restart-agent`, `set-error-handler!`, `set-error-mode!`, `with-redefs`, and `await-for` (in its async patterns). Checking the entries near them turned up 6 more. The full list, 12 in `clojure.core` and 1 in `clojure.pprint`:
  - `await`, `await-for`
  - `with-redefs`, `with-redefs-fn`
  - `set-error-handler!`, `set-error-mode!`, `restart-agent`, `agent-error`
  - `set-validator!`, `var-set`, `push-thread-bindings`, `pop-thread-bindings`
  - `cl-format`

  None is used in the three test repos except one `with-redefs` in a signet test helper, so adding them doesn't bias the S4 labels. They're added to `resources/effects-seed.edn`.
- **S-expression navigation maps to a cheap operation for us:** "what's at path:line?" returns the enclosing var version and top-level form with spans, from data we already store. It's useful for staleness checks and edits. I've added it to the lessons list.
- Idiom and complexity metrics: not a stage 1 goal.


**What has changed since.**
- SpannerCG is built entirely on tree-sitter, and has no Clojure support. Our design doc (§1) gives the reason: aliases, `defmethod`, protocols and var-defining macros all look like plain lists to a generic parser.
- clj-codegraph chose clj-kondo (semantics) plus edamame (forms, spans, hashes), and S1 shows that works at 99%.

**Where tree-sitter could still help:**
1. **Broken files.** tree-sitter parses incomplete code and marks the error nodes. edamame fails the whole file. M1 had 0 parse errors in the three repos, but a live worktree mid-edit will have them. Fallback today: the file version is stored with `:fv/status :parse-error`, and clj-kondo still reports what it could analyze.
2. **Exact concrete syntax** (comments, whitespace, byte ranges) for structural edits in a later stage. For Clojure, rewrite-clj does this natively and is what clojure-lsp's refactorings use, so it's the better choice when edits come.
3. **Mixed-language repos** (bb-mcp-server has 12 JS, HTML and CSS files next to about 300 Clojure files): outside stage 1's scope.

**Recommendation** (agreed with Frank 2026-12-19): no tree-sitter in stage 1. Revisit only if parse errors in live worktrees turn out to matter (M4 will show that); use rewrite-clj, not tree-sitter, for any later source edits.

## clj-surveyor

`franks42/clj-surveyor` (Oct 2025) analyzes a Clojure codebase as a dependency graph, built in a running REPL over nREPL, with clj-kondo and a Datascript store. Features:
- dependencies and dependents in both directions;
- cascade impact of a change;
- refactoring metrics;
- stale (unused) functions;
- architectural roles: hub, bridge, leaf.

Its README reports 25–100× faster analysis through a persistent nREPL connection than starting fresh each time.

**What this means for clj-codegraph:**
- It's the closest ancestor: graph, impact and unused, in a Datalog store, built on clj-kondo. clj-codegraph adds versions (snapshots, var versions), effects, types, concurrent writers, and an always-on daemon in place of a per-session REPL.
- **Runtime as a source.** clj-surveyor reads the live REPL. That's the missing piece named in O11 and in §7.3's runtime note: the REPL can resolve what static analysis can't. That covers which function a registry key holds (`:unknown/param`), the actual types of arguments and returns, and dynamically created vars. A later stage could import REPL observations as another fact source, with provenance `:runtime`, pinned to the var hash like annotations.
- **Hub, bridge and leaf roles** come cheaply from our caller and callee counts. They could go into `def` or `ns` output to help agents rank what matters.

## Published comparisons (2026-12-20)

Looked up after the A/B (`notes.md`, phase 2) to see whether others found the same. "Read" says how much of the source was checked; most are preprints or vendor posts.

| Source | Setup | Result | Read |
| ------ | ----- | ------ | ---- |
| [Does a Language Server Save Tokens for Coding Agents?](https://arxiv.org/html/2608.13568v1) (preprint, small samples) | grep vs LSP, three Claude models, Python and TypeScript | finding code: LSP +6% tokens on Opus, +118% on Sonnet, −26% on Haiku; references: precision 1.00 vs 0.76 at about 19% more tokens; multi-file renames: grep did best | abstract, main results |
| [Code Isn't Memory](https://arxiv.org/abs/2606.22417) (preprint) | structural index on or off inside one agent, plus a separate grep agent; SWE-PolyBench Verified, SWE-bench Pro, Opus 4.7 | with the index: more issues resolved, no cost penalty; no worse than the grep agent | abstract |
| [Codebase-Memory](https://arxiv.org/abs/2603.27277) (preprint by the tool's authors) | tree-sitter graph over MCP vs a file-exploring agent, 31 repos | 10× fewer tokens, answer quality 83% vs 92% | abstract |
| [MCP vs. CLI](https://labs.scale.com/blog/mcp-vs-cli) (Scale Labs) | the same tools through MCP or CLI, 50 long tasks | newest models succeed about equally; MCP cheaper with Opus 4.8 in Claude Code, CLI cheaper with GPT-5.5 | most of the post |
| [We removed 80% of our agent's tools](https://vercel.com/blog/we-removed-80-percent-of-our-agents-tools) (Vercel) | many special tools vs shell + SQL | 37% fewer tokens, 5/5 vs 4/5 correct; five queries only | whole post |
| [SM3-Text-to-Query](https://arxiv.org/html/2411.05521) (NeurIPS 2024) | the same questions in four query languages, 2024 models | best model with schema only: SQL 47%, Cypher 34%, MongoDB 22%, SPARQL 3%; tracks how common a language is online; examples help the rare ones | abstract, that result |
| [Natural Language Access to Domain-Specific Metadata](https://arxiv.org/html/2607.18029) (preprint) | text to SPARQL vs SQL on one metadata set | SPARQL 100% (21 questions), SQL 57%; removing the schema's comments costs SPARQL 19 points | parts; the SQL figure from a search summary |

What we take from it:

- The LSP study's explanation fits our result: structure helps when names are noisy, whatever the language. With distinctive names grep was already precise and LSP added nothing; on a repo with names like `html` and `stream` LSP was more accurate and used 12% fewer tokens. Our repos have mostly distinctive names.
- Not found: a controlled study of a raw query language against dedicated tools, or any comparison of LLMs writing SQL and Datalog. In our A/B `q` was cheapest, but the difference could be chance.

## Open questions

- ~~Add `explore` (composite, budgeted, Read-format source) as an operation in M5, and arm B4 "explore only" to the A/B's front-door phase?~~ Yes, see Decisions.
- Which of lessons 2–9 belong in stage 1, and which later? My suggestion:
  - Stage 1: 2 (output format), 3 (comes with M4), 4 (skill text), 5 (a usage attribute), 7 (small), 8 (small).
  - Later: 6 (synthesizers), 9 (natural-language search), 10 (M4b already).
- ~~Add arm A2 "A + clojure-lsp CLI" to the A/B's front-door phase, as the cheapest existing alternative?~~ Yes, see Decisions.
- For M4b, start from clojure-lsp's classpath discovery and `dump` output instead of building our own?
- ~~tree-sitter: agree to leave it out of stage 1, with rewrite-clj as the tool for any later source edits?~~ Decided, see Decisions.
- ~~Add an `at` operation (path:line → enclosing var version and form), from the tree-sitter fork's s-expression navigation, in M5?~~ Yes, see Decisions.
- ~~Runtime facts from a REPL (clj-surveyor's approach) as a later-stage fact source with provenance `:runtime`?~~ Yes, see Decisions.
- Their headline numbers have no published task list or success rates. Should our A/B report include a SpannerCG-style headline (token and tool-call reduction) next to the success-checked results, so the two can be compared?

## Decisions

- 2026-12-19: no tree-sitter in stage 1; rewrite-clj for any later source edits. Why: tree-sitter for Clojure is syntactic only (mcp-nrepl-joyride and mcp-server-tree-sitter-clj, 2025), and clj-kondo already gives resolved semantics.
- 2026-12-19: add `explore` in M5 and A/B arms B4 (explore only) and A2 (baseline + clojure-lsp CLI); details in `baseline-tasks.md`. Why: SpannerCG's one-tool bet and the cheapest existing alternative both need testing.
- 2026-12-19: add an `at` operation in M5: path and line (optionally column) → the enclosing var version and top-level form, with spans. Why: structural navigation for edits and staleness checks, from data already stored (tree-sitter fork's s-expression navigation).
- 2026-12-19: facts observed in a REPL become a later-stage fact source (provenance `:runtime`, pinned to the var hash like annotations). Why: the REPL resolves what static analysis can't, such as registry contents for `:unknown/param` and actual argument and return types (clj-surveyor, O11).
