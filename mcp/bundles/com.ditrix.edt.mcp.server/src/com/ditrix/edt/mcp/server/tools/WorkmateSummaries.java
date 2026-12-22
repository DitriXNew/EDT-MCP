/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.Map;

/**
 * Short texts for the tool list in place of Workmate's own descriptions, which take about 80 KB of a client's
 * context on every request. The full text stays behind {@code get_tool_guide}.
 */
public final class WorkmateSummaries
{
    private WorkmateSummaries() {}

    private static final Map<String, String> TEXTS = Map.ofEntries(
        Map.entry("1c_debug",
            "Start, update and debug 1C applications: launch, breakpoints, stepping, call stack, variables, "
            + "expressions, infobases. The commands and their parameters are only in the guide: read it before the "
            + "first call."),
        Map.entry("1C_EditMetadata",
            "Create and change 1C metadata: objects, attributes, forms, roles, templates, DCS, extensions, "
            + "command interface. operation=\"help\" lists the operations; with topic=\"<operation>\" it gives the "
            + "exact parameters: read it before the first use of an operation. Unknown parameters are rejected: "
            + "language_code goes with a property such as synonym, not with addObjectAttribute, addEnumValue, "
            + "addRegisterField or createObjectTemplate. Pass several changes to one object as operations=[{...}, "
            + "{...}] in one call; they run in order, help is called on its own. After a failed createObjectForm "
            + "check with inspectForm before repeating: the form may exist already. Do not report success while "
            + "marker_count.errors is above zero or required_next_step is not done. Never edit .mdo or .form files "
            + "directly."),
        Map.entry("1C_Find",
            "Find 1C objects, attributes, forms and code by name in an index that updates in the background. "
            + "Wildcards are accepted."),
        Map.entry("1C_GetObject", "Get a 1C object by the object_id that 1C_Find returned."),
        Map.entry("Delete", "Delete a project file. Cannot be undone."),
        Map.entry("DeleteMarkers", "Remove markers from a project or file."),
        Map.entry("Edit",
            "Edit a file by exact string replacement. Read the file first and replace only the lines that change: "
            + "old_content that is the whole file is refused. Never use it on metadata files."),
        Map.entry("GetCallHierarchy", "Callers or callees of a BSL method at a given module path and line."),
        Map.entry("GetCommandCategories", "List the categories of IDE commands."),
        Map.entry("GetCommands", "List IDE commands. They cannot be run from here."),
        Map.entry("GetMarkers",
            "List errors, warnings and tasks of a project or of one file (path names a file, not a folder). To "
            + "judge a 1C project, omit marker_type or pass \"1c\"; \"problem\" covers Eclipse build problems only."),
        Map.entry("GetProfilingHistory",
            "Results of EDT's performance profiling. Call without scope for the overview first."),
        Map.entry("GetProjects", "List workspace projects with their folders and the current one."),
        Map.entry("GetVisualContext", "What the user sees in the IDE now: windows, dialogs, editors, selection."),
        Map.entry("Glob", "List files and folders by pattern."),
        Map.entry("ImportProjects", "Bring projects that exist on disk into the workspace, or remove them from it."),
        Map.entry("LocalChanges", "Diff between revisions of the IDE's local history. Works without Git."),
        Map.entry("LocalHistory", "List the IDE's local history revisions of a file. Works without Git."),
        Map.entry("NavigationHistory", "Recent locations the user visited in the editors."),
        Map.entry("Read", "Read a file by absolute path."),
        Map.entry("SearchText",
            "Search text in files line by line. search_query is a Java regular expression by default."),
        Map.entry("SetMarkers", "Create markers (issues, tasks, bookmarks) in project files."),
        Map.entry("Skills", "List, read and customize Workmate's own skills."),
        Map.entry("Svg", "Validate, save and preview an SVG image that you author."),
        Map.entry("Write",
            "Create a new project file. overwrite=true replaces a whole file: only when the user asked for it. "
            + "Never use it on metadata files."),
        Map.entry("ZipCreate", "Pack project files into a ZIP archive."),
        Map.entry("ZipExtract", "Extract a ZIP archive into a project folder."),
        Map.entry("ZipList", "List the entries of a ZIP archive."),
        Map.entry("ZipRead", "Read one text entry of a ZIP archive."));

    /**
     * @param name the function's name in Workmate's registry
     * @param toolName the name it is offered under
     * @param original Workmate's own description, kept for a function this release does not know
     * @return the description for the tool list
     */
    public static String describe(String name, String toolName, String original)
    {
        String text = TEXTS.get(name);
        return text == null ? original : text + " Full description: get_tool_guide('" + toolName + "').";
    }
}
