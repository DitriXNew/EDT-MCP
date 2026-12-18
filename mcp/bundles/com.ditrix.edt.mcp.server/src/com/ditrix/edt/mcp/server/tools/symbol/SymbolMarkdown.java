/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FormalParam;
import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;

/** Renders the symbol and its containing method as Markdown. */
final class SymbolMarkdown
{
    private SymbolMarkdown()
    {
    }

    static final String PROPERTY = "Property"; //$NON-NLS-1$
    static final String VALUE = "Value"; //$NON-NLS-1$
    private static final String SYMBOL = "Symbol"; //$NON-NLS-1$
    private static final String IN_METHOD = "In method"; //$NON-NLS-1$
    private static final String EMF_TYPE = "EMF type"; //$NON-NLS-1$

    /**
     * Builds a markdown info table for the given EObject.
     * <p>
     * Package-private (not {@code private}) so the same-package unit test can drive the
     * pure per-kind formatting branches with in-memory {@code BslFactory}-built objects,
     * without a live workbench/editor. This mirrors the test seam used by
     * {@code AbstractMetadataFormatter}'s protected helpers.
     */
    static String buildEObjectInfo(EObject element)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(MarkdownUtils.tableHeader(PROPERTY, VALUE));

        if (element instanceof Method)
        {
            appendMethodInfo(sb, (Method) element);
        }
        else if (element instanceof FormalParam)
        {
            appendFormalParamInfo(sb, (FormalParam) element);
        }
        else if (element instanceof StaticFeatureAccess)
        {
            appendStaticFeatureAccessInfo(sb, (StaticFeatureAccess) element);
        }
        else if (element instanceof DynamicFeatureAccess)
        {
            appendDynamicFeatureAccessInfo(sb, (DynamicFeatureAccess) element);
        }
        else if (element instanceof Invocation)
        {
            appendInvocationInfo(sb, (Invocation) element);
        }
        else if (element instanceof Module)
        {
            sb.append("| **Kind** | Module |\n"); //$NON-NLS-1$
            sb.append(SymbolInfoService.cell(EMF_TYPE, element.eClass().getName()));
        }
        else
        {
            appendGenericInfo(sb, element);
        }

