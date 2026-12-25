---
name: edt-bsl-code
description: Load before reading, searching or writing BSL module code (procedures, functions, form and object modules) through this server.
metadata:
  edt-mcp-tools: get_module_structure read_method_source read_module_source semantic_search search_in_code go_to_definition get_method_call_hierarchy find_references write_module_source move_methods validate_query
---
# Read and write BSL code

- Find the module with `list_modules`; a module address is `fqn` plus `moduleType` (skill `edt-module-address`).
- Read the outline first: `get_module_structure`. Then read only what you need: `read_method_source` (methodName or methodNames), or `read_module_source` with startLine and endLine.
- Before adding a method, look for an existing one: `semantic_search` when its index is ready, else `search_in_code`.
- `search_in_code` matches literal text, not ru/en dialects. For identifiers use `go_to_definition` (symbol), `get_method_call_hierarchy` (methodName, direction), `find_references` (objectFqn).
- Write `write_module_source` in blocks, never the whole module: `replaceMethod`, `insertBefore`/`insertAfter` (methodName), `append`, `deleteMethods`, `searchReplace` (oldSource up to 500 characters), `replaceLines`/`insertLines`/`deleteLines` (line numbers). A text or line edit stays inside one method or outside all. `create` only writes a missing or blank module.
- Move exports between common modules with `move_methods`. Preview first, review every page and the manual fixes, then pass `confirm=true` with the preview hash. Use `callersOnly=true` after a manual move.
- Several edits of one module: one call with `edits` = [{mode, ...}], positions of the module as read. Pass `expectedHash` from your read; if the module changed, read it again.
- The answer lists markers and `newMarkers`: fix new errors first. `validate_query` checks query text. Finish with `get_project_errors`.
