/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldsCaseVariants;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldsVariant;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes case variants and their filter descendants on a detached user field. */
final class DcsUserFieldVariants
{
    private static final String PRESENTATION_VALUE = "presentationValue"; //$NON-NLS-1$

    private DcsUserFieldVariants() {}

    static String apply(DataCompositionUserFieldsCaseVariants holder,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null) return members;
        if (!body.has(KEY_ITEMS)) return null;
        JsonArray array = array(body, KEY_ITEMS, path);
        if (array == null) return parseScratch().arrayError;
        if (ACTION_REPLACE.equals(action)) holder.getItems().clear();
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact case-variant address ending in " //$NON-NLS-1$
                + "variants/items/<index>. Copy it from get; use upsert to append one."; //$NON-NLS-1$
        }
        for (int i = 0; i < array.size(); i++)
        {
            JsonObject itemBody = arrayObject(array, i, path + ".items"); //$NON-NLS-1$
            if (itemBody == null) return parseScratch().arrayObjectError;
            DataCompositionUserFieldsVariant variant =
                DcsFactory.eINSTANCE.createDataCompositionUserFieldsVariant();
            String error = applyUserFieldVariant(variant, itemBody, action, languages,
                path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
            holder.getItems().add(variant);
        }
        return null;
    }

    static String applyPath(DataCompositionUserFieldsCaseVariants holder,
        List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String where)
    {
        if (path.isEmpty())
        {
            return apply(holder, body, action, languages, where);
        }
        if (path.size() < 2 || !KEY_ITEMS.equals(path.get(0)))
        {
            return "Case-variant address at '" + where //$NON-NLS-1$
                + "' must continue with items/<index>. Copy the canonical address from get."; //$NON-NLS-1$
        }
        int selected = index(path.get(1), holder.getItems().size(), where + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        DataCompositionUserFieldsVariant variant = holder.getItems().get(selected);
        String at = where + "/items/" + path.get(1); //$NON-NLS-1$
        if (path.size() == 2)
        {
            if (ACTION_REPLACE.equals(action))
            {
                variant = DcsFactory.eINSTANCE.createDataCompositionUserFieldsVariant();
                holder.getItems().set(selected, variant);
            }
            return applyUserFieldVariant(variant, body, action, languages, at);
        }
        if (!DcsSettingsWriter.TYPE_FILTER.equals(path.get(2)))
        {
            return "Case-variant child address at '" + at //$NON-NLS-1$
                + "' is authorable only through filter/items/<index>. Copy it from get."; //$NON-NLS-1$
        }
        return applyFilterPath(variant, path.subList(3, path.size()), body, action, languages, at);
    }

    private static String applyFilterPath(DataCompositionUserFieldsVariant variant, List<String> tail,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String at)
    {
        DataCompositionFilter filter = ACTION_REPLACE.equals(action) && tail.isEmpty()
            ? null : copy(variant.getFilter());
        if (filter == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find filter at '" + at //$NON-NLS-1$
                    + "/filter'. Use action='upsert' to create it."; //$NON-NLS-1$
            }
            filter = DcsFactory.eINSTANCE.createDataCompositionFilter();
        }
        String error = DcsFilterWriter.applyFilterPath(filter, tail, body, action, languages, at + "/filter"); //$NON-NLS-1$
        if (error == null) variant.setFilter(filter);
        return error;
    }

    private static String applyUserFieldVariant(DataCompositionUserFieldsVariant variant,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_USE, DcsSettingsWriter.TYPE_FILTER, DcsWriter.KEY_VALUE,
            PRESENTATION_VALUE);
        if (members != null) return members;
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null) return parseScratch().booleanError;
            variant.setUse(use.booleanValue());
        }
        return applyVariantValues(variant, body, action, languages, path);
    }

    private static String applyVariantFilter(DataCompositionUserFieldsVariant variant, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(DcsSettingsWriter.TYPE_FILTER))
        {
            JsonObject filterBody = object(body, DcsSettingsWriter.TYPE_FILTER, path);
            if (filterBody == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, variant.getFilter(), path + ".filter"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionFilter filter = ACTION_REPLACE.equals(action) ? null
                : copy(variant.getFilter());
            if (filter == null) filter = DcsFactory.eINSTANCE.createDataCompositionFilter();
            String error = DcsFilterWriter.applyFilter(filter, filterBody, action, languages, path + ".filter"); //$NON-NLS-1$
            if (error != null) return error;
            variant.setFilter(filter);
        }
        return null;
    }

    private static String applyVariantValues(DataCompositionUserFieldsVariant variant, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, String path)
    {
        String filterError = applyVariantFilter(variant, body, action, languages, path);
        if (filterError != null) return filterError;
        if (body.has(DcsWriter.KEY_VALUE))
        {
            ValueResult parsed = DcsSettingsValueWriter.value(body.get(DcsWriter.KEY_VALUE), path + ".value"); //$NON-NLS-1$
            if (parsed.error != null) return parsed.error;
            variant.setValue(parsed.value);
        }
        if (body.has(PRESENTATION_VALUE))
        {
            PresentationResult parsed = presentation(body.get(PRESENTATION_VALUE), languages,
                path + ".presentationValue"); //$NON-NLS-1$
            if (parsed.error != null) return parsed.error;
            variant.setPresentationValue(parsed.value);
        }
        return null;
    }
}
