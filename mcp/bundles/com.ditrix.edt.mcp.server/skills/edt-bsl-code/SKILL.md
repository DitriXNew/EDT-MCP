---
name: edt-bsl-code
description: Load before reading, searching or writing BSL module code (procedures, functions, form and object modules) through this server.
---
# Read and write BSL code

- Find the module with `list_modules`, then pass the module address the tool schema asks for.
- Read the outline first: `get_module_structure`. Then read only what you need: `read_method_source` (methodName or methodNames), or `read_module_source` with startLine and endLine.
- Before adding a method, look for an existing one: `semantic_search` when its index is ready, else `search_in_code`.
- `search_in_code` matches literal text and is not ru/en dialect-aware. For identifiers use the AST tools: `go_to_definition` (symbol) for where something is defined, `get_method_call_hierarchy` (methodName, direction) for who calls a method, `find_references` (objectFqn) for where a metadata object is used.
- Write with `write_module_source` in the smallest mode that fits: `replaceMethod`, `insertBefore` or `insertAfter` (methodName), `append`, `searchReplace` (oldSource, exactly one match), `deleteMethods` (methodNames). Pass `expectedHash` from the read your edit is based on; if the module changed since, read it again.
- The answer lists the module's markers and `newMarkers`: fix new errors before moving on. `validate_query` checks query text. Finish with `get_project_errors`.
