# create_project

Start a new EDT configuration, extension, or external-objects project. Runs in background: an unfinished call returns a jobId - poll get_job_status, do not call again. Parameters and examples: get_tool_guide('create_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectKind | yes | string (one of: configuration, extension, externalObjects) | Kind of project to create (required): 'configuration' = standalone 1C configuration; 'extension' = configuration extension bound to a base project; 'externalObjects' = external data processors/reports project. |
| name | yes | string | Name of the new Configuration object (required). For configuration/extension: the programmatic Configuration name. For externalObjects: used as the default project name (no Configuration object exists). Must be a valid 1C identifier: starts with a letter or underscore, then letters, digits and underscores only (Cyrillic allowed). Also used as the default EDT project name if projectName is not supplied. |
| projectName | — | string | The EDT project to create (default: name; extension: <baseProjectName>.<name>). name is the Configuration's own Name inside it. |
| location | — | string | Project folder. Default: <projectName> in the workspace folder. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| version | — | string | Platform version, e.g. '8.3.27'; default: the base runtime when bound, else the latest; must match the base. REJECTED for an extension (inherited from the base). |
| externalObject | — | string | externalObjects only (REJECTED otherwise): the root to seed, 'ExternalDataProcessor.<Name>' or 'ExternalReport.<Name>' (type token English or Russian); omit for an empty project. |
| normalizeYo | — | boolean | Default true: stores 'ё' / 'Ё' as 'е' / 'Е' in the seeded externalObject root Name (never in the type token); false keeps 'ё'. |
| baseProjectName | — | string | The open BASE configuration project (see list_projects): required for extension, optional for externalObjects, REJECTED for configuration. |
| prefix | — | string | NamePrefix for the extension (extension only; REJECTED for other kinds). Default: empty string. The wizard generates a value like 'Ext1_'; pass an explicit value or omit for empty. |
| purpose | — | string (one of: Customization, AddOn, Patch) | Extension purpose (extension only; REJECTED for other kinds). Default: Customization. Customization = user adaptation; AddOn = add-on functionality; Patch = hotfix. |
| compatibilityMode | — | string | Optional extension compatibility-mode string matching a CompatibilityMode enum literal (e.g. 'Version8_3_24'); omitted or empty = the base configuration's compatibility mode, the one EDT's new-extension wizard always uses. Unknown values are rejected, and so is 8.3.13 or lower over a base above 8.3.13. Extension only; REJECTED for other kinds. |
| synonym | — | string | Human-readable synonym for the Configuration (configuration and extension only; REJECTED for externalObjects). Defaults to the 'name' value if omitted. |
| comment | — | string | Optional free-text comment set on the Configuration (configuration and extension only; REJECTED for externalObjects). |
| scriptVariant | — | string (one of: Russian, English) | configuration: the script variant and default language (default Russian); externalObjects: applied after creation (a failure there does not fail the create); extension: REJECTED (inherited from the base). |
| keepMappingToExtendedConfigurationObjectsByIDs | — | boolean | Extension only; default true. false maps newly adopted objects by name. |
| standardChecks | — | boolean | Enable 1C:Standards BSL checks for the new project (default true). Applied to all kinds only when com.e1c.v8codestyle is installed; ignored otherwise. |
| commonChecks | — | boolean | Enable common (project-level) BSL checks for the new project (default true). Applied to all kinds only when com.e1c.v8codestyle is installed; ignored otherwise. |
| waitSeconds | — | integer | Seconds this call waits before returning the job; default 20, integer 0..45; expiry does not cancel the operation |

## Guide
Creates a new 1C project in the EDT workspace. The `projectKind` parameter selects which
kind of project to create: a standalone configuration, a configuration extension bound to
a base project, or an external data processors/reports project.

## When to use

- **configuration** — create a brand-new standalone 1C configuration project. The project
  will contain an empty Configuration object with a default Language and be available
  immediately for metadata authoring via `create_metadata`.
- **extension** — create a configuration extension project bound to a base configuration.
  Use this to override metadata objects (`adopt_metadata_object`) or add BSL interceptors
  without modifying the base configuration, or to create an empty extension such as a YAXUnit
  test extension without a prebuilt `.cfe`. Deploy it with `update_database` on the base project's
  application (see Workflow). Its root is built the way EDT's own
  new-extension wizard builds it — see **Extension root** below.
- **externalObjects** — create an external data processors/reports project. The project
  may be seeded with its root `ExternalDataProcessor` / `ExternalReport` in the same call,
  after which its members are ready for authoring via `create_metadata`. Omit the root when
  creating an empty project for a later `.epf` / `.erf` import. More roots are added to the
  existing project with `create_metadata` (`fqn: 'ExternalDataProcessor.<Name>'`).

The `name` must not already exist as a workspace project (the tool rejects duplicates).

## Background job

Every refusal — a bad argument, a taken name, an unusable base project — comes from the call
itself. The create, the wait for the project to start and the steps after it run as a job:

- It ended within `waitSeconds`: the answer is the final one, as described in this guide.
- Otherwise the answer is `status: running` with `jobId`, `project`, `projectKind` and a
  `message` that names the stage. Poll `get_job_status` with the `jobId`: it delivers the same
  final answer.

`cancel_job` stops the job only before EDT's create starts; then nothing was created. After
that it answers `alreadyCommitted` and the job runs to its end. An error after that point
carries `mutationCommitted` when the project exists, otherwise `mutationOutcomeUnknown`.

While EDT creates the project, its name is taken: a second create or an import of the name is
refused and the error names the running job, and so is another project job, such as `delete_project`.

## Parameter details

### Shared parameters (all kinds)

- **projectKind** (required): `configuration`, `extension`, or `externalObjects`.
- **name** (required): the Configuration object name (for configuration/extension) or the
  default project name (for externalObjects). Must be a valid 1C identifier.
- **projectName** (optional): the EDT workspace project name. Defaults to:
  - extension: `<baseProjectName>.<name>`
  - configuration/externalObjects: `<name>`
- **location** (optional): project folder as `<root>/<path>`. Use a new or empty directory with no workspace overlap. The folder name can differ from `projectName`.
- **standardChecks** (optional, default `true`): enable 1C:Standards BSL checks. Only
  applied when `com.e1c.v8codestyle` is installed; otherwise ignored.
- **commonChecks** (optional, default `true`): enable common project-level BSL checks.
  Same condition as `standardChecks`.
- **waitSeconds** (optional, integer 0..45, default 20): how long this call waits for the
  background job before it answers with the `jobId`. It does not limit the create.

### configuration kind

- **version** (optional): platform version string, e.g. `'8.3.27'`. Default: `Version.LATEST`.
  A version this EDT has no platform support for is refused before anything is created; the
  refusal lists the supported ones.
- **synonym** (optional): human-readable synonym for the Configuration.
- **comment** (optional): free-text comment on the Configuration.
- **scriptVariant** (optional, `Russian` or `English`, default `Russian`): sets the
  Configuration scriptVariant and the default Language code (`ru`/`en`).

### extension kind

- **baseProjectName** (required): name of the base configuration project the extension
  extends. Must be an existing, open workspace project with V8ConfigurationNature.
- **prefix** (optional): NamePrefix for the extension (e.g. `MyExt_`). Defaults to empty.
- **synonym** (optional): human-readable synonym. Defaults to `name`.
- **comment** (optional): free-text comment.
- **purpose** (optional, default `Customization`): `Customization`, `AddOn`, or `Patch`.
- **compatibilityMode** (optional): a `CompatibilityMode` enum literal
  (e.g. `Version8_3_24`). Omit or pass empty for the base configuration's compatibility
  mode — what EDT's new-extension wizard always uses. A mode of 8.3.13 or lower over a base
  above 8.3.13 is refused before anything is created (EDT's adopter takes the root's
  default-roles state from the base's mode). A mode above the base's is accepted with a
  warning in `message`: the wizard never produces it, and whether the platform accepts such
  an extension was not verified.
- **version**: REJECTED — extension always inherits the version from the base configuration.
- **scriptVariant**: REJECTED — extension always inherits scriptVariant from the base.

### externalObjects kind

- **baseProjectName** (optional): existing, open configuration project supplying metadata.
- **version** (optional): defaults to the base runtime, or `Version.LATEST` without a base.
  An explicit version must match the base, as in EDT's wizard; without a base it must be one
  this EDT supports, as for a configuration.
- **externalObject** (optional): root object to seed, addressed as
  `ExternalDataProcessor.<Name>` or `ExternalReport.<Name>`. The TYPE token is resolved by
  the shared bilingual metadata resolver, so its registered Russian spellings work too, and
  is never normalized. `<Name>` is the programmatic 1C identifier, not a synonym. A bare Name
  is rejected rather than guessed. Omit this parameter to preserve an empty project for the
  import workflow.
- **normalizeYo** (optional, default `true`): normalize `ё`->`е` / `Ё`->`Е` in the seeded
  root NAME before identifier validation. `ё` in a Name is flagged by the 1C standard
  `mdo-ru-name-unallowed-letter`, so the default stores a compliant Name. Set `false` to keep
  `ё` exactly as supplied. The result names rewritten fields under `normalized`; this never
  changes the externalObject TYPE token.
- **scriptVariant** (optional, `Russian` or `English`): applied post-create via
  `IExternalObjectProjectManager.setScriptVariant`. Non-fatal on failure (see
  `scriptVariantNote` in response).
- **prefix**, **purpose**, **compatibilityMode**, **synonym**,
  **comment**: all REJECTED for this kind.

## Extension root

For existing adopted UUID links, use [set_extension_object_mapping](set_extension_object_mapping.md).

The root of a new extension is the base configuration's root ADOPTED, the way EDT's own
"New configuration extension" wizard builds it — not a fresh configuration:

- it carries the extension block with EDT's property states (`Checked` / `Extended`), and
  none of the properties only a configuration has;
- by default it keeps mapping adopted objects to the base by IDs
  (`keepMappingToExtendedConfigurationObjectsByIDs`), which is what makes
  `adopt_metadata_object` link each adopted object to its base object by ID — on a
  platform version above 8.3.14 only: at 8.3.14 or lower EDT maps adopted objects by name
  whatever the flag;
- it adopts the base's default language and inherits the base's script variant and
  compatibility mode (unless `compatibilityMode` is given);
- the two command interface files the wizard creates, `CommandInterface.cmi` and
  `MainSectionCommandInterface.cmi`, are created too (unless the create exceeds the 120 s wait
  window — see Gotchas), and looked for on disk within the same check as the root file:
  `message` names a file that was not seen on disk, and a save of them EDT did not accept
  when a file was not seen or no check could run (they do not change `state`).

`keepMappingToExtendedConfigurationObjectsByIDs` is optional, extension only, default `true`.
Set it to `false` at creation to map subsequent adoptions by name. Other project kinds reject it.
The root adopts its default language while EDT builds it; existing links are not retroactively cleared
by the flag. Use `set_extension_object_mapping` with `operation:"disable"` for those links.

Not replicated: EDT's wizard also creates a default role (named from the prefix in EDT's UI
language, e.g. `Ext1_DefaultRole`; only over a base whose compatibility mode is above
8.3.13 — the wizard's extension mode is always the base's) that gives users rights to the
extension's new objects. This tool does not create it: create the Role with `create_metadata`
and add it to the extension root's `defaultRoles` with `modify_metadata`. The service
modules the v8codestyle plugin's templates write are not created either;
`write_module_source` creates a module when you write one.

As with any extension, EDT connects the new extension to the infobases of its base project;
`get_applications` lists them for the extension (`inheritedFromProject`).

## Examples

Minimal configuration project:

```json
{"projectKind": "configuration", "name": "MyConfig"}
```

Configuration with version and scriptVariant:

```json
{
  "projectKind": "configuration",
  "name": "MyConfig",
  "version": "8.3.27",
  "scriptVariant": "Russian",
  "synonym": "My Configuration"
}
```

Extension project:

```json
{"projectKind": "extension", "name": "MyExt", "baseProjectName": "MyConfig"}
```

Extension with explicit project name and prefix:

```json
{
  "projectKind": "extension",
  "name": "MyExt",
  "baseProjectName": "MyConfig",
  "projectName": "MyConfig.MyExtension",
  "prefix": "Ext1_",
  "purpose": "Customization",
  "standardChecks": true,
  "commonChecks": true
}
```

External objects project:

```json
{"projectKind": "externalObjects", "name": "MyExternal"}
```

External data processor project with its root object:

```json
{
  "projectKind": "externalObjects",
  "name": "MyExternal",
  "externalObject": "ExternalDataProcessor.MyProcessor"
}
```

To deliberately preserve `ё` in the root Name:

```json
{
  "projectKind": "externalObjects",
  "name": "MyExternal",
  "externalObject": "ExternalReport.Всё",
  "normalizeYo": false
}
```

External objects with version:

```json
{"projectKind": "externalObjects", "name": "MyExternal", "version": "8.3.27", "scriptVariant": "Russian"}
```

## Workflow (extension)

To create and deploy a new empty extension, including a YAXUnit test extension:

1. Resolve the existing open base configuration with `list_projects`. Create the extension:

   ```json
   {"projectKind":"extension","name":"tests","baseProjectName":"MyConfig","prefix":"tests_"}
   ```

   No `.cfe` is needed. Retain the returned `project` (by default `MyConfig.tests`) for authoring;
   `name:"tests"` is the extension configuration name used by YAXUnit filters and infobase inventory.
2. Wait until `list_projects` reports that exact project `ready`; reconcile any
   `verificationRequired` response as described below instead of repeating creation.
   An empty extension needs no adopted objects. For test modules, use `create_metadata` and
   `write_module_source`; use `adopt_metadata_object` only for actual overrides.
3. Resolve the exact target with `get_applications(projectName="MyConfig")`, then preview:

   ```json
   {"projectName":"MyConfig","applicationId":"<id from get_applications>","terminateRunningClients":false}
   ```

   Pass these arguments to `update_database` without `confirm`. Review the resolved application
   and side effects: EDT updates the **base configuration and its dependent extensions**, not only
   the new extension. Creation alone does not deploy anything. Obtain explicit authority for the
   whole update; see [update_database](update_database.md) for external changes, sessions and consent.
4. Apply with `update_database` using the same reviewed arguments plus `confirm:true`. Keep
   `terminateRunningClients:false` unless termination of every affected EDT-launched client is
   explicitly authorized. An unknown outcome must be reconciled before retrying.
5. Verify the exact `name` with `infobase_extensions(action="list", projectName="MyConfig",
   applicationId=<the same id>)`. A ready project or a successful create is not proof of installation.

This route needs neither `infobase_extensions(action="install")` nor a manual `ibcmd`/`ibsrv` step.
Use that tool to install an **existing compiled CFE**, for example the separate YAXUnit engine;
creating an empty test extension does not supply the engine. This workflow creates an EDT project,
not an infobase-only extension. Project deletion is a separate authorized maintenance operation.

## Workflow (configuration)

1. `create_project` (kind=configuration) — create the empty configuration.
2. `create_metadata` — add metadata objects (Catalog, Document, CommonModule, etc.).
3. `write_module_source` — fill module BSL code.
4. `update_database` — start the first infobase from the configuration.

## Workflow (external object)

1. `create_project` with `projectKind=externalObjects` and an `externalObject` FQN — create
   the project and its root in one operation. Omit `externalObject` only when a later import
   will supply the root.
2. `create_metadata` — add attributes, tabular sections, forms, templates, and form content
   below that root FQN.
3. `write_module_source` — fill the root and form modules.
4. `build_external_objects` — produce the `.epf` / `.erf` artifact.

## Response fields

On success the response includes:
- `action` — `created` after a completed create (and on the unchanged empty-project slow
  path); `verificationRequired` when a seeded create, or an extension's create, exceeded the
  wait window.
- `project` — the workspace project name (the round-trip key for sibling tools).
- `placement` — `workspace` or `external` (outside the workspace folder). Erasing an external folder with `delete_project` requires `deleteExternalContent=true`.
- `projectKind` — kind of project created.
- `name` — the Configuration name (configuration and extension only; not reported by a slow
  extension create).
- `baseProject` — the bound base configuration project (extension or externalObjects, when confirmed).
- `prefix` / `purpose` — extension-only attributes applied (not reported by a slow
  extension create: see Gotchas).
- `compatibilityMode` — the extension's effective compatibility mode as its enum name, e.g.
  `Version8_5_1` (extension only): the base configuration's unless one was requested (not
  reported by a slow extension create).
