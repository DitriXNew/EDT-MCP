/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldCase;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldsCaseVariants;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.UserField;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes user-defined fields and case variants on a detached settings tree. */
final class DcsUserFieldWriter
{
    private DcsUserFieldWriter() {}

    static String applyUserFieldsPath(DataCompositionSettings settings, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version)
    {
        DataCompositionUserFields holder = ACTION_REPLACE.equals(action) && path.isEmpty()
            ? null : copy(settings.getUserFields());
        if (holder == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find userFields. Use action='upsert' to create them."; //$NON-NLS-1$
            }
            holder = DcsFactory.eINSTANCE.createDataCompositionUserFields();
        }
        String error;
        if (path.isEmpty())
        {
            error = applyUserFields(holder, body, action, languages, version, "userFields"); //$NON-NLS-1$
        }
        else if (path.size() >= 2 && KEY_ITEMS.equals(path.get(0)))
        {
            error = applyUserFieldAt(path, body, action, languages, version, holder);
        }
        else
        {
            return "User-field address must end at userFields, userFields/items/<index>, or an " //$NON-NLS-1$
                + "exact variants/items/<index> descendant of a case field. Copy the canonical " //$NON-NLS-1$
                + "address from get."; //$NON-NLS-1$
        }
        if (error == null) settings.setUserFields(holder);
        return error;
    }

    private static String applyCaseFieldPath(List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String at, UserField field)
    {
        String error;
        DataCompositionUserFieldCase caseField = (DataCompositionUserFieldCase)field;
        List<String> tail = path.subList(3, path.size());
        DataCompositionUserFieldsCaseVariants variants = ACTION_REPLACE.equals(action)
            && tail.isEmpty() ? null : copy(caseField.getVariants());
        if (variants == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find variants at '" + at //$NON-NLS-1$
                    + "/variants'. Use action='upsert' to create them."; //$NON-NLS-1$
            }
            variants = DcsFactory.eINSTANCE.createDataCompositionUserFieldsCaseVariants();
        }
        error = DcsUserFieldVariants.applyPath(variants, tail, body, action, languages,
            at + "/variants"); //$NON-NLS-1$
        if (error == null) caseField.setVariants(variants);
        return error;
    }

    private static String applyUserFieldAt(List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, DataCompositionUserFields holder)
    {
        String error;
        int selected = index(path.get(1), holder.getItems().size(), "userFields/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        String at = "userFields/items/" + path.get(1); //$NON-NLS-1$
        UserField field = holder.getItems().get(selected);
        if (path.size() == 2 && ACTION_REPLACE.equals(action))
        {
            return DcsUserFieldItems.replace(body, action, languages, version, at, selected, holder);
        }
        else if (path.size() == 2)
        {
            error = DcsUserFieldItems.apply(field, body, action, languages, version, at);
        }
        else if (!(field instanceof DataCompositionUserFieldCase)
            || !"variants".equals(path.get(2))) //$NON-NLS-1$
        {
            return "User-field child address at '" + at //$NON-NLS-1$
                + "' is authorable only for a case field through variants/items/<index>. " //$NON-NLS-1$
                + "Copy the canonical case-variant address from get."; //$NON-NLS-1$
        }
        else
        {
            return applyCaseFieldPath(path, body, action, languages, at, field);
        }
        return error;
    }

    static String applyUserFields(DataCompositionUserFields holder, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null) return members;
        if (!body.has(KEY_ITEMS)) return null;
        JsonArray array = array(body, KEY_ITEMS, path);
        if (array == null) return parseScratch().arrayError;
        if (ACTION_REPLACE.equals(action)) holder.getItems().clear();
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact user-field index at '" + path //$NON-NLS-1$
                + "'. Use upsert to append a user field."; //$NON-NLS-1$
        }
        for (int i = 0; i < array.size(); i++)
        {
            String itemError = DcsUserFieldItems.append(holder, action, languages, version, path, array, i);
            if (itemError != null) return itemError;
        }
        return null;
    }

    static String removeUserFieldsPath(DataCompositionUserFields holder, List<String> path,
        String where)
    {
        if (holder == null) return "No userFields exist at '" + where + "'. Re-run get."; //$NON-NLS-1$ //$NON-NLS-2$
        if (path.size() < 2 || !KEY_ITEMS.equals(path.get(0)))
        {
            return "User-field removal at '" + where //$NON-NLS-1$
                + "' needs items/<index>. Copy the exact address from get."; //$NON-NLS-1$
        }
        int selected = index(path.get(1), holder.getItems().size(), where + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (path.size() == 2)
        {
            holder.getItems().remove(selected);
            return null;
        }
        return DcsUserFieldRemoval.removeChild(holder, path, where, selected);
    }
}
