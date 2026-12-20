---
name: clojure-lsp
description: Find references to Clojure vars, rename them safely, clean namespaces and list diagnostics with the clojure-lsp CLI, instead of grep. Use it whenever you look for where a Clojure var is used, or rename one.
---

# clojure-lsp CLI

clojure-lsp analyzes the project with clj-kondo, so references are resolved through aliases and refers: `(k/kid …)` counts as a use of `signet.key/kid`, and comments and strings don't. Run it with Bash from the repo root. The first run builds a cache in `.lsp/.cache` (a few seconds); later runs are faster.

- **Who uses a var:** `clojure-lsp references --from signet.key/kid --raw` prints one `file:line:col` per reference.
- **Rename a var everywhere:** `clojure-lsp rename --from stroopwafel.datalog/unify --to stroopwafel.datalog/unify-pattern` (edits the files).
- **Tidy requires:** `clojure-lsp clean-ns --namespace signet.vault`.
- **Problems in the code:** `clojure-lsp diagnostics --raw`.

## Don't

- grep for callers of a var; `references` is resolved and complete;
- rename by search and replace; `rename` updates aliases and usages.
