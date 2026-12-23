# Hand-off: lessons from Klara for the effect analysis

**For:** Claude Code on Frank's laptop
**Date:** 2026-12-22. **Based on:** `m1-indexer` at `0497b8d`
**Source:** a review of [replikativ/klara](https://github.com/replikativ/klara) at `ddaac3b`, a Clojure dialect with its own effect analysis (`src/klara/compile/facts.clj`) and a checker for optimized code
**Status:** proposals. The analysis and its seed table are unchanged. This branch adds this document, a pointer in `HANDOFF.md`, an entry in `notes.md`, and a **draft** `clojure.core` table with its test (`resources/effects/clojure.core.edn`, `core_table_test`). Nothing loads the table yet.

## Summary

Comparing the two effect analyses turned up false "pure" results in ours. They matter because "pure" is meant to mean "safe to evaluate without approval" (design §7.1, O6).

1. **`signet.vault/wipe!` and `signet.impl.jvm/destroy-material!` are labelled `:pure`.** Both overwrite key material. Their docstrings say "Impure".
2. **The cause is a default.** Any `clojure.core` var missing from the seed table counts as pure. Klara does the opposite: a function it doesn't know is `:outside`, its worst class.
3. **A declared-pure function stays pure when a function it calls starts writing files,** and so do its callers.

| Priority | Change | Why |
| -------- | ------ | --- |
| **P0-a** | Unlisted `clojure.core` var → unknown, with a reviewed pure list | closes the whole class of error |
| **P0-b** | Writes to an object allocated in the same call don't count | without it, P0-a makes pure helpers look impure |
| **P0-c** | Test against docstring labels and a list of known-impure functions | an independent check that is already in signet |
| **P1-a** | Pin declarations to what the function calls, not only its own source | closes the stale-declaration error |
| **P1-b** | State what `:pure` does and doesn't promise | reordering and caching need more than purity |
| **P1-c** | Effects for the libraries the repos use most | most `:unknown/external` comes from about six libraries |
| **P2** | Effects by path (normal or error); per-parameter effects; a marker for dynamic code | useful to readers, but small gains in the current repos |

Do P0-a, P0-b and P0-c as one change, after Frank has reviewed the draft table. None of this affects the S5 token result. It makes the effect labels on the browsing page and in the fact cards trustworthy.

## Evidence

Everything here was run on 2026-12-22 against `0497b8d`, with the real indexer and Datalevin 1.2.13, on JDK 21 and Linux. The effects, normalize, index and query tests passed before any probing (25 tests, 159 assertions).

### Probe functions

A scratch namespace of small functions (appendix A) was indexed. All of these came out `:pure` with an empty effect set:

| Group | Functions called |
| ----- | ---------------- |
| Write to an argument (7) | `aset`, `aset-byte`, `Arrays/fill`, `Arrays/sort`, `sort` on an object array, `conj!`, `assoc!` |
| Global or runtime state (10) | `derive`, `add-tap`, `remove-method`, `ensure`, `var-get`, `extend`, `gensym`, `in-ns`, `ns-map`, `refer` |
| I/O (6) | `file-seq`, `line-seq`, `read`, `compile`, `cheshire.core/generate-stream`, `cheshire.core/parse-stream` |
| Call a function they were handed (8) | `reductions`, `tree-seq`, `complement`, `sort` with a comparator, `walk/postwalk`, `str/replace` with a function, `sequence`, `into` with a transducer |

Controls behaved: `mapv` with a parameter gives `:unknown/param`, and `swap!` gives `:state/write`.

There are three separate causes:

- `:pure-namespaces` contains `clojure.core`, `clojure.walk` and `cheshire.core`, so whatever isn't listed is pure. `clojure.core` has 679 public vars; 561 are in neither `:vars` nor `:hofs`.
- `:pure-classes` contains `java.util.Arrays`, which has `fill`, `sort`, `setAll` and `parallelPrefix`.
- **The code differs from the design.** §7.3 and the 2026-12-19 decision say a parameter passed to *anything but a known non-calling function* adds `:unknown/param`. `params/walk-hits` flags it only for functions listed in `:hofs`, so an unlisted higher-order function is a false pure.

This has happened before. `notes.md` ("Prior art") records 13 missing effectful functions found by chance, and `public-key-record` was another false pure. Adding entries one at a time doesn't end it.

### Effect on the real repos

The same snapshots were classified with the current seed and with a trial seed (appendix B):

| Repo | Commit | Vars | Pure now | Pure with trial seed | Vars whose effects changed |
| ---- | ------ | ---- | -------- | -------------------- | -------------------------- |
| signet | `ec08f9f` | 553 | 203 | 198 | 20 |
| bb-mcp-server | `638abc0` | 1,982 | 704 | 704 | 14 |
| stroopwafel | `4d432fb` | 71 | 47 | 47 | 0 |

(`:clj`, non-macro vars; namespaces with `test` or `user` in the name left out, so counts differ slightly from the tables in `notes.md`.)

No var lost an effect. Five signet vars stopped being pure:

| Var | Writes to | Verdict |
| --- | --------- | ------- |
| `signet.vault/wipe!` | its argument | **was a false pure** |
| `signet.impl.jvm/destroy-material!` | its argument | **was a false pure** |
| `signet.impl.jvm/le-bytes->bigint` | an array it allocated | really pure |
| `signet.session/aead-nonce` | an array it allocated | really pure |
| `signet.vault.file/nonce` | an array it allocated | really pure |

The last three are why P0-b has to come with P0-a.

**S4 isn't contradicted.** It found 0 false pures in 104 sampled functions. By the usual rule of three that still allows a rate up to about 3%, and the sample simply didn't contain these two.

### signet's docstrings as labels

By convention (`CLAUDE.md` in signet), its docstrings say `Pure.` or `Impure: …`. That gives 337 labelled functions at no cost, compared with the analysis:

| Docstring | Analysis says | Current seed | Trial seed |
| --------- | ------------- | ------------ | ---------- |
| Impure | pure | **4** | 2 |
| Impure | effects | 192 | 195 |
| Impure | unknown only | 19 | 18 |
| Pure | pure | 60 | 57 |
| Pure | unknown only | 56 | 47 |
| Pure | effects | 6 | **18** |

- The 4 are `wipe!`, `destroy-material!`, `signet.session/fresh-marker` and `signet.vault/new-gate`. The last two return a new mutable object (a marker, a lock). That is a definition question, see P0-b.
- The rise from 6 to 18 is the price of P0-a alone. All 12 come from writes to locally allocated arrays, directly or through a callee. Most also carry `:unknown/java`, so P0-b removes the false write but won't make them all `:pure`.

The docstrings aren't ground truth: they can be wrong, and whoever wrote them may share our blind spots. Use a mismatch as a reason to look, not as a verdict.

### A declaration outlives its reason

`a.b/top` calls `a.b/f`, which calls `a.c/g`. `effects.edn` declares `a.b/f` pure, pinned to its hash. Then only `g` was changed, to call `spit`:

| Var | Result | Should be |
| --- | ------ | --------- |
| `a.c/g` | `[:io/fs]` | correct |
| `a.b/f` | `[]`, declared, not marked stale | flagged |
| `a.b/top` | `[]`, **inferred** | flagged |

The pin covers only the source of `f`. The declaration also drops its call edges, so nothing downstream can notice. `^{:effects …}` metadata drops them the same way (read in the code, not run).

## Recommended changes

### P0-a. Unlisted means unknown

- Take `clojure.core` out of `:pure-namespaces`. List its pure vars in `:pure-vars`.
- An unlisted core var gives a new effect, `:unknown/core`, so the gap is visible and countable.
- The review is small. The three repos use 291 core names, 226 of them in neither table, and 51 of those are macros or special forms. That leaves **175 functions and dynamic vars** to classify.
- Give macros their own short list (`let`, `when`, `->`, …), so they don't flood the results with `:unknown/core`.
- Do the same for `java.util.Arrays`: drop it from `:pure-classes` and list `copyOf`, `copyOfRange`, `equals`, `hashCode` and `toString` as pure statics.
- Check the other whole-namespace entries too. `cheshire.core` and `clojure.walk` are wrong today; `malli.core`, `clojure.test` and `edamame.core` weren't checked.
- **Unknown taints callers** (Frank, 2026-12-22). A function that can reach an unlisted or unanalysed one is unknown too, however far away. Propagation already does this; the core default was the hole.
- Bring `params.clj` in line with §7.3: a parameter passed to a core function that isn't on the pure, non-calling list adds `:unknown/param`.
- Bump `analyze/analyzer-version` for the `params.clj` change: that evidence is stored in the file versions. Seed effects are computed on demand, but the daemon caches them, so restart it.

**Watch out:** `:hofs` uses fixed argument positions, which is wrong for some functions. In `(sort xs)` position 0 is the collection; in `(sort f xs)` it is the function. The trial seed got this wrong and may have caused the extra `:unknown/param` on `nrepl-cli/cmd-vars` and `-main`. Make positions depend on the argument count, at least for `sort` and `into`. For `str/replace`, position 2 calls a function only sometimes.

**The draft table** (`resources/effects/clojure.core.edn`) covers all 679 public names of Clojure 1.12.4 plus the special forms. Start with its `:review` map: 13 choices for Frank to confirm. What wiring it in needs:

- **Look up by argument count.** `re-find` with one argument advances a `Matcher`; with two it is pure. `derive`, `read`, `parents` and a few others differ too. The count is already on the usage. Without this, every `re-find` looks impure.
- **Keep the special forms.** clj-kondo reports `if`, `throw`, `try`, `fn*`, `.` and others as `clojure.core` calls, though they aren't public names. The first trial missed them, and 148 of bb-mcp-server's 704 pure functions stopped being pure, nearly all because of this.
- **`:calls` replaces `:hofs`** and can also depend on the argument count.
- **Names that exist only in ClojureScript or Babashka** are looked up under `clojure.core` too and aren't in the table. Expect `:unknown/core` for them on the `:cljs` side.

Measured with the draft converted to today's seed format, using the usual argument count where it matters, plus the `Arrays` entries from appendix B:

| Repo | Pure now | Pure with the draft | Vars whose effects changed | Vars with an unlisted core name |
| ---- | -------- | ------------------- | -------------------------- | ------------------------------- |
| signet | 203 | 198 | 23 | 0 |
| bb-mcp-server | 704 | 704 | 58 | 0 |
| stroopwafel | 47 | 47 | 0 | 0 |

The five are the same as before, so the safer default costs nothing else on these repos. The docstring comparison is identical to the trial seed's. That also means the measurement says little about the many names these repos never use: those rest on review alone.

### P0-b. Writes to your own fresh object

Klara separates `:fresh` (writes to objects allocated in this call) from `:shared` (writes to objects that existed before). Suggested rule here:

- A write adds no effect when its target is a symbol bound by an enclosing `let` or `loop`, in the same function body, to a call of a known allocator: `byte-array` and the other typed arrays, `make-array`, `object-array`, `into-array`, `aclone`, and `Arrays/copyOf` / `copyOfRange` (signet's `ed25519-seed->x25519-private` needs those).
- It covers the `aset` family and static calls such as `Arrays/fill`.
- **Respect shadowing**, as `delays.clj` already does.
- **Leave out writes inside a nested `(fn …)`.** The closure can outlive the call, and then the write is visible.
- **Don't include `to-array`:** it can return the caller's own array.

This is safe without escape analysis for direct writes: to become visible before the function returns, the array has to be handed to something, and that hand-over must itself show an effect or an unknown. That argument depends on P0-a being in place.

**The same goes for local transients** (Frank, 2026-12-22: a transient used only inside a function must not taint it). `conj!`, `assoc!`, `persistent!` and the others add no effect when the transient was made by `(transient …)` in the same call. The common shapes are:

- a `let` or `loop` local that starts as `(transient …)` and is rebound to the result of `conj!` or `assoc!`;
- `(reduce conj! (transient []) xs)`, where the function is passed as a value and the starting value is a fresh transient;
- `persistent!` around either of these.

A transient that arrives as a parameter still counts as a write to an argument.

**`sort` works the same way inside,** which is why it stays pure. It copies a collection to a fresh array and sorts the copy. Only an *object* array skips the copy, and then the caller's data is reordered. Checked by running it: a vector, an `ArrayList` and a `long-array` stay as they were; an `object-array` is sorted in place. So flag `sort` and `sort-by` only when the argument is visibly an object array that came from outside, such as a parameter hinted `^objects`.

Then consider the same rule for local atoms and volatiles (design §7.5 lists them as a known weakness). Klara doesn't: any `swap!` is `:shared` there. Treat it as a separate step with its own measurement.

**For Frank to decide:**

- Is a function that *returns* a new mutable object pure (`fresh-marker`, `new-gate`)? Klara calls it `:fresh` and safe to run; signet's docstrings call it impure. Suggestion: no effect, because calling it changes nothing.
- Should writing to an argument be its own effect, such as `:state/write-arg`? It tells a caller that passing a private copy is safe. Suggestion: not yet; use `:state/write`.
- _Answered (Frank, 2026-12-22, in `core-table-review.md`):_ a function returning a new mutable object isn't pure; it gets the new effect `:state/new`. _Narrowed the same day (Q22):_ only reference types; arrays count as values. Writing to an argument is plain `:state/write` for now.
- _Answered (Frank, 2026-12-22, Q17):_ P0-b also drops `:state/new` when the new object never leaves the function. _Answered (Frank, 2026-12-22, Q20):_ reading an argument is no effect: pure means the same argument values give the same result (design §7.1).

### P0-c. Tests that look for false pures

1. **Known-impure table.** Put appendix A in the fixture repo and assert that none of the impure functions is `:pure`. Klara has a similar file of deliberately wrong inputs (`test/klara/adversarial_test.clj`).
2. **Docstring check.** A small `tools/` script that prints the table above for a repo and lists the mismatches. Run it after every seed change. Don't tune the seed only to signet: keep some functions aside.
3. **Report false pures against vars labelled pure,** next to the S4 number. That is the figure that matters for O6.

### P1-a. Pin declarations to their context

Klara stores the *premises* of each result: the definitions it relied on, with their versions. If one changes, the result no longer holds.

- When a declaration is made, also record what it covers: the hash of the callees' effect sets at that moment (or of all reachable var hashes, which is stricter and goes stale more often).
- If it no longer matches, keep the declaration but mark it `:context-changed` and show the inferred effects beside it.
- Keep computing the inferred effects of declared vars, so the comparison is possible.
- For `:pure` as "safe to call", treat `:context-changed` as unknown.
- O14 already plans the same thing for written summaries. Use one mechanism for both.

### P1-b. What `:pure` promises

Design §7.1 says that moving, reordering, memoizing and caching are safe for pure code. That is too strong. I found two bugs in Klara's checker from closely related assumptions:

- **Order.** It accepted a loop that evaluates its arguments in a different order. With exceptions or effects in the arguments, the result differs.
- **Mutable inputs.** It assumed a test on an array element still held after the array was changed, because the reading function is "pure".

For us, `(aget a 0)` and `(nth a 0)` are `:pure`, yet the answer changes when the array does. Suggested text for §7.1:

> `:pure` means that calling the function changes nothing outside it. It may still throw, or never return. The result is repeatable only when its arguments are immutable, so caching and reordering need that as well.

For O6 and stage 2, run even `:pure` functions with a time limit and an output limit.

### P1-c. Effects for common libraries

Raised by Frank: annotate a handful of libraries to cover most dependencies. Functions that are unknown because of an external library (non-macro `:clj` vars, each counted once per repo, under one witness, so fixing one library can reveal another behind it):

| Library | Vars | How |
| ------- | ---- | --- |
| `uuidv7` | 339 | scan, plus a few annotations |
| `cedn` | 114 | scan, plus a few annotations |
| `org.httpkit.server` | 103 | annotate: the work is in Java |
| `sente-lite` | 100 | scan (not tried) |
| `statecharts` | 87 | scan (not tried) |
| `nacljc` | 27 | scan, and annotate the FFI calls |

**Scanning isn't enough by itself.** The existing indexer ran on the current source of four of these in under 10 seconds each:

- `uuidv7`: good. The `extract-*` functions are pure; `uuidv7` has `:nondet` and `:state/write`.
- `cedn`: 19 of 28 vars are unknown, because of Java calls and function parameters.
- `http-kit`: `send!` is only `:unknown/java`, and `run-server` lacks `:io/net`.
- `nacljc`: `random-bytes` isn't `:nondet`, because the randomness comes from libsodium.

So annotate the boundaries (common Java methods, http-kit, FFI calls) and let the scan derive the rest. The whole-namespace entries for `babashka.fs`, `babashka.process`, `babashka.http-client` and `clojure.java.io` are safe but coarse: `babashka.fs/exists?` and `delete` look the same. `cheshire.core` is wrong today (see P0-a).

Scan the version each project uses: signet has `uuidv7` 0.7.3, bb-mcp-server 0.5.0.

**Where the results live** (Frank: why not Datalevin?):

| What | Where | Why |
| ---- | ----- | --- |
| Scan results | **Datalevin**, as library snapshots (design §6.1: coordinates + jar SHA) | derived and immutable; shared by every project; can be queried together with the project graph |
| Hand-written annotations | **EDN in git**, loaded into Datalevin by the daemon | they can't be recomputed; they need review and history; they must survive a database rebuild and ship with the tool |

- The daemon stores annotations as facts with provenance (`:scanned` or `:annotated`) and the hash of the file they came from, so queries only ever read the database.
- Scanned and annotated effects stay side by side. A difference between them is worth showing.
- Annotations name the library versions they were checked against. For another version, use them but mark them unverified.
- The key for cached propagated effects (§6.1) must include the hash of the annotations, not only the dependency closure. Otherwise an edited annotation has no effect.

This is a small part of M4b: a fixed list of libraries, without classpath resolution or a job queue. It needs Frank's go, since M4b was moved behind browsing (2026-12-21). Do it after P0-a, because scans use the same core table.

### P2. Only if measurements ask for it

- **Effects by path** (Frank, 2026-12-22). A function may be pure in normal processing and reach an effect or an unknown only when something fails. Showing that is more useful than one label for both.
  - **Model:** keep two effect sets per var. `all` is today's set. `normal` leaves out calls that run only on the way to an exception or after catching one: `catch` bodies, the arguments of `throw`, and forms before a `throw` that ends the same body. Error-only effects are `all` minus `normal`.
  - **Propagation:** run the existing SCC pass twice. A call in an error region adds the callee's effects to `all` only. Any other call adds `all` to `all` and `normal` to `normal`. No path conditions have to be solved.
  - **Safety rule: `:pure` keeps meaning `all` is empty.** Which path runs isn't known beforehand, so only `all` may decide whether a call needs approval (O6). `normal` is for people reading the code, and for refactoring and tests. Show it as "pure, except on errors: logs", with the why-chain.
  - **`finally` is normal code,** since it always runs. A `catch` that returns a fallback value is still labelled an error path, though callers may see it as an ordinary result.
  - **Measured** with the draft core table, by replacing error-only code with `nil` in copies of the repos:

    | Repo | Vars | Narrower set on the normal path | Pure on the normal path only |
    | ---- | ---- | ------------------------------- | ---------------------------- |
    | bb-mcp-server | 1,982 | 84 | 29 |
    | signet | 553 | 6 | 0 |
    | stroopwafel | 71 | 0 | 0 |

    Of the 84, 70 lose `:io/log`: logging in a `catch`. Only one var in the three repos stops being unknown. So this mostly says "logs only on errors", which `:pure-modulo-logging` already covers in part. The unknowns sit on the normal path.
  - **Not covered:** errors handled without exceptions, such as `(if (valid? x) … (log-and-return-error …))`. Telling an error branch from an ordinary one there is a guess.
  - **Other branches** (`(if dry-run? plan (write! plan))`): don't classify them. Show the condition next to the effect ("only when `dry-run?` is false") in the 201/301 explanations, which already plan to describe branches. Splitting by argument count exists already (O12).
  - **Suggestion:** build it for the browsing page if Frank finds the label helpful, after P0 and P1. It won't shrink the unknown share; P1-c does that.
- **Per-parameter effects.** Klara records *which* parameters a function calls (`:relative #{0}`), so a caller passing `inc` can still be pure. §7.3 already describes this refinement. After P0-a, count the vars that are unknown only because of `:unknown/param`, then decide. As I read it, Klara doesn't carry this through a second user function either, so it isn't a solution to copy.
- **Dynamic code marker.** When code can load or look up anything at run time, Klara gives up on a precise dependency set and uses the whole world. Ours could mark `callers`, `impact` and the browsing page as "may be incomplete" for code reached through `requiring-resolve`. That covers the known gap where `signet.impl.jvm` looks unused.

## What not to copy

- **Klara itself as a dependency.** It is a research rewrite by one author, with all 90 commits made in three days (Oct 31 to Nov 2, 2026), JVM only, without protocols or `deftype`.
- **One effect class per function.** Klara keeps only the worst one. Our sets with why-chains say more.
- **Its handling of recursion.** It assumes a recursive function is pure while analysing it, which is fine for one root but wrong if partial results are cached. Our SCC pass is right; keep it.
- **Definitions living in the running image.** Files and git stay the source of truth (design §3).
- **Rule IDs with a traceability test.** A good idea (every rule in the spec must have a test), but too much process here. The known-impure table gives most of the benefit.

## Order of work and acceptance

0. Frank reviews `resources/effects/clojure.core.edn`, starting with `:review`.
1. Add appendix A as a failing test, and the docstring script.
2. P0-a and P0-b together, then bump the analyzer version.
3. Re-run S4 scoring, the docstring table and the pure/unknown distribution on the three repos. Record them in `notes.md`.
4. P1-a and P1-b. P1-c if Frank says go.
5. **Stop and report before P2.**

_Status 2026-12-22:_ steps 0–3 done; results in `notes.md`, "P0 wired in". P1-a done the same day (`notes.md`, "P1-a"); P1-b done 2026-12-23 (`notes.md`, "P1-b"; the text is in design §7.1). P1-c waits for Frank.

Accept P0 when:

- no function in appendix A's "must not be" and "must be" groups is `:pure` (except `w-sort-array`, see its note), and the "must stay" group still is;
- `wipe!` and `destroy-material!` have `:state/write`;
- ~~`le-bytes->bigint`, `aead-nonce` and `vault.file/nonce` are `:pure`;~~ _changed 2026-12-22 (Q21, Q22 in `core-table-review.md`):_ all three are `:pure` again, since arrays count as values (design §7.1);
- S4 stays at 0 false pure and at most 20% unknown-only;
- `:unknown/core` is 0 on the three repos, or each remaining name is listed in `notes.md`.

Accept P1-a when the `a.b` / `a.c` example above flags both `f` and `top`.

## Limits of this review

- P0-b and P1-a are designs. Nothing was prototyped.
- The trial seed (appendix B) was written quickly to measure the problem. The draft table replaces its `clojure.core` part. A model wrote that table from knowledge of `clojure.core`; the test proves it is complete, not that it is right.
- Only `:clj` vars were compared. ClojureScript was not.
- Dependencies were resolved with Maven, with `encore` pinned to 3.173.1 to match what `deps.edn` should select. The daemon, MCP and browse tests weren't run.

## Appendix A: probe functions

```clojure
(ns probe.core
  (:require [clojure.walk :as walk] [cheshire.core :as json] [clojure.string :as str])
  (:import [java.util Arrays]))

;; must not be :pure: write to an argument
(defn w-aset [a] (aset a 0 1))
(defn w-aset-byte [a] (aset-byte a 0 1))
(defn w-arrays-fill [^bytes a] (Arrays/fill a (byte 0)))
(defn w-arrays-sort [^longs a] (Arrays/sort a))
(defn w-sort-array [a] (sort a))          ; sorts an object array in place
(defn w-conj! [t] (conj! t 1))
(defn w-assoc! [t] (assoc! t :a 1))

;; must not be :pure: global or runtime state
(defn g-derive [] (derive ::a ::b))
(defn g-add-tap [f] (add-tap f))
(defn g-remove-method [mm] (remove-method mm :x))
(defn g-ensure [r] (ensure r))
(defn g-var-get [v] (var-get v))
(defn g-extend [t] (extend t))
(defn g-gensym [] (gensym))
(defn g-in-ns [] (in-ns 'zz))
(defn g-ns-map [] (ns-map 'clojure.core))
(defn g-refer [] (refer 'clojure.set))

;; must not be :pure: I/O
(defn io-file-seq [d] (doall (file-seq d)))
(defn io-line-seq [r] (doall (line-seq r)))
(defn io-read [r] (read r))
(defn io-compile [] (compile 'zz))
(defn io-json-stream [m w] (json/generate-stream m w))
(defn io-json-parse [r] (json/parse-stream r))

;; must be :unknown/param
(defn h-reductions [f xs] (reductions f xs))
(defn h-tree-seq [b c x] (tree-seq b c x))
(defn h-complement [f] (complement f))
(defn h-sort-cmp [f xs] (sort f xs))
(defn h-walk [f x] (walk/postwalk f x))
(defn h-replace [f s] (str/replace s #"a" f))
(defn h-sequence [xf xs] (sequence xf xs))
(defn h-into [xf xs] (into [] xf xs))

;; must stay :pure
(defn c-pure [x] (inc x))
(defn l-local-array [n] (let [a (long-array n)] (aset a 0 1) (vec a)))
(defn l-transient [xs] (persistent! (reduce conj! (transient []) xs)))
```

`w-sort-array` needs a decision: `sort` is pure for everything except an object array, and the argument's type usually isn't known. Making every `sort` impure would be wrong. Suggestion: accept it as a documented exception. `l-transient` needs its own rule too: `conj!` is passed as a value there, not called on a local.

## Appendix B: trial seed additions

```clojure
{:vars
 {:state/write  [aset aset-byte aset-int aset-long aset-double aset-float aset-char aset-short aset-boolean
                 conj! assoc! dissoc! disj! pop! add-tap remove-tap remove-method remove-all-methods
                 prefer-method extend set-agent-send-executor! set-agent-send-off-executor! release-pending-sends]
  :state/read   [ensure var-get bound? thread-bound? get-thread-bindings ns-map ns-aliases ns-refers ns-imports
                 loaded-libs get-method methods prefers realized? agent-errors]
  :state/define [in-ns refer refer-clojure alias ns-unalias import]
  :nondet       [gensym]
  :eval         [compile load-reader]
  :io/fs        [file-seq cheshire.core/generate-stream cheshire.core/parse-stream cheshire.core/parsed-seq]
  ;; both effects: they consume and advance a reader
  [:state/read :state/write] [line-seq read read+string]}
 :hofs
 {reductions [0] tree-seq [0 1] complement [0] sort [0] sequence [0] eduction :all completing [0 1]
  sorted-map-by [0] sorted-set-by [0] bound-fn* [0] iteration [0] pmap [0] vary-meta [1]
  clojure.walk/postwalk [0] clojure.walk/prewalk [0] clojure.walk/walk [0 1]
  clojure.string/replace [2] clojure.string/replace-first [2]}
 :static ; java.util.Arrays, all :state/write
 [fill sort parallelSort setAll parallelSetAll parallelPrefix]}
```

This is grouped for reading; it isn't the seed file's format. Not in the trial, but look at them: `derive` and `underive` (the shorter arity changes the global hierarchy, the longer one is pure), `into` with a transducer, and `clojure.core/read-string`, which can run code through `*read-eval*`.
