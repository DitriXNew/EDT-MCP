// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;

/** Computes deciding values and formats field-list conflicts for a metadata batch. */
final class FieldListBatchValues
{
    private FieldListBatchValues() {}

    /**
     * The value a write of a deciding property leaves, read by the parser that property's own preparation
     * uses ({@link #prepare}), or {@code null} when that parser refuses it: an {@code Integer} for a length, a
     * {@code Boolean} for a flag, the literal's instance for an enum, the FQN strings of a list reference of
     * the shape {@link #prepareManyReference} accepts (whether they resolve is that preparation's own check;
     * the guard reads only whether the list is empty).
     */
    static Object batchEndValue(PropertyInfo info, JsonElement raw)
    {
        switch (info.valueKind)
        {
            case INTEGER:
                return MetadataPropertyValues.parseInteger(MetadataPropertyValues.asString(raw));
            case BOOLEAN:
                return MetadataPropertyValues.parseBoolean(MetadataPropertyValues.asString(raw));
            case ENUM:
                return enumInstance(info.feature, MetadataPropertyValues.asString(raw));
            case MANY_REFERENCE:
                return referenceFqns(raw);
            default:
                return null;
        }
    }

    /** The instance of the enum literal {@code value} names, resolved as {@link #prepareEnum} does, or {@code null}. */
    static Object enumInstance(EStructuralFeature feature, String value)
    {
        EEnumLiteral literal = MetadataPropertyChoices.resolveEnumLiteral(feature, value);
        return literal == null ? null : literal.getInstance();
    }

    /**
     * The FQN strings of a list-reference value, or {@code null} unless it is a JSON array of non-empty
     * strings - the shape {@link #prepareManyReference} accepts.
     */
    static List<String> referenceFqns(JsonElement raw)
    {
        if (raw == null || !raw.isJsonArray())
        {
            return null; // NOSONAR null = malformed value the parser refuses, empty = a valid empty list
        }
        List<String> fqns = new ArrayList<>();
        for (JsonElement el : raw.getAsJsonArray())
        {
            String fqn = (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
            if (fqn == null || fqn.isEmpty())
            {
                return null; // NOSONAR null = malformed value the parser refuses, empty = a valid empty list
            }
            fqns.add(fqn);
        }
        return fqns;
    }

    /**
     * The refusal of a batch that would START the offer of the field the list names: the list is judged
     * before the property changes, so the property goes first and the list into a separate call. For a field
     * only EDT's validator decides ({@link FieldListSupport.OfferChange#byValidator}) the reason is what the
     * validator accepts: EDT's editor offers that field whatever the property says.
     */
    static String bringsBackRefusal(String list, FieldListSupport.OfferChange change)
    {
        String properties = quotedNames(change.properties, " and "); //$NON-NLS-1$
        String judged = change.byValidator ? "whether EDT's validator accepts that field depends on " //$NON-NLS-1$
            : "whether EDT offers that field depends on "; //$NON-NLS-1$
        return "'" + list + "' cannot be set in the same call as " + properties + " while it names " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + change.address + ": " + judged + properties //$NON-NLS-1$
            + ", and the list is checked against the object as it stands before the call. Set " + properties //$NON-NLS-1$
            + " first, then '" + list + "' in a separate call - or leave " + change.address //$NON-NLS-1$ //$NON-NLS-2$
            + " out of the list."; //$NON-NLS-1$
    }

    /**
     * The refusal of a batch that would END the offer of the field the list names: the list would be left
     * naming a field EDT no longer offers - or, for a field only EDT's validator decides
     * ({@link FieldListSupport.OfferChange#byValidator}), one the validator rejects although EDT's editor
     * still offers it - and a second call would not bring the field back: so leave it out, or keep the
     * property.
     */
    static String takesAwayRefusal(String list, FieldListSupport.OfferChange change)
    {
        String properties = quotedNames(change.properties, " and "); //$NON-NLS-1$
        String why = change.byValidator
            ? "EDT's validator accepts that field now, but would reject it once this call has changed " + properties //$NON-NLS-1$
                + ", so the list would be left naming a field EDT's validator marks as an error" //$NON-NLS-1$
            : "EDT offers that field now, but would no longer offer it once this call has changed " + properties //$NON-NLS-1$
                + ", so the list would be left naming a field EDT does not offer"; //$NON-NLS-1$
        return "'" + list + "' cannot be set in the same call as " + properties + " while it names " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + change.address + ": " + why + ". Leave " + change.address + " out of the list, or do not change " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + quotedNames(change.properties, " or ") + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Property names quoted for a refusal: 'a', 'a' and 'b', 'a', 'b' and 'c' - {@code last} joins the last two. */
    static String quotedNames(List<String> names, String last)
    {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < names.size(); i++)
        {
            if (i > 0)
            {
                text.append(i == names.size() - 1 ? last : ", "); //$NON-NLS-1$
            }
            text.append('\'').append(names.get(i)).append('\'');
        }
        return text.toString();
    }
}
