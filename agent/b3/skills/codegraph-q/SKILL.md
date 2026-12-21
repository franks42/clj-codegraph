---
name: codegraph-q
description: Query the Clojure code graph with read-only Datalog through `cg q` - definitions, usages (callers), namespace requires, source - instead of grep. Use it whenever you look for where a Clojure var is defined or used, or how namespaces depend on each other.
---

# codegraph through Datalog (`cg q`)

The project is indexed by codegraph: a Datalevin graph of its Clojure vars, kept current as files change. Usages are resolved through aliases and refers, so `(k/kid …)` counts as a use of `signet.key/kid`, and comments and strings don't. Run `cg q '<query>'` with Bash from inside the repo; the answer is EDN, `{:total n :items [...]}`, 50 items per page (`--limit`, `--offset`). Only `q` is available.

Every query must be scoped to the current snapshot: start `:in` with `$ % ?snap`, which binds the rule `(in-snapshot ?snap ?fv)` and the snapshot id. Every fact belongs to a file version `?fv`; put `(in-snapshot ?snap ?fv)` on it, or you'll mix in other versions.

## Schema (the parts you need)

| Entity       | Attributes                                                                                                   |
| ------------ | ------------------------------------------------------------------------------------------------------------ |
| file path    | `[?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?path]` (path relative to the repo) |
| var          | `:var/fqn` `:var/ns` `:var/name` (symbols), `:var/fv`, `:var/lang` (`:clj`/`:cljs`), `:var/row` `:var/end-row`, `:var/doc` (full-text), `:var/source`, `:var/private?` `:var/macro?` `:var/test?`, `:var/fixed-arities` (many), `:var/varargs-min`, `:var/defined-by` (`clojure.core/defn` …) |
| usage        | one per reference site: `:usage/to` (target fqn), `:usage/from-fqn` (the var it sits in), `:usage/from-ns`, `:usage/fv`, `:usage/row`, `:usage/kind` (`:call` `:ref` `:defmethod`), `:usage/arity` (args at a call), `:usage/owner-kind` (`:var`, `:load` top level, `:comment` …) |
| namespace    | `:ns/name` `:ns/fv` `:ns/doc`                                                                                 |
| require      | `:nsdep/from` `:nsdep/to` `:nsdep/alias` `:nsdep/fv`                                                          |
| Java interop | `:interop/class` `:interop/method` (strings), `:interop/kind` (`:static` `:instance`), `:interop/from-fqn`, `:interop/fv`, `:interop/row` |

Side effects aren't stored: they're computed on request, which this query interface doesn't expose.

## Examples

Where `signet.key/kid` is used, with file and line:

```
cg q '[:find ?from ?path ?row :in $ % ?snap
       :where [?u :usage/to signet.key/kid] [?u :usage/fv ?fv] (in-snapshot ?snap ?fv)
              [?u :usage/from-fqn ?from] [?u :usage/row ?row]
              [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?path]]'
```

Where a var is defined:

```
cg q '[:find ?path ?row ?end :in $ % ?snap
       :where [?v :var/fqn signet.key/kid] [?v :var/fv ?fv] (in-snapshot ?snap ?fv)
              [?v :var/row ?row] [?v :var/end-row ?end]
              [?s :snap/id ?snap] [?e :entry/snap ?s] [?e :entry/fv ?fv] [?e :entry/path ?path]]'
```

What a namespace requires: `cg q '[:find ?to :in $ % ?snap :where [?d :nsdep/from signet.vault] [?d :nsdep/fv ?fv] (in-snapshot ?snap ?fv) [?d :nsdep/to ?to]]'`

A var's source by name: `cg q '[:find ?f ?src :in $ % ?snap :where [?v :var/name hmac] [?v :var/fv ?fv] (in-snapshot ?snap ?fv) [?v :var/fqn ?f] [?v :var/source ?src]]'`

Another version of the code: `cg q --snap commit:<full sha> '<query>'` runs the same query on an indexed commit (`git rev-parse 'v1.2^{commit}'` gives the sha of a tag).

Callers of callers: join `:usage/to` on the `:usage/from-fqn` of the first level, or run the query again with those names. Functions allowed in `:where`: comparisons, `str`, `subs`, `name`, `namespace`, `re-find`, `clojure.string/includes?` and similar read-only ones.

## Don't

- grep for a definition or for callers of a var;
- reconstruct a call chain by reading file after file: query the usages;
- re-verify a codegraph answer with grep. If an answer looks wrong, say so; it's a bug worth reporting.
