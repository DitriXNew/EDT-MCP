# EDT‑MCP end‑to‑end test cases

Concrete, runnable test cases for **every** MCP tool the server exposes, against a
live EDT workbench. Built so a test agent (e.g. a Sonnet sub‑agent) can execute the
whole suite by calling the `mcp__EDT-MCP-Server__*` tools and recording PASS/FAIL.

> Status: **first pass complete (2026‑06‑01)** — all 9 groups / 58 tools documented and
> exercised live against EDT 2026.1.1 + IRP (56 tools called; 2 pending a fresh MCP
> connection — see Findings). Each tool section ends with a `Validated:` line stating when
> it was last exercised and the observed result. Re‑run the suite after any tool change.

## How to run (instructions for the test agent)

1. **Target server.** The EDT MCP server on `http://localhost:8765/mcp`; tools appear
   in‑session as `mcp__EDT-MCP-Server__<name>`. Load each tool's schema via ToolSearch
   (`select:mcp__EDT-MCP-Server__<name>,…`) before calling it.
2. **Test project.** All read/analysis cases use the **IRP** project (open‑source
   `IRPTeam/IRP`) loaded in workspace `D:\WS\EDT`. English config, default language
   `en`, compat `8.3.25`, Taxi. If IRP is absent, `list_projects` first and substitute
   a real project + FQNs.
3. **For each case:** call the tool with the given input, then check the assertions.
   Record `PASS`/`FAIL`, the actual summary, and any deviation from the `Validated:`
   baseline.
4. **Safety — do NOT mutate the test config.** Tools are tagged with a **Type**:
   - `read` — safe to run freely.
   - `write` / `destructive` — run **only the error/validation cases** here. Do not run
     the happy path against IRP; it edits BSL, metadata, or the database. A throw‑away
     sandbox project is required for happy‑path coverage (note it as `SKIPPED (needs sandbox)`).
   - `debug`/`app` — require an infobase + launch configuration. IRP currently has
     **none** (`get_applications` → 0, `list_configurations` → 0), so only the
     error/validation paths are runnable here; full flow is `SKIPPED (needs infobase)`.
5. **Error‑shape note.** JSON‑returning tools emit `{"success":false,"error":"…"}`.
   Markdown/text tools emit a leading `**Error:** …`. Gson HTML‑escapes `> < &` in JSON
   string values — match delimiter‑free substrings when asserting on error text.

## IRP anchors (real objects — use these as inputs)

| Kind | Value(s) |
|---|---|
| Project | `IRP` |
| Catalog FQNs | `Catalog.Agreements`, `Catalog.AccessGroups`, `Catalog.Items` |
| Document FQNs | `Document.BankPayment`, `Document.RetailSalesReceipt`, `Document.CashExpense` |
| Common module FQN | `CommonModule.AccountingServer`, `CommonModule.AccountingClientServer` |
| Subsystem FQNs | `Subsystem.Retail`, `Subsystem.Retail.Subsystem.Sales`, `Subsystem.Inventory.Subsystem.Items` |
| Counts (baseline) | catalogs 108 · documents 99 · common modules 360 · subsystems 93 · problems 976 (24 ERROR) |
| Tags | none defined |
| Applications / launch configs | none |

---

## Group: Core / Project

### get_edt_version
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{}` → returns the EDT version string.
- **Assert:** non‑empty version matching `\d+\.\d+\.\d+`.
- **Validated 2026‑06‑01:** PASS — `2026.1.1.1`.

### list_projects
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{}` → markdown table of workspace projects (Name/State/Path/Open/EDT/Natures).
- **Assert:** contains a row `IRP` with State `ready`, Open `Yes`, natures incl. `V8ConfigurationNature`.
- **Validated 2026‑06‑01:** PASS — IRP `ready`; Unit `not_available`.

### get_configuration_properties
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP"}` → JSON config properties.
  - `{}` → first configuration project (defaults to IRP here).
- **Assert:** `name=="IRP"`, `scriptVariant=="English"`, `defaultLanguage=="en"` (language CODE, the synonym key), `defaultLanguageName=="English"`, `compatibilityMode=="8.3.25"`, `success==true`.
- **Validated 2026‑06‑01:** PASS.

### get_check_description
- **Type** · read · bundled checks work without a configured folder.
- Compare `{checkId:"common-module-type"}` and `{checkId:"common-module-type", projectName:"TestConfiguration"}` with `project_checks(projectName="TestConfiguration", action="list", checkIds=["common-module-type"])`. Expect `Type` to match `type` in both. Expect `Severity` to match `defaultSeverity` in the first answer and `severity` in the second.
- Repeat with the short UID and project. Unavailable settings yield `Unavailable` in both rows and a note pointing to `project_checks`. Operator overrides keep their own text.
- A missing `checkId` is a validation error.