- `scriptVariant` — script variant applied or inherited (not reported by a slow extension
  create).
- `version` — platform version used for project creation.
- `externalObject` — canonical FQN of the seeded root, including the stored (possibly
  normalized) Name, when a root was requested.
- `externalObjectConfirmed` — on the slow seeded-root path, whether that FQN was actually
  observed through the same metadata scope used by `get_metadata_objects`.
- `normalized` — fields rewritten by the default `ё`->`е` normalization; `name` here means
  the seeded root Name.
- `state` — `ready` when EDT reported the project's context started. For an extension,
  `ready` also means its root file was seen on disk with the extension block, the mapping
  flag and the name, name prefix, purpose and extension compatibility mode this call set (a
  purpose of `Patch`, EDT's default, which EDT does not write, may be absent). No earlier
  project's `Configuration.mdo` is left there to confirm it: `create_project` refuses a
  project whose destination already contains files (see Gotchas). For a
  configuration or externalObjects project nothing on disk is checked, and EDT may still
  be saving the new project's files for a few seconds. `created` when that was not
  confirmed (for an extension, `message` says what was not); `rootConfirmed` /
  `rootUnconfirmed` records whether a requested root was observed during a slow create (a
  slow extension create always answers `rootUnconfirmed`: nothing looks at its root).
  Both slow seeded-root states use `action=verificationRequired`, not `created`, because
  the create job has not finished. `ready` does not mean EDT has finished computing the
  project's derived data: `list_projects` may still report it `building` for a while.
- `message` — for an extension: how its root was built, what was not confirmed (its root
  file, its command interface files), and the wizard's default role this tool does not create.
- `codestyle` — `{applied: bool, note: string}` reporting the
  v8codestyle preference write result.
- `synonymNote` — present only when the synonym (configuration/extension) could not be
  applied (no resolvable language code).
- `scriptVariantNote` — present only when the requested `scriptVariant` could not be
  applied for `externalObjects` (post-create `setScriptVariant` failed or was skipped).

## Gotchas

- **Project name must be new.** The call is rejected if a workspace project with the
  computed name already exists. Use a unique `name` or pass an explicit `projectName`.
  With the default location, the call is also rejected when the project's directory
  `<workspace>/<project>` already exists on disk without a workspace project of that name
  (as `delete_project` without `deleteContent` leaves it): EDT would create the new project
  over the files there, and delete them with it if that create failed. Nothing is created:
  remove that directory, or, if a workspace project keeps its files there, delete it with
  `delete_project deleteContent=true`; then retry.
- **Extension: base must be a configuration, not an extension.** Pass the BASE
  configuration's project name. Passing an extension project name returns an error.
- **After creation, check `state=ready`** before calling `adopt_metadata_object` or
  other project-dependent tools. If `state=created` is returned, retry the dependent call
  after a few seconds (for an extension, `message` says what was not confirmed). Do not
  restart EDT or run `clean_project` on a new project in its first seconds: EDT saves its
  files asynchronously, and only an extension's `ready` confirms its root file is on disk.
- **A slow seeded root is verified, not recreated.** If creation exceeds the wait window,
  the tool makes a best-effort read through the metadata scope. An unresolvable root may
  simply mean indexing is still running. The response always reports
  `action=verificationRequired`, the requested canonical `externalObject`, and the observed
  result as `state=rootConfirmed` / `state=rootUnconfirmed` plus
  `externalObjectConfirmed=true` / `false`. Once indexing finishes, verify it with
  `get_metadata_objects`. Do not repeat `create_project`: the existing project container will
  make the duplicate-project guard refuse the retry, whether or not EDT eventually attaches
  the root.
- **A slow extension create writes nothing more.** If an extension's create exceeds the
  120 s wait window while its project already exists, EDT's create may still be running: the
  call asks it to stop, makes no further write to the project and answers
  `action=verificationRequired`, `state=rootUnconfirmed`, without `name`, `prefix`, `purpose`,
  `scriptVariant` or `compatibilityMode` — nothing checked whether EDT attached the adopted
  root. Its `message` also says that the command interface files were not created: no MCP
  tool attaches them to an existing extension. Do not remove or recreate the project while
  that create may still be running — a delete or a second create would race it: first make
  sure it has ended (restarting EDT ends it; until then EDT's Progress view lists it as
  `create_project: <project>`), then check `list_projects` before using the project. To
  have the command interface files, remove the project with `delete_project` and
  `deleteContent=true` (without it the project's directory stays on disk and
  `create_project` refuses it) and run `create_project` again.
- **A create may answer with a job.** See **Background job**: poll it, do not call
  `create_project` again. If the answer is lost, check `list_projects` before retrying.
- **language is mandatory for configuration projects.** The tool always creates a default
  Language (Russian/`ru` or English/`en` per `scriptVariant`). This matches the EDT wizard
  behavior; passing `null` would produce a project with validation errors.
- **externalObjects scriptVariant is post-create and non-fatal.** If `setScriptVariant`
  fails after lifecycle wait, the project is still created. Check `scriptVariantNote` in
  the response for details.
- **Omitting externalObject is intentional.** It creates the same empty external-objects
  project as before, ready for an import that supplies its root object.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
