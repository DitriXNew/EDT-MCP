/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.updateAppendError;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;
import java.util.function.Consumer;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAutoSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFieldPlacement;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFieldGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.SelectedItem;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Builds auto selections, individual fields and recursive groups on a detached settings tree. */
final class DcsSelectionItems
{
    private DcsSelectionItems() {}

    static String applyAt(List<SelectedItem> items, int selected, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String at)
    {
        if (!ACTION_REPLACE.equals(action))
        {
            return applySelectedItem(items.get(selected), body, action, languages, at);
        }
        // An authoritative replacement cannot retain the previous title, flags or group children.
        return writeFresh(body, action, languages, at, item -> items.set(selected, item));
    }

    static String append(List<SelectedItem> items, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        String updateError = updateAppendError(action, "selection item", path); //$NON-NLS-1$
        if (updateError != null) return updateError;
        return writeFresh(body, action, languages, path, items::add);
    }

    private static String writeFresh(JsonObject body, String action, DcsPresentationParser.LanguageContext languages,
        String path, Consumer<SelectedItem> attach)
    {
        SelectedItem item = newSelectedItem(body, path);
        if (item == null)
        {
            return parseScratch().selectedKindError;
        }
        String error = applySelectedItem(item, body, action, languages, path);
        if (error == null)
        {
            attach.accept(item);
        }
        return error;
    }

    /**
     * A fresh selection item of the kind the body names, or {@code null} with
     * {@code parseScratch().selectedKindError} set. Shared by append and by an authoritative replace so both
     * build the same shapes from the same kind vocabulary.
     */
    private static SelectedItem newSelectedItem(JsonObject body, String path)
    {
        parseScratch().selectedKindError = null;
        String kind = optionalString(body, KEY_KIND, path);
        if (parseScratch().stringError != null)
        {
            parseScratch().selectedKindError = parseScratch().stringError;
            return null;
        }
        if ("group".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionSelectedFieldGroup();
        }
        if ("auto".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionAutoSelectedField();
        }
        if (kind == null || "field".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionSelectedField();
        }
        parseScratch().selectedKindError = "Selection kind '" + kind //$NON-NLS-1$
            + "' is invalid. Use one of: field, group, auto."; //$NON-NLS-1$
        return null;
    }

    private static String applySelectedItem(SelectedItem item, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (item instanceof DataCompositionAutoSelectedField)
        {
            return applyAutoSelection(item, body, path);
        }
        String error = DcsSelectedFieldProperties.apply(item, body, languages, path);
        if (error != null) return error;
        if (item instanceof DataCompositionSelectedFieldGroup group)
        {
            return applySelectedGroup(body, action, languages, path, group);
        }
        return null;
    }

    private static String applyAutoSelection(SelectedItem item, JsonObject body, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_USE);
        if (members != null)
        {
            return members;
        }
        String mismatch = kindMustBe(body, path, "auto"); //$NON-NLS-1$
        if (mismatch != null)
        {
            return mismatch;
        }
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null)
            {
                return parseScratch().booleanError;
            }
            ((DataCompositionAutoSelectedField)item).setUse(use.booleanValue());
        }
        return null;
    }

    private static String applySelectedGroup(JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path,
        DataCompositionSelectedFieldGroup selectedGroup)
    {
        if (body.has("placement")) //$NON-NLS-1$
        {
            EnumResult<DataCompositionFieldPlacement> placement = enumValue(body, "placement", //$NON-NLS-1$
                path, DataCompositionFieldPlacement.values());
            if (placement.error != null)
            {
                return placement.error;
            }
            selectedGroup.setPlacement(placement.value);
        }
        if (body.has(KEY_ITEMS))
        {
            JsonArray items = array(body, KEY_ITEMS, path);
            if (items == null)
            {
                return parseScratch().arrayError;
            }
            for (int i = 0; i < items.size(); i++)
            {
                JsonObject child = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
                if (child == null)
                {
                    return parseScratch().arrayObjectError;
                }
                String error = append(selectedGroup.getItems(), child, action,
                    languages, path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
                if (error != null)
                {
                    return error;
                }
            }
        }
        return null;
    }
}
