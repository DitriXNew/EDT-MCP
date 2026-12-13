/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.List;

import com._1c.g5.v8.dt.mcore.Property;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;

/** Finds system enumeration values and renders their localized names. */
final class PlatformEnumValues
{
    private PlatformEnumValues()
    {
    }

    /**
     * Appends the "Values" section of a SYSTEM ENUMERATION - the thing a caller actually needs from
     * such a type and the one thing the type itself does not carry. Issue #299.
     *
     * <p>A system enumeration is modelled as TWO types: the one named after the enumeration (what a
     * caller asks for, and what a variable is typed as) and a companion "manager" type whose
     * PROPERTIES are the values. Only the second one holds them, and it is reachable through the
     * GLOBAL CONTEXT property that carries the enumeration's name - the very thing BSL resolves when
     * it sees {@code DateFractions.Date}. When that lookup fails the section is simply omitted: a
     * missing section is better than a wrong one.
     *
     * @return the updated running item count
     */
    static int appendSysEnumValuesSection(StringBuilder sb, Type type, Version version, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        PlatformMemberFilter filter, String memberType, int limit, int count, boolean useRussian)
    {
        if (!PlatformMemberSections.shouldIncludeMemberType(memberType, PlatformMemberSections.MEMBER_PROPERTY))
        {
            return count;
        }
        List<Property> values;
        try
        {
            values = PlatformEnumLookup.findSysEnumValues(type, version);
        }
        catch (Exception e) // NOSONAR the values are an enrichment: an unresolvable proxy must not fail the whole lookup
        {
            // Without this the javadoc above ("the section is simply omitted") was a promise the
            // code did not keep: the exception reached the outer handler and turned the WHOLE type
            // lookup into an error.
            filter.valuesUnavailable = true;
            Log.info("System enumeration values could not be read: " + e); //$NON-NLS-1$
            return count;
        }
        if (values.isEmpty())
        {
            return count;
        }
        return appendValues(sb, type, values, filter, limit, count, useRussian);
    }

    private static int appendValues(StringBuilder sb, Type type, List<Property> values, PlatformMemberFilter filter,
        int limit, int count, boolean useRussian)
    {
        int before = count;
        String enumName = useRussian && type.getNameRu() != null ? type.getNameRu() : type.getName();
        for (Property value : values)
        {
            if (count >= limit)
            {
                break;
            }
            String valueName = useRussian && value.getNameRu() != null ? value.getNameRu() : value.getName();
            if (!filter.matches(value.getName(), value.getNameRu()))
            {
                continue;
            }
            if (count == before)
            {
                sb.append("## Values\n\n"); //$NON-NLS-1$
            }
            appendValue(sb, type, value, enumName, valueName, useRussian);
            count++;
        }
        sb.append('\n');
        return count;
    }

    private static void appendValue(StringBuilder sb, Type type, Property value, String enumName,
        String valueName, boolean useRussian)
    {
        String altName = useRussian ? value.getName() : value.getNameRu();
        sb.append("- `").append(enumName != null ? enumName : PlatformMemberMarkdown.UNKNOWN_LABEL).append('.') //$NON-NLS-1$
            .append(valueName != null ? valueName : PlatformMemberMarkdown.UNKNOWN_LABEL).append('`'); //$NON-NLS-1$
        if (altName != null && !altName.equals(valueName))
        {
            // The alternate identifier names the enumeration in the OTHER language too:
            // a Russian rendering reads 'ЧастиДаты.Дата / DateFractions.Date', not the
            // Russian enumeration name glued to the English value - which would be a
            // hybrid that exists in neither language.
            String altEnumName = useRussian ? type.getName() : type.getNameRu();
            sb.append(" / `").append(altEnumName != null ? altEnumName : PlatformMemberMarkdown.UNKNOWN_LABEL) //$NON-NLS-1$
                .append('.').append(altName).append('`'); //$NON-NLS-1$
        }
        sb.append('\n');
    }
}
