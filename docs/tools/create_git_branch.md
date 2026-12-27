# create_git_branch

Start isolated work on a new Git branch for an EDT project. With checkout, returns a jobId when not finished within waitSeconds; poll get_job_status, do not repeat the call. Parameters and examples: get_tool_guide('create_git_branch').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project whose git repository to branch (required). |
| branch | yes | string | New branch's short name (required); must not already exist. |
| startPoint | — | string | Existing branch, ref, or commit to start the new branch from. Optional; defaults to the current HEAD. |
| checkout | — | boolean | Check out the new branch immediately after creating it (a background job, see waitSeconds). Default FALSE - the branch is created and the working tree STAYS on the current branch, so later edits land there unless you pass true. |
| applicationId | — | string | Optional: application id from get_applications to attach to the new branch's context (the base is FOR this branch). |
| setDefault | — | boolean | Only with applicationId: also make it the DEFAULT infobase for the new branch's context. Default false. |
| waitSeconds | — | integer | With checkout only: per-call wait, default 20, integer 0..45; expiry does not cancel the checkout |

## Guide
Create a local Git branch for `projectName`, optionally check it out and attach an EXISTING infobase to its new branch context.

## Parameters
- `branch` is the new branch's short name. A name that resolves to an existing local branch, remote-tracking branch, or tag is rejected. If a local branch and a tag share the name, the error names the branch.
- `startPoint` (optional) is an existing branch, tag, or commit and defaults to the current HEAD. If a branch and tag share a short name, the local branch wins. Use `refs/tags/<name>` to start from the tag. The error names any unresolvable value.
  If both a tag and a branch are named `release`, `startPoint: "release~1"` uses the tag's parent commit. Use `refs/heads/release~1` for the branch's parent.
- `checkout` (default false): after creating the branch, check it out immediately via the same checkout `switch_git_branch` uses (up to 120 s), in a background job (see Job mode). Like that switch, the checkout first waits for a running `set_branch_infobase` binding change (up to 60 s; past that the branch is created but not checked out, and `message` says why), and one that outlives its 120 s keeps a `set_branch_infobase` detach of the repository's projects refused until it ends. After a clean checkout it also refreshes every project of the repository's work tree and waits (up to 60 s) for EDT to load the branch into their models, as `switch_git_branch` does; `message` names any project still loading, and `checkedOut` turns false if another checkout moved the repository during that wait or while `applicationId` was being attached.
- `applicationId` (optional, from `get_applications`): attach this EXISTING infobase to the NEW branch's context - equivalent to calling `set_branch_infobase` right after this call, but in one round trip. The base is bound to the context of the created ref, `refs/heads/<branch>` - the key EDT itself reads for the checked-out branch, so EDT picks the binding up on checkout, and `update_database` / `get_applications` honour it - regardless of whether `checkout` was also requested. The attach runs under the lock `set_branch_infobase`'s binding changes and the checkouts take, after the checkout: it waits for a running one (up to 60 s); past that the base is not attached and `message` says why - attach it with `set_branch_infobase`.
- `setDefault` (only meaningful with `applicationId`, default false): also make the attached application the branch context's default infobase. EDT records a default only for an infobase that is also bound to the CHECKED-OUT branch, so it takes effect together with `checkout: true` (the binding is made after the checkout). Without a checkout - unless the checked-out branch already has this base bound - the base is still attached and `bound` is still reported, but `message` says the default was not recorded - set it with `set_branch_infobase` once the branch is checked out. `bound.defaultInfobase` shows EDT's actual default: with a single bound base EDT reports that base even when no default was recorded.

## Unsaved EDT changes
**Save module text before checkout.** An editor whose text equals the saved file does not block; after a checkout, its Save writes that older text back.

With `checkout: true`, windowed EDT checks open projects that share the checkout, including extensions and external objects. It skips the model check for a project if its EDT context never started and it has no registered model. Unsaved model changes, unsaved module text or an unreadable model stop the call before branch creation. Headless EDT skips this editor check.