        return sb.toString();
    }

    /**
     * Appends the {@link Method}-specific rows (symbol, kind, signature, export,
     * lines, parameters) to {@code sb}. Extracted verbatim from the
     * {@code instanceof Method} branch of {@link #buildEObjectInfo}.
     */
    private static void appendMethodInfo(StringBuilder sb, Method method)
    {
        boolean isFunction = method instanceof Function;

        sb.append(SymbolInfoService.codeCell(SYMBOL, method.getName()));
        sb.append("| **Kind** | ").append(isFunction ? "Function" : "Procedure").append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append(SymbolInfoService.codeCell("Signature", BslMethodDescription.buildSignature(method))); //$NON-NLS-1$
        sb.append("| **Export** | ").append(method.isExport() ? "Yes" : "No").append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        int startLine = BslSourceLocations.getStartLine(method);
        // A syntax error inside the body can end EDT's method node before its terminator.
        int endLine = BslMethodRecovery.endLine(method, BslMethodRecovery.scanParsedText(method));
        if (startLine > 0)
        {
            sb.append("| **Lines** | ").append(startLine); //$NON-NLS-1$
            if (endLine > startLine)
            {
                sb.append(" - ").append(endLine); //$NON-NLS-1$
            }
            sb.append(" |\n"); //$NON-NLS-1$
        }

        // Parameters
        String params = BslMethodDescription.buildParamsString(method);
        if (params != null && !params.isEmpty())
        {
            sb.append(SymbolInfoService.cell("Parameters", params)); //$NON-NLS-1$
        }
    }

    /**
     * Appends the {@link FormalParam}-specific rows (symbol, kind, by-value, containing
     * method) to {@code sb}. Extracted verbatim from the {@code instanceof FormalParam}
     * branch of {@link #buildEObjectInfo}.
     */
    private static void appendFormalParamInfo(StringBuilder sb, FormalParam param)
    {
        sb.append(SymbolInfoService.codeCell(SYMBOL, param.getName()));
        sb.append("| **Kind** | Parameter |\n"); //$NON-NLS-1$
        sb.append("| **ByValue** | ").append(param.isByValue() ? "Yes" : "No").append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // Show containing method
        EObject container = param.eContainer();
        if (container instanceof Method)
        {
            sb.append(SymbolInfoService.codeCell(IN_METHOD, ((Method) container).getName()));
        }
    }

    /**
     * Appends the {@link StaticFeatureAccess}-specific rows (symbol, kind, EMF type,
     * containing method) to {@code sb}. Extracted verbatim from the
     * {@code instanceof StaticFeatureAccess} branch of {@link #buildEObjectInfo}.
     */
    private static void appendStaticFeatureAccessInfo(StringBuilder sb, StaticFeatureAccess sfa)
    {
        sb.append(SymbolInfoService.codeCell(SYMBOL, sfa.getName()));
        sb.append("| **Kind** | StaticFeatureAccess |\n"); //$NON-NLS-1$
        sb.append(SymbolInfoService.cell(EMF_TYPE, sfa.eClass().getName()));

        // Show containing method
        EObject container = findContainingMethod(sfa);
        if (container instanceof Method)
        {
            sb.append(SymbolInfoService.codeCell(IN_METHOD, ((Method) container).getName()));
        }
    }

    /**
     * Appends the {@link DynamicFeatureAccess}-specific rows (symbol, kind, EMF type,
     * containing method) to {@code sb}. Extracted verbatim from the
     * {@code instanceof DynamicFeatureAccess} branch of {@link #buildEObjectInfo}.
     */
    private static void appendDynamicFeatureAccessInfo(StringBuilder sb, DynamicFeatureAccess dfa)
    {
        sb.append(SymbolInfoService.codeCell(SYMBOL, dfa.getName()));
        sb.append("| **Kind** | DynamicFeatureAccess |\n"); //$NON-NLS-1$
        sb.append(SymbolInfoService.cell(EMF_TYPE, dfa.eClass().getName()));

        // Show containing method
        EObject container = findContainingMethod(dfa);
        if (container instanceof Method)
        {
            sb.append(SymbolInfoService.codeCell(IN_METHOD, ((Method) container).getName()));
        }
    }

    /**
     * Appends the {@link Invocation}-specific rows (kind, EMF type, and the invoked
     * symbol name resolved from the method access) to {@code sb}. Extracted verbatim
     * from the {@code instanceof Invocation} branch of {@link #buildEObjectInfo}.
     */
    private static void appendInvocationInfo(StringBuilder sb, Invocation invocation)
    {
        sb.append("| **Kind** | Invocation |\n"); //$NON-NLS-1$
        sb.append(SymbolInfoService.cell(EMF_TYPE, invocation.eClass().getName()));

        // Try to get the method name from the feature access
        EObject methodAccess = invocation.getMethodAccess();
        if (methodAccess instanceof StaticFeatureAccess)
        {
            sb.append(SymbolInfoService.codeCell(SYMBOL, ((StaticFeatureAccess) methodAccess).getName()));
        }
        else if (methodAccess instanceof DynamicFeatureAccess)
        {
            sb.append(SymbolInfoService.codeCell(SYMBOL, ((DynamicFeatureAccess) methodAccess).getName()));
        }
    }

    /**
     * Appends the generic-EObject rows (kind, reflective name, containing method,
     * line) to {@code sb} for any element not matched by a specific branch. Extracted
     * verbatim from the {@code else} branch of {@link #buildEObjectInfo}.
     */
    private static void appendGenericInfo(StringBuilder sb, EObject element)
    {
        // Generic EObject info
        sb.append(SymbolInfoService.cell("Kind", element.eClass().getName())); //$NON-NLS-1$

        // Try to get name via reflection
        try
        {
            Object name = ReflectionUtils.invokeMethod(element, "getName"); //$NON-NLS-1$
            if (name instanceof String && !((String) name).isEmpty())
            {
                sb.append(SymbolInfoService.codeCell(SYMBOL, (String) name));
            }
        }
        catch (Exception e)
        {
            // No getName method — that's OK
        }

        // Show containing method
        EObject container = findContainingMethod(element);
        if (container instanceof Method)
        {
            sb.append(SymbolInfoService.codeCell(IN_METHOD, ((Method) container).getName()));
        }

        int startLine = BslSourceLocations.getStartLine(element);
        if (startLine > 0)
        {
            sb.append("| **Line** | ").append(startLine).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Finds the containing Method for an EObject by walking up the containment hierarchy.
     */
    private static EObject findContainingMethod(EObject element)
    {
        EObject current = element.eContainer();
        while (current != null)
        {
            if (current instanceof Method)
            {
                return current;
            }
            current = current.eContainer();
        }
        return null;
    }
}
