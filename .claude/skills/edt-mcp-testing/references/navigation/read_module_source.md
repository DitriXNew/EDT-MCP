# read_module_source — how to test

**Purpose.** Reads a BSL module addressed by `fqn` (the owner object) + `moduleType` (omit when the owner has one module), optionally a line range. Returns YAML frontmatter (`projectName`, `fqn`, `moduleType`, `contentHash`, `startLine`, `endLine`, `totalLines`; plus `truncated`/`nextStartLine`/`hint` when clamped) followed by clean source in a fenced ` ```bsl ` block (no line-number prefixes). Read-only — never mutates.

**Preconditions.** Project open in the workspace (e.g. `TestConfiguration`). The owner is resolved in the project's model by its programmatic Name; the text is read from the saved file (UTF-8 BOM aware). No open editor or cursor is needed. Does not mutate; no revert needed.

**Call — whole 1-line module:**
```
read_module_source(projectName="TestConfiguration", fqn="CommonModule.Error")
```
**Result** (MARKDOWN response, delivered as an embedded resource):
```
---
projectName: TestConfiguration
fqn: CommonModule.Error
moduleType: Module
contentHash: <hash>
startLine: 1
endLine: 1
totalLines: 1
---
```bsl
Error
```
```

**Call — empty module (edge case):** `read_module_source(projectName="TestConfiguration", fqn="CommonModule.OK")` — `startLine`/`endLine` are omitted, `totalLines: 0`, empty code fence.

**Call — line range (also exercises the truncation contract):**
```
read_module_source(projectName="TestConfiguration", fqn="CommonModule.Error", startLine=1, endLine=200)
```
The range is clamped to the actual line count; a range above the configured `maxLines` (default 500) is truncated and the frontmatter gains `truncated: true`, `nextStartLine: <to+1>` and a `hint` naming the same `fqn` and `moduleType` with `startLine=<to+1>`. Page by re-calling with `startLine=nextStartLine` until `truncated` is absent.

**Gotchas.**
- **Two output channels.** SUCCESS is MARKDOWN (frontmatter + bsl fence). FAILURE is JSON `{"success":false,"error":"..."}` with `isError:true`.
- **Address refusals** name the value and the fix: an unknown owner (`No metadata object '...' in this project ...`), a kind the owner lacks (`'Catalog.Catalog' has no CommandModule; its modules: ...`), no kind on a multi-module owner (`... has several modules: ... Pass moduleType.`), a kind appended to the fqn (`... The kind is a separate value ...`). A module that was never written: `Module '<fqn> <moduleType>' has no source file yet ... Create it with write_module_source mode=replace.`
- **A retired `modulePath` is refused** as an unknown argument, with the `fqn` + `moduleType` advice.
- **Text templates are not read here**: a template `fqn` is refused with the advice to read it with `get_metadata_details` and edit it with `template_content`.
- **Bilingual.** TYPE and kind tokens accept Russian (`ОбщийМодуль.Error`, `moduleType="МодульОбъекта"`); the Name is programmatic, never a synonym. The answer is canonical English.
- **`startLine`/`endLine` are 1-based, inclusive**, an `endLine` past the end clamps to `totalLines`; a `startLine` past the end is refused with `totalLines` (no lines are returned).
- **No file path** appears in the answer — only `fqn` + `moduleType`.
