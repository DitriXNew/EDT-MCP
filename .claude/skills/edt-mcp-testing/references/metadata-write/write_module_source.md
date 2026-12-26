# write_module_source — how to test

**Purpose.** Write BSL source code into a 1C metadata object module's `.bsl` file. **MUTATES the `.bsl` on disk** (via `IFile.setContents(..., FORCE|KEEP_HISTORY)`, or `IFile.create(...)` for a new file). Block modes (param `mode`, source constants `MODE_*`): `searchReplace` (**default** — find `oldSource`, at most 500 characters, replace the single match with `source`), the line modes `replaceLines`/`insertLines`/`deleteLines`, the method modes, `append`, and `edits` (several block edits of one module in one write). `create` writes only a missing or blank module; the deprecated whole-module `replace` is off unless `EDT_MCP_WHOLE_MODULE_OVERWRITE=on` or the deprecated preference turns it on. Target the module by `fqn` (the owner object: `CommonModule.Error`, `Catalog.X.Form.ItemForm`, `Catalog.X.Command.C`, `Configuration`) + `moduleType` (omit when the owner has one module). By default it runs a balanced-block BSL syntax check and **blocks the write on errors**; pass `skipSyntaxCheck=true` to force.

**Preconditions.**
- Live EDT workbench, workspace `D:\WS\EDT`, MCP on `:8765`. After a plugin change redeploy with `pwsh D:\Soft\edt-redeploy.ps1` (it may exit 1 yet print `MCP server UP on 8765` — that is success; confirm with `get_edt_version`, not the exit code).
- Project open in the workspace (e.g. `TestConfiguration`). `ProjectContext.of(projectName).exists()` must be true, else `"Project not found: <name>"`.
- The owner object must exist and have that module kind. The module must already exist for `searchReplace`/`append`; only `create` creates a module that was never written (the refusal names the module by its pair).
- No infobase / no DB / no AST-BM model needed — the tool reads and writes the file directly (`BslModuleText.readFileLines`/`readFileText`, UTF-8 BOM aware) and the syntax check is a pure line scan (`BslSyntaxChecker.check`). There is **no infobase-exclusivity lock** (unlike `update_database`) and **no form-render JVM flag** dependency.
- For `searchReplace` you must first know the exact current content — read it with `read_module_source`; the `oldSource` you pass proves you read it and must match **exactly one** location.

**Call (real or documented).** This MUTATES a tracked file, so the safe test is **mutate-then-revert on `TestConfiguration` only**. `CommonModule.Error` is a one-line module (`Error`) — ideal for a deterministic round trip.

Full documented test procedure (run **only** on `TestConfiguration`; revert after):

```
# 1. READ the current content first — searchReplace requires an exact oldSource,
#    and reading proves the current state so you can verify + revert deterministically.
read_module_source(projectName="TestConfiguration", fqn="CommonModule.Error")
#    -> body fence contains exactly:  Error

# 2. CALL — searchReplace (default mode): replace the single occurrence.
write_module_source(
  projectName="TestConfiguration",
  fqn="CommonModule.Error",
  mode="searchReplace",
  oldSource="Error",
  source="// probe\nError")

# 3. VERIFY (read-only) — confirm the edit landed via the matching READ tool:
read_module_source(projectName="TestConfiguration", fqn="CommonModule.Error")
#    -> body fence now shows:  // probe  then  Error  (totalLines: 2)

# 4. REVERT — restore the tracked file to its committed state:
#      git reset -q -- tests/TestConfiguration
#      git checkout HEAD -- tests/TestConfiguration
#      git clean -fd -- tests/TestConfiguration
#    Re-run read_module_source to confirm it is back to the single line "Error".
```

Other module kinds: `fqn="Document.MyDoc", moduleType="ObjectModule"` (or `ManagerModule`), `fqn="InformationRegister.R", moduleType="RecordSetModule"`, a form module `fqn="Document.MyDoc.Form.ItemForm"`, a command module `fqn="Document.MyDoc.Command.Fill"`, a common form `fqn="CommonForm.F"`, the configuration's modules `fqn="Configuration", moduleType="SessionModule"`. A kind the owner lacks is refused with its actual kinds.

