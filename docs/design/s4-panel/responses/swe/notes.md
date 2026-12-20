# swe: comments that came with the reply (verbatim, 2026-12-20)

Done. answers.jsonl contains 105 JSON Lines, one per function, in the order given in all.md — verified the fqns match the headings 1:1.

A few judgment calls worth noting:

- Delay deref (@ on the fact-store index in stroopwafel.datalog, @basis in build.clj): I did not count as state/read, since the vocabulary names atom/ref/agent/volatile and forcing a delay is memoization of a pure value.
- process-alive?: tagged nondet (reads OS process state that changes over time) rather than io/process, since it neither starts nor controls a process.
- Vault ops (hmac, sign, commitment, derive!, save!): state/read + concurrency (gate semaphore) + unknown/dispatch (Provider protocol) + unknown/param (stored :on-use/:on-lock callbacks) + state/write/io/fs on the auto-lock save path. Medium confidence there — the callback effects are inherently opaque.
- lending-provider: the call itself only constructs a reified provider, but its methods lexically invoke the supplied storage fns and destroy-material!, so I reported unknown/param + state/write.
- -generate-secret! (bare protocol method): unknown/dispatch + nondet (contract says random bytes).
