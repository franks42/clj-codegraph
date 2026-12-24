# Review: effects of every `clojure.core` name

- **For:** Frank. **Generated** by `tools/effects/core_table_review.clj` from `resources/effects/clojure.core.edn` (draft, not loaded by the analysis). Background: `klara-lessons.md`, P0-a.
- **What it decides:** the effects each `clojure.core` name adds to a function that uses it. Anything not listed will become unknown, so a missing name is visible, but a name wrongly listed as pure is a silent false pure: that is the error to look for.
- **Rule used for doubtful cases:** list an effect.
- **Numbers:** questions are numbered Q1, Q2, …; the **EDN** column is the entry's line in `clojure.core.edn` (the other pane).
- **How to comment:** note any line or section in leaf, or write in this file. Each table row and each line of the pure list can take its own note. I fold the answers into the EDN and regenerate this file, so notes belong in leaf or in chat, not in the file.

## Open questions

All questions answered (rounds 2–5, see Decisions). Notes on any row are still welcome.

## Effects: already in the seed, unchanged

| EDN | Name                   | Effects                       | Note                                                                                                  |
| --- | ---------------------- | ----------------------------- | ----------------------------------------------------------------------------------------------------- |
| 18  | `slurp`                | `:io/fs`                      |                                                                                                       |
| 18  | `spit`                 | `:io/fs`                      |                                                                                                       |
| 19  | `println`              | `:io/console`                 |                                                                                                       |
| 19  | `print`                | `:io/console`                 |                                                                                                       |
| 19  | `prn`                  | `:io/console`                 |                                                                                                       |
| 19  | `pr`                   | `:io/console`                 |                                                                                                       |
| 19  | `printf`               | `:io/console`                 |                                                                                                       |
| 20  | `newline`              | `:io/console`                 |                                                                                                       |
| 20  | `flush`                | `:io/console`                 |                                                                                                       |
| 20  | `read-line`            | `:io/console`                 |                                                                                                       |
| 21  | `tap>`                 | `:io/log`                     |                                                                                                       |
| 22  | `swap!`                | `:state/write`                |                                                                                                       |
| 22  | `reset!`               | `:state/write`                |                                                                                                       |
| 22  | `swap-vals!`           | `:state/write`                |                                                                                                       |
| 22  | `reset-vals!`          | `:state/write`                |                                                                                                       |
| 23  | `compare-and-set!`     | `:state/write`                |                                                                                                       |
| 23  | `vreset!`              | `:state/write`                |                                                                                                       |
| 23  | `alter`                | `:state/write`                |                                                                                                       |
| 23  | `commute`              | `:state/write`                |                                                                                                       |
| 24  | `ref-set`              | `:state/write`                |                                                                                                       |
| 24  | `alter-var-root`       | `:state/write`                |                                                                                                       |
| 24  | `var-set`              | `:state/write`                |                                                                                                       |
| 25  | `alter-meta!`          | `:state/write`                |                                                                                                       |
| 25  | `reset-meta!`          | `:state/write`                |                                                                                                       |
| 26  | `add-watch`            | `:state/write`                |                                                                                                       |
| 26  | `remove-watch`         | `:state/write`                |                                                                                                       |
| 26  | `set-validator!`       | `:state/write`                |                                                                                                       |
| 27  | `set-error-handler!`   | `:state/write`                |                                                                                                       |
| 27  | `set-error-mode!`      | `:state/write`                |                                                                                                       |
| 27  | `restart-agent`        | `:state/write`                |                                                                                                       |
| 28  | `push-thread-bindings` | `:state/write`                |                                                                                                       |
| 28  | `pop-thread-bindings`  | `:state/write`                |                                                                                                       |
| 28  | `with-redefs-fn`       | `:state/write`                |                                                                                                       |
| 29  | `send`                 | `:concurrency` `:state/write` |                                                                                                       |
| 29  | `send-off`             | `:concurrency` `:state/write` |                                                                                                       |
| 30  | `deref`                | `:state/read`                 |                                                                                                       |
| 30  | `agent-error`          | `:state/read`                 |                                                                                                       |
| 30  | `resolve`              | `:state/read`                 |                                                                                                       |
| 30  | `ns-resolve`           | `:state/read`                 |                                                                                                       |
| 31  | `find-var`             | `:state/read`                 |                                                                                                       |
| 31  | `find-ns`              | `:state/read`                 |                                                                                                       |
| 31  | `the-ns`               | `:state/read`                 |                                                                                                       |
| 31  | `all-ns`               | `:state/read`                 |                                                                                                       |
| 32  | `ns-publics`           | `:state/read`                 |                                                                                                       |
| 32  | `ns-interns`           | `:state/read`                 |                                                                                                       |
| 33  | `intern`               | `:state/define`               |                                                                                                       |
| 33  | `create-ns`            | `:state/define`               |                                                                                                       |
| 33  | `remove-ns`            | `:state/define`               |                                                                                                       |
| 33  | `ns-unmap`             | `:state/define`               |                                                                                                       |
| 34  | `rand`                 | `:nondet`                     |                                                                                                       |
| 34  | `rand-int`             | `:nondet`                     |                                                                                                       |
| 34  | `rand-nth`             | `:nondet`                     |                                                                                                       |
| 34  | `shuffle`              | `:nondet`                     |                                                                                                       |
| 34  | `random-uuid`          | `:nondet`                     |                                                                                                       |
| 35  | `random-sample`        | `:nondet`                     |                                                                                                       |
| 37  | `agent`                | `:concurrency` `:state/new`   | agent and promise also add :state/new (Frank, 2026-12-22, Q13/Q14), on top of the seed's :concurrency |
| 37  | `await`                | `:concurrency`                | agent and promise also add :state/new (Frank, 2026-12-22, Q13/Q14), on top of the seed's :concurrency |
| 37  | `await-for`            | `:concurrency`                | agent and promise also add :state/new (Frank, 2026-12-22, Q13/Q14), on top of the seed's :concurrency |
| 37  | `promise`              | `:concurrency` `:state/new`   | agent and promise also add :state/new (Frank, 2026-12-22, Q13/Q14), on top of the seed's :concurrency |
| 38  | `deliver`              | `:concurrency`                |                                                                                                       |
| 38  | `future-call`          | `:concurrency`                |                                                                                                       |
| 38  | `future-cancel`        | `:concurrency`                |                                                                                                       |
| 38  | `pmap`                 | `:concurrency`                |                                                                                                       |
| 39  | `pcalls`               | `:concurrency`                |                                                                                                       |
| 39  | `shutdown-agents`      | `:concurrency`                |                                                                                                       |
| 40  | `eval`                 | `:eval`                       |                                                                                                       |
| 40  | `load`                 | `:eval`                       |                                                                                                       |
| 40  | `load-file`            | `:eval`                       |                                                                                                       |
| 40  | `load-string`          | `:eval`                       |                                                                                                       |
| 40  | `require`              | `:eval`                       |                                                                                                       |
| 40  | `use`                  | `:eval`                       |                                                                                                       |
| 41  | `requiring-resolve`    | `:eval`                       |                                                                                                       |

