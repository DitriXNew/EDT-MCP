---
name: edt-mcp-new-tool
description: Canonical, battle-tested checklist for adding a new MCP tool to the EDT-MCP plugin the right way — the IMcpTool surface, shared resolvers, schema, registration, MANIFEST, the two MANDATORY test ratchets (unit + e2e), the golden snapshot, README, and live validation. Use when adding, removing or renaming a tool or retiring an alias.
---

# EDT-MCP — adding a new MCP tool (canonical)

The procedure that actually compiles, passes every ratchet, and validates live. It tracks the real current API — **verify each class/method before use** (`grep`/Read, don't invent). Companion skills: `edt-mcp-architecture` (where things live), `edt-mcp-tool-conventions` (naming/errors/output), `edt-mcp-tool-descriptions` (description and parameter prose), `edt-mcp-bilingual` (ru/en), `edt-mcp-e2e-testing` (e2e suite), `edt-mcp-build-test` (build).

> A new tool touches MANY places. Miss one and either a ratchet goes red (unit-coverage, e2e-coverage, tool-contract, golden) or the live `tools/list` drifts. Walk the whole list.

## Steps

1. **Class** in `tools/impl/XxxTool.java`: `implements IMcpTool` (read/action) or **`extends AbstractMetadataWriteTool`** for a tool that MUTATES the model — the base runs `executeOnUiThread(params)` on SWT in a windowed host and on the caller in a headless host, gives `resolveProjectAndConfig(projectName)` + `unwrapCauseMessage(e)` + default `getResponseType()=JSON`. `tools/impl/` holds the tool only (utilities/bases → `utils/`, `tools/base/`); `ToolImplementationPackageRatchetTest` checks every production top-level class there, including subpackages and unregistered classes, and accepts inherited `IMcpTool` implementations. Declare `public static final String NAME = "xxx";` (snake_case: `get_`/`list_`/`create_`/`adopt_`…). A name without an underscore also goes into `SINGLE_WORD_TOOL_NAMES` in `docs/validate_agent_skills.py`.

2. **IMcpTool surface**:
   - `getName()` → `NAME`.
   - `getDescription()` — short, for the AI client (what it does + when); size it per `edt-mcp-tool-descriptions` (the `tools/list` budget is shared). A closing pointer `"… Full parameters and examples: call get_tool_guide('<name>')."` is optional; no test requires it.
   - `getInputSchema()` via `JsonSchemaBuilder.object().stringProperty(name, desc[, required]).integerProperty(...).enumProperty(name, desc, "a","b").objectArrayProperty(...).build()`. **Required is the boolean 3rd argument of a property; there is NO `.required(...)` method.** Parameter names are **lowerCamelCase** (`ToolContractConsistencyTest` fails snake_case; it also forbids `oneOf`/`anyOf`/`allOf` at the schema root and requires a `type` and a non-empty `description` on every property). Canonical: `projectName`, `fqn`, a module as `fqn` + `moduleType` through `ModuleAddressSchema`, `limit`/`offset` (see `edt-mcp-tool-conventions`).
   - `InputSchemaCompactor` strips parameter descriptions from `tools/list` unless the parameter is in its `KEEP` list (ratchet: `InputSchemaCompactorRiskTest`); a fact the agent must see on the wire goes in the tool description or in `KEEP` with its reason.
   - `getOutputSchema()` — JSON tools declare their result keys in a permissive object success envelope (`BuiltInToolOutputSchemaTest`), requiring only keys shared by every result mode (text and module validation have different envelopes); non-JSON tools leave it absent. Exercise each success shape through `harness.call()`, which validates the structured payload against the advertised schema.
   - **Guide** — full how-to (parameters, examples, gotchas, how to revert), served on-demand through the guide-resource channel. Do NOT override `getGuide()`: the default loads the bundled Markdown `guides/<name>.md` via `GuideLoader`. Author the guide as that file (one per tool); the body is the `## Guide` section (the renderer adds the `# <name>` H1, description and the `## Parameters` table itself, so use `## Parameter details` for param prose). `GuideCoverageTest` fails the build if a registered tool has no guide; `ToolGuideConsistencyTest` fails it if an `inputSchema` property name does not appear as a whole word in `guides/<name>.md`. Override `getGuide()` only for a guide that must be computed at runtime.
   - `getResponseType()` — TEXT/JSON/MARKDOWN/YAML/IMAGE (may be omitted when extending AbstractMetadataWriteTool → JSON).
   - **Every parameter read in execute() must be in the schema, and vice versa.**

3. **execute / executeOnUiThread**:
   - Arguments — `JsonUtils.extractStringArgument/extractIntArgument/extractBooleanArgument` and `JsonArrayArguments.extractObjectArray`; required ones — `JsonUtils.requireArguments(params, "projectName", "fqn")` (returns a ready error-JSON or null).
   - Project/configuration — `ProjectContext.of(name)` (utils) or `resolveProjectAndConfig(name)` (write base). NOT `ResourcesPlugin.getWorkspace()…` by hand.
   - Source ratchets that fail the build:
     - `ProjectContextAdoptionRatchetTest` — project resolution goes through `ProjectContext`;
     - `BmModelResolverAdoptionRatchetTest` — BM models come from `BmModelResolver.resolve(project)`, not `.getModel(...)`;
     - `LocaleCaseConversionRatchetTest` — `toLowerCase`/`toUpperCase` take `Locale.ROOT`;
     - `ResourceScanDuplicationRatchetTest` — a workspace text scan uses `utils/ResourceTextSearch`, not a new resource visitor;
     - `BareErrorStringRatchetTest` — no bare `"Error: …"` string reaches the result.
   - **Model only inside a transaction boundary**: reads via `BmTransactions.read`, writes via `BmTransactions.write`. Submit export with `forceExportToDisk(project, [topObjectFqn, configurationFqn])` (member → parent top; include Configuration when its collection changes). Reuse `WriteScope` + `WriteExportBarrier` off SWT and outside the transaction; the write base already does this. Test observed output, not just submission, and preserve `mutationCommitted` on post-commit errors.
   - Metadata resolution by FQN — use `MetadataTypeUtils.normalizeFqn/findObject`, `MetadataNodeResolver.resolveExisting` / `resolveForCreate`, `FormStructureReader.resolveMdForm` (`Type.Name.Form.FormName` or `CommonForm.Name`). Canonicalize echoes/refusals with `toCanonicalEnglishFqn`; keep programmatic Names. Synonyms use language codes.
   - EDT services: typed via `EdtAccess.projects()` or `EdtAccess.editors()` or `ServiceAccess.get(IFoo.class)` for a wired service (binding `.toService()`) — and **add the package to MANIFEST Import-Package** (step 5).
   - **Errors ONLY via `ToolResult.error(msg).toJson()`** (no exceptions escaping the tool, no bare `"Error: …"`). Success — `ToolResult.success().put(k, v)….toJson()`. An error must be actionable (name the bad value + how to fix / sibling tool).
   - **"Did not start"** — an operation EDT did not begin is worded by the owner, not by the tool: `String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, what, why) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE` (`NOTHING_RAN` alone where repeating the same call meets the same answer), with no `EXCLUDED` row. Only a step inside an operation that may already have changed something (`"restoring the previous base project did not start"`) keeps the tool's own words, as a phrase of `AgentTextOwnersTest.EXCLUDED` with the reason `TOOL_STEP`; the guard reports it until then. Never reword whether the call ran or when to repeat it — append `NOTHING_RAN_RETRY_IS_SAFE`, `OUTCOME_UNKNOWN_SEE_HISTORY` or `AgentTexts.retrySameCallIn(...)` / `askUserThenRetry(...)`.

4. **Registration** — in the matching `tools/registry/*ToolCatalogue` section called by `BuiltInToolRegistrar`: `import …impl.XxxTool;` + `catalogue.add(new XxxTool());` (next to siblings). Then place the tool in its **`ToolGroup`** (`preferences/ToolGroup.java`) and its toolset (`Toolsets.java`) — `ToolGroupCoverageTest` fails a tool that is in no group (or in more than one), and the toolset ratchets fail one without a toolset. `ToolPresetReadOnlyPolicyTest` requires every tool without a `readOnlyHint` to be disabled in the read-only presets: put a writer in a group those presets disable, or in `ToolPreset.ReadOnlyPolicy.READ_ONLY_EXCLUDED_BY_NAME`. A writer added to a group those presets disable also needs a registered preset migration (`ToolSettingsServiceTest` names it).
   - **Annotations** — `protocol/jsonrpc/ToolAnnotationClassifier` sets `readOnlyHint` from the `get_`/`list_`/`read_`/`search_`/`find_`/`validate_` prefix. An irreversible tool goes in its `DESTRUCTIVE_TOOLS`, a read without such a prefix in `READ_ONLY_TOOLS`.
   - **Host capability** — classify the tool in `tools/HostToolCapabilities` as `HEADLESS`, `HEADLESS_DEGRADED` or `WINDOWED_ONLY`, with a reason. `bootstrap-build/BootstrapBuild.java` calls `HostToolCapabilities.requireEntry` during `process-classes`, so an unclassified tool fails even a `--skip-tests` build; `HostToolCapabilitiesTest` checks the inventory against the registry.

5. **MANIFEST.MF Import-Package** — add each NEW imported `com._1c.g5.*` package (e.g. `com._1c.g5.v8.dt.md.extension.adopt`). A miss is a runtime `ClassNotFound`, not a compile error.

6. **Unit test — MANDATORY** (`mcp/tests/.../tools/impl/XxxToolTest.java`). `BuiltInToolTestCoverageTest` fails the build if a registered tool has no `XxxToolTest`. Contract (no live runtime): NAME, `getResponseType()`, schema contains every parameter, the required array is correct (and excludes optional ones), output-schema keys. Deeper behaviour is e2e.

7. **e2e test — MANDATORY** (`tests/e2e/tools/test_<tool>.py`). The e2e coverage ratchet fails if a tool in `tools/list` has none. Read `edt-mcp-e2e-testing`. happy + negative + error-quality; anti-cheat ("would the test fail if the tool were broken?"). Writers belong in `MODEL_MUTATION_TOOLS` in `tests/e2e/harness.py`; register any read-only mode exemption in `_is_read_only_model_action`. Exercise real mutations, assert disk structure before model read-back, and restore extension fixtures with the shared helper in `finally`. `WriteScopeInventoryTest`, `ToolsetsTest` and `ToolGroupTest` must pass.

8. **Golden** — a new tool changes `tools/list`; regenerate and commit: `EDT_MCP_UPDATE_GOLDEN=1 python tests/e2e/run_all.py --project TestConfiguration --filter test_tools_list_matches_committed_golden_snapshot`, then `git add tests/e2e/tools_list.golden.json`.

9. **README + tool docs** — keep README's toolset summary compact; update preference-group membership in `docs/tool-management.md` and write the usage overview in `docs/tool-overviews.md` with the target, defaults and required gates. The generator preserves these overviews while refreshing detailed index membership, counts and links; it leaves README unchanged. Tool counts live only in the generated indexes and are checked by `ToolDocsRatchetTest`; nobody updates counts in `docs/tool-management.md`. Generate `docs/tools/<name>.md` and its index entry (`edt-mcp-ready-to-deploy` step 6); `ToolDocsRatchetTest` and `docs/validate_agent_skills.py` require them. Put longer feature articles under `docs/` and link them from README's Documentation section.

10. **Full contour** (don't say "done" without it): `bash source/compile.sh --skip-tests` + the new `XxxToolTest` and the ratchets above by `-Dtest=` (CI runs the full suite) → review the diff with `edt-mcp-code-review` → redeploy to the dev EDT copy (`edt-redeploy.ps1`; the signal is the log line `MCP server UP on 8765`) → **live validation** against `:8765` → commit. A freshly deployed tool is NOT in this session's MCP deferred list — to check it live, call it through the e2e harness client (`python` → `harness.initialize(); harness.call("<name>", {...})`) or `Invoke-RestMethod`, not the tool's MCP wrapper. See `edt-mcp-build-test` and the dev-loop memory.

## Removing a tool or retiring an alias

Remove the registration and implementation together. Check the host capability inventory, presets, groups, toolsets, annotations, guides, generated docs, golden snapshot and both test suites. Keep coverage of the surviving operation on its canonical tool. Search the business-project skills, Claude references and hooks for the retired name. Where a mode replaces a tool, document its parameters and terminal result on the canonical page. Run `python docs/validate_agent_skills.py` after regenerating the indexes and check relative links under `.claude/` separately.

## Gotchas
- **`((IBmObject)x).bmGetFqn()` is valid ONLY on a TOP object** — for export use `bmGetTopObject().bmGetFqn()`; for a member echo canonicalize its addressed FQN instead of calling `bmGetFqn()` on the member. Collection echoes use `MetadataOrdering.collectionAddress`; a collection FQN is not a file-owner FQN.
- Use the write base for host-specific dispatch and BM transactions for model access. Classify tools requiring a workbench as `WINDOWED_ONLY`.
- `forceExportToDisk` wants the TOP FQN; a member change exports the parent top + (for a new top) the `Configuration` FQN.
- Escape Cyrillic with `\uXXXX` in regexes only. Keep real 1C/BSL/type/name data as Cyrillic in other strings and comments; surface prose is English only.

## Readiness checklist
- [ ] Class in `tools/impl/`, NAME snake_case, parameters lowerCamelCase, every parameter in the schema
- [ ] description sized per `edt-mcp-tool-descriptions`; `guides/<name>.md` authored and names every parameter; getOutputSchema present
- [ ] In one `ToolGroup` + toolset; read-only presets disable it if it writes; annotation classified; `HostToolCapabilities` entry with a reason
- [ ] Shared resolvers + `ToolResult.error`; model only in a tx boundary; persist (forceExport) if a write
- [ ] Registered in one domain `*ToolCatalogue` called by `BuiltInToolRegistrar`. New packages in MANIFEST Import-Package
- [ ] `XxxToolTest` (unit ratchet) + `test_<tool>.py` (e2e ratchet)
- [ ] Golden regenerated; compact README toolset summary, preference-group membership, usage overviews and generated tool pages/indexes updated (step 9); counts generated and ratcheted
- [ ] `compile.sh` green → Opus review → redeploy → live validation → commit
