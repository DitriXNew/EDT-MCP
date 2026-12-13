/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.mcore.BooleanValue;
import com._1c.g5.v8.dt.mcore.DateValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.Line;
import com._1c.g5.v8.dt.mcore.LineValue;
import com._1c.g5.v8.dt.mcore.NullValue;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.StandardBeginningDate;
import com._1c.g5.v8.dt.mcore.StandardBeginningDateValue;
import com._1c.g5.v8.dt.mcore.StandardPeriod;
import com._1c.g5.v8.dt.mcore.StandardPeriodValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.TypedValueList;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Projects stored values to the exact ValueSpec form used by the writer. */
final class DcsSettingsProjection
{
    private DcsSettingsProjection() {}

    /**
     * The {kind, value} form DcsSettingsValueWriter.value() reads, projected from a stored value. A standard period or
     * beginning date carries its variant and the dates it has, a value list its last id and every
     * item's id, value, presentation and check state - so the round trip is exact - and each nested
     * item value projects the same way.
     */
    static UntypedProjection untypedProjection(Value stored)
    {
        if (stored instanceof LineValue line) return lineProjection(line.getValue());
        if (stored instanceof StandardPeriodValue period) return periodProjection(period.getValue());
        if (stored instanceof StandardBeginningDateValue beginning)
            return beginningProjection(beginning.getValue());
        if (stored instanceof TypedValueList values)
        {
            UntypedProjection list = DcsValueListProjection.valueListProjection(values);
            return list.body() == null ? list : projection(KIND_VALUE_LIST, list.body());
        }
        return scalarProjection(stored);
    }

    private static UntypedProjection beginningProjection(StandardBeginningDate beginning)
    {
        if (beginning == null)
        {
            return UntypedProjection.refused("the StandardBeginningDateValue holds no date; a " //$NON-NLS-1$
                + "standardBeginningDate body always writes one"); //$NON-NLS-1$
        }
        JsonObject object = new JsonObject();
        object.addProperty(KEY_VARIANT, beginning.getVariant().getLiteral());
        if (beginning.getDate() != null) object.addProperty(KEY_DATE, beginning.getDate().toString());
        return projection(KIND_STANDARD_BEGINNING_DATE, object);
    }

    private static UntypedProjection lineProjection(Line line)
    {
        if (line == null || !(line.getStyle() instanceof EnumValue)
            || ((EnumValue)line.getStyle()).getValue() == null)
            return UntypedProjection.refused("the LineValue needs a line with an enum style; use update to repair it");
        Enumerator style = ((EnumValue)line.getStyle()).getValue();
        JsonObject object = new JsonObject();
        object.addProperty("width", line.getWidth());
        object.addProperty("gap", line.isGap());
        object.addProperty("style", style.getLiteral());
        object.addProperty("styleType", style.getClass().getSimpleName());
        return projection("line", object);
    }

    private static UntypedProjection periodProjection(StandardPeriod period)
    {
        if (period == null)
        {
            return UntypedProjection.refused("the StandardPeriodValue holds no period; a " //$NON-NLS-1$
                + "standardPeriod body always writes one"); //$NON-NLS-1$
        }
        JsonObject object = new JsonObject();
        object.addProperty(KEY_VARIANT, period.getVariant().getLiteral());
        if (period.getStartDate() != null) object.addProperty(KEY_START_DATE, period.getStartDate().toString());
        if (period.getEndDate() != null) object.addProperty(KEY_END_DATE, period.getEndDate().toString());
        return projection(KIND_STANDARD_PERIOD, object);
    }

    private static UntypedProjection projection(String kind, JsonElement payload)
    {
        JsonObject body = new JsonObject();
        body.addProperty(KEY_KIND, kind);
        if (payload != null) body.add("value", payload); //$NON-NLS-1$
        return UntypedProjection.of(body);
    }

    private static UntypedProjection scalarProjection(Value stored)
    {
        if (stored instanceof DataCompositionField field)
            return projection("field", nullableText(field.getValue())); //$NON-NLS-1$
        if (stored instanceof DataCompositionParameter parameter)
            return projection("parameter", nullableText(parameter.getValue())); //$NON-NLS-1$
        if (stored instanceof com._1c.g5.v8.dt.dcs.model.core.DesignTimeValueValue expression)
        {
            var design = expression.getValue();
            return projection("expression", design == null ? JsonNull.INSTANCE : nullableText(design.getValue())); //$NON-NLS-1$
        }
        return primitiveProjection(stored);
    }

    private static UntypedProjection primitiveProjection(Value stored)
    {
        String kind;
        JsonElement payload;
        if (stored instanceof StringValue)
        {
            kind = "string"; //$NON-NLS-1$
            payload = nullableText(((StringValue)stored).getValue());
        }
        else if (stored instanceof NumberValue)
        {
            java.math.BigDecimal number = ((NumberValue)stored).getValue();
            kind = "number"; //$NON-NLS-1$
            payload = number == null ? JsonNull.INSTANCE : new JsonPrimitive(number);
        }
        else if (stored instanceof BooleanValue)
        {
            kind = "boolean"; //$NON-NLS-1$
            payload = new JsonPrimitive(((BooleanValue)stored).isValue());
        }
        else if (stored instanceof DateValue)
        {
            com._1c.g5.v8.dt.mcore.util.Date date = ((DateValue)stored).getValue();
            kind = "date"; //$NON-NLS-1$
            payload = date == null ? JsonNull.INSTANCE : new JsonPrimitive(date.toString());
        }
        else if (stored instanceof NullValue)
        {
            kind = "null"; //$NON-NLS-1$
            payload = null;
        }
        else
        {
            return UntypedProjection.refused(stored.eClass().getName()
                + " is not an untyped ValueSpec kind"); //$NON-NLS-1$
        }
        return projection(kind, payload);
    }

    static JsonElement nullableText(String text)
    {
        return text == null ? JsonNull.INSTANCE : new JsonPrimitive(text);
    }

    /**
     * A stored value projected to the {kind, value} body DcsSettingsValueWriter.value() reads, or the reason it has none: a
     * kind DcsSettingsValueWriter.value() does not build, or a member its body does not carry.
     */
    record UntypedProjection(JsonElement body, String refusal)
    {
        static UntypedProjection of(JsonElement body)
        {
            return new UntypedProjection(body, null);
        }

        static UntypedProjection refused(String refusal)
        {
            return new UntypedProjection(null, refusal);
        }
    }
}
