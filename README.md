# clj-codegraph

A queryable code graph for Clojure codebases, built for AI coding agents: definitions, callers and callees, namespace dependencies and impact, plus **effect (purity) analysis that propagates through the call graph**. It's backed by Datalevin, persistent, and keeps several versions of a repo side by side (commits, checkpoints, the live working tree, dependency libraries).

**Status:** design phase. Nothing is built yet.

- [Design and architecture](docs/design/architecture.md): goals, data model, effect analysis, success criteria, open questions. Written to be shared for review.
- [Hand-off for Claude Code](HANDOFF.md): stage 0 spikes, then stage 1 milestones.

Predecessors: [code-expert](https://github.com/franks42/code-expert) (v1, Nov 2025), clj-surveyor, scittle-nrepl-bb-dl-db. Their lessons are summarized in the design doc, §4.