## Effects: write to an argument (new)

| EDN | Name                    | Effects                                                 | Note                                                                       |
| --- | ----------------------- | ------------------------------------------------------- | -------------------------------------------------------------------------- |
| 44  | `aset`                  | `:state/write`                                          |                                                                            |
| 44  | `aset-boolean`          | `:state/write`                                          |                                                                            |
| 44  | `aset-byte`             | `:state/write`                                          |                                                                            |
| 44  | `aset-char`             | `:state/write`                                          |                                                                            |
| 45  | `aset-double`           | `:state/write`                                          |                                                                            |
| 45  | `aset-float`            | `:state/write`                                          |                                                                            |
| 45  | `aset-int`              | `:state/write`                                          |                                                                            |
| 45  | `aset-long`             | `:state/write`                                          |                                                                            |
| 46  | `aset-short`            | `:state/write`                                          |                                                                            |
| 48  | `assoc!`                | `:state/write`                                          | transients: persistent! ends the transient it is given                     |
| 48  | `conj!`                 | `:state/write`                                          | transients: persistent! ends the transient it is given                     |
| 48  | `disj!`                 | `:state/write`                                          | transients: persistent! ends the transient it is given                     |
| 48  | `dissoc!`               | `:state/write`                                          | transients: persistent! ends the transient it is given                     |
| 49  | `pop!`                  | `:state/write`                                          |                                                                            |
| 49  | `persistent!`           | `:state/write`                                          |                                                                            |
| 50  | `chunk`                 | `:state/write`                                          |                                                                            |
| 50  | `chunk-append`          | `:state/write`                                          |                                                                            |
| 52  | `re-find`               | 1 arg: `:state/read` `:state/write`; other counts: none | one argument: moves a java.util.regex.Matcher to its next match; two: pure |
| 53  | `re-groups`             | `:state/read`                                           |                                                                            |
| 54  | `init-proxy`            | `:state/write`                                          |                                                                            |
| 54  | `update-proxy`          | `:state/write`                                          |                                                                            |
| 56  | `proxy-call-with-super` | `:state/write`                                          | for the duration of the call, `this` loses one overridden method           |

## Effects: consume a source that belongs to the caller (new)

| EDN | Name                | Effects                                                                                           | Note                                                                                       |
| --- | ------------------- | ------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------ |
| 59  | `iterator-seq`      | `:state/read` `:state/write`                                                                      |                                                                                            |
| 59  | `enumeration-seq`   | `:state/read` `:state/write`                                                                      |                                                                                            |
| 60  | `stream-seq!`       | `:state/read` `:state/write`                                                                      |                                                                                            |
| 60  | `stream-into!`      | `:state/read` `:state/write`                                                                      |                                                                                            |
| 61  | `stream-reduce!`    | `:state/read` `:state/write`                                                                      |                                                                                            |
| 61  | `stream-transduce!` | `:state/read` `:state/write`                                                                      |                                                                                            |
| 63  | `line-seq`          | `:state/read` `:state/write` `:unknown/java`                                                      | what is behind the reader or result set is unknown (as decided for .read, S4)              |
| 64  | `resultset-seq`     | `:state/read` `:state/write` `:unknown/java`                                                      |                                                                                            |
| 66  | `read`              | 0 args: `:eval` `:io/console`; other counts: `:eval` `:state/read` `:state/write` `:unknown/java` | read and read-string can also run code through #=() while *read-eval* is true, the default |
| 67  | `read+string`       | 0 args: `:eval` `:io/console`; other counts: `:eval` `:state/read` `:state/write` `:unknown/java` |                                                                                            |
| 68  | `read-string`       | `:eval` `:state/read`                                                                             |                                                                                            |

## Effects: write to a given writer, through an open multimethod (new)

