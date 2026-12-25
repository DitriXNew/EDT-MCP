# get_content_assist — how to test

**Purpose.** Return BSL code-completion (content assist) proposals at a 1-based line/column in a module. It opens the file in the EDT editor, places the caret at the position, and runs the Xtext content assist processor, then returns the proposals as JSON (`displayString`, optional `documentation`).

**Preconditions.**
- Project open in the workspace (use `TestConfiguration`). The target module is addressed by `fqn` + `moduleType` (e.g. `fqn="Configuration", moduleType="ManagedApplicationModule"`, `fqn="CommonModule.MyModule"`).
- The position must be inside a **BSL module** the editor can open as an Xtext editor; otherwise you get `"File is not a BSL module (not an Xtext editor)"`.
- Read-only: it does **not** mutate the model or disk (it only opens/focuses an editor and reveals the caret). No revert needed.
- Runs on the **UI thread** (`Display.syncExec`) and physically opens an editor — needs a live, non-headless EDT workbench (workspace `D:\WS\EDT`, MCP on `:8765`).

**Call (real, against TestConfiguration).** Caret on line 10 (the `Message(...)` call) just inside the `(`, where local var `Greeting` and global functions are in scope:
```
get_content_assist(
  projectName="TestConfiguration",
  fqn="Configuration", moduleType="ManagedApplicationModule",
  line=10, column=11,
  limit=15)
```

**Result.** JSON (`ResponseType.JSON`). Real output captured (EDT 2026.1.1.1), trimmed to the first proposals:
```json
{"success":true,
 "fqn":"Configuration","moduleType":"ManagedApplicationModule",
 "line":10,"column":11,
 "totalProposals":219,"filteredOut":0,"skipped":0,"returnedProposals":15,
 "proposals":[
   {"displayString":"Greeting"},
   {"displayString":"GlobalSearch : <GlobalSearchManager>"},
   {"displayString":"GetAddressByLocation(Location) : <AddressData,Undefined>"},
   {"displayString":"GetBase64StringFromBinaryData(BinaryData) : <String>"}
 ]}
```
Key fields: `totalProposals` (all proposals before filter/offset/limit), `filteredOut` (dropped by `contains`), `skipped` (dropped by `offset`), `returnedProposals` (size of `proposals`). Each proposal has `displayString`; with `extendedDocumentation=true` it also gets `documentation` (HTML→Markdown via CopyDown, `<style>` stripped). Note the proposals are the **local var `Greeting`** plus platform globals — the local is resolved from the parsed module, proving the editor parsed the file.

**Gotchas.**
- **An empty answer can hide a failure.** An empty success means the engine offered nothing, but EDT logs some engine failures and returns no proposals. At a position that must have proposals, call once more; if it stays empty, read `<workspace>/.metadata/.log` for `Error in polymorphic dispatcher`. `Xtext editor not ready` and `Repeat the call` are errors that ask for another call; `EDT failed to compute proposals` carries the cause.
- **UI-thread tool.** Avoid hammering this (or other UI-thread tools) concurrently; serialize calls. The whole compute runs in `display.syncExec`.
- **`contains` filter is on `displayString`, case-insensitive, comma-separated OR.** It matches the *display* text (which includes signatures/types like `: <String>`), so filtering for a bare identifier may behave unexpectedly. `filteredOut` reports how many proposals the filter dropped. With zero proposals `filteredOut` is `0` too.
- **Pagination:** `limit` defaults to a preference (`100`, clamped 1..1000), `offset` skips first N *matching* proposals. Both apply after the `contains` filter.
- **1-based line/column.** `column` is 1-based and may equal `lineLength+1` (caret after last char). Out-of-range → `"Position is outside document bounds"`; bad line → `"Invalid line number: N"`.
- **Bilingual / dialect.** Proposals follow the module's BSL dialect. TestConfiguration uses the **English** dialect, so you see `Message`, `GetBase64StringFromBinaryData`, etc.; a Russian-dialect module yields Cyrillic platform names. The TYPE/keyword side is dialect-dependent — don't assume one language.
- **Addressing:** the module is addressed by `fqn` (the owner object) + `moduleType` (omit when the owner has one module); a retired `modulePath`/`filePath` is refused as an unknown argument. The answer names the module by the same pair, never a path.
- **Structured error contract.** Failures come back as `{"success":false,"error":"..."}` with `isError:true` — never a thrown exception. Common messages: `projectName is required`, `fqn is required`, an unknown owner or a kind it lacks, `Invalid line or column number`, `Line and column must be >= 1`, `Project not found: X`, `Project is closed: X`, `File is not a BSL module (not an Xtext editor)`, `No active workbench window` (headless EDT).
- **Flaky output channel.** If the result text comes back as a bare `Error`/`Done` or garbled, don't trust the echo — re-verify against the EDT log `D:\WS\EDT\.metadata\.log` (it logs the full request/response) and re-call once.
