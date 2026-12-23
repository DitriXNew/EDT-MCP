/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.currentCatalogue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.withAppearanceCatalogue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.withNamedColors;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Plans form appearance and dynamic list settings changes. */
final class DcsListSettings
{

    private DcsListSettings() {}

    /** The requested action and type, the addressed node and the body of one form appearance write. */
    record AppearanceEdit(String action, String type, DcsAddress address, JsonObject body)
    {
    }

    static SettingsResult planFormConditionalAppearanceScoped(
        DataCompositionConditionalAppearance current, AppearanceEdit edit,
        DcsPresentationParser.LanguageContext languages, Version version,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        String action = edit.action();
        String type = edit.type();
        DcsAddress address = edit.address();
        JsonObject body = edit.body();
        if (!TYPE_CONDITIONAL_APPEARANCE.equals(type))
        {
            return SettingsResult.failure("A form DCS root supports only " //$NON-NLS-1$
                + "type='conditionalAppearance'; got type='" + type + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String common = DcsSettingsPath.validateCommon(action, type, address, body, languages);
        if (common != null) return SettingsResult.failure(common);

        DataCompositionSettings wrapper = DcsFactory.eINSTANCE.createDataCompositionSettings();
        wrapper.setConditionalAppearance(copy(current));
        List<String> relative = new ArrayList<>();
        relative.add("conditionalAppearance"); //$NON-NLS-1$
        relative.addAll(address.segments());
        return withNamedColors(namedColors, () -> withAppearanceCatalogue(AppearanceCatalogue.FORM, () ->
            DcsSettingsChanges.planAddressedSettings(wrapper, relative, new DcsAuthoring(action, languages, version),
                type, body, address, address.rootFqn())));
    }

    static SettingsResult planDynamicListScoped(DataCompositionSettings current, String action,
        String type, DcsAddress address, JsonObject body,
        DcsPresentationParser.LanguageContext languages, Version version)
    {
        if (currentCatalogue() != AppearanceCatalogue.DYNAMIC_LIST)
        {
            return withAppearanceCatalogue(AppearanceCatalogue.DYNAMIC_LIST,
                () -> planDynamicList(current, action, type, address, body, languages, version));
        }
        String common = DcsSettingsPath.validateCommon(action, type, address, body, languages);
        if (common != null)
        {
            return SettingsResult.failure(common);
        }
        if (TYPE_VARIANT.equals(type))
        {
            return SettingsResult.failure("type='variant' is available only on schema roots. " //$NON-NLS-1$
                + "Use userSettings or a concrete settings type below '#/listSettings'."); //$NON-NLS-1$
        }
        if (TYPE_DYNAMIC_LIST.equals(type))
        {
            return planDynamicListRoot(current, action, address, body, languages, version);
        }

        List<String> segments = new ArrayList<>(address.segments());
        if (!segments.isEmpty() && DcsFormTargetsResolver.FEATURE_LIST_SETTINGS.equals(segments.get(0)))
        {
            segments.remove(0);
        }
        else if (!segments.isEmpty())
        {
            return SettingsResult.failure("Dynamic-list settings address '" + address //$NON-NLS-1$
                + "' must start with '#/listSettings'. Copy the settings address from dcs action='get'."); //$NON-NLS-1$
        }
        return dynamicListResult(current, DcsSettingsChanges.planAddressedSettings(current, segments,
            new DcsAuthoring(action, languages, version), type, body, address,
            DcsSettingsReferences.dynamicListSettingsRootAddress(address)), address);
    }

    private static SettingsResult planDynamicListRoot(DataCompositionSettings current, String action,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages, Version version)
    {
        if (address.hasPointer())
        {
            return SettingsResult.failure("type='dynamicList' targets the bare form-attribute " //$NON-NLS-1$
                + "root; got '" + address + "'. Remove the '#/...' fragment."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String members = JsonUtils.unknownMemberError(body, "dynamic-list settings body", //$NON-NLS-1$
            DcsFormTargetsResolver.FEATURE_LIST_SETTINGS);
        if (members != null)
        {
            return SettingsResult.failure(members);
        }
        if (!body.has(DcsFormTargetsResolver.FEATURE_LIST_SETTINGS))
        {
            return SettingsResult.success(copy(current), false);
        }
        JsonObject settingsBody = object(body, DcsFormTargetsResolver.FEATURE_LIST_SETTINGS, "dynamic-list settings body"); //$NON-NLS-1$
        return settingsBody == null ? SettingsResult.failure(parseScratch().objectError)
            : dynamicListResult(current, DcsSettingsChanges.planAddressedSettings(current, Collections.emptyList(),
                new DcsAuthoring(action, languages, version), TYPE_USER_SETTINGS, settingsBody, address,
                DcsSettingsReferences.dynamicListSettingsRootAddress(address)), address);
    }

    /** A dynamic list draws no charts, and it has no schema to check chart references against. */
    private static SettingsResult dynamicListResult(DataCompositionSettings current,
        SettingsResult planned, DcsAddress address)
    {
        if (planned.isSuccess() && DcsChartReferences.changesCharts(current, planned.settings()))
        {
            return SettingsResult.failure("Dynamic-list settings at '" //$NON-NLS-1$
                + DcsSettingsReferences.dynamicListSettingsRootAddress(address) + "' cannot gain or change a chart. " //$NON-NLS-1$
                + "Charts are authored in a report or template schema's defaultSettings or " //$NON-NLS-1$
                + "variants, where their references are checked against the schema; remove the " //$NON-NLS-1$
                + "chart from this body."); //$NON-NLS-1$
        }
        return DcsSettingsChanges.withTouched(planned);
    }
}
