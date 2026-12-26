# compare_configurations

Compare a project's working tree against two git revisions (three-way) and report which top objects differ. Read-only: never merges, never writes the project. Returns a jobId immediately: poll get_job_status, stop with cancel_job. EDT runs ONE comparison at a time; a second call while one is live is refused and names it. A FINISHED comparison keeps the slot: free it by calling this tool with releaseComparisonId alone. Omitting scope compares the WHOLE configuration. Expand one object with get_comparison_node. Full parameters and examples: call get_tool_guide('compare_configurations').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | — | string | Open EDT project whose working tree is the main side. Required unless releaseComparisonId is given. |
| otherRevision | — | string | Git revision compared against, e.g. a branch, tag or commit id. Required unless releaseComparisonId is given. |
| ancestorRevision | — | string | Git revision used as the common ancestor of the other two sides. Required unless releaseComparisonId is given. |
| scope | — | array | Qualified names to compare, e.g. Catalog.Products. Omit for everything. |
| mergeRulesFile | — | string | Merge-rules file to apply to the comparison before it starts. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| waitSeconds | — | integer | Seconds this start call may wait before returning its job snapshot; defaults to 5, accepts 0 to 25. |
| limit | — | integer | Largest number of top objects listed in the report; counts stay whole. |
| changedOnly | — | boolean | List only top objects that differ. Defaults to true. |
| releaseComparisonId | — | string | Close a finished comparison and free EDT's single slot instead of starting one. Pass the comparisonId from its report; projectName, otherRevision and ancestorRevision are neither required nor read in this form. |

## Guide
## What it does

Starts a **three-way** comparison of one project against two git revisions:

| Side | What it is |
| --- | --- |
| main | the project's WORKING TREE as EDT currently has it |
| other | the commit `otherRevision` points at |
| ancestor | the commit `ancestorRevision` points at |

The call returns a `jobId` and the comparison keeps running in EDT. Poll it with
`get_job_status`; the finished job's result is the report below. A failed job is answered
as an error, by this call when it fails within `waitSeconds`. Nothing is written or merged.

## Parameter details

- `projectName` — an open EDT project. The MAIN side is its working tree, not a
  revision, so uncommitted edits are part of the comparison.
- `otherRevision` / `ancestorRevision` — anything git resolves in that project's
  repository: a branch, a tag, `HEAD~1`, a full or abbreviated commit id. A value git
  cannot resolve fails the job naming the value; use `list_git_branches` to see what
  exists.
- `scope` — qualified names to compare, e.g. `["Catalog.Products","Document.Order"]`. A type alone
  (`"Catalog"`) selects all its objects.
  **Omitting `scope` compares the WHOLE configuration**, which is what a vendor-release
  comparison normally wants; it is not an error and not an empty comparison. Russian
  type tokens are accepted (`Справочник.Товары`): every structural segment is
  translated to the English token the engine matches on, while object names are kept
  exactly as written.
- `mergeRulesFile` — a merge-rules file applied to the comparison BEFORE it starts, so
  a set of decisions prepared in advance is already in place when a human opens the
  comparison in EDT. The file is read, never written, and the path is checked before
  anything is launched. Use `merge_rules` to read or write one.
  A `.zip` of merge settings is a BAG of them, keyed by an entry NAME, and EDT restores
  only the entry called `<main>_<other>_<ancestor>` — the three project names of the
  comparison being launched, joined by `_` in that order. A zip whose entries spell
  something else addresses nothing here and the platform would apply none of it while
  saying nothing; such a zip fails the job before the comparison is started, naming the
  entry that was looked for and what the archive holds instead. Two mirrors of that are
  worth knowing. A zip saved over the SAME three projects is restored whatever revisions
  it was saved from, so an old file re-applies old decisions rather than being ignored.
  And the name is a plain concatenation over `_`, which is itself legal in a project
  name, so different triples can spell the same entry (main `A_B` with other `C` spells
  what main `A` with other `B_C` spells) — the file is addressed, not owned, and nothing
  here promises that only one comparison can restore it. A `.xml` written by
  `merge_rules` carries no address, so any comparison reads it — but only on
  **EDT 2026.1**. EDT 2026.2 reads merge settings from a `.zip` alone and fails the
  launch with `Can read merge settings from a zip file`, so on 2026.2 write the rules
  with `merge_rules`, giving it a `.zip` filePath and this comparison's id: the
  container comes from that path, and the id both addresses the entry and gets every
  rule checked. Either way the extension of THIS parameter must be lower case — EDT
  opens the file itself and compares the extension exactly.
