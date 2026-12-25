# Why hybrid?

This protocol is called _hybrid_ because it uses two very different key-exchange methods side by side. Each produces a shared secret on its own, and the two are fused into one. The callers notice nothing of this: they see one public key per participant, and one simple interface for exchanging mutually authenticated, encrypted messages.

The reason is not to depend on a single method. If one is broken, by new mathematics or by a quantum computer, the other is designed to be enough to keep the messages secret and the parties authenticated.

## Two methods, and why neither is enough

The two methods are X25519, based on a conventional elliptic curve, and ML-KEM, a post-quantum method based on lattices. At the time of writing, no practical attack on either is known, but confidence in both is being tested:

- **X25519:** a large quantum computer would break it, and [estimates of how large](https://arxiv.org/abs/2609.05625) keep coming down. [New algorithms for ordinary computers](https://eprint.iacr.org/2026/3187) also chip away at elliptic curves, so far only in theory. Standards bodies therefore [urge everyone to stop relying on elliptic curves alone](https://postquantum.com/security-pqc/nist-ir-8547-final/).
- **ML-KEM:** it's much younger, and [recent theoretical results](https://pqshield.com/publications/did-anthropic-break-pqc-no-far-from-it-and-here-is-why/) on the kind of lattices it uses, though far from practical, show that this research is still moving too.

A hybrid hedges against surprises on either side.

## One key to the outside, two inside

Because both methods are used, each party needs two private keys of its own, and two public keys of the other party. The implementation hides this behind its interface and its key formats. You only deal with one private key and one public key:

| What you see    | What's inside                                                                           |
| --------------- | --------------------------------------------------------------------------------------- |
| one private key | one secret of 32 bytes, from which both key pairs are derived whenever they're needed   |
| one public key  | the two public keys in a row, in a fixed format, so the other party can take them apart |

There's a price for this simplicity: whoever steals that one secret has both private keys. Two methods protect against broken mathematics, not against theft.

The parties must know each other's public key beforehand, and be sure that it's the right one. How they get it isn't part of this protocol.

## After the key exchange

Only the key exchange is hybrid. Once it's finished, both parties hold the same session keys, and what follows is a conventional exchange of messages, encrypted with a symmetric cipher. It inherits the mutual authentication: only these two parties have the keys, so a message that opens must come from the other one.

## Can the methods be replaced?

The idea doesn't depend on these two methods. Either could be replaced by a similar one without changing how callers use the protocol. The way the two secrets are fused would have to be [reviewed again](https://www.ietf.org/archive/id/draft-connolly-cfrg-xwing-kem-11.txt), though, and both sides would have to switch together, with new keys.

## Where the name comes from

_Noise_ is the [Noise Protocol Framework](https://noiseprotocol.org/noise.html), a construction kit for secure protocols that Trevor Perrin began in 2013. WhatsApp and WireGuard use it. You pick a handshake pattern and the algorithms, and the name of the protocol says which: in `KKnoss`, each K means that one party's long-term public key is _known_ to the other beforehand, and `noss` that the `ss` step is left out, the one that combines both long-term keys. ML-KEM can't do that step.

The name was coined by Perrin, who worked on it with Moxie Marlinspike. The archives we looked at don't say what it refers to. It may be a play on _signal versus noise_. Or it may describe what an eavesdropper sees: [the first design, from February 2013](https://github.com/noiseprotocol/noise_spec/wiki/Noise-design/89afe6ef1c02ddc8a32df6fe5c709f4ac3683014), wanted encrypted files to be "indistinguishable from random", so without the key they're just noise. It isn't a nod to the Signal app, which got its name only in 2014.

In this project's name, _noise_ has two meanings. The handshake follows a pattern from Perrin's Noise. And there's real noise inside: ML-KEM only works because small errors, added on purpose, hide the private key. [[walk:box|What's inside a box]] shows how, in step 4. So noise is added to the signal inside the protocol, and on the wire the encrypted messages look like nothing but noise.

The rest of the name says what was changed: _hybrid_ for the two methods, and _FlightDeck_ for the symmetric cipher that replaces Noise's own. It follows a Noise pattern, but can't talk to other Noise programs.

_Written by Frank, edited by Claude Opus 5.6, who also wrote the part about the name. The state of the research is that of 25 December 2026._
