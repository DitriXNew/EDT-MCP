Runs EDT's **Translation → Translate configuration** action on a project: it reads the dictionaries bound to the project and regenerates the translated artifacts for the target languages. This is the EDT LanguageTool "SynchronizeProject" operation, driven from MCP.

## When to use
- You have translation dictionaries set up and want to (re)generate the translated configuration content for one or more languages.
- After updating dictionaries, to push the new translations into the configuration.

## Parameter details

Use exact target language codes from the LanguageTool project, including its default or dependent languages. An unknown code refuses the whole call before any write. If the tool cannot check `targetLanguages`, check the project's default and target languages in EDT and the installed LanguageTool version.
- `projectName` (required) - the project you'd right-click in EDT, typically the **source** configuration project (e.g. the `ru` project). The bound dictionary storages are resolved automatically.
- `targetLanguages` (required) - array of target language codes to synchronize, e.g. `["en"]`.

## What you get
Markdown with a YAML front-matter summary (tool, project, targetLanguages, status) confirming completion. It waits up to 5 minutes for derived data before returning. A run not finished within `waitSeconds` (default 20, 0..45) answers `status: running` with a `jobId`: poll `get_job_status` for the same answer; do not repeat the call. `cancel_job` stops it only before LanguageTool is called. Every refusal answers at once, never as a job.

## Notes & gotchas
- **Requires LanguageTool installed in EDT** (Help → Install New Software; not bundled with the base EDT). Without it you get a clear "not available" error - that's environment, not a bug.
- Dictionaries come from the storages bound to the project - external dictionary-storage projects (with the dependent-project nature) or in-configuration storages. If nothing is bound, there is nothing to translate.
- This generates the per-language strings inside the configuration. To inspect translation setup/coverage use `get_translation_project_info`; to extract translatable strings use `generate_translation_strings`.
- A project still building is refused with a clear message; a missing/closed project returns an error naming the value.
- An error of the tool itself (`success: false`) says what may have changed. No mark: nothing was written - the call was refused before LanguageTool ran, or LanguageTool refused it before writing. `mutationOutcomeUnknown: true`: the call into LanguageTool failed, so translations may be partly written - inspect before retrying. `mutationCommitted: true`: LanguageTool finished and a later step failed; its changes are in.

## Vendor support
Synchronizing a target language that the configuration itself declares writes that language's synonyms and strings into the configuration's own objects. When the configuration is under vendor support and its support rule does not allow changes, such a run is refused before LanguageTool is called; the error names the project and the languages and says nothing was changed. LanguageTool does not say which objects a run touches, so the configuration is asked and, when it is on support, every one of its objects too (support locks objects one by one, so an editable configuration can still hold locked attributes, forms or templates); the error names the first locked object, and a check that cannot be answered refuses too. A target language the configuration does not declare can only be written to a dependent translation project, so vendor support does not block it. The way out is a dependent translation project, or the user allowing changes in EDT's support settings; this server never changes support settings.
