/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemState;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;

/** Traverses structure groups and compares planned charts with their originals, including moved charts. */
final class DcsChartTraversal
{
    private DcsChartTraversal()
    {
        // Utility class
    }

    static Map<String, DataCompositionChart> collect(DataCompositionSettings settings, boolean drawnOnly)
    {
        Map<String, DataCompositionChart> result = new LinkedHashMap<>();
        if (settings != null)
        {
            collectCharts(settings.getItems(), "items", drawnOnly, result); //$NON-NLS-1$
        }
        return result;
    }

    static boolean drawn(DataCompositionGroup group)
    {
        return group.isUse() && group.getGroupState() == DataCompositionSettingsItemState.ENABLED;
    }

    private static void collectCharts(List<StructureItem> items, String where, boolean drawnOnly,
        Map<String, DataCompositionChart> result)
    {
        for (int i = 0; i < items.size(); i++)
        {
            StructureItem item = items.get(i);
            String address = where + "/" + i; //$NON-NLS-1$
            if (item instanceof DataCompositionChart)
            {
                if (!drawnOnly || ((DataCompositionChart)item).isUse())
                {
                    result.put(address, (DataCompositionChart)item);
                }
            }
            else if (item instanceof DataCompositionGroup && (!drawnOnly || drawn((DataCompositionGroup)item)))
            {
                collectCharts(((DataCompositionGroup)item).getItems(), address + "/items", drawnOnly, //$NON-NLS-1$
                    result);
            }
        }
    }

    /**
     * The planned charts no unchanged original accounts for. Each original accounts for one equal
     * chart, at its own address first and then anywhere, so a moved chart is not a change and a
     * copy of one is.
     */
    static Map<String, DataCompositionChart> changed(Map<String, DataCompositionChart> before,
        Map<String, DataCompositionChart> planned)
    {
        Map<String, DataCompositionChart> result = new LinkedHashMap<>(planned);
        result.entrySet().removeIf(entry -> EcoreUtil.equals(before.get(entry.getKey()), entry.getValue())
            && before.remove(entry.getKey()) != null);
        result.entrySet().removeIf(entry -> removeEqual(before, entry.getValue()));
        return result;
    }

    private static boolean removeEqual(Map<String, DataCompositionChart> charts, DataCompositionChart chart)
    {
        for (Iterator<DataCompositionChart> it = charts.values().iterator(); it.hasNext();)
        {
            if (EcoreUtil.equals(it.next(), chart))
            {
                it.remove();
                return true;
            }
        }
        return false;
    }
}
