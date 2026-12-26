# get_method_call_hierarchy — how to test

**Purpose.** For a BSL procedure/function (identified by its module's `fqn` + `moduleType` and `methodName`), list either its callers (who invokes it, default) or its callees (what it invokes). Use `outgoing` to group targets across one method or a whole module. Read-only semantic AST analysis — no model mutation.

**Preconditions.**
- TestConfiguration open in the workspace, EDT up, MCP on `:8765` (verify with `get_edt_version`).
- No open editor or cursor position needed — the tool loads the BSL EMF model itself; it is NOT a UI-cursor tool.
- Pick a method that actually exists. The configuration's `ManagedApplicationModule` has `OnStart` (calls `Message(...)`) and `BeforeStart` — handy fixtures. The `CommonModule.OK` and `CommonModule.Error` modules are near-empty.
- Does NOT mutate. No revert needed.

**Call (real).** Callees of `OnStart`:
```
get_method_call_hierarchy(
  projectName="TestConfiguration",
  fqn="Configuration", moduleType="ManagedApplicationModule",
  methodName="OnStart",
  direction="callees")
```

**Result.** Markdown resource (`ResponseType.MARKDOWN`, served at `embedded://call-hierarchy-<method>-<direction>.md`). Real output:
```
## Call Hierarchy: Configuration ManagedApplicationModule :: OnStart

**Direction:** Callees (what this method calls)
**Total calls found:** 1

| # | Called Method | Line | Call Code | Context |
|---|--------------|------|-----------|---------|
| 1 | Message | 10 | `Message(Greeting + " \| sum=" + Sum + " \| total=" + Total)` | - |
```
- Callers table columns: `# | fqn | moduleType | Method | Line | Call Code | Context` (the calling site's module by its pair, and its containing method); with `depth` > 1: `# | Level | fqn | moduleType | Method | Line | Via # | Flags`.
- Callees table columns: `# | Called Method | Line | Call Code | Context`; Context is `loop`, `try`, `except` (comma-joined) or `-`.
- Check the header before using a total. A callers search stopped at `limit` can report `at least N`. For an exact one-hop count request `exactTotal=true` and check for gaps.

Empty result (real — `OnStart` has no callers):
```
## Call Hierarchy: Configuration ManagedApplicationModule :: OnStart

**Direction:** Callers (who calls this method)
**Total references found:** 0

No static callers found. A call by name from a string (...) is not traced: search the code (search_in_code) for "Module.OnStart" before concluding the method is unused. An extension interceptor (...) ... list the base method's callers instead.
```
(Callees variant prints `No calls found in this method.`)

For `get_method_call_hierarchy(projectName="TestConfiguration", fqn="CommonModule.Calc", direction="outgoing")` expect the whole-module result below.

```
## Outgoing Calls: CommonModule.Calc Module

**Direction:** Outgoing calls (aggregated targets)
**Complete:** yes
**Total distinct targets:** 1

| Qualifier | Method | Count | First line | ExtAPI |
|-----------|--------|-------|------------|--------|
| (local) | Add | 1 | 6 | - |
```

A failed walk reports `**Complete:** no` with the exception type and `**Distinct targets seen:**`. Check the EDT log for the stack trace. Even an empty partial result must omit `No outgoing calls found.`

**Gotchas.**
- A missing method, including a named `outgoing` scope, returns `isError: true`. The error names the method and module and lists available methods. For `CommonModule.Calc` check for `Add` and `Test` before correcting the call.
- **methodName is case-insensitive** (`equalsIgnoreCase`); `onstart` resolves the same as `OnStart`.
- **direction** defaults to `callers`. Only `outgoing` allows omitting `methodName`. Invalid values return `direction must be 'callers', 'callees' or 'outgoing'`.
- **limit** clamps to `[1, 500]`, default 100. For `outgoing` it limits the number of distinct targets displayed. Check `Complete` before relying on counts.
- **Module addressing:** `fqn` + `moduleType` (`fqn="Configuration", moduleType="ManagedApplicationModule"`, `fqn="CommonModule.MyModule"`); a retired `modulePath` is refused as an unknown argument. Answers name modules by the same pair.
- **Callers ≠ text search.** BSL calls aren't indexed cross-references, so the tool text-prefilters modules mentioning the name, then parses each and matches by the resolved AST feature URI (with a `Module.Method` qualifier / same-module fallback when the resolver left feature entries empty). A method called only indirectly (string-built name, reflection-style dispatch) won't appear.
- **Callees is a flat AST walk of the method body**, so it lists every invocation by name including platform globals (`Message`, `StrLen`, …) and duplicates — it is not deduplicated and does not resolve targets to modules.
- **Bilingual:** the TYPE and kind tokens of `fqn`/`moduleType` accept Russian; Names and `methodName` are programmatic — never translated. Don't translate the method name to find its Russian "equivalent"; there isn't one.
- **Table cells are escaped** via the shared `MarkdownUtils.escapeForTable` (the real `Message(...)` snippet above shows `|` rendered as `\|`); long call snippets are comment-stripped and smart-truncated to `Name(...)`.
- **Flaky output channel:** runs on the SWT UI thread (`display.syncExec`). If the echoed payload looks dropped/garbled (bare `Error`/`Done`), don't hammer it — re-verify against `D:\WS\EDT\.metadata\.log` (full request/response) and avoid firing UI-thread tools concurrently.
