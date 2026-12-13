/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsChartReferences.ROLE_MEASURE;
import static com.ditrix.edt.mcp.server.utils.DcsChartReferences.ROLE_POINTS;
import static com.ditrix.edt.mcp.server.utils.DcsChartReferences.ROLE_SERIES;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAutoSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFieldGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemState;
import com._1c.g5.v8.dt.dcs.model.settings.GroupItem;
import com._1c.g5.v8.dt.dcs.model.settings.SelectedItem;
import com.ditrix.edt.mcp.server.utils.DcsChartReferences.Reference;

/** Collects field references in chart axes, nested groups and selection folders. */
final class DcsChartSelection
{
    private DcsChartSelection()
    {
        // Utility class
    }

    /** Every point and series group field and every measure of a chart, with its address. */
    static List<Reference> references(DataCompositionChart chart, String chartAddress)
    {
        List<Reference> result = new ArrayList<>();
        collectGroups(chart.getPoints(), ROLE_POINTS, chartAddress + "/" + ROLE_POINTS, true, result); //$NON-NLS-1$
        collectGroups(chart.getSeries(), ROLE_SERIES, chartAddress + "/" + ROLE_SERIES, true, result); //$NON-NLS-1$
        DataCompositionSelectedFields selection = chart.getSelection();
        if (selection != null)
        {
            collectMeasures(selection.getItems(), chartAddress + "/selection/items", true, result); //$NON-NLS-1$
        }
        return result;
    }

    private static void collectGroups(List<DataCompositionChartGroup> groups, String role,
        String where, boolean used, List<Reference> result)
    {
        for (int i = 0; i < groups.size(); i++)
        {
            DataCompositionChartGroup group = groups.get(i);
            String address = where + "/" + i; //$NON-NLS-1$
            boolean groupUsed = used && group.isUse()
                && group.getGroupState() == DataCompositionSettingsItemState.ENABLED;
            if (group.getGroupFields() != null)
            {
                List<GroupItem> fields = group.getGroupFields().getItems();
                for (int j = 0; j < fields.size(); j++)
                {
                    if (fields.get(j) instanceof DataCompositionGroupField)
                    {
                        DataCompositionGroupField field = (DataCompositionGroupField)fields.get(j);
                        result.add(new Reference(role, path(field.getField()),
                            address + "/groupFields/items/" + j, groupUsed && field.isUse())); //$NON-NLS-1$
                    }
                }
            }
            collectGroups(group.getItems(), role, address + "/items", groupUsed, result); //$NON-NLS-1$
        }
    }

    private static void collectMeasures(List<SelectedItem> items, String where, boolean used,
        List<Reference> result)
    {
        for (int i = 0; i < items.size(); i++)
        {
            SelectedItem item = items.get(i);
            String address = where + "/" + i; //$NON-NLS-1$
            if (item instanceof DataCompositionAutoSelectedField)
            {
                result.add(new Reference(ROLE_MEASURE, null, address,
                    used && ((DataCompositionAutoSelectedField)item).isUse()));
            }
            else if (item instanceof DataCompositionSelectedField)
            {
                DataCompositionSelectedField field = (DataCompositionSelectedField)item;
                result.add(new Reference(ROLE_MEASURE, path(field.getField()), address,
                    used && field.isUse()));
            }
            else if (item instanceof DataCompositionSelectedFieldGroup)
            {
                DataCompositionSelectedFieldGroup folder = (DataCompositionSelectedFieldGroup)item;
                collectMeasures(folder.getItems(), address + "/items", used && folder.isUse(), result); //$NON-NLS-1$
            }
        }
    }

    private static String path(DataCompositionField field)
    {
        return field == null || field.getValue() == null ? "" : field.getValue(); //$NON-NLS-1$
    }
}