| EDN | Name           | Effects                        | Note |
| --- | -------------- | ------------------------------ | ---- |
| 71  | `print-method` | `:state/write` `:unknown/java` |      |
| 71  | `print-dup`    | `:state/write` `:unknown/java` |      |
| 72  | `print-simple` | `:state/write` `:unknown/java` |      |
| 72  | `print-ctor`   | `:state/write` `:unknown/java` |      |

## Effects: files (new)

| EDN | Name       | Effects  | Note |
| --- | ---------- | -------- | ---- |
| 75  | `file-seq` | `:io/fs` |      |

## Effects: change global state (new)

| EDN | Name                           | Effects                                            | Note                                       |
| --- | ------------------------------ | -------------------------------------------------- | ------------------------------------------ |
| 78  | `add-tap`                      | `:state/write`                                     |                                            |
| 78  | `remove-tap`                   | `:state/write`                                     |                                            |
| 79  | `set-agent-send-executor!`     | `:state/write`                                     |                                            |
| 79  | `set-agent-send-off-executor!` | `:state/write`                                     |                                            |
| 80  | `clear-agent-errors`           | `:state/write`                                     |                                            |
| 80  | `add-classpath`                | `:state/write`                                     |                                            |
| 81  | `release-pending-sends`        | `:concurrency` `:state/write`                      |                                            |
| 83  | `ref-max-history`              | 1 arg: `:state/read`; other counts: `:state/write` | one argument reads the setting, two set it |
| 84  | `ref-min-history`              | 1 arg: `:state/read`; other counts: `:state/write` |                                            |

## Effects: change what the program defines (new)

| EDN | Name                 | Effects                                     | Note                                                              |
| --- | -------------------- | ------------------------------------------- | ----------------------------------------------------------------- |
| 87  | `in-ns`              | `:state/define`                             |                                                                   |
| 87  | `refer`              | `:state/define`                             |                                                                   |
| 87  | `alias`              | `:state/define`                             |                                                                   |
| 87  | `ns-unalias`         | `:state/define`                             |                                                                   |
| 88  | `extend`             | `:state/define`                             |                                                                   |
| 88  | `prefer-method`      | `:state/define`                             |                                                                   |
| 88  | `remove-method`      | `:state/define`                             |                                                                   |
| 89  | `remove-all-methods` | `:state/define`                             |                                                                   |
| 89  | `-reset-methods`     | `:state/define`                             |                                                                   |
| 89  | `get-proxy-class`    | `:state/define`                             |                                                                   |
| 91  | `derive`             | 2 args: `:state/define`; other counts: none | two arguments change the global hierarchy, three return a new one |
| 91  | `underive`           | 2 args: `:state/define`; other counts: none | two arguments change the global hierarchy, three return a new one |

## Effects: read state that can change (new)

| EDN | Name                  | Effects                                  | Note                                                                   |
| --- | --------------------- | ---------------------------------------- | ---------------------------------------------------------------------- |
| 94  | `ensure`              | `:state/read`                            |                                                                        |
| 94  | `var-get`             | `:state/read`                            |                                                                        |
| 94  | `bound?`              | `:state/read`                            |                                                                        |
| 94  | `thread-bound?`       | `:state/read`                            |                                                                        |
| 95  | `get-thread-bindings` | `:state/read`                            |                                                                        |
| 95  | `bound-fn*`           | `:state/read`                            |                                                                        |
| 96  | `realized?`           | `:state/read`                            |                                                                        |
| 96  | `future-done?`        | `:state/read`                            |                                                                        |
| 96  | `future-cancelled?`   | `:state/read`                            |                                                                        |
| 97  | `agent-errors`        | `:state/read`                            |                                                                        |
| 97  | `error-handler`       | `:state/read`                            |                                                                        |
| 97  | `error-mode`          | `:state/read`                            |                                                                        |
| 98  | `get-validator`       | `:state/read`                            |                                                                        |
| 98  | `ref-history-count`   | `:state/read`                            |                                                                        |
| 98  | `proxy-mappings`      | `:state/read`                            |                                                                        |
| 99  | `ns-map`              | `:state/read`                            |                                                                        |
| 99  | `ns-aliases`          | `:state/read`                            |                                                                        |
| 99  | `ns-imports`          | `:state/read`                            |                                                                        |
| 99  | `ns-refers`           | `:state/read`                            |                                                                        |
| 100 | `ns-name`             | `:state/read`                            | a symbol argument is looked up; a namespace object isn't               |
| 101 | `loaded-libs`         | `:state/read`                            |                                                                        |
| 101 | `find-keyword`        | `:state/read`                            |                                                                        |
| 102 | `get-method`          | `:state/read`                            |                                                                        |
| 102 | `methods`             | `:state/read`                            |                                                                        |
| 102 | `prefers`             | `:state/read`                            |                                                                        |
| 102 | `extenders`           | `:state/read`                            |                                                                        |
| 104 | `parents`             | 1 arg: `:state/read`; other counts: none | one argument uses the global hierarchy                                 |
| 104 | `ancestors`           | 1 arg: `:state/read`; other counts: none | one argument uses the global hierarchy                                 |
| 105 | `descendants`         | 1 arg: `:state/read`; other counts: none |                                                                        |
| 107 | `force`               | `:state/read`                            | D1 covers delays we can see; for any other argument, the same as deref |

## Effects: dynamic vars (reading one) (new)

