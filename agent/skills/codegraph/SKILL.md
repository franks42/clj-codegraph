---
name: codegraph
description: Navigate Clojure code with the codegraph CLI (cg) instead of grep - definitions, callers, impact of a change, side effects, the var at a line, and one-call exploration of a question. Use it whenever you look for where a Clojure var is defined or used, what a change would break, or whether code has side effects.
---

# codegraph: Clojure code navigation (CLI)

The project is indexed by codegraph: a graph of its Clojure vars, kept current as files change. `cg` resolves names through aliases and refers, so it doesn't miss `(k/kid …)` or match comments and strings the way grep does. Run it with Bash from inside the repo; output is EDN (`explore` prints text). If `cg` isn't on the PATH, it's `bb /path/to/clj-codegraph/bin/cg`.

## When to use which command

- **Start with `explore`** for a question about the code or a bag of names:
  `cg explore how does verify-edn check the signer key`
  It returns the relevant vars' source (line-numbered like Read), the call paths among them, and each var's effects, callers and tests. Treat that source as read: don't grep or Read the same spans again to understand them. You still need a Read before an Edit.
- **A var's definition, docs and fact card:** `cg def signet.key/kid` (add `--source` for the code). The card has callers by namespace, what it calls, the nearest tests and its effects; often enough without opening the file.
- **Who uses it, what breaks if it changes:** `cg callers signet.key/kid` (direct; `--depth 2` for callers of callers), `cg impact signet.key/kid` (transitive, grouped by namespace, with the tests that reach it). Use these before renaming or changing a signature, not grep.
- **Side effects:** `cg effects signet.vault/hmac` before you evaluate anything in a REPL or call it from a test. Empty means pure. `unknown/*` means the analysis can't see (a callback, a protocol, a library): not proven absent.
- **Where state is changed or I/O happens:** `cg origins state/write` (or `io/fs`, …): the vars that do it themselves, and how many others inherit it from each. `cg effects` says the same for one var (`:introduces`, `:inherits`).
- **Side effects that may happen twice:** `cg retries` lists functions with side effects given to `swap!`, `swap-vals!`, `alter` or `commute`. Check each one: a value kept from an attempt that didn't count is a bug, a second log line usually isn't.
- **Which map keys a function reads and adds:** `cg keys signet.key/kid`, per argument. Check its `:passed-on`, `:missed` and `:not-covered` before you call the list complete.
- **From a line number to a var** (a stack trace, a diff hunk): `cg at src/signet/vault.cljc 857`.
- **Namespaces:** `cg ns signet.vault` (publics with purity), `cg ns-deps signet.vault --direction in`.
- **Since a commit, or between two:** `cg diff commit:<sha> [commit:<sha>] --effects`. Any query takes `--snap commit:<sha>` for an indexed commit. Full shas; for a tag, `git rev-parse 'v1.2^{commit}'`.
- Unqualified names work with `--ns` (`cg def kid --ns signet.sign`); long results page with `--limit` and `--offset`.

## Don't

- grep for a definition or for callers of a var;
- reconstruct a call chain by reading file after file: `explore`, `callees` or `impact` give it in one call;
- re-verify a codegraph answer with grep. If an answer looks wrong, say so; it's a bug worth reporting.
