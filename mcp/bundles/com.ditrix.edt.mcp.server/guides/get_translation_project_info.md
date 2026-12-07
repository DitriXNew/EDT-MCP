Reports the LanguageTool (translation) setup for one EDT project so you can decide whether translation is configured before calling other translation tools (e.g. `generate_translation_strings`, `translate_configuration`). Output is Markdown with a `## Storages` list and a `## Translation providers` list, plus front-matter counts (`storagesCount`, `providersCount`).

## When to use
- Before translating: confirm a dictionary storage is attached and which providers (Google, Microsoft, Yandex, history, etc.) are available.
- To diagnose why a translation tool reports no storage: the list holds the storages LanguageTool reads, its own included (see Storage IDs), so check whether a storage you attached is listed; an empty list (`(none)`) means no storage at all.

## Parameter details
- `projectName` (required) - the EDT project name. Must be an open EDT project; an unknown or closed name returns `Project not found or closed`, and a plain (non-EDT) project returns `Not an EDT project`.

## Storage IDs
Storage IDs look like `edit:default`, `dictionary:common-camelcase`, `dictionary:common`, `context:model`, `context:interface`. These are the storages LanguageTool reads; the set depends on the LanguageTool version, the project and what is attached to it. For example, with LanguageTool 1.11 a test configuration with nothing attached lists `context:interface`, `context:model`, `dictionary:common`, `dictionary:common-camelcase` and `dictionary:common-interface`. A read storage is not necessarily a write target: the `storageId` of `generate_translation_strings` must be a writable storage configured for the project (`edit:default` by default), since LanguageTool writes nothing to a missing or read-only one. Each id is rendered VERBATIM in backticks, so a provider id can be copied straight into `providerId`.

## Attaching a storage (manual, no MCP tool)
If no storage of your own is listed, it must be set up by the user in EDT - there is no MCP tool for it:
1. Create a plain Eclipse project (File -> New -> Project -> General -> Project).
2. Attach it to the configuration via the configuration project's properties (Translation settings).

The configuration itself can also act as its own storage if no separate Eclipse project is desired.

## Gotchas
- Do NOT use any '1C:Enterprise -> Dependent translation project' wizard - the dictionary storage project must be a plain Eclipse project.
- Requires EDT with LanguageTool installed; without it the tool returns `LanguageTool IProjectInformationApi is not available`.

## Example
`{projectName: "MyConfiguration"}`
