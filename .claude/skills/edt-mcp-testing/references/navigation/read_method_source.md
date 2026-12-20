# read_method_source — how to test

**Purpose.** Reads procedures/functions of a BSL module by name (case-insensitive), instead of the whole module. The module is addressed by `fqn` (the owner object) + `moduleType` (omit when the owner has one module); `methodName` reads one method, `methodNames` up to 50 in one call. Returns YAML frontmatter (`projectName`, `fqn`, `moduleType`, `contentHash`, then for one method `method`, `type`, `export`, `startLine`, `endLine`, `totalLines`, plus `region` inside a `#Region`) followed by the method source in a fenced ` ```bsl ` block. Read-only — never mutates.

**Preconditions.** Project open in the workspace (e.g. `TestConfiguration`). No open editor or cursor is needed. The tool tries the BSL model first and falls back to a text scan of the saved file. Does not mutate; no revert needed.

**Call:**
```
read_method_source(projectName="TestConfiguration", fqn="Configuration", moduleType="ManagedApplicationModule", methodName="OnStart")
```

**Result** (MARKDOWN, embedded resource `method-onstart.md`). The doc-comment line `// TEST DEBUG` before the method is included, so `startLine` points at the comment, not the `Procedure` keyword:
```
---
projectName: TestConfiguration
fqn: Configuration
moduleType: ManagedApplicationModule
contentHash: <hash>
method: OnStart
type: Procedure
export: false
startLine: 5
endLine: 11
totalLines: 11
---
```bsl
// TEST DEBUG
Procedure OnStart()
	...
EndProcedure
```
```

**Not found** (`methodName="DoesNotExist"`): a JSON error naming the module by its pair (`Configuration ManagedApplicationModule`) and listing the module's available methods — use that list to pick the right name.

**Gotchas.**
- **Errors are structured JSON** `{"success":false,"error":"..."}` with `isError:true`: missing `projectName`/`fqn`, neither `methodName` nor `methodNames`, more than 50 names, an unknown owner or kind (the refusal names the owner's actual kinds), `Project not found: <name>`.
- **A retired `modulePath` is refused** as an unknown argument, with the `fqn` + `moduleType` advice.
- **`contentHash` is whole-module**, the same token `read_module_source` reports; pass it as `write_module_source.expectedHash`.
- **`methodName` is case-insensitive** and programmatic. `type` is `Function`/`Procedure`; `export` reflects `Export`/`Экспорт`. A name declared twice adds `duplicateDeclarations`.
- **Bilingual.** TYPE and kind tokens accept Russian (`moduleType="МодульУправляемогоПриложения"`); Names are programmatic. Answers are canonical English and carry no file path.
- **Flaky output channel.** A bare `Error`/`Done` is the tool-output channel dropping the payload — re-verify against the EDT log, don't retry-spam.
