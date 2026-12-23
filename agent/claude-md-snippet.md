# CLAUDE.md snippet: codegraph through MCP (A/B arm B2)

Paste the section below into a Clojure project's `CLAUDE.md` when the `codegraph` MCP server is registered (`claude mcp add codegraph -- bb /path/to/clj-codegraph/bin/cg-mcp`). The skill in `skills/codegraph/SKILL.md` carries the same guidance for the CLI door (arm B1); keep the two in step.

---

## Code navigation: use codegraph, not grep

This project is indexed by codegraph: a graph of its Clojure vars, kept current as files change. Its tools resolve names through aliases and refers, so they don't miss `(k/kid …)` or match comments and strings the way grep does.

- **Start with `explore`** for a question about the code or a bag of names. It returns the relevant vars' source (line-numbered like Read), the call paths among them, and each var's effects, callers and tests. Treat that source as read: don't grep or Read the same spans again to understand them. You still need a Read before an Edit.
- **A var's definition, docs and fact card:** `def` (callers by namespace, what it calls, the nearest tests, its effects). Often enough without opening the file.
- **Who uses it, what breaks if it changes:** `callers` (direct), `impact` (transitive, grouped by namespace, with the tests that reach it). Use these before renaming or changing a signature, not grep.
- **Side effects:** `effects` before you evaluate anything in a REPL or call it from a test. Empty means pure. `unknown/*` means the analysis can't see (a callback, a protocol, a library): not proven absent.
- **Where state is changed or I/O happens:** `origins` with an effect (`state/write`, `io/fs`): the vars that do it themselves, and how many others inherit it from each. `effects` says the same for one var (`:introduces`, `:inherits`).
- **Which map keys a function reads and adds:** `keys`, per argument. Check its `:passed-on`, `:missed` and `:not-covered` before you call the list complete.
- **From a line number to a var** (a stack trace, a diff hunk): `at`.
- **Namespaces:** `ns` (publics with purity), `ns_deps`.
- **Since a commit:** `diff` (added, removed, changed and renamed vars, optionally changed effects).

Don't:
- grep for a definition or for callers of a var;
- reconstruct a call chain by reading file after file: `explore`, `callees` or `impact` give it in one call;
- re-verify a codegraph answer with grep. If an answer looks wrong, say so; it's a bug worth reporting.
