# CLAUDE.md snippet: codegraph `explore` only (A/B arm B4)

The B2 snippet's guidance, reduced to the one tool arm B4 offers (`CG_TOOLS=explore`). Keep it in step with `claude-md-snippet.md`.

---

## Code navigation: use codegraph, not grep

This project is indexed by codegraph: a graph of its Clojure vars, kept current as files change. It resolves names through aliases and refers, so it doesn't miss `(k/kid …)` or match comments and strings the way grep does.

- **Use `explore`** for any question about the code: pass the question, or a bag of var and namespace names. It returns the relevant vars' source (line-numbered like Read), the call paths among them, and each var's effects, callers (counted by namespace) and the tests that reach it. Ask again with the names it showed you to go deeper.
- Treat that source as read: don't grep or Read the same spans again to understand them. You still need a Read before an Edit.
- **Effects:** empty means pure. `unknown/*` means the analysis can't see (a callback, a protocol, a library): not proven absent.

Don't:
- grep for a definition or for callers of a var;
- reconstruct a call chain by reading file after file;
- re-verify an `explore` answer with grep. If an answer looks wrong, say so; it's a bug worth reporting.
