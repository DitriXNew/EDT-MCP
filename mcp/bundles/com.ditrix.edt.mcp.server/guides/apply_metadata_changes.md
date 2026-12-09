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
All errors of all steps come back in ONE answer (`reason:"invalidBatch"`, `errors[]` with `operationIndex`, `reason`, `error`, plus the first as `failedStep`), nothing written, `retry.safe:true`. Reasons: `unknownField`, `invalidArgument` (the delegated tool's own validator text), `forbiddenStepKey`, `unsupportedStep`, `toolDisabled`, `invalidNow`, `dependsOnPriorOperation`.

The virtual-state check follows the model step by step: a target created by an earlier step exists for the later ones (create A, then create A's member, then modify it), a target deleted by an earlier step does not (`dependsOnPriorOperation`, names the step), a create of something that already exists is `invalidNow`, a delete or modify of something absent is `invalidNow`. Names are compared in canonical English form, case-insensitively, with the letter yo folded to ye unless that step passes `normalizeYo:false`.

Limit, stated honestly: the check covers each step's TARGET and its owner chain only. A reference inside a VALUE (a `type`, a `content[].metadata`, a `rights[].object`, a `commands[].command`) is checked by the step's own pre-flight when it runs. If it names something that does not exist, the batch stops at that step: nothing of that step is written and the earlier steps are kept. The address of a form member is not judged by the check; the step decides.

## Consent and the hash
- A batch WITH a delete step is enforced preview-then-confirm by the server: call without `confirm` (or `confirm:false`) to get the preview (`action:"preview"`, `contentHash`, per-step status; each delete of an existing target carries the delete_metadata preview in `steps[].result`, a delete of something created earlier in the batch is `previewUnavailable`). Then send the SAME `operations` with `confirm:true` and `expectedHash:<contentHash>`. A missing or different hash is refused (`hashMismatch`), nothing ran. The hash covers the project and the steps (keys sorted, target FQNs canonical), not live references: each delete step keeps its own blocking logic, so `force:false` still blocks on references at execution.
- A batch WITHOUT a delete step runs on the first call; `confirm:false` asks for a dry check instead.
- One human consent per batch (the usual destructive-consent dialog, listing the delete and modify steps), asked once before the first write. A refusal ends the job with `consentDenied`, nothing ran. The consent covers exactly the delegated tools of this batch for the length of each step; a step is never allowed to prompt-bypass anything else.

## Job and answers
The call runs as a background job (one per project, shared with the other project jobs). Finished within `waitSeconds`: the final answer. Otherwise `{success:true, status:"running", jobId, message}`: accepted, nothing reported done. Poll `get_job_status`; its `## Result` is the same final JSON. A second call while the project is held is refused (`busyWithAnotherJob`, `blockingJobId`): nothing ran, repeat after that job ends. `cancel_job` before the first write cancels the batch (nothing ran); after the first write is handed to EDT it answers `alreadyCommitted`. Stopping between steps happens only when the job budget (`edt.mcp.batch.timeoutMs`, default 30 minutes plus the readiness wait) runs out after the first write: the running step finishes, later steps are not run (`stoppedBetweenSteps`).

Terminal answer: `success` (true only when every step was applied), `action` (`executed` or `stopped`), `completedSteps`, `failedStep {index, action, fqn, reason, message}`, `outcomeUnknownSteps`, `notExecutedSteps`, `steps[]` (`index`, `action`, `fqn`, `status`, `result`), `persistenceState`, `writtenProjects`, `retry`, `reason`. `status` per step: `applied`, `failed` (nothing of the step written), `outcomeUnknown`, `appliedNotPersisted` (model changed, disk did not), `notExecuted`, `previewed`, `checked`. `steps[].result` is the delegated tool's own final answer verbatim, markers and typed refusals included; the batch adds no markers of its own. `persistenceState` is the worst over the applied steps: `persisted` < `exportPending` < `unknown`. The size of the answer is the sum of its steps' answers (up to 50).

`reason` of a stopped batch: `stepFailed`, `stepOutcomeUnknown`, `notReady`, `persistenceIncomplete`, `stoppedBetweenSteps`, `consentDenied`, `hashMismatch`, `invalidBatch`.

## Retry rule (read before any retry)
1. Before ANY retry check the previous job with `get_job_status(jobId)`. A job unknown to it (EDT restarted, job evicted) has an unknown outcome: inspect the targets with `get_metadata_details` first.
2. Never resend the full batch and never resend a completed step. Send only `retry.remainingOperations` as a NEW batch: the exact steps not run, the failed step first when `retry.safe:true`.
3. `retry.safe:false` (an `outcomeUnknown` or `appliedNotPersisted` step): `remainingOperations` EXCLUDES that step. Inspect its target first, then decide.
4. Safety net when everything is resent anyway: an already applied `create` is refused as "already exists" and an already applied `delete` as absent, with nothing written, naming the possible earlier run. `modify` steps mostly have set semantics (re-setting a value answers `unchanged`), but are NOT guaranteed idempotent: rule 2 is the contract, not this net.
5. A direct write between two steps is not blocked; the next step then sees the changed model through its own pre-flight and fails honestly.
