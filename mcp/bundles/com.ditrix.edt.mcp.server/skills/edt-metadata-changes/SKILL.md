---
name: edt-metadata-changes
description: Load before creating, modifying, deleting, renaming, cloning or adopting 1C metadata objects or their members through this server.
metadata:
  edt-mcp-tools: get_metadata_details create_metadata modify_metadata apply_metadata_changes delete_metadata rename_metadata_object clone_metadata_object clone_metadata_set adopt_metadata_object sort_metadata
---
# Change metadata by FQN

- Address every object or member by FQN: `Catalog.Products`, `Catalog.Products.Attribute.Weight`. The type token may be English or Russian (`Catalog` or `Справочник`); the name is always the programmatic Name, never the synonym.
- Look before you write: `get_metadata_details` (objectFqns) shows the current properties.
- `create_metadata` (fqn) adds an object or member; `modify_metadata` (fqn, properties) sets properties. A synonym is `{name: "synonym", value, language}`, where language is a language CODE such as `ru` or `en`, not a language name.
- `apply_metadata_changes` runs several create, modify and delete steps; it stops at the first failed step, and earlier steps stay applied.
- Preview, then confirm: `delete_metadata`, `rename_metadata_object`, `clone_metadata_object` and `clone_metadata_set` answer a preview without `confirm`. Read it, then repeat the same arguments with `confirm=true`, plus the preview's `expectedHash` where the tool asks for it. Rename and delete reach other objects, and delete never edits BSL code: the preview lists what changes. Run them only on the user's explicit request.
- `adopt_metadata_object` brings a base-configuration object into an extension.
- `sort_metadata` reorders members. Never change the autosort setting; ask the user about a manual order.
- Afterwards run `get_project_errors` with the changed objectFqns.
