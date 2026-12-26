/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.InterceptionUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslPreamble;
import com.ditrix.edt.mcp.server.utils.BslRegions;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;

/**
 * Tool to navigate to the definition of a symbol (method, metadata object).
 * Resolves references like "CommonModuleName.MethodName" to the actual definition location
 * with source code, signature, and the module that declares it.
 *
 * This is the semantic "Go to Definition" — the inverse of find_references.
 * Instead of finding all usages, it finds where a symbol is defined.
 */
public class GoToDefinitionTool implements IMcpTool
{
    public static final String NAME = "go_to_definition"; //$NON-NLS-1$

    /** Input param: the symbol to resolve (qualified method, bare method, or metadata FQN). */
    private static final String KEY_SYMBOL = "symbol"; //$NON-NLS-1$

    /** Opening fence for a BSL code block. */
    private static final String BSL_CODE_FENCE_OPEN = "```bsl\n"; //$NON-NLS-1$

    /** Closing fence for a code block. */
    private static final String CODE_FENCE_CLOSE = "```\n"; //$NON-NLS-1$

    private static final String BASE_NOTICE = "> Declared in the base configuration.\n\n"; //$NON-NLS-1$

    record MethodLookup(String definition, List<String> names)
    {
    }

    /** A method found in a module's saved text: the scan and the method's span in it. */
    private record TextHit(BslMethodRecovery.TextScan text, BslModuleUtils.MethodSpan span)
    {
    }

    @FunctionalInterface
    interface BaseModuleReader
    {
        MethodLookup read(IProject project, Module module, BiFunction<IProject, Module, MethodLookup> lookup);
    }

    private final BiFunction<IProject, String, Module> moduleLoader;
    private final BaseModuleReader baseModuleReader;
    /** The same extension-interception footer as read_method_source. */
    private final BiFunction<Module, Method, String> interceptionFooter;

    public GoToDefinitionTool()
    {
        this(BslModuleModels::loadModuleOrThrowOnRestart,
            (project, module, lookup) -> InterceptionUtils.readSourceModule(project, module, NAME, lookup),
            InterceptionUtils::methodFooter);
    }

    GoToDefinitionTool(BiFunction<IProject, String, Module> moduleLoader)
    {
        this(moduleLoader, (project, module, lookup) -> null);
    }

    GoToDefinitionTool(BiFunction<IProject, String, Module> moduleLoader, BaseModuleReader baseModuleReader)
    {
        this(moduleLoader, baseModuleReader, (module, method) -> null);
    }

    GoToDefinitionTool(BiFunction<IProject, String, Module> moduleLoader, BaseModuleReader baseModuleReader,
        BiFunction<Module, Method, String> interceptionFooter)
    {
        this.moduleLoader = moduleLoader;
        this.baseModuleReader = baseModuleReader;
        this.interceptionFooter = interceptionFooter;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Locate the source definition of a BSL symbol or metadata object. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('go_to_definition')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        JsonSchemaBuilder schema = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name", true) //$NON-NLS-1$
            .stringProperty(KEY_SYMBOL,
                "'ModuleName.MethodName', bare 'MethodName' (needs fqn, the module it is declared in), or " + //$NON-NLS-1$
                "metadata FQN 'Catalog.Products'", true); //$NON-NLS-1$
        return ModuleAddressSchema.addModule(schema, false)
            .booleanProperty("includeSource", //$NON-NLS-1$
                "Include the source body (default true)") //$NON-NLS-1$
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
        String symbol = JsonUtils.extractStringArgument(params, KEY_SYMBOL);
        if (symbol != null && !symbol.isEmpty())
        {
            String safeName = symbol.replace(".", "-").toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$
            return "definition-" + safeName + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "definition.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err == null)
        {
            err = JsonUtils.requireArgument(params, KEY_SYMBOL,
                ". Pass 'ModuleName.MethodName' or a metadata FQN such as 'Catalog.Products'."); //$NON-NLS-1$
        }
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String symbol = JsonUtils.extractStringArgument(params, KEY_SYMBOL);
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
        boolean moduleNamed = fqn != null && !fqn.isEmpty();

        boolean includeSource = JsonUtils.extractBooleanArgument(params, "includeSource", true); //$NON-NLS-1$

        // An unqualified method name (no dot) cannot be located without a module.
        if (symbol != null && !symbol.contains(".") && !moduleNamed) //$NON-NLS-1$
        {
            return ToolResult.error("fqn is required for an unqualified method name like '" //$NON-NLS-1$
                + symbol + "': pass the object whose module declares it (e.g. fqn='CommonModule.Calc', or " //$NON-NLS-1$
                + "fqn='Document.SalesOrder' with moduleType='ObjectModule'). Or pass a qualified " //$NON-NLS-1$
                + "'ModuleName.MethodName' or a metadata FQN like 'Catalog.Products'.").toJson(); //$NON-NLS-1$
        }

        IFile moduleFile = null;
        if (moduleNamed)
        {
            ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params,
                ProjectContext.of(projectName), ModuleAddressArguments.Need.EXISTING_FILE);
            if (!target.ok())
            {
                return target.errorJson();
            }
            moduleFile = target.module().file();
        }
        IFile contextModule = moduleFile;

        // Execute on the calling thread inside a BM read; EDT resolves BSL off the UI thread. An
        // EDT context-restart failure is retried once by the dispatcher.
        return ReadToolExecution.dispatchReadToolOnCaller(projectName, settleProjectName(projectName),
            "Error resolving definition", //$NON-NLS-1$
            () -> SavedModuleSource.noteUnsavedEditors(() -> ReadToolExecution.parseOnHost(projectName, NAME,
                () -> resolveDefinition(projectName, symbol, contextModule, includeSource))),
            e -> ToolResult.error(e.getMessage()).toJson());
    }

