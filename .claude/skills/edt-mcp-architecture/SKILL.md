---
name: edt-mcp-architecture
description: Map of the EDT-MCP plugin's target architecture — where the shared helpers live, the layering rules, and the canonical way to do project/metadata/code resolution. Use when starting work in this plugin, deciding where new code belongs, or before adding/refactoring an MCP tool.
---

# EDT-MCP — target architecture

A 1C:EDT plugin with an MCP server. Use the current domain owners below when tracing an operation from its MCP entry point to the platform.

## Package layout

Root: `mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server`

| Package | Holds | Rule |
|---|---|---|
| `tools/impl/` | one class per MCP tool (`implements IMcpTool`) | **registered tools only**; no utilities/bases here |
| `tools/` | `IMcpTool`, `McpToolRegistry` | the contract and the registry |
| `tools/registry/` | `BuiltInToolRegistrar` and domain `*ToolCatalogue` classes | append each domain to one list, bind the live `ToolPolicy` and publish once |
| `tools/base/` | `AbstractMetadataWriteTool`, `AbstractMetadataCloneTool` and `MetadataBatchRunner` | shared tool plumbing |
| `tools/<domain>/` | services behind a tool: `git/`, `rename/`, `symbol/`, `form/`, `doc/` | domain logic; the tool stays thin |
| `tools/metadata/` | metadata formatters and `write/` services | keep the schema and entry point in the tool |
| `utils/` | shared helpers, including `WriteScope`, `WriteExportBarrier`, `MetadataReferenceService` | keep independent of tool implementations and UI |
| `host/` | host kind, lifetime, logging and thread factories | keep the bootstrap thread factory independent of Eclipse |
| `settings/` | shared keys and `ToolPolicy` | the preference UI implements policy outside the registry |
| `navigator/` | shared selection and folder contracts | neither feature depends on its sibling |
| `protocol/` | MCP/JSON-RPC layer: `ToolResult`, `JsonUtils`, `JsonSchemaBuilder` | response/schema assembly |
| `dispatch/` | `McpProtocolHandler`, guided workflows | dispatch calls and assemble responses above the wire types |
| `skills/` | `SkillCatalogue`: the bundled `SKILL.md` files, their covered tools and the guide/error pointers | the one reader of `skills/`; the dispatcher, the guide renderer and the preference tab use it |
| `execution/` | call state, cancellation, queueing and delivery | share one lifecycle across transports |
| `ipc/` | Java 17 bootstrap, framing, private registry, handshake and Windows GUI starter | no Eclipse/OSGi dependency in the embedded runtime |
| `transport/` | HTTP handlers, plugin-side IPC listener and bootstrap extraction | use the shared `McpProtocolHandler`; IPC failure must not stop HTTP |
| `tags/`, `groups/` | two Navigator features | keep independent and use shared `navigator/` contracts |
| Root package | `Activator`, `EdtServices`, `McpServer` | compose the plugin, service trackers and server lifecycle here. Other packages consume narrow contracts |

## Canonical shared APIs (use, don't duplicate)

> Verify the exact method name before calling (`grep`/Read).

