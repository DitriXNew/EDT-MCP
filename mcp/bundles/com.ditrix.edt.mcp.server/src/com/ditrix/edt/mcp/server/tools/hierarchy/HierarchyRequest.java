/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.Pagination;

/** Normalizes the requested direction, method and traversal limits. */
public final class HierarchyRequest
{
    private HierarchyRequest()
    {
    }

    /** Input param: name of the procedure/function to analyze. */
    public static final String KEY_METHOD_NAME = "methodName"; //$NON-NLS-1$

    /** Input param: hierarchy direction ('callers', 'callees' or 'outgoing'). */
    public static final String KEY_DIRECTION = "direction"; //$NON-NLS-1$

    /** Direction value: callers (who calls this method). */
    public static final String KEY_CALLERS = "callers"; //$NON-NLS-1$

    /** Direction value: aggregated outgoing calls (distinct call targets). */
    public static final String KEY_OUTGOING = "outgoing"; //$NON-NLS-1$

    /** Input param: literal call-qualifier prefix that flags a call as an external service API. */
    public static final String KEY_EXT_API_PREFIX = "extApiPrefix"; //$NON-NLS-1$

    /** Input param: how many call-chain levels to walk (1 = the single hop this tool always did). */
    public static final String KEY_DEPTH = "depth"; //$NON-NLS-1$

    /** Input param: callers at depth 1 walk every candidate for the exact total. */
    public static final String KEY_EXACT_TOTAL = "exactTotal"; //$NON-NLS-1$

    /**
     * Default {@link #KEY_DEPTH}: one hop, rendered as individual call sites. A larger effective
     * depth selects the distinct-caller renderer. Both searches share the time/read-slice bounds.
     */
    public static final int DEFAULT_DEPTH = 1;

    /**
     * Hard ceiling on {@link #KEY_DEPTH}.
     *
     * <p>Five is what the impact question actually needs ("what breaks 3-5 levels up") and what the
     * cost model can pay for: one level is one pass over the project's sources, so the ceiling is
     * also the multiplier on the most expensive part of the call. Past it the caller set of a real
     * configuration approaches "everything that transitively touches this module", which the node
     * budget would truncate anyway - so a higher ceiling would advertise a reach that neither the
     * budget nor the transport can deliver.
     */
    public static final int MAX_DEPTH = 5;

    /**
     * Default {@link #KEY_EXT_API_PREFIX} value: the Cyrillic 1C region name that conventionally
     * marks a module's service programming interface ("ProgrammnyyInterfeysServisa"). Encoded via
     * {@code \\uXXXX} escapes per project rule #7 (never a raw UTF-8 literal in source).
     * Package-visible so the headless unit tests can assert the default without a UTF-8 literal.
     */
    public static final String DEFAULT_EXT_API_PREFIX =
        "\u041f\u0440\u043e\u0433\u0440\u0430\u043c\u043c\u043d\u044b\u0439" //$NON-NLS-1$
        + "\u0418\u043d\u0442\u0435\u0440\u0444\u0435\u0439\u0441" //$NON-NLS-1$
        + "\u0421\u0435\u0440\u0432\u0438\u0441\u0430"; //$NON-NLS-1$

