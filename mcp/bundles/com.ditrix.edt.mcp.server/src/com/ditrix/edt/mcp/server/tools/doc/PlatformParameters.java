/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.Parameter;
import com._1c.g5.v8.dt.mcore.TypeItem;

/** Formats overloads, parameter lists and localized type names. */
final class PlatformParameters
{
    /** The longest parameter text in a list of members; the encoding names of one stream method take 9000. */
    static final int MAX_DESCRIPTION_CHARS = 2000;

    private PlatformParameters()
    {
    }

    /**
     * Appends the parameter sets (overloads) of a method, prefixing each with an
     * "Overload N" heading when more than one set is present.
     */
    static void appendMethodParamSets(StringBuilder sb, EList<ParamSet> paramSets, boolean useRussian,
        PlatformHelpPage page, String fullTextCall)
    {
        List<List<Parameter>> signatures = signatures(paramSets);
        for (int i = 0; i < signatures.size(); i++)
        {
            if (signatures.size() > 1)
            {
                sb.append("**Overload ").append(i + 1).append(":**\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            appendParamSetDocumentation(sb, signatures, i, useRussian, page, fullTextCall);
        }
    }

    /** The parameters of each signature of a member, in the model's order. */
    static List<List<Parameter>> signatures(EList<ParamSet> paramSets)
    {
        List<List<Parameter>> signatures = new ArrayList<>();
        if (paramSets != null)
        {
            for (ParamSet paramSet : paramSets)
            {
                signatures.add(paramSet.getParams() == null ? List.of() : paramSet.getParams());
            }
        }
        return signatures;
    }

    /**
     * Joins the localized names of the given type items with " | ", skipping items whose
     * name is {@code null}.
     */
    static String joinTypeNames(EList<TypeItem> typeItems, boolean useRussian)
    {
        List<String> typeNames = new ArrayList<>();
        for (TypeItem typeItem : typeItems)
        {
            String typeName = useRussian ? typeItem.getNameRu() : typeItem.getName();
            if (typeName != null)
            {
                typeNames.add(typeName);
            }
        }
        return String.join(" | ", typeNames); //$NON-NLS-1$
    }

    /**
     * Appends parameter set documentation.
     */
    static void appendParamSetDocumentation(StringBuilder sb, List<? extends List<Parameter>> signatures, int index,
        boolean useRussian, PlatformHelpPage page, String fullTextCall)
    {
        if (!signatures.get(index).isEmpty())
        {
            sb.append("**Parameters:**\n"); //$NON-NLS-1$
            appendParameters(sb, signatures, index, useRussian, page, fullTextCall);
        }
    }

    /**
     * Appends one signature's parameters, each with its text from the help. The only place that does it: for a
     * global function, a method, an event and a constructor alike.
     *
     * @param signatures the parameters of every signature of the member
     * @param index which of the signatures to append
     * @param page the member's help page
     * @param fullTextCall the arguments that give a long text whole; {@code null} when this call already does
     */
    static void appendParameters(StringBuilder sb, List<? extends List<Parameter>> signatures, int index,
        boolean useRussian, PlatformHelpPage page, String fullTextCall)
    {
        List<Parameter> params = signatures.get(index);
        List<String> descriptions = page.parameterDescriptions(signatures, index);
        for (int i = 0; i < params.size(); i++)
        {
            appendParameterDocumentation(sb, params.get(i), useRussian);
            if (descriptions.get(i) != null)
            {
                PlatformHelpText.bounded(descriptions.get(i), MAX_DESCRIPTION_CHARS, fullTextCall).lines()
                    .forEach(line -> sb.append(line.isEmpty() ? "" : "  ").append(line).append('\n')); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /**
     * Appends single parameter documentation.
     */
    static void appendParameterDocumentation(StringBuilder sb, Parameter param, boolean useRussian)
    {
        String paramName = useRussian && param.getNameRu() != null ? param.getNameRu() : param.getName();
        sb.append("- `").append(paramName != null ? paramName : "param").append("`"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // Parameter types - getType() returns EList<TypeItem> directly
        EList<TypeItem> paramTypes = param.getType();
        if (paramTypes != null && !paramTypes.isEmpty())
        {
            sb.append(" ("); //$NON-NLS-1$
            List<String> typeNames = collectTypeNames(paramTypes, useRussian);
            sb.append(String.join(" | ", typeNames)); //$NON-NLS-1$
            sb.append(")"); //$NON-NLS-1$
        }

        // isDefaultValue means parameter has default value (optional)
        if (param.isDefaultValue())
        {
            sb.append(" - *optional*"); //$NON-NLS-1$
        }
        // The platform model also marks input-only parameters out=true (#1009).
        // Do not infer caller-visible output from that flag.
        sb.append("\n"); //$NON-NLS-1$
    }

    /**
     * Collects the localized display names of the given type items, in order,
     * skipping items whose chosen name is {@code null}.
     *
     * @param types the type items to render (must not be {@code null})
     * @param useRussian {@code true} to prefer the Russian name, {@code false} for English
     * @return the collected non-{@code null} type names, possibly empty
     */
    static List<String> collectTypeNames(EList<TypeItem> types, boolean useRussian)
    {
        List<String> typeNames = new ArrayList<>();
        for (TypeItem typeItem : types)
        {
            String typeName = useRussian ? typeItem.getNameRu() : typeItem.getName();
            if (typeName != null)
            {
                typeNames.add(typeName);
            }
        }
        return typeNames;
    }
}