- **Project resolution** → `ProjectContext.of(projectName)` (`.exists()`, `.project()`, `.notFoundMessage(name)`); its `resolveConfiguration()` / `resolveMetadataRoot()` return a `ConfigurationResult` whose `.scope()` is the `MetadataScope` for the scope overloads of `MetadataNodeResolver` and `FormStructureReader`. Do not repeat `ResourcesPlugin.getWorkspace()...` by hand. (Metadata write tools get project+config via `AbstractMetadataWriteTool.resolveProjectAndConfig`.)
- **BM model access** → get a project's `IBmModel` via `BmModelResolver.resolve(project)`; it reports an unregistered model instead of passing null into a transaction (`BmModelResolverAdoptionRatchetTest` enforces it). Then `BmTransactions.read(model, name, op)` / `write(model, name, op)`. Submit disk export via `BmTransactions.forceExportToDisk(project, [topFqn, configFqn])`; submission alone does not confirm persistence. Reuse `utils/WriteExportBarrier` with `WriteScope` after leaving SWT and the BM transaction; metadata writes and `dcs` share its bounded drain.
- **BSL modules** → `BslModuleFiles` resolves paths, `BslModuleText` reads source and handles the byte order mark, and `BslModuleModels` loads the EDT model. Use `BslSourceLocations` for AST offsets, `BslMethodDescription` for method lookup and signatures, and `BslModuleUtils` for text spans and declaration checks.
- **BSL index before a cascade** → a tool that lets EDT plan a rename or a delete runs `BslIndexBuild.beforeCascade` first, under one `BslIndexBuild.cascadeCall()` that ends on every exit of the call: EDT's planning makes Eclipse skip the next automatic build. An empty build queue does not prove that the index is current.
- **Tool parameters** → `JsonUtils.extractStringArgument/extractIntArgument/extractBooleanArgument` and `JsonArrayArguments.extractObjectArray` + `JsonUtils.requireArguments(params, ...)`. Don't parse the `Map` by hand. (There is no `ToolParams` class.)
- **Canonical key names** → `McpKeys` (`protocol/McpKeys.java`) for the param/result keys shared across many tools: `PROJECT_NAME`, `APPLICATION_ID`, `MODULE_PATH`, `LIMIT` (input params) and `MESSAGE`, `ACTION`, `PROJECT`, `ERROR` (result keys). Use these in `getInputSchema()`/`execute()`/result-building instead of bare `"projectName"` literals; file-specific keys stay as `private static final String` constants in the tool. (`error`/`success` are owned by `ToolResult` — only hand-built error fields outside it use `McpKeys.ERROR`.)
- **Metadata object/type resolution (bilingual)** → `MetadataTypeUtils` (`findObject`, `normalizeFqn`); an existing node/member by FQN — `MetadataNodeResolver.resolveExisting`/`resolveForCreate`; a form — `FormStructureReader.resolveMdForm`. These are the shared bilingual resolvers — don't write your own.
- **Collection order** → `MetadataOrdering` for bilingual levels, moves and insert bounds; `MetadataAutoSort.forProject` for optional V8 code style policy. Reuse its native comparator and shared notice/refusal; autosort preferences are read-only to tools. Ask the user through the notice’s EDT UI path for any manual-order setting change.
- **Address rendering** → `MetadataTypeUtils.toCanonicalEnglishFqn` for write refusals/echoes and form-structure headings. Navigator tags/groups persist EClass-token/name pairs (`CatalogAttribute.Width`); retain `EObjectFqnNavigator` for these instead of substituting `MetadataNodeResolver` kind aliases.
- **Stored queries** → `ModuleQueryExtractor` for detached saved-BSL literal extraction and module-coordinate mapping; `QueryValidationService` for the verdict in both text and module modes. DCS auto-fill belongs in `DcsQueryAutoFill`, inside the existing write transaction, not a queued designer job.
- **Platform failures** → `PlatformFailures.describe(Throwable)`; reuse its status/exception traversal, including debug exception precedence, instead of tool-local unwrapping.
- **Shared primitives for jobs and failures** → `BoundedJob` (bounded runs; `Deadline.remainingMs()`; `DeferredCleanup` when two completion paths release one guard), `Runnables.once`, `SharedRelease`, `PlatformFailures` (platform exception signatures), `Refusals.Marker` (our own refusals), `JsonNumbers.parseIntegralInt`/`parseIntegralLong` (`protocol/`). The full owner table is in the `edt-mcp-code-review` skill, §1.
- **Synonym language** → write through `MetadataLanguageUtils.resolveSynonymLanguage(...)` (built on the `resolveLanguageCode(config, explicit)` fallback chain); read through `getSynonymForLanguage(map, code)`. The synonym key is the **language code** (`getLanguageCode()`), NOT `getName()`.
- **Result/error** → `ToolResult`: `ToolResult.success().put(...)` / `ToolResult.error(...)`. Errors only via `ToolResult.error(...).toJson()`, never a bare string, never an exception escaping the tool.
- **Output schemas** → use `JsonSchemaBuilder` in `protocol/`; use `property(name, description, propertySchema)` for composed schemas such as `oneOf`, rather than adding a shape-specific builder method.
- **Application defaults** → `ApplicationSupport.getDefaultApplicationIdBounded` for the effective default; `getStoredDefaultApplicationId` for snapshots of the explicit choice. The effective getter may infer a sole application or clear a stale choice. Write defaults through `IApplicationManager.setDefaultApplication`, never preferences.
- **Infobase writes** → `InfobaseBindings.capture(manager).run(...)` for shared snapshot, operation, verification, recovery and reporting. Keep infobase writes coordinated through `InfobaseMutationCoordinator`; use `ApplicationDefaultChange` for creation rollback and explicit `setDefault` handling.
- **Standalone servers** → public `utils/StandaloneServerSupport` for WST service/application/module lookup and server operations; keep reflection out of individual tools.
- **Pagination** → the shared `Pagination` (`utils/Pagination.java`; one `limit`/`offset`, one "truncated" format).
- **Markdown tables** → the shared builder (escapes `|`/newline), not a per-tool StringBuilder.
- **Service access** → choose the narrow `EdtAccess` capability (`projects()`, `applications()`, `editors()`, `validation()` or `integration()`). Handle unavailable services. Use `ServiceAccess.get(IFoo.class)` for a wired service and declare its package in MANIFEST Import-Package. Use `host.Log` for logging, `PluginState` for host context and `execution.ServerAccess` for the current `ServerRuntime`.
- **Transport ownership** → classify history status from the complete response before capping bodies; preserve it on background completion. Clear the single interrupt slot by call identity (`clearActiveToolCall(call)`); finishing an older call must not clear a newer one, and older calls are not restored.
- **Connection state** → keep capabilities, request ids and response/notification sinks per connection. Never use a mutable last-client slot across HTTP/IPC. Never replay an invocation after disconnect. Attach is cross-platform; automatic windowed startup is Windows-only. See `docs/stdio.md`.

