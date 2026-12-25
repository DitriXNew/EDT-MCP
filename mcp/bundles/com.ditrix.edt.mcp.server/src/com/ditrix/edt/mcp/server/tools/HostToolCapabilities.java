// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.tools;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;

/** Explicit admission inventory; moved entries name real host evidence and remaining limitations. */
public final class HostToolCapabilities
{
    private static final String CORE_FILE_SERVICE_PATH_PLATFORM = "Core/file service path; platform readiness and ordinary tool preconditions still apply"; //$NON-NLS-1$
    private static final String EDT_2026_2_2_REAL = "EDT 2026.2.2 real headless probe returned content on the caller thread; stdio_headless exercises this path"; //$NON-NLS-1$
    private static final String EDT_2026_2_2_REAL_2 = "EDT 2026.2.2 real headless probe confirmed mutation and object-file changes; root export is checked separately by stdio_headless"; //$NON-NLS-1$

    public enum Capability { HEADLESS, HEADLESS_DEGRADED, WINDOWED_ONLY }
    public record Entry(Capability capability, String reason) { }
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    static
    {
        define("get_edt_version", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_server_status", Capability.HEADLESS, "Core status; render modes remain unknown without a renderer");
        define("get_tool_guide", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("list_toolsets", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("enable_toolset", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("list_projects", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_configuration_properties", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("clean_project", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("revalidate_objects", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("resync_to_disk", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("export_configuration_to_xml", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("import_configuration_from_xml", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("import_project_from_file", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("import_existing_project", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("build_external_objects", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("export_configuration_to_file", Capability.HEADLESS, "Core prepare/dump uses an empty ExecutionContext; no mandatory shell handoff");
        define("delete_project", Capability.HEADLESS, "EDT 2026.2.2 real headless host previewed and confirmed deletion of a disposable project; its directory was removed");
        define("create_project", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("set_extension_base_project", Capability.HEADLESS, "Core project-manager path; unsaved-editor check applies only to a windowed host");
        define("get_problem_summary", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("apply_quick_fix", Capability.HEADLESS_DEGRADED, "EDT 2026.2.2 real headless host applied the native md-object-duplicate-uuid fix and rewrote .mdo bytes; interactive BSL fixes require their native UI context");
        define("get_project_errors", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_markers", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_event_log", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_tech_log", Capability.HEADLESS, "Pure local JSON file analysis/reference; unit fixtures cover parser, groups and correlation; live wire acceptance remains separate");
        define("manage_tech_log", Capability.HEADLESS, "Local capture/CSV file writes reuse the existing consent and preset policy; unit temporary-file round trips do not prove platform pickup");
        define("get_mcp_history", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_bm_activity", Capability.HEADLESS, "Reads BM gate fields and thread dumps only; the UI thread is looked up only on a windowed host and is absent headless");
        define("list_git_branches", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("switch_git_branch", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("set_branch_infobase", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("create_git_branch", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("git", Capability.HEADLESS, "EDT 2026.2.2 real headless host executed a gated branch write under the analysis-only preset; refs verified on disk");
        define("get_check_description", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("project_checks", Capability.HEADLESS, "EDT 2026.2.2 real headless host created and switched profiles under the analysis-only preset; .cset and preference files verified on disk");
        define("get_content_assist", Capability.WINDOWED_ONLY, "Real viewer-free probe fails at BslProposalProvider.createProposals:623 -> getDocEvent:7056 -> ITextViewer.getTextWidget; native proposals require an SWT viewer");
        define("get_platform_documentation", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("get_metadata_objects", Capability.HEADLESS, "GetMetadataObjectsToolTest verifies bilingual Names/TYPE tokens and language-code synonyms inside a BM read without a workbench; stdio contracts pin windowed output");
        define("get_metadata_details", Capability.HEADLESS, "GetMetadataDetailsToolTest verifies bilingual Names/TYPE tokens and synonym refusal inside BM reads without a workbench; lazy content retains rollback boundaries");
        define("dcs", Capability.HEADLESS, "EDT 2026.2.2 real headless host read and wrote English/Cyrillic targets; native designer exports verified on disk before another call");
        define("business_process_route_map", Capability.HEADLESS, "EDT 2026.2.2 real headless host read and wrote English/Cyrillic targets; native designer exports verified on disk before another call");
        define("list_common_pictures", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("export_common_picture", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("list_subsystems", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("get_subsystem_content", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("find_references", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("get_tags", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_objects_by_tags", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_applications", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("create_infobase", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("set_infobase_credentials", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("delete_infobase", Capability.HEADLESS, "EDT 2026.2.2 real headless host previewed and confirmed unregistering a private file infobase; registration removal and preserved database file verified on disk");
        define("infobase_sessions", Capability.HEADLESS_DEGRADED, "Real headless admission reaches native preconditions without consent; terminating a live server session still needs disposable runtime acceptance");
        define("standalone_server", Capability.HEADLESS_DEGRADED, "Status reads the WST server reflectively; stop runs EDT's application cleanup, whose server behaviour delegate lives in a UI bundle, and start uses the WST service - both unmeasured on a headless host");
        define("infobase_extensions", Capability.HEADLESS_DEGRADED, "Real headless list reaches Designer runtime and fails on denied profile access in the sandbox; extension writes remain unmeasured");
        define("update_database", Capability.HEADLESS_DEGRADED, "Real headless file-infobase update reaches the core synchronization API and returns a bounded Designer connection error; successful apply and active-session acceptance remain unmeasured");
        define("launch", Capability.HEADLESS_DEGRADED, "Explicit synchronous headless path exists; platform launch delegates/dialogs need live validation");
        define("list_configurations", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("create_launch_config", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("delete_launch_config", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("run_yaxunit_tests", Capability.HEADLESS_DEGRADED, "Core/background path exists; update/launch delegates may require UI");
        define("ask_workmate", Capability.HEADLESS_DEGRADED, "Real headless token-preflight probe reaches ConversationFacade and network without a workbench; sandbox networking prevents a completed reply");
        define("get_job_status", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("cancel_job", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("terminate_launch", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("set_breakpoint", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("set_error_breakpoint", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("remove_breakpoint", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("list_breakpoints", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("wait_for_break", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_variables", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("set_variable", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("step", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("resume", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("debug_pause", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("evaluate_expression", Capability.HEADLESS_DEGRADED, "Real headless call reaches frame lookup and returns stale frameRef without consent refusal; evaluation in a paused runtime remains unmeasured");
        define("debug_status", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("start_profiling", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("stop_profiling", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("manage_profiling_results", Capability.HEADLESS, "Typed core/file services; consent uses the existing host gate");
        define("get_profiling_results", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("read_module_source", Capability.HEADLESS_DEGRADED, "ReadModuleSourceToolTest verifies whole/range reads by English/Cyrillic addresses without entering the UI footer; optional interception enrichment remains windowed");
        define("open_editor", Capability.WINDOWED_ONLY, "Real headless call with navigation enabled fails in EditorNavigation.open -> BoundedUiCall.workbenchExecutorOrNull: EDT UI is unavailable");
        define("move_methods", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("write_module_source", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_module_structure", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("list_modules", Capability.HEADLESS, "ListModulesToolTest verifies owner resolution and filesystem enumeration for English/Cyrillic Names without a workbench; stdio contracts pin windowed output");
        define("semantic_search", Capability.HEADLESS, "Optional service uses core BM/file boundaries");
        define("semantic_index", Capability.HEADLESS, "Optional service uses core BM/file boundaries");
        define("search_in_code", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("search_in_dcs", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("read_method_source", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("get_method_call_hierarchy", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("get_outgoing_structures", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("go_to_definition", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("get_symbol_info", Capability.HEADLESS_DEGRADED, "EDT 2026.2.2 real headless probe returns EMF symbol/signature/parameters for English and Cyrillic Names; editor hover type documentation requires a workbench");
        define("get_form_layout_snapshot", Capability.WINDOWED_ONLY, "Real headless form snapshot fails at EditorScreenshotHelper.getWorkbenchPage:313 -> PlatformUI.getWorkbench:119: Workbench has not been created yet");
        define("get_form_screenshot", Capability.WINDOWED_ONLY, "Real headless form capture fails at EditorScreenshotHelper.resolveFormEditor:767 -> openForm:215 -> getWorkbenchPage:313 -> PlatformUI.getWorkbench:119");
        define("get_template_screenshot", Capability.WINDOWED_ONLY, "Real headless CommonTemplate.PrintForm capture reports moxel presentation service unavailable; TemplateScreenshotHelper requires Display.getCurrent and an SWT Shell");
        define("validate_query", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("validate_form_model", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("rename_metadata_object", Capability.HEADLESS, EDT_2026_2_2_REAL_2);
        define("delete_metadata", Capability.HEADLESS, EDT_2026_2_2_REAL_2);
        define("create_metadata", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("modify_metadata", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("apply_metadata_changes", Capability.HEADLESS, "Delegates every step to create/modify/delete_metadata, which are headless-capable; the batch adds no host-bound work");
        define("template_content", Capability.HEADLESS, "Template content writes reuse the metadata caller-thread BM and export boundaries");
        define("set_extension_object_mapping", Capability.HEADLESS_DEGRADED, //$NON-NLS-1$
            "Core BM mapping path; live headless acceptance is pending"); //$NON-NLS-1$
        define("adopt_metadata_object", Capability.HEADLESS, "EDT 2026.2.2 real headless host adopted English/Cyrillic catalogs into an extension; exported object files read before another call");
        define("clone_metadata_object", Capability.HEADLESS, EDT_2026_2_2_REAL_2);
        define("clone_metadata_set", Capability.HEADLESS, "Same BM write and export path as clone_metadata_object; the copier needs no workbench");
        define("validate_xdto_package", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("compare_configurations", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_comparison_node", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("merge_rules", Capability.HEADLESS, "EDT 2026.2.2 real headless host wrote and rewrote the same rules path with basedOn; XML verified on disk");
        define("generate_translation_strings", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("translate_configuration", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("get_translation_project_info", Capability.HEADLESS, CORE_FILE_SERVICE_PATH_PLATFORM);
        define("sort_metadata", Capability.HEADLESS, EDT_2026_2_2_REAL);
        define("edt_dialog", Capability.WINDOWED_ONLY, "Reads and presses SWT shells of the workbench display");
    }

    private HostToolCapabilities() { }
    private static void define(String name, Capability capability, String reason)
    {
        if (ENTRIES.put(name, new Entry(capability, reason)) != null) { throw new IllegalStateException("Duplicate host classification: " + name); }
    }
    public static Map<String, Entry> entries() { return Collections.unmodifiableMap(ENTRIES); }
    public static Entry requireEntry(String name)
    {
        Entry entry = ENTRIES.get(name);
        if (entry == null) { throw new IllegalStateException("Missing host classification: " + name); }
        return entry;
    }
    public static boolean available(String name)
    {
        Entry entry = ENTRIES.get(name);
        return WorkmateGateway.forwarded(name)
            || (entry != null && entry.capability() != Capability.WINDOWED_ONLY);
    }
    public static boolean availableOnCurrentHost(String name)
    { return HostKind.current() == HostKind.WINDOWED || available(name); }
    public static String refusal(String name)
    {
        return "Tool '" + name + "' needs a windowed EDT; this workspace is running in a headless host. "
            + "Remove -headless from .mcp.json and close the host, or open the workspace in EDT after closing the host. "
            + McpConstants.NOTHING_RAN + " The bootstrap never starts a second EDT or closes the existing host.";
    }
}
