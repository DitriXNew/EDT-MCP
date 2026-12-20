/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

import java.util.Collection;
import java.util.Set;

/**
 * The path and object-name parameters that {@code fqn} + {@code moduleType} replaced. Dispatch refuses one passed
 * as an unknown argument to ANY tool, read-only included ({@link UnknownArguments#refuses}): the call would otherwise
 * run on some other module or on all of them, and its answer would read as the answer for the path.
 */
public final class RetiredPathArguments
{
    /** The retired parameter names. */
    public static final Set<String> NAMES = Set.of("modulePath", "modulePaths", "fromModulePath", "filePath", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "module", "fileMask", "formPath", "templatePath", "objectName", "formName", "commandName"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$

    /** The migration advice a refusal naming a retired parameter ends with. */
    static final String ADVICE = " A module is addressed by fqn (the object that owns it, e.g. 'CommonModule.Calc' or " //$NON-NLS-1$
        + "'Catalog.Goods') and moduleType (omit it when the object has only one module); a form or template by " //$NON-NLS-1$
        + "its fqn, e.g. 'Catalog.Goods.Form.Item'."; //$NON-NLS-1$

    private RetiredPathArguments()
    {
    }

    /**
     * @param unknown the unknown argument names of a call
     * @return whether any of them is a retired parameter
     */
    public static boolean anyIn(Collection<String> unknown)
    {
        return unknown.stream().anyMatch(NAMES::contains);
    }
}
