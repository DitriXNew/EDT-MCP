/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com.ditrix.edt.mcp.server.tools.doc.PlatformHelpTree.MemberKind;

/** Renders a global method and its documented overloads. */
final class PlatformBuiltinMarkdown
{
    private PlatformBuiltinMarkdown()
    {
    }

    /** The syntax helper files global functions under this bilingual tree node. */
    private static final String GLOBAL_CONTEXT_HELP_NAME = "Global context"; //$NON-NLS-1$

    /**
     * Builds markdown documentation for a built-in method.
     */
    static String buildBuiltinMethodDocumentation(Method method, boolean useRussian, PlatformHelpService help)
    {
        StringBuilder sb = new StringBuilder();

        appendBuiltinMethodHeader(sb, method, useRussian);
        PlatformHelpPage page = help.memberPage(GLOBAL_CONTEXT_HELP_NAME, MemberKind.METHOD, method.getName(),
            method.getNameRu(), method.getCode());
        PlatformMemberMarkdown.appendDescription(sb, page.description());

        // Parameter sets (overloads)
        EList<ParamSet> paramSets = method.getParamSet();
        appendBuiltinParamSets(sb, paramSets, useRussian, page);

        // Use the same syntax-helper page as the method and parameter descriptions.
        EList<TypeItem> retValTypes = method.getRetValType();
        String documentedReturn = page.returnValue();
        if (retValTypes != null && !retValTypes.isEmpty())
        {
            sb.append("## Return Type\n\n"); //$NON-NLS-1$
            sb.append("**Returns:** ").append(PlatformParameters.joinTypeNames(retValTypes, useRussian)); //$NON-NLS-1$
            if (documentedReturn != null)
            {
                sb.append(" - ").append(documentedReturn); //$NON-NLS-1$
            }
            sb.append("\n\n"); //$NON-NLS-1$
        }
        else if (documentedReturn != null)
        {
            sb.append("## Return Type\n\n**Returns (from the platform documentation):** ") //$NON-NLS-1$
                .append(documentedReturn).append("\n\n"); //$NON-NLS-1$
        }
        PlatformMemberMarkdown.appendReadFailure(sb, help);

        return sb.toString();
    }

    /**
     * Appends the title, category and return/procedure flag header of a built-in method.
     */
    private static void appendBuiltinMethodHeader(StringBuilder sb, Method method, boolean useRussian)
    {
        // Method header
        String displayName = useRussian ? method.getNameRu() : method.getName();
        String altName = useRussian ? method.getName() : method.getNameRu();

        sb.append("# ").append(displayName != null ? displayName : PlatformMemberMarkdown.UNKNOWN_LABEL); //$NON-NLS-1$
        if (altName != null && !altName.equals(displayName))
        {
            sb.append(" / ").append(altName); //$NON-NLS-1$
        }
        sb.append("\n\n"); //$NON-NLS-1$

        sb.append("**Category:** Built-in function (global method)\n\n"); //$NON-NLS-1$

        // Method flags
        if (method.isRetVal())
        {
            sb.append("*Returns a value*\n\n"); //$NON-NLS-1$
        }
        else
        {
            sb.append("*Procedure (no return value)*\n\n"); //$NON-NLS-1$
        }
    }

    /**
     * Appends the "Parameters" section of a built-in method, rendering one block per
     * overload (with an "Overload N" heading when there are several) or a "No parameters"
     * note when the method has none.
     */
    private static void appendBuiltinParamSets(StringBuilder sb, EList<ParamSet> paramSets, boolean useRussian,
        PlatformHelpPage page)
    {
        if (paramSets != null && !paramSets.isEmpty())
        {
            sb.append("## Parameters\n\n"); //$NON-NLS-1$
            for (int i = 0; i < paramSets.size(); i++)
            {
                ParamSet ps = paramSets.get(i);
                if (paramSets.size() > 1)
                {
                    sb.append("### Overload ").append(i + 1).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (ps.getParams() != null)
                {
                    PlatformParameters.appendParameters(sb, ps.getParams(), i, useRussian, page, null);
                }
                sb.append("\n"); //$NON-NLS-1$
            }
        }
        else
        {
            sb.append("## Parameters\n\n*No parameters*\n\n"); //$NON-NLS-1$
        }
    }
}
