# switch_git_branch

Change the active version of an EDT project through Git branch checkout. Returns a jobId when not finished within waitSeconds; poll get_job_status, do not repeat the call. Parameters and examples: get_tool_guide('switch_git_branch').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project whose git repository to switch (required). |
| branch | yes | string | Branch to switch to (required): a short local name (e.g. 'feature/x') or a full ref ('refs/heads/feature/x'). A remote-tracking ref (e.g. 'origin/feature/x') is rejected - create a local branch first. |
| waitSeconds | — | integer | Per-call wait, default 20, integer 0..45; expiry does not cancel the switch |

## Guide
Switch a project's git repository to another branch via a headless EGit checkout - the non-UI sibling of EDT's own "Switch to" command. Use `list_git_branches` first to see what exists and confirm the exact name.

## Parameters
- `branch` accepts either a short local name (`feature/x`) or a full ref (`refs/heads/feature/x`). A **remote-tracking** ref (e.g. resolving to `refs/remotes/origin/feature/x`) is rejected: create a local branch tracking it first (EDT's Team menu, or a git client), then switch to that local branch. This tool never auto-creates a tracking branch.

## Pre-checks (before any mutation)
**Save module text first.** An editor whose text equals the saved file does not block; after a checkout, its Save writes that older text back.

The tool checks the following conditions in order.
1. **The branch must resolve.** A short name such as `release` selects `refs/heads/release` even if a tag has the same name. An explicit `refs/tags/release` is still rejected. An unknown name is rejected with the requested name and the current branch.
2. **Must not already be on it** - switching to the current branch is rejected rather than silently no-op-succeeding.
3. **The working tree must have no uncommitted changes** (`git status`: staged or unstaged modifications, additions, removals). **Untracked files alone do NOT block** a switch - only tracked-file changes do, matching plain `git checkout` semantics.
4. **EDT models and module editors must have no unsaved changes.** In windowed EDT, the tool checks open projects that share the checkout, including extensions and external objects. It skips the model check for a project if its EDT context never started and it has no registered model. The job checks again after acquiring the workspace rule. Unsaved model changes, unsaved module text or an unreadable model stop the switch. Headless EDT skips this editor check.

- **Unsaved changes.** Ask the user to save or discard the edits in EDT.
- **Unreadable model.** Check `list_projects` and wait briefly for `ready`. If a project's model stays unreadable, ask the user to save any edits first, then run `clean_project` on it or close and reopen the project in EDT.
- **Module editors not verified.** Wait until EDT has started and its window responds. If this repeats, ask the user to save any edits and restart EDT.

To create a branch at the current HEAD while edits are still unsaved, use `create_git_branch` with `checkout: false`.

The work tree stays unchanged if the wait for the workspace rule times out, EDT cancels the wait, or the checkout now covers additional projects.

## What happens on success
The checkout runs in a bounded background Job (up to 120 seconds) - never on the UI thread. It runs under the lock `set_branch_infobase`'s binding changes take, so it never lands between a detach's check and EDT's write: while one is running the switch waits for it (up to 60 s; past that it is refused with nothing changed - retry). A checkout that outlives its 120 s is reported as timed out but may still be finishing: until it ends, a `set_branch_infobase` detach of the projects in that repository is refused. On success the result is:
```json
{ "success": true, "previousBranch": "main", "branch": "feature/x",
  "bindings": { "infobases": ["MyBase"], "defaultInfobase": "MyBase" } }
```
`bindings` is a **best-effort** read-back of the CURRENT application/infobase association after the switch - proof that the 1C application context followed the checkout automatically (EDT derives it live from the checked-out branch). It is omitted when no binding manager/association is available; a missing `bindings` key does not mean the switch failed.

After the checkout, every open project of the repository's work tree is refreshed - not just `projectName`; projects of a nested repository (a submodule) are not - and the call waits (up to 60 s) until EDT has loaded the checked-out files into each of those projects' models. Until EDT has, a metadata write into such a project is refused as `Project is building` (nothing changed - retry), because the reload would overwrite it; other projects are not affected. When the wait runs out first, the switch still succeeds and `message` names the projects still loading; retry their writes once `list_projects` shows them ready. A refresh that fails or outlives its own 120 s is a note in `message` too, never a failed switch. If another checkout moves the repository during the wait, the call answers with an error naming the branch it is on now.

## Job mode (`waitSeconds`)
The pre-checks above answer in the call. The lock wait, the checkout, the refresh and the model-reload wait (up to about 6 minutes together) run as a background job. The call waits `waitSeconds` (default 20, 0..45): a job that ends by then answers with its result plus `jobId` and `status`; otherwise the answer is `{ "success": true, "jobId": ..., "status": "running", "previousBranch", "branch", "nextStep" }`, where `nextStep` names the stage reached. Poll `get_job_status` with that `jobId` for the same final answer; do not call `switch_git_branch` again meanwhile. The job holds every open project of the work tree: the checkout is refused while another job works on one of them (an `update_database`, a launch job that updates first, a metadata write), and those are refused while it runs. `cancel_job` stops the job only while it waits for the branch-binding lock - the repository then stays on its branch. Once the checkout is scheduled, `cancel_job` answers `alreadyCommitted`, and the job runs to its end; a checkout that outlives its 120 s is still refreshed when it finishes. An error after the checkout ran carries `mutationCommitted: true`; one whose checkout may or may not have landed (timed out, failed midway) carries `mutationOutcomeUnknown: true`. When in doubt, `list_git_branches` shows the branch checked out now and `list_projects` shows when EDT has loaded it.

## Checkout failure modes
- **CONFLICTS** - your uncommitted local changes would be overwritten by the target branch; the working tree is left on the **ORIGINAL** branch (JGit's checkout semantics), and the error lists the conflicting paths (bounded to ~20).
- **NONDELETED** - the checkout logically succeeded but some files could not be removed (typically locked or otherwise in-use); the error lists them (bounded to ~20).
- Any other non-OK status surfaces a generic error naming the status and reminding you the tree may still be on the original branch.

## Notes & gotchas
- **Not gated by the destructive-consent dialog.** A branch switch is reversible (switch back with another call), and the clean-working-tree pre-check above is the actual safety net - not a human prompt.
- **Never opens or authenticates against a 1C infobase.** Only the association manager's already-resolved bindings are read; no infobase connection is made by this tool.
- The project must be inside a git working tree (EGit-shared, or simply a project whose location sits inside a `.git` clone) - see `list_git_branches` for the resolution rules and its own actionable error when neither applies.
- A remote-only repository (no locally-tracked branches at all) has nothing this tool can switch to until a local branch exists.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
