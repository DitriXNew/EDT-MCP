/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;

/**
 * Static catalogue that groups every built-in tool into a named <em>toolset</em>,
 * the unit of progressive tool disclosure (dynamic toolsets).
 * <p>
 * When the {@link PreferenceConstants#PREF_PROGRESSIVE_DISCLOSURE} preference is on,
 * {@code tools/list} exposes only the {@link #CORE} toolset plus whatever toolsets
 * were enabled at runtime ({@link ToolsetState}); when off (the default), the full
 * tool list is exposed exactly as before. The {@code list_toolsets} and
 * {@code enable_toolset} meta-tools live in {@link #CORE}, so they are always
 * reachable to drive disclosure.
 * <p>
 * This is the single source of truth for tool grouping. {@code ToolsetsTest}
 * ratchets it: every registered tool must be EXPLICITLY assigned here (a new or
 * renamed tool fails the build until categorized), and every assigned name must be
 * a real registered tool.
 */
public final class Toolsets
{
    /** The always-on toolset id (navigation/read essentials + toolset management). */
    public static final String CORE = "core"; //$NON-NLS-1$
    /** Metadata objects: discovery, CRUD, subsystems, configuration. */
    public static final String METADATA = "metadata"; //$NON-NLS-1$
    /** BSL code: write/read methods, navigation, references, content assist, queries. */
    public static final String CODE = "code"; //$NON-NLS-1$
    /** Runtime debugging: launches, breakpoints, suspended-state inspection. */
    public static final String DEBUG = "debug"; //$NON-NLS-1$
    /** YAXUnit unit testing and 1C:Workmate assistance. */
    public static final String TESTING = "testing"; //$NON-NLS-1$
    /** Performance profiling (start / stop / results). */
    public static final String PROFILING = "profiling"; //$NON-NLS-1$
    /** Form rendering (layout snapshot / screenshot) and structural validation. */
    public static final String FORMS = "forms"; //$NON-NLS-1$
    /** Tag-based organization and lookup. */
    public static final String TAGS = "tags"; //$NON-NLS-1$
    /** Configuration translation (LanguageTool). */
    public static final String TRANSLATION = "translation"; //$NON-NLS-1$
    /** Project operations: build/validate/update DB, export/import, problems. */
    public static final String PROJECT = "project"; //$NON-NLS-1$
    /** Reading a three-way configuration comparison and its merge-rules file. */
    public static final String COMPARISON = "comparison"; //$NON-NLS-1$

    /** Raw git command tool (its own group; disabled by default via PreferenceConstants). */
    public static final String GIT = "git"; //$NON-NLS-1$

    /** A toolset: a stable id plus a human-readable title and description. */
    public static final class Toolset
    {
        private final String id;
        private final String title;
        private final String description;

        Toolset(String id, String title, String description)
        {
            this.id = id;
            this.title = title;
            this.description = description;
        }

        public String getId()
        {
            return id;
        }

        public String getTitle()
        {
            return title;
        }

        public String getDescription()
        {
            return description;
        }
    }

    /** Toolset id -> metadata, in display order (core first). */
    private static final Map<String, Toolset> TOOLSETS = new LinkedHashMap<>();

    /** Tool name -> toolset id (explicit; no implicit defaulting for the ratchet). */
    private static final Map<String, String> TOOL_TO_TOOLSET = new LinkedHashMap<>();