| EDN | Name                        | Effects       | Note |
| --- | --------------------------- | ------------- | ---- |
| 110 | `*agent*`                   | `:state/read` |      |
| 110 | `*allow-unresolved-vars*`   | `:state/read` |      |
| 110 | `*assert*`                  | `:state/read` |      |
| 111 | `*command-line-args*`       | `:state/read` |      |
| 111 | `*compile-files*`           | `:state/read` |      |
| 111 | `*compile-path*`            | `:state/read` |      |
| 112 | `*compiler-options*`        | `:state/read` |      |
| 112 | `*data-readers*`            | `:state/read` |      |
| 112 | `*default-data-reader-fn*`  | `:state/read` |      |
| 113 | `*err*`                     | `:state/read` |      |
| 113 | `*file*`                    | `:state/read` |      |
| 113 | `*flush-on-newline*`        | `:state/read` |      |
| 113 | `*fn-loader*`               | `:state/read` |      |
| 114 | `*in*`                      | `:state/read` |      |
| 114 | `*math-context*`            | `:state/read` |      |
| 114 | `*ns*`                      | `:state/read` |      |
| 114 | `*out*`                     | `:state/read` |      |
| 115 | `*print-dup*`               | `:state/read` |      |
| 115 | `*print-length*`            | `:state/read` |      |
| 115 | `*print-level*`             | `:state/read` |      |
| 116 | `*print-meta*`              | `:state/read` |      |
| 116 | `*print-namespace-maps*`    | `:state/read` |      |
| 116 | `*print-readably*`          | `:state/read` |      |
| 117 | `*read-eval*`               | `:state/read` |      |
| 117 | `*reader-resolver*`         | `:state/read` |      |
| 117 | `*repl*`                    | `:state/read` |      |
| 118 | `*source-path*`             | `:state/read` |      |
| 118 | `*suppress-read*`           | `:state/read` |      |
| 118 | `*unchecked-math*`          | `:state/read` |      |
| 119 | `*use-context-classloader*` | `:state/read` |      |
| 119 | `*verbose-defrecords*`      | `:state/read` |      |
| 120 | `*warn-on-reflection*`      | `:state/read` |      |
| 121 | `*1`                        | `:state/read` |      |
| 121 | `*2`                        | `:state/read` |      |
| 121 | `*3`                        | `:state/read` |      |
| 121 | `*e`                        | `:state/read` |      |

## Effects: changes on every call (new)

| EDN | Name          | Effects   | Note                    |
| --- | ------------- | --------- | ----------------------- |
| 124 | `gensym`      | `:nondet` | destructure uses gensym |
| 124 | `destructure` | `:nondet` | destructure uses gensym |

## Effects: other threads (new)

| EDN | Name       | Effects                       | Note |
| --- | ---------- | ----------------------------- | ---- |
| 127 | `await1`   | `:concurrency`                |      |
| 127 | `seque`    | `:concurrency`                |      |
| 127 | `send-via` | `:concurrency` `:state/write` |      |

## Effects: run code (new)

| EDN | Name            | Effects          | Note                                          |
| --- | --------------- | ---------------- | --------------------------------------------- |
| 130 | `load-reader`   | `:eval`          |                                               |
| 130 | `compile`       | `:eval` `:io/fs` |                                               |
| 130 | `macroexpand`   | `:eval`          |                                               |
| 130 | `macroexpand-1` | `:eval`          |                                               |
| 131 | `test`          | `:eval`          | runs the function in the var's :test metadata |

## Effects: make a new reference type (new)

| EDN | Name           | Effects                     | Note                                                                                                                                                                                                                                                                                                                                                                       |
| --- | -------------- | --------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 138 | `atom`         | `:concurrency` `:state/new` | things made to change or be advanced: every call returns a new identity, and that identity is the point. P0-b drops :state/new when the object never leaves the function. Arrays are not here: they are values (Q22), so the array makers, aclone and amap are pure. atom, ref and agent exist for concurrency, so they also get :concurrency; volatile! is for one thread |
| 138 | `ref`          | `:concurrency` `:state/new` | things made to change or be advanced: every call returns a new identity, and that identity is the point. P0-b drops :state/new when the object never leaves the function. Arrays are not here: they are values (Q22), so the array makers, aclone and amap are pure. atom, ref and agent exist for concurrency, so they also get :concurrency; volatile! is for one thread |
| 139 | `volatile!`    | `:state/new`                |                                                                                                                                                                                                                                                                                                                                                                            |
| 139 | `transient`    | `:state/new`                |                                                                                                                                                                                                                                                                                                                                                                            |
| 139 | `re-matcher`   | `:state/new`                |                                                                                                                                                                                                                                                                                                                                                                            |
| 139 | `chunk-buffer` | `:state/new`                |                                                                                                                                                                                                                                                                                                                                                                            |

## Effects: read runtime state the function isn't given (new)

| EDN | Name                   | Effects                                   | Note                                                                                        |
| --- | ---------------------- | ----------------------------------------- | ------------------------------------------------------------------------------------------- |
| 143 | `satisfies?`           | `:state/read`                             | depend on which protocol extensions are loaded                                              |
| 143 | `extends?`             | `:state/read`                             | depend on which protocol extensions are loaded                                              |
| 143 | `find-protocol-impl`   | `:state/read`                             | depend on which protocol extensions are loaded                                              |
| 144 | `find-protocol-method` | `:state/read`                             |                                                                                             |
| 146 | `isa?`                 | 2 args: `:state/read`; other counts: none | two arguments use the global hierarchy, three take one as an argument                       |
| 148 | `pr-str`               | `:state/read`                             | read *print-…* vars and go through the open print-method; no arity takes those as arguments |
| 148 | `print-str`            | `:state/read`                             | read *print-…* vars and go through the open print-method; no arity takes those as arguments |
| 148 | `prn-str`              | `:state/read`                             | read *print-…* vars and go through the open print-method; no arity takes those as arguments |
| 148 | `println-str`          | `:state/read`                             | read *print-…* vars and go through the open print-method; no arity takes those as arguments |
| 150 | `format`               | `:state/read`                             | String/format uses the JVM's default locale                                                 |
| 151 | `*clojure-version*`    | `:state/read`                             |                                                                                             |

