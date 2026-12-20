# terminate_launch

Stop 1C sessions started by EDT. NOT two-phase for a single launch: selecting one (launchConfigurationName, or projectName + applicationId) stops it IMMEDIATELY, with no preview call. Only mass termination is gated - all=true is rejected without confirm=true. Either way, list_configurations first to see what is running. Parameters and examples: get_tool_guide('terminate_launch').

Skill: `edt-run-and-debug`: load it by name, or resources/read `skill://edt-run-and-debug/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| launchConfigurationName | — | string | Exact launch configuration name from list_configurations (single-launch mode). |
| projectName | — | string | EDT project name; pair with applicationId for one launch, or with all=true. |
| applicationId | — | string | Application ID from get_applications; requires projectName. |
| all | — | boolean | Terminate every live EDT launch (optionally narrowed by projectName); requires confirm=true. Default false. |
| confirm | — | boolean | Required (true) when all=true; guards against accidental mass termination. |
| force | — | boolean | On polite-termination timeout, escalate to an OS-level process kill; may lose unsaved 1C state. Also required to abort a launch EDT is still starting (refused otherwise). Default false. Ignored for Attach. |
| timeout | — | integer | Polite-wait window per launch in seconds, clamped to [1, 120]; all=true also stops at one total bound, reporting the launches left as not_reached. Default from EDT preferences (factory default 10). |
| timeoutSeconds | — | integer | Deprecated alias of 'timeout' (kept for backward compatibility). |
| includeAttach | — | boolean | Whether to act on Attach configs (disconnected, server keeps running). Default true; set false to skip them. |

## Guide
Terminates 1C launches started from THIS EDT instance. The affectable set is exactly `ILaunchManager.getLaunches()` — any 1C client started externally (Designer, ad-hoc 1cv8c.exe, another EDT instance) is invisible to this tool and therefore never touched.

## When to use

Run `list_configurations` first to see what is currently running (look for entries with `running: true`), then pick a selection mode below. Use this to stop a runtime-client launch, or to disconnect an Attach session.

## Selection modes (mutually exclusive — choose exactly ONE)

1. **`launchConfigurationName`** — one live launch by exact config name (from `list_configurations`).
2. **`projectName` + `applicationId`** — one live launch by project + appId (appId from `get_applications`). The search is scoped to the project first, then matches the applicationId, so a same-named appId in another project won't cause a false not_found.
3. **`all=true`** (requires **`confirm=true`**) — every live EDT launch, optionally narrowed by `projectName`.

Combination rules enforced at runtime: `applicationId` requires `projectName`; `applicationId` cannot be combined with `all=true`; `projectName` alone (no applicationId, no all) is ambiguous and rejected; `all=true` without `confirm=true` is rejected.

Every mode additionally matches **already-terminated launches that still linger in the launch registry** (a missed TERMINATE event). Those are reported as `already_terminated` and evicted — see Registry cleanup below.

## Parameter details

- **launchConfigurationName** (string) — exact config name; mode 1.
- **projectName** (string) — EDT project; pairs with applicationId (mode 2) or narrows all (mode 3).
- **applicationId** (string) — from `get_applications`; requires projectName.
- **all** (boolean, default false) — terminate every live EDT launch; needs confirm.
- **confirm** (boolean, default false) — must be true when all=true.
- **force** (boolean, default false) — see Force escalation below; ignored for Attach.
- **timeout** (integer, seconds; alias `timeoutSeconds`) — polite-wait window per launch, clamped to [1, 120]. Default comes from EDT preferences (MCP Server -> Tools -> terminate_launch), factory default 10. With `all=true` the launches are handled one after another under ONE total bound for the call - what one launch with the same `timeout` (plus the force grace) may take, but at least about 43 s, so a default call answers within a client's answer budget: a launch's wait is cut to what is left, and a live launch whose turn comes after the bound is reported `not_reached` (still running; nothing was sent to it). Repeating the same call is then safe: it acts only on launches still live and cleans up ones already terminated.
- **includeAttach** (boolean, default true) — see Attach behaviour below.

## Attach behaviour

Attach launches (RemoteRuntime / LocalRuntime) are **disconnected**, not killed: the 1C server (ragent/rphost) keeps running, only the debugger detaches. Per the Eclipse Debug Platform contract, disconnect does not flip `ILaunch.isTerminated()`. A detach is reported as `detached`. Set `includeAttach=false` to skip Attach launches entirely.

## Force escalation

By default the tool waits up to `timeout` for a polite `ILaunch.terminate()`. With `force=true`, an unfinished termination escalates to an OS-level `IProcess.terminate()` on the launch's processes (plus a short grace window). This can lose unsaved 1C state. `force` is ignored for Attach launches.

## A launch that is still starting

A launch started by `launch` has no 1C client while EDT prepares it — often loading the configuration into the infobase, which takes minutes on a large configuration (`debug_status` state `starting`/`synchronizing`). Terminating it then interrupts that load and leaves an EDT "Error synchronizing application" dialog, so it is refused with `still_starting` and left running. `force=true` aborts the start anyway (`terminated`, with a note); dismiss the resulting dialog with `edt_dialog`. A launch whose start already ended without a client is simply removed (`terminated`).

## Registry cleanup

Once a launch has actually ended (`terminated`, `force_terminated`, or an Attach `detached`), this tool also removes it from EDT's launch registry (`ILaunchManager.removeLaunch`) and clears any cached debug-session state for its applicationId. This prevents a terminated-but-not-removed launch from lingering and blocking a later run (e.g. `run_yaxunit_tests` seeing it as a stale session).

Selection deliberately includes launches that are **already terminated** but still present in the registry — the "stuck" entry that previously needed an EDT restart to clear. They are matched by the same criteria (name / project+applicationId / all, restricted to EDT/1C configs), reported as `already_terminated`, and evicted without restarting EDT. So calling this tool on a stale entry is the supported way to clean it up; it is never answered with `not_found` just because the process already exited.

The response reports `Removed from registry: Yes/No` (single) or a `Removed from registry: N` count (batch); batch responses additionally report `Stale already-terminated launches cleaned: N` whenever any `already_terminated` entries were involved. `timeout`/`error` launches are left in place because they may still be live.

## Result codes

`terminated`, `force_terminated`, `detached`, `timeout`, `still_starting`, `already_terminated`, `error`, `not_reached` (all=true only). A `timeout` on a runtime launch suggests re-running with `force=true`.

## Examples

- Single by name: `launchConfigurationName="MyApp / ThinClient"`.
- Single by project + appId: `projectName="MyProject"`, `applicationId="<id from get_applications>"`.
- All for one project, runtime only: `all=true`, `confirm=true`, `projectName="MyProject"`, `includeAttach=false`.
- Force-kill a stuck launch: `launchConfigurationName="MyApp"`, `force=true`, `timeout=5`.

## Gotchas

- Nothing matched returns a `not_found` result, not an error — verify the name/appId against `list_configurations`/`get_applications`.
- `force` only affects runtime launches; it never kills the 1C server behind an Attach session.
- `includeAttach=false` skips Attach launches in every respect — including stale already-terminated Attach entries, which then stay in the registry.
- This tool can only ever affect launches owned by this EDT instance.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
