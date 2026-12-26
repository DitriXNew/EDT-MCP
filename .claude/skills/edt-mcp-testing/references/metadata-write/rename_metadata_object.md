# rename_metadata_object — how to test

**Purpose.** Rename a metadata object, one of its child elements (attribute / tabular section / dimension / resource) **or a managed-form element** (attribute / column / command / field / button / group / decoration / table) with **full cascade refactoring**: for an mdclass target EDT rewrites every reference in BSL code, forms, queries (DCS / dynamic-list), and other metadata; for a form element it rewrites the form's own references and the `Items.<Name>` occurrences in the form module (string literals are deliberately left alone). Two-phase contract: call **without** `confirm` to get a *preview* (a numbered table of change points), then call **with** `confirm=true` to apply, optionally skipping individual change points by their preview `#` index. Source: `RenameMetadataObjectTool` → `MetadataRenameService.rename(...)`, which dispatches a form FQN to `IFormRefactoringService.createFormRenameRefactoring(member, newName)` and everything else to `IMdRefactoringService.createMdObjectRenameRefactoring(targetObject, newName)` → preview via `buildPreview(...)` / `renderPreview(...)` / apply via `performRename(...)` (issue #381).

> **THINK TWICE — mass-corruption risk.** This is the single most dangerous read/write tool in the set: a wrong rename cascades edits across the *whole* configuration (BSL, forms, metadata) and a mistake means widespread corruption. It is `confirm`-gated by design. Run it **only** on `TestConfiguration`, **only** on an explicit request, and **always preview first**. Do not run a real rename as part of routine reference drafting — the procedure below is documented from source, not auto-executed.

