# generate_translation_strings

Collect translatable strings of a configuration and WRITE the generated keys into the project's translation storage (.lstr/.trans/.dict; storageId, default 'edit:default'). This changes project files - it is not a read-only scan. Run it on the configuration project (V8ConfigurationNature), not a dictionary storage project; requires LanguageTool installed in EDT. Returns a jobId when not finished within waitSeconds; poll get_job_status, do not repeat the call. Parameters and examples: get_tool_guide('generate_translation_strings').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Configuration project name (V8ConfigurationNature), not a dictionary storage project. Required. |
| targetLanguages | yes | array | Target language codes to generate, e.g. ["en"]. Required. |
| storageId | — | string | Storage ID to write keys into (see get_translation_project_info). Default: "edit:default". |
| collectInterface | — | boolean | Generate interface (.lstr) keys. Default: true. |
| collectModel | — | boolean | Generate model (.trans) keys. Default: true. |
| collectModelType | — | string | Model mode: ANY \| NONE \| COMPUTED_ONLY \| UNKNOWN_ONLY \| TAGS_ONLY. Default: ANY. |
| fillUpType | — | string | Pre-fill source: NOT_FILLUP \| FROM_SOURCE_LANGUAGE \| FROM_PROVIDER. Default: NOT_FILLUP. |
| providerId | — | string | Translation provider ID; required only when fillUpType=FROM_PROVIDER (see get_translation_project_info). |
| waitSeconds | — | integer | Per-call wait, default 20, integer 0..45; expiry does not cancel the run |

## Guide
Generates translation strings (`.lstr` / `.trans` / `.dict`) for a 1C configuration. It scans the configuration's translatable features and writes the resulting keys into the storages declared on the project. Each storage routes either to an external dictionary storage project (a plain Eclipse project with the dependentProjectNature) or to the configuration itself, depending on `.settings/translation_storages.yml`. This is the programmatic equivalent of the EDT UI action **Translation -> Generate translation strings**.

## When to use

- You added or changed translatable content (synonyms, interface text, model strings) and need to (re)collect the keys for one or more target languages.
- Run it on the **configuration project** (V8ConfigurationNature) only. Do NOT run it on a dictionary storage project (the plain Eclipse project where the `.lstr`/`.trans`/`.dict` files physically live) or on an extension: the tool rejects those with a clear error.
- Requires **LanguageTool** installed in EDT (Help -> Install New Software; it is not bundled with the EDT base distribution on either 2025.x or 2026.1). If it is missing the tool returns an actionable error telling you to install it.

## Parameter details

Use exact target language codes from the LanguageTool project, including its default or dependent languages. An unknown code refuses the whole call before any write. If the tool cannot check `targetLanguages`, check the project's default and target languages in EDT and the installed LanguageTool version.

- **projectName** (string, required) - the configuration project name. Must have V8ConfigurationNature. Passing a dictionary storage project or an extension is rejected.
- **targetLanguages** (string[], required) - language codes to generate strings for, e.g. `["en"]` or `["en","de"]`. Must be non-empty.
- **storageId** (string, optional) - the storage to write generated keys into: a writable storage configured for the project. Defaults to `edit:default`. `get_translation_project_info` lists the storages LanguageTool reads, read-only built-in ones included, so not every id there is a write target.
- **collectInterface** (boolean, optional, default true) - collect interface keys (the `.lstr` strings).
- **collectModel** (boolean, optional, default true) - collect model keys (the `.trans` strings).
- **collectModelType** (string, optional, default `ANY`) - how model strings are collected; see the Modes section below.
- A call that collects nothing (`collectInterface` false, and `collectModel` false or `collectModelType` `NONE`) is refused.
- **fillUpType** (string, optional, default `NOT_FILLUP`) - how new keys are pre-filled; see the Modes section below.
- **providerId** (string, optional) - translation provider ID, used **only** when `fillUpType=FROM_PROVIDER`. Required in that case; call `get_translation_project_info` to list available providers (e.g. `com.e1c.langtool.history.externalTranslationProvider`).

## Modes

**collectModelType** (applies when `collectModel` is true):
- `ANY` - collect all model strings (default).
- `NONE` - collect no model strings.
- `COMPUTED_ONLY` - only computed strings.
- `UNKNOWN_ONLY` - only strings whose language is unknown.
- `TAGS_ONLY` - only tagged strings.

**fillUpType** (how new keys get an initial value):
- `NOT_FILLUP` - leave the target value empty (default).
- `FROM_SOURCE_LANGUAGE` - copy the source-language text into the target.
- `FROM_PROVIDER` - pre-translate via a provider; **requires** `providerId`.

## Examples

Minimal - collect English interface + model keys with defaults:

```json
{ "projectName": "MyConfig", "targetLanguages": ["en"] }
```

Interface-only into a specific storage:

```json
{ "projectName": "MyConfig", "targetLanguages": ["en"], "storageId": "edit:default", "collectModel": false }
```

Pre-fill from a provider:

```json
{ "projectName": "MyConfig", "targetLanguages": ["en"], "fillUpType": "FROM_PROVIDER", "providerId": "com.e1c.langtool.history.externalTranslationProvider" }
```

## Notes

- After generation the tool waits up to 5 minutes for EDT to rebuild derived data, then returns a Markdown summary (project, languages, storage, collect flags, model type, fill-up type, status). A run not finished within `waitSeconds` (default 20, 0..45) answers `status: running` with a `jobId`: poll `get_job_status` for the same answer; do not repeat the call. `cancel_job` stops it only before LanguageTool is called. Every refusal answers at once, never as a job.
- Language codes are 1C language **codes** (e.g. `en`, `ru`), not display names.

## Gotchas

- `providerId` is required when (and only when) `fillUpType=FROM_PROVIDER`; for the other fill-up modes any `providerId` is ignored.
- Wrong project type is the most common mistake: this runs on the configuration project, never on the dictionary storage project where the files live.
- If the project is still indexing, the tool may report that EDT has not resolved an IDtProject yet - retry after indexing completes.
- If LanguageTool is not installed the call fails with a clear "install LanguageTool" message.
- An error of the tool itself (`success: false`) says what may have changed. No mark: nothing was written - the call was refused before LanguageTool ran, or LanguageTool refused it before writing. `mutationOutcomeUnknown: true`: the call into LanguageTool failed, so storage files may be partly written - inspect before retrying. `mutationCommitted: true`: LanguageTool finished and a later step failed; its changes are in.

## Vendor support
This tool writes only translation storage files (`.lstr`/`.trans`/`.dict`), never the configuration's metadata objects or modules - the fill-up modes only set the storage's target values. Vendor support therefore never refuses it, including on a configuration it locks. Writing the translations back into the configuration is `translate_configuration`, which is checked.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