## Trace a write

- Keep each tool’s name, schema and description with its concrete implementation. Check the catalogue for the owning package, including `tools/compare/`, `tools/git/` and `tools/problems/`. The create, modify and delete tools inherit their pipelines from `CreateMetadataService`, `ModifyMetadataService` and `DeleteMetadataService` in `tools/metadata/write/`.
- For a batch, start with `tools/base/MetadataBatchRunner`. Follow the `MetadataBatch*` helpers for validation, preview, consent, execution and persistence. Each delegated writer applies its own step. Preserve earlier committed steps and report skipped steps after a failure.
- For properties, start with `MetadataPropertyApplier.validateAndPrepare` or `prepareForCreate` and apply the prepared changes inside the write transaction. Use `MetadataTypeBuilder` for type descriptions. Check the existing `Metadata*Preparation` and `MetadataType*` helpers before adding a conversion or rule.
- For form members, parse addresses with `FormMemberAddress`, interpret tokens with `FormKindTokens`, and resolve targets with `FormMemberLookup`. `FormElementWriter` owns the edit context, shared types and transaction callbacks. Use `FormMemberCreation` for members, `FormObjectWriter` for whole forms, `FormHandlerWriter` for bindings and `FormDataPathPlanner` for rebinds.
- For predefined data and DCS, start with `PredefinedWriter` and `DcsWriter.apply`. Follow the relevant property, settings or schema helper for the rule being changed.

## Dependency boundaries

- Don't copy project/module/BM resolution into each tool — call the shared helper.
- Don't put utilities or abstract bases in `tools/impl/` — only `IMcpTool` classes.
- Keep domain logic behind the tool, for example in `utils/MetadataReferenceService` or `tools/rename/MetadataRenameService`. Never import a root implementation into a feature package.
- Keep `tags/` and `groups/` independent in both directions. Move shared selection or folder contracts into `navigator/`.
- Run the [architecture and PMD checks](references/checks.md) when moving responsibilities. Check callers, tests, reflection and documentation for old entry points.

## Related

- Two-language (ru/en) correctness — the `edt-mcp-bilingual` skill.
- Cross-tool contract (parameter naming, errors, output) — the `edt-mcp-tool-conventions` skill.
- Adding a new tool — the `edt-mcp-new-tool` skill.
- Build and tests — the `edt-mcp-build-test` skill.
- [Architecture checks in CI](../../../docs/building.md#architecture-checks).
