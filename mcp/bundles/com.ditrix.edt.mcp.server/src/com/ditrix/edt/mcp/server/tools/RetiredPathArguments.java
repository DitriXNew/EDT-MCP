/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Refuses a module-path or object-name argument a tool no longer takes. Dispatch only warns about an unknown argument of a
 * read-only tool; a retired path is refused instead, because the call would otherwise run on some other module or
 * on none, and its answer would read as the answer for the path.
 */
public final class RetiredPathArguments
{
    /** The module-path and object-name parameters that {@code fqn} + {@code moduleType} replaced. */
    static final Set<String> NAMES = Set.of("modulePath", "modulePaths", "fromModulePath", "filePath", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "objectName", "formName", "commandName"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** The migration advice every refusal ends with. */
    static final String ADVICE = " A module is addressed by fqn (the object that owns it, e.g. 'CommonModule.Calc' or " //$NON-NLS-1$
        + "'Catalog.Goods') and moduleType (omit it when the object has only one module)."; //$NON-NLS-1$

    private RetiredPathArguments()
    {
    }

    /**
     * @param toolName the tool name
     * @param inputSchema the tool's input schema
     * @param params the call's arguments
     * @return the refusal text naming every unknown argument, or {@code null} when no retired path was passed
     */
    public static String refusal(String toolName, String inputSchema, Map<String, String> params)
    {
        if (params == null)
        {
            return null;
        }
        List<String> unknown = UnknownArguments.find(toolName, inputSchema, new LinkedHashMap<String, Object>(params));
        return unknown.stream().noneMatch(NAMES::contains) ? null
            : UnknownArguments.refusal(toolName, inputSchema, unknown) + ADVICE;
    }
}
