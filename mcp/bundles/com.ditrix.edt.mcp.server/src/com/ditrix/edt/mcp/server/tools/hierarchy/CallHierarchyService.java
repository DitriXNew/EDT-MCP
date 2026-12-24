/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.CallerNode;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.TransitiveContext;
import com.ditrix.edt.mcp.server.tools.hierarchy.HierarchyRequest.RequestArgs;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.InterceptionUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;

/** Dispatches hierarchy reads and scopes caller searches to the selected project. */
public final class CallHierarchyService
{
    private final DirectCallers direct;

    public CallHierarchyService(java.util.function.BiFunction<IProject, String, Module> moduleLoader,
        BslCallTargetResolver callResolver)
    {
        this(moduleLoader, callResolver, InterceptionUtils::methodFooter);
    }

    /**
     * @param interceptionFooter the extension-interception footer of the asked method, as read_method_source
     *     appends it; answers {@code null} when the method neither intercepts nor is intercepted
     */
    public CallHierarchyService(java.util.function.BiFunction<IProject, String, Module> moduleLoader,
        BslCallTargetResolver callResolver, BiFunction<Module, Method, String> interceptionFooter)
    {
        this.moduleLoader = moduleLoader;
        this.callResolver = callResolver;
        this.interceptionFooter = interceptionFooter;
        this.direct = new DirectCallers(callResolver);
    }

    static final String NAME = "get_method_call_hierarchy"; //$NON-NLS-1$

