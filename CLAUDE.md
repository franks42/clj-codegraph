# clj-codegraph: instructions for Claude Code

- Start with `HANDOFF.md`, then `docs/design/architecture.md`. The hand-off says where to stop and report back. Respect those stops.
- Record findings, measurements and surprises in `docs/design/notes.md`.
- Servers and daemons bind to 127.0.0.1 or a Unix domain socket by default, never 0.0.0.0.
- Clients, CLI, MCP shim and workers are Babashka. The daemon is JVM Clojure with Datalevin as an in-process library (decided 2026-12-19 after spike S0.1). Only the daemon opens the database. Don't change runtimes on your own.
- Run `clj-kondo --lint src` after every change.
- Files and git are the source of truth. Nothing in stage 1 writes to source files of indexed projects.
- `franks42/code-expert` is a read-only reference.
