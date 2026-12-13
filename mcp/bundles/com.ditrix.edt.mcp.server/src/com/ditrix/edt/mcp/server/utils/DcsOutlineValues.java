/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.emptyIfNull;
import static com.ditrix.edt.mcp.server.utils.DcsStructureReader.typeItemName;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.core.DesignTimeValue;
import com._1c.g5.v8.dt.dcs.model.core.DesignTimeValueValue;
import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com._1c.g5.v8.dt.mcore.BooleanValue;
import com._1c.g5.v8.dt.mcore.DateValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.ReferenceValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeValue;
import com._1c.g5.v8.dt.mcore.Value;

/** Describes typed DCS operands and localized presentations. */
final class DcsOutlineValues
{
    private DcsOutlineValues() { }

    // ==================== Shared value / type / presentation helpers ====================

    /**
     * Describes an mcore {@link Value} (a filter/order/selection operand) as a short, readable string.
     * The common DCS cases are resolved by their typed API: a {@link DataCompositionField} (a bound field
     * path - the ordinary case for the left side of a comparison, an order field, or a selected field) by
     * its path; the primitive value wrappers by their literal; a {@link DesignTimeValueValue} (a
     * design-time parameter/expression reference) by its raw text. Anything else degrades to its EClass
     * simple name rather than throwing (mirrors {@code FormStructureReader}'s reflective degrade
     * philosophy, applied here to a typed union of ~50 possible {@code Value} subtypes).
     *
     * @return the described value, or {@code ""} when {@code value} is {@code null}
     */
    static String describeValue(Value value)
    {
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (value instanceof DataCompositionField)
        {
            return emptyIfNull(((DataCompositionField)value).getValue());
        }
        String simple = describeSimpleValue(value);
        if (simple != null)
        {
            return simple;
        }
        String typed = describeTypedValue(value);
        if (typed != null)
        {
            return typed;
        }
        return value.eClass().getName();
    }

    /**
     * Describes a primitive {@code mcore} value wrapper (String / Number / Boolean / Date) - the leaf
     * case of {@link #describeValue}, split out to keep that method's cognitive complexity low.
     *
     * @return the described value, or {@code null} when {@code value} is none of the primitive wrappers
     */
    private static String describeSimpleValue(Value value)
    {
        if (value instanceof StringValue)
        {
            return "\"" + emptyIfNull(((StringValue)value).getValue()) + "\""; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (value instanceof NumberValue)
        {
            Object number = ((NumberValue)value).getValue();
            return number != null ? number.toString() : ""; //$NON-NLS-1$
        }
        if (value instanceof BooleanValue)
        {
            return Boolean.toString(((BooleanValue)value).isValue());
        }
        if (value instanceof DateValue)
        {
            Object date = ((DateValue)value).getValue();
            return date != null ? date.toString() : ""; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Describes a typed-reference {@code mcore} value (Enum / Type / Reference / design-time value) -
     * the other leaf case of {@link #describeValue}, split out to keep that method's cognitive
     * complexity low.
     *
     * @return the described value, or {@code null} when {@code value} is none of these typed-reference
     *         kinds
     */
    private static String describeTypedValue(Value value)
    {
        if (value instanceof EnumValue)
        {
            return describeEnumLiteral(((EnumValue)value).getValue());
        }
        if (value instanceof TypeValue)
        {
            TypeItem typeItem = ((TypeValue)value).getValue();
            return typeItem != null ? typeItemName(typeItem) : ""; //$NON-NLS-1$
        }
        if (value instanceof ReferenceValue)
        {
            Object ref = ((ReferenceValue)value).getValue();
            return ref != null ? ref.toString() : ""; //$NON-NLS-1$
        }
        if (value instanceof DesignTimeValueValue)
        {
            DesignTimeValue designTimeValue = ((DesignTimeValueValue)value).getValue();
            return designTimeValue != null ? emptyIfNull(designTimeValue.getValue()) : ""; //$NON-NLS-1$
        }
        return null;
    }

    /** An {@link EnumValue}'s literal: the {@link Enumerator} name, or its raw {@code toString()}. */
    private static String describeEnumLiteral(Object literal)
    {
        if (literal instanceof Enumerator)
        {
            return ((Enumerator)literal).getName();
        }
        return literal != null ? literal.toString() : ""; //$NON-NLS-1$
    }

    static String joinValues(List<Value> values)
    {
        if (values == null || values.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        List<String> parts = new ArrayList<>();
        for (Value value : values)
        {
            parts.add(describeValue(value));
        }
        return String.join(", ", parts); //$NON-NLS-1$
    }

    /**
     * Reads the presentation text for the given language CODE: a localized {@link LocalString} (keyed by
     * language code, never by language name - CLAUDE.md don't #2) takes priority when present and
     * non-empty for the requested language, else the language-neutral {@link Presentation#getValue()}.
     *
     * @return the presentation text, or {@code ""} when {@code presentation} is {@code null} or carries
     *         neither a localized nor a neutral value
     */
    static String presentationText(Presentation presentation, String language)
    {
        if (presentation == null)
        {
            return ""; //$NON-NLS-1$
        }
        LocalString local = presentation.getLocalValue();
        if (local != null)
        {
            String text = MetadataLanguageUtils.getSynonymForLanguage(local.getContent().map(), language);
            if (!text.isEmpty())
            {
                return text;
            }
        }
        String value = presentation.getValue();
        return value != null ? value : ""; //$NON-NLS-1$
    }
}