- `waitSeconds` — how long THIS call may wait before returning its job snapshot;
  0 to 25, default 5. It never extends the job's own budget. A real configuration takes
  minutes, so the normal answer is `Pending` plus the `jobId`.
- `limit` — how many top objects the report LISTS, `1` to `1000` (default `100`); a value
  outside that range is clamped into it rather than refused. The counters above the table
  always describe the whole comparison, so a truncated list never shrinks a total.
- `changedOnly` — defaults to `true`: only top objects that differ are listed. Objects
  that have not been compared yet are kept even under this filter, because "not
  answered yet" is not "equal".
- `releaseComparisonId` — closes a comparison you are finished with and frees EDT's
  single slot. It is the WHOLE call: no project, no revisions, nothing is started. Pass
  the `comparisonId` from the report header (the refusal you get from a second launch
  names it too). Answering with an id nothing holds is an error, not a silent success.

## Reading the report

The report has three parts.

**Scope.** One row per side, with two separate columns: what you REQUESTED and what the
engine ADDED on its own (a comparison pulls in objects the ones you named depend on).
The reasons the engine gives for each addition are listed underneath. These are two
different facts and the report never merges them: an object in the second column is one
the engine chose, not one you asked for.

**A scope narrows what is COMPARED, not just what is listed.** With a scope, EDT compares
an object's own features — module text, form and template content, every plain property —
only for the objects in the scope, and excludes those features everywhere else. The
exclusion is applied per FEATURE and spares an object's containment-many collections of
metadata objects, so an object outside the scope is still matched, still reported as added
or deleted, and can still have nodes built under it. What `identical` does NOT establish
for such a node is that the excluded features were compared. A scoped report says this
under the scope table; a whole-configuration run has no such limit and compares content
everywhere.

**Counters.** Total top nodes, how many differ, how many are conflicts, and how many are
still being compared. Once the comparison has finished, `Requested but not found on any side`
names the scope entries that matched no top node: a misspelled name selects nothing, and
names match case-sensitively, so a wrongly cased entry is named with its right spelling.
When `limit` cut the request, the report says how many names went unchecked.

**`state` says what the TREE said when it was read, not what the poll said earlier.** The
job waits for EDT to report the comparison finished, and EDT can start rebuilding after
that; the report's `state` is therefore taken beside the nodes, inside the same read. A
value other than `finished` - `still building when the tree was read (<status>)`, or a
tree that had no root or answered no status - means the rows below it are a partial
picture, and the job that produced them has already ended, so polling it again will not
fill them in. Start a new comparison, or expand the objects you care about with
`get_comparison_node`, which reads the live tree.

**The table.** One row per top object:

| Column | Meaning |
| --- | --- |
| nodeId | pass it with the `comparisonId` from the header table to `get_comparison_node` |
| Main / Other / Ancestor | the object's qualified name on that side, `—` when absent |
| Change | see below |
| Node status | the platform's own status for the node's subtree |

`Change` values:

| Value | Meaning |
| --- | --- |
| `CONFLICT (changed on both sides)` | the platform itself flagged a double change |
| `added on other` / `added on main` | present on one side, absent from the ancestor |
| `deleted on main` / `deleted on other` | present in the ancestor, dropped by that side |
| `deleted on both sides` | present only in the ancestor |
| `changed on main` / `changed on other` | one side moved away from the ancestor |
| `changed on both sides` | both did, without the platform calling it a conflict |
| `differs between main and other` | the two sides differ, with no ancestor verdict |
| `identical` | compared, and equal — with a scope, see **Scope**: outside it the object's own features were excluded from the comparison |
| `not reported by the engine` | the engine attached no verdict to this node at all |
| `not compared yet` | EDT has not compared this node: the tree is still being built, or the node lies under an object outside the scope |

`not compared yet` and `not reported by the engine` are **not** statements about equality,
and neither is dropped by `changedOnly`. Poll the job again, or expand the node with
`get_comparison_node`, which waits for that node specifically and reports the state in this
same vocabulary - the two documents decode it in one place, so they cannot word one node
differently. In a finished comparison with a `scope`, polling changes nothing: EDT does not
compare what lies under an object outside the scope. Add the object to `scope` instead.

## One comparison at a time, and it stays open when it finishes