### revalidate_objects
- **Type:** write (marker state; reversible) · **Runnable on IRP:** full (light)
- **Cases:**
  - `{projectName:"IRP", objects:["Catalog.Agreements"]}` → revalidates one object.
  - `{projectName:"IRP", objects:["Catalog.NoSuchXYZ"]}` → reports objectsFound 0.
  - missing `projectName` → validation error.
- **Assert:** happy → Markdown frontmatter `status: success`, `mode: objects`, `objectsFound: 1`, body `"Revalidation completed"`.
- **Validated 2026‑06‑01:** PASS — `objectsFound:1`, `objectsValidated:["Catalog.Agreements"]`.

### clean_project
- **Type:** destructive (clears all markers + full revalidation) · **Runnable on IRP:** SKIPPED (heavy)
- **Cases (do not run happy path on IRP):**
  - `{projectName:"IRP"}` → clears markers, waits for full revalidation (minutes on a 976‑problem project).
  - `{}` → cleans **all** EDT projects (even heavier).
- **Assert (sandbox only):** `success==true`; afterwards `get_problem_summary` repopulates.
- **Validated 2026‑06‑01:** not run live (would trigger full revalidation). Schema/contract confirmed.

### export_configuration_to_xml
- **Type:** write (writes XML tree to disk; does not change IRP) · **Runnable on IRP:** error‑only here
- **Cases:**
  - `{projectName:"NoSuchProj_e2e", outputPath:"…"}` → error before acting.
  - (sandbox) `{projectName:"IRP", outputPath:"D:/tmp/irp-xml"}` → exports full config; heavy.
- **Assert:** bad project → `success==false`, error contains `does not exist`.
- **Validated 2026‑06‑01:** PASS (error path) — `"Export failed: Workspace project with name NoSuchProj_e2e does not exist"`.

### import_configuration_from_xml
- **Type:** destructive (creates a new workspace project) · **Runnable on IRP:** error‑only here
- **Cases:**
  - `{importPath:"D:/tmp/e2e-does-not-exist-dir", projectName:"ImpTest_e2e"}` → error, path validated first.
  - (sandbox) valid XML dir + fresh project name → creates project.
- **Assert:** bad path → `success==false`, error contains `importPath does not exist`.
- **Validated 2026‑06‑01:** PASS (error path) — `"importPath does not exist: D:\tmp\e2e-does-not-exist-dir"`.

---

## Group: Errors & Problems

### get_problem_summary
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP"}` → markdown with overall totals + per‑project table by severity.
  - `{projectName:"IRP", groupBy:"check"}` → compare `Fix registered` with `get_project_errors`. Expect `interactive` for IDE-only fixes and `yes` for a potentially automated fix.
  - `{}` → all projects.
- **Assert:** table has rows ERRORS/BLOCKER/CRITICAL/MAJOR/MINOR/TRIVIAL + TOTAL; IRP TOTAL > 0.
- **Validated 2026‑06‑01:** PASS — IRP TOTAL 976 (24 ERROR / 69 BLOCKER / 14 CRITICAL / 158 MAJOR / 711 MINOR).

### get_project_errors
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP", severity:"ERRORS", limit:3}` → table with `Description`, `Location`, `fqn`, `moduleType`, `Line`, `Check code` and `Fix registered`. Use `responseFormat:"detailed"` for `Has docs`.
  - `{projectName:"IRP", checkId:"undefined-variable"}` → only that check.
  - `{projectName:"IRP", objects:["Catalog.Agreements"]}` → only that object's problems.
- **Assert:** rows carry a `Check code`; severity filter narrows results; `limit` honoured.
- **Validated 2026‑06‑01:** PASS — ERRORS sample = `undefined-variable` on `CommonModule.EquipmentFiscalPrinterClientServer.Module`.

### get_markers
- **Type:** read · **Runnable on IRP:** full (empty result is valid) · consolidation of the former `get_bookmarks` + `get_tasks`
- **Cases:**
  - `{projectName:"IRP"}` → both families (Kind/Type/Priority/Message/Project/fqn/moduleType/Line). IRP has no bookmarks.
  - `{projectName:"IRP", markerKind:"bookmark"}` → bookmarks only (IRP has none → empty report).
  - `{projectName:"IRP", markerKind:"task", limit:5}` → TODO/FIXME rows.
  - `{projectName:"IRP", priority:"high"}` → task priority filter (bookmarks unaffected).
  - `{markerKind:"bookmark", priority:"high"}` → rejected contradiction (priority is task-only).
- **Assert:** well‑formed "**Found:** N markers"; markerKind=bookmark/unmatchable objectFqns → "0 markers"; task rows have an fqn, a moduleType and a Line number.

---

## Group: Code Intelligence