Mutation-safety notes (critical):
- Mutating tools run **only** on `TestConfiguration` (the small, disposable test project). Never write into the live config or any tracked source you cannot reset.
- Mutate **through MCP** so the EDT model and disk stay in sync. A later `-clean` redeploy (`pwsh D:\Soft\edt-redeploy.ps1`) drops unsaved in-memory editor edits; an MCP-driven write is persisted to disk (and the workspace refreshed via `setContents`/`create`), so it survives the relaunch.
- This tool has **no preview/confirm** parameter (unlike `rename_metadata_object` / `delete_metadata`, which return a preview *without* `confirm` and only apply with `confirm=true`). Every successful `write_module_source` call mutates immediately — there is no dry-run. The closest safety rail is the default syntax check, which only *blocks* a malformed write; it does not preview a good one.
- Revert is always `git reset -q -- tests/TestConfiguration && git checkout HEAD -- tests/TestConfiguration && git clean -fd -- tests/TestConfiguration` (the `git clean` also removes a file that `create` mode may have newly created).

**Result.** MARKDOWN response (`ResponseType.MARKDOWN`), delivered as an embedded resource (filename derived from `fqn` and `moduleType`). Success is a YAML frontmatter block built by `FrontMatter` then the literal body `File written successfully`. **Representative success shape from source** (`execute()` steps 10–11; field order is insertion order) — for an existing-file `searchReplace` with the syntax check on:

```
---
tool: write_module_source
projectName: TestConfiguration
fqn: CommonModule.Error
moduleType: Module
mode: searchReplace
status: success
linesAfter: 2
syntaxCheck: passed
linesBefore: 1
---
File written successfully
```

Field meaning (from source):
- `tool` — constant `"write_module_source"`.
- `projectName` / `fqn` / `moduleType` — the module's canonical address (English tokens, Names as the model spells them), whatever language the call used.
- `mode` — the effective mode (`searchReplace` if you omitted `mode`).
- `status` — `"success"`.
- `linesAfter` — line count after the write (`newLines.size()`).
- `syntaxCheck` — `"passed"` when the check ran and passed, or `"skipped"` when `skipSyntaxCheck=true`.
- `linesBefore` — present **only when the file already existed** (original line count).
- `newFile: true` — present **only when `create` mode created a new file** (and then `linesBefore` is absent).

