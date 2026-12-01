# N.O.X. Program Runtime v1 — R1b / P0

Program = typed data synthesized by the model, not executable JVM or shell code. This first slice is deliberately disconnected from Android and the planner. The pure Kotlin JVM module :program is tested by the existing app CI task dependency; there is no production app dependency yet.

## Grammar (v1)
One bounded s-expression: (program 1 STATEMENT...). Whitespace separated tokens, quoted strings with escapes \", \\, \n, \t. Names are ASCII identifiers; $name refers to a host parameter or typed variable. App references must be host-supplied Parameter.App. Text is literal, Parameter.Text, or a text variable. No arbitrary commands, recursion, network, code evaluation, or dynamic operation names.

Statements:
- (launch $app), (observe)
- (find handle "role" ["text" or $text]), (read handle value)
- (let variable TEXT)
- (tap handle), (type handle TEXT), (scroll handle up|down)
- (assert (eq $observed TEXT)), (assert (contains $observed TEXT))
- (if PRED (block ... ) [(block ...)])
- (for key (TEXT...) (block ...)), (until N PRED (block ...))
- (hole "question"), (finish [$observed ...])

Find and every read/action obtain a fresh observation. Exact role/text selector must resolve uniquely, same synthetic scope and node fingerprint required before use. BoundTarget passed to World is not a production Android identity or permission certificate. Future adapter must enforce existing live gates and durable attempt journal; snapshot/dispatch not atomic. Static capability union checked before any execution, including unreachable branches; all actual authorization remains with World.

Read evidence is historical and RAM-only: source scope, node key, snapshot version, statement ID and observed text. Predicates compare historical typed reads, not model assertions; re-read to test a new state. Variables declared inside branches/loops do not escape, existing same-typed bindings may update. Host parameters are immutable. Loop counts and statement/depth/source/token sizes bounded; global fuel charges statements, loop iterations, observation calls and action dispatch. Every runtime instance single use, unknown effect or exception suspends immediately with no retry. In-memory attempts are not crash-safe; R2 must connect the existing durable journal before real actions.

Hole returns a fresh snapshot and NEEDS_SYNTHESIS, does not execute suffix. Finish returns SEGMENT_COMPLETE with referenced evidence IDs only, never goal SUCCESS. PARTIAL for exhausted fuel/loop, REJECTED for typed failure, SUSPEND_RECONCILE for unknown dispatch, CANCELLED for cancellation. No resume/patch, persistent skills, real UI identity, generic record extractor, complete TaskContract/ClaimLedger or model generation yet.

## Acceptance
Hand-authored JVM fixtures exercise generic keypad, observation loop and unfamiliar layout/hole; negative tests cover type/capability, bounded execution, unknown/throwing effect, permission denial, ambiguous/recycled/scope/stale targets and evidence assertions. Fixtures are not production programs or proof of intelligence. R2 production adapter + R3 local synthesis/repair + R4 distinct observed records and physical Calculator/Avito/held-out tasks remain mandatory. No claimed speedup.