- **Unsaved changes.** Ask the user to save or discard the edits in EDT.
- **Unreadable model.** Check `list_projects` and wait briefly for `ready`. If a project's model stays unreadable, ask the user to save any edits first, then run `clean_project` on it or close and reopen the project in EDT.
- **Module editors not verified.** Wait until EDT has started and its window responds. If this repeats, ask the user to save any edits and restart EDT.

Even at the current HEAD, `checkout: true` requires saved models and module text in windowed EDT, so use `checkout: false` to create the branch without checkout.

The checkout job checks the models, module editors and project scope again after acquiring the workspace rule. If a model or editor fails the check, the scope grows, or the wait times out or is cancelled, the error reports `created: true`, `checkedOut: false` and `mutationCommitted: true`. The work tree and infobase bindings stay unchanged. After resolving the cause, use `switch_git_branch` for the existing branch and `set_branch_infobase` if you requested a binding.

## What happens on success
Once `branch` itself is created, that is FINAL - nothing after it can turn the result into a total failure. The result is:
```json
{ "success": true, "branch": "feature/x", "created": true, "checkedOut": true,
  "startPoint": "HEAD", "bound": { "infobases": ["MyBase"], "defaultInfobase": "MyBase" } }
```
- `checkedOut` is `true` only when `checkout` was requested AND the new branch ended up checked out - also when JGit could not delete some files (`message` lists them). If checkout was requested but timed out, was interrupted, or left conflicts, `checkedOut` is `false` and `message` explains why - **the branch still exists**. After a timeout the checkout may still be finishing (see `checkout`); otherwise the branch is simply not the one checked out.
- `bound` is present only when `applicationId` was given AND the binding succeeded; a resolution or association failure (application not found, no infobase reference, association-manager error) instead appends to `message` and omits `bound` - again, the branch itself is unaffected. A default EDT refuses after a successful attach (see `setDefault`) appends to `message` too, but keeps `bound`: the attach stands.
- `startPoint` echoes what was actually used: the given value, or the literal `"HEAD"` when omitted.

## Job mode (`checkout: true`)
With `checkout: true` the branch is created in the call - every refusal above answers at once - and the checkout and the attach after it run as a background job. The call waits `waitSeconds` (default 20, 0..45): a job that ends by then answers with the result below plus `jobId` and `status`; otherwise the answer is `{ "success": true, "jobId": ..., "status": "running", "branch", "created": true, "startPoint", "nextStep" }`, where `nextStep` names the stage reached. Poll `get_job_status` with that `jobId` for the same final answer; do not call `create_git_branch` again - the branch exists. The job holds every open project of the work tree: the checkout is refused while another job works on one of them (an `update_database`, a launch job that updates first, a metadata write), and those are refused while it runs. `cancel_job` stops the job only while its checkout waits for the branch-binding lock; the answer is then `success: false` with `mutationCommitted: true`, `created: true` and `checkedOut: false` - the branch exists, it is not checked out and no application was attached (check it out with `switch_git_branch`). Once the checkout is scheduled the job runs to its end. Without `checkout`, `waitSeconds` is ignored and the call answers synchronously.

## Notes & gotchas
- **Not gated by the destructive-consent dialog.** Creating a local branch is reversible (delete it, or simply never use it) and never opens a 1C infobase connection.
- The already-exists pre-check runs BEFORE any mutation, so a call against a colliding name is a pure no-op (nothing is created, nothing is touched) - safe to retry with a different name.
- If you only need to create the branch (no checkout, no binding), leave `checkout` and `applicationId` out; the call is then a thin wrapper over `Git.branchCreate()`.
- To bind an infobase to a branch WITHOUT creating it (e.g. the branch already exists), use `set_branch_infobase` instead.
- Combine with `switch_git_branch` for the general "switch to an existing branch" case - this tool is specifically for branches that do not exist yet.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
