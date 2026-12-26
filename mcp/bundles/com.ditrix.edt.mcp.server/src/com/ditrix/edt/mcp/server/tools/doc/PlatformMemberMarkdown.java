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
import com.ditrix.edt.mcp.server.tools.doc.PlatformHelpTree.MemberKind;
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
     * absent text renders nothing at all. The text is Markdown already. Issue #299.
     */
    static void appendDescription(StringBuilder sb, String description)
    {
        if (description == null || description.isBlank())
        {
            return;
        }
        sb.append(description).append("\n\n"); //$NON-NLS-1$
    }

    /** Says that texts may be missing, only when the help could not be read. */
    static void appendReadFailure(StringBuilder sb, PlatformHelpService help)
    {
        if (help.readFailed())
        {
            sb.append("\n*The platform help could not be read, so descriptions may be missing.*\n"); //$NON-NLS-1$
        }
    }

    /**
     * Appends constructor documentation.
     * Note: Ctor in EDT API doesn't have getName(), only getParams() directly.
     */
    static void appendCtorDocumentation(StringBuilder sb, List<Ctor> ctors, int index, boolean useRussian,
        PlatformHelpService help, String typeName, boolean wholeTexts)
    {
        Ctor ctor = ctors.get(index);
        sb.append("### Constructor ").append(index + 1).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        // Parameters directly from Ctor (not via ParamSet)
        EList<Parameter> params = ctor.getParams();
        PlatformHelpPage page = help.memberPage(typeName, MemberKind.CONSTRUCTOR, null, null, ctor.getCode());
        // The model may give a constructor the code of another one.
        if (params != null && page.describesAnother(ctors.stream().map(Ctor::getParams).toList(), index))
        {
            page = PlatformHelpPage.NONE;
        }
        appendDescription(sb, page.description());
        if (params != null && !params.isEmpty())
        {
            PlatformParameters.appendParamSetDocumentation(sb, List.of(params), 0, useRussian, page,
                wholeTexts ? null : "`memberType='constructor'`"); //$NON-NLS-1$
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
        PlatformHelpService help, String typeName, boolean wholeTexts)
    {
        String name = useRussian && method.getNameRu() != null ? method.getNameRu() : method.getName();
        String altName = useRussian ? method.getName() : method.getNameRu();

        appendMemberHeading(sb, name, altName);

        // Method flags
        if (method.isRetVal())
        {
            sb.append("*Returns a value*\n\n"); //$NON-NLS-1$
        }
        PlatformHelpPage page = help.memberPage(typeName, MemberKind.METHOD, method.getName(), method.getNameRu(),
            method.getCode());
        appendDescription(sb, page.description());

        // Parameter sets (overloads) - use getParamSet() not getParamSets()
        EList<ParamSet> paramSets = method.getParamSet();
        PlatformParameters.appendMethodParamSets(sb, paramSets, useRussian, page, fullTextCall(name, wholeTexts));

        // What the method returns, from BOTH sources. The model carries the TYPE but records none at
        // all for some methods; the syntax helper carries the platform's own wording, which also
        // says what the value MEANS. Whichever exists is rendered - and when only the documentation
        // has it, that is stated, so a caller can tell a modelled type from a documented sentence.
        // A method the documentation describes as a procedure legitimately yields neither. #299
        EList<TypeItem> retValTypes = method.getRetValType();
        String documentedReturn = page.returnValue();
        if (retValTypes != null && !retValTypes.isEmpty())
        {
            sb.append("\n**Returns:** ").append(PlatformParameters.joinTypeNames(retValTypes, useRussian)); //$NON-NLS-1$
            if (documentedReturn != null)
            {
                sb.append(" - ").append(documentedReturn); //$NON-NLS-1$
            }
            sb.append("\n"); //$NON-NLS-1$
        }
        else if (documentedReturn != null)
        {
            sb.append("\n**Returns (from the platform documentation):** ") //$NON-NLS-1$
                .append(documentedReturn).append("\n"); //$NON-NLS-1$
        }

        sb.append("\n"); //$NON-NLS-1$
    }

    /** An exact memberName is what makes the texts of that member whole; see {@link PlatformMemberFilter#names}. */
    private static String fullTextCall(String name, boolean wholeTexts)
    {
        return wholeTexts ? null : "`memberName='" + name + "'`"; //$NON-NLS-1$ //$NON-NLS-2$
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
        appendDescription(sb, help.memberPage(typeName, MemberKind.PROPERTY, prop.getName(), prop.getNameRu(),
            prop.getCode()).description());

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
    static void appendEventDocumentation(StringBuilder sb, Event event, boolean useRussian,
        PlatformHelpService help, String typeName, boolean wholeTexts)
    {
        String name = useRussian && event.getNameRu() != null ? event.getNameRu() : event.getName();
        String altName = useRussian ? event.getName() : event.getNameRu();

        appendMemberHeading(sb, name, altName);
        PlatformHelpPage page = help.memberPage(typeName, MemberKind.EVENT, event.getName(), event.getNameRu(),
            event.getCode());
        appendDescription(sb, page.description());

        // Event handler parameters - use getParamSet() (via AbstractMethod)
        List<List<Parameter>> signatures = PlatformParameters.signatures(event.getParamSet());
        for (int i = 0; i < signatures.size(); i++)
        {
            PlatformParameters.appendParamSetDocumentation(sb, signatures, i, useRussian, page,
                fullTextCall(name, wholeTexts));
        }
    }
}
