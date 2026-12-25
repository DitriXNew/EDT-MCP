/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslSyntaxChecker;
import com.ditrix.edt.mcp.server.utils.BslPreamble;
import com.ditrix.edt.mcp.server.utils.BslRegions;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.BslDuplicateMethods;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.InterceptionUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;

/**
 * Tool to read procedures/functions from a BSL module by name.
 * Instead of reading 60,000 lines, reads only the needed 50.
 * <p>
 * {@code methodName} alone keeps the single-method answer (front matter describing that one
 * method); {@code methodNames} reads several methods of the module in one call: the module is
 * loaded, read and hashed ONCE, every name is located against that one copy, and one front
 * matter describes the module, followed by one section per found method in request order.
 * The EMF path and the text-scan fallback both reduce their findings to {@link LocatedMethod}
 * and share {@link #render}.
 */
public class ReadMethodSourceTool implements IMcpTool
{
    public static final String NAME = "read_method_source"; //$NON-NLS-1$

    /** Input param: name of the procedure/function to read. */
    private static final String KEY_METHOD_NAME = "methodName"; //$NON-NLS-1$
    /** Input param: several procedure/function names read in one call. */
    private static final String KEY_METHOD_NAMES = "methodNames"; //$NON-NLS-1$
    /** Upper bound of {@code methodNames}; a longer list is refused, never truncated. */
    static final int MAX_METHOD_NAMES = 50;
    private static final String KEY_METHOD = "method"; //$NON-NLS-1$
    private static final String KEY_EXPORT = "export"; //$NON-NLS-1$
    private static final String KEY_START_LINE = "startLine"; //$NON-NLS-1$
    private static final String KEY_END_LINE = "endLine"; //$NON-NLS-1$
    private static final String KEY_DECLARATION_LINE = "declarationLine"; //$NON-NLS-1$
    private static final String KEY_CONTENT_HASH = "contentHash"; //$NON-NLS-1$
    private static final String KEY_TOTAL_LINES = "totalLines"; //$NON-NLS-1$
    private static final String KEY_REGION = "region"; //$NON-NLS-1$
    private static final String KEY_METHODS_FOUND = "methodsFound"; //$NON-NLS-1$
    private static final String KEY_METHODS_NOT_FOUND = "methodsNotFound"; //$NON-NLS-1$
    /** Every declaration's line range when the module declares the read name more than once (#987). */
    private static final String KEY_DUPLICATE_DECLARATIONS = "duplicateDeclarations"; //$NON-NLS-1$
    private static final String TYPE_PROCEDURE = "Procedure"; //$NON-NLS-1$
    private static final String TYPE_FUNCTION = "Function"; //$NON-NLS-1$
    private static final String BSL_FENCE_OPEN = "```bsl\n"; //$NON-NLS-1$
    private static final String FENCE_CLOSE = "```\n"; //$NON-NLS-1$
    /** Separator of the one-line method summary under each section heading. */
    private static final String SUMMARY_SEPARATOR = " · "; //$NON-NLS-1$
    /** Appended to "methodName is required": the refusal names both ways to pass a name. */
    private static final String METHOD_NAME_REQUIRED_DETAIL =
        " (or pass methodNames, an array of up to " + MAX_METHOD_NAMES + " names)." //$NON-NLS-1$ //$NON-NLS-2$
            + " Use get_module_structure to list the module's procedures and functions."; //$NON-NLS-1$

    /** Where the tool reads the module from; a seam so the read count is testable. {@code null}: the platform. */
    private final ModuleAccess access;

    /** Creates the tool reading through the EDT platform. */
    public ReadMethodSourceTool()
    {
        this(null);
    }