    final java.util.function.BiFunction<IProject, String, Module> moduleLoader;
    private final BslCallTargetResolver callResolver;
    private final BiFunction<Module, Method, String> interceptionFooter;

    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        // Trim these three so a whitespace-only value is treated as absent (defaults to callers /
        // whole-module scope / default prefix) and a padded value like " outgoing " still routes.
        String methodName = HierarchyRequest.normalizeArg(JsonUtils.extractStringArgument(params, HierarchyRequest.KEY_METHOD_NAME));
        String direction = HierarchyRequest.normalizeArg(JsonUtils.extractStringArgument(params, HierarchyRequest.KEY_DIRECTION));
        String extApiPrefix = HierarchyRequest.normalizeArg(JsonUtils.extractStringArgument(params, HierarchyRequest.KEY_EXT_API_PREFIX));
        int limit = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, 100);
        int depth = JsonUtils.extractIntArgument(params, HierarchyRequest.KEY_DEPTH, HierarchyRequest.DEFAULT_DEPTH);
        boolean exactTotal = JsonUtils.extractBooleanArgument(params, HierarchyRequest.KEY_EXACT_TOTAL, false);

        // methodName is optional (only required for callers/callees); require it manually below
        // after we have parsed and validated direction, so the guard can honour 'outgoing'.
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.FQN);
        if (err != null)
        {
            return err;
        }

        // Normalize + validate direction/methodName/extApiPrefix/depth; a non-null result is an error JSON.
        RequestArgs request = new RequestArgs(direction, methodName, extApiPrefix, limit, depth);
        request.exactTotal = exactTotal;
        String validationError = HierarchyRequest.validateRequest(request);
        if (validationError != null)
        {
            return validationError;
        }
        ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
            ModuleAddressArguments.Need.EXISTING_FILE);
        if (!target.ok())
        {
            return target.errorJson();
        }
        IFile moduleFile = target.module().file();

        // Caller searches run as BM read slices so that BM writers get gaps (see runCallerSearch).
        if (request.depth > HierarchyRequest.DEFAULT_DEPTH)
        {
            return runCallerSearch(projectName, moduleFile, request);
        }

        if (HierarchyRequest.KEY_CALLERS.equals(request.direction))
        {
            return findCallers(projectName, moduleFile, request.methodName, request.limit, request.exactTotal);
        }
        return runDirectionRead(projectName, moduleFile, request);
    }

    /**
     * @param file a module file of the project
     * @return its path relative to the project's {@code src} folder, as the module loader and candidate scan key it
     */
    static String sourcePathOf(IFile file)
    {
        return file.getProjectRelativePath().removeFirstSegments(1).toString();
    }

    /**
     * Runs the direction dispatch on the calling thread inside one BM read and returns its rendered
     * result. The module is parsed into a resource set of this call alone.
     *
     * @param projectName the EDT project name (already validated as present)
     * @param moduleFile the resolved module file
     * @param request the normalized/validated request arguments
     * @return the rendered Markdown, or a {@link ToolResult#error} JSON string on failure
     */
    private String runDirectionRead(String projectName, IFile moduleFile, RequestArgs request)
    {
        return ReadToolExecution.dispatchReadToolOnCaller(projectName, "Error finding call hierarchy", //$NON-NLS-1$
            () -> SavedModuleSource.noteUnsavedEditors(() -> ReadToolExecution.parseOnHost(projectName, NAME,
                () -> dispatch(projectName, moduleFile, request))),
            e -> ToolResult.error(e.getMessage()).toJson());
    }

    /**
     * Routes a normalized non-caller request to the outgoing or callees finder. Must be
     * called inside the BM read of {@link #runDirectionRead}.
     *
     * @param projectName the EDT project name
     * @param moduleFile the resolved module file
     * @param request the normalized/validated request arguments
     * @return the rendered result of the selected finder
     */
    private String dispatch(String projectName, IFile moduleFile, RequestArgs request)
    {
        String dir = request.direction;
        if (HierarchyRequest.KEY_OUTGOING.equals(dir))
        {
            return OutgoingCalls.findOutgoing(moduleLoader, projectName, moduleFile, request.methodName,
                request.extApiPrefix, request.limit, interceptionFooter);
        }
        return Callees.findCallees(moduleLoader, projectName, moduleFile, request.methodName, request.limit,
            interceptionFooter);
    }

    /**
     * Finds all callers of the specified method.
     * <p>
     * BSL method invocations are linked by name through scoping and are not stored as ordinary
     * cross-references in the index, so the generic Xtext reference finder cannot see them. We
     * mirror EDT's own strategy: text-prefilter the .bsl modules whose source mentions the method
     * name, parse only those, and match each invocation to this exact method by its resolved
     * feature entry (falling back to the call qualifier when the resolver left entries empty).
     */
    private String findCallers(String projectName, IFile moduleFile, String methodName, int limit,
        boolean exactTotal)
    {
        RequestArgs request =
            new RequestArgs(HierarchyRequest.KEY_CALLERS, methodName, null, limit, HierarchyRequest.DEFAULT_DEPTH);
        request.exactTotal = exactTotal;
        return runCallerSearch(projectName, moduleFile, request);
    }

    /**
     * Searches direct or transitive callers and renders the corresponding table.
     * <p>
     * Caller searches at every depth run on the calling thread. The text prefilter of the
     * project's sources touches no model at all; the parse-and-match half runs in chunks, each
     * inside its own BM read and heavy-parse slot ({@link ReadToolExecution#parseOnHost}). Holding
     * one read for a whole multi-level walk would keep BM writers waiting for up to the entire time
     * budget, and a clock check cannot preempt a chunk that has already started.
     *
     * @param projectName the EDT project name
     * @param moduleFile the module DECLARING the method
     * @param request the normalized caller request (depth already clamped)
     * @return the rendered Markdown, or a {@link ToolResult#error} JSON string on failure
     */
    private String runCallerSearch(String projectName, IFile moduleFile, RequestArgs request)
    {
        // Charge scope capture and any root retry to the same search budget.
        final long callStartedNanos = System.nanoTime();
        try
        {
            // Capture the base before host dispatch/BM reads; inner catches must not discover it.
            ProjectContext ctx = ProjectContext.of(projectName);
            IProject base = ctx.exists() ? ExtensionOriginUtils.resolveBaseProject(ctx.project()) : null;
            String baseName;
            if (base != null)
            {
                baseName = base.getName();
            }
            else
            {
                baseName = ctx.exists() ? ExtensionOriginUtils.declaredBaseProjectName(ctx.project()) : null;
            }
            String settleProject = baseName == null || baseName.isEmpty() ? projectName : baseName;
            return ProjectRestartEvidence.withReadScope(projectName, settleProject,
                () -> SavedModuleSource.noteUnsavedEditors(
                    () -> runScopedCallerSearch(projectName, settleProject, moduleFile, request, callStartedNanos)));
        }
        catch (Exception e)
        {
            return callerSearchFailure(projectName, e);
        }
    }

    /** The caller thread and every host slice share the same captured requested/base scope. */
    private String runScopedCallerSearch(String projectName, String settleProject,
        IFile moduleFile, RequestArgs request, long callStartedNanos)
    {
        try
        {
            ProjectContext ctx = ProjectContext.of(projectName);
            if (!ctx.exists())
            {
                return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
            }

            RootResolution root = new RootResolution();
            // Only the root resolution is retried on an EDT context restart (the same settle,
            // pause and answer as every other read tool): it runs before the traversal budget
            // starts, but its time (pause, settle, second attempt) is charged to the same 45 s budget
            // through callStartedNanos. Null means resolved.
            String rootFailure = ReadToolExecution.dispatchReadToolOnCaller(projectName, settleProject,
                "Error resolving call-hierarchy root", //$NON-NLS-1$
                () -> ReadToolExecution.parseOnHost(projectName, NAME, () -> {
                    resolveRoot(ctx.project(), moduleFile, request.methodName, root);
                    return root.error;
                }),
                e -> ToolResult.error(e.getMessage()).toJson());
            if (rootFailure != null)
            {
                return rootFailure;
            }

            // Capture the host-aware slice executor only after the root has passed validation.
            var readExecutor = transitiveExecutor(projectName);
            TransitiveContext context =
                new TransitiveContext(ctx.project(), projectName, root.resourceSet, readExecutor, callResolver,
                    root.initialResources);
            long deadline = CallerExpansion.transitiveDeadlineNanos(callStartedNanos);
            BooleanSupplier expired = () -> System.nanoTime() - deadline >= 0;

            CallerNode rootPayload = new CallerNode(sourcePathOf(moduleFile), root.methodName, root.methodUri, 0, root.exported);
            // An extension interceptor is not a caller: callers match by name, so the footer names it.
            String footer = Objects.toString(root.interception, ""); //$NON-NLS-1$
            if (request.depth == HierarchyRequest.DEFAULT_DEPTH)
            {
                return direct.findSingleHopCallers(context, rootPayload, request.limit, request.exactTotal, expired)
                    + footer;
            }
            CallGraphTraversal.Node rootNode =
                new CallGraphTraversal.Node(root.methodUri.toString(), rootPayload, true);

            // The remaining budget is deliberately not used to stop a level early: a level is one
            // pass over the sources, and cutting it mid-pass would make WHICH callers survive depend
            // on file traversal order. The level is collected whole and the engine trims it in a
            // deterministic order instead.
            CallGraphTraversal.Result result = CallGraphTraversal.traverse(rootNode, request.depth,
                request.limit, expired,
                (frontier, remainingBudget, stillRunning) -> CallerExpansion.expandCallers(context, frontier, stillRunning));

            return CallerReport.formatTransitiveCallersOutput(sourcePathOf(moduleFile), root.methodName, request, result)
                + CallerReport.gapTables(context.unresolved.values(), context.unverified) + footer;
        }
        catch (Exception e)
        {
            return callerSearchFailure(projectName, e);
        }
    }

    /** Called inside the search scope for slice failures, or with the known name for setup failures. */
    private String callerSearchFailure(String projectName, Exception failure)
    {
        String reason = PlatformFailures.restartReason(failure, projectName);
        Refusals.log("Error finding transitive call hierarchy", failure, reason); //$NON-NLS-1$
        return reason != null ? ReadToolExecution.restartingError(projectName, failure)
            : ToolResult.error(failure.getMessage()).toJson();
    }

    /**
     * Resolves the method being asked about, inside the root's BM read. Writes either an error JSON or the
     * root identity into {@code out}; an unexpected failure propagates to the caller.
     *
     * @param project the EDT project
     * @param moduleFile the resolved module file
     * @param methodName the requested method name (case-insensitive)
     * @param out the holder to populate
     */
    private void resolveRoot(IProject project, IFile moduleFile, String methodName, RootResolution out)
    {
        // No catch: a failure propagates to ReadToolExecution.dispatchReadTool (the caller), which
        // logs it, retries the EDT context-restart one and maps every other one to an error JSON.
        Module module = moduleLoader.apply(project, sourcePathOf(moduleFile));
        if (module == null)
        {
            out.error = CandidateModules.moduleLoadFailure(moduleFile);
            return;
        }
        Method method = BslMethodDescription.findMethod(module, methodName);
        if (method == null)
        {
            out.error = ToolResult.error(CallerReport
                .missingMethod(module, moduleFile, methodName)).toJson();
            return;
        }
        if (method.eResource() == null || method.eResource().getResourceSet() == null)
        {
            out.error = ToolResult.error("BSL resource set not available").toJson(); //$NON-NLS-1$
            return;
        }
        out.methodUri = EcoreUtil.getURI(method);
        out.exported = method.isExport();
        // The DECLARED spelling, not the caller's: BSL names are case-insensitive, and the
        // heading should show the method as its module writes it.
        out.methodName = method.getName() != null ? method.getName() : methodName;
        out.resourceSet = method.eResource().getResourceSet();
        out.initialResources = List.copyOf(out.resourceSet.getResources());
        out.interception = interceptionFooter.apply(module, method);
    }

    /** Holder for the resolution of the method the walk starts from. */
    private static final class RootResolution
    {
        String error;
        String interception;
        boolean exported;
        URI methodUri;
        String methodName;
        ResourceSet resourceSet;
        List<Resource> initialResources = List.of();
    }

    private static java.util.function.Consumer<Runnable> transitiveExecutor(String projectName)
    {
        var host = ProjectRestartEvidence.propagateReadScope(ReadToolExecution::dispatchOnCaller);
        return work -> host.accept(() -> ReadToolExecution.parseOnHost(projectName, NAME,
            () -> { work.run(); return null; }));
    }
}