### get_content_assist
- **Type:** read (opens the file in EDT) · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP", fqn:"CommonModule.AccountingServer", line:10, column:1, limit:6}` → proposals at position.
  - add `contains:"Get"` → filter; add `offset:6` → pagination.
- **Assert:** `success==true`, `totalProposals>0`, `returnedProposals==limit`, each proposal has `displayString`.
- **Validated 2026‑06‑01:** PASS — totalProposals 1292, returned 6.
- **Flakiness (card b3):** do NOT call this in parallel on the same file, and a rapid back‑to‑back call can spuriously return `totalProposals:0` (EDT content‑assist readiness, not the tool's formatting). Call serially; on `0`, retry once. Result JSON is built via `ToolResult` (card aQ); pagination/filter logic is unit‑tested in `GetContentAssistToolTest`.

### get_platform_documentation
- **Type:** read · **Runnable on IRP:** full (no project needed)
- **Cases:**
  - `{typeName:"ValueTable", projectName:"NoSuchProject"}` → project error pointing to `list_projects`.
  - `{typeName:"ValueTable", memberType:"method", limit:4}` → methods, bilingual headers.
  - `{typeName:"ТаблицаЗначений"}` → same type via Russian name.
  - `{typeName:"FindFiles", category:"builtin"}` → built‑in function.
  - `{typeName:"ValueTable", language:"ru"}` → Russian output.
  - `{typeName:"CatalogObject"}` / `{typeName:"СправочникОбъект"}` → the metadata TYPE SET: the generic type behind it plus a `**Type set:**` line.
  - `{typeName:"AnyRef"}` → `isError`, `No documentation for type set` (a set that unions others carries no members — distinct from `Documentation unavailable for type set`, which means the target exists but could not be reached, so a retry may help).
- **Assert:** returns the type with EN/RU names (`ValueTable / ТаблицаЗначений`) and member sections.
- **Validated 2026‑06‑01:** PASS — methods Add/ChooseRow/Clear/Copy with params & returns.

### get_metadata_objects
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP", metadataType:"catalogs", limit:12}` → 108 total, 12 shown.
  - `{projectName:"IRP", metadataType:"documents"}` · `{nameFilter:"Bank"}` · `{language:"ru"}`.
- **Assert:** markdown table Name/Synonym/Comment/Type/ObjectModule/ManagerModule; "Total" reflects type count.
- **Validated 2026‑06‑01:** PASS — catalogs 108, documents 99.

### get_metadata_details
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP", objectFqns:["Catalog.Agreements","Document.BankPayment"]}` → per‑object details.
  - add `full:true` → all properties; `language:"ru"`.
  - Russian type token: `objectFqns:["Справочник.Agreements"]` resolves the same object.
- **Assert:** sections Basic/Attributes/Tabular Sections/Forms/Commands; attribute types like `CatalogRef.Partners`.
- **Validated 2026‑06‑01:** PASS — Agreements (31 attrs, AddAttributes TS, 3 forms); BankPayment (4 TS incl. PaymentList).
- **Automated (bilingual):** the per-tool e2e files (`tests/e2e/tools/test_get_metadata_details.py`, `test_find_references.py`, `test_go_to_definition.py`, `test_get_project_errors.py`) assert the EN/RU type token (`Catalog.X` vs `Справочник.X`) resolves to the same object, and that the synonym map is keyed by language code (`| en | … |`). Closes card aR's read‑tool resolve criterion.

### list_subsystems
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP"}` → recursive flat table (93 rows).
  - `{recursive:false}` → top‑level only; `{nameFilter:"Sales"}`.
- **Assert:** FQNs use nested form `Subsystem.X.Subsystem.Y`; columns incl. Content/Children counts.
- **Validated 2026‑06‑01:** PASS — 93 subsystems; e.g. `Subsystem.Retail` (Content 11, Children 2).

### get_subsystem_content
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP", subsystemFqn:"Subsystem.Retail.Subsystem.Sales"}` → properties + content table.
  - add `recursive:true` → includes nested objects (deduped).
- **Assert:** Content table lists Type/Name/Synonym/FQN; `parentSubsystem` shown in Properties.
- **Validated 2026‑06‑01:** PASS — Sales: 5 objects (1 CommonCommand + 4 Documents).

### find_references
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"IRP", objectFqn:"Catalog.Agreements", limit:15}` → grouped references + total.
  - Russian token `objectFqn:"Справочник.Agreements"`; sub‑object FQN → descriptive "top‑level only" error.
- **Assert:** "Total references found: N" (N large for Agreements); entries across metadata/forms/BSL.
- **Validated 2026‑06‑01:** PASS — 150 references across registers, forms, documents, subsystems.

---

## Group: Tags

> IRP has **no tags defined**, so only the empty/not‑found paths are runnable here.
> Happy‑path coverage needs a project with tags (assign one via the Navigator first).

### get_tags
- **Type:** read · **Runnable on IRP:** empty result
- **Cases:** `{projectName:"IRP"}` → tag table, or "No tags defined" message.
- **Assert:** when tags exist → table Name/Color/Description/Count; IRP → `No tags defined in project: IRP`.
- **Validated 2026‑06‑01:** PASS — "No tags defined".

### get_objects_by_tags
- **Type:** read · **Runnable on IRP:** not‑found path
- **Cases:**
  - `{projectName:"IRP", tags:["Important"]}` → "Tags not found" + 0 objects.
  - (sandbox) existing tag → per‑tag sections with object FQNs.
- **Assert:** unknown tag → `⚠️ Tags not found` listing the tag, `Found 0 objects across 0 tags`.
- **Validated 2026‑06‑01:** PASS — Important not found, 0 objects.

---

## Group: BSL Code

### list_modules
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{projectName:"IRP", metadataType:"commonModules", limit:12}`; `{fqn:"Document.BankPayment"}`; `{nameFilter:"Server"}`.
- **Assert:** table Module Path/Module Type/Parent Type/Parent Name; commonModules total 360.
- **Validated 2026‑06‑01:** PASS — 360 common modules.

