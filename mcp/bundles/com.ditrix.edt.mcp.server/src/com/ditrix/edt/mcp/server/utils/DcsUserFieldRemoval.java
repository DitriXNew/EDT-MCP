/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldCase;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldsCaseVariants;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldsVariant;
import com._1c.g5.v8.dt.dcs.model.settings.UserField;

/** Removes a variant holder, a single variant or a nested filter node from a case field. */
final class DcsUserFieldRemoval
{
    private DcsUserFieldRemoval() {}

    static String removeChild(DataCompositionUserFields holder, List<String> path,
        String where, int selected)
    {
        UserField field = holder.getItems().get(selected);
        String at = where + "/items/" + path.get(1); //$NON-NLS-1$
        if (!(field instanceof DataCompositionUserFieldCase)
            || !"variants".equals(path.get(2))) //$NON-NLS-1$
        {
            return "User-field child address at '" + at //$NON-NLS-1$
                + "' does not select an exact removable case variant."; //$NON-NLS-1$
        }
        DataCompositionUserFieldCase caseField = (DataCompositionUserFieldCase)field;
        if (path.size() == 3)
        {
            caseField.setVariants(null);
            return null;
        }
        DataCompositionUserFieldsCaseVariants variants = caseField.getVariants();
        String variantsWhere = at + "/variants"; //$NON-NLS-1$
        if (variants == null)
        {
            return "No case variants exist at '" + variantsWhere + "'. Re-run get."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return removeCaseVariant(path, variantsWhere, variants);
    }

    private static String removeCaseVariant(List<String> path, String variantsWhere,
        DataCompositionUserFieldsCaseVariants variants)
    {
        List<String> tail = path.subList(3, path.size());
        if (tail.size() < 2 || !KEY_ITEMS.equals(tail.get(0)))
        {
            return "Case-variant removal at '" + variantsWhere //$NON-NLS-1$
                + "' needs items/<index>. Copy the exact address from get."; //$NON-NLS-1$
        }
        int variantIndex = index(tail.get(1), variants.getItems().size(), variantsWhere + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (tail.size() == 2)
        {
            variants.getItems().remove(variantIndex);
            return null;
        }
        return removeCaseFilter(tail, variantsWhere, variantIndex, variants);
    }

    private static String removeCaseFilter(List<String> tail, String variantsWhere, int variantIndex,
        DataCompositionUserFieldsCaseVariants variants)
    {
        DataCompositionUserFieldsVariant variant = variants.getItems().get(variantIndex);
        String variantWhere = variantsWhere + "/items/" + tail.get(1); //$NON-NLS-1$
        if (!"filter".equals(tail.get(2))) //$NON-NLS-1$
        {
            return "Case-variant child address at '" + variantWhere //$NON-NLS-1$
                + "' does not select an exact removable filter node."; //$NON-NLS-1$
        }
        if (tail.size() == 3)
        {
            variant.setFilter(null);
            return null;
        }
        return DcsFilterWriter.removeFilterPath(variant.getFilter(), tail.subList(3, tail.size()),
            variantWhere + "/filter"); //$NON-NLS-1$
    }
}
