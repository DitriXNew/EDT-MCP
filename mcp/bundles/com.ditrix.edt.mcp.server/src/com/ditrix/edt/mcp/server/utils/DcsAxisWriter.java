/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTable;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Writes the shared table and chart structure and validates axis names. */
final class DcsAxisWriter
{
    private DcsAxisWriter() {}

    /**
     * The two structure items built from two axes of groups. A table and a chart, and their axis
     * groups, share every authorable feature name apart from the axis names, so one
     * implementation authors both through those shared names.
     */
    enum AxisItemKind
    {
        TABLE("table", "Table", "rows", "columns", OutputParameterCatalogue.TABLE, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            OutputParameterCatalogue.TABLE_GROUP),
        CHART("chart", "Chart", "points", "series", OutputParameterCatalogue.CHART, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            OutputParameterCatalogue.CHART_GROUP);

        final String token;
        final String label;
        final String firstAxis;
        final String secondAxis;
        final OutputParameterCatalogue catalogue;
        final OutputParameterCatalogue groupCatalogue;

        AxisItemKind(String token, String label, String firstAxis, String secondAxis,
            OutputParameterCatalogue catalogue, OutputParameterCatalogue groupCatalogue)
        {
            this.token = token;
            this.label = label;
            this.firstAxis = firstAxis;
            this.secondAxis = secondAxis;
            this.catalogue = catalogue;
            this.groupCatalogue = groupCatalogue;
        }

        static AxisItemKind ofToken(String kind)
        {
            for (AxisItemKind value : values())
            {
                if (value.token.equalsIgnoreCase(kind)) return value;
            }
            return null;
        }

        static AxisItemKind of(Object item)
        {
            if (item instanceof DataCompositionTable)
            {
                return TABLE;
            }
            return item instanceof DataCompositionChart ? CHART : null;
        }

        StructureItem create()
        {
            return this == TABLE ? DcsFactory.eINSTANCE.createDataCompositionTable()
                : DcsFactory.eINSTANCE.createDataCompositionChart();
        }

        EObject createGroup()
        {
            return this == TABLE ? DcsFactory.eINSTANCE.createDataCompositionTableGroup()
                : DcsFactory.eINSTANCE.createDataCompositionChartGroup();
        }

        boolean isAxis(String member)
        {
            return firstAxis.equals(member) || secondAxis.equals(member);
        }
    }

    static String applyAxisItem(AxisItemKind kind, StructureItem item, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path,
        List<StructureItem> siblings)
    {
        String kindError = kindMustBe(body, path, kind.token);
        if (kindError != null)
        {
            return kindError;
        }
        String first = kind.firstAxis;
        String second = kind.secondAxis;
        String members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_NAME, KEY_USE, first, second,
            "selection", "conditionalAppearance", "outputParameters", KEY_VIEW_MODE, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            KEY_USER_SETTING_ID, KEY_USER_SETTING_PRESENTATION, first + "ViewMode", //$NON-NLS-1$
            first + "UserSettingID", first + "UserSettingPresentation", second + "ViewMode", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            second + "UserSettingID", second + "UserSettingPresentation", KEY_ID); //$NON-NLS-1$ //$NON-NLS-2$
        if (members != null)
        {
            return members;
        }
        String nameError = applyAxisName(kind, item, body, path, siblings);
        if (nameError != null) return nameError;
        String stateError = applyAxisState(item, body, path);
        if (stateError != null) return stateError;
        String scaffold = DcsSettingsScaffold.applyAxisScaffold(item, body, languages, path, first, second);
        if (scaffold != null)
        {
            return scaffold;
        }
        String error = DcsAxisGroups.applyAxisGroupsMember(kind, DcsStructureWriter.axisGroups(item, first), body, first, action,
            languages, version, path);
        if (error == null)
        {
            error = DcsAxisGroups.applyAxisGroupsMember(kind, DcsStructureWriter.axisGroups(item, second), body, second, action,
                languages, version, path);
        }
        return error != null ? error
            : DcsAxisHolders.applyAxisHolders(item, body, action, languages, version, path, kind.catalogue);
    }

    private static String applyAxisName(AxisItemKind kind, StructureItem item, JsonObject body,
        String path, List<StructureItem> siblings)
    {
        if (body.has(KEY_NAME))
        {
            String name = requiredString(body, KEY_NAME, path);
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
            for (StructureItem sibling : siblings)
            {
                if (sibling != item && AxisItemKind.of(sibling) == kind
                    && name.equals(DcsStructureWriter.feature(sibling, KEY_NAME)))
                {
                    return kind.label + " name '" + name + "' collides with a sibling at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                        + "'. Choose a unique name or update the existing " + kind.token //$NON-NLS-1$
                        + " address."; //$NON-NLS-1$
                }
            }
            DcsStructureWriter.setFeature(item, KEY_NAME, name);
        }
        return null;
    }

    static String applyAxisPath(AxisItemKind kind, StructureItem item, List<String> tail,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version,
        String where, List<StructureItem> siblings)
    {
        return tail.isEmpty() ? applyAxisItem(kind, item, body, action, languages, version, where, siblings)
            : applyAxisItemChildPath(kind, item, tail, body, action, languages, version, where);
    }

    private static String applyAxisState(StructureItem item, JsonObject body, String path)
    {
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null)
            {
                return parseScratch().booleanError;
            }
            DcsStructureWriter.setFeature(item, KEY_USE, use);
        }
        if (body.has(KEY_ID))
        {
            String id = optionalString(body, KEY_ID, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            if (item instanceof DataCompositionTable) ((DataCompositionTable)item).setId(id);
            else ((DataCompositionChart)item).setId(id);
        }
        return null;
    }

    private static String applyAxisItemChildPath(AxisItemKind kind, StructureItem item,
        List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (kind.isAxis(head))
        {
            return DcsAxisGroups.applyAxisGroupsPath(kind, DcsStructureWriter.axisGroups(item, head), tail, body, action, languages,
                version, where + "/" + head); //$NON-NLS-1$
        }
        if (DcsAxisHolders.isAxisHolder(head))
        {
            return DcsAxisHolders.applyAxisHolderPath(item, head, tail, body, action, languages, version, where,
                kind.catalogue);
        }
        return kind.label + " path segment '" + head + "' at '" + where //$NON-NLS-1$ //$NON-NLS-2$
            + "' is not authorable. Use " + kind.firstAxis + ", " + kind.secondAxis //$NON-NLS-1$ //$NON-NLS-2$
            + ", selection, conditionalAppearance, or outputParameters."; //$NON-NLS-1$
    }

    static String removeAxisItemChild(AxisItemKind kind, EObject item, List<String> path,
        String where)
    {
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (kind.isAxis(head))
        {
            return DcsAxisGroups.removeAxisGroupPath(kind, DcsStructureWriter.axisGroups(item, head), tail, where + "/" + head); //$NON-NLS-1$
        }
        if (DcsAxisHolders.isAxisHolder(head))
        {
            return DcsAxisHolders.removeAxisHolder(item, head, tail, where);
        }
        return kind.label + " child address '" + where + "/" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' does not select exactly one authorable node."; //$NON-NLS-1$
    }
}
