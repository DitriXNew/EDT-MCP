/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.Ctor;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.Parameter;
import com._1c.g5.v8.dt.mcore.Property;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Renders individual constructors, methods, properties and events. */
final class PlatformMemberMarkdown
{
    private PlatformMemberMarkdown()
    {
    }

    /** Fallback heading label when a documented element has no name. */
    static final String UNKNOWN_LABEL = "Unknown"; //$NON-NLS-1$

    /**
     * Appends a documentation paragraph read from the syntax helper, when there is one. A blank or
     * absent text renders nothing at all, so an EDT without the platform documentation produces the
     * same output as before. Issue #299.
     */
    static void appendDescription(StringBuilder sb, String description)
    {
        if (description == null || description.isBlank())
        {
            return;
        }
        sb.append(MarkdownUtils.escapeMarkdown(description.trim())).append("\n\n"); //$NON-NLS-1$
    }

    /**
     * Appends constructor documentation.
     * Note: Ctor in EDT API doesn't have getName(), only getParams() directly.
     */
    static void appendCtorDocumentation(StringBuilder sb, Ctor ctor, int ctorNumber, boolean useRussian)
    {
        sb.append("### Constructor ").append(ctorNumber).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        // Parameters directly from Ctor (not via ParamSet)
        EList<Parameter> params = ctor.getParams();
        if (params != null && !params.isEmpty())
        {
            sb.append("**Parameters:**\n"); //$NON-NLS-1$
            for (Parameter param : params)
            {
                PlatformParameters.appendParameterDocumentation(sb, param, useRussian);
            }
        }
        else
        {
            sb.append("*No parameters*\n"); //$NON-NLS-1$
        }

        sb.append("\n"); //$NON-NLS-1$
    }

    /**
     * Appends method documentation.
     */
    static void appendMethodDocumentation(StringBuilder sb, Method method, boolean useRussian,
        PlatformHelpService help, String typeName)
    {
        String name = useRussian && method.getNameRu() != null ? method.getNameRu() : method.getName();
        String altName = useRussian ? method.getName() : method.getNameRu();

        appendMemberHeading(sb, name, altName);

        // Method flags
        if (method.isRetVal())
        {
            sb.append("*Returns a value*\n\n"); //$NON-NLS-1$
        }
        appendDescription(sb, help.memberDescription(typeName, method.getName()));

        // Parameter sets (overloads) - use getParamSet() not getParamSets()
        EList<ParamSet> paramSets = method.getParamSet();
        PlatformParameters.appendMethodParamSets(sb, paramSets, useRussian);

        // What the method returns, from BOTH sources. The model carries the TYPE but records none at
        // all for some methods; the syntax helper carries the platform's own wording, which also
        // says what the value MEANS. Whichever exists is rendered - and when only the documentation
        // has it, that is stated, so a caller can tell a modelled type from a documented sentence.
        // A method the documentation describes as a procedure legitimately yields neither. #299
        EList<TypeItem> retValTypes = method.getRetValType();
        String documentedReturn = help.methodReturnValue(typeName, method.getName());
        if (retValTypes != null && !retValTypes.isEmpty())
        {
            sb.append("\n**Returns:** ").append(PlatformParameters.joinTypeNames(retValTypes, useRussian)); //$NON-NLS-1$
            if (documentedReturn != null)
            {
                sb.append(" - ").append(MarkdownUtils.escapeMarkdown(documentedReturn)); //$NON-NLS-1$
            }
            sb.append("\n"); //$NON-NLS-1$
        }
        else if (documentedReturn != null)
        {
            sb.append("\n**Returns (from the platform documentation):** ") //$NON-NLS-1$
                .append(MarkdownUtils.escapeMarkdown(documentedReturn)).append("\n"); //$NON-NLS-1$
        }

        sb.append("\n"); //$NON-NLS-1$
    }

    private static void appendMemberHeading(StringBuilder sb, String name, String altName)
    {
        sb.append("### ").append(name != null ? MarkdownUtils.escapeMarkdown(name) : UNKNOWN_LABEL); //$NON-NLS-1$
        if (altName != null && !altName.equals(name))
        {
            sb.append(" / ").append(MarkdownUtils.escapeMarkdown(altName)); //$NON-NLS-1$
        }
        sb.append("\n\n"); //$NON-NLS-1$
    }

    /**
     * Appends property documentation.
     */
    static void appendPropertyDocumentation(StringBuilder sb, Property prop, boolean useRussian,
        PlatformHelpService help, String typeName)
    {
        String name = useRussian && prop.getNameRu() != null ? prop.getNameRu() : prop.getName();
        String altName = useRussian ? prop.getName() : prop.getNameRu();

        appendMemberHeading(sb, name, altName);

        // Property flags
        List<String> flags = new ArrayList<>();
        if (prop.isReadable())
        {
            flags.add("read"); //$NON-NLS-1$
        }
        if (prop.isWritable())
        {
            flags.add("write"); //$NON-NLS-1$
        }
        if (!flags.isEmpty())
        {
            sb.append("*Access: ").append(String.join("/", flags)).append("*\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        appendDescription(sb, help.memberDescription(typeName, prop.getName()));

        // Property type - use getTypes() which returns EList<TypeItem>
        EList<TypeItem> propTypes = prop.getTypes();
        if (propTypes != null && !propTypes.isEmpty())
        {
            sb.append("**Type:** "); //$NON-NLS-1$
            List<String> typeNames = PlatformParameters.collectTypeNames(propTypes, useRussian);
            sb.append(String.join(" | ", typeNames)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Appends event documentation.
     */
    static void appendEventDocumentation(StringBuilder sb, Event event, boolean useRussian)
    {
        String name = useRussian && event.getNameRu() != null ? event.getNameRu() : event.getName();
        String altName = useRussian ? event.getName() : event.getNameRu();

        appendMemberHeading(sb, name, altName);

        // Event handler parameters - use getParamSet() (via AbstractMethod)
        EList<ParamSet> paramSets = event.getParamSet();
        if (paramSets != null && !paramSets.isEmpty())
        {
            for (ParamSet ps : paramSets)
            {
                PlatformParameters.appendParamSetDocumentation(sb, ps, useRussian);
            }
        }
    }
}
