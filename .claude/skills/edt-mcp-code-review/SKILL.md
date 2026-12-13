---
name: edt-mcp-code-review
description: How to review an EDT-MCP pull request — your own before a push, a contributor's, or a fix round answering findings. Covers the defects reviews here keep finding - a second copy of an existing helper or contract, two completion paths racing over one release, shared cached state mutated per request, classification by message text, content leaking from a caller-named file, tests that pass on the unfixed code or depend on the scheduler, and e2e checks weaker than the contract. Use when reviewing or re-reviewing a PR, answering review findings, or before pushing a fix round.
---

# EDT-MCP — reviewing a change

A review answers two questions: **is it correct**, and **does it fit** — does the change add a
second owner for something the codebase already owns? Most findings here are the second kind. A
contributor's agent writes a fresh helper because it did not search, and the copy drifts later.

Review the branch's own change, not master's: `git diff $(git merge-base origin/master HEAD)..HEAD`.

Before reviewing a change to a trust boundary, apply [edt-mcp-security](../edt-mcp-security/SKILL.md).
Check alternate callers and the negative test for each new permission or sensitive data flow.

## 1. Search before accepting new code

For every new class, method, constant, regex or validation block in the diff, search for an
existing owner (`grep` under `utils/`, `protocol/`, `tools/base/`). The concepts that get
re-invented most often:

