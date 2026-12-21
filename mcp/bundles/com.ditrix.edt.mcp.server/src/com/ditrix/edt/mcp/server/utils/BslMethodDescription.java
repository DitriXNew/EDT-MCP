/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslSourceLocations.getSourceText;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.bsl.model.FormalParam;
import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;

public final class BslMethodDescription
{
    private BslMethodDescription()
    {
    }

    /**
     * Finds a method by name (case-insensitive) in a Module.
     *
     * @param module the BSL module
     * @param methodName the method name to find
     * @return found Method or null
     */
    public static Method findMethod(Module module, String methodName)
    {
        if (module == null || methodName == null)
        {
            return null;
        }

        for (Method method : module.allMethods())
        {
            if (methodName.equalsIgnoreCase(method.getName()))
            {
                return method;
            }
        }

        return null;
    }

    /**
     * Builds the standard "method not found" response listing the available
     * methods, shared by the text-scan fallback of read_method_source and
     * go_to_definition.
     *
     * @param methodName     the requested method name
     * @param modulePath     the module path (for the message)
     * @param allMethodNames the methods that were found
     * @return the markdown error string
     */
    public static String buildTextMethodNotFoundResponse(String methodName, String modulePath,
        List<String> allMethodNames)
    {
        return buildMethodsNotFoundResponse(List.of(methodName), modulePath, allMethodNames);
    }

    /**
     * Builds the standard "method not found" listing for one or several requested names: the
     * single shape every method-addressed read tool returns when none of the requested methods
     * exists. One requested name gives exactly the singular {@code Error: Method 'X' not found}
     * text; several give {@code Error: Methods 'A', 'B' not found}. The available-methods list
     * follows in both cases.
     *
     * @param requestedNames the names that were not found, in request order (non-empty)
     * @param modulePath     the module path (for the message)
     * @param allMethodNames the methods that exist in the module
     * @return the markdown error string
     */
    public static String buildMethodsNotFoundResponse(List<String> requestedNames, String modulePath,
        List<String> allMethodNames)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(requestedNames.size() == 1 ? "Error: Method " : "Error: Methods "); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < requestedNames.size(); i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append('\'').append(requestedNames.get(i)).append('\'');
        }
        sb.append(" not found in ").append(modulePath).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        appendAvailableMethods(sb, allMethodNames);
        return sb.toString();
    }

    public static void appendAvailableMethods(StringBuilder sb, List<String> allMethodNames)
    {
        sb.append("**Available methods** (").append(allMethodNames.size()).append("):\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String name : allMethodNames)
        {
            sb.append("- ").append(name).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Names of every method of a BSL module, in model order.
     *
     * @param module the BSL module
     * @return the method names (never {@code null})
     */
    public static List<String> methodNames(Module module)
    {
        List<String> names = new ArrayList<>();
        for (Method m : module.allMethods())
        {
            names.add(m.getName());
        }
        return names;
    }

    /**
     * Builds an error response when a method is not found, listing all available methods.
     *
     * @param module the BSL module
     * @param modulePath the module path for display
     * @param methodName the method name that was not found
     * @return formatted error message with available methods
     */
    public static String buildMethodNotFoundResponse(Module module, String modulePath, String methodName)
    {
        return buildMethodsNotFoundResponse(List.of(methodName), modulePath, methodNames(module));
    }

    /**
     * Builds a full method signature string from EMF Method model.
     * E.g. "Function MyFunc(Param1, Val Param2 = 0) Export", "Async Procedure Run()"
     *
     * @param method the BSL method
     * @return formatted signature string
     */
    public static String buildSignature(Method method)
    {
        StringBuilder sb = new StringBuilder();
        if (method.isAsync())
        {
            sb.append("Async "); //$NON-NLS-1$
        }
        sb.append(method instanceof Function ? "Function " : "Procedure "); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(method.getName()).append("("); //$NON-NLS-1$
        sb.append(paramsText(method));
        sb.append(")"); //$NON-NLS-1$
        if (method.isExport())
        {
            sb.append(" Export"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * Builds a parameters string from EMF Method model.
     * E.g. "Param1, Val Param2 = 0"
     *
     * @param method the BSL method
     * @return formatted parameters string, or "-" (a table cell placeholder) if no parameters
     */
    public static String buildParamsString(Method method)
    {
        String params = paramsText(method);
        return params.isEmpty() ? "-" : params; //$NON-NLS-1$
    }

    /** The parameter list as written between the parentheses; empty when there are none. */
    private static String paramsText(Method method)
    {
        StringBuilder paramsBuilder = new StringBuilder();
        EList<FormalParam> formalParams = method.getFormalParams();
        if (formalParams != null)
        {
            for (int i = 0; i < formalParams.size(); i++)
            {
                FormalParam param = formalParams.get(i);
                if (i > 0)
                {
                    paramsBuilder.append(", "); //$NON-NLS-1$
                }
                paramsBuilder.append(formatFormalParam(param));
            }
        }
        return paramsBuilder.toString();
    }

    /**
     * Formats a single formal parameter, e.g. "Val Param = 0".
     *
     * @param param the formal parameter
     * @return the parameter text without any leading separator
     */
    private static String formatFormalParam(FormalParam param)
    {
        StringBuilder builder = new StringBuilder();
        if (param.isByValue())
        {
            builder.append("Val "); //$NON-NLS-1$
        }
        builder.append(param.getName());
        if (param.getDefaultValue() != null)
        {
            String defaultText = getSourceText(param.getDefaultValue());
            if (defaultText != null)
            {
                builder.append(" = ").append(defaultText.trim()); //$NON-NLS-1$
            }
        }
        return builder.toString();
    }
}
