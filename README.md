# clj-codegraph

A queryable code graph for Clojure codebases, built for AI coding agents: definitions, callers and callees, namespace dependencies and impact, plus **effect (purity) analysis that propagates through the call graph**. It's backed by Datalevin, persistent, and keeps several versions of a repo side by side (commits, checkpoints, the live working tree, dependency libraries).

**Status:** working prototype: indexer, daemon, `cg` command line, MCP server and a browsing page. Results so far are in [the notes](docs/design/notes.md).

- [Design and architecture](docs/design/architecture.md): goals, data model, effect analysis, success criteria, open questions. Written to be shared for review.
- [Hand-off for Claude Code](HANDOFF.md): stage 0 spikes, then stage 1 milestones.

**Browse a project:** with the daemon running (`bin/cg-daemon start`), run `bin/cg-browse` in a git repo. It opens a local, read-only page with the project's namespaces, dependencies, definitions, callers and side effects.

Predecessors: [code-expert](https://github.com/franks42/code-expert) (v1, Nov 2025), clj-surveyor, scittle-nrepl-bb-dl-db. Their lessons are summarized in the design doc, §4.
