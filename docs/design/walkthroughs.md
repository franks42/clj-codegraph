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

On the project page, choose "Signing a message" or "Verifying a signed message". Step with the buttons, the arrow keys, or by clicking the picture. The level switch changes the whole page.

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

## Recording a run (`bin/cg-record`)

`cg-record` runs an expression in a scratch copy of a project and writes the path it took as a draft walk. It runs the project's code, so it only ever starts by hand.

```bash
cd ~/Development/signet
../clj-codegraph/bin/cg-record --aliases :sodium --id verify-draft \
  --setup '(def e (signet.sign/sign-edn! {:hello "world"}))' \
  '(signet.sign/verify-edn e)'
```

- **The draft** has the steps in time order, with the code that runs in each, the kind of move, loops folded into one step ("3 times"), and small helpers only named. It has no texts: the page marks it as a draft and shows docstrings instead.
- **How it sees more than the graph:** it wraps the project's functions and the library functions they call, and at each call it looks at the open stack frames. Those show closures and protocol methods, with their lines.
- **Safety:** the run gets a copy of the project. On macOS a sandbox also blocks writing anywhere else and all network use; it can still read your files. Without a sandbox it refuses to run unless you pass `--no-sandbox`. Arguments and results aren't recorded, but the expression itself is stored in the draft.
- **Never overwrites** a file.

What it can't do:

- It sees calls, not decisions. In verifying, "is it still in time?" and "is it who I expected?" call nothing in the project, so I added those steps by hand.
- Only projects that run with the `clojure` command, and only the main thread. Calls on other threads are counted and reported.
- Macros, functions with primitive arguments and functions captured before the recording started aren't seen themselves. A `defmethod` isn't named.

## How the signing walk was made

1. Read the code from the entry point.
2. Record a real run in a scratch copy of signet: wrap the functions, sign twice, keep the order and the stack at the moment of signing.
3. Choose the steps: leave out helpers that don't move the story on, and split a function that is visited more than once.
4. Write the texts, and check every step against the graph and the recording.

Step 2 is now a tool, and the page does the checking of step 4. Step 3 and the texts are judgement.

## Walks through an exchange between two parties

Added 2026-12-24 for the handshake in `hybrid-flightdeck-noise`: Alice and Bob end up with a shared key without sending it. The protocol is one namespace of 343 lines, so finding the way isn't the hard part. The hard part is who knows what, and who has proven what, at each moment.

```bash
cd ~/Development/hybrid-flightdeck-noise && ../clj-codegraph/bin/cg-browse
```

**What's different on the page:**

