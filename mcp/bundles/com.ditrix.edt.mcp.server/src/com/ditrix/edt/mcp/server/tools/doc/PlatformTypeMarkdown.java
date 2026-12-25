/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.ContextDef;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeContainer;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.tools.doc.PlatformTypeLookup.DocumentedType;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Formats the type header, help text and member sections. */
final class PlatformTypeMarkdown
{
    private PlatformTypeMarkdown()
    {
    }

    /**
     * Builds markdown documentation for a Type.
     */
    static String buildTypeDocumentation(DocumentedType documented, Version version, PlatformMemberFilter filter, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                                           String memberType, int limit, boolean useRussian,
                                           boolean detailed)
    {
        Type type = documented.type;
        StringBuilder sb = new StringBuilder();
        // The syntax helper carries what the model does not: the prose, and the return value of
        // methods the model records none for. Unavailable => every lookup is null and the output is
        // the model-only one with a note. Read ONLY for 'detailed': the concise rendering drops every
        // description anyway, and each lookup walks the doc tree and parses a page on the UI thread -
        // at limit 200 that is hundreds of page loads whose result is then thrown away. Issue #299.
        PlatformHelpService help;
        if (detailed)
        {
            help = new PlatformHelpService(version, useRussian ? "ru" : "en"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            help = PlatformHelpService.disabled();
        }
        String typeName = helpNameFor(documented, type, help);

        appendTypeHeader(sb, type, useRussian);
        appendTypeSetLine(sb, documented.typeSetLabel);
        PlatformMemberMarkdown.appendDescription(sb, help.typeDescription(typeName));
        appendTypeInfo(sb, type);
        appendCollectionElementTypes(sb, type, useRussian);

        int count = 0;
        // A system enumeration's VALUES are what a caller comes for; they are also the only thing it
        // has - it is not constructible, so the "Constructors" section below is skipped for it
        // (rendering an empty constructor under "Created by New: No" was self-contradicting). #299
        if (type.isSysEnum())
        {
            count = PlatformEnumValues.appendSysEnumValuesSection(sb, type, version, filter, memberType, limit, count,
                useRussian);
        }
        else if (!filter.active())
        {
            // Constructors have no names. They must not mask a miss or consume a named result's limit.
            count = PlatformMemberSections.appendConstructorsSection(sb, type, memberType, limit, count, useRussian,
                help, typeName);
        }

        // Get context def for methods and properties
        ContextDef contextDef = type.getContextDef();
        if (contextDef != null)
        {
            count = PlatformMemberSections.appendMethodsSection(sb, contextDef, filter, memberType, limit, count,
                useRussian, help, typeName);
            count = PlatformMemberSections.appendPropertiesSection(sb, contextDef, filter, memberType, limit, count,
                useRussian, help, typeName);
        }

        count = PlatformMemberSections.appendEventsSection(sb, type, filter, memberType, limit, count, useRussian, help,
            typeName);

        if (filter.active() && count == 0)
        {
            return filter.miss(memberType);
        }

        PlatformMemberMarkdown.appendReadFailure(sb, help);
        if (count >= limit)
        {
            sb.append("\n*Results limited to ").append(limit).append(" items.*\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        return sb.toString();
    }

    /**
     * Appends the type header line (localized name plus optional alternate name).
     */
    private static void appendTypeHeader(StringBuilder sb, Type type, boolean useRussian)
    {
        String displayName = useRussian ? type.getNameRu() : type.getName();
        String altName = useRussian ? type.getName() : type.getNameRu();

        sb.append("# ").append(displayName != null ? displayName : PlatformMemberMarkdown.UNKNOWN_LABEL); //$NON-NLS-1$
        if (altName != null && !altName.equals(displayName))
        {
            sb.append(" / ").append(altName); //$NON-NLS-1$
        }
        sb.append("\n\n"); //$NON-NLS-1$
    }

    /**
     * The name the SYNTAX HELPER is asked with, for the type's own description and for every
     * member's.
     *
     * <p>A metadata TYPE SET is normally documented under the SET
     * ({@code CatalogObject.<Catalog name>}), not under the generic type the model resolved to
     * ({@code CatalogObjectCatalogName}) - so the set's name comes first. But not every set has a
     * page: {@code Characteristic} has none while its generic type
     * ({@code CharacteristicsDescription}) does, and committing to the set's name unconditionally
     * silently dropped every description for it. So the set's name is used only when the helper
     * actually documents it, and otherwise the resolved type answers as it always did. Issue #355.
     *
     * @param documented the resolved lookup target
     * @param type the resolved platform type
     * @param help the syntax-helper reader (a disabled one documents nothing, so CONCISE - which
     *            reads no descriptions at all - simply keeps the model name)
     * @return the name to ask the helper with
     */
    private static String helpNameFor(DocumentedType documented, Type type, PlatformHelpService help)
    {
        if (documented.helpName != null && help.documents(documented.helpName))
        {
            return documented.helpName;
        }
        // The help spells a few English type names differently, while the Russian ones agree.
        return type.getName() == null || (!help.documents(type.getName()) && help.documents(type.getNameRu()))
            ? type.getNameRu() : type.getName();
    }

    /**
     * Names the TYPE SET the caller asked for, when the documentation was reached through one. Says
     * plainly which name was resolved and what the rendered members are, so a caller is never left
     * wondering why it asked for {@code СправочникОбъект} and got {@code CatalogObjectCatalogName}.
     *
     * @param sb the output buffer
     * @param typeSetLabel the set's bilingual label, or {@code null} when the type was named directly
     */
    private static void appendTypeSetLine(StringBuilder sb, String typeSetLabel)
    {
        if (typeSetLabel == null)
        {
            return;
        }
        sb.append("**Type set:** ").append(MarkdownUtils.escapeMarkdown(typeSetLabel)) //$NON-NLS-1$
            .append(" - the members below are the ones every type in this set carries.\n\n"); //$NON-NLS-1$
    }

    /**
     * Appends the "Type Info" block (iterable / index accessible / created by New flags).
     */
    private static void appendTypeInfo(StringBuilder sb, Type type)
    {
        sb.append("**Type Info:**\n"); //$NON-NLS-1$
        sb.append("- Iterable: ").append(type.isIterable() ? "Yes" : "No").append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        sb.append("- Index accessible: ").append(type.isIndexAccessible() ? "Yes" : "No").append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        sb.append("- Created by New: ").append(type.isCreatedByNewOperator() ? "Yes" : "No").append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * Appends the "Collection element types" line, when the type exposes any.
     */
    private static void appendCollectionElementTypes(StringBuilder sb, Type type, boolean useRussian)
    {
        TypeContainer elementTypes = type.getCollectionElementTypes();
        if (elementTypes == null)
        {
            return;
        }
        EList<TypeItem> elemTypesList = elementTypes.allTypes();
        if (elemTypesList == null || elemTypesList.isEmpty())
        {
            return;
        }
        sb.append("**Collection element types:** "); //$NON-NLS-1$
        List<String> typeNames = new ArrayList<>();
        for (TypeItem elemType : elemTypesList)
        {
            String name = useRussian ? elemType.getNameRu() : elemType.getName();
            if (name != null)
            {
                typeNames.add(name);
            }
        }
        sb.append(String.join(", ", typeNames)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
