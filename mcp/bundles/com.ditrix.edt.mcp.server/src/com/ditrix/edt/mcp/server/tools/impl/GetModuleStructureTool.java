/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.bsl.model.DeclareStatement;
import com._1c.g5.v8.dt.bsl.model.ExplicitVariable;
import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.Pragma;
import com._1c.g5.v8.dt.bsl.model.RegionPreprocessor;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslPreamble;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.BslDuplicateMethods;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.InterceptionUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;

/**
 * Tool to get the structure of a BSL module: methods, signatures, regions, export flags.
 */
public class GetModuleStructureTool implements IMcpTool
{
    public static final String NAME = "get_module_structure"; //$NON-NLS-1$

    private static final String FORMAT_CONCISE = "concise"; //$NON-NLS-1$
    private static final String FORMAT_DETAILED = "detailed"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Discover procedures, functions, regions, and execution contexts in a BSL module. Parameters " //$NON-NLS-1$
            + "and examples: get_tool_guide('get_module_structure')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true), true) //$NON-NLS-1$
            .booleanProperty("includeVariables", //$NON-NLS-1$
                "Include module-level variable declarations. Default: false") //$NON-NLS-1$
            .booleanProperty("includeComments", //$NON-NLS-1$
                "Include documentation comments for methods. Default: false") //$NON-NLS-1$
            .enumProperty("responseFormat", //$NON-NLS-1$
                "Output verbosity. concise (default) = leaner methods table (drops Parameters " //$NON-NLS-1$
                + "and Description columns); detailed = full table with signatures and doc-comments.", //$NON-NLS-1$
                FORMAT_CONCISE, FORMAT_DETAILED)
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String module = ModuleAddressArguments.resultFileStem(params);
        return module == null ? "module-structure.md" : "structure-" + module + ".md"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        boolean includeVariables = JsonUtils.extractBooleanArgument(params, "includeVariables", false); //$NON-NLS-1$
        boolean includeComments = JsonUtils.extractBooleanArgument(params, "includeComments", false); //$NON-NLS-1$
        // Output verbosity: any absent/blank/unrecognized value falls back to concise.
        boolean detailed = FORMAT_DETAILED.equalsIgnoreCase(
            JsonUtils.extractStringArgument(params, "responseFormat")); //$NON-NLS-1$

        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.FQN);
        if (err != null)
        {
            return err;
        }
        ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
            ModuleAddressArguments.Need.EXISTING_FILE);
        if (!target.ok())
        {
            return target.errorJson();
        }
        IFile file = target.module().file();
        String label = target.module().address().describe();

        // Try EMF approach first (on the calling thread; EDT parses BSL off the UI thread)
        AtomicReference<String> resultRef = new AtomicReference<>();

        ReadToolExecution.dispatchOnCaller(() -> {
            try
            {
                String result = SavedModuleSource.noteUnsavedEditors(() -> ReadToolExecution.parseOnHost(projectName, NAME, () -> getStructureInternal(projectName, file, label, includeVariables, includeComments, detailed)));
                resultRef.set(result);
            }
            catch (Exception e)
            {
                String refusal = Refusals.messageOf(e);
                if (refusal != null)
                {
                    resultRef.set(ToolResult.error(refusal).toJson());
                    return;
                }
                Log.error("Error getting module structure via EMF", e); //$NON-NLS-1$
                resultRef.set(null); // Signal to try fallback
            }
        });

        String result = resultRef.get();
        if (result != null)
        {
            return result;
        }

        return modelUnavailable(label, projectName);
    }

    private static String modelUnavailable(String label, String projectName)
    {
        return ToolResult.error("BSL model is not available for module '" + label + "'. Make sure project '" //$NON-NLS-1$ //$NON-NLS-2$
            + projectName + "' is open and fully indexed in EDT.").toJson(); //$NON-NLS-1$
    }

    private String getStructureInternal(String projectName, IFile file, String label,
        boolean includeVariables, boolean includeComments, boolean detailed)
    {
        Module module = BslModuleModels.loadModule(file);
        if (module == null)
        {
            return modelUnavailable(label, projectName);
        }

        // Load the source lines once: needed for accurate region end-line
        // detection (the AST end line of a RegionPreprocessor is unreliable —
        // it spans to the end of the module) and, when requested, for
        // doc-comment extraction.
        List<String> sourceLines = loadSourceLines(module);
        return formatStructure(label, module, sourceLines, includeVariables, includeComments, detailed);
    }

    /**
     * @param label the module's address as one line, e.g. {@code CommonModule.Calc Module}
     */
    String formatStructure(String label, Module module, List<String> sourceLines,
        boolean includeVariables, boolean includeComments, boolean detailed)
    {
        List<RegionInfo> regions = collectRegions(module, sourceLines);

        List<Method> modelMethods = module.allMethods();
        List<MethodInfo> methods = collectMethods(modelMethods, regions, includeComments, sourceLines);
        BslMethodRecovery.TextScan text = sourceLines == null ? null : BslMethodRecovery.scan(sourceLines);
        BslMethodRecovery.SyntaxIssue syntax = BslMethodRecovery.firstSyntaxIssue(module.eResource());
        boolean corrected = text != null
            && correctEndLines(methods, text, BslMethodRecovery.isParseUnverified(module.eResource()));
        List<String> recoveredInterception = new ArrayList<>();
        boolean recovered = text != null && recoverMethods(methods, text, recoveredInterception);

        // Collect variables if requested
        List<VariableInfo> variables = includeVariables ? collectVariables(module, regions) : null;

        // Count procedures and functions
        int funcCount = countFunctions(methods);
        int procCount = methods.size() - funcCount;

        // Get total line count
        int totalLines = 0;
        INode moduleNode = NodeModelUtils.findActualNodeFor(module);
        if (moduleNode != null)
        {
            totalLines = moduleNode.getEndLine();
        }

        // Format output
        StringBuilder sb = new StringBuilder();
        sb.append("## Module Structure: ").append(label).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (syntax != null || recovered || corrected)
        {
            appendIncompleteParseNotice(sb, modelMethods.size(), text, syntax, recovered);
            if (sourceLines != null)
            {
                totalLines = sourceLines.size();
            }
        }
        sb.append("**Total:** ").append(procCount).append(" procedures, ") //$NON-NLS-1$ //$NON-NLS-2$
          .append(funcCount).append(" functions | **Lines:** ").append(totalLines).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        appendDuplicateNames(sb, sourceLines, methods);

        // Regions section
        appendRegions(sb, regions);

        // Variables section
        if (variables != null && !variables.isEmpty())
        {
            appendVariablesTable(sb, variables);
        }

        // Methods table
        if (methods.isEmpty())
        {
            sb.append("No methods found in this module.\n"); //$NON-NLS-1$
            return sb.toString();
        }

        appendMethodsTable(sb, methods, detailed);

        // Extension interception: list every link between this module's methods and
        // extension interceptors (either direction). Best-effort; omitted when none.
        String interception = InterceptionUtils.withSavedTextLinks(InterceptionUtils.moduleFooter(module),
            recoveredInterception);
        if (interception != null)
        {
            sb.append(interception);
        }

        return sb.toString();
    }

    /** The number of functions among {@code methods}; the rest are procedures. */
    private static int countFunctions(List<MethodInfo> methods)
    {
        int funcCount = 0;
        for (MethodInfo m : methods)
        {
            if (m.isFunction)
            {
                funcCount++;
            }
        }
        return funcCount;
    }

    /** The notice that EDT's parse is incomplete: model and text counts, the first syntax error, undelimited methods. */
    private static void appendIncompleteParseNotice(StringBuilder sb, int modelMethodCount,
        BslMethodRecovery.TextScan text, BslMethodRecovery.SyntaxIssue syntax, boolean recovered)
    {
        sb.append("> **Incomplete EDT parse.** EDT model methods: ").append(modelMethodCount) //$NON-NLS-1$
            .append(". Saved text declarations: ").append(text == null ? "unavailable" : text.spans().size()) //$NON-NLS-1$ //$NON-NLS-2$
            .append('.');
        if (syntax != null && syntax.message() != null)
        {
            sb.append(" First syntax error at line ").append(syntax.line()).append(": ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(syntax.message().replace('\n', ' ').replace('\r', ' '))
                .append(". EDT could not reliably parse past this error."); //$NON-NLS-1$
        }
        else if (syntax != null)
        {
            sb.append(" EDT reported syntax errors without a location."); //$NON-NLS-1$
        }
        if (recovered && text != null && !text.addressable())
        {
            sb.append(" Methods recovered from text have no end line: ").append(text.undelimited()).append('.'); //$NON-NLS-1$
        }
        sb.append("\n\n"); //$NON-NLS-1$
    }

    /** The Regions section; nothing when the module has no region. */
    private static void appendRegions(StringBuilder sb, List<RegionInfo> regions)
    {
        if (!regions.isEmpty())
        {
            sb.append("### Regions\n\n"); //$NON-NLS-1$
            for (RegionInfo region : regions)
            {
                sb.append("- ").append(region.name) //$NON-NLS-1$
                  .append(" (line ").append(region.startLine) //$NON-NLS-1$
                  .append("-").append(region.endLine).append(")\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append("\n"); //$NON-NLS-1$
        }
    }

    /** Each named method's start lines, keyed by name, case-insensitively. */
    private static Map<String, List<Integer>> startLinesByName(List<MethodInfo> methods)
    {
        Map<String, List<Integer>> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (MethodInfo method : methods)
        {
            if (method.name != null)
            {
                byName.computeIfAbsent(method.name, name -> new ArrayList<>()).add(method.startLine);
            }
        }
        return byName;
    }

    /**
     * The notice of the names the module declares more than once (#987), above the table that lists each of them:
     * the declaration lines and what the repetition means - read from the saved text, so the platform's own
     * verdict (a module that declares one name twice in one preprocessor context does not load) is named even
     * when EDT's model shows both rows. Without the text, the names repeated in the table are listed alone.
     */
    private static void appendDuplicateNames(StringBuilder sb, List<String> sourceLines, List<MethodInfo> methods)
    {
        List<String> entries = new ArrayList<>();
        if (sourceLines != null)
        {
            for (BslDuplicateMethods.Group group : BslDuplicateMethods.find(sourceLines))
            {
                entries.add(group.name + " (lines " + group.lines() + "): " + group.meaning()); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else
        {
            Map<String, List<Integer>> byName = startLinesByName(methods);
            for (Map.Entry<String, List<Integer>> entry : byName.entrySet())
            {
                if (entry.getValue().size() > 1)
                {
                    entries.add(entry.getKey() + " (lines " //$NON-NLS-1$
                        + entry.getValue().stream().map(String::valueOf).collect(Collectors.joining(", ")) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        if (entries.isEmpty())
        {
            return;
        }
        sb.append("> **Repeated method names.**"); //$NON-NLS-1$
        for (String entry : entries)
        {
            sb.append(' ').append(entry);
        }
        sb.append("\n\n"); //$NON-NLS-1$
    }

    /**
     * Appends a markdown methods table to the StringBuilder.
     * Shared between EMF and text-based paths to avoid duplication.
     * <p>
     * In {@code detailed} mode the table carries the full set of columns
     * (including the verbose Parameters signature column and, when doc-comments
     * were collected, a Description column). In concise mode those two verbose
     * columns are dropped to save output tokens; every other column (type, name,
     * export, context, lines, region) is kept so the caller can still act and
     * read a specific method's signature via {@code read_method_source}.
     */
    private void appendMethodsTable(StringBuilder sb, List<MethodInfo> methods, boolean detailed)
    {
        // Check if any method has doc-comments (only ever populated when
        // includeComments was requested; in concise mode the column is dropped).
        boolean hasComments = false;
        for (MethodInfo m : methods)
        {
            if (m.docComment != null)
            {
                hasComments = true;
                break;
            }
        }
        boolean showComments = detailed && hasComments;

        appendMethodsTableHeader(sb, detailed, showComments);
        appendMethodsTableRows(sb, methods, detailed, showComments);
    }

    /**
     * Appends the {@code ### Methods} title and the markdown header/separator rows. The column
     * set mirrors {@link #appendMethodsTableRows}: detailed adds the Parameters column, and
     * detailed+comments additionally adds the Description column; concise drops both.
     */
    private void appendMethodsTableHeader(StringBuilder sb, boolean detailed, boolean showComments)
    {
        sb.append("### Methods\n\n"); //$NON-NLS-1$
        if (detailed)
        {
            if (showComments)
            {
                sb.append("| # | Type | Name | Export | Context | Lines | Parameters | Region | Description |\n"); //$NON-NLS-1$
                sb.append("|---|------|------|--------|---------|-------|------------|--------|-------------|\n"); //$NON-NLS-1$
            }
            else
            {
                sb.append("| # | Type | Name | Export | Context | Lines | Parameters | Region |\n"); //$NON-NLS-1$
                sb.append("|---|------|------|--------|---------|-------|------------|--------|\n"); //$NON-NLS-1$
            }
        }
        else
        {
            sb.append("| # | Type | Name | Export | Context | Lines | Region |\n"); //$NON-NLS-1$
            sb.append("|---|------|------|--------|---------|-------|--------|\n"); //$NON-NLS-1$
        }
    }

    /**
     * Appends one markdown table row per method, with the same column set the header advertises:
     * the Parameters column only in {@code detailed} mode, the Description column only when
     * {@code showComments} (detailed + collected doc-comments).
     */
    private void appendMethodsTableRows(StringBuilder sb, List<MethodInfo> methods,
        boolean detailed, boolean showComments)
    {
        int idx = 1;
        for (MethodInfo m : methods)
        {
            appendMethodRow(sb, m, idx++, detailed, showComments);
        }
    }

    /**
     * Appends one markdown table row for a single method. The Parameters cell is emitted only in
     * {@code detailed} mode and the Description cell only when {@code showComments}, matching the
     * column set advertised by {@link #appendMethodsTableHeader}. Behaviour-identical to the former
     * inline loop body.
     *
     * @param sb           output buffer
     * @param m            the method to render
     * @param idx          the 1-based row number shown in the first column
     * @param detailed     whether the Parameters column is present
     * @param showComments whether the Description column is present
     */
    private void appendMethodRow(StringBuilder sb, MethodInfo m, int idx,
        boolean detailed, boolean showComments)
    {
        sb.append("| ").append(idx); //$NON-NLS-1$
        sb.append(" | ").append(m.isFunction ? "Function" : "Procedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append(" | ").append(MarkdownUtils.escapeForTable(m.name)); //$NON-NLS-1$
        if (m.recovered != null)
        {
            sb.append(m.recovered);
        }
        sb.append(" | ").append(m.isExport ? "Yes" : "-"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append(" | ").append(m.executionContext != null ? MarkdownUtils.escapeForTable(m.executionContext) : "-"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(" | ").append(m.startLine).append("-") //$NON-NLS-1$ //$NON-NLS-2$
            .append(m.endLine == UNKNOWN_END ? "?" : String.valueOf(m.endLine)); //$NON-NLS-1$
        if (detailed)
        {
            sb.append(" | ").append(MarkdownUtils.escapeForTable(m.paramsString)); //$NON-NLS-1$
        }
        sb.append(" | ").append(escapeOrDash(m.region)); //$NON-NLS-1$
        if (showComments)
        {
            sb.append(" | ").append(escapeOrDash(m.docComment)); //$NON-NLS-1$
        }
        sb.append(" |\n"); //$NON-NLS-1$
    }

    /**
     * Escapes a nullable cell value for a markdown table, returning {@code "-"} for {@code null}.
     * Mirrors the original inline {@code x != null ? escapeForTable(x) : "-"} guard.
     */
    private static String escapeOrDash(String value)
    {
        return value != null ? MarkdownUtils.escapeForTable(value) : "-"; //$NON-NLS-1$
    }

    /**
     * Finds the innermost region (narrowest line range) containing the given line.
     */
    private String findContainingRegion(int line, List<RegionInfo> regions)
    {
        String bestRegion = null;
        int bestRange = Integer.MAX_VALUE;
        for (RegionInfo region : regions)
        {
            if (line >= region.startLine && line <= region.endLine)
            {
                int range = region.endLine - region.startLine;
                if (range < bestRange)
                {
                    bestRange = range;
                    bestRegion = region.name;
                }
            }
        }
        return bestRegion;
    }
    // ========== Data collection ==========


    /**
     * Collects regions from the BSL AST model. Region names and start lines come
     * from the AST (so the name is resolved regardless of ru/en dialect); the
     * end line is matched in the source (see {@link #computeRegionEndLine}).
     */
    private List<RegionInfo> collectRegions(Module module, List<String> sourceLines)
    {
        List<RegionInfo> regions = new ArrayList<>();

        try
        {
            for (var iter = module.eAllContents(); iter.hasNext();)
            {
                EObject obj = iter.next();
                if (obj instanceof RegionPreprocessor region)
                {
                    RegionInfo info = new RegionInfo();
                    info.name = region.getName();
                    info.startLine = BslSourceLocations.getStartLine(region);
                    info.endLine = computeRegionEndLine(sourceLines, info.startLine);
                    if (info.name != null && !info.name.isEmpty() && info.startLine > 0)
                    {
                        regions.add(info);
                    }
                }
            }
        }
        catch (Exception e)
        {
            Log.error("Error collecting regions", e); //$NON-NLS-1$
        }

        return regions;
    }

    /**
     * Computes a region's end line (the line of its matching {@code #EndRegion} /
     * {@code #КонецОбласти}) by scanning the source from the region's start line
     * and tracking nesting depth.
     * <p>
     * The AST end line of a {@code RegionPreprocessor} is unreliable — one of its
     * contained elements resolves (via the node model) to the whole module, so
     * every region would otherwise report the end of the file. Matching the
     * markers in the source is exact and handles both sibling and nested regions
     * and both BSL dialects.
     *
     * @param sourceLines all module lines (line N is {@code sourceLines.get(N-1)}),
     *                    may be {@code null}
     * @param startLine   the region's 1-based start line (its {@code #Region} marker)
     * @return the 1-based line of the matching end marker, or {@code startLine} if
     *         the source is unavailable or no matching marker is found
     */
    static int computeRegionEndLine(List<String> sourceLines, int startLine)
    {
        if (sourceLines == null || startLine < 1 || startLine > sourceLines.size())
        {
            return startLine;
        }
        int depth = 0;
        for (int i = startLine - 1; i < sourceLines.size(); i++)
        {
            String trimmed = sourceLines.get(i).trim();
            if (isRegionStart(trimmed))
            {
                depth++;
            }
            else if (isRegionEnd(trimmed))
            {
                depth--;
                if (depth <= 0)
                {
                    return i + 1;
                }
            }
        }
        return startLine;
    }

    /** True if a trimmed line opens a region: {@code #Region} / {@code #Область} (either dialect). */
    static boolean isRegionStart(String trimmedLine)
    {
        String lower = trimmedLine.toLowerCase(Locale.ROOT);
        return lower.startsWith("#region") //$NON-NLS-1$
            || lower.startsWith("#\u043E\u0431\u043B\u0430\u0441\u0442\u044C"); // #Область //$NON-NLS-1$
    }

    /** True if a trimmed line closes a region: {@code #EndRegion} / {@code #КонецОбласти} (either dialect). */
    static boolean isRegionEnd(String trimmedLine)
    {
        String lower = trimmedLine.toLowerCase(Locale.ROOT);
        return lower.startsWith("#endregion") //$NON-NLS-1$
            || lower.startsWith("#\u043A\u043E\u043D\u0435\u0446\u043E\u0431\u043B\u0430\u0441\u0442\u0438"); // #КонецОбласти //$NON-NLS-1$
    }

    /** Loads all source lines of a module's .bsl file, or {@code null} if unavailable. */
    private List<String> loadSourceLines(Module module)
    {
        try
        {
            Resource resource = module.eResource();
            if (resource != null)
            {
                URI uri = resource.getURI();
                if (uri.isPlatformResource())
                {
                    String platformString = uri.toPlatformString(true);
                    IFile file = ProjectContext.workspaceFile(new Path(platformString));
                    if (file != null && file.exists())
                    {
                        return BslModuleText.readFileLines(file);
                    }
                }
            }
        }
        catch (Exception e)
        {
            Log.warning("Failed to load source lines: " + e.getMessage()); //$NON-NLS-1$
        }
        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }
    private List<MethodInfo> collectMethods(List<Method> modelMethods, List<RegionInfo> regions,
        boolean includeComments, List<String> sourceLines)
    {
        List<MethodInfo> methods = new ArrayList<>();

        for (Method method : modelMethods)
        {
            try
            {
                MethodInfo info = new MethodInfo();
                info.name = method.getName();
                info.isFunction = method instanceof Function;
                info.isExport = method.isExport();
                info.startLine = BslSourceLocations.getStartLine(method);
                info.endLine = BslSourceLocations.getEndLine(method);

                // Collect parameters via shared utility
                info.paramsString = BslMethodDescription.buildParamsString(method);

                // Collect execution context from pragmas
                info.executionContext = collectPragmas(method);

                // Find containing region (innermost)
                info.region = findContainingRegion(info.startLine, regions);

                // Collect doc-comment if requested
                if (includeComments && sourceLines != null)
                {
                    info.docComment = extractDocCommentFromLines(sourceLines, info.startLine);
                }

                methods.add(info);
            }
            catch (Exception e)
            {
                Log.error("Error processing method: " + method.getName(), e); //$NON-NLS-1$
            }
        }

        return methods;
    }

    /** Gives a model method the end line of its saved text when a syntax error ended EDT's node early. */
    private static boolean correctEndLines(List<MethodInfo> methods, BslMethodRecovery.TextScan text,
        boolean parseIncomplete)
    {
        boolean corrected = false;
        for (MethodInfo method : methods)
        {
            BslModuleUtils.MethodSpan span = text.correctedSpan(parseIncomplete, method.name, method.startLine,
                method.endLine);
            if (span != null)
            {
                method.endLine = span.endLine + 1;
                method.recovered = " _(end line from saved text)_"; //$NON-NLS-1$
                corrected = true;
            }
        }
        return corrected;
    }

    /** The end line of a recovered method the saved text cannot delimit. */
    private static final int UNKNOWN_END = -1;

    private static boolean recoverMethods(List<MethodInfo> methods, BslMethodRecovery.TextScan text,
        List<String> interception)
    {
        Map<String, List<Integer>> modelStarts = startLinesByName(methods);
        List<BslModuleUtils.MethodSpan> missing = text.missing(modelStarts);
        if (missing.isEmpty())
        {
            return false;
        }
        Map<Integer, String> recoveredRegions = text.regions(missing);
        for (BslModuleUtils.MethodSpan span : missing)
        {
            methods.add(recoveredMethod(span, text, recoveredRegions, interception));
        }
        methods.sort(Comparator.comparingInt(method -> method.startLine));
        return true;
    }

    /** A method the model lacks, as its saved text declares it; its interception links go to {@code interception}. */
    private static MethodInfo recoveredMethod(BslModuleUtils.MethodSpan span, BslMethodRecovery.TextScan text,
        Map<Integer, String> recoveredRegions, List<String> interception)
    {
        MethodInfo info = new MethodInfo();
        info.name = span.name;
        info.isFunction = span.isFunction;
        info.isExport = text.exported(span);
        info.startLine = text.firstCodeLine(span) + 1;
        // A text the line scanner cannot delimit gives no end: a span would borrow another method's.
        info.endLine = text.addressable() ? span.endLine + 1 : UNKNOWN_END;
        List<BslMethodRecovery.Annotation> annotations = text.annotations(span);
        info.executionContext = annotations.isEmpty() ? null
            : annotations.stream().map(a -> "&" + a.name()).collect(Collectors.joining(", ")); //$NON-NLS-1$ //$NON-NLS-2$
        addInterceptions(span.name, annotations, interception);
        info.region = recoveredRegions.get(span.declarationLine);
        info.recovered = span.complete ? " _(recovered from text)_" //$NON-NLS-1$
            : " _(recovered from text, missing terminator)_"; //$NON-NLS-1$
        if (!text.addressable())
        {
            info.recovered = " _(recovered from text, end line unknown)_"; //$NON-NLS-1$
        }
        return info;
    }

    /** Adds one interception link per intercepting annotation of the recovered method {@code spanName}. */
    private static void addInterceptions(String spanName, List<BslMethodRecovery.Annotation> annotations,
        List<String> interception)
    {
        for (BslMethodRecovery.Annotation annotation : annotations)
        {
            if (annotation.interception())
            {
                interception.add("`" + spanName + "` -> intercepts core method `" //$NON-NLS-1$ //$NON-NLS-2$
                    + (annotation.value() == null || annotation.value().isEmpty() ? "?" : annotation.value()) //$NON-NLS-1$
                    + "` via `&" + annotation.name() + "` (read from saved text; EDT did not resolve it)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }
    private String collectPragmas(Method method)
    {
        try
        {
            EList<Pragma> pragmas = method.getPragmas();
            if (pragmas != null && !pragmas.isEmpty())
            {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < pragmas.size(); i++)
                {
                    if (i > 0)
                    {
                        sb.append(", "); //$NON-NLS-1$
                    }
                    Pragma pragma = pragmas.get(i);
                    sb.append("&").append(pragma.getSymbol()); //$NON-NLS-1$
                }
                return sb.toString();
            }
        }
        catch (Exception e)
        {
            // Ignore - pragmas may not be available in all module types
        }
        return null;
    }

    // ========== Internal data structures ==========

    private static class MethodInfo
    {
        String name;
        boolean isFunction;
        boolean isExport;
        int startLine;
        int endLine;
        String executionContext;
        String region;
        String paramsString;
        String docComment;
        String recovered;
    }

    private static class RegionInfo
    {
        String name;
        int startLine;
        int endLine;
    }

    private static class VariableInfo
    {
        String name;
        boolean isExport;
        int line;
        String region;
    }

    // ========== Variables collection ==========

    /**
     * Collects module-level variable declarations from the EMF model.
     */
    private List<VariableInfo> collectVariables(Module module, List<RegionInfo> regions)
    {
        List<VariableInfo> variables = new ArrayList<>();
        try
        {
            EList<DeclareStatement> declareStatements = module.allDeclareStatements();
            if (declareStatements != null)
            {
                for (DeclareStatement decl : declareStatements)
                {
                    EList<ExplicitVariable> vars = decl.getVariables();
                    if (vars == null)
                    {
                        continue;
                    }
                    for (ExplicitVariable var : vars)
                    {
                        VariableInfo info = new VariableInfo();
                        info.name = var.getName();
                        info.isExport = var.isExport();
                        info.line = BslSourceLocations.getStartLine(var);
                        info.region = findContainingRegion(info.line, regions);
                        variables.add(info);
                    }
                }
            }
        }
        catch (Exception e)
        {
            Log.error("Error collecting variables", e); //$NON-NLS-1$
        }
        return variables;
    }

    /**
     * Appends a markdown variables table to the StringBuilder.
     */
    private void appendVariablesTable(StringBuilder sb, List<VariableInfo> variables)
    {
        sb.append("### Variables\n\n"); //$NON-NLS-1$
        sb.append("| # | Name | Export | Line | Region |\n"); //$NON-NLS-1$
        sb.append("|---|------|--------|------|--------|\n"); //$NON-NLS-1$

        int idx = 1;
        for (VariableInfo v : variables)
        {
            sb.append("| ").append(idx++); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(v.name)); //$NON-NLS-1$
            sb.append(" | ").append(v.isExport ? "Yes" : "-"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sb.append(" | ").append(v.line); //$NON-NLS-1$
            sb.append(" | ").append(v.region != null ? MarkdownUtils.escapeForTable(v.region) : "-"); //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(" |\n"); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    // ========== Documentation comments ==========

    /**
     * Extracts documentation comment from source lines by scanning backwards
     * from the method's start line.
     * 
     * @param sourceLines all lines of the source file (1-based indexing)
     * @param methodStartLine method's start line number (1-based)
     * @return concatenated doc-comment or null
     */
    private String extractDocCommentFromLines(List<String> sourceLines, int methodStartLine)
    {
        // Delegate to the shared helper, which uses the ADJACENCY policy:
        // the doc-comment block must be contiguous and immediately precede the
        // declaration; a blank line ends the block.
        return BslPreamble.extractDocCommentText(sourceLines, methodStartLine);
    }

    /**
     * Extracts documentation comment text for a method by reading nodes
     * immediately preceding the method declaration.
     * (DEPRECATED: replaced by extractDocCommentFromLines for reliability)
     */
    @SuppressWarnings("unused")
    private String extractDocComment(Method method)
    {
        try
        {
            INode methodNode = NodeModelUtils.findActualNodeFor(method);
            if (methodNode == null)
            {
                return null;
            }

            // Walk backward from method node to find comment lines
            INode current = methodNode.getPreviousSibling();
            List<String> commentLines = new ArrayList<>();

            while (current != null) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                // Skip composite nodes (entire methods, regions, etc.) — only process leaf nodes
                if (!(current instanceof ILeafNode))
                {
                    current = current.getPreviousSibling();
                    continue;
                }
                
                String text = current.getText();
                if (text == null)
                {
                    break;
                }
                text = text.trim();
                if (text.startsWith("//")) //$NON-NLS-1$
                {
                    // Strip the leading // and optional space
                    String commentText = text.substring(2);
                    if (commentText.startsWith(" ")) //$NON-NLS-1$
                    {
                        commentText = commentText.substring(1);
                    }
                    commentLines.add(0, commentText);
                    current = current.getPreviousSibling();
                }
                else if (text.isEmpty())
                {
                    // Skip empty lines between comment and method
                    current = current.getPreviousSibling();
                }
                else
                {
                    // Hit non-comment, non-empty content → stop
                    break;
                }
            }

            if (commentLines.isEmpty())
            {
                return null;
            }

            return String.join(" ", commentLines); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            return null;
        }
    }
}