## Effects: internal writes (new)

| EDN | Name                 | Effects        | Note                                                                        |
| --- | -------------------- | -------------- | --------------------------------------------------------------------------- |
| 155 | `-cache-protocol-fn` | `:state/write` | set!s the protocol function's method cache; only protocol functions call it |

## Effects: the same within one run, may differ between runs (new)

| EDN | Name                  | Effects       | Note                                                    |
| --- | --------------------- | ------------- | ------------------------------------------------------- |
| 159 | `hash`                | `:nondet/run` | objects without their own hashCode get an identity hash |
| 159 | `hash-ordered-coll`   | `:nondet/run` | objects without their own hashCode get an identity hash |
| 159 | `hash-unordered-coll` | `:nondet/run` | objects without their own hashCode get an identity hash |

## Effects: call Java methods we can't see (new)

| EDN | Name              | Effects         | Note |
| --- | ----------------- | --------------- | ---- |
| 162 | `bean`            | `:unknown/java` |      |
| 162 | `construct-proxy` | `:unknown/java` |      |

## Which arguments get called

A parameter passed in one of these positions adds `:unknown/param` (positions count from 0). This replaces `:hofs` in the seed.

| EDN | Name                    | Positions                                           | Note                                                                 |
| --- | ----------------------- | --------------------------------------------------- | -------------------------------------------------------------------- |
| 168 | `alter`                 | 1                                                   | as in effects-seed.edn                                               |
| 168 | `apply`                 | 0                                                   | as in effects-seed.edn                                               |
| 168 | `comp`                  | all                                                 | as in effects-seed.edn                                               |
| 168 | `drop-while`            | 0                                                   | as in effects-seed.edn                                               |
| 168 | `every-pred`            | all                                                 | as in effects-seed.edn                                               |
| 168 | `every?`                | 0                                                   | as in effects-seed.edn                                               |
| 168 | `filter`                | 0                                                   | as in effects-seed.edn                                               |
| 168 | `filterv`               | 0                                                   | as in effects-seed.edn                                               |
| 168 | `fnil`                  | 0                                                   | as in effects-seed.edn                                               |
| 169 | `future-call`           | 0                                                   |                                                                      |
| 169 | `group-by`              | 0                                                   |                                                                      |
| 169 | `iterate`               | 0                                                   |                                                                      |
| 169 | `juxt`                  | all                                                 |                                                                      |
| 169 | `keep`                  | 0                                                   |                                                                      |
| 169 | `keep-indexed`          | 0                                                   |                                                                      |
| 169 | `map`                   | 0                                                   |                                                                      |
| 169 | `map-indexed`           | 0                                                   |                                                                      |
| 170 | `mapcat`                | 0                                                   |                                                                      |
| 170 | `mapv`                  | 0                                                   |                                                                      |
| 170 | `max-key`               | 0                                                   |                                                                      |
| 170 | `memoize`               | 0                                                   |                                                                      |
| 170 | `merge-with`            | 0                                                   |                                                                      |
| 170 | `min-key`               | 0                                                   |                                                                      |
| 170 | `not-any?`              | 0                                                   |                                                                      |
| 170 | `not-every?`            | 0                                                   |                                                                      |
| 171 | `partial`               | 0                                                   |                                                                      |
| 171 | `partition-by`          | 0                                                   |                                                                      |
| 171 | `reduce`                | 0                                                   |                                                                      |
| 171 | `reduce-kv`             | 0                                                   |                                                                      |
| 171 | `remove`                | 0                                                   |                                                                      |
| 171 | `run!`                  | 0                                                   |                                                                      |
| 171 | `send`                  | 1                                                   |                                                                      |
| 171 | `send-off`              | 1                                                   |                                                                      |
| 171 | `some`                  | 0                                                   |                                                                      |
| 172 | `some-fn`               | all                                                 |                                                                      |
| 172 | `split-with`            | 0                                                   |                                                                      |
| 172 | `swap!`                 | 1                                                   |                                                                      |
| 172 | `swap-vals!`            | 1                                                   |                                                                      |
| 172 | `take-while`            | 0                                                   |                                                                      |
| 172 | `trampoline`            | 0                                                   |                                                                      |
| 172 | `transduce`             | 0, 1                                                |                                                                      |
| 173 | `update`                | 2                                                   |                                                                      |
| 173 | `update-in`             | 2                                                   |                                                                      |
| 173 | `update-keys`           | 1                                                   |                                                                      |
| 173 | `update-vals`           | 1                                                   |                                                                      |
| 173 | `add-watch`             | 2                                                   |                                                                      |
| 175 | `repeatedly`            | 1 args: 0; 2 args: 1                                | changed: the position depends on the argument count                  |
| 176 | `sort-by`               | 2 args: 0; 3 args: 0, 1                             |                                                                      |
| 178 | `sort`                  | 1 args: none; 2 args: 0                             | new                                                                  |
| 179 | `into`                  | 0 args: none; 1 args: none; 2 args: none; 3 args: 1 |                                                                      |
| 180 | `sequence`              | 1 args: none; other counts: 0                       |                                                                      |
| 181 | `eduction`              | butlast                                             |                                                                      |
| 182 | `subseq`                | 3 args: 1; 5 args: 1, 3                             |                                                                      |
| 182 | `rsubseq`               | 3 args: 1; 5 args: 1, 3                             |                                                                      |
| 183 | `alter-meta!`           | 1                                                   |                                                                      |
| 183 | `alter-var-root`        | 1                                                   |                                                                      |
| 183 | `commute`               | 1                                                   |                                                                      |
| 183 | `vary-meta`             | 1                                                   |                                                                      |
| 183 | `send-via`              | 2                                                   |                                                                      |
| 184 | `add-tap`               | 0                                                   |                                                                      |
| 184 | `set-validator!`        | 1                                                   |                                                                      |
| 184 | `set-error-handler!`    | 1                                                   |                                                                      |
| 185 | `pmap`                  | 0                                                   |                                                                      |
| 185 | `pcalls`                | all                                                 |                                                                      |
| 185 | `with-redefs-fn`        | 1                                                   |                                                                      |
| 185 | `with-bindings*`        | 1                                                   |                                                                      |
| 185 | `bound-fn*`             | 0                                                   |                                                                      |
| 186 | `reductions`            | 0                                                   |                                                                      |
| 186 | `tree-seq`              | 0, 1                                                |                                                                      |
| 186 | `complement`            | 0                                                   |                                                                      |
| 186 | `completing`            | 0, 1                                                |                                                                      |
| 186 | `comparator`            | 0                                                   |                                                                      |
| 186 | `halt-when`             | 0, 1                                                |                                                                      |
| 187 | `sorted-map-by`         | 0                                                   |                                                                      |
| 187 | `sorted-set-by`         | 0                                                   |                                                                      |
| 188 | `iteration`             | 0                                                   | :somef, :vf, :kf and :initk are keyword arguments and aren't covered |
| 189 | `stream-reduce!`        | 0                                                   |                                                                      |
| 189 | `stream-transduce!`     | 3 args: 0, 1; 4 args: 0, 1                          |                                                                      |
| 189 | `stream-into!`          | 2 args: none; 3 args: 1                             |                                                                      |
| 190 | `proxy-call-with-super` | 0                                                   |                                                                      |
| 191 | `PrintWriter-on`        | 0, 1                                                |                                                                      |
| 192 | `->Eduction`            | 0                                                   |                                                                      |