    static
    {
        define(CORE, "Core",
            "Always-on essentials: project/module navigation, source read, metadata discovery, " //$NON-NLS-1$
                + "and the toolset-management tools (list_toolsets / enable_toolset)."); //$NON-NLS-1$
        define(METADATA, "Metadata",
            "Metadata objects: discovery, create/modify/delete/rename/adopt, subsystems, configuration."); //$NON-NLS-1$
        define(CODE, "Code",
            "BSL code: write/read methods, call hierarchy, go-to-definition, references, content assist, queries."); //$NON-NLS-1$
        define(DEBUG, "Debug",
            "Runtime debugging: launch/attach, breakpoints, step/resume/pause, variables, expression evaluation."); //$NON-NLS-1$
        define(TESTING, "Testing",
            "YAXUnit unit testing, 1C:Workmate assistance, and shared background-job polling."); //$NON-NLS-1$
        define(PROFILING, "Profiling",
            "Performance profiling and 1C technological logs: capture, inspect, compare and exchange."); //$NON-NLS-1$
        define(FORMS, "Forms",
            "Forms: layout snapshot, form screenshot, template screenshot, and structural " //$NON-NLS-1$
                + "validation of a form model."); //$NON-NLS-1$
        define(TAGS, "Tags",
            "Tag-based organization: list tags and find objects by tag."); //$NON-NLS-1$
        define(TRANSLATION, "Translation",
            "Configuration translation via LanguageTool: extract, translate, project info."); //$NON-NLS-1$
        define(PROJECT, "Project",
            "Project operations: clean/revalidate, inspect infobase sessions/update DB, " //$NON-NLS-1$
                + "export/import XML, problems and markers, docs."); //$NON-NLS-1$
        define(COMPARISON, "Comparison",
            "Read a three-way configuration comparison: start one against two git revisions, " //$NON-NLS-1$
                + "expand a node's differences, and read or author the merge-rules file EDT " //$NON-NLS-1$
                + "re-applies. Nothing is ever merged - running a merge stays a human action " //$NON-NLS-1$
                + "in EDT's comparison window."); //$NON-NLS-1$
        define(GIT, "Git",
            "Run raw git commands (status/diff/commit/push/pull/...) in a project's repository via the " //$NON-NLS-1$
            + "'git' tool. Powerful (it can push, checkout, stash); DISABLED by default - check it in the " //$NON-NLS-1$
            + "MCP Server Tools preference tab to enable."); //$NON-NLS-1$

        assign(CORE,
            "edt_dialog",
            "list_toolsets", "enable_toolset", //$NON-NLS-1$ //$NON-NLS-2$
            "get_tool_guide", "get_server_status", "get_edt_version", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "list_projects", "list_modules", "get_module_structure", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "read_module_source", "search_in_code", //$NON-NLS-1$ //$NON-NLS-2$
            "get_metadata_objects", "get_metadata_details"); //$NON-NLS-1$ //$NON-NLS-2$

        assign(METADATA,
            "set_extension_object_mapping", //$NON-NLS-1$
            "sort_metadata", "create_metadata", "modify_metadata", "apply_metadata_changes", "template_content", "delete_metadata", "dcs", "business_process_route_map", "search_in_dcs", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "rename_metadata_object", "clone_metadata_object", "clone_metadata_set", "adopt_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "list_common_pictures", "export_common_picture", //$NON-NLS-1$ //$NON-NLS-2$
            "get_subsystem_content", "list_subsystems", //$NON-NLS-1$ //$NON-NLS-2$
            "get_configuration_properties", "list_configurations", //$NON-NLS-1$ //$NON-NLS-2$
            "create_launch_config", "delete_launch_config"); //$NON-NLS-1$ //$NON-NLS-2$

        assign(CODE,
            "semantic_search", "semantic_index",
            "open_editor",
            "write_module_source", "read_method_source", "get_method_call_hierarchy", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "get_outgoing_structures", "go_to_definition", "get_symbol_info", "find_references", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "get_content_assist", "validate_query"); //$NON-NLS-1$ //$NON-NLS-2$

        assign(DEBUG,
            "launch", "debug_status", "set_breakpoint", "set_error_breakpoint", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "remove_breakpoint", "list_breakpoints", "wait_for_break", "get_variables", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "set_variable", //$NON-NLS-1$
            "step", "resume", "debug_pause", "evaluate_expression", "get_applications", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "terminate_launch"); //$NON-NLS-1$

        assign(TESTING,
            "run_yaxunit_tests", "debug_yaxunit_tests", "ask_workmate", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "get_job_status", "cancel_job"); //$NON-NLS-1$ //$NON-NLS-2$

        assign(PROFILING,
            "get_tech_log", "manage_tech_log", //$NON-NLS-1$ //$NON-NLS-2$
            "start_profiling", "stop_profiling", "get_profiling_results", "manage_profiling_results"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assign(FORMS,
            "get_form_layout_snapshot", "get_form_screenshot", "get_template_screenshot", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "validate_form_model"); //$NON-NLS-1$

        assign(TAGS,
            "get_tags", "get_objects_by_tags"); //$NON-NLS-1$ //$NON-NLS-2$

        assign(TRANSLATION,
            "generate_translation_strings", "translate_configuration", "get_translation_project_info"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assign(PROJECT,
            "clean_project", "revalidate_objects", "resync_to_disk", "update_database", "delete_project", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "export_configuration_to_xml", "import_configuration_from_xml", "build_external_objects", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "export_configuration_to_file", //$NON-NLS-1$
            "create_infobase", "delete_infobase", "infobase_sessions", "infobase_extensions", "standalone_server", "set_infobase_credentials", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "create_project", "set_extension_base_project", //$NON-NLS-1$ //$NON-NLS-2$
            "import_project_from_file", "import_existing_project", //$NON-NLS-1$ //$NON-NLS-2$
            "get_problem_summary", "get_project_errors", "validate_xdto_package", "get_markers", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "get_event_log", //$NON-NLS-1$
            "get_mcp_history", "get_bm_activity", //$NON-NLS-1$ //$NON-NLS-2$
            "list_git_branches", "switch_git_branch", "set_branch_infobase", "create_git_branch", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "project_checks", //$NON-NLS-1$
            "get_check_description", "apply_quick_fix", "get_platform_documentation"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assign(COMPARISON,
            "compare_configurations", "get_comparison_node", "merge_rules"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assign(GIT,
            "git"); //$NON-NLS-1$
    }

    private Toolsets()
    {
        // Utility class
    }

    private static void define(String id, String title, String description)
    {
        TOOLSETS.put(id, new Toolset(id, title, description));
    }

    private static void assign(String toolsetId, String... toolNames)
    {
        for (String name : toolNames)
        {
            TOOL_TO_TOOLSET.put(name, toolsetId);
        }
    }

    /**
     * The toolset id a tool belongs to, or {@link #CORE} when the tool is not
     * explicitly mapped (so an as-yet-uncategorized tool is never hidden at
     * runtime — the build-time ratchet is what forces explicit categorization).
     *
     * @param toolName the tool name
     * @return the toolset id (never {@code null})
     */
    public static String toolsetOf(String toolName)
    {
        return TOOL_TO_TOOLSET.getOrDefault(toolName, CORE);
    }

    /**
     * Whether the tool is EXPLICITLY assigned to a toolset (used by the ratchet to
     * forbid silent CORE-defaulting of a new/renamed tool).
     *
     * @param toolName the tool name
     * @return {@code true} if explicitly mapped
     */
    public static boolean isExplicitlyMapped(String toolName)
    {
        return TOOL_TO_TOOLSET.containsKey(toolName);
    }

    /**
     * All defined toolsets in display order (core first).
     *
     * @return the toolsets, unmodifiable
     */
    public static Collection<Toolset> all()
    {
        return Collections.unmodifiableCollection(TOOLSETS.values());
    }

    /**
     * Looks up a toolset by id.
     *
     * @param id the toolset id
     * @return the toolset, or {@code null} if no such id
     */
    public static Toolset get(String id)
    {
        return id == null ? null : TOOLSETS.get(id);
    }

    /**
     * Whether a toolset id is defined.
     *
     * @param id the toolset id
     * @return {@code true} if defined
     */
    public static boolean exists(String id)
    {
        return id != null && TOOLSETS.containsKey(id);
    }

    /**
     * The tool names assigned to a toolset, in catalogue order.
     *
     * @param toolsetId the toolset id
     * @return the tool names (possibly empty), unmodifiable
     */
    public static List<String> toolNamesOf(String toolsetId)
    {
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, String> entry : TOOL_TO_TOOLSET.entrySet())
        {
            if (entry.getValue().equals(toolsetId))
            {
                names.add(entry.getKey());
            }
        }
        return Collections.unmodifiableList(names);
    }

    /**
     * Env override for {@link #isProgressiveDisclosureEnabled()}: when set (non-blank)
     * it wins over the preference, so a headless/CI run can turn disclosure on/off
     * without touching the workspace preferences (mirrors {@code EDT_MCP_AUTO_START}).
     */
    static final String ENV_PROGRESSIVE_DISCLOSURE = "EDT_MCP_PROGRESSIVE_DISCLOSURE"; //$NON-NLS-1$

    /**
     * Whether {@link #ENV_PROGRESSIVE_DISCLOSURE} is set, so it wins over the stored preference.
     *
     * @return {@code true} if the environment variable decides disclosure for this session
     */
    public static boolean hasProgressiveDisclosureOverride()
    {
        String env = System.getenv(ENV_PROGRESSIVE_DISCLOSURE);
        return env != null && !env.isBlank();
    }

    /**
     * Whether progressive tool disclosure is enabled. The {@link #ENV_PROGRESSIVE_DISCLOSURE}
     * environment variable wins when set; otherwise the
     * {@link PreferenceConstants#PREF_PROGRESSIVE_DISCLOSURE} preference is read.
     * Null-safe for a headless/test context with no Activator or preference store:
     * defaults to {@link PreferenceConstants#DEFAULT_PROGRESSIVE_DISCLOSURE} (off).
     *
     * @return {@code true} if progressive disclosure is on
     */
    public static boolean isProgressiveDisclosureEnabled()
    {
        if (hasProgressiveDisclosureOverride())
        {
            String v = System.getenv(ENV_PROGRESSIVE_DISCLOSURE).trim();
            return "true".equalsIgnoreCase(v) || "1".equals(v) || "yes".equalsIgnoreCase(v); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        Activator activator = Activator.getDefault();
        if (activator == null || activator.getPreferenceStore() == null)
        {
            return PreferenceConstants.DEFAULT_PROGRESSIVE_DISCLOSURE;
        }
        return activator.getPreferenceStore()
            .getBoolean(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE);
    }
}