    /**
     * Trims a raw input argument and folds a blank result to {@code null} so a whitespace-only value
     * is treated as absent. Shared by {@link CallHierarchyService#execute(Map)} and {@link GetMethodCallHierarchyTool#getResultFileName(Map)} so
     * both see the same normalized {@code direction}/{@code methodName}. No-op for already-clean,
     * non-null values.
     *
     * @param s the raw argument (may be {@code null})
     * @return the trimmed value, or {@code null} when {@code s} is {@code null} or blank
     */
    public static String normalizeArg(String s)
    {
        if (s == null)
        {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /**
     * Normalizes {@code direction} (blank → callers, lower-cased) and validates it, applies the
     * callers/callees methodName guard, defaults a blank {@code extApiPrefix} and clamps the limit.
     * On success the normalized values are written back into {@code request}; on failure the ready
     * error JSON is returned and {@code request} is left partially normalized (unused by the caller).
     *
     * @param request the mutable request holder to normalize in place
     * @return {@code null} when the arguments are valid, otherwise the {@link ToolResult#error} JSON
     */
    static String validateRequest(RequestArgs request)
    {
        String direction = request.direction;
        direction = direction == null || direction.isEmpty() ? KEY_CALLERS : direction.toLowerCase(Locale.ROOT);
        request.direction = direction;

        if (!isDirection(direction))
        {
            return ToolResult.error("direction must be 'callers', 'callees' or 'outgoing'").toJson(); //$NON-NLS-1$
        }

        return validateMethodSelector(request, direction);
    }

    private static boolean isDirection(String direction)
    {
        return KEY_CALLERS.equals(direction) || "callees".equals(direction) || KEY_OUTGOING.equals(direction);
    }

    private static String validateMethodSelector(RequestArgs request, String direction)
    {
        if ((request.methodName == null || request.methodName.trim().isEmpty())
            && !KEY_OUTGOING.equals(direction))
        {
            return ToolResult.error("methodName is required for callers/callees" //$NON-NLS-1$
                + ". Use get_module_structure to list the module's procedures and functions.").toJson(); //$NON-NLS-1$
        }

        if (request.extApiPrefix == null || request.extApiPrefix.isEmpty())
        {
            request.extApiPrefix = DEFAULT_EXT_API_PREFIX;
        }

        request.limit = Pagination.clampLimit(request.limit, 500);

        // Clamp first, then judge: a depth that clamps back to 1 asks for the single hop, which every
        // direction supports. Only an EFFECTIVE depth above 1 is a transitive request, and that is
        // callers-only (see the guide: the callees path does not resolve a call to its defining
        // module at all, so recursing it would invent a dependency graph rather than report one).
        request.depth = Math.min(Math.max(DEFAULT_DEPTH, request.depth), MAX_DEPTH);
        if (request.depth > DEFAULT_DEPTH && !KEY_CALLERS.equals(direction))
        {
            return ToolResult.error(KEY_DEPTH + " above " + DEFAULT_DEPTH //$NON-NLS-1$
                + " is supported for direction '" + KEY_CALLERS + "' only, not '" + direction //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Reason: '" + direction + "' reports the raw invocation names it finds and does" //$NON-NLS-1$ //$NON-NLS-2$
                + " not resolve them to the modules that define them, so there is nothing sound to" //$NON-NLS-1$
                + " recurse into. Use direction '" + KEY_CALLERS + "' for transitive impact analysis," //$NON-NLS-1$ //$NON-NLS-2$
                + " or drop " + KEY_DEPTH + " for a single hop.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (request.exactTotal && (!KEY_CALLERS.equals(direction) || request.depth > DEFAULT_DEPTH))
        {
            return ToolResult.error(KEY_EXACT_TOTAL + "=true applies to direction '" + KEY_CALLERS //$NON-NLS-1$
                + "' with " + KEY_DEPTH + " " + DEFAULT_DEPTH + " only. With " + KEY_DEPTH + ">" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + DEFAULT_DEPTH + " 'limit' bounds the walk itself, so no exact total exists; 'callees' and" //$NON-NLS-1$
                + " 'outgoing' always report their full count. Drop " + KEY_EXACT_TOTAL + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * Mutable holder for the normalized/validated request arguments, threaded from
     * {@link CallHierarchyService#execute(Map)} through {@link #validateRequest} and {@link CallHierarchyService#dispatch}. Bundling them
     * keeps the individual method signatures small without changing any value.
     */
    static final class RequestArgs
    {
        String direction;
        final String methodName;
        String extApiPrefix;
        int limit;

        /** Callers at depth 1: walk every candidate for the exact total. */
        boolean exactTotal;

        /** The effective depth after clamping into {@code [DEFAULT_DEPTH, MAX_DEPTH]}. */
        int depth;

        /** The depth exactly as asked for, kept so the header can admit that it was clamped. */
        final int requestedDepth;

        RequestArgs(String direction, String methodName, String extApiPrefix, int limit, int depth)
        {
            this.direction = direction;
            this.methodName = methodName;
            this.extApiPrefix = extApiPrefix;
            this.limit = limit;
            this.depth = depth;
            this.requestedDepth = depth;
        }
    }
}