## Macros

| EDN | Name          | Effects         |
| --- | ------------- | --------------- |
| 196 | `pvalues`     | `:concurrency`  |
| 196 | `vswap!`      | `:state/write`  |
| 196 | `future`      | `:concurrency`  |
| 196 | `time`        | `:io/console`   |
| 197 | `with-redefs` | `:state/write`  |
| 199 | `with-open`   | `:unknown/java` |
| 200 | `memfn`       | `:unknown/java` |
| 200 | `proxy-super` | `:unknown/java` |
| 201 | `..`          | `:unknown/java` |
| 202 | `bound-fn`    | `:state/read`   |

- **Add nothing themselves** (the code inside is analysed as usual): `->`, `->>`, `amap`, `and`, `areduce`, `as->`, `assert`, `binding`, `case`, `comment`, `cond`, `cond->`, `cond->>`, `condp`, `declare`, `delay`, `doseq`, `dosync`, `dotimes`, `doto`, `fn`, `for`, `if-let`, `if-not`, `if-some`, `io!`, `lazy-cat`, `lazy-seq`, `let`, `letfn`, `locking`, `loop`, `or`, `proxy`, `reify`, `some->`, `some->>`, `sync`, `when`, `when-first`, `when-let`, `when-not`, `when-some`, `while`, `with-bindings`, `with-in-str`, `with-loading-context`, `with-local-vars`, `with-out-str`, `with-precision`.
- **Define things** (fine at the top level; inside a function they mean `:state/define`): `definline`, `definterface`, `defmacro`, `defmethod`, `defmulti`, `defn`, `defn-`, `defonce`, `defprotocol`, `defrecord`, `defstruct`, `deftype`, `extend-protocol`, `extend-type`, `gen-class`, `gen-interface`, `import`, `ns`, `refer-clojure`.

## Special forms

Not public names, but clj-kondo reports them as `clojure.core` calls, so they must be listed or every `if` turns unknown.

- `set!`: `:state/write`
- **Add nothing:** `&`, `.`, `case*`, `catch`, `def`, `deftype*`, `do`, `finally`, `fn*`, `if`, `import*`, `let*`, `letfn*`, `loop*`, `monitor-enter`, `monitor-exit`, `new`, `quote`, `recur`, `reify*`, `throw`, `try`, `var`. `.` and `new` add nothing here because interop is recorded separately.

## Pure (370 names)

One line per first character. Note the line and name the function. In the EDN they are on lines 213–248.

