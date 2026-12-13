/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;

/** Extracts invocation names and call snippets from BSL source. */
public final class InvocationText
{
    private InvocationText()
    {
    }

    /**
     * Extracts the metadata object name that qualifies calls to a module, e.g.
     * {@code "CommonModules/AccountingClientServer/Module.bsl"} → {@code "AccountingClientServer"}.
     */
    public static String extractModuleName(String modulePath)
    {
        if (modulePath == null)
        {
            return null;
        }
        String[] parts = modulePath.split("/"); //$NON-NLS-1$
        return parts.length >= 2 ? parts[parts.length - 2] : null;
    }

    /**
     * Returns the called method name for an AST node when it is an {@link Invocation} whose
     * method access is a static or dynamic feature access; otherwise {@code null}. Extracted from
     * {@link Callees#findCallees(String, String, String, int)} to keep that loop's complexity in check.
     *
     * @param obj the AST node to inspect
     * @return the invoked method name, or {@code null} when the node is not a recognized invocation
     */
    static String resolveInvocationName(EObject obj)
    {
        if (!(obj instanceof Invocation))
        {
            return null;
        }
        EObject methodAccess = ((Invocation) obj).getMethodAccess();
        if (methodAccess instanceof StaticFeatureAccess)
        {
            return ((StaticFeatureAccess) methodAccess).getName();
        }
        if (methodAccess instanceof DynamicFeatureAccess)
        {
            return ((DynamicFeatureAccess) methodAccess).getName();
        }
        return null;
    }

    /**
     * Removes single-line comment lines (// ...) from multi-line node text.
     * Prevents comments from merging with code when displayed in table cells.
     */
    static String stripCommentLines(String text)
    {
        if (text == null || text.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }

        String[] lines = text.split("\\r?\\n"); //$NON-NLS-1$
        StringBuilder sb = new StringBuilder();
        for (String line : lines)
        {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("//")) //$NON-NLS-1$
            {
                if (sb.length() > 0)
                {
                    sb.append(' ');
                }
                sb.append(trimmed);
            }
        }
        return sb.length() > 0 ? sb.toString() : text.trim();
    }

    /**
     * Smart truncation for long call expressions.
     * Short calls shown as-is: "Foo(arg1, arg2)".
     * Long calls: "MethodName(...)".
     */
    static String smartTruncateCall(String text, String methodName)
    {
        if (methodName != null && !methodName.isEmpty())
        {
            int nameIdx = text.indexOf(methodName);
            if (nameIdx >= 0)
            {
                return text.substring(0, nameIdx + methodName.length()) + "(...)"; //$NON-NLS-1$
            }
        }
        return text.substring(0, Math.min(text.length(), 100)) + "..."; //$NON-NLS-1$
    }
}
