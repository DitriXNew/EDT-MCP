# get_check_description — how to test

**Purpose.** Returns the human-readable documentation Markdown for one EDT check: what it flags, why it matters, how to fix it. For bundled articles, EDT supplies the check type and severity. The descriptions ship with the plugin as bundle resources `checks/<id>.md` (`CheckDescriptionLoader`), so the tool answers on a fresh install with nothing configured. The checks-folder preference (Preferences → MCP Server) is an optional **override**: when set, that folder is consulted first, **per file** — a `<id>.md` there replaces the shipped description for that one check and leaves every other shipped description visible. Source: `GetCheckDescriptionTool.getCheckDescription(checkId, projectName)` → `CheckDescriptionLoader.load(...)`.

**Parameters** (see `docs/tools/get_check_description.md`):
- `checkId` (string, **required**) — the symbolic dash-cased id (e.g. `begin-transaction`) or the short UID code shown by `get_project_errors` (e.g. `SU23`).
- `projectName` (string, optional) — selects the project's current severity, including for symbolic ids. Required to resolve a short UID. A supplied project must exist and be open.

**Preconditions.**
- Live EDT, MCP up. A symbolic id needs no project at all; the UID path needs `projectName` naming an open project.
- To pick a real id, run `get_project_errors(projectName="TestConfiguration", responseFormat="detailed")` and read the `Check code` and `Has docs` columns — `Has docs=true` marks the checks this tool can describe.
- Read-only. No model mutation, no disk write, no revert needed.

**Call (real).** A shipped id answers without any configuration:
```
get_check_description(checkId="begin-transaction")
```
A short UID, resolved against a project:
```
get_check_description(checkId="SU23", projectName="TestConfiguration")
```

**Result.** For a bundled check such as `common-module-type`, compare with `project_checks(action="list", projectName="TestConfiguration", checkIds=["common-module-type"])`. The `Type` row uses `type`. Expect `defaultSeverity` without a project and `severity` with the project, whether using the symbolic id or `shortUid`. If EDT cannot uniquely resolve the check or read settings, expect both rows to say `Unavailable` and a note pointing to `project_checks`. Operator overrides keep their own text.

A shipped description opens with the id as its heading and a general-information table.
```
# begin-transaction

## 📋 General Information

| Parameter | Value |
|-----------|-------|
| **Check ID** | `begin-transaction` |
| **Title** | Begin transaction is incorrect |
...
```
Whether the UID call above succeeds depends on which UIDs the running EDT build issues; it either returns a description body or the not-found error below — never a crash.

**Errors.** Every failure goes through `ToolResult.error(...)`: a structured `{"success":false,"error":"<msg>"}` with `isError:true`.
- Missing or empty `checkId` → an error naming `checkId` as required.
- No description for the id → `No check description for: <checkId>. Use the symbolic dash-cased id (e.g. 'begin-transaction'); a short UID code from get_project_errors (e.g. 'SU23') resolves only when projectName is supplied too. Not every EDT check has a description written for it.`
- An unexpected exception → its message, also logged to the EDT log.

**Gotchas.**
- **Not every check is documented.** The plugin ships descriptions for a fixed set of checks; a check code from `get_project_errors` with `Has docs=false` returns the not-found error. That is the expected answer, not a broken lookup.
- **checkId is sanitized, not stripped.** An id containing anything outside `[a-zA-Z0-9_-]` is rejected before any lookup and answers with the not-found error. Dotted codes such as `org.eclipse.xtext.diagnostics.Diagnostic.Syntax` never resolve, and a path-traversal-shaped id (`../../etc/passwd`) never reads a file.
- **Case fallback.** The lookup tries `<checkId>.md`, then the lower-cased name (locale-independent), in both the override folder and the shipped resources. There is no fuzzy match.
- **UID without `projectName` misses.** `SU23` alone is looked up as a file name and fails; pass `projectName` too, or pass the symbolic id.
- **Override semantics.** An override file that cannot be read (for example, not valid UTF-8) falls back to the shipped description rather than hiding it. `get_project_errors`'s `Has docs` reflects the override folder at the moment it is asked; an edit to that folder can change the answer between the two calls.
- **Bilingual.** The check id is a language-neutral programmatic token; pass exactly what `get_project_errors` shows in `Check code`. The body is in whatever language its file is written in, independent of the EDT UI locale.
