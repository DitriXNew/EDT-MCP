/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaGroupTemplate;

/** Recognizes identifiers and template references outside quoted 1C string literals. */
final class DcsExpressionReferences
{
    private DcsExpressionReferences() {}

    static void collectTextReferences(EObject object, String address, String kind,
        String identity, Set<String> result)
    {
        for (EAttribute attribute : object.eClass().getEAllAttributes())
        {
            String name = attribute.getName();
            String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT); //$NON-NLS-1$
            boolean expression = normalized.endsWith("expression") //$NON-NLS-1$
                || "linkcondition".equals(normalized); //$NON-NLS-1$
            boolean query = "parameter".equals(kind) //$NON-NLS-1$
                && ("query".equals(normalized) || "querytext".equals(normalized)); //$NON-NLS-1$ //$NON-NLS-2$
            if (!expression && !query)
            {
                continue;
            }
            Object value = object.eGet(attribute);
            boolean parameter = "parameter".equals(kind); //$NON-NLS-1$
            if (value instanceof String
                && textReferences((String)value, identity, parameter))
            {
                result.add(address);
            }
        }
    }

    /** The template name a grouping binding, field template or resource template names, else null. */
    static String templateReference(EObject object)
    {
        if (object instanceof DataCompositionSchemaGroupTemplate)
            return ((DataCompositionSchemaGroupTemplate)object).getTemplate();
        if (object instanceof com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldTemplate)
            return ((com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldTemplate)object).getTemplate();
        if (object instanceof com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalFieldsTemplate)
            return ((com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalFieldsTemplate)object).getTemplate();
        return null;
    }

    /**
     * Compares two DCS identities the way 1C does - case-insensitively - because a retained
     * reference spelled `revenue` really does point at the field `Revenue`.
     *
     * <p>This is DELIBERATELY stricter than the resolvers: natural-key lookup, duplicate counting,
     * rename-collision detection and pointer resolution all still compare exactly. A guard may
     * safely see MORE references than a resolver would select, because its only effect is to
     * refuse; loosening the resolvers instead would change which node an address selects, redefine
     * what counts as a duplicate, and could reject schemas that already exist. Guards conservative,
     * resolvers exact - do not "align" these by making the resolvers case-insensitive.
     *
     * @param first one identity, may be {@code null}
     * @param second the other identity, may be {@code null}
     * @return {@code true} when both are present and equal ignoring case
     */
    static boolean sameIdentity(String first, String second)
    {
        return first != null && second != null
            && first.toLowerCase(Locale.ROOT).equals(second.toLowerCase(Locale.ROOT));
    }

    private static boolean textReferences(String text, String identity,
        boolean requireParameterPrefix)
    {
        String normalizedIdentity = identity.toLowerCase(Locale.ROOT);
        int current = 0;
        while (current < text.length())
        {
            if (text.charAt(current) == '"')
            {
                current = afterStringLiteral(text, current);
            }
            else if (!isExpressionTokenCharacter(text.charAt(current)))
            {
                current++;
            }
            else
            {
                int start = current;
                while (current < text.length()
                    && isExpressionTokenCharacter(text.charAt(current)))
                {
                    current++;
                }
                if (tokenReferences(text, start, current, normalizedIdentity, requireParameterPrefix)) return true;
            }
        }
        return false;
    }

    private static boolean tokenReferences(String text, int start, int end, String normalizedIdentity,
        boolean requireParameterPrefix)
    {
        if (requireParameterPrefix && (start == 0 || text.charAt(start - 1) != '&')) return false;
        if (end < text.length() && text.charAt(end) == '(') return false;
        String token = text.substring(start, end).toLowerCase(Locale.ROOT);
        int separator = token.indexOf('.');
        return token.equals(normalizedIdentity) || separator > 0
            && token.substring(0, separator).equals(normalizedIdentity);
    }

    /** Index just past the 1C string literal opening at {@code openingQuote} ({@code ""} escapes a quote). */
    static int afterStringLiteral(String expression, int openingQuote)
    {
        int current = openingQuote + 1;
        while (current < expression.length())
        {
            if (expression.charAt(current) != '"')
            {
                current++;
            }
            else if (current + 1 < expression.length() && expression.charAt(current + 1) == '"')
            {
                current += 2;
            }
            else
            {
                return current + 1;
            }
        }
        return current;
    }

    private static boolean isExpressionTokenCharacter(char value)
    {
        return Character.isLetterOrDigit(value) || value == '_' || value == '.';
    }
}
