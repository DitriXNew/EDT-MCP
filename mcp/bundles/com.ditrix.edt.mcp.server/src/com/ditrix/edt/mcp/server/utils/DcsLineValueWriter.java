/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumeratorValues;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.findEnumerator;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.Line;
import com._1c.g5.v8.dt.mcore.LineValue;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.common.SpreadsheetDocumentCellLineType;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Builds line values with the style family required for XML round trips. */
final class DcsLineValueWriter
{
    private static final String AT = "' at '";

    private DcsLineValueWriter() {}

    static ValueResult lineParameter(JsonElement raw, LineValue expected, String path)
    {
        if (raw == null || !raw.isJsonObject() || !"line".equals(DcsSchemaJson.stringMember(raw.getAsJsonObject(), KEY_KIND)))
            return ValueResult.failure("Line parameter at '" + path
                + "' needs {kind:'line',value:{width:2,style:'Solid'}}. Use the line ValueSpec.");
        String unknown = JsonUtils.unknownMemberError(raw.getAsJsonObject(), path, KEY_KIND, "value");
        return unknown == null ? lineValue(raw.getAsJsonObject().get("value"), expected, path)
            : ValueResult.failure(unknown);
    }
    /** Native LineValue with the style's platform enum family retained for XML round trips. */
    static ValueResult lineValue(JsonElement raw, LineValue expected, String path)
    {
        if (raw == null || !raw.isJsonObject())
            return ValueResult.failure("Line value '" + raw + AT + path
                + "' needs {width:2,style:'Solid'}. Pass a line object.");
        JsonObject body = raw.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(body, path + ".value", "width", "style", "gap", "styleType");
        if (unknown != null) return ValueResult.failure(unknown);
        JsonElement width = body.get("width");
        Integer parsed = parseWidth(width);
        if (parsed == null || parsed < 0)
            return ValueResult.failure("Line width '" + width + AT + path
                + "' is invalid. Pass a non-negative whole number.");
        return applyLineStyle(body, expected, path, parsed);
    }

    private static Enumerator styleFamily(String styleType, Enumerator sample)
    {
        return switch (styleType)
        {
            case "ChartLineType" -> com._1c.g5.v8.dt.metadata.common.ChartLineType.SOLID;
            case "SpreadsheetDocumentDrawingLineType" ->
                com._1c.g5.v8.dt.metadata.common.SpreadsheetDocumentDrawingLineType.SOLID;
            case "GeographicalSchemeLineType" -> com._1c.g5.v8.dt.metadata.common.GeographicalSchemeLineType.SOLID;
            case "SpreadsheetDocumentCellLineType" -> sample;
            default -> null;
        };
    }

    private static Integer parseWidth(JsonElement width)
    {
        return width != null && width.isJsonPrimitive() && width.getAsJsonPrimitive().isNumber()
            ? JsonNumbers.parseIntegralInt(width.toString()) : null;
    }

    private static ValueResult applyLineStyle(JsonObject body, LineValue expected, String path, int parsed)
    {
        Enumerator sample = SpreadsheetDocumentCellLineType.SOLID;
        if (expected != null && expected.getValue() != null && expected.getValue().getStyle() instanceof EnumValue)
            sample = ((EnumValue)expected.getValue().getStyle()).getValue();
        String styleType = optionalString(body, "styleType", path);
        if (parseScratch().stringError != null) return ValueResult.failure(parseScratch().stringError);
        if (styleType != null)
        {
            if (expected != null && !sample.getClass().getSimpleName().equals(styleType))
                return ValueResult.failure("Line styleType '" + styleType + AT + path
                    + "' must be " + sample.getClass().getSimpleName() + ". Use the parameter's style type.");
            sample = styleFamily(styleType, sample);
            if (sample == null)
                return ValueResult.failure("Unknown line styleType '" + styleType
                    + "'. Use SpreadsheetDocumentCellLineType, ChartLineType, SpreadsheetDocumentDrawingLineType or GeographicalSchemeLineType.");
        }
        return buildLine(body, parsed, sample, path);
    }

    private static ValueResult buildLine(JsonObject body, int parsed, Enumerator sample, String path)
    {
        String literal = requiredString(body, "style", path);
        if (parseScratch().stringError != null) return ValueResult.failure(parseScratch().stringError);
        Enumerator selected = findEnumerator(sample, literal);
        if (selected == null)
            return ValueResult.failure("Line style '" + literal + AT + path
                + "' is invalid. Use one of: " + enumeratorValues(sample) + ".");
        Boolean gap = body.has("gap") ? bool(body, "gap", path) : Boolean.FALSE;
        if (gap == null) return ValueResult.failure(parseScratch().booleanError);
        Line line = McoreFactory.eINSTANCE.createLine();
        line.setWidth(parsed);
        line.setGap(gap);
        EnumValue style = McoreFactory.eINSTANCE.createEnumValue();
        style.setValue(selected);
        line.setStyle(style);
        LineValue result = McoreFactory.eINSTANCE.createLineValue();
        result.setValue(line);
        return ValueResult.success(result);
    }
}
