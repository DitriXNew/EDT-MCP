"""Tool groups and data sources for the report."""

GROUPS = {
    "Projects": ["list_projects", "create_project", "import_configuration_from_xml", "import_existing_project", "import_project_from_file", "export_configuration_to_xml", "delete_project", "clean_project", "revalidate_objects", "resync_to_disk", "get_configuration_properties", "set_extension_base_project"],
    "Metadata: read": ["get_metadata_objects", "get_metadata_details", "list_subsystems", "get_subsystem_content", "list_common_pictures", "export_common_picture", "get_tags", "get_objects_by_tags", "validate_xdto_package"],
    "Metadata: write": ["create_metadata", "modify_metadata", "delete_metadata", "rename_metadata_object", "clone_metadata_object", "clone_metadata_set", "adopt_metadata_object", "set_extension_object_mapping", "sort_metadata", "apply_metadata_changes", "business_process_route_map"],
    "BSL code": ["list_modules", "read_module_source", "read_method_source", "write_module_source", "get_module_structure", "search_in_code", "find_references", "get_method_call_hierarchy", "go_to_definition", "get_symbol_info", "get_content_assist", "get_outgoing_structures", "semantic_search", "semantic_index", "open_editor"],
    "Forms, templates, DCS": ["validate_form_model", "get_form_layout_snapshot", "get_form_screenshot", "template_content", "get_template_screenshot", "dcs", "search_in_dcs", "validate_query"],
    "Errors and checks": ["get_project_errors", "get_problem_summary", "get_markers", "apply_quick_fix", "project_checks", "get_check_description"],
    "Help and server": ["get_platform_documentation", "get_tool_guide", "get_server_status", "get_edt_version", "get_mcp_history", "get_bm_activity", "list_toolsets", "enable_toolset", "edt_dialog", "get_job_status", "cancel_job", "HTTP"],
    "Git and comparison": ["git", "list_git_branches", "create_git_branch", "switch_git_branch", "set_branch_infobase", "compare_configurations", "get_comparison_node", "merge_rules"],
    "Logs and measurements": ["get_event_log", "get_tech_log", "manage_tech_log", "get_profiling_results", "manage_profiling_results", "start_profiling", "stop_profiling"],
    "Infobase, launch, debugging": ["get_applications", "create_infobase", "delete_infobase", "set_infobase_credentials", "list_configurations", "create_launch_config", "delete_launch_config", "launch", "terminate_launch", "update_database", "infobase_sessions", "infobase_extensions", "standalone_server",
                              "export_configuration_to_file", "build_external_objects", "run_yaxunit_tests", "set_breakpoint", "remove_breakpoint", "list_breakpoints", "set_error_breakpoint", "debug_status", "debug_pause", "wait_for_break", "step", "resume", "get_variables", "set_variable", "evaluate_expression"],
    "Translation": ["generate_translation_strings", "translate_configuration", "get_translation_project_info"],
}
M, F, B, I, C, P, D, Z, G, W, S, L, X = "Metadata model", "Forms and templates", "BSL modules", "Reference index", "EDT checks", "Platform catalog", "DCS schemas", "Project files", "Git", "Workspace", "Semantic index", "Logs and measurements", "Infobase"
READS: dict[str, list[str]] = {
    **{t: [W] for t in GROUPS["Help and server"]}, **{t: [L] for t in GROUPS["Logs and measurements"]}, **{t: [X] for t in GROUPS["Infobase, launch, debugging"]}, **{t: [G] for t in GROUPS["Git and comparison"]}, **{t: [M] for t in GROUPS["Metadata: read"]}, **{t: [Z] for t in GROUPS["Translation"]},
    **{t: [M, Z] for t in GROUPS["Metadata: write"]}, **{t: [Z, W] for t in GROUPS["Projects"]}, "list_projects": [W], "get_configuration_properties": [M], "revalidate_objects": [C, Z],
    "get_metadata_details": [M, F, D], "list_common_pictures": [F, M], "export_common_picture": [F], "validate_xdto_package": [C], "rename_metadata_object": [I, M, B, Z], "delete_metadata": [M, I, Z],
    "list_modules": [Z], "read_module_source": [B], "read_method_source": [B], "write_module_source": [Z, B, C], "get_module_structure": [B], "search_in_code": [B, F], "find_references": [I, M, B], "get_method_call_hierarchy": [B], "go_to_definition": [B, M], "get_symbol_info": [B, P],
    "get_content_assist": [B, P, M], "get_outgoing_structures": [B], "semantic_search": [S], "semantic_index": [S], "open_editor": [W], "validate_form_model": [F], "get_form_layout_snapshot": [F], "get_form_screenshot": [F], "template_content": [F, Z], "get_template_screenshot": [F],
    "dcs": [D, Z], "search_in_dcs": [D], "validate_query": [M, B], "get_project_errors": [C], "get_problem_summary": [C], "get_markers": [C, B], "apply_quick_fix": [C, B, Z], "project_checks": [C, W], "get_check_description": [C], "get_platform_documentation": [P],
    "compare_configurations": [G, M], "set_breakpoint": [B, X], "remove_breakpoint": [B, X],
}
# These tools need an installed 1C platform: without it only the refusal is checked.
NEEDS_PLATFORM = {"launch", "terminate_launch", "update_database", "infobase_sessions", "infobase_extensions", "standalone_server", "export_configuration_to_file", "build_external_objects", "run_yaxunit_tests", "debug_pause", "wait_for_break", "step", "resume", "get_variables", "set_variable",
                  "evaluate_expression", "start_profiling", "stop_profiling", "import_project_from_file"}
NEEDS_OTHER = {"generate_translation_strings": "needs 1C:LanguageTool", "translate_configuration": "needs 1C:LanguageTool", "get_translation_project_info": "needs 1C:LanguageTool", "get_form_screenshot": "on EDT 2027.1 works only on Windows", "open_editor": "disabled in the default settings", "ask_workmate": "needs 1C:Workmate"}