    /**
     * The project whose scope a restart retry must settle. An extension's adopted module is read from
     * its base project, so the restart artifact can come from the base, whose search scope (the base
     * plus its dependents) also covers the extension. Any other project settles as itself.
     *
     * @param projectName the requested project
     * @return the base project's name for a dependent project with a wired base, else
     *         {@code projectName}
     */
    static String settleProjectName(String projectName)
    {
        if (projectName == null || projectName.isEmpty())
        {
            return projectName;
        }
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return projectName;
        }
        IProject base = ExtensionOriginUtils.resolveBaseProject(ctx.project());
        return chooseSettleProject(projectName, base == null ? null : base.getName(),
            base == null ? ExtensionOriginUtils.declaredBaseProjectName(ctx.project()) : null);
    }

    /**
     * The project to settle before the retry: the runtime base when it is wired, else the base the
     * project DECLARES in its manifest (the runtime parent is unwired exactly while the context
     * restarts), else the project itself.
     *
     * @param projectName the requested project
     * @param runtimeBase the wired runtime parent's name, or {@code null}
     * @param declaredBase the manifest's {@code Base-Project}, or {@code null}
     * @return the project whose search scope the retry waits for
     */
    static String chooseSettleProject(String projectName, String runtimeBase, String declaredBase)
    {
        if (runtimeBase != null && !runtimeBase.isEmpty())
        {
            return runtimeBase;
        }
        if (declaredBase != null && !declaredBase.isEmpty())
        {
            return declaredBase;
        }
        return projectName;
    }

    // ========== Main resolution logic ==========

    /**
     * Main entry point for definition resolution.
     * Dispatches to appropriate resolver based on symbol format.
     */
    private String resolveDefinition(String projectName, String symbol, IFile moduleFile, boolean includeSource)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        IProject project = ctx.project();

        // Normalize Russian metadata type names: "Документ.Встреча" -> "Document.Встреча"
        symbol = MetadataTypeUtils.normalizeFqn(symbol);

        // Parse symbol: split by "."
        String[] parts = symbol.split("\\.", 2); //$NON-NLS-1$

        if (parts.length == 2)
        {
            // Two-part symbol: "ModuleName.MethodName" or "Catalog.Products"
            return resolveTwoPartSymbol(project, projectName, parts[0], parts[1], includeSource);
        }
        else
        {
            // Single-part symbol: "MethodName" - needs the module it is declared in
            return resolveSinglePartSymbol(project, projectName, symbol, moduleFile, includeSource);
        }
    }

    /**
     * Resolves a two-part symbol like "CommonModuleName.MethodName" or "Catalog.Products".
     *
     * Resolution order:
     * 1. Try as CommonModule method (most common case for AI)
     * 2. Try as metadata object FQN (Catalog.Products, Document.SalesOrder, etc.)
     */
    private String resolveTwoPartSymbol(IProject project, String projectName, String firstPart,
                                         String secondPart, boolean includeSource)
    {
        // Get configuration
        IConfigurationProvider configProvider = EdtAccess.projects().getConfigurationProvider();
        if (configProvider == null)
        {
            return ToolResult.error("Configuration provider not available").toJson(); //$NON-NLS-1$
        }

        Configuration config = configProvider.getConfiguration(project);
        // The ROOT to resolve against, not the configuration: this tool ADVERTISES every type in
        // the shared catalogue (see buildNotFoundResponse's "Supported Metadata Types"), which
        // now includes ExternalDataProcessor / ExternalReport - so it has to be able to resolve
        // them where they live, or it promises what it cannot do (issue #309 review round 2).
        MetadataScope scope = MetadataScope.of(project, config);
        if (scope.externalRootUnavailable())
        {
            return ToolResult.error(ProjectContext.unreadableExternalRootMessage(projectName)).toJson();
        }
        if (config == null && !scope.isExternalObjects())
        {
            return ToolResult.error("Could not get configuration for project").toJson(); //$NON-NLS-1$
        }

        // 1. Try as CommonModule method: firstPart = module name, secondPart = method name.
        // NOT for an external-objects project, linked or not. It holds no common modules of its
        // own, and there `config` is the BASE configuration: searching it would find the base's
        // module and then look for that module's .bsl inside THIS project - answering "Module
        // not found: src/CommonModules/X/Module.bsl" about a path the caller never named, or, if
        // such a path happened to exist here, serving an unrelated local file under the base
        // module's identity. No parent object takes part in this project's answer (issue #309).
        CommonModule commonModule = scope.isExternalObjects() || config == null
            ? null : findCommonModuleByName(config, firstPart);
        if (commonModule != null)
        {
            BslModuleAddress cmAddress = BslModuleAddress.parse(
                MetadataTypeUtils.MetadataTypeInfo.COMMON_MODULE.getEnglishSingular() + '.' + commonModule.getName(),
                null);
            return resolveMethodInModule(project, projectName,
                BslModuleFiles.resolveAddressedModuleFile(project, cmAddress), secondPart, includeSource,
                commonModule.getName());
        }

        // 2. Try as metadata object FQN: firstPart = type, secondPart = name
        MdObject mdObject = scope.findObject(firstPart, secondPart);
        if (mdObject != null)
        {
            return formatMetadataDefinition(project, projectName, mdObject, firstPart);
        }

        // 3. Nothing found — provide suggestions
        return buildNotFoundResponse(scope, firstPart, secondPart);
    }

    /**
     * Resolves a single-part symbol (method name) within the context module.
     */
    private String resolveSinglePartSymbol(IProject project, String projectName, String methodName,
                                            IFile moduleFile, boolean includeSource)
    {
        if (moduleFile == null)
        {
            return ToolResult.error("fqn is required when symbol is an unqualified method name: pass the " + //$NON-NLS-1$
                   "object whose module declares it (e.g. fqn='CommonModule.Calc') " + //$NON-NLS-1$
                   "or use qualified name 'ModuleName.MethodName'.").toJson(); //$NON-NLS-1$
        }

        return resolveMethodInModule(project, projectName, moduleFile, methodName, includeSource, null);
    }

    // ========== Method resolution ==========

    /**
     * Resolves a method definition within a specific BSL module.
     * Returns full definition info including source code.
     */
    String resolveMethodInModule(IProject project, String projectName, IFile moduleFile,
                                          String methodName, boolean includeSource, String qualifiedPrefix)
    {
        // Load module via EMF
        Module module = moduleLoader.apply(project, sourcePathOf(moduleFile));
        if (module == null)
        {
            // EMF not available - try text-based fallback
            return resolveMethodViaText(projectName, moduleFile, methodName, includeSource, qualifiedPrefix);
        }

        MethodLookup local = lookupInModule(projectName, moduleFile, module, methodName,
            includeSource, qualifiedPrefix, false);
        if (local.definition() != null)
        {
            return local.definition();
        }

        MethodLookup base = baseModuleReader.read(project, module, (baseProject, source) -> {
            var resource = source.eResource();
            String path = resource == null || resource.getURI() == null ? null : resource.getURI().toPlatformString(true);
            if (path == null || !path.startsWith("/" + baseProject.getName() + "/")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                throw Refusals.state("Cannot locate the source of '" + moduleLabel(moduleFile) //$NON-NLS-1$
                    + "' in base project '" + baseProject.getName() //$NON-NLS-1$
                    + "'. Use list_modules on the base project to check the module."); //$NON-NLS-1$
            }
            IFile baseFile = baseProject.getFile(new Path(path.substring(baseProject.getName().length() + 2)));
            // EDT's source module can lag behind a base edit; the base project's own load is current.
            Module current = moduleLoader.apply(baseProject, sourcePathOf(baseFile));
            if (current == null)
            {
                return lookupInSavedText(baseProject.getName(), baseFile, methodName, includeSource, qualifiedPrefix);
            }
            return lookupInModule(baseProject.getName(), baseFile,
                current, methodName, includeSource, qualifiedPrefix, true);
        });
        if (base != null && base.definition() != null)
        {
            return base.definition();
        }
        StringBuilder error = new StringBuilder(
            BslMethodDescription.buildTextMethodNotFoundResponse(methodName, moduleLabel(moduleFile), local.names()));
        if (base != null)
        {
            error.append("\nBase configuration\n\n"); //$NON-NLS-1$
            BslMethodDescription.appendAvailableMethods(error, base.names());
        }
        return ToolResult.error(error.toString()).toJson();
    }

    /** The base module could not be loaded now: only its saved text is current. */
    private static MethodLookup lookupInSavedText(String baseProjectName, IFile baseFile, String methodName,
        boolean includeSource, String qualifiedPrefix)
    {
        String label = moduleLabel(baseFile);
        BslMethodRecovery.TextScan text = BslMethodRecovery.scanSavedModule(baseFile, label);
        var span = text == null ? null : text.find(methodName);
        String unbounded = span == null && text != null ? text.unbounded(methodName, label) : null;
        if (unbounded != null)
        {
            return new MethodLookup(ToolResult.error(unbounded).toJson(), List.of());
        }
        if (span == null)
        {
            return new MethodLookup(null, text == null ? List.of() : text.names());
        }
        return new MethodLookup(formatTextDefinition(baseProjectName, baseFile, includeSource,
            qualifiedPrefix, new TextHit(text, span), true, "Span read from the base module's saved source text: EDT could not " //$NON-NLS-1$
                + "load the base module now."), List.of()); //$NON-NLS-1$
    }

    private MethodLookup lookupInModule(String projectName, IFile moduleFile, Module module,
        String methodName, boolean includeSource, String qualifiedPrefix, boolean base)
    {
        String label = moduleLabel(moduleFile);
        Method method = BslMethodDescription.findMethod(module, methodName);
        if (method != null)
        {
            return new MethodLookup(formatMethodDefinition(projectName, moduleFile, method,
                includeSource, qualifiedPrefix, base) + Objects.toString(interceptionFooter.apply(module, method), ""), //$NON-NLS-1$
                List.of());
        }

        BslMethodRecovery.TextScan text = BslMethodRecovery.scanSavedModule(moduleFile, label);
        List<String> modelNames = BslMethodDescription.methodNames(module);
        var span = text == null ? null : text.find(methodName);
        if (span != null)
        {
            return new MethodLookup(formatTextDefinition(projectName, moduleFile, includeSource,
                qualifiedPrefix, new TextHit(text, span), base, BslMethodRecovery.recoveredSpanNotice(span)),
                List.of());
        }
        String unbounded = text == null ? null : text.unbounded(methodName, label);
        if (unbounded != null)
        {
            return new MethodLookup(ToolResult.error(unbounded).toJson(), List.of());
        }
        return new MethodLookup(null, text == null ? modelNames : text.availableNames(modelNames));
    }

    /**
     * Formats method definition result with optional source code.
     */
    private String formatMethodDefinition(String projectName, IFile file,
        Method method, boolean includeSource, String qualifiedPrefix, boolean base)
    {
        int startLine = BslSourceLocations.getStartLine(method);
        int endLine = BslSourceLocations.getEndLine(method);
        String typeStr = method instanceof Function ? "Function" : "Procedure"; //$NON-NLS-1$ //$NON-NLS-2$

        // Read source from file
        List<String> allLines = null;
        try
        {
            allLines = BslModuleText.readFileLines(file);
        }
        catch (Exception e)
        {
            Log.warning("Failed to read file for source: " + e.getMessage()); //$NON-NLS-1$
        }

        // A syntax error inside the body can end EDT's method node before its terminator.
        String notice = null;
        if (allLines != null && BslMethodRecovery.isParseUnverified(method.eResource()))
        {
            var corrected = BslMethodRecovery.scan(allLines).correctedSpan(true, method.getName(), startLine, endLine);
            if (corrected != null)
            {
                endLine = corrected.endLine + 1;
                notice = BslMethodRecovery.recoveredSpanNotice(corrected);
            }
        }

        // Include doc-comment block above the method
        int from = startLine;
        int to = endLine;
        if (allLines != null)
        {
            int docStart = findDocCommentStart(allLines, startLine);
            from = Math.max(1, docStart);
            to = Math.min(allLines.size(), endLine);
        }

        // Find containing region
        String region = allLines != null ? BslRegions.findRegionForLine(allLines, startLine) : null;

        // Build frontmatter
        FrontMatter fm = FrontMatter.create()
            .put(McpKeys.PROJECT_NAME, projectName)
            .putModule(ModuleAddressAnswer.ofFile(file))
            .put("method", method.getName()) //$NON-NLS-1$
            .put("type", typeStr) //$NON-NLS-1$
            .put("export", method.isExport()) //$NON-NLS-1$
            .put("startLine", from) //$NON-NLS-1$
            .put("endLine", to); //$NON-NLS-1$

        if (allLines != null)
        {
            fm.put("totalLines", allLines.size()); //$NON-NLS-1$
        }

        if (region != null)
        {
            fm.put("region", region); //$NON-NLS-1$
        }

        if (qualifiedPrefix != null)
        {
            fm.put("qualifiedName", qualifiedPrefix + "." + method.getName()); //$NON-NLS-1$ //$NON-NLS-2$
        }

        return fm.wrapContent((base ? BASE_NOTICE : "") //$NON-NLS-1$
            + (notice != null ? "> " + notice + "\n\n" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + buildMethodSource(includeSource, allLines, from, to, method));
    }

    /**
     * Builds the fenced BSL source block for {@link #formatMethodDefinition}. When {@code includeSource}
     * is false the result is empty. The preferred source is the {@code [from, to]} slice of the file
     * lines; if the file could not be read ({@code allLines == null}) it falls back to the method's EMF
     * {@code getText()}. Pure string assembly, no side effects.
     */
    private static String buildMethodSource(boolean includeSource, List<String> allLines, int from, int to,
        Method method)
    {
        StringBuilder sb = new StringBuilder();
        if (includeSource)
        {
            if (allLines != null)
            {
                sb.append(BSL_CODE_FENCE_OPEN);
                for (int i = from - 1; i < to; i++)
                {
                    sb.append(allLines.get(i)).append('\n');
                }
                sb.append(CODE_FENCE_CLOSE);
            }
            else
            {
                // Fallback: use EMF getText()
                String sourceText = BslSourceLocations.getSourceText(method);
                if (sourceText != null)
                {
                    sb.append(BSL_CODE_FENCE_OPEN);
                    sb.append(sourceText);
                    if (!sourceText.endsWith("\n")) //$NON-NLS-1$
                    {
                        sb.append('\n');
                    }
                    sb.append(CODE_FENCE_CLOSE);
                }
            }
        }
        return sb.toString();
    }

    /**
     * Fallback: resolves method definition via text-based parsing.
     * Used when EMF model is not available.
     */
    private String resolveMethodViaText(String projectName, IFile file,
                                         String methodName, boolean includeSource, String qualifiedPrefix)
    {
        String label = moduleLabel(file);
        if (!file.exists())
        {
            return ToolResult.error("Module '" + label + "' has no source file in project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use list_modules to find the modules that exist.").toJson(); //$NON-NLS-1$
        }

        try
        {
            var text = BslMethodRecovery.scan(BslModuleText.readFileLines(file));
            var span = text.find(methodName);
            String unbounded = span == null ? text.unbounded(methodName, label) : null;
            if (unbounded != null)
            {
                return ToolResult.error(unbounded).toJson();
            }
            if (span == null)
            {
                return ToolResult.error(BslMethodDescription.buildTextMethodNotFoundResponse(
                    methodName, label, text.names())).toJson();
            }
            return formatTextDefinition(projectName, file, includeSource, qualifiedPrefix,
                new TextHit(text, span), false, null);
        }
        catch (Exception e)
        {
            return ToolResult.error("Error reading file: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    private static String formatTextDefinition(String projectName, IFile file, boolean includeSource,
        String qualifiedPrefix, TextHit hit, boolean base, String notice)
    {
        BslMethodRecovery.TextScan text = hit.text();
        BslModuleUtils.MethodSpan span = hit.span();
        boolean recovered = notice != null;
        int from = span.startLine + 1;
        int to = span.endLine + 1;
        String region = recovered ? text.region(span) : BslRegions.findRegionForLine(text.lines(), from);
        String type = span.isFunction ? "Function" : "Procedure"; //$NON-NLS-1$ //$NON-NLS-2$
        FrontMatter fm = FrontMatter.create()
            .put(McpKeys.PROJECT_NAME, projectName)
            .putModule(ModuleAddressAnswer.ofFile(file))
            .put("method", span.name) //$NON-NLS-1$
            .put("type", type); //$NON-NLS-1$
        if (recovered)
        {
            fm.put("export", text.exported(span)); //$NON-NLS-1$
        }
        fm.put("startLine", from).put("endLine", to).put("totalLines", text.lines().size()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (region != null)
        {
            fm.put("region", region); //$NON-NLS-1$
        }
        if (qualifiedPrefix != null)
        {
            fm.put("qualifiedName", qualifiedPrefix + "." + span.name); //$NON-NLS-1$ //$NON-NLS-2$
        }

        return fm.wrapContent((base ? BASE_NOTICE : "") //$NON-NLS-1$
            + (recovered ? "> " + notice + "\n\n" : "") //$NON-NLS-1$ //$NON-NLS-2$
            + buildMethodSource(includeSource, text.lines(), from, to, null));
    }

    // ========== Metadata resolution ==========

    /**
     * Finds a CommonModule by name (case-insensitive).
     */
    private CommonModule findCommonModuleByName(Configuration config, String name)
    {
        if (name == null || config == null)
        {
            return null;
        }

        for (CommonModule cm : config.getCommonModules())
        {
            if (name.equalsIgnoreCase(cm.getName()))
            {
                return cm;
            }
        }

        return null;
    }

    /**
     * Formats a metadata object definition result.
     * Includes the object type and its available modules.
     */
    private String formatMetadataDefinition(IProject project, String projectName,
                                             MdObject mdObject, String typeName)
    {
        String collectionFolder = getCollectionFolder(typeName);

        FrontMatter fm = FrontMatter.create()
            .put(McpKeys.PROJECT_NAME, projectName)
            .put("kind", "MetadataObject") //$NON-NLS-1$ //$NON-NLS-2$
            .put("type", typeName) //$NON-NLS-1$
            .put("name", mdObject.getName()); //$NON-NLS-1$

        StringBuilder sb = new StringBuilder();

        // List available BSL modules for this object
        if (collectionFolder != null)
        {
            String basePath = collectionFolder + "/" + mdObject.getName(); //$NON-NLS-1$
            List<String> modules = collectAvailableBslModules(project, basePath);

            if (!modules.isEmpty())
            {
                sb.append("### Available Modules\n\n"); //$NON-NLS-1$
                for (String module : modules)
                {
                    sb.append("- ").append(module).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            else
            {
                sb.append("No BSL modules found for this object.\n"); //$NON-NLS-1$
            }
        }

        sb.append("\n*Use `get_metadata_details` for full object properties, " + //$NON-NLS-1$
                  "or `read_module_source`/`read_method_source` with fqn and moduleType to read a module.*\n"); //$NON-NLS-1$

        return fm.wrapContent(sb.toString());
    }

    /**
     * Collects all .bsl modules under a metadata object directory.
     */
    private List<String> collectAvailableBslModules(IProject project, String basePath)
    {
        List<String> modules = new ArrayList<>();
        org.eclipse.core.resources.IContainer folder = project.getFolder(new Path("src").append(basePath)); //$NON-NLS-1$
        if (!folder.exists())
        {
            return modules;
        }

        try
        {
            collectBslFilesRecursive(folder, modules, basePath);
        }
        catch (Exception e)
        {
            Log.error("Error collecting BSL modules: " + basePath, e); //$NON-NLS-1$
        }
        return modules;
    }

    private void collectBslFilesRecursive(org.eclipse.core.resources.IContainer container,
                                           List<String> modules, String basePath)
        throws Exception
    {
        for (org.eclipse.core.resources.IResource member : container.members())
        {
            if (member instanceof IFile)
            {
                IFile file = (IFile) member;
                if (file.getName().endsWith(BslModuleAddress.BSL_EXTENSION))
                {
                    modules.add(moduleLabel(file));
                }
            }
            else if (member instanceof org.eclipse.core.resources.IContainer)
            {
                collectBslFilesRecursive((org.eclipse.core.resources.IContainer) member, modules, basePath);
            }
        }
    }

    /**
     * Maps a metadata type name to the collection folder in src/.
     * Delegates to {@link MetadataTypeUtils}.
     */
    private String getCollectionFolder(String typeName)
    {
        return MetadataTypeUtils.getDirectoryName(typeName);
    }

    // ========== Not-found helper ==========

    /**
     * Names the project that could hold {@code name} as a common module, when the caller asked an
     * EXTERNAL-OBJECTS project - which never has common modules of its own. Without it the answer
     * is a truthful dead end: no suggestions can come from this root, and the module the caller
     * means is almost always in the base configuration. Appends nothing for any other project kind.
     */
    private void appendExternalProjectHint(StringBuilder sb, MetadataScope scope, String name)
    {
        if (scope.project() != null && ExtensionOriginUtils.isExtensionProject(scope.project()))
        {
            sb.append(ExtensionOriginUtils.extensionScope("This extension's symbols",
                ExtensionOriginUtils.baseProjectName(scope.project())));
            return;
        }
        if (!scope.isExternalObjects())
        {
            return;
        }
        sb.append("This is an external-objects project: it holds no common modules. "); //$NON-NLS-1$
        String baseProject = scope.baseProjectName();
        if (baseProject != null)
        {
            sb.append("`").append(name).append("` may be a common module of the ") //$NON-NLS-1$ //$NON-NLS-2$
              .append("base configuration project '").append(baseProject) //$NON-NLS-1$
              .append("' - ask go_to_definition there.\n\n"); //$NON-NLS-1$
        }
        else
        {
            sb.append("It is not linked to a base configuration either, so there is no ") //$NON-NLS-1$
              .append("project here that could hold `").append(name).append("`.\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Builds a helpful not-found response with suggestions.
     * If firstPart is a recognized metadata type, shows similar objects of that type.
     * Otherwise, shows similar common modules.
     */
    private String buildNotFoundResponse(MetadataScope scope,
                                          String firstPart, String secondPart)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Symbol not found: ").append(firstPart).append(".").append(secondPart).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        if (MetadataTypeUtils.isMetadataTypeName(firstPart))
        {
            // firstPart is a recognized metadata type — show similar objects of that type
            String englishType = MetadataTypeUtils.toEnglishSingular(firstPart);
            sb.append("The type '").append(firstPart).append("' was recognized as '") //$NON-NLS-1$ //$NON-NLS-2$
              .append(englishType).append("', but object '").append(secondPart) //$NON-NLS-1$
              .append("' was not found.\n\n"); //$NON-NLS-1$

            List<String> similar = scope.findSimilarObjects(englishType, secondPart, 10);
            if (!similar.isEmpty())
            {
                sb.append("### Did you mean?\n\n"); //$NON-NLS-1$
                for (String name : similar)
                {
                    sb.append("- ").append(englishType).append(".").append(name).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                }
                sb.append("\n"); //$NON-NLS-1$
            }
            // A common module may be NAMED like a metadata type (a base module called Catalog),
            // and the type branch wins the dispatch - so without this the caller of
            // `Catalog.SomeMethod` hears only "no such Catalog object" and is never told that the
            // module of that name lives in the base project. Not for a standalone type: an
            // ExternalDataProcessor miss is about this project, and common modules are noise there.
            MetadataTypeUtils.MetadataTypeInfo info = MetadataTypeUtils.resolve(firstPart);
            if (info == null || !info.isStandalone())
            {
                appendExternalProjectHint(sb, scope, firstPart);
            }
            // Both directions of a type/root mismatch, in one call: the catalogue is global, so
            // this tool advertises ExternalDataProcessor to a CONFIGURATION project too - and a
            // bare "object was not found" there implies the object could exist here if only the
            // name were right. Empty string when the type does fit this root.
            String mismatch = scope.addressingHint(firstPart);
            if (!mismatch.isEmpty())
            {
                sb.append(mismatch.trim()).append("\n\n"); //$NON-NLS-1$
            }
        }
        else
        {
            appendSimilarCommonModules(sb, scope, firstPart);
        }

        // Suggest metadata types
        sb.append("### Supported Metadata Types\n\n"); //$NON-NLS-1$
        sb.append(String.join(", ", MetadataTypeUtils.getAllEnglishSingularNames())); //$NON-NLS-1$
        sb.append("\n\n"); //$NON-NLS-1$
        sb.append("Russian metadata type names are also supported "); //$NON-NLS-1$
        sb.append("(\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A, \u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442, \u0420\u0435\u0433\u0438\u0441\u0442\u0440\u0421\u0432\u0435\u0434\u0435\u043D\u0438\u0439, etc.).\n\n"); //$NON-NLS-1$ // Справочник, Документ, РегистрСведений

        sb.append("**Tip:** For methods in non-common modules, name the module that declares them:\n"); //$NON-NLS-1$
        sb.append("`go_to_definition(symbol='MethodName', fqn='Document.SalesOrder', moduleType='ObjectModule')`\n"); //$NON-NLS-1$

        return ToolResult.error(sb.toString()).toJson();
    }

    /** The not-found advice when {@code firstPart} is not a metadata type: similar common modules. */
    private void appendSimilarCommonModules(StringBuilder sb, MetadataScope scope, String firstPart)
    {
        // firstPart is not a metadata type — suggest similar common modules
        List<String> similarModules = scope.findSimilarObjects(
            "CommonModule", firstPart, 10); //$NON-NLS-1$
        if (!similarModules.isEmpty())
        {
            sb.append("### Similar Common Modules\n\n"); //$NON-NLS-1$
            for (String name : similarModules)
            {
                sb.append("- ").append(name).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append("\n"); //$NON-NLS-1$
        }
        appendExternalProjectHint(sb, scope, firstPart);
    }

    // ========== Utility ==========

    /** The module file's path relative to its project's {@code src} folder, as the module loader takes it. */
    private static String sourcePathOf(IFile file)
    {
        return file.getProjectRelativePath().removeFirstSegments(1).toString();
    }

    /** How the answer names a module: {@code Catalog.Goods ObjectModule}. */
    private static String moduleLabel(IFile file)
    {
        return ModuleAddressAnswer.ofFile(file).label();
    }

    /**
     * Scans backwards from the method keyword line to find the start of a doc-comment block.
     * BSL doc-comments are consecutive lines starting with //.
     *
     * @param allLines all file lines (0-indexed list)
     * @param methodKeywordLine 1-based line number of the method keyword
     * @return 1-based line number where the doc-comment starts
     */
    private int findDocCommentStart(List<String> allLines, int methodKeywordLine)
    {
        // Delegate to the shared ADJACENCY-policy helper (stop at first blank or
        // non-comment line) so all read-tools share one boundary rule.
        return BslPreamble.findDocCommentStartLine(allLines, methodKeywordLine);
    }
}