- **symbols:** `*`, `*'`, `+`, `+'`, `-`, `-'`, `->ArrayChunk`, `->Eduction`, `->Vec`, `->VecNode`, `->VecSeq`, `/`, `<`, `<=`, `=`, `==`, `>`, `>=`
- **a:** `abs`, `accessor`, `aclone`, `aget`, `alength`, `any?`, `apply`, `array-map`, `assoc`, `assoc-in`, `associative?`
- **b:** `bases`, `bigdec`, `bigint`, `biginteger`, `bit-and`, `bit-and-not`, `bit-clear`, `bit-flip`, `bit-not`, `bit-or`, `bit-set`, `bit-shift-left`, `bit-shift-right`, `bit-test`, `bit-xor`, `boolean`, `boolean-array`, `boolean?`, `booleans`, `bounded-count`, `butlast`, `byte`, `byte-array`, `bytes`, `bytes?`
- **c:** `cast`, `cat`, `char`, `char-array`, `char-escape-string`, `char-name-string`, `char?`, `chars`, `chunk-cons`, `chunk-first`, `chunk-next`, `chunk-rest`, `chunked-seq?`, `class`, `class?`, `clojure-version`, `coll?`, `comp`, `comparator`, `compare`, `complement`, `completing`, `concat`, `conj`, `cons`, `constantly`, `contains?`, `count`, `counted?`, `create-struct`, `cycle`
- **d:** `dec`, `dec'`, `decimal?`, `dedupe`, `default-data-readers`, `delay?`, `denominator`, `disj`, `dissoc`, `distinct`, `distinct?`, `doall`, `dorun`, `double`, `double-array`, `double?`, `doubles`, `drop`, `drop-last`, `drop-while`
- **e:** `EMPTY-NODE`, `eduction`, `empty`, `empty?`, `ensure-reduced`, `even?`, `every-pred`, `every?`, `ex-cause`, `ex-data`, `ex-info`, `ex-message`
- **f:** `false?`, `ffirst`, `filter`, `filterv`, `find`, `first`, `flatten`, `float`, `float-array`, `float?`, `floats`, `fn?`, `fnext`, `fnil`, `frequencies`, `future?`
- **g:** `get`, `get-in`, `group-by`
- **h:** `halt-when`, `hash-combine`, `hash-map`, `hash-set`
- **i:** `Inst`, `ident?`, `identical?`, `identity`, `ifn?`, `inc`, `inc'`, `indexed?`, `infinite?`, `inst-ms`, `inst-ms*`, `inst?`, `instance?`, `int`, `int-array`, `int?`, `integer?`, `interleave`, `interpose`, `into`, `into-array`, `ints`, `iterate`, `iteration`
- **j:** `juxt`
- **k:** `keep`, `keep-indexed`, `key`, `keys`, `keyword`, `keyword?`
- **l:** `last`, `list`, `list*`, `list?`, `long`, `long-array`, `longs`
- **m:** `make-array`, `make-hierarchy`, `map`, `map-entry?`, `map-indexed`, `map?`, `mapcat`, `mapv`, `max`, `max-key`, `memoize`, `merge`, `merge-with`, `meta`, `method-sig`, `min`, `min-key`, `mix-collection-hash`, `mod`, `munge`
- **n:** `NaN?`, `name`, `namespace`, `namespace-munge`, `nat-int?`, `neg-int?`, `neg?`, `next`, `nfirst`, `nil?`, `nnext`, `not`, `not-any?`, `not-empty`, `not-every?`, `not=`, `nth`, `nthnext`, `nthrest`, `num`, `number?`, `numerator`
- **o:** `object-array`, `odd?`
- **p:** `PrintWriter-on`, `parse-boolean`, `parse-double`, `parse-long`, `parse-uuid`, `partial`, `partition`, `partition-all`, `partition-by`, `partitionv`, `partitionv-all`, `peek`, `pop`, `pos-int?`, `pos?`, `primitives-classnames`, `proxy-name`
- **q:** `qualified-ident?`, `qualified-keyword?`, `qualified-symbol?`, `quot`
- **r:** `range`, `ratio?`, `rational?`, `rationalize`, `re-matches`, `re-pattern`, `re-seq`, `reader-conditional`, `reader-conditional?`, `record?`, `reduce`, `reduce-kv`, `reduced`, `reduced?`, `reductions`, `rem`, `remove`, `repeat`, `repeatedly`, `replace`, `replicate`, `rest`, `reverse`, `reversible?`, `rseq`, `rsubseq`, `run!`
- **s:** `StackTraceElement->vec`, `second`, `select-keys`, `seq`, `seq-to-map-for-destructuring`, `seq?`, `seqable?`, `sequence`, `sequential?`, `set`, `set?`, `short`, `short-array`, `shorts`, `simple-ident?`, `simple-keyword?`, `simple-symbol?`, `some`, `some-fn`, `some?`, `sort`, `sort-by`, `sorted-map`, `sorted-map-by`, `sorted-set`, `sorted-set-by`, `sorted?`, `special-symbol?`, `split-at`, `split-with`, `splitv-at`, `str`, `string?`, `struct`, `struct-map`, `subs`, `subseq`, `subvec`, `supers`, `symbol`, `symbol?`
- **t:** `Throwable->map`, `tagged-literal`, `tagged-literal?`, `take`, `take-last`, `take-nth`, `take-while`, `to-array`, `to-array-2d`, `trampoline`, `transduce`, `tree-seq`, `true?`, `type`
- **u:** `unchecked-add`, `unchecked-add-int`, `unchecked-byte`, `unchecked-char`, `unchecked-dec`, `unchecked-dec-int`, `unchecked-divide-int`, `unchecked-double`, `unchecked-float`, `unchecked-inc`, `unchecked-inc-int`, `unchecked-int`, `unchecked-long`, `unchecked-multiply`, `unchecked-multiply-int`, `unchecked-negate`, `unchecked-negate-int`, `unchecked-remainder-int`, `unchecked-short`, `unchecked-subtract`, `unchecked-subtract-int`, `unquote`, `unquote-splicing`, `unreduced`, `unsigned-bit-shift-right`, `update`, `update-in`, `update-keys`, `update-vals`, `uri?`, `uuid?`
- **v:** `val`, `vals`, `var?`, `vary-meta`, `vec`, `vector`, `vector-of`, `vector?`, `volatile?`
- **w:** `with-bindings*`, `with-meta`
- **x:** `xml-seq`
- **z:** `zero?`, `zipmap`