| Concept | Owner — use it, do not copy it |
|---|---|
| Two completion paths (a caller with a deadline and a Job's terminal notification) releasing one guard | `BoundedJob.DeferredCleanup` — pass `jobFinished()` as the completion callback, call `afterBoundedWait(conclusive)` in the caller's `finally`; `untilJobFinished(cleanup)` when an early release is worse than a retained hold |
| Run an action at most once | `Runnables.once` |
| Release a resource held by several owners | `SharedRelease` |
| Time left on a deadline | `BoundedJob.Deadline.remainingMs()` |
| A bounded, cancellable background run | `BoundedJob.run` / `runWithDeadline`; `ConsentOperationBudget.run` for operations behind a consent preview (it owns the default preview budget) |
| A wait that honours an interrupt | `InterruptiblePause` |
| Exact integer from JSON text | `JsonNumbers.parseIntegralInt` / `parseIntegralLong`; parameters via `JsonUtils.extractIntArgument`, `JsonNumbers.extractLongArgument` or `JsonNumbers.extractStrictInt` |
| Recognising a platform exception signature (unwrap reflective wrappers, type, top frame) | `PlatformFailures` — add an `isXxx(Throwable)` there, keep the decision in the caller |
| "Our own validation refused the input" | an exception implementing `Refusals.Marker`, not a message match |
| Credentials in text | `SecretScrubber` |
| Markdown cells, tables, oversized output | `MarkdownUtils`, `Pagination`, `OutputSizeGuard` |
| Tool error | `ToolResult.error(...).toJson()` |

A near-copy counts too: a second "once" guard, a second remaining-time formula, or a fallback such as
`budget != null ? budget : new …` that repeats what the owner already does. Name the owner and the
line in the finding. A finding that only says "duplicate" gives the author nothing to act on.

For a Java API move, search direct calls, method references, reflective lookups and tests that inspect sources. Verify the MCP name, schema, errors and transaction boundaries remain intact. Include all callers and extracted classes in the [architecture and PMD comparison](../edt-mcp-architecture/references/checks.md).

## 2. One contract, one validator

- Untrusted input (a manifest, a file, a JSON payload) is **parsed once** into a typed value,
  at the layer that owns the format. Other layers render that value; they do not validate it again.
  Two validators of one format will drift apart.
- A value the validator builds is **used**, not thrown away. If it constructs `Options` and then
  checks `events` item by item, compare `events` with `options.events()` instead.
- **Fields the writer always writes together are validated together.** For example, a status and
  the timestamp that comes with it: reject a pair the writer never produces.
- A constant (regex, status set, limit) has **one definition**. Build longer patterns from it
  rather than repeating the literal.

## 3. Concurrency and lifecycle

- **Two paths that both end one piece of work.** Examples: a caller hitting its deadline and a Job
  notification, or a timeout and a completion callback. Exactly one path performs the release, and
  which one does is decided by an ownership protocol, not by whichever runs first.
  `BoundedJob.DeferredCleanup` is that protocol. A fix that only narrows the window is not a fix.
- **A returned outcome must not be ignored.** A `boolean`, a `Result` or an `Outcome` is either
  acted on or the API is wrong. An ignored "did it finish?" is a race.
- **Objects in a shared cache are immutable.** Never reset or refill a field of a cached object on
  a cache hit: a concurrent request reads it half-written. Per-request data, such as a manifest
  read now, travels with the request. Read a shared field once into a local and use the local.
- **A conclusive outcome is classified per caller.** What counts as "the work provably ended"
  differs between callers. A deadline that started before the work was admitted is not proof
  that the work never ran.

## 4. Classification is structural

- Decide by type, marker interface or a field — never by `getMessage().contains/equals/startsWith`.
  A reworded message then degrades silently. Give the code's own refusals a dedicated exception
  type or a reason field.
- A platform exception signature belongs in `PlatformFailures`, behind the existing
  transparent-wrapper unwrapping.

## 5. Content from a caller-named path

A tool that reads a file the caller names, such as a log or a manifest next to it, may have been
pointed at any file. Its errors and diagnostics report **path, offset and a content-free reason**.
They never quote a line, a key, a token or a parser message that echoes the input. This applies to
every path that reads the file, including a second read later on: route all of them through one
content-free reason.

## 6. Tests

- **RED on the base.** A regression test fails on the unfixed code. The PR says how this was
  checked, for example by reverting the fix locally and naming the failure.
- **Through the production entry.** Exercise the overload, flag value and wrapper that production
  calls, such as `optional=true` or the rename wrapper, not a sibling overload. When a log line is
  part of the contract, assert it (`ILogListener`).
- **No scheduler luck.** Do not use `Thread.sleep` to arrange an ordering. Force each order with
  latches or seams, and assert that the order was actually reached. A race fix is tested in
  **both** orders. A test that passes on the old code whenever the other thread happens to win is
  probabilistic, not a regression test.
- **No wall-clock deadline that starts before the work enters.** On a slow runner the work never
  starts, and the test fails while the code is correct. Inject the clock: many owners take a
  `LongSupplier` (for example `ConsentOperationBudget(long, HostKind, LongSupplier)`).
- **Assert values, not presence.** Check booleans by value, require "the other marker" to be absent,
  pin an exact message or entry rather than a substring when the contract is exact, and require
  every distinct key and value of a no-leak fixture to be absent.
- **Each rule a validator enforces gets a negative case**, including each inconsistent direction of
  a paired field.
- **Concurrent paths get a concurrent test.** Run two overlapping requests on the shared object.

### e2e

- An e2e test **fails on a tool that does nothing**. Combine `assert_ok` with positive content
  (counts, names, offsets) and the negative assertions. An "is absent" check alone passes on an
  empty answer or a blanket refusal.
- Envelopes are strict: `structuredContent` must be an object, with the success flag and the exact
  error. A harness branch guarded by `if isinstance(r.structured, dict)` accepts a missing envelope.
  Add the malformed and missing envelopes as negative runner cases.
- Reuse the shared helpers (`assert_error_quality`, `assert_marker_contract`,
  `assert_no_marker_fields`, `assert_no_diff`, `poll_*`) and the existing fixture or dispatcher of
  the file. Do not write a second loop over the same actions.

## 7. Docs

- If a change alters what an agent should do after an answer (a recovery contract, a marker, a
  refusal), the tool's guide says how to read it. Keep the text in the guide, not in `tools/list`
  prose; see `edt-mcp-tool-descriptions`.
- A guide near its output cap stays net-neutral.
- `docs/tools/` pages and the golden are regenerated when the wire surface changes.

## 8. PR hygiene

- Rebased on current master with no conflicts. The description matches the final code, not the
  first attempt.
- Draft until the `edt-mcp-ready-to-deploy` gate passes.
- Every finding gets a reply: what was done and the evidence (test name, RED/GREEN, file:line), or
  a reasoned decline. Resolve the thread after replying.
- Mixed `&&`/`||` conditions are parenthesised.

## Writing the review

- Each finding: severity (**P1** wrong result or data loss · **P2** a real defect or a second owner
  · **P3** test, docs or readability), **file:line evidence**, and a concrete fix that names the
  existing owner. Verify every claim against the code before posting, including claims from Codex
  or any other reviewer. A false finding costs more than a missed one.
- Separate what the PR introduced from what was already on master. A pre-existing defect is
  declined for this PR and filed separately, unless the PR made it worse; say which.
- **Re-review.** Make a table of each earlier finding: fixed, declined-ok or still open, with
  evidence. Then list new findings in the code changed since the last reviewed commit
  (`git log --no-merges <reviewedSha>..HEAD`). Do not re-litigate settled points.
- End with a verdict: *mergeable* · *mergeable after the listed fixes* · *rework*.