**Gotchas.**
- For a dirty `CommonModule.Calc` editor expect `An open editor has unsaved changes in CommonModule.Calc Module. Nothing was written. Save the editor and use read_module_source before retrying.` Check that the file and buffer are unchanged.
- **Two output channels — success vs failure differ.** SUCCESS is the MARKDOWN frontmatter + `File written successfully`. Every FAILURE (including the syntax-check block) is JSON via `ToolResult.error(...).toJson()` → `{"success":false,"error":"…"}` with `isError:true`. Don't expect frontmatter on errors; don't expect JSON on success.
- **`searchReplace` match semantics are exact and single-occurrence.** `applySearchReplace` works on the **raw** file text (with `\r\n` normalized to `\n`, preserving the trailing newline). Zero matches → `"oldSource not found in current file content. The file may have changed since last read … Please read the file again with read_module_source."` Two-or-more matches → `"oldSource found multiple times in the file (<n> occurrences). Provide a larger, more specific oldSource fragment that matches exactly one location."` Fix by re-reading and supplying a larger, unique `oldSource` — do **not** retry-spam.
- **Mode/required-param errors (all JSON `{success:false,error}`):** `"projectName is required"`; `"source is required"` (`source` may be empty string for `replace`/`append`, but not absent); `"source exceeds maximum allowed length (500000 characters)"`; `"invalid mode '<m>'. Allowed: searchReplace, replace, append"`; `"oldSource is required for searchReplace mode"`; `"fqn is required ..."`; `"Project not found: <name>"`; a retired `modulePath`/`objectName`/`fromModulePath` is refused as an unknown argument with the `fqn` + `moduleType` advice; `"Failed to write file: <msg>"` (caught I/O exception).
- **Address refusals** surface through the structured contract and name the fix: an unknown owner (`No metadata object '...' in this project ...`), a kind the owner lacks (`'<fqn>' has no <kind>; its modules: ...`), no kind on a multi-module owner (`... has several modules: ... Pass moduleType.`), a kind appended to the fqn. A copy source (`fromFqn` + `fromModuleType`, optional `fromProjectName`) is refused the same way, prefixed `Copy source (fromFqn, fromModuleType):`.
- **Syntax check blocks the write (this is the safety rail, not a bug).** With `skipSyntaxCheck` unset/false, `BslSyntaxChecker.check(newLines)` validates balanced `Procedure/EndProcedure`, `Function/EndFunction`, `If/EndIf`, `While/EndDo`, `For/EndDo`, `Try/EndTry`. On failure the file is **not** written and the error reads `"BSL syntax check failed. Write blocked.\n\nErrors:\n- <each error>\n\nPass skipSyntaxCheck=true to force write."` This is dialect-aware/keyword-based, not a full parser — it only checks block balance. Use `skipSyntaxCheck=true` for intentional fragments (rare) and re-validate afterward with `get_project_errors`.
- **Whole-module overwrite is off by default.** `create` refuses a module that holds code and names the block modes; `replace` is accepted only where `create` would be (a missing or blank module) unless the server turns overwrite on. A text or line edit that crosses a method boundary is refused; add, remove or replace whole methods with the method modes.
- **Encoding/EOL contract.** Source is normalized `\r\n`→`\n` on input; `writeFile` joins with `\n` and **always appends a trailing newline**. BOM is preserved for existing files (`detectBom`) and **added for new files** (new BSL files are written with a UTF-8 BOM). If you diff a written file, expect LF line endings + leading BOM.
- **`rejectOnNewMarkers` (`none` default | `errors` | `major` | `all`) undoes a write that adds markers (#1067).** Needs `awaitMarkers=true` (an explicit level with `awaitMarkers=false` is refused before the write). Kept write: frontmatter `rejectOnNewMarkers`, `rejectOnNewMarkersSource`, `newMarkerCheck: passed|undecided|skipped` (+ `newMarkerCheckReason`, a `warning` and the write KEPT when undecided). Rejected write: JSON error with `status:"rejected"`, `rollback:"done"`, `rejectingMarkerCount`, `newMarkers[]`, `contentHash` of the restored text (or `newFile:true` when the new file was deleted) and NO `mutationCommitted`; a refused/failed rollback is `mutationCommitted:true` with `rollback:"refused"|"failed"` and `rollbackReason`. Verify with other tools: `read_module_source` (hash back to the pre-call `contentHash`, rejected text gone), `get_project_errors modules=[{fqn, moduleType}]` (the new marker disappears only after EDT re-validates; poll, the answer does not claim it). Declare such tests `kind="write-metadata"` so the harness resets the fixture. The e2e scenarios are in `tests/e2e/tools/test_write_module_source_markers.py`.
- **Flaky output channel — re-verify, don't retry a mutator.** If the result comes back garbled, truncated, or as a bare `Error`/`Done`, do **not** blindly re-call: a second `append` would double-append, and a second `searchReplace` would now report "not found" (the first one already changed the text) and mislead you. Re-verify independently with `read_module_source`, and check the EDT log `D:\WS\EDT\.metadata\.log` for the full request/response. Then make at most ONE corrected follow-up.
- **Bilingual.** The **TYPE and kind tokens are bilingual** (`Document`/`Документ`, `moduleType="МодульОбъекта"`), but the object **NAME** is programmatic — pass the real Name, never a synonym. The answer is canonical English. The BSL `source` text itself is written verbatim; this tool does not translate keywords (and `search_in_code`/syntax checks are literal/keyword-based, not synonym-aware).
