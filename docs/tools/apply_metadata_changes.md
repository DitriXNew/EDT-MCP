# apply_metadata_changes

Run a sequence of create_metadata / modify_metadata / delete_metadata calls on one project in one request. Each step is {action, ...that tool's own arguments without projectName}. The whole batch is checked first. Steps then run in order and the batch STOPS at the first failed step: earlier steps stay applied, each step is atomic on its own, the batch is not. With a delete step, call WITHOUT confirm to preview, then again with confirm=true and expectedHash. A jobId may be returned: poll get_job_status. Before any retry check that job and send only retry.remainingOperations, never completed steps. Parameters and examples: get_tool_guide('apply_metadata_changes').

Skill: `edt-metadata-changes`: load it by name, or resources/read `skill://edt-metadata-changes/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required). One project per batch. |
| operations | yes | array | Steps in run order, 1..50 (required). Each: {action:'create'\|'modify'\|'delete', ...}; the other keys are that tool's own arguments as in a direct call, without projectName/confirm/expectedHash/waitForReadySeconds. |
| confirm | — | boolean | With a delete step: false/omitted = preview only, true = run (needs expectedHash). Without one the batch runs at once; false asks for a dry check. |
| expectedHash | — | string | The preview's contentHash; required with confirm=true when a delete step is present. |
| waitForReadySeconds | — | integer | Per step: wait up to this many seconds (0..900, default 120) for the project to be ready before its write; still not ready: that step is not written and the batch stops. |
| waitSeconds | — | integer | How long this call waits for the batch job (0..45, default 20); expiry does not cancel the batch, it returns the jobId. |

## Guide
Runs a sequence of `create_metadata`, `modify_metadata` and `delete_metadata` calls on ONE project in one request. It has no write logic and no step schema of its own: every step is checked against the delegated tool's live schema and runs through that tool's full pipeline (readiness, lifecycle and building gates, its own pre-flight against the current model, consent, its own BM transaction, export barrier, written-object markers). Read the three tools' guides for what a step may carry.

## What it does and does not give you
- One request, the whole batch checked before anything is written (unknown fields inside a step, wrong types, dependencies between steps), one consent, and a structured report of what was done.
- Steps run IN ORDER and the batch STOPS at the first step that is not applied. Earlier steps stay applied. Each step keeps the atomicity contract of its own tool; the batch is NOT atomic and there is no `continueOnError`.
- It is NOT one container load, one write or one rebuild: every step is a full write, export and rebuild cycle, the same as the equivalent direct calls. Cost grows with the number of steps (at most 50).
- `rename_metadata_object` is not part of a batch (its own job, hash and BSL rewriting). A step with `action:"rename"` is refused as `unsupportedStep`: rename separately, then send the rest as a new batch.
- One project per batch. A change in a base and an extension is two batches.

## Request
```json
{
  "projectName": "TestConfiguration",
  "operations": [
    {"action": "create", "fqn": "Catalog.Goods", "properties": [{"name": "synonym", "value": "Goods", "language": "en"}]},
    {"action": "create", "fqn": "Catalog.Goods.Attribute.Weight"},
    {"action": "modify", "fqn": "Catalog.Goods.Attribute.Weight", "properties": [{"name": "type", "value": "Number(10,3)"}]},
    {"action": "delete", "fqn": "Catalog.OldGoods"}
  ],
  "confirm": true, "expectedHash": "<contentHash from the preview>", "waitForReadySeconds": 120
}
```
- `operations` (required, 1..50): `{action, ...}`. `action` is `create`, `modify` or `delete`; every other key is that tool's own argument exactly as in a direct call (`fqn`, `properties`, `content`, `commands`, `force`, `timeout`, `operations`/`atomic` of a form-member delete, `normalizeYo`, ...). One delete step with its own `operations` list counts as ONE step with its own atomic contract.
- A step must NOT carry `projectName`, `confirm`, `expectedHash`, `waitForReadySeconds` or `waitSeconds`: they belong to the whole batch and a step with one is refused (`forbiddenStepKey`).
- `confirm`, `expectedHash`: see "Consent and the hash".
- `waitForReadySeconds` (0..900, default 120) is PER STEP: the deadline for the project to be ready before that step's write. Every write starts a rebuild, so the next step normally waits for it; 0 would refuse the second step as "project is building". A step still not ready is not written and the batch stops (`reason:"notReady"`).
- `waitSeconds` (0..45, default 20): how long this call waits for the batch job. Expiry cancels nothing; it returns the `jobId`.
- `atomic` and `continueOnError` do not exist: they are refused as unknown arguments before anything runs.

## Checks before any write
All errors of all steps come back in ONE answer (`reason:"invalidBatch"`, `errors[]` with `operationIndex`, `reason`, `error`, plus the first as `failedStep`), nothing written, `retry.safe:true`. Reasons: `unknownField`, `invalidArgument` (the delegated tool's own validator text, or an `fqn` with an unknown object type or member kind), `forbiddenStepKey`, `unsupportedStep`, `toolDisabled`, `invalidNow`, `dependsOnPriorOperation`.

The virtual-state check follows the model step by step: a target created by an earlier step exists for the later ones (create A, then create A's member, then modify it), a target deleted by an earlier step does not (`dependsOnPriorOperation`, names the step), a create of something that already exists is `invalidNow`, a delete or modify of something absent is `invalidNow`. Names are compared in canonical English form, case-insensitively, with the letter yo folded to ye unless that step passes `normalizeYo:false`.

Limit, stated honestly: the check covers each step's TARGET and its owner chain only. A reference inside a VALUE (a `type`, a `content[].metadata`, a `rights[].object`, a `commands[].command`) is checked by the step's own pre-flight when it runs. If it names something that does not exist, the batch stops at that step: nothing of that step is written and the earlier steps are kept. Whether a form, a form member, a command interface, a predefined item or an XDTO member exists is left to the step. "Absent" is reported only when the top object is missing or every kind on the path is an ordinary member collection (attributes, tabular sections, dimensions, ...).

When a create or modify step places a predefined item, it checks `parent` and `isFolder` together against the owner's hierarchy and level limit. A refusal stops the batch before that step writes anything. Earlier changes remain in place.

Adopting a catalog or chart of characteristic types into an extension does not copy its hierarchy settings. Use plain top-level items in steps targeting the adopted copy.

## Consent and the hash
- A batch WITH a delete step is enforced preview-then-confirm by the server: call without `confirm` (or `confirm:false`) to get the preview (`action:"preview"`, `contentHash`, per-step status; each delete of an existing target carries the delete_metadata preview in `steps[].result`, a delete of something created earlier in the batch is `previewUnavailable`). Then send the SAME `operations` with `confirm:true` and `expectedHash:<contentHash>`. A missing or different hash is refused (`hashMismatch`), nothing ran. The hash covers the project and the steps (keys sorted, target FQNs canonical), and for a delete that reaches into a form (a form member, a common form's attribute) also the scope its own preview reported: if that form changed since the preview, the confirm is refused (`hashMismatch`, nothing ran) and the step itself gets the preview's scope guard (unless an earlier step of the batch changes the same form). It does not cover live references: each delete step keeps its own blocking logic, so `force:false` still blocks on references at execution. A delete whose preview fails makes the whole preview `success:false`, `reason:"previewFailed"`, with no `contentHash`; at confirm EVERY delete preview is read again first, before the first write (in a large configuration this can exceed the job budget and time out before anything is written: nothing is written then, split the batch).
- A batch WITHOUT a delete step runs on the first call; `confirm:false` asks for a dry check instead.
- One human consent per batch (the usual destructive-consent dialog: each delete step with its `force`, the items and blocking references its preview counted, and each modify step, marked when it retypes stored data), asked once before the first write. A refusal ends the job with `consentDenied`, nothing ran. The consent covers exactly the delegated tools of this batch for the length of each step; a step is never allowed to prompt-bypass anything else.

## Job and answers
The call runs as a background job (one per project, shared with the other project jobs). Finished within `waitSeconds`: the final answer. Otherwise `{success:true, status:"running", jobId, message}`: accepted, nothing reported done. Poll `get_job_status`; its `## Result` is the same final JSON. A second call while the project is held is refused (`busyWithAnotherJob`, `blockingJobId`): nothing ran, repeat after that job ends. Every final answer carries its `jobId`, so the inline answer and the polled one are the same. `cancel_job` before the first write cancels the batch (nothing ran). After the first write it stops the batch before its next step: the running step finishes and stays applied, later steps are not run, and the job ends `cancelled` with the batch's final answer as its result: `stoppedBetweenSteps` when steps were left, but a cancel during the LAST step can also end the job `cancelled` with `action:"executed"` (every step was applied). The same stop happens when the job budget (`edt.mcp.batch.timeoutMs`, default 30 minutes plus the readiness wait) runs out after the first write.

Terminal answer: `success` (true only when every step was applied), `action` (`executed` or `stopped`), `completedSteps`, `failedStep {index, action, fqn, reason, message}`, `outcomeUnknownSteps`, `appliedNotPersistedSteps`, `notExecutedSteps`, `steps[]` (`index`, `action`, `fqn`, `status`, `result`), `persistenceState`, `writtenProjects`, `retry`, `reason`. `status` per step: `applied`, `failed` (nothing of the step written), `outcomeUnknown`, `appliedNotPersisted` (model changed, disk did not), `notExecuted`, `previewed`, `checked`. `steps[].result` is the delegated tool's own final answer verbatim, markers and typed refusals included; a stopped batch is marked at the top by the strongest known state: `mutationCommitted:true` when any step was applied (on disk or not), `mutationOutcomeUnknown:true` when the first step's outcome is unknown and nothing was applied before it. `persistenceState` is the worst over the applied steps: `persisted` < `exportPending` < `unknown`. The size of the answer is the sum of its steps' answers (up to 50).

`reason` of a stopped batch: `stepFailed`, `stepOutcomeUnknown`, `notReady`, `persistenceIncomplete`, `stoppedBetweenSteps`, `consentDenied`, `hashMismatch`, `previewFailed`, `invalidBatch`.

## Retry rule (read before any retry)
1. Before ANY retry check the previous job with `get_job_status(jobId)`. A job unknown to it (EDT restarted, job evicted) has an unknown outcome: inspect the targets with `get_metadata_details` first.
2. Never resend the full batch and never resend a completed step. Send only `retry.remainingOperations` as a NEW batch: the exact steps not run, the failed step first when `retry.safe:true`.
3. `retry.safe:false` (an `outcomeUnknown` or `appliedNotPersisted` step): `remainingOperations` EXCLUDES that step. Inspect its target first, then decide.
4. Safety net when everything is resent anyway: an already applied `create` is refused as "already exists" and an already applied `delete` as absent, with nothing written, naming the possible earlier run. `modify` steps mostly have set semantics (re-setting a value answers `unchanged`), but are NOT guaranteed idempotent: rule 2 is the contract, not this net.
5. A direct write between two steps is not blocked; the next step then sees the changed model through its own pre-flight and fails honestly.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
