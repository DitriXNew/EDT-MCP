/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.MAX_ADDITIONAL_PARAMETER_LENGTH;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.MAX_STRING_LENGTH;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateReader.Text;

import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.LanguageSettings;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.content.FillType;
import com._1c.g5.v8.dt.moxel.content.LocalString;
import com.google.gson.JsonObject;

final class SpreadsheetCellText
{
    private SpreadsheetCellText() { }

    static void putCellText(SpreadsheetDocument document, Cell cell, JsonObject data)
    {
        FillType fill = cell == null ? FillType.TEXT : fillType(document, cell.getFormatIndex());
        boolean parameter = fill == FillType.PARAMETER;
        String type;
        if (parameter)
        {
            type = "parameter"; //$NON-NLS-1$
        }
        else if (fill == FillType.TEMPLATE)
        {
            type = "template"; //$NON-NLS-1$
        }
        else
        {
            type = "text"; //$NON-NLS-1$
        }
        data.addProperty("type", type); //$NON-NLS-1$
        Text text = displayText(document, cell, fill);
        if (text != null && notEmpty(text.value()))
        {
            putString(data, parameter ? "parameter" : "text", text.value()); //$NON-NLS-1$ //$NON-NLS-2$
            if (text.language() != null) putString(data, "language", text.language()); //$NON-NLS-1$
        }
        if (cell != null)
        {
            putParameter(data, "detailParameter", cell.getDetailParameter()); //$NON-NLS-1$
            putParameter(data, "pictureParameter", cell.getPictureParameter()); //$NON-NLS-1$
        }
    }

    static Text displayText(SpreadsheetDocument document, Cell cell, FillType fill)
    {
        if (cell == null)
        {
            return null;
        }
        return fill == FillType.PARAMETER ? new Text(null, cell.getParameter())
            : cellText(cell.getText(), document.getLanguageSettings());
    }

    static Text cellText(LocalString text, LanguageSettings langs)
    {
        if (text == null)
        {
            return null;
        }
        var content = text.getContent();
        String current = langs == null ? null : langs.getCurrentLanguage();
        String fallback = langs == null ? null : langs.getDefaultLanguage();
        for (String key : new String[] {current, fallback, "#"})
        {
            String value = key == null ? null : content.get(key);
            if (value != null && !value.isEmpty())
            {
                return new Text(key, value);
            }
        }
        return firstNonEmpty(text);
    }

    private static Text firstNonEmpty(LocalString text)
    {
        for (var entry : text.getContent())
        {
            if (entry.getValue() != null && !entry.getValue().isEmpty())
            {
                return new Text(entry.getKey(), entry.getValue());
            }
        }
        return null;
    }

    static FillType fillType(SpreadsheetDocument document, int index)
    {
        return index >= 0 && index < document.getFormats().size()
            ? document.getFormats().get(index).getFillType() : FillType.TEXT;
    }

    static boolean notEmpty(String value)
    {
        return value != null && !value.isEmpty();
    }

    static void putParameter(JsonObject data, String key, String value)
    {
        if (notEmpty(value))
        {
            putString(data, key, value, MAX_ADDITIONAL_PARAMETER_LENGTH);
        }
    }

    static void putString(JsonObject data, String key, String value)
    {
        putString(data, key, value, MAX_STRING_LENGTH);
    }

    static void putString(JsonObject data, String key, String value, int maxLength)
    {
        if (value.length() <= maxLength)
        {
            data.addProperty(key, value);
            return;
        }
        int end = Character.isHighSurrogate(value.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        data.addProperty(key, value.substring(0, end));
        data.addProperty(key + "Truncated", true);
    }
}
