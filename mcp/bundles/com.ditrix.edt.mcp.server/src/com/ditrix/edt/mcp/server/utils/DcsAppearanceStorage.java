/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsAppearanceWriter.findAppearanceParameter;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;

/** Places appearance parameters in the proper parent collection. */
final class DcsAppearanceStorage
{
    private DcsAppearanceStorage() {}

    /** Replaces one named appearance parameter in place, or appends it when the patch adds a new key. */
    static void putAppearanceParameter(DataCompositionAppearance appearance,
        DataCompositionParameterValue replacement, DcsAvailableParameter declared,
        DcsAvailableParameterCollection available)
    {
        putAppearanceParameter(appearance.getItems(), replacement, declared, available);
    }

    static void putAppearanceParameter(List<DataCompositionParameterValue> items,
        DataCompositionParameterValue replacement, DcsAvailableParameter declared,
        DcsAvailableParameterCollection available)
    {
        for (int i = 0; i < available.itemsCount(); i++)
        {
            DcsAvailableParameter parent = available.getItemAt(i);
            if (parent == declared || findAppearanceParameter(parent.getSubParameters(), declared.key(0)) == null)
                continue;
            DataCompositionParameterValue holder = appearanceHolder(items, replacement, parent, available);
            putAppearanceParameter(holder.getNestedParameterValues(), replacement, declared, parent.getSubParameters());
            return;
        }
        putAppearanceItem(items, replacement, declared, available);
    }

    private static DataCompositionParameterValue appearanceHolder(
        List<DataCompositionParameterValue> items, DataCompositionParameterValue replacement,
        DcsAvailableParameter parent, DcsAvailableParameterCollection available)
    {
        DataCompositionParameterValue holder = null;
        for (DataCompositionParameterValue candidate : items)
            if (candidate.getParameter() != null
                && available.findItem(candidate.getParameter().getValue()) == parent) holder = candidate;
        if (holder == null)
        {
            holder = DcsFactory.eINSTANCE.createSettingsParameterValue();
            DataCompositionParameter name = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createDataCompositionParameter();
            String replacementName = replacement.getParameter().getValue();
            int dot = replacementName.lastIndexOf('.');
            name.setValue(dot > 0 ? replacementName.substring(0, dot) : parent.key(0));
            holder.setParameter(name);
            holder.setUse(false);
            items.add(holder);
        }
        return holder;
    }

    static void putAppearanceItem(List<DataCompositionParameterValue> items,
        DataCompositionParameterValue replacement, DcsAvailableParameter declared,
        DcsAvailableParameterCollection available)
    {
        for (int i = 0; i < items.size(); i++)
        {
            DataCompositionParameterValue existing = items.get(i);
            String existingName = existing.getParameter() == null
                ? null : existing.getParameter().getValue();
            if (existingName != null && findAppearanceParameter(available, existingName) == declared)
            {
                items.set(i, replacement);
                return;
            }
        }
        items.add(replacement);
    }
}