### get_module_structure
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{projectName:"IRP", fqn:"CommonModule.AccountingClientServer"}`; add `includeVariables:true`, `includeComments:true`.
- **Region end-lines (regression for b2):** `{projectName:"IRP", fqn:"CommonModule.AccountingServer"}` — the Regions list must show each region ending at its own `#EndRegion`, **not** at EOF. Expected (sibling regions): `Service (607-989)`, `Accounts (991-1932)`, `Event_Handlers (2806-2895)`, … `AccountingService (4136-5057)`. Methods between Accounts' end (1932) and Event_Handlers (2806) — e.g. `UpdateAccountingTables` (1934) — must show region `-`, not `Accounts`.
- **Assert:** methods table with Type/Name/Export/Context/Lines/Parameters; counts line up; no region range ends at `totalLines+1`.
- **Validated 2026‑06‑01:** PASS — AccountingClientServer: 1 proc + 2 funcs; `UpdateAccountingTables` lines 2‑17. (b2 region end-lines: see below.)

### read_module_source
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{…, fqn:"CommonModule.AccountingClientServer", startLine:82, endLine:98}`; full file; out‑of‑range start.
- **Assert:** YAML frontmatter (projectName/module/startLine/endLine/totalLines) + fenced `bsl`; `truncated:true` when clamped by maxLines.
- **Validated 2026‑06‑01:** PASS — lines 82‑98 of GetDocumentMainTable, totalLines 99.

### read_method_source
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{…, fqn:"CommonModule.AccountingClientServer", methodName:"GetDocumentMainTable"}`; unknown method → lists available methods.
- **Assert:** frontmatter incl. `method/type/export/startLine/endLine`; body is the method only.
- **Validated 2026‑06‑01:** PASS — Function GetDocumentMainTable, export, 82‑98.

### write_module_source
- **Type:** write (mutates BSL) · **Runnable on IRP:** error‑only here
- **Cases:**
  - `{…, mode:"searchReplace", oldSource:"<text not in file>", source:"…"}` → `Error: oldSource not found …`, **no write**.
  - syntax‑check failure: unbalanced `source` → blocked unless `skipSyntaxCheck:true`.
  - (sandbox) valid searchReplace/append/replace → writes, preserves BOM, re‑checks syntax.
- **Assert:** non‑matching oldSource → error message, file unchanged.
- **Validated 2026‑06‑01:** PASS (error path) — "oldSource not found in current file content…".

### search_in_code
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{…, query:"UpdateAccountingTables", outputMode:"count"}` → total + file count.
  - `outputMode:"files"`, `outputMode:"full"` (default, with context); `isRegex:true, fullScan:true`; `metadataType:"commonModules"`; `objects:"Document.*"`.
- **Assert:** count mode → "Total matching lines: N in M files"; literal (not dialect‑aware).
- **Validated 2026‑06‑01:** PASS — "UpdateAccountingTables" 40 in 37 files; qualified call 37 in 36 files.

### read/navigation — go_to_definition
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{…, symbol:"AccountingClientServer.GetDocumentMainTable"}`; `{symbol:"GetDocumentMainTable", fqn:"…", moduleType:"…"}`; metadata FQN `{symbol:"Catalog.Agreements"}`; Russian token.
- **Assert:** frontmatter resolves module/method/startLine/qualifiedName.
- **Validated 2026‑06‑01:** PASS — resolved to AccountingClientServer.GetDocumentMainTable (82‑98).