EDT runs exactly ONE comparison per workbench. A second `compare_configurations` while
one is live is refused with an error naming the live comparison — it is never queued, so
a refusal means nothing was started.

**A job can also end with `**Not started:**`, and that is not a failure.** EDT schedules a
comparison rather than running it inline, so a workbench busy with a build or an index can
take longer than a minute to get to it. The job stops waiting at that point and answers with
the `comparisonId` — and with a sentence saying what became of the slot. **Read that sentence
rather than assuming:** usually EDT still has not begun the batch, and ending one in that state
costs that workbench its comparison support until restart, so nothing is ended and the
comparison may still start and take the single slot under that id. But the wait can also run
out in the very instant EDT starts it, and the stop asked for at that point then really does
end it — the answer says which happened. Poll for it by starting the next comparison (the
refusal names the occupant), or give the slot back with `releaseComparisonId` once it is under
way.

A FINISHED comparison is still live: its session is what `get_comparison_node` reads, so
it deliberately outlives the job that produced the report. That also means it still holds
the single slot. **When you are done reading it, release it:**

```json
{"releaseComparisonId":"cmp-mn4k7q2x-1"}
```

`cancel_job` **cannot** do this, and it is worth being exact about why: once the
comparison finishes, the background job has published its result and is terminal, and a
terminal job is answered with `alreadyTerminal` without this tool's cancellation handler
ever running. `cancel_job` is the right call while the comparison is still RUNNING, and
only then.

A comparison nobody comes back to is released by the registry's idle TTL (30 minutes
without a lookup), and that reclaim happens as part of answering the next launch — so a
forgotten comparison delays the next one, it does not block it until EDT restarts.

One rule governs every way a comparison can end, and it is deliberate: **the record is
dropped exactly when the slot is CONFIRMED free.** When the hand-back does not go through —
EDT's comparison service is momentarily gone, or the stop throws — the record is KEPT
rather than dropped, and the answer says so instead of claiming the slot is free. Dropping
it would free a slot that is not actually free, and the next launch would be accepted only
for the platform to refuse it.

This holds on every path, not just the idle sweep: a `cancel_job`, an explicit
`releaseComparisonId`, a comparison that failed, and the sweep itself all go through the
same hand-back. So an explicit release whose stop did not reach the platform answers **Not
released** and leaves the comparison still registered and still addressable, rather than
reporting a free slot nobody verified.

A kept record stays retryable, but nothing retries on its own: the next call that touches
the registry carries the attempt. A slot that is genuinely stuck is still cleared by
restarting EDT.

## Cancelling

`cancel_job` on the returned `jobId` stops a comparison that is still RUNNING and releases
the temporary workspace EDT built for it. Nothing in the project changes; a cancelled
comparison has to be started again from the beginning, and its `nodeId`s stop resolving.
A cancellation that arrives while the launch is still being handed to EDT is honoured
too: it waits for the comparison to exist and then stops it, rather than reporting a stop
that did not happen.

**A cancellation that arrives while EDT is still starting the comparison is recorded and
delivered later.** Stopped before its background job runs, a comparison leaves EDT's slot
taken; stopped while its temporary projects start, it leaves one of them behind and every
XML export fails. Only an EDT restart clears either. So `cancel_job` waits a few seconds,
then answers `terminationRequested`, and the job delivers the stop as soon as EDT can take
it — on a large configuration that can take minutes. Poll `get_job_status` until the job is
`cancelled` before starting another comparison; its last progress line says what became of
the slot. `releaseComparisonId` in the same moments stops nothing and says so: repeat it.

## Examples

Compare the working tree against a branch, using their merge base as the ancestor:

```json
{"projectName":"TestConfiguration","otherRevision":"origin/main","ancestorRevision":"v1.0"}
```

Narrow it to two objects and include the unchanged ones:

```json
{"projectName":"TestConfiguration","otherRevision":"origin/main","ancestorRevision":"v1.0",
 "scope":["Catalog.Products","Document.Order"],"changedOnly":false}
```

Return immediately with just the `jobId`:

```json
{"projectName":"TestConfiguration","otherRevision":"HEAD","ancestorRevision":"HEAD~1","waitSeconds":0}
```

Give the slot back when you have finished reading a comparison:

```json
{"releaseComparisonId":"cmp-mn4k7q2x-1"}
```

## What it never does

This tool cannot merge. The plugin holds no merge starter at all — the merge packages
are not even imported — so the comparison is a read of two revisions and the working
tree, and the only thing it changes is EDT's own comparison state.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
