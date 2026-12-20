---
name: edt-work-through-tools
description: Load before any task on a 1C:EDT project served by this server. The working order (discover, read, change, check) and what to do when the tools cannot do the task.
metadata:
  edt-mcp-tools: list_projects get_metadata_objects get_project_errors get_problem_summary get_tool_guide
---
# Work on EDT through the tools

Work on the project's metadata and code only through this server's tools. Do not read or edit the project's files on disk unless the user explicitly says so.

1. Discover. `list_projects` names the projects. `get_metadata_objects` (projectName, metadataType, nameFilter) finds objects. `get_metadata_details` (objectFqns) shows their properties and members. `list_modules` lists the BSL modules by `fqn` and `moduleType`.
2. Read before you change: `get_module_structure`, then `read_method_source` or `read_module_source`.
3. Change only through the write tools: `create_metadata`, `modify_metadata`, `delete_metadata`, `write_module_source` and the like. Destructive tools preview first and apply with `confirm=true`, but not every tool with `confirm` does: read the tool's description before the first call.
4. Check after every change: `get_project_errors` (projectName, objectFqns); `get_problem_summary` for counts.
5. For a tool's parameters and examples call `get_tool_guide("<tool>")`.

If the task cannot be done through the tools, stop and tell the user. Offer to file an issue at https://github.com/DitriXNew/EDT-MCP/issues/new/choose (Bug or Feature form) that names the tools, the exact calls with their arguments, the exact answers, the EDT and plugin versions from `get_server_status`, and the configuration language.