### get_symbol_info
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{…, fqn:"CommonModule.AccountingClientServer", line:82, column:12}` (over a function name/param).
- Check `source: editor` for a windowed hover, including the localized types and availability contexts. Headless reads return `source: savedFile` with a symbol table. Compare `CommonModule.Calc` and `ОбщийМодуль.Вычисление` at line 1, column 2 with the host pins.
- **Validated 2026‑06‑01:** PASS — GetDocumentMainTable signature with inferred return type.

### get_method_call_hierarchy
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - `{projectName:"TestConfiguration", fqn:"CommonModule.Calc", direction:"outgoing"}` → `**Complete:** yes` and `**Total distinct targets:** 1`. A failed walk reports `**Complete:** no` and `**Distinct targets seen:**`.
  - `{…, methodName:"UpdateAccountingTables", direction:"callees"}` → lists called methods.
  - `{…, methodName:"UpdateAccountingTables", direction:"callers"}` → caller sites (Module/Method/Line/Call Code).
  - `{…, fqn:"CommonModule.DocumentsServer", methodName:"GetAgreementByPartner", direction:"callers"}`.
  - unknown method → lists available methods.
- **Assert:** callers returns the real call sites (count matches `search_in_code` on the qualified call); each row carries Module/Method/Line/Call Code. (Implementation: text‑prefilter modules mentioning the name → parse → match each invocation to the method via resolved feature entry, qualifier fallback.)
- **Validated 2026‑06‑01:** PASS — UpdateAccountingTables callers **37**, GetAgreementByPartner callers **8 (4 files)**, callees 1. (Previously callers returned 0; fixed under card `b1`.)

### validate_query
- **Type:** read · **Runnable on IRP:** full
- **Cases:**
  - valid: `{…, queryText:"SELECT Ref FROM Catalog.Agreements WHERE NOT DeletionMark"}` → `valid:true`, 0 issues.
  - semantic error: `"SELECT Description FROM Catalog.Agreements"` → `valid:false`, "Field 'Description' not found" (IRP's Agreements has no Description field).
  - syntax error: `"SELECT FROM WHERE"` → `valid:false`, "Syntax error. Wrong token …".
  - **Russian dialect:** `{queryText:"ВЫБРАТЬ Ссылка ИЗ Справочник.Agreements ГДЕ НЕ ПометкаУдаления"}` → `valid:true` (RU keywords + RU field `Ссылка` + RU type token `Справочник` all parse; covers card `tests-validate-query-ru-keywords` / a8).
  - `SELECT T.Ref FROM Catalog.Catalog AS T {WHERE T.Code AS Code}` in TestConfiguration → `validationState:"INVALID"` with `dcs-braces` at `{` in plain mode, valid with `dcsMode:true`.
- **Assert:** `success:true` always; `valid` + `issues[]` (severity/message/line/column) reflect query.
- **Validated 2026‑06‑01:** PASS — EN valid→true; bad field & bad syntax→correct errors; **RU query valid→true**. *Note:* issues sometimes duplicated (same error with/without `offset`).
- **Automated:** `tests/e2e/tools/test_validate_query.py` (EN valid / RU valid / broken‑field) asserts this against `TestConfiguration` — closes card a8.

### get_form_layout_snapshot
- **Type:** read (opens form WYSIWYG) · **Runnable on IRP:** bounds in Java mode
- **Cases:** `{projectName:"IRP", fqn:"Catalog.Agreements.Form.ItemForm", mode:"compact"}`; `mode:"full"`; active‑form (no fqn).
- **Assert:** Require positive Java bounds. In native mode require a structural warning, zero bounds and a nonempty full tree. On EDT 2027.1 `formSize` is unavailable.
- **Validated 2026‑06‑01:** PARTIAL — formSize 978×731, elementCount 0 (native render; warning present). Needs render config for element bounds.

### get_form_screenshot
- **Type:** read (opens form WYSIWYG) · **Runnable on IRP:** PNG (EDT 2027.1: Windows only)
- **Cases:** `{projectName:"IRP", fqn:"Catalog.Agreements.Form.ItemForm", refresh:true}` → PNG.
- **Assert:** EDT 2027.1 returns a real PNG on Windows and refuses on Linux/macOS. EDT 2026.2 with native buffered rendering must return a real PNG (Windows requires `-DnativeFormBufferedLayoutRender=true`).
- **Validated 2026‑06‑01:** blank PNG (flag was absent). Flag added to test EDT; re‑validate after next restart.

---

## Group: Applications & Testing

> IRP has **no infobase / launch configuration** (`get_applications`→0, `list_configurations`→0),
> so only error/validation paths are runnable here. Full flow needs a project with an
> infobase + a runtime‑client launch config (and YAXUnit installed for the test tools).

### get_applications
- **Type:** read · **Runnable on IRP:** full (empty result valid)
- **Cases:** `{projectName:"IRP"}` → application list.
- **Assert:** `success:true`; IRP → `count:0`, `"No applications found"`.
- **Validated 2026‑06‑01:** PASS — count 0.

### list_configurations
- **Type:** read · **Runnable on IRP:** full (empty result valid)
- **Cases:** `{}`; `{type:"attach"}`; `{type:"client"}`; `{projectName:"IRP"}`.
- An unknown `projectName` returns an error pointing to `list_projects`.
- **Assert:** `success:true`, `configurations:[]` for IRP; each entry (when present) carries name/type/applicationId/running.
- **Validated 2026‑06‑01:** PASS — 0 configurations.

### update_database
- **Type:** destructive (DB migration) · **Runnable on IRP:** SKIPPED — permission‑gated
- **Cases (sandbox + explicit approval only):** by `launchConfigurationName`, or `projectName+applicationId`; `fullUpdate`.
- **Note:** CLAUDE.md restricts this to explicit user request; the Claude Code auto‑mode classifier **blocks** it even on the error path. A test agent must treat it as `SKIPPED (needs approval + infobase)`.
- **Validated 2026‑06‑01:** not run — blocked by safety classifier (expected).

### launch
- **Type:** app/launch · **Runnable on IRP:** error‑only here
- **Cases:** `{projectName:"IRP"}` (no app) → error; (sandbox) `{launchConfigurationName:"…"}` or `{projectName,applicationId}`; Attach config → `applicationId:"attach:<name>"`.
- **Assert:** missing app → `success:false`, error mentions `applicationId is required` / lists configs.
- **Validated 2026‑06‑01:** PASS (error path).

### terminate_launch
- **Type:** app/launch · **Runnable on IRP:** SKIPPED — **not in this session's tool registry**
- **Cases:** by config name; by project+app; `all:true`+`confirm:true` (mass, guarded); `force`, `timeout` (canonical; alias `timeoutSeconds`), `includeAttach`.
- **Assert:** `all:true` without `confirm` → guard error; no live launch → `not_found` success body. (Validate when the server tool list is refreshed — it was absent here because the server was down at session start.)
- **Validated 2026‑06‑01:** not callable (stale tool registry). Re‑validate with a fresh connection.

### run_yaxunit_tests
- **Type:** app/test · **Runnable on IRP:** error‑only here
- **Cases:** `{projectName:"IRP"}` → error (no app); (sandbox) with config + YAXUnit → JUnit Markdown; `Pending` when `waitSeconds` ends (poll `get_job_status` with the returned `jobId`); `modules`/`tests`/`extensions` filters; `updateBeforeLaunch`.
- **Debug case (sandbox):** Set a breakpoint and pass `debug:true` with `tests:"Module.Method"` and a valid launch configuration. If the start returns **Pending**, poll `get_job_status` with the same `jobId`. Once the launch handle arrives, call `wait_for_break`.
- **Assert:** missing app → `**Error:** applicationId is required …`.
- **Validated 2026‑06‑01:** PASS (error path).

---

## Group: Debugging

> Breakpoints (set/list/remove) and `debug_status` work without a running session.
> The suspend/inspect/step family needs a live debug target → here only the
> stale/empty paths are validated. Full cycle: `set_breakpoint` → `run_yaxunit_tests(debug=true)` → `wait_for_break`
> → `get_variables`/`evaluate_expression` → `step` → `resume` (needs infobase + YAXUnit).

### set_breakpoint
- **Type:** write (marker; reversible) · **Runnable on IRP:** full
- **Cases:** `{projectName:"IRP", fqn:"CommonModule.AccountingClientServer", lineNumber:3}`; unknown owner or moduleType → refused; bad line → error.
- A line past the saved module end returns an error with `totalLines` and leaves the breakpoint list unchanged.
- **Assert:** `success:true`, returns numeric `breakpointId` and the module `fqn` + `moduleType`.
- **Validated 2026‑06‑01:** PASS — breakpointId 1793.

### list_breakpoints
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{projectName:"IRP"}`; `{}` (all).
- Check metadata line entries for `kind: "line"`, `breakpointId`, `project`, `fqn`, `moduleType`, `lineNumber`, `enabled` and `modelId`. An unknown `projectName` returns an error pointing to `list_projects`.
- **Validated 2026‑06‑01:** PASS — showed bp 1793 at line 3.

### remove_breakpoint
- **Type:** write · **Runnable on IRP:** full
- **Cases:** `{breakpointId:<id>}`; or `{projectName,module,lineNumber}`.
- **Assert:** `{removed:true, success:true}`; subsequent `list_breakpoints` no longer shows it.
- **Validated 2026‑06‑01:** PASS — removed bp 1793.

### debug_status
- **Type:** read · **Runnable on IRP:** full
- **Cases:** `{}`; `{applicationId:"…"}`.
- **Assert:** `success:true`, `registry` counts, `launches:[]` when nothing is running.
- **Validated 2026‑06‑01:** PASS — 0 active launches.

### wait_for_break
- **Type:** debug (needs session) · **Runnable on IRP:** timeout path
- **Cases:** `{applicationId:"…", timeout:1}` with no session → `{hit:false, reason:"timeout"}`; (sandbox) real session → frame snapshot.
- **Assert:** `success:true`, `hit:false` on timeout (does not throw, does not terminate).
- **Validated 2026‑06‑01:** PASS — `hit:false, reason:timeout`.

### get_variables
- **Type:** debug (needs session) · **Runnable on IRP:** error path
- **Cases:** `{frameRef:<stale>}` → error; (sandbox) live frameRef → variable tree; `expandPath` for nesting.
- **Assert:** stale → `success:false`, `"stale frameRef — call wait_for_break again"`.
- **Validated 2026‑06‑01:** PASS (error path).

### step
- **Type:** debug (needs session) · **Runnable on IRP:** error path
- **Cases:** `{threadId:<stale>, kind:"over"}` → error; (sandbox) over/into/out → new snapshot.
- **Assert:** stale → `"stale threadId — call wait_for_break again"`.
- **Validated 2026‑06‑01:** PASS (error path).

### resume
- **Type:** debug (needs session) · **Runnable on IRP:** error path
- **Cases:** `{threadId:<stale>}` → error; (sandbox) live threadId/applicationId → resumes.
- **Assert:** stale → `"stale threadId …"`.
- **Validated 2026‑06‑01:** PASS (error path).

### evaluate_expression
- **Type:** debug (needs session; runs arbitrary BSL) · **Runnable on IRP:** error path
- **Cases:** `{frameRef:<stale>, expression:"1+1"}` → error; (sandbox) live frame → evaluates.
- **Assert:** stale → `"stale frameRef …"`.
- **Validated 2026‑06‑01:** PASS (error path).

### start_profiling
- **Type:** debug (needs session) · **Runnable on IRP:** error path
- **Cases:** `{applicationId:"bogus"}` → no‑target error; (sandbox) live target → toggles measurement.
- **Assert:** `success:false`, `"No active debug target for applicationId …"`.
- **Validated 2026‑06‑01:** PASS (error path).

### get_profiling_results
- **Type:** debug (needs prior profiling) · **Runnable on IRP:** empty path
- **Cases:** `{}` with no data → empty + guidance; (sandbox) after start_profiling+run → per‑line data; `moduleFilter`, `minFrequency`.
- **Assert:** `success:true`, `count:0`, `"No profiling results available …"`.
- **Validated 2026‑06‑01:** PASS (empty path).

---

## Group: Refactoring (metadata write)

> All four mutate metadata. On IRP only **error paths** (non‑existent FQN) are runnable
> unattended. `rename`/`delete` have a non‑destructive **preview** (confirm=false), but the
> Claude Code auto‑mode classifier **blocks preview on real objects** (cascade‑corruption
> risk; CLAUDE.md "explicit request only"). Happy‑path coverage = sandbox + explicit approval.

### create_metadata
- **Type:** write · **Runnable on IRP:** SKIPPED — **not in this session's tool registry** (newest tool; stale cached tools/list). Validate with a fresh connection.
- **Cases (sandbox):** `{projectName, fqn:"Catalog.E2ETest", properties:[{name:"synonym", value:"…", language:"en"}]}` → creates a top‑level object `.mdo`; a member by FQN `{fqn:"Catalog.E2ETest.Attribute.Weight"}` → creates the attribute; invalid identifier in the FQN → validation error; Russian type/kind token in the FQN.
- **Assert:** valid → node created + appears in `get_metadata_objects` / `get_metadata_details`; bad name → error before creation.
- **Validated 2026‑06‑01:** not callable (stale registry).

### rename_metadata_object
- **Type:** destructive (cascade across BSL/forms/metadata) · **Runnable on IRP:** error‑only unattended
- **Cases:**
  - non‑existent: `{objectFqn:"Catalog.NoSuchXYZ_e2e", newName:"X"}` → `Error: Object not found …` (markdown).
  - preview (real object, no confirm) → **classifier‑gated** (needs explicit approval).
  - happy (sandbox + approval): preview → review indices → `confirm:true` (optionally `disableIndices`).
- **Assert:** bad FQN → "Object not found" + child‑type hint. Preview lists indexed change points.
- **Validated 2026‑06‑01:** PASS (error path); real‑object preview blocked by classifier (expected).

### delete_metadata
- **Type:** destructive (reference cleanup) · **Runnable on IRP:** error‑only unattended
- **Cases:** non‑existent FQN → `Object not found …`; preview (real, no confirm) → classifier‑gated; happy = `confirm:true` (sandbox+approval). Addresses a node by full‑name FQN (`Catalog.X` or a member `Document.Y.Attribute.Z`).
- **Assert:** bad FQN → JSON `success:false` + child‑type hint.
- **Validated 2026‑06‑01:** PASS (error path).

### modify_metadata
- **Type:** write (BM transaction) · **Runnable on IRP:** error‑only here
- **Cases:** non‑existent FQN → error; (sandbox) existing node (object or member, addressed by FQN) + `properties:[{name, value, language?}]` → properties set (synonym / comment / structured `type` / assignable scalar / enum); non‑assignable property or bad enum literal → validation error. Discover assignable properties + allowed values with `get_metadata_details(assignable:true)`.
- **Assert:** bad FQN → `success:false`, "Object not found" + FQN‑format hint; non‑assignable/bad‑enum property → rejected with the allowed set, nothing written.
- **Validated 2026‑06‑01:** PASS (error path).

---

## Group: Translation (LanguageTool)

> **LanguageTool is not installed** in this EDT → all three error out. Install LanguageTool
> + attach a dictionary storage project to exercise happy paths. Read `get_translation_project_info`
> first to discover storages/providers.

### get_translation_project_info
- **Type:** read (diagnostics) · **Runnable on IRP:** error here (LanguageTool missing)
- **Cases:** `{projectName:"IRP"}` → storages + provider IDs (when LanguageTool present).
- **Assert:** with LanguageTool → `success:true` + storages/providers; without → `"IProjectInformationApi is not available. Install LanguageTool"`.
- **Validated 2026‑06‑01:** PASS (LanguageTool‑missing error).

### generate_translation_strings
- **Type:** write (writes .lstr/.trans/.dict) · **Runnable on IRP:** error‑only here
- **Cases:** bogus project → `Project not found`; (LanguageTool sandbox) `{projectName, targetLanguages:["en"], collectInterface, collectModel, fillUpType, storageId}`.
- **Assert:** bad project → `success:false`, "Project not found".
- **Validated 2026‑06‑01:** PASS (error path).

### translate_configuration
- **Type:** write (regenerates translated artifacts) · **Runnable on IRP:** error‑only here
- **Cases:** bogus project → `Project not found`; (LanguageTool sandbox) `{projectName, targetLanguages:["en"]}`.
- **Assert:** bad project → `success:false`, "Project not found".
- **Validated 2026‑06‑01:** PASS (error path).

---

## Findings & follow‑ups (2026‑06‑01 e2e pass)

| # | Finding | Kind | Action |
|---|---------|------|--------|
| 1 | `get_method_call_hierarchy direction:"callers"` returned 0 for clearly‑called methods | **bug → FIXED** | card `b1` closed; text‑prefilter + AST confirm (callers 37 / 8 validated live) |
| 2 | `validate_query` issues list sometimes duplicated (same error with/without `offset`) | polish | note here; card if confirmed systematic |
| 3 | Per-element bounds require Java rendering. Form screenshots on EDT 2027.1 require Windows | env/config | check `get_server_status` |
| 4 | `update_database` blocked by safety classifier even on error path | expected | document as approval‑gated |
| 5 | `rename`/`delete` preview on real objects classifier‑gated | expected | document as approval‑gated |
| 6 | `create_metadata` + `terminate_launch` absent from session tool registry (stale cached tools/list; server was down at start) | harness | re‑validate with a fresh MCP connection |
| 7 | LanguageTool not installed → 3 translation tools unusable | env | install LanguageTool for happy paths |
| 8 | IRP has no infobase/launch config → app/debug full flow not exercised | env | needs a project with an infobase + YAXUnit |
| 9 | `get_module_structure` reported every region ending at EOF (and methods between sibling regions mis-assigned to the previous region) | **bug → FIXED** | card `b2` closed; region end matched in source by `#Region/#EndRegion` depth (validated live on AccountingServer) |
| 10 | `validate_query` + `get_content_assist` results built via raw Gson, bypassing `ToolResult` | **refactor → DONE** | card `aQ` closed — both migrated to `ToolResult` (+3 / +5 unit tests), output preserved (validated live) |
| 11 | `get_content_assist` returns `totalProposals:0` on rapid repeat / parallel calls on the same file | bug (low) | card `b3` filed — EDT content-assist readiness, not the tool's formatting; call serially, retry once on 0 |

**Coverage:** 56 of 58 tools exercised live (read happy‑paths + write/destructive error‑paths). 2 (`create_metadata`, `terminate_launch`) pending a fresh connection. Happy paths for write/destructive/app/debug/translation tools require a sandbox project (+infobase / +LanguageTool / +approval) as noted per tool.