    /**
     * Creates the tool reading through the given access.
     *
     * @param access the module access
     */
    ReadMethodSourceTool(ModuleAccess access)
    {
        this.access = access;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect the source of one or more BSL procedures or functions. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('read_method_source')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name", true), true) //$NON-NLS-1$
            .stringProperty(KEY_METHOD_NAME,
                "Procedure/function name (case-insensitive)") //$NON-NLS-1$
            .stringArrayProperty(KEY_METHOD_NAMES,
                "Several procedure/function names read in one call (up to " + MAX_METHOD_NAMES //$NON-NLS-1$
                    + "); use instead of methodName. One of the two is required.") //$NON-NLS-1$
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
        if (!listedNames(params).isEmpty())
        {
            String module = ModuleAddressArguments.resultFileStem(params);
            return module == null ? "methods-source.md" : "methods-" + module + ".md"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        String methodName = JsonUtils.extractStringArgument(params, KEY_METHOD_NAME);
        if (methodName != null && !methodName.isEmpty())
        {
            return "method-" + methodName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "method-source.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.FQN);
        if (err != null)
        {
            return err;
        }
        List<String> listed = listedNames(params);
        if (listed.size() > MAX_METHOD_NAMES)
        {
            return ToolResult.error("methodNames accepts at most " + MAX_METHOD_NAMES + " names, got " //$NON-NLS-1$ //$NON-NLS-2$
                + listed.size() + ". Split them over several calls, or read the whole module with " //$NON-NLS-1$
                + "read_module_source.").toJson(); //$NON-NLS-1$
        }
        boolean multi = !listed.isEmpty();
        if (!multi)
        {
            err = JsonUtils.requireArgument(params, KEY_METHOD_NAME, METHOD_NAME_REQUIRED_DETAIL);
            if (err != null)
            {
                return err;
            }
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String methodName = JsonUtils.extractStringArgument(params, KEY_METHOD_NAME);
        List<String> names = multi ? requestedNames(methodName, listed) : List.of(methodName);

        ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
            ModuleAddressArguments.Need.EXISTING_FILE);
        if (!target.ok())
        {
            return target.errorJson();
        }
        IFile file = target.module().file();
        // The src/-relative path of the resolved file: the answer names it by its address (ModuleAddressAnswer).
        String modulePath = BslModuleFiles.sourceRelativePath(file);
        ModuleAccess reader = access != null ? access : platformAccess(file);

        // Try EMF approach first (on the calling thread; EDT parses BSL off the UI thread)
        AtomicReference<String> resultRef = new AtomicReference<>();

        // The answer travels through the reference: any failure but a refusal leaves it unset for the text fallback.
        ReadToolExecution.dispatchReadToolOnCaller(projectName, "Error reading method via EMF", () -> { //$NON-NLS-1$
            resultRef.set(SavedModuleSource.noteUnsavedEditors(() -> ReadToolExecution.parseOnHost(projectName, NAME,
                () -> readMethodViaEmf(reader, projectName, modulePath, names, multi))));
            return null;
        }, e -> {
            String refusal = Refusals.messageOf(e);
            if (refusal != null)
            {
                resultRef.set(ToolResult.error(refusal).toJson());
            }
            return null;
        });

        String result = resultRef.get();
        if (result != null)
        {
            return result;
        }

        // Fallback: text-based approach
        return readMethodViaText(reader, projectName, modulePath, names, multi);
    }

    /**
     * The non-blank entries of {@code methodNames}, trimmed, in request order (duplicates kept,
     * so the size check counts what the caller sent). Accepts a JSON array or a comma list.
     *
     * @param params the call arguments (may be {@code null})
     * @return the listed names, never {@code null}
     */
    static List<String> listedNames(Map<String, String> params)
    {
        List<String> names = new ArrayList<>();
        List<String> raw = JsonArrayArguments.extractArrayArgument(params, KEY_METHOD_NAMES);
        if (raw != null)
        {
            for (String name : raw)
            {
                if (name != null && !name.isBlank())
                {
                    names.add(name.trim());
                }
            }
        }
        return names;
    }

    /**
     * The names to read: {@code methodName} (when given) followed by {@code methodNames}, in
     * request order, with duplicates dropped by the lookup's own rule: a name is a duplicate
     * when it {@link String#equalsIgnoreCase equalsIgnoreCase} a name already kept - the very
     * comparison {@link BslMethodDescription#findMethod} and the text scan use - so it would only
     * render the same method twice. (Lower-casing is NOT that rule: a capital I with a dot
     * above and a plain i are equal ignoring case yet lower-case differently.) At most
     * {@link #MAX_METHOD_NAMES} names, so the quadratic check is cheap.
     *
     * @param methodName the single name (may be {@code null} or blank)
     * @param listed the listed names
     * @return the union, first spelling of each name kept
     */
    static List<String> requestedNames(String methodName, List<String> listed)
    {
        List<String> names = new ArrayList<>();
        if (methodName != null && !methodName.isBlank())
        {
            names.add(methodName);
        }
        for (String name : listed)
        {
            if (!containsIgnoringCase(names, name))
            {
                names.add(name);
            }
        }
        return names;
    }

    /** Whether {@code kept} holds a name {@code name} equals ignoring case (the lookup's rule). */
    private static boolean containsIgnoringCase(List<String> kept, String name)
    {
        for (String each : kept)
        {
            if (each.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Primary approach: Read method using BSL EMF model.
     */
    private static String readMethodViaEmf(ModuleAccess access, String projectName, String modulePath,
        List<String> names, boolean multi)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        return readViaEmf(access, ctx.project(), projectName, modulePath, names, multi);
    }

    /**
     * EMF path over a resolved project: one module load, one file read, one hash.
     *
     * @return the answer, or {@code null} to fall back to the text scan
     */
    String readViaEmf(IProject project, String projectName, String modulePath, List<String> names,
        boolean multi)
    {
        return readViaEmf(access, project, projectName, modulePath, names, multi);
    }

    private static String readViaEmf(ModuleAccess access, IProject project, String projectName, String modulePath,
        List<String> names, boolean multi)
    {
        String label = ModuleAddressAnswer.ofSourcePath(modulePath).label();
        Module module = access.load(project, modulePath);
        if (module == null)
        {
            // EMF not available - return null to trigger fallback
            return null;
        }

        List<Method> modelMethods = new ArrayList<>();
        // A syntax error can end a method's node before its terminator: the saved text is checked then.
        boolean parseIncomplete = BslMethodRecovery.isParseUnverified(module.eResource());
        boolean needsText = parseIncomplete;
        for (String name : names)
        {
            Method method = BslMethodDescription.findMethod(module, name);
            modelMethods.add(method);
            needsText |= method == null;
        }

        // Read file to get actual source lines (getText() may include preceding doc-comments)
        IFile file = access.resolve(project, modulePath);
        List<String> allLines;
        try
        {
            allLines = access.readLines(file);
        }
        catch (Exception e)
        {
            Log.warning("readMethodViaEmf: failed to read file, using getText(): " + e.getMessage()); //$NON-NLS-1$
            return readFromEmfTextOnly(access, modelMethods, projectName, modulePath, multi);
        }

        BslMethodRecovery.TextScan text = needsText ? BslMethodRecovery.scan(allLines) : null;
        List<LocatedMethod> located = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> unbounded = new ArrayList<>();
        for (int i = 0; i < names.size(); i++)
        {
            Method method = modelMethods.get(i);
            BslModuleUtils.MethodSpan corrected = correctedSpan(access, text, parseIncomplete, method);
            if (corrected != null)
            {
                located.add(locateCorrected(access, module, method, allLines, corrected));
            }
            else if (method != null)
            {
                located.add(locateFromModel(access, module, method, allLines));
            }
            else
            {
                LocatedMethod byText = locateByText(text, names.get(i), label, missing, unbounded, multi);
                if (byText != null)
                {
                    located.add(byText);
                }
            }
        }
        if (located.isEmpty())
        {
            return ToolResult.error(notLocated(names, missing, unbounded, label,
                text.availableNames(BslMethodDescription.methodNames(module)))).toJson();
        }

        // Whole-MODULE revision token (not just this method) so the caller can round-trip
        // it into write_module_source's expectedHash. Same canonical text read_module_source
        // hashes (readFileText, \n-normalized) so the tokens agree across both read tools.
        // Best-effort: a re-read failure just omits the field rather than failing the read.
        String contentHash = access.moduleHash(file);

        return render(projectName, modulePath, contentHash, allLines,
            new LookupResult(located, missing, unbounded), multi);
    }

    /**
     * The answer when the file could not be read: one method from its EMF node text (may include its
     * doc-comment), or {@code null} to fall back to the text path.
     */
    private static String readFromEmfTextOnly(ModuleAccess access, List<Method> modelMethods, String projectName,
        String modulePath, boolean multi)
    {
        if (multi)
        {
            // Several sections need real line numbers: let the text path report the read.
            return null;
        }
        // Fallback: use getText() from EMF node (may include doc-comment)
        Method method = modelMethods.get(0);
        if (method == null)
        {
            return null;
        }
        return readMethodFromEmfText(method, access.sourceText(method), projectName, modulePath,
            access.startLine(method), access.endLine(method));
    }

    /** The text's corrected span of a model method, or {@code null} when there is no method, no text or no correction. */
    private static BslModuleUtils.MethodSpan correctedSpan(ModuleAccess access, BslMethodRecovery.TextScan text,
        boolean parseIncomplete, Method method)
    {
        return method == null || text == null ? null
            : text.correctedSpan(parseIncomplete, method.getName(), access.startLine(method), access.endLine(method));
    }

    /** The method the text delimits for a name the model lacks; {@code null} after recording it as unlocated. */
    private static LocatedMethod locateByText(BslMethodRecovery.TextScan text, String name, String label,
        List<String> missing, List<String> unbounded, boolean multi)
    {
        var span = text.find(name);
        if (span == null)
        {
            addUnlocated(text, name, label, missing, unbounded);
            return null;
        }
        return locateFromText(text, span, multi ? span.name : name, true);
    }

    /** A name the text has no span for: not declared, or declared where the text cannot delimit it. */
    private static void addUnlocated(BslMethodRecovery.TextScan text, String name, String label,
        List<String> missing, List<String> unbounded)
    {
        String undelimited = text.unbounded(name, label);
        if (undelimited == null)
        {
            missing.add(name);
        }
        else
        {
            unbounded.add(undelimited);
        }
    }

    /** The error when no requested method could be located: the undelimited ones first, then the absent ones. */
    private static String notLocated(List<String> names, List<String> missing, List<String> unbounded,
        String label, List<String> available)
    {
        if (unbounded.isEmpty())
        {
            return BslMethodDescription.buildMethodsNotFoundResponse(names, label, available);
        }
        StringBuilder message = new StringBuilder(String.join("\n\n", unbounded)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (missing.isEmpty())
        {
            BslMethodDescription.appendAvailableMethods(message, available);
        }
        else
        {
            message.append(BslMethodDescription.buildMethodsNotFoundResponse(missing, label, available));
        }
        return message.toString();
    }

    private static LocatedMethod locateFromModel(ModuleAccess access, Module module, Method method,
        List<String> allLines)
    {
        int startLine = access.startLine(method);
        int from = Math.max(1, BslPreamble.findDocCommentStartLine(allLines, startLine));
        int to = Math.min(allLines.size(), access.endLine(method));
        return new LocatedMethod(method.getName(), method instanceof Function, method.isExport(),
            from, declarationLine(allLines, startLine, to), to, BslRegions.findRegionForLine(allLines, startLine),
            access.footer(module, method));
    }

    /**
     * A line that starts with the Procedure / Function keyword, with an optional Async before it, in both dialects;
     * BSL takes a no-break space for whitespace too. Directives may stand on the keyword's own line before it, as
     * in {@code &Before("Base") Procedure Hook()}.
     */
    private static final Pattern DECLARATION_KEYWORD = Pattern.compile(
        "^[\\s\\u00A0]*(?:&[\\p{L}\\p{N}_]+(?:\\([^)]*\\))?[\\s\\u00A0]+)*+(?:\u0410\u0441\u0438\u043D\u0445[\\s\\u00A0]+|Async[\\s\\u00A0]+)?(?:\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430|\u0424\u0443\u043D\u043A\u0446\u0438\u044F|Procedure|Function)(?![\\p{L}\\p{N}_])", //$NON-NLS-1$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * The Procedure / Function line of a method whose model node starts at {@code nodeStart}: the node also holds
     * the method's directives and the comments between them, so the keyword line is found in the node's own text.
     *
     * @param allLines the module lines
     * @param nodeStart the 1-based first line of the method node
     * @param to the 1-based last line of the method
     * @return the 1-based declaration line, or {@code nodeStart} when the text names no declaration
     */
    static int declarationLine(List<String> allLines, int nodeStart, int to)
    {
        if (nodeStart < 1 || nodeStart > to || to > allLines.size())
        {
            return nodeStart;
        }
        // The node is one method, so its first keyword line is the declaration, whatever follows the keyword:
        // the model also accepts the name or the parenthesis on a later line, and Async on a line of its own.
        List<String> scan = BslSyntaxChecker.maskLiteralsAndComments(allLines.subList(nodeStart - 1, to));
        for (int i = 0; i < scan.size(); i++)
        {
            if (DECLARATION_KEYWORD.matcher(scan.get(i)).find())
            {
                return nodeStart + i;
            }
        }
        return nodeStart;
    }

    /** The model's method with the end line its saved text gives, said so above the interception footer. */
    private static LocatedMethod locateCorrected(ModuleAccess access, Module module, Method method,
        List<String> allLines, BslModuleUtils.MethodSpan span)
    {
        LocatedMethod model = locateFromModel(access, module, method, allLines);
        String notice = "\n> " + BslMethodRecovery.recoveredSpanNotice(span) + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        return new LocatedMethod(model.name, model.function, model.export, model.from, model.declaration,
            Math.min(allLines.size(), span.endLine + 1), model.region,
            model.footer == null ? notice : notice + model.footer);
    }

    private static LocatedMethod locateFromText(BslMethodRecovery.TextScan text, BslModuleUtils.MethodSpan span,
        String name, boolean recovered)
    {
        String region = recovered ? text.region(span)
            : BslRegions.findRegionForLine(text.lines(), span.startLine + 1);
        String notice = recovered ? "\n> " + BslMethodRecovery.recoveredSpanNotice(span) + "\n" : null; //$NON-NLS-1$ //$NON-NLS-2$
        return new LocatedMethod(name, span.isFunction, text.exported(span), span.startLine + 1,
            span.declarationLine + 1, span.endLine + 1, region, notice);
    }

    /**
     * Fallback approach: Read method using text search.
     */
    private static String readMethodViaText(ModuleAccess access, String projectName, String modulePath,
        List<String> names, boolean multi)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        return readViaText(access, ctx.project(), projectName, modulePath, names, multi);
    }

    /**
     * Text-scan path over a resolved project: one file read, one method scan, one hash.
     */
    String readViaText(IProject project, String projectName, String modulePath, List<String> names,
        boolean multi)
    {
        return readViaText(access, project, projectName, modulePath, names, multi);
    }

    private static String readViaText(ModuleAccess access, IProject project, String projectName,
        String modulePath, List<String> names, boolean multi)
    {
        String label = ModuleAddressAnswer.ofSourcePath(modulePath).label();
        try
        {
            IFile file = access.resolve(project, modulePath);
            if (file == null || !file.exists())
            {
                return ToolResult.error("Module " + label + " has no source file. Nothing was read.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }

            List<String> allLines = access.readLines(file);

            BslMethodRecovery.TextScan text = BslMethodRecovery.scan(allLines);
            List<LocatedMethod> located = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            List<String> unbounded = new ArrayList<>();
            for (String name : names)
            {
                BslModuleUtils.MethodSpan span = text.find(name);
                if (span == null)
                {
                    addUnlocated(text, name, label, missing, unbounded);
                    continue;
                }
                // The single-name answer echoes the requested spelling (historical shape);
                // the sections name the method as declared.
                located.add(locateFromText(text, span, multi ? span.name : name, false));
            }
            if (located.isEmpty())
            {
                return ToolResult.error(notLocated(names, missing, unbounded, label, text.names())).toJson();
            }

            // Whole-MODULE revision token (see readViaEmf) for the expectedHash
            // round-trip; same canonical text read_module_source hashes.
            String contentHash = access.moduleHash(file);
            return render(projectName, modulePath, contentHash, allLines,
                new LookupResult(located, missing, unbounded), multi);
        }
        catch (Exception e)
        {
            return ToolResult.error("reading file: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    // ========== Rendering (shared by the EMF and text paths) ==========

    /**
     * One method found in the module, reduced to what the answer prints. Lines are 1-based
     * and inclusive; {@code from} already includes the doc-comment.
     */
    static final class LocatedMethod
    {
        final String name;
        final boolean function;
        final boolean export;
        final int from;
        /** The Procedure / Function line, after the doc comment and directives that start at {@link #from}. */
        final int declaration;
        final int to;
        final String region;
        final String footer;

        LocatedMethod(String name, boolean function, boolean export, int from, int declaration, int to,
            String region, String footer)
        {
            this.name = name;
            this.function = function;
            this.export = export;
            this.from = from;
            this.declaration = declaration;
            this.to = to;
            this.region = region;
            this.footer = footer;
        }
    }

    /**
     * What the lookup of the requested names found.
     *
     * @param located the methods found, in request order
     * @param missing the names the module does not declare
     * @param unbounded the notes on names whose method has no end the text can find
     */
    private record LookupResult(List<LocatedMethod> located, List<String> missing, List<String> unbounded)
    {
    }

    /**
     * Renders the answer: the single-method shape for {@code methodName}, the sectioned shape
     * for {@code methodNames}.
     */
    private static String render(String projectName, String modulePath, String contentHash,
        List<String> allLines, LookupResult lookup, boolean multi)
    {
        List<LocatedMethod> located = lookup.located();
        FrontMatter fm = FrontMatter.create()
            .put(McpKeys.PROJECT_NAME, projectName)
            .putModule(ModuleAddressAnswer.ofSourcePath(modulePath));
        if (contentHash != null)
        {
            fm.put(KEY_CONTENT_HASH, contentHash);
        }
        StringBuilder sb = new StringBuilder();
        // A name the module declares more than once (#987): the lookup returns the first declaration, and the
        // answer says so instead of passing it off as the only one.
        List<BslDuplicateMethods.Group> repeated = BslDuplicateMethods.find(allLines);
        if (!multi)
        {
            return renderLocatedMethod(allLines, located, fm, sb, repeated);
        }

        fm.put(KEY_TOTAL_LINES, allLines.size())
            .put(KEY_METHODS_FOUND, located.size());
        if (!lookup.missing().isEmpty())
        {
            fm.putList(KEY_METHODS_NOT_FOUND, lookup.missing());
        }
        for (String note : lookup.unbounded())
        {
            sb.append("> ").append(note).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (int i = 0; i < located.size(); i++)
        {
            LocatedMethod method = located.get(i);
            if (i > 0)
            {
                sb.append('\n');
            }
            sb.append("### ").append(method.name).append('\n'); //$NON-NLS-1$
            sb.append(typeOf(method));
            if (method.export)
            {
                sb.append(SUMMARY_SEPARATOR).append(KEY_EXPORT);
            }
            sb.append(SUMMARY_SEPARATOR).append("lines ").append(method.from).append('-').append(method.to); //$NON-NLS-1$
            if (method.declaration != method.from)
            {
                sb.append(SUMMARY_SEPARATOR).append("declared at ").append(method.declaration); //$NON-NLS-1$
            }
            if (method.region != null)
            {
                sb.append(SUMMARY_SEPARATOR).append("region ").append(method.region); //$NON-NLS-1$
            }
            sb.append('\n');
            BslDuplicateMethods.Group group = BslDuplicateMethods.groupOf(repeated, method.name);
            if (group != null)
            {
                appendDuplicateNotice(sb, group, method);
            }
            appendBody(sb, allLines, method);
        }
        return fm.wrapContent(sb.toString());
    }

    private static String renderLocatedMethod(List<String> allLines, List<LocatedMethod> located, FrontMatter fm,
        StringBuilder sb, List<BslDuplicateMethods.Group> repeated)
    {
        LocatedMethod method = located.get(0);
        fm.put(KEY_METHOD, method.name)
            .put("type", typeOf(method)) //$NON-NLS-1$
            .put(KEY_EXPORT, method.export)
            .put(KEY_START_LINE, method.from)
            .put(KEY_END_LINE, method.to)
            .put(KEY_DECLARATION_LINE, method.declaration)
            .put(KEY_TOTAL_LINES, allLines.size());
        if (method.region != null)
        {
            fm.put(KEY_REGION, method.region);
        }
        BslDuplicateMethods.Group group = BslDuplicateMethods.groupOf(repeated, method.name);
        if (group != null)
        {
            List<String> ranges = new ArrayList<>();
            for (BslDuplicateMethods.Declaration declaration : group.declarations)
            {
                ranges.add(declaration.range());
            }
            fm.putList(KEY_DUPLICATE_DECLARATIONS, ranges);
            appendDuplicateNotice(sb, group, method);
        }
        appendBody(sb, allLines, method);
        return fm.wrapContent(sb.toString());
    }

    /**
     * The notice above a method whose name the module declares more than once (#987): every declaration's lines,
     * which one is shown, and what the repetition means.
     */
    private static void appendDuplicateNotice(StringBuilder sb, BslDuplicateMethods.Group group, LocatedMethod method)
    {
        StringBuilder ranges = new StringBuilder();
        String shown = null;
        for (BslDuplicateMethods.Declaration declaration : group.declarations)
        {
            if (ranges.length() > 0)
            {
                ranges.append(", "); //$NON-NLS-1$
            }
            ranges.append(declaration.range());
            if (shown == null && declaration.line >= method.from && declaration.line <= method.to)
            {
                shown = declaration.range();
            }
        }
        sb.append("> '").append(group.name).append("' is declared ").append(group.declarations.size()) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" times in this module (lines ").append(ranges).append(')'); //$NON-NLS-1$
        if (shown != null)
        {
            sb.append("; shown: lines ").append(shown); //$NON-NLS-1$
        }
        sb.append(". ").append(group.meaning()) //$NON-NLS-1$
            .append(" Read another one with read_module_source startLine/endLine.\n\n"); //$NON-NLS-1$
    }

    /** The {@code ```bsl} fence with the method's lines, then the interception footer if any. */
    private static void appendBody(StringBuilder sb, List<String> allLines, LocatedMethod method)
    {
        sb.append(BSL_FENCE_OPEN);
        for (int i = method.from - 1; i < method.to; i++)
        {
            sb.append(allLines.get(i)).append('\n');
        }
        sb.append(FENCE_CLOSE);
        if (method.footer != null)
        {
            sb.append(method.footer);
        }
    }

    private static String typeOf(LocatedMethod method)
    {
        return method.function ? TYPE_FUNCTION : TYPE_PROCEDURE;
    }

    // ========== Helper methods ==========


    /**
     * Computes the WHOLE-module optimistic-lock token for the {@code expectedHash}
     * round-trip into write_module_source. Reads the same canonical text
     * read_module_source hashes ({@code readFileText}, {@code \n}-normalized) so a method
     * read and a module read of the same file yield the same token. Best-effort: a read
     * failure returns {@code null} so the field is simply omitted rather than failing the
     * method read.
     *
     * @param file the module file
     * @return the token, or {@code null} when the file could not be read
     */
    private static String computeModuleHash(IFile file)
    {
        try
        {
            return ContentHash.of(BslModuleText.readFileText(file).replace("\r\n", "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (Exception e)
        {
            Log.warning("read_method_source: contentHash unavailable: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Fallback: format method source from EMF getText() when file reading fails.
     * Note: getText() may include doc-comments, so line numbers may be inaccurate.
     */
    private static String readMethodFromEmfText(Method method, String sourceText, String projectName,
        String modulePath, int startLine, int endLine)
    {
        String typeStr = method instanceof Function ? TYPE_FUNCTION : TYPE_PROCEDURE; //$NON-NLS-1$ //$NON-NLS-2$

        FrontMatter fm = FrontMatter.create()
            .put(McpKeys.PROJECT_NAME, projectName)
            .putModule(ModuleAddressAnswer.ofSourcePath(modulePath))
            .put(KEY_METHOD, method.getName())
            .put("type", typeStr) //$NON-NLS-1$
            .put(KEY_EXPORT, method.isExport())
            .put(KEY_START_LINE, startLine)
            .put(KEY_END_LINE, endLine);
        if (sourceText != null)
        {
            List<String> nodeLines = List.of(sourceText.split("\\r\\n|\\n|\\r", -1)); //$NON-NLS-1$
            // The node text starts with the hidden text before the method (line break, blank lines, doc comment)
            // and ends at endLine, so its lines are counted back from there; the line breaks are the ones the
            // parser counts. A node with no keyword line gives startLine, never a line of the hidden text.
            fm.put(KEY_DECLARATION_LINE, Math.max(startLine,
                endLine - nodeLines.size() + declarationLine(nodeLines, 1, nodeLines.size())));
        }

        StringBuilder sb = new StringBuilder();
        if (sourceText != null)
        {
            sb.append(BSL_FENCE_OPEN);
            sb.append(sourceText);
            if (!sourceText.endsWith("\n")) //$NON-NLS-1$
            {
                sb.append('\n');
            }
            sb.append(FENCE_CLOSE);
        }

        return fm.wrapContent(sb.toString());
    }

    // ========== Module access (seam) ==========

    /**
     * Where the tool reads the module from. The platform implementation delegates to the
     * shared {@link BslModuleUtils} / {@link InterceptionUtils} helpers; tests count the calls
     * to prove one load, one read and one hash per call however many names are requested.
     */
    interface ModuleAccess
    {
        /** @return the parsed module, or {@code null} when the BSL model is unavailable */
        Module load(IProject project, String modulePath);

        /** @return the module file (may not exist) */
        IFile resolve(IProject project, String modulePath);

        /** @return the module's lines */
        List<String> readLines(IFile file) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions

        /** @return the whole-module {@code contentHash}, or {@code null} when unreadable */
        String moduleHash(IFile file);

        /** @return the 1-based line of the method keyword */
        int startLine(Method method);

        /** @return the 1-based last line of the method */
        int endLine(Method method);

        /** @return the interception footer, or {@code null} */
        String footer(Module module, Method method);

        /** @return the method node's own text, or {@code null}; read only when the module file cannot be */
        default String sourceText(Method method)
        {
            return BslSourceLocations.getSourceText(method);
        }
    }

    /** The production access to one resolved module file: the EDT BSL model and the workspace file. */
    private static ModuleAccess platformAccess(IFile moduleFile)
    {
        return new ModuleAccess()
        {
            @Override
            public Module load(IProject project, String modulePath)
            {
                return BslModuleModels.loadModuleOrThrowOnRestart(moduleFile);
            }

            @Override
            public IFile resolve(IProject project, String modulePath)
            {
                return moduleFile;
            }

            @Override
            public List<String> readLines(IFile file) throws Exception
            {
                return BslModuleText.readFileLines(file);
            }

            @Override
            public String moduleHash(IFile file)
            {
                return computeModuleHash(file);
            }

            @Override
            public int startLine(Method method)
            {
                return BslSourceLocations.getStartLine(method);
            }

            @Override
            public int endLine(Method method)
            {
                return BslSourceLocations.getEndLine(method);
            }

            @Override
            public String footer(Module module, Method method)
            {
                return InterceptionUtils.methodFooter(module, method);
            }
        };
    }
}
