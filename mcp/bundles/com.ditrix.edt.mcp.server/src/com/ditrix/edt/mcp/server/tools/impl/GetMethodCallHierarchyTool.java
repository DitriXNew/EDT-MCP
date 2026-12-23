/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallHierarchyService;
import com.ditrix.edt.mcp.server.tools.hierarchy.HierarchyRequest;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;

/**
 * Tool to find method call hierarchy - who calls this method (callers)
 * or what this method calls (callees).
 * <p>
 * BSL method calls are not stored as cross-references in the index, so callers are found the
 * way EDT itself does: text-prefilter the modules that mention the method name, then parse only
 * those and match each invocation to this exact method via its resolved AST feature entries
 * (with a call-qualifier fallback when the resolver has not populated them). Callees are
 * collected by walking the target method's own AST.
 * <p>
 * The aggregated {@code direction='outgoing'} mode is a clean-room implementation inspired by the
 * idea behind edt-bridge's {@code edt_outgoing_calls} tool (Apache-2.0); no source was copied.
 */
public class GetMethodCallHierarchyTool implements IMcpTool
{
    public static final String NAME = "get_method_call_hierarchy"; //$NON-NLS-1$

    private final CallHierarchyService service;

    public GetMethodCallHierarchyTool()
    {
        this(BslModuleModels::loadModuleOrThrowOnRestart);
    }

    GetMethodCallHierarchyTool(java.util.function.BiFunction<IProject, String, Module> moduleLoader)
    {
        this(moduleLoader, new BslCallTargetResolver());
    }

    GetMethodCallHierarchyTool(java.util.function.BiFunction<IProject, String, Module> moduleLoader,
        BslCallTargetResolver callResolver)
    {
        this.service = new CallHierarchyService(moduleLoader, callResolver);
    }

    GetMethodCallHierarchyTool(java.util.function.BiFunction<IProject, String, Module> moduleLoader,
        BslCallTargetResolver callResolver,
        java.util.function.BiFunction<Module, Method, String> interceptionFooter)
    {
        this.service = new CallHierarchyService(moduleLoader, callResolver, interceptionFooter);
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Trace which BSL methods call a method or are called by it; optional depth walks " //$NON-NLS-1$
            + "the chain transitively for impact analysis (callers only, max " + HierarchyRequest.MAX_DEPTH //$NON-NLS-1$
            + "). Finds STATIC invocations only, so a complete result does not prove nothing else " //$NON-NLS-1$
            + "calls the method. Parameters and examples: get_tool_guide('get_method_call_hierarchy')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true), true) //$NON-NLS-1$
            .stringProperty(HierarchyRequest.KEY_METHOD_NAME,
                "Name of the procedure/function (case-insensitive). " //$NON-NLS-1$
                + "Required for direction 'callers'/'callees'; optional for 'outgoing' " //$NON-NLS-1$
                + "(omit to aggregate the whole module).", false) //$NON-NLS-1$
            .enumProperty(HierarchyRequest.KEY_DIRECTION,
                "'callers' = who calls this method, 'callees' = what it calls, 'outgoing' = " //$NON-NLS-1$
                    + "aggregated distinct call targets (module-wide when methodName is omitted).", //$NON-NLS-1$
                HierarchyRequest.KEY_CALLERS, "callees", HierarchyRequest.KEY_OUTGOING) //$NON-NLS-1$
            .stringProperty(HierarchyRequest.KEY_EXT_API_PREFIX,
                "For direction 'outgoing': literal call-qualifier prefix (case-insensitive) that " //$NON-NLS-1$
                + "flags a target as an external service API. Default: the 1C region name " //$NON-NLS-1$
                + "'\u041f\u0440\u043e\u0433\u0440\u0430\u043c\u043c\u043d\u044b\u0439" //$NON-NLS-1$
                + "\u0418\u043d\u0442\u0435\u0440\u0444\u0435\u0439\u0441" //$NON-NLS-1$
                + "\u0421\u0435\u0440\u0432\u0438\u0441\u0430'.") //$NON-NLS-1$
            .integerProperty(HierarchyRequest.KEY_DEPTH,
                "Call-chain levels to walk, for direction 'callers' ONLY. Default 1 (single hop, " //$NON-NLS-1$
                + "unchanged output); max " + HierarchyRequest.MAX_DEPTH + " (a larger value is clamped, a smaller " //$NON-NLS-1$ //$NON-NLS-2$
                + "than 1 becomes 1). Above 1 the result changes shape: one row per UNIQUE caller " //$NON-NLS-1$
                + "with its Level and the row it was reached Via, and 'limit' then caps the callers " //$NON-NLS-1$
                + "accepted and stops the walk there, so it cannot report a true total.") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT,
                "Max results. Default: 100, max: 500. For callers it is also an execution budget: depth 1 " //$NON-NLS-1$
                + "stops once this many call sites are found and reports the total as 'at least N'; " //$NON-NLS-1$
                + "depth>1 caps the unique callers accepted.") //$NON-NLS-1$
            .booleanProperty(HierarchyRequest.KEY_EXACT_TOTAL,
                "Callers with depth 1 only. Default false. true walks every candidate module to report " //$NON-NLS-1$
                + "the exact total (rows stay capped by limit); slow on a large configuration.") //$NON-NLS-1$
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
        // Normalize the same way service.execute() does so a padded value like " outgoing " yields the
        // outgoing file name (not the generic fallback) and no whitespace leaks into the name.
        String methodName = HierarchyRequest.normalizeArg(JsonUtils.extractStringArgument(params, HierarchyRequest.KEY_METHOD_NAME));
        String direction = HierarchyRequest.normalizeArg(JsonUtils.extractStringArgument(params, HierarchyRequest.KEY_DIRECTION));
        if (methodName != null && !methodName.isEmpty())
        {
            return "call-hierarchy-" + methodName.toLowerCase(Locale.ROOT) + //$NON-NLS-1$
                   "-" + (direction != null ? direction : HierarchyRequest.KEY_CALLERS) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Module-wide outgoing scope has no method name; keep a distinct, descriptive file name.
        if (direction != null && HierarchyRequest.KEY_OUTGOING.equalsIgnoreCase(direction))
        {
            return "call-hierarchy-outgoing.md"; //$NON-NLS-1$
        }
        return "call-hierarchy.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return service.execute(params);
    }
}
