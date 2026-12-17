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

import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceUse;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemViewMode;
import com._1c.g5.v8.dt.dcs.model.settings.FilterItem;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com.google.gson.JsonObject;

/** Writes common view modes and user setting IDs on a detached settings tree. */
final class DcsSettingsScaffold
{
    private static final String USER_SETTING_PRESENTATION = ".userSettingPresentation"; //$NON-NLS-1$

    private DcsSettingsScaffold() {}

    static String applyItemsScaffold(DataCompositionSettings settings, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has("itemsViewMode")) //$NON-NLS-1$
        {
            EnumResult<DataCompositionSettingsItemViewMode> value = enumValue(body, "itemsViewMode", //$NON-NLS-1$
                path, DataCompositionSettingsItemViewMode.values());
            if (value.error != null)
            {
                return value.error;
            }
            settings.setItemsViewMode(value.value);
        }
        if (body.has("itemsUserSettingID")) //$NON-NLS-1$
        {
            String value = optionalString(body, "itemsUserSettingID", path); //$NON-NLS-1$
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
            settings.setItemsUserSettingID(value);
        }
        if (body.has("itemsUserSettingPresentation")) //$NON-NLS-1$
        {
            PresentationResult value = presentation(body.get("itemsUserSettingPresentation"), //$NON-NLS-1$
                languages, path + ".itemsUserSettingPresentation"); //$NON-NLS-1$
            if (value.error != null)
            {
                return value.error;
            }
            settings.setItemsUserSettingPresentation(value.value);
        }
        return null;
    }

    static String applyHolderScaffold(Object holder, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        EnumResult<DataCompositionSettingsItemViewMode> view = null;
        if (body.has(KEY_VIEW_MODE))
        {
            view = enumValue(body, KEY_VIEW_MODE, path,
                DataCompositionSettingsItemViewMode.values());
            if (view.error != null)
            {
                return view.error;
            }
        }
        String id = null;
        if (body.has(KEY_USER_SETTING_ID))
        {
            id = optionalString(body, KEY_USER_SETTING_ID, path);
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
        }
        Presentation presentation = null;
        if (body.has(KEY_USER_SETTING_PRESENTATION))
        {
            PresentationResult parsed = presentation(body.get(KEY_USER_SETTING_PRESENTATION),
                languages, path + USER_SETTING_PRESENTATION);
            if (parsed.error != null)
            {
                return parsed.error;
            }
            presentation = parsed.value;
        }
        new HolderOptions(body, view, id, presentation).applyTo(holder);
        return null;
    }

    /** These model types expose the same setters without a shared settings interface. */
    private record HolderOptions(JsonObject body, EnumResult<DataCompositionSettingsItemViewMode> view,
        String id, Presentation presentation)
    {
        void applyTo(Object holder)
        {
            if (holder instanceof DataCompositionSelectedFields value)
            {
                apply(value::setViewMode, value::setUserSettingID, value::setUserSettingPresentation);
            }
            else if (holder instanceof DataCompositionFilter value)
            {
                apply(value::setViewMode, value::setUserSettingID, value::setUserSettingPresentation);
            }
            else if (holder instanceof DataCompositionOrder value)
            {
                apply(value::setViewMode, value::setUserSettingID, value::setUserSettingPresentation);
            }
            else if (holder instanceof DataCompositionConditionalAppearance value)
            {
                apply(value::setViewMode, value::setUserSettingID, value::setUserSettingPresentation);
            }
        }

        private void apply(Consumer<DataCompositionSettingsItemViewMode> setView, Consumer<String> setId,
            Consumer<Presentation> setPresentation)
        {
            if (view != null) setView.accept(view.value);
            if (body.has(KEY_USER_SETTING_ID)) setId.accept(id);
            if (body.has(KEY_USER_SETTING_PRESENTATION)) setPresentation.accept(presentation);
        }
    }

    static String applyGroupScaffold(DataCompositionGroup group, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        return DcsAxisScaffold.applyGroupScaffold(group, body, languages, path);
    }

    /**
     * viewMode, userSettingID and userSettingPresentation of a table, chart, or axis group, then the
     * same three members under each prefix (for example {@code rowsViewMode}). Body members and EMF
     * features share these names.
     */
    static String applyAxisScaffold(EObject target, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path, String... prefixes)
    {
        return DcsAxisScaffold.applyAxisScaffold(target, body, languages, path, prefixes);
    }

    static String applyConditionalAppearanceItemScaffold(
        DataCompositionConditionalAppearanceItem item, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(KEY_VIEW_MODE))
        {
            EnumResult<DataCompositionSettingsItemViewMode> value = enumValue(body, KEY_VIEW_MODE,
                path, DataCompositionSettingsItemViewMode.values());
            if (value.error != null) return value.error;
            item.setViewMode(value.value);
        }
        if (body.has(KEY_USER_SETTING_ID))
        {
            String value = optionalString(body, KEY_USER_SETTING_ID, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            item.setUserSettingID(value);
        }
        if (body.has(KEY_USER_SETTING_PRESENTATION))
        {
            PresentationResult value = presentation(body.get(KEY_USER_SETTING_PRESENTATION),
                languages, path + USER_SETTING_PRESENTATION);
            if (value.error != null) return value.error;
            item.setUserSettingPresentation(value.value);
        }
        return null;
    }

    static String applyFilterItemScaffold(FilterItem item, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        return DcsSettingsFilterScaffold.applyFilterItemScaffold(item, body, languages, path);
    }

    static String applyParameterScaffold(SettingsParameterValue item, JsonObject body,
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
            item.setViewMode(value.value);
        }
        if (body.has(KEY_USER_SETTING_ID))
        {
            String value = optionalString(body, KEY_USER_SETTING_ID, path);
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
            item.setUserSettingID(value);
        }
        if (body.has(KEY_USER_SETTING_PRESENTATION))
        {
            PresentationResult value = presentation(body.get(KEY_USER_SETTING_PRESENTATION), languages,
                path + USER_SETTING_PRESENTATION);
            if (value.error != null)
            {
                return value.error;
            }
            item.setUserSettingPresentation(value.value);
        }
        return null;
    }

    private static final Map<String, BiConsumer<DataCompositionConditionalAppearanceItem,
        DataCompositionConditionalAppearanceUse>> APPEARANCE_USES = Map.of(
            "useInGroup", DataCompositionConditionalAppearanceItem::setUseInGroup, //$NON-NLS-1$
            "useInHierarchicalGroup", DataCompositionConditionalAppearanceItem::setUseInHierarchicalGroup, //$NON-NLS-1$
            "useInOverall", DataCompositionConditionalAppearanceItem::setUseInOverall, //$NON-NLS-1$
            "useInFieldsHeader", DataCompositionConditionalAppearanceItem::setUseInFieldsHeader, //$NON-NLS-1$
            "useInHeader", DataCompositionConditionalAppearanceItem::setUseInHeader, //$NON-NLS-1$
            "useInParameters", DataCompositionConditionalAppearanceItem::setUseInParameters, //$NON-NLS-1$
            "useInFilter", DataCompositionConditionalAppearanceItem::setUseInFilter, //$NON-NLS-1$
            "useInResourceFieldsHeader", DataCompositionConditionalAppearanceItem::setUseInResourceFieldsHeader, //$NON-NLS-1$
            "useInOverallHeader", DataCompositionConditionalAppearanceItem::setUseInOverallHeader); //$NON-NLS-1$

    static void setAppearanceUse(DataCompositionConditionalAppearanceItem item, String member,
        DataCompositionConditionalAppearanceUse value)
    {
        APPEARANCE_USES.getOrDefault(member, DataCompositionConditionalAppearanceItem::setUseInOverallResourceFieldsHeader)
            .accept(item, value);
    }
}
