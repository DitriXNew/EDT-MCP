/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.escapeOutline;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.indent;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineText.settingsEnumLiteral;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineValues.describeValue;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineValues.joinValues;
import static com.ditrix.edt.mcp.server.utils.DcsOutlineValues.presentationText;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAutoOrderItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAutoSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrderItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFieldGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.FilterItem;
import com._1c.g5.v8.dt.dcs.model.settings.OrderItem;
import com._1c.g5.v8.dt.dcs.model.settings.SelectedItem;

/** Renders default selection, filter and order trees. */
final class DcsDefaultOutline
{
    private DcsDefaultOutline() { }

    /** Suffix appended to a disabled ({@code use == false}) selection/filter/order item. */
    private static final String SUFFIX_NOT_USED = " [not used]"; //$NON-NLS-1$

    // ==================== Default settings variant (typed settings API) ====================

    static void renderDefaultSettings(StringBuilder sb, DataCompositionSchema schema, String language)
    {
        DataCompositionSettings settings = schema.getDefaultSettings();
        if (settings == null)
        {
            return;
        }
        String selection = renderSelection(settings.getSelection(), language);
        String filter = renderFilter(settings.getFilter());
        String order = renderOrder(settings.getOrder());
        if (selection.isEmpty() && filter.isEmpty() && order.isEmpty())
        {
            return;
        }
        sb.append("## Default settings\n\n"); //$NON-NLS-1$
        sb.append(selection).append(filter).append(order);
    }

    /** Package-visible (not private) so the typed settings projection is directly unit-testable. */
    static String renderSelection(DataCompositionSelectedFields selection, String language)
    {
        if (selection == null || selection.getItems().isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder("### Selection\n\n"); //$NON-NLS-1$
        for (SelectedItem item : selection.getItems())
        {
            appendSelectedItem(sb, item, 0, language);
        }
        sb.append('\n');
        return sb.toString();
    }

    private static void appendSelectedItem(StringBuilder sb, SelectedItem item, int depth, String language)
    {
        indent(sb, depth);
        if (item instanceof DataCompositionSelectedField)
        {
            DataCompositionSelectedField field = (DataCompositionSelectedField)item;
            sb.append("- ").append(escapeOutline(describeValue(field.getField()))); //$NON-NLS-1$
            String title = presentationText(field.getTitle(), language);
            if (!title.isEmpty())
            {
                sb.append(" (title: ").append(escapeOutline(title)).append(')'); //$NON-NLS-1$
            }
            if (!field.isUse())
            {
                sb.append(SUFFIX_NOT_USED);
            }
            sb.append('\n');
        }
        else if (item instanceof DataCompositionSelectedFieldGroup)
        {
            DataCompositionSelectedFieldGroup group = (DataCompositionSelectedFieldGroup)item;
            sb.append("- ").append(escapeOutline(describeValue(group.getField()))).append(" (group)"); //$NON-NLS-1$ //$NON-NLS-2$
            if (!group.isUse())
            {
                sb.append(SUFFIX_NOT_USED);
            }
            sb.append('\n');
            for (SelectedItem child : group.getItems())
            {
                appendSelectedItem(sb, child, depth + 1, language);
            }
        }
        else if (item instanceof DataCompositionAutoSelectedField)
        {
            sb.append("- _(auto fields)_\n"); //$NON-NLS-1$
        }
        else
        {
            sb.append("- ").append(item.eClass().getName()).append('\n'); //$NON-NLS-1$
        }
    }

    /** Package-visible (not private) so the typed settings projection is directly unit-testable. */
    static String renderFilter(DataCompositionFilter filter)
    {
        if (filter == null || filter.getItems().isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder("### Filter\n\n"); //$NON-NLS-1$
        for (FilterItem item : filter.getItems())
        {
            appendFilterItem(sb, item, 0);
        }
        sb.append('\n');
        return sb.toString();
    }

    private static void appendFilterItem(StringBuilder sb, FilterItem item, int depth)
    {
        indent(sb, depth);
        if (item instanceof DataCompositionFilterItem)
        {
            appendCondition(sb, (DataCompositionFilterItem)item);
        }
        else if (item instanceof DataCompositionFilterItemGroup)
        {
            DataCompositionFilterItemGroup group = (DataCompositionFilterItemGroup)item;
            String groupType = settingsEnumLiteral(group.getGroupType());
            sb.append("- ").append(groupType.isEmpty() ? "group" : groupType + " group"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (!group.isUse())
            {
                sb.append(SUFFIX_NOT_USED);
            }
            sb.append('\n');
            for (FilterItem child : group.getItems())
            {
                appendFilterItem(sb, child, depth + 1);
            }
        }
        else
        {
            sb.append("- ").append(item.eClass().getName()).append('\n'); //$NON-NLS-1$
        }
    }

    private static void appendCondition(StringBuilder sb, DataCompositionFilterItem condition)
    {
        sb.append("- ").append(escapeOutline(describeValue(condition.getLeft()))); //$NON-NLS-1$
        String comparison = settingsEnumLiteral(condition.getComparisonType());
        if (!comparison.isEmpty())
        {
            sb.append(' ').append(comparison);
        }
        String right = joinValues(condition.getRight());
        if (!right.isEmpty())
        {
            sb.append(' ').append(escapeOutline(right));
        }
        if (!condition.isUse())
        {
            sb.append(SUFFIX_NOT_USED);
        }
        sb.append('\n');
    }

    /** Package-visible (not private) so the typed settings projection is directly unit-testable. */
    static String renderOrder(DataCompositionOrder order)
    {
        if (order == null || order.getItems().isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder("### Order\n\n"); //$NON-NLS-1$
        for (OrderItem item : order.getItems())
        {
            appendOrderItem(sb, item);
        }
        sb.append('\n');
        return sb.toString();
    }

    private static void appendOrderItem(StringBuilder sb, OrderItem item)
    {
        if (item instanceof DataCompositionOrderItem)
        {
            DataCompositionOrderItem orderItem = (DataCompositionOrderItem)item;
            sb.append("- ").append(escapeOutline(describeValue(orderItem.getField()))); //$NON-NLS-1$
            String direction = settingsEnumLiteral(orderItem.getOrderType());
            if (!direction.isEmpty())
            {
                sb.append(' ').append(direction);
            }
            if (!orderItem.isUse())
            {
                sb.append(SUFFIX_NOT_USED);
            }
            sb.append('\n');
        }
        else if (item instanceof DataCompositionAutoOrderItem)
        {
            sb.append("- _(auto order)_\n"); //$NON-NLS-1$
        }
        else
        {
            sb.append("- ").append(item.eClass().getName()).append('\n'); //$NON-NLS-1$
        }
    }
}