## Decisions

- **Q1 `sort`** (EDN 262, Frank, 2026-12-22): pure. Changes to a new structure before it is returned are invisible to the caller. An object array argument sorted in place does change the input: flag only when that is visible (P0-b)
- **Q2 `sort-by`** (EDN 263, Frank, 2026-12-22): same as sort
- **Q3 `aget`** (EDN 264, Frank, 2026-12-22, Q20 reverses Q3): pure. Pure means the same argument values give the same result; an array's value is its contents at the call, so reading it is no effect. Making or changing a mutable object is (:state/new, :state/write)
- **Q4 `atom`** (EDN 265, Frank, 2026-12-22, narrowed by Q22): a factory that returns a new reference type on every call is not pure; new effect :state/new (also ref, agent, promise, volatile!, transient, re-matcher, chunk-buffer). Arrays are values, so the array makers are pure
- **Q5 `satisfies?`** (EDN 266, Frank, 2026-12-22, with a question mark): :state/read, since the answer changes when extensions are loaded (also extends?, isa? with two arguments, find-protocol-impl, find-protocol-method)
- **Q6 `pr-str`** (EDN 267, Frank, 2026-12-22): :state/read. No arity takes the *print-…* values as arguments, so it always relies on them (also print-str, prn-str, println-str)
- **Q7 `hash`** (EDN 268, Frank, 2026-12-22): the same within one run, may differ between runs; new effect :nondet/run (also hash-ordered-coll, hash-unordered-coll)
- **Q8 `read-string`** (EDN 269, Frank, 2026-12-22, with a question mark): :eval, since #=() can change the runtime; also :state/read for *read-eval* and the data-reader vars
- **Q9 `force`** (EDN 270, Frank, 2026-12-22): :state/read like deref; on a known delay it needs the same rule as D1
- **Q10 `*out*`** (EDN 271, Frank, 2026-12-22): reading any dynamic var is :state/read
- **Q5, Q6 and Q10, changed** (Frank, 2026-12-23): settings get their own label, `:state/settings`: the print, reader and compiler vars, `*out*`, `*err*` and `*in*`, `pr-str` and its kin, `format`, the type hierarchy (`isa?`, `satisfies?`, `parents` with one argument, …) and method tables. Not pure either way. Other dynamic vars stay `:state/read`. The tables above show the first decision; the EDN file is current
- **Q11 `persistent!`** (EDN 272, Frank, 2026-12-22): a transient used only inside a function must not taint it; P0-b covers this, so wire the table in together with P0-b
- **Q12 `re-find`** (EDN 273, Frank, 2026-12-22): with one argument it advances a Matcher, so :state/read and :state/write; with two it uses a private Matcher and stays pure. Needs the lookup by argument count
- **Q13 `agent`** (EDN 274, Frank, 2026-12-22): atom, ref and agent all get :concurrency, the reason they exist, plus :state/new
- **Q14 A function that returns a new mutable object** (Frank, 2026-12-22): not pure, though it changes nothing: it returns a different object every call, a class of its own. New effect `:state/new`, see Q16.
- **Q15 Writing to an argument** (Frank, 2026-12-22): plain `:state/write` for now.
- **Q16 Two new effects** (Frank, 2026-12-22): the names `:state/new` and `:nondet/run` stand. Neither changes anything, so both stay safe to run without approval (O6); neither counts as `:deterministic`. Design §7.2 lists them; `effects.clj` follows with P0.
- **Q17 Local objects stay pure** (Frank, 2026-12-22): what happens behind the curtain doesn't matter as long as the same input gives the same result. P0-b drops `:state/new` when the new object never leaves the function.
- **Q18 Second-look list** (Frank, 2026-12-22): OK as applied.
- **Q19 `:concurrency` for atom, ref and agent only** (Frank, 2026-12-22): OK; `volatile!` has `:state/new` alone.
- **Q20 Reading an argument** (Frank, 2026-12-22, round 4): pure means the same argument *values* give the same result, and an array's value is its contents at the call. So `nth`, `get`, `count`, `seq` and `aget` reading what they are given are pure; this reverses Q3. Making a mutable object that leaves the function (`:state/new`) or changing one (`:state/write`) is an effect, and so is reading state the function isn't given. The definition is in design §7.1.
- **Q21 The three signet functions** (Frank, 2026-12-22, round 4, settled by Q22): all three are pure. `le-bytes->bigint` reads its argument (Q20); the nonce functions return arrays, which are values (Q22).
- **Q22 Arrays are values** (Frank, 2026-12-22, round 5): judge by intent, not by Clojure's `=`, which compares arrays by identity: any function given two arrays with the same bytes returns the same result. Making or copying an array adds nothing (the array makers, `aclone`, `amap`); writing to one from outside the function is `:state/write`. `:state/new` stays for reference types, whose identity is the point (`atom`, `ref`, `agent`, `volatile!`, `promise`, `transient`, `re-matcher`, `chunk-buffer`). Narrows Q4. Written into design §7.1.