- **Lanes are people:** Alice, the network, Bob. A step that both take has a stop in both lanes.
- **The puzzle** (Frank's idea): the five goals are pieces that come together. Every step says which piece it moves and what isn't proven yet. The last three fall into place with the very last message.
- **What must be true beforehand** comes first: they already know each other's public key, and that is how they know each other. Key distribution is outside the protocol.
- **The protocol's own notation,** with the current part marked, and what anyone on the network can see.
- **What each side holds:** its keys, and a fingerprint of everything said so far. Both come from a recorded run.

**One name for every key** (Frank, 2026-12-24: the explanations are confusing if the keys aren't told apart):

| Name                                   | What it is                                                                                   |
| -------------------------------------- | -------------------------------------------------------------------------------------------- |
| `pub-key-bob`, `priv-key-bob`          | a long-term key pair; the name ends with the owner                                           |
| `eph-pub-key-alice`, `eph-priv-key-…`  | an ephemeral key pair, for one exchange only                                                 |
| `box-1`, `secret-1`                    | round 1: a KEM ciphertext, and the shared secret in it                                       |
| `cek-1`                                | the content-encryption key that round 1 leads to                                             |
| `cek-alice-to-bob`, `cek-bob-to-alice` | the final content-encryption keys, one for each direction                                    |

- _Private_ is always half of a pair, and _secret_ is always shared. So "secret key" isn't used, although the code's `sk` stands for it.
- The purpose is left out here, because all key pairs lock and open boxes. A walk with signatures as well needs it: `pub-verify-key-alice`, `priv-sign-key-alice`, `pub-enc-key-alice`, `priv-dec-key-alice`.
- There is no KEK in this protocol: no key wraps another key. The walk says so.
- The same names are used at all levels. Pointing at one shows its meaning, and a list below the steps has them all.
- Next to the code, "In this code" says which name goes with `sk`, `peer-pk` and so on. It differs per step: `sk` is Alice's in one and Bob's in another.
- A test checks that every key name in the texts is on the list, and that phrases such as "her own long-term key" or "key 1" don't come back.

**Extra keys in the walk file:**

| Key                             | Meaning                                                                                   |
| ------------------------------- | ----------------------------------------------------------------------------------------- |
| `:start-here`                   | per walk: `{:nr :why}`, its place in the reading order and one line for the project page  |
| `:lanes`                        | per walk: the parties, `{:id :name :what}`                                                |
| `:goals`                        | per walk: the pieces of the puzzle, `{:id :name :means}`                                  |
| `:pattern`                      | per walk: the protocol in its own notation; a step's `:token` marks its part              |
| `:lane`                         | the party that takes this step, or several                                                |
| `:pieces`                       | which goals move: `{goal [:part or :done, "why"]}`; also `:fake` and `:misfit`            |
| `:given`, `:not-yet`, `:limits` | what must be true beforehand, what isn't proven yet, what the finished puzzle doesn't give |
| `:at`, `:has`                   | which recorded state each side is in, and what it has                                     |
| `:keys`, `:key-names`           | per walk: each key's `{:name :kind :means}`; what the numbered keys of the run are called |
| `:names`                        | what the names in this step's code stand for: `[["sk" "priv-key-bob"]]`                   |
| `:sees`, `:attacks`             | what a listener sees; what happens if somebody swaps a piece                              |
| `:move`                         | also `:next` (the program calls it) and `:message` (the other side runs it)               |

A step without `:in` has no code, such as the one with the goals.

**What is checked:** `tools/walks/kknoss.clj` runs the handshake with throwaway keys. It records the state of both sides after each operation, and tests 22 claims the texts make. For example: with both long-term keys and a recording, message 2 still can't be opened. It never prints keys. It doesn't show that the protocol is secure, and no tool checks the sentences themselves.

**Why all the tricks** (Frank, 2026-12-24). The walk says what each one is for, not only how it works:

- **At the pot** ("secret-1 becomes cek-1"): why the secrets are mixed. At 101 in Frank's notation: `(mix pot-1 secret-2) ==> pot-1+2`, `pot-1+2 =X=> secret-1`. The pot's name says which secrets are in it. At 201 all rounds in one table. Each secret has one good property; the mixed key has them all, and can't be traced back.
- **At the first seal**, 201: `mix-key!` and `mix-hash!` side by side, because they're easily confused.
- **At the final keys** ("Two final keys, and the leftovers are destroyed"): a look back at boxes, burned keys, mixing, two kinds of locks, and the box that is wrapped twice.
- **What the fingerprint is** ("Start from what both already know", 201): of the conversation, not of a key. And at the pot: why it starts without a secret.
- **What if a message gets lost** (last step): the session stays as it was, and sending the same sealed message again repairs it. The protocol checks the order but can't repair it, so it needs something like TCP underneath.

**How two keys make one secret** (Frank, 2026-12-24: novices often don't grasp how Diffie-Hellman works). A walk of its own, 12 steps, linked from the handshake: `hybrid-flightdeck-noise.dh.edn`.

- It starts with small numbers, then shows three variants: both pairs long-term, Alice's ephemeral, both ephemeral. The last two steps show the exchange inside `box-1`, in the project's own rebuild of X-Wing.
- **The catch it explains:** with only Alice's pair ephemeral, `priv-key-bob` still opens a recording later. Forward secrecy needs something fresh from both sides.
- **The X in X25519** is the x-coordinate, not "eXchange", which is a good memory aid: "X25519 is the recommended Montgomery-X-coordinate DH function" ([D. J. Bernstein, CFRG list, 2014](https://mailarchive.ietf.org/arch/msg/cfrg/-9LEdnzVrE5RORux3Oo_oDDRksU/)).
- Shared secrets are called `sec-key-alice-bob`, `eph-sec-key-alice-bob` and `both-eph-sec-key-alice-bob`. A pair made just for a box ends with the box: `eph-priv-key-box-1`.
- `tools/walks/dh.clj` tests 15 claims with throwaway keys. "Can't be computed" there means: not by any X25519 combination of the keys an attacker has.
- A code block that starts with ```` ```keys ```` colours and explains the key names in it, for any walk with `:keys`.
- `[[walk:ID|text]]` in a text links to another walk of the same project.

**What's inside a box** (Frank, 2026-12-24: are the secrets of X25519 and ML-KEM mixed by a hash?). A walk of its own, 9 steps, linked from the handshake and from the Diffie-Hellman walk: `hybrid-flightdeck-noise.box.edn`.

- It follows `box-1` through the project's own rebuild of X-Wing: two keys in one, both locks, the hash that joins them, and Bob's side.
- **ML-KEM with small numbers,** on a clock with 97 hours: sums that are nearly right.
- **Two levels of mixing:** two secrets inside each box, then the three results in the pot. The handshake walk says so too, at `box-1`.
- **"Box" isn't NaCl's `box`** (Frank asked). It stands for a KEM ciphertext: you can't put a message in it, and it doesn't show who sent it.
- Names: `mlkem-` and `x25519-` in front say which half, as in `x25519-secret-1`.
- **ML-KEM next to X25519** (Frank asked whether ML-KEM sends the secret encrypted): it encrypts the random bytes that the secret is made from, while X25519 sends only a public key. Step 5 has the table, step 4 shows the likeness to Diffie-Hellman.
- `tools/walks/box.clj` tests 15 claims with throwaway keys.

**Start here** (2026-12-24). The project page lists walks with a `:start-here` first, in their reading order, with one line each: Diffie-Hellman, the box, the handshake, Mallory. Other walks follow below, as before.

**An introduction per project** (2026-12-25). `<project>.intro.md` in the folder with the walks shows above "Start here". The first is Frank's "Why hybrid?": why two methods, one key to the outside and two inside, what follows the key exchange, and whether the methods can be replaced. It names a date for the state of the research, because both methods got new theoretical attacks in the last weeks of 2026. Texts can now link to `https://` pages, for sources.

**Mallory comes to visit** (Frank: the honest exchange first, 2026-12-24). A walk of its own, 8 steps, linked from the last step of the honest one: `hybrid-flightdeck-noise.mallory.edn`.

- **First try:** Mallory changes one piece of the honest exchange. All attempts in one table, with who refuses and why.
- **Second try:** they write a whole message 1 themselves. That fits for a surprisingly long time, until `box-3`.
- **What it teaches:** a seal needs the right key and the right fingerprint. With another key in the place of `eph-pub-key-alice`, the key is right and the fingerprint wrong; at the end it's the other way round (`cek-wrong`).
- Same key names as in the honest walk, plus `eph-pub-key-mallory`, `secret-wrong`, `pot-wrong` and `cek-wrong`.

**The recorder isn't ready for this:** `cg-record` gave 184 steps for message 1 alone, mostly from the generated C binding, and got stuck drafting the whole handshake. It needs a way to skip such namespaces.

## Next steps to consider

1. ~~A `cg record` command that runs an expression in a scratch copy and proposes the steps.~~ Done 2026-12-23, see "Recording a run".
2. A second scenario on the same walk (first use, or a key record instead of a handle), to show how the path differs.
3. Store walks like explanations: in the database, pinned to code hashes, reviewable.
4. `cg walk NAME` and an MCP tool, so an AI gets the AI-level text in one call.

## Open questions

- **The puzzle (2026-12-24):** is it clear at each step why a piece is only "begun"? And is 18 steps too many for 101? (One was added for the key names.)
- **Mallory (2026-12-24):** ~~as a walk of their own, as written now, or as a switch on the honest walk that swaps pieces?~~ Now a walk of their own, linked from the honest one. Is the table of single changes clear enough, or should each be a small walk with pictures?
1. Does stepping through it make signing clearer to you than the explanations of `signet.vault` did? What's missing or in the way?
2. Is the picture right as lanes over time, or did you have something else in mind for 101?
3. Which should come next: recording as a tool, a second scenario, or a second operation (say, verifying)?
4. Should we measure whether it helps an AI? For example: the same questions about signing, with and without the walk.
5. Where should walks live: here, or in the project they describe, so that they change with its code?
