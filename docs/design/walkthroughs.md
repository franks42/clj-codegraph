# Walks: following one operation through the code

Frank's idea (2026-12-22), with a first prototype. A project has a few things it is _for_; for signet, one is signing. Purpose turns the big web of calls into one directed path. A walk follows that path step by step, like a debugger, with explanations at 101/201/301/AI level, and fades everything that isn't on it.

## Short answer

- **Doable?** Yes. The prototype walks through signing in signet: 14 steps, 11 of the project's 541 definitions, 4 of its 19 namespaces.
- **Could it work?** Yes, but not from the call graph alone. Three of the 14 steps go through a protocol method or a function passed in, and those are the steps where the key is used. A recorded run shows them.
- **Would it help people?** I expect so, most of all where time order and file order differ: `vault/sign` is visited twice, and its body runs four steps after it's called. Only you can judge that.
- **Would it help AIs?** Not shown. An AI can already read the functions; a walk saves it finding the path and names the calls it can't see statically. It can be measured, see Open questions.

## Try it

```bash
cd ~/Development/signet && ../clj-codegraph/bin/cg-browse
```

On the project page, choose "Signing a message". Step with the buttons, the arrow keys, or by clicking the picture. The level switch changes the whole page.

## What you see

- **The picture:** a lane per namespace, time from left to right. At 101 the stops have names in words, from 201 the names of functions. A dashed arrow is a call that only the recorded run shows.
- **The step:** what happens and what is "in hand" at that moment. From 201 also the open functions (as in a debugger's call stack), other ways it could go, and how we know this step is right.
- **The code** (from 201): the function as it is now. What happens in this step is highlighted, the rest of the path is normal, everything else is faded.
- **The parts of the project that take part** (from 201): the dependency layers, with the namespaces that have no step faded and the current one outlined.

## How a walk is stored

One EDN file per walk, for now in `docs/design/walk-trial/`. Nothing goes into the database, and nothing is written to signet.

| Key         | Meaning                                                                                       |
| ----------- | --------------------------------------------------------------------------------------------- |
| `:in`       | the function this step is in                                                                  |
| `:focus`    | the pieces of its source that run now, as text, so that they survive moving lines             |
| `:move`     | `:call`, `:dispatch` (chosen at run time), `:callback`, `:continue` or `:return`              |
| `:parent`   | the step that opened this one; gives the call stack                                           |
| `:carrying` | what is in hand                                                                               |
| `:branches` | "when this holds, that happens instead"                                                       |
| `:text`     | the explanation per level                                                                     |
| `:recorded` | per walk: the project functions a real run went through, in order, with the commit            |

## What is checked, and what isn't

- Every `:call` step is looked up in the code graph, and the page says so. In the signing walk: 7 calls in the graph, 3 seen only in the recording, 4 that start or go on in an open function, 0 unconfirmed.
- If the code in a step's focus is gone, the step says that the code has changed. A change elsewhere in the function isn't noticed yet; explanations have pins for that.
- The choice of steps and the texts are written by a model and not reviewed. No tool checks that a sentence is true.
- The recording covers one scenario: the second `sign-edn!`, with the libsodium backend. The branches were read from the code, not run.

## How it was made

1. Read the code from the entry point.
2. Record a real run in a scratch copy of signet: wrap the functions, sign twice, keep the order and the stack at the moment of signing.
3. Choose the steps: leave out helpers that don't move the story on, and split a function that is visited more than once.
4. Write the texts, and check every step against the graph and the recording.

Steps 2 and 4 can become tools. Step 3 is judgement.

## Next steps to consider

1. A `cg record` command that runs an expression in a scratch copy and proposes the steps. Recording runs the project's code, so it must stay an explicit action.
2. A second scenario on the same walk (first use, or a key record instead of a handle), to show how the path differs.
3. Store walks like explanations: in the database, pinned to code hashes, reviewable.
4. `cg walk NAME` and an MCP tool, so an AI gets the AI-level text in one call.

## Open questions

1. Does stepping through it make signing clearer to you than the explanations of `signet.vault` did? What's missing or in the way?
2. Is the picture right as lanes over time, or did you have something else in mind for 101?
3. Which should come next: recording as a tool, a second scenario, or a second operation (say, verifying)?
4. Should we measure whether it helps an AI? For example: the same questions about signing, with and without the walk.
5. Where should walks live: here, or in the project they describe, so that they change with its code?