**Preconditions.**
- Running MCP server (`:8765`), live EDT workbench, workspace `D:\WS\EDT`. After a plugin change redeploy with `pwsh D:\Soft\edt-redeploy.ps1` (it may exit 1 yet print `MCP server UP on 8765` — that is success; confirm with `get_edt_version`, not the exit code).
- Project **`State=ready`** — poll `list_projects` until `ready` (after a `-clean` relaunch the BSL/Xtext + BM index rebuilds for a while). A cold/partial index means the exact-match / code-context pipeline returns fewer change points than reality; do not confirm against a partial preview.
- The OSGi services must be available in the runtime: `IConfigurationProvider` (`EdtAccess.projects().getConfigurationProvider()`), `IMdRefactoringService` (`EdtAccess.editors().getMdRefactoringService()`), and the BM model manager. They are present in the normal EDT runtime; if absent the tool returns a service-unavailable error.
- A **confirm** runs on the SWT **UI thread** (`PlatformUI.getWorkbench().getDisplay().syncExec`); do not hammer it concurrently with other UI-thread tools (`get_symbol_info`, `get_content_assist`, screenshots). A **preview** is computed on a background job thread (issue #975), so EDT stays responsive while it runs and `cancel_job` stops it.
- **Mutate THROUGH MCP.** A confirmed rename mutates the in-memory BM model *and* the source tree. After a `-clean` redeploy EDT discards unsaved in-memory edits, so always drive the change through this tool (not a hand edit of the `.mdo`) to keep model + disk in sync.
- **No infobase exclusivity needed.** Unlike `update_database`, this tool touches the source tree / model, not the infobase DB. It does *not* require freeing the IB. (But to later see the rename in a running app you would `update_database` separately.)

**Call (real or documented).** Representative target against `TestConfiguration` (`Catalog.Catalog` exists, with attribute `Attribute` and form `ItemForm`).

Phase 1 — preview (safe, read-only; this is what you actually run first):
```
rename_metadata_object(
  projectName="TestConfiguration",
  objectFqn="Catalog.Catalog.Attribute.Attribute",
  newName="AttributeRenamed"
)
```
- `confirm` omitted ⇒ defaults to `false` ⇒ **preview only, nothing is written**.
- `objectFqn` accepts a top-level object (`Catalog.Catalog`) or a member `Type.Name.Kind.Name` (nested: `...TabularSection.T.Attribute.A`). It resolves through the shared `MetadataNodeResolver.resolveAddress` (exact, no yo retry), so every member kind the metadata tools address is a target - Attribute, TabularSection, Dimension, Resource, Command, Form (the form OBJECT `Catalog.X.Form.ItemForm`), Template, EnumValue, ... - with EN + RU kind tokens, singular or plural, and the member NAME matched case-insensitively. ExternalDataSource members are refused; an odd number of segments (`Catalog.X.Attribute`) is refused, never read as the owner (issue #994).
- `objectFqn` **also** accepts a managed-form ELEMENT: `Catalog.Catalog.Form.ItemForm.<Kind>.Name` or `CommonForm.F.<Kind>.Name` (Kind = Attribute / Command / Field / Button / Group / Decoration / Table), plus an attribute column as `...Form.ItemForm.Attribute.Rows.Column.Price`. `FormMemberAddress.parse` recognizes the shape and `MetadataRenameService` routes it to the form branch **before** the mdclass lookup. Refused with their own messages: an event-handler FQN (`...Handler.OnOpen`, `...Command.X.Handler.Action`), a bare `...Column.C` without its owning attribute, a designer-owned `AutoCommandBar`/`ContextMenu`/`ExtendedTooltip` addressed directly (rename the OWNING element — its auto children follow), and a `newName` already taken by a sibling.
- `maxResults` (integer, default 20, `0` = as many rows as fit in one answer) and `offset` (default 0) choose the page of change-point rows; `nextOffset` in the YAML names the next page and is absent on the last one. `totalChanges`, the text counts, the footer and `contentHash` always cover the whole plan.
- **Preview and confirm run as background jobs** (#803, #1080). The call waits up to `waitSeconds` (default 45, accepted 0..45). A call that finishes within the wait is answered inline, byte-identical to the job's Result. Otherwise the answer starts with `**Pending:**` and carries a `jobId`: poll `get_job_status(jobId=..., waitSeconds=45)` until `# Background job: done`, and take the preview (its `contentHash` and `#` indices) from the `## Result` section. A failed preview job is answered by the poll as an error (`isError`) with the stage-named timeout advice. `waitSeconds=0` returns the jobId at once. A running confirm holds the project: a second confirm is refused with `blockingJobId`, and `cancel_job` is refused once EDT starts applying. In e2e, route every call through `harness.rename_call(...)`, which follows a Pending answer to its Result.
- `timeout` (default 374, clamped 60..374) bounds the server-side computation, not the HTTP call. For a preview the job budget is settle (60 s) + `timeout` + a 30 s margin, so its stage-named error fires before the job's own deadline. EDT may finish a confirmed rename after its timeout: verify the model before retrying.
- `textOccurrences` (`qualified` default / `include` / `exclude`): EDT's full-text participant adds each whole-word match of the old name its text search keeps as its own change point. `Kind: text-qualified` is the name after the target's type or owner (`Catalog.X`, `CatalogRef.X`, `Owner.Member`; `Calc.Sum` for a common module), `text-code` the name alone in code or a string literal, `text-word` the name alone in a comment or an `NStr` text. `qualified` leaves only `text-word` alone, `include` replaces all three, `exclude` none. Pass the same value to both calls, because it is part of `contentHash`.

Phase 2 — apply (DESTRUCTIVE; explicit-request-only):
```
rename_metadata_object(
  projectName="TestConfiguration",
  objectFqn="Catalog.Catalog.Attribute.Attribute",
  newName="AttributeRenamed",
  confirm=true,
  disableIndices="2,3"          // optional: skip these preview '#' indices
)
```
- `disableIndices` is a comma-separated list of preview `#` indices to **skip**. The numbering is the single source of truth shared by preview and execute (`collectFlatChanges` ↔ `walkLeafChanges`): **a preview `#` index maps to the same leaf change at execute time** — so copy indices straight from the preview table. Only *optional* (Skippable=`yes`) NATIVE change points can actually be disabled; any other index is ignored but NOT silent — the executed report lists it under `notSkippableIndices` (the refactoring requires it), `unsupportedIndices` (this tool cannot switch it off) or `unknownIndices` (it matched nothing). One index may render as several context rows — skipping it skips them all.

**Full test procedure (explicit-request-only; preview-then-confirm-then-revert).**
1. **Confirm ready.** `list_projects` → `TestConfiguration` `State=ready`. Confirm the repo is clean for that subtree first (`git status -- tests/TestConfiguration`) so the post-revert diff is meaningful.
2. **Capture the before-state.** Note what you are about to rename and what references it. For `Catalog.Catalog.Attribute.Attribute`, e.g. `get_metadata_details(projectName="TestConfiguration", objectFqns=["Catalog.Catalog"])` to see the attribute, and `find_references` / `search_in_code` for any BSL/form usages. Save the old name.
3. **Preview (no `confirm`).** Call the Phase-1 form. Inspect the returned Markdown: the YAML `totalChanges` / `enabledChanges` / `problems`, the **Change Points** table (each row has `#`, Type, Description, Line, Col, Default ✅/❌, Skippable yes/no, Project, FQN), the **Code Context** `bsl` snippets (±3 lines, `>>>` marks the hit line, with the containing method signature), and any **Problems** list. **Do not proceed if `problems` is non-zero or the table is suspiciously short** (partial index) — investigate first.
4. **Decide skips (optional).** If some optional change points should not be touched, note their `#` indices for `disableIndices`.
5. **Apply (`confirm=true`).** Call the Phase-2 form. Expect the "Rename Completed" Markdown with a `## Performed` list (and `## Errors` empty).
6. **Verify the cascade.**
   - **Metadata:** `get_metadata_details(projectName="TestConfiguration", objectFqns=["Catalog.Catalog"])` → the attribute is now `AttributeRenamed`; old name gone.
   - **Disk:** independently confirm the `.mdo` changed — `git status -- tests/TestConfiguration` should show `Catalogs/Catalog/Catalog.mdo` (and any touched `.bsl` / form) as modified.
   - **Code/forms:** re-run the `find_references` / `search_in_code` from step 2 — old-name references should be gone and the new name present at the previewed lines.
   - **Sanity:** `get_project_errors(projectName="TestConfiguration")` — a correct cascade should not introduce new unresolved-reference errors.
7. **REVERT (mandatory).** Restore the source tree:
   `git reset -q -- tests/TestConfiguration && git checkout HEAD -- tests/TestConfiguration && git clean -fd -- tests/TestConfiguration`.
   Then bring the **in-memory model** back in line with the reverted disk — the safest reset is a `pwsh D:\Soft\edt-redeploy.ps1` `-clean` relaunch (it reloads the model from disk), or re-import. Do **not** leave EDT running with a model that no longer matches the reverted `.mdo` files.

**Result.** Embedded Markdown resource (`ResponseType.MARKDOWN`), with YAML frontmatter. Two shapes — **representative, from source (`buildPreview` / `performRename`), not a live capture.**

Preview (`confirm` omitted/false):
```markdown
---
action: preview
objectFqn: Catalog.Catalog.Attribute.Attribute
newName: AttributeRenamed
totalChanges: 5
enabledChanges: 5
referenceChanges: 2
textChanges: 1
textQualified: 1
textCode: 0
textWord: 0
textOccurrences: qualified
textLeftAlone: 0
problems: 0
debugExactMatches: 2
contentHash: 3f2a...
---

# Refactoring Preview: Rename `Catalog.Catalog.Attribute.Attribute` → `AttributeRenamed`

**Total change points:** 5 | **Enabled by default:** 5

## Change Points

| # | Type | Description | Line | Col | Default | Skippable | Project | FQN | Kind | Source |
|---|------|-------------|------|-----|---------|-----------|---------|-----|------|--------|
| 0 | rename | Rename attribute | — | — | ✅ | no | TestConfiguration | Catalog.Catalog | rename | — |
| 1 | bslRef | Update reference | 12 | 9 | ✅ | yes | TestConfiguration | CommonModule.OK | reference | `Item = Catalogs.Catalog.FindByAttribute(...);` |
| 2 | bslRef | Update reference | 34 | 15 | ✅ | yes | TestConfiguration | Catalog.Catalog.Form.ItemForm.Form | reference | `Object.Attribute = 1;` |
| 3 | bslRef | Text occurrence | 40 | 8 | ✅ | yes | TestConfiguration | CommonModule.OK | text-qualified | `// See Catalog.Catalog.Attribute` |

## Code Context

### #1 — `Procedure DoWork()` · CommonModule.OK:12

Kind: reference

```bsl
   9:     // ...
  10:     Value = 0;
  11:
  12: >>> Item = Catalogs.Catalog.FindByAttribute(...);
  13:     Return Item;
```

> To execute, call with `confirm=true`.
> Use `disableIndices='1,2,3'` to skip change points by their `#` index (optional only; one index may span several context rows - skipping it skips them all).
> Text occurrences (whole-word matches of the old name that EDT's text search kept, such as query text and comments) are change points #3; pass them in disableIndices with this preview's contentHash to leave them untouched.
```

The footer line is omitted when there are no text points; under `textOccurrences: exclude` it says instead that `textOccurrences=exclude` has already switched them off. Under `qualified` a second line, `> Left alone: N text match(es) ...`, names the `text-word` points. Kind and Source are the LAST columns, so a parser that reads the first nine cells by position keeps working.

Apply (`confirm=true`):
```markdown
---
action: executed
objectFqn: Catalog.Catalog.Attribute.Attribute
newName: AttributeRenamed
disabledCount: 0
textOccurrencesSkipped: 0
textReplaced: 1
textLeftAlone: 0
performedCount: 1
errors: 0
---

# Rename Completed: `Catalog.Catalog.Attribute.Attribute` → `AttributeRenamed`

## Performed

- Rename Catalog.Catalog.Attribute.Attribute to AttributeRenamed

**Text matches of the old name:** replaced 1 (text-qualified 1); left alone 0.
```

Field/shape notes (from source):
- **`action`** — `preview` vs `executed`; the YAML is the quickest programmatic discriminator.
- **`totalChanges` vs the table** — `totalChanges` is the full leaf count; the table is clamped to `maxResults` (a trailing `| ... | _N more_ |` row, `nextOffset` and "showing A-B of N" appear while rows are left). `enabledChanges` counts leaves enabled by default.
- **`#` index** — global, stable across preview→execute (one per leaf change; composites get no index). This is exactly what `disableIndices` consumes.
- **Type** — `rename` for the core metadata rename leaf (non-optional), `bslRef` for a code/form/query reference edit.
- **Kind** (and a `Kind:` line in each code-context block) — `rename`, `reference`, `text-qualified`, `text-code` or `text-word`. A text kind is asserted only for a module-file leaf carrying EDT's full-text marker; model-side text edits (DCS / dynamic-list query content) stay `reference`. `referenceChanges` / `textChanges` count distinct leaf indices, including rows on other pages. The executed report always carries `textReplaced` / `textLeftAlone`; under `qualified` and `exclude` also `textOccurrencesSkipped: N`, separate from `disabledCount`.
- **Source** (last column) — the matched line, trimmed, at most 120 characters around the match.
- **`problems`** — count of `IRefactoringProblem`s (e.g. `CleanReferenceProblem`); a non-empty **Problems** section lists `referencingFqn → feature | objectFqn`. Treat any problem as a stop-and-investigate signal.
- **`debugExactMatches`** — diagnostic count from the full-text-search exact-match pipeline; informational only.
- Apply: **`performedCount`** = refactorings successfully `perform()`ed, **`errors`** = failed ones (each listed under `## Errors` as `<title>: <message>`), **`disabledCount`** = how many change points the request LEFT switched off (not the size of the `disableIndices` set; a leaf that arrived disabled and was named counts too). **`notSkippableIndices`** / **`unsupportedIndices`** / **`unknownIndices`** are emitted only when non-empty, as YAML flow sequences (`[1, 99]`); **`unparsedCount`** is a plain number. Together they account for every requested entry that did not result in a skip: required by the refactoring, unskippable by this tool, matching nothing, or not a whole number. The unparsable entries are COUNTED, never echoed - showing caller text produced nine defects over seven review rounds (controls, non-characters, surrogates, backtick, FORMAT, line/paragraph separators, grapheme joiners, broken ZWJ emoji, literal-vs-real escape ambiguity). Empty/whitespace-only entries count as formatting; identical indices written twice count once.

**Gotchas.**
- **Cascade = mass-corruption risk; preview before every confirm.** The whole point is that one rename rewrites BSL, forms, queries and metadata across the configuration. Always read the preview, check `problems == 0`, and only then `confirm=true`. Explicit-request-only, `TestConfiguration` only.
- **Mutation safety / revert.** After a confirmed rename, revert with `git reset -q -- tests/TestConfiguration && git checkout HEAD -- tests/TestConfiguration && git clean -fd -- tests/TestConfiguration`, then `-clean`-relaunch EDT so the in-memory model reloads from the reverted disk (otherwise the model and `.mdo` files disagree until restart). Mutate *through MCP*, never by hand-editing `.mdo`, so model + disk stay in sync.
- **Index identity is the contract.** `disableIndices` uses the preview `#` numbers verbatim — they are guaranteed to map to the same leaf at execute time (preview `collectFlatChanges` and execute `walkLeafChanges` share the numbering). Only Skippable=`yes` (optional) NATIVE indices are honored — with one KNOWN gap: a plain (non-native) item is previewed from its own `isOptional()` but can never be disabled at execute time, because it owns no leaf `Change` to switch off, so such a row reads `yes` and comes back under **`unsupportedIndices`** — NOT `notSkippableIndices`, because the refactoring never called it mandatory (gap tracked in #400). The core `rename` leaf and any non-optional ref edit cannot be disabled, and unknown indices do not abort the rename. Neither is silent, though: `disabledCount` reports what really happened and the leftover indices come back as `notSkippableIndices` / `unsupportedIndices` / `unknownIndices`, so "I asked for a skip" and "a skip happened" are distinguishable from the report alone.
- **FQN resolution & not-found.** A form-element FQN is dispatched first (see above); everything else goes to `MetadataRenameService.resolveTarget` = `MetadataNodeResolver.resolveAddress(scope, fqn, false)`. A bad/unknown FQN returns a guided `ToolResult.error`: *"Object not found: <fqn>. Check the FQN format ..."*; when the owner of a member address exists the error adds *"'<owner>' exists; its member kinds: ..."*, and an odd-arity address says *"odd number of segments"*. A form OBJECT (`Catalog.X.Form.ItemForm`) is a rename target (issue #994); `CommonForm.Name` renames as an ordinary top-level object.
- **Error contract.** Genuine failures use `ToolResult.error(...)` ⇒ `{success:false, error:"…"}` with `isError:true` (JSON envelope, *not* the Markdown payload). Cases from source: `projectName is required …`, `objectFqn is required …`, `newName is required …`, `Project not found: <name>`, `Configuration provider not available`, `Could not get configuration for project: <name>`, `IMdRefactoringService not available`, `Object not found: <fqn> …`, `Failed to create rename refactoring for: <fqn>`. A successful preview/apply is *Markdown*, not the JSON envelope — discriminate on `action:` in the YAML, or on `isError`.
- **No JSON HTML-escaping (only the error path is JSON).** `GsonProvider` uses `disableHtmlEscaping()`, so `ToolResult.toJson()` keeps `>`, `<`, `&`, `=`, and the apostrophe `'` RAW (not `\uXXXX`). If you assert on an *error* string, match a delimiter-free substring (e.g. `is required`, `not found`) for robustness, never a raw `'…'` or `>=`. The Markdown success path is not JSON at all (but table cells escape `|` via `escapeMarkdownCell`).
- **Flaky output channel.** If the result comes back garbled/empty (a bare `Error`/`Done`), do **NOT** retry-spam — a retry of the `confirm=true` call could apply (or partially apply) a *second* rename. Re-verify independently: check `get_metadata_details` for the new/old name, `git status -- tests/TestConfiguration`, and the EDT log `D:\WS\EDT\.metadata\.log` (the tool logs preview-mapping diagnostics and any `Error performing rename refactoring: <title>` / `Error in rename_metadata_object`). Trust the log + model state over the echoed text.
- **Bilingual.** The leading **TYPE token** is bilingual (`Справочник`/`Catalog`, and child-type tokens `реквизит`/`Attribute` etc., singular or plural) and is normalized before resolution. The object/child **NAME** is programmatic and is *never* translated — pass the real `Name`, not a synonym. `newName` sets the programmatic `Name`; synonyms (keyed by language **code** `ru`/`en`) are a separate concern and are not what this tool's `newName` changes. Searching for old references with `search_in_code` is literal/not dialect-aware — prefer `find_references` (AST) to confirm the cascade.
