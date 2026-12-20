# get_module_structure — how to test

**Purpose.** Outline one BSL module, addressed by `fqn` (the owner object) + `moduleType` (omit when the owner has one module): every procedure/function with its signature, line range, export flag, execution context (`&AtServer`/`&AtClient`) and containing region; optionally module-level variables and method doc-comments. Read-only.

**Preconditions.**
- Project open and fully indexed in EDT. Test project: `TestConfiguration`.
- No open editor or cursor required — the tool loads the module from the BSL model. Avoid hammering other UI-thread tools concurrently.
- Does NOT mutate — no revert needed.

**Call.** The TestConfiguration common modules (`OK`, `Error`) are effectively empty, so use the managed application module for a populated result:
```
get_module_structure(projectName="TestConfiguration", fqn="Configuration", moduleType="ManagedApplicationModule")
```
Optional flags (both default `false`): `includeVariables=true` adds a `### Variables` table; `includeComments=true` adds a `Description` column. `responseFormat=detailed` adds the Parameters/Description columns (concise by default).

**Result.** Markdown (not a JSON envelope):
```markdown
## Module Structure: Configuration ManagedApplicationModule

**Total:** 2 procedures, 0 functions | **Lines:** 11

### Methods

| # | Type | Name | Export | Context | Lines | Region |
...
```
The heading names the module by its pair, never a path. Empty module (`fqn="CommonModule.OK"`): `**Total:** 0 procedures, 0 functions` and `No methods found in this module.` — a valid result.

**Gotchas.**
- **Success is Markdown, failure is JSON** `{"success":false,"error":"…"}` with `isError:true`: missing `projectName`/`fqn`; unknown project; an unknown owner or a kind it lacks (the refusal lists its kinds); a module never written (`... has no source file yet ...`); a not-yet-indexed project (`BSL model is not available for '<fqn> <moduleType>' ...`) — re-check after indexing.
- **A retired `modulePath` is refused** as an unknown argument, with the `fqn` + `moduleType` advice.
- **Bilingual.** TYPE and kind tokens accept Russian; Names are programmatic. Region names come from the AST for both `#Region`/`#Область`, and end lines are matched against both `#EndRegion` and `#КонецОбласти`.
- **Execution context** shows pragmas (`&AtServer`, `&AtClient`) or `-`; common-module methods typically show `-`.
- **Flaky output channel.** A bare `Error`/`Done` means a dropped payload — re-verify against the EDT log; the call is read-only, so `git status` on `TestConfiguration` stays clean.
