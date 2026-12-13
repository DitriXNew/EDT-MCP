/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemViewMode;
import com.google.gson.JsonObject;

/** Applies group and axis display options in the order EDT stores them. */
final class DcsAxisScaffold
{
    private DcsAxisScaffold() {}

    static String applyGroupScaffold(DataCompositionGroup group, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        String holder = applyGroupHolderScaffold(group, body, languages, path);
        if (holder != null)
        {
            return holder;
        }
        if (body.has("itemsViewMode")) //$NON-NLS-1$
        {
            EnumResult<DataCompositionSettingsItemViewMode> value = enumValue(body, "itemsViewMode", //$NON-NLS-1$
                path, DataCompositionSettingsItemViewMode.values());
            if (value.error != null)
            {
                return value.error;
            }
            group.setItemsViewMode(value.value);
        }
        if (body.has("itemsUserSettingID")) //$NON-NLS-1$
        {
            String value = optionalString(body, "itemsUserSettingID", path); //$NON-NLS-1$
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
            group.setItemsUserSettingID(value);
        }
        if (body.has("itemsUserSettingPresentation")) //$NON-NLS-1$
        {
            PresentationResult value = presentation(body.get("itemsUserSettingPresentation"), //$NON-NLS-1$
                languages, path + ".itemsUserSettingPresentation"); //$NON-NLS-1$
            if (value.error != null)
            {
                return value.error;
            }
            group.setItemsUserSettingPresentation(value.value);
        }
        return null;
    }

    private static String applyGroupHolderScaffold(DataCompositionGroup group, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(KEY_VIEW_MODE))
        {
            EnumResult<DataCompositionSettingsItemViewMode> value = enumValue(body, KEY_VIEW_MODE,
                path, DataCompositionSettingsItemViewMode.values());
            if (value.error != null)
            {
                return value.error;
            }
            group.setViewMode(value.value);
        }
        if (body.has(KEY_USER_SETTING_ID))
        {
            String value = optionalString(body, KEY_USER_SETTING_ID, path);
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
            group.setUserSettingID(value);
        }
        if (body.has(KEY_USER_SETTING_PRESENTATION))
        {
            PresentationResult value = presentation(body.get(KEY_USER_SETTING_PRESENTATION), languages,
                path + ".userSettingPresentation"); //$NON-NLS-1$
            if (value.error != null)
            {
                return value.error;
            }
            group.setUserSettingPresentation(value.value);
        }
        return null;
    }

    /**
     * viewMode, userSettingID and userSettingPresentation of a table, chart, or axis group, then the
     * same three members under each prefix (for example {@code rowsViewMode}). Body members and EMF
     * features share these names.
     */
    static String applyAxisScaffold(EObject target, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path, String... prefixes)
    {
        List<String> all = new ArrayList<>();
        all.add(""); //$NON-NLS-1$
        all.addAll(Arrays.asList(prefixes));
        for (String prefix : all)
        {
            String error = applyPrefix(target, body, languages, path, prefix);
            if (error != null) return error;
        }
        return null;
    }

    private static String applyPrefix(EObject target, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path, String prefix)
    {
        String viewMember = prefix.isEmpty() ? KEY_VIEW_MODE : prefix + "ViewMode"; //$NON-NLS-1$
        if (body.has(viewMember))
        {
            EnumResult<DataCompositionSettingsItemViewMode> value = enumValue(body, viewMember,
                path, DataCompositionSettingsItemViewMode.values());
            if (value.error != null) return value.error;
            DcsStructureWriter.setFeature(target, viewMember, value.value);
        }
        String idMember = prefix.isEmpty() ? KEY_USER_SETTING_ID : prefix + "UserSettingID"; //$NON-NLS-1$
        if (body.has(idMember))
        {
            String value = optionalString(body, idMember, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            DcsStructureWriter.setFeature(target, idMember, value);
        }
        return applyPresentation(target, body, languages, path, prefix);
    }

    private static String applyPresentation(EObject target, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path, String prefix)
    {
        String presentationMember = prefix.isEmpty() ? KEY_USER_SETTING_PRESENTATION
            : prefix + "UserSettingPresentation"; //$NON-NLS-1$
        if (body.has(presentationMember))
        {
            PresentationResult value = presentation(body.get(presentationMember), languages,
                path + "." + presentationMember); //$NON-NLS-1$
            if (value.error != null) return value.error;
            DcsStructureWriter.setFeature(target, presentationMember, value.value);
        }
        return null;
    }
}
