---
name: edt-bsl-code
description: Load before reading, searching or writing BSL module code (procedures, functions, form and object modules) through this server.
metadata:
  edt-mcp-tools: get_module_structure read_method_source read_module_source semantic_search search_in_code go_to_definition get_method_call_hierarchy find_references write_module_source move_methods validate_query
---
# Read and write BSL code

- Find the module with `list_modules`; a module address is `fqn` plus `moduleType` (skill `edt-module-address`).
- Use `get_module_structure`, then `read_method_source` (methodName or methodNames) or `read_module_source` (startLine, endLine).
- Before adding a method, use `semantic_search` when its index is ready, else `search_in_code`.
- `search_in_code` needs each ru/en spelling. For identifiers use `go_to_definition` (symbol), `get_method_call_hierarchy` (methodName, direction), `find_references` (objectFqn). Outgoing `**Complete:** no` means calls may be missing.
- Use `write_module_source` for blocks only. `replaceMethod`, `insertBefore`/`insertAfter` (methodName), `append`, `deleteMethods`, `searchReplace` (oldSource up to 500 characters), `replaceLines`/`insertLines`/`deleteLines` (line numbers). A text or line edit stays inside one method or outside all. `create` only writes a missing or blank module.
- Move exports between common modules with `move_methods`: preview, review all pages and manual fixes, then `confirm=true` with its hash. `callersOnly=true` after a manual move.
- Combine `edits` = [{mode, ...}] for one module using original positions. Pass `expectedHash` from your read. If the module changed, read it again.
- Fix errors in `newMarkers` first. For `validate_query` issue `dcs-braces`, remove braces or set `dcsMode=true` for DCS. Finish with `get_project_errors`.
