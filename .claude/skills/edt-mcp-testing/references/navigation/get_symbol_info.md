# get_symbol_info — how to test

**Purpose.** Returns hover/type info for the symbol at a 1-based `line`/`column` in a BSL module: the same content EDT shows on mouse-hover (inferred types, parameter docs, signatures). Source: `GetSymbolInfoTool.java`. Falls back to structural EObject analysis (an EMF table) when hover yields nothing.

**Preconditions.**
- Live EDT (non-elevated copy), MCP on `:8765`, workspace `D:\WS\EDT`, project `TestConfiguration` open.
- Needs a module with real BSL. The `CommonModule.OK` and `CommonModule.Error` modules in TestConfiguration are empty stubs — use the configuration's `ManagedApplicationModule` (has `BeforeStart(Cancel)` and `OnStart()` with variable assignments and a `Message(...)` call).
- Resolves through the UI thread + an open Xtext editor: the tool calls `IDE.openEditor` on the workbench, reads hover via reflection, and **closes the editor afterward if it opened it** (no tab pollution). If there is no active workbench window/page or the editor won't open, it falls back to a headless EMF model load (`getSymbolInfoViaEmf`).
- Read-only. Does **not** mutate the model or disk. No revert needed.

**Call (real).** Point `line`/`column` at the first character of an identifier. Best clean result is a variable read inside a method body:
```
get_symbol_info(
  projectName="TestConfiguration",
  fqn="Configuration", moduleType="ManagedApplicationModule",
  line=7, column=2)        # the "Greeting" in: Greeting = "Debug e2e OK";
```

**Result.** `ResponseType.MARKDOWN` — returned as a resource (`embedded://symbol-info-<line>-<col>.md`), NOT JSON, wrapped in YAML frontmatter (`projectName`, `fqn`, `moduleType`, `line`, `column`, `source`). The body is hover Markdown (HTML→Markdown via CopyDown). Real output for the call above:
```
---
projectName: TestConfiguration
fqn: Configuration
moduleType: ManagedApplicationModule
line: 7
column: 2
source: editor
---
Variable <[String](v8help:/8.5.1/SyntaxHelperLanguage/def_String)\>\* Greeting

\[Thin client, thick client (managed application), mobile application (client), web-client, mobile client\]

\* — calculated by the built-in language type system.
```
A platform parameter gives a documentation-rich hover (real, `line=2, column=23` → the `Cancel` param of `BeforeStart`):
```
Parameter <[Boolean](.../def_Boolean.html)\> Cancel

Indicates that the program start is canceled. ...
Default value: [False](.../def_BooleanFalse.html).
```
The editor can also produce a table from the document model. It still reports `source: editor`. When the editor is dirty, check for the `**Unsaved editor changes:**` warning and save before comparing positions with `read_module_source`.

Without a workbench, `CommonModule.Calc` at line 1, column 2 uses the saved file in either UI language.
```
---
projectName: TestConfiguration
fqn: CommonModule.Calc
moduleType: Module
line: 1
column: 2
source: savedFile
---
| Property | Value |
| --- | --- |
| **Symbol** | `Add` |
| **Kind** | Function |
| **Signature** | `Function Add(A, B) Export` |
| **Export** | Yes |
| **Lines** | 1 - 3 |
| **Parameters** | A, B |
```
Other table `Kind`s the fallback can emit: `Parameter`, `StaticFeatureAccess`, `DynamicFeatureAccess`, `Invocation`, `Module`, or a generic `Token`/`Grammar` pair when only a leaf node resolves.

**Gotchas.**
- **UI-thread + editor.** Runs on `Display.syncExec`; avoid hammering this concurrently with other UI-thread tools (`get_form_screenshot`, `get_content_assist`). A blank/odd result is often an editor/render-mode issue, not a code bug.
- **Annotation hover regression.** Annotation positions must include the check message and, when resolvable, the symbol description. Check `fqn="CommonModule.Вычисление"`, `line=1,column=9` (`Маркер`) on TestConfiguration: neither `BslAnnotationInfo` nor `@` followed by a hexadecimal hash may appear, including Markdown-escaped references. A reflection failure must log one warning and continue to symbol resolution. Compare a position without an annotation to verify its hover is unchanged.
- **Empty-position pre-check.** Whitespace, end-of-line, and inside a `//` comment return the literal `No symbol at this position.` (verified at `line=3,col=5`, inside `//TODO`). Comment detection ignores `//` inside string literals. If hover/EObject both find nothing on a real token you get `No symbol found at this position.`.
- **Structured error contract.** Failures arrive as `{success:false, error:"…"}` with `isError:true` (the harness/protocol diverts a JSON error payload). The tool also converts its internal `"Error: …"` sentinels (no workbench/page, editor failures, position out of bounds, not a BSL Xtext editor) into that same `ToolResult.error` JSON at one boundary. Concrete errors: `projectName is required`, `fqn is required`, an unknown owner or a kind it lacks, `Invalid line or column number`, `Line and column must be >= 1`, `Project not found: …`, `Project is closed: …`, `Could not get symbol info`.
- **Flaky output channel.** The result text sometimes drops to a bare `Error`/`Done` instead of the real payload (this happened here on the file-not-found probe). Do NOT retry-spam — re-verify from the EDT log `D:\WS\EDT\.metadata\.log` (full request/response) and `git status`.
- **`line`/`column` are 1-based** and parsed leniently (`33` or `33.0` both accepted). The module is addressed by `fqn` (the owner object) + `moduleType` (omit when the owner has one module); a retired `modulePath`/`filePath` is refused as an unknown argument.
- **Bilingual.** The hover text language (e.g. "Variable"/"Parameter", platform doc) follows EDT's UI locale, not a tool arg. Object NAMEs in BSL are programmatic (never translated); only platform TYPE tokens/keywords are dialect-aware.
