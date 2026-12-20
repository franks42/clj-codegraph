# qwen: notes from the agent that ran Qwen4 locally (verbatim excerpt, 2026-12-20)

- Qwen4 (local, oMLX) finished in about 4 minutes; 105 valid lines, fqns and order match, only vocabulary names, four keys each.
- Pure: 35 functions. Most common: state/read (31), io/log (23), io/fs (20), state/write (18). Confidence: 74 high, 29 medium, 2 low.
- Run: 9 turns; read all.md in 10 chunks, wrote the file, checked it with two greps, reworded one reason with an edit. Context peaked at 162K tokens (262K setting needed); 105–117 tok/s.
- Rule 8: Qwen4 noticed the conflict between "use no tools" and the prompt to write a file. Command execution and web search were turned off.
- Judgment calls it flagged: def atoms have no effects when referenced (rule 5); ProcessHandle.isAlive as unknown/java and a memoized delay as state/read, both at medium confidence.
- Machine: thermal went from moderate to heavy, with throttling, near the end; memory pressure normal, no swap.
