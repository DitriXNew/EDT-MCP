/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EcorePackage;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionGroupType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionPeriodAdditionType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionSortDirection;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionComparisonType;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceUse;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFieldPlacement;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterApplicationType;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemsGroupType;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemState;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemViewMode;
import com.ditrix.edt.mcp.server.utils.DcsOptions.Option;

/** Enumerates model literals and flags accepted in DCS write bodies. */
final class DcsBodyOptions
{
    private DcsBodyOptions()
    {
        // Utility class
    }

    static void addBodyEnums(List<Option> result, String type)
    {
        switch (type)
        {
            case "field": //$NON-NLS-1$
                addFieldChoices(result);
                break;
            case "userSettings": //$NON-NLS-1$
                addEnum(result, "itemsViewMode", DataCompositionSettingsItemViewMode.values()); //$NON-NLS-1$
                break;
            case "grouping": //$NON-NLS-1$
                addEnum(result, "groupState", DataCompositionSettingsItemState.values()); //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                addEnum(result, "itemsViewMode", DataCompositionSettingsItemViewMode.values()); //$NON-NLS-1$
                addEnum(result, "groupFields.items[].groupType", DataCompositionGroupType.values()); //$NON-NLS-1$
                addEnum(result, "groupFields.items[].periodAdditionType", //$NON-NLS-1$
                    DataCompositionPeriodAdditionType.values());
                break;
            case "selection": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                addEnum(result, "placement", DataCompositionFieldPlacement.values()); //$NON-NLS-1$
                break;
            case "groupField": //$NON-NLS-1$
                addEnum(result, "groupType", DataCompositionGroupType.values()); //$NON-NLS-1$
                addEnum(result, "periodAdditionType", DataCompositionPeriodAdditionType.values()); //$NON-NLS-1$
                break;
            default:
                addItemChoices(result, type);
                break;
        }
    }

    private static void addFieldChoices(List<Option> result)
    {
        EClass field = com._1c.g5.v8.dt.dcs.model.schema.DcsPackage.Literals
            .DATA_COMPOSITION_SCHEMA_DATA_SET_FIELD;
        addModelChoices(result, field, ""); //$NON-NLS-1$
        addModelChoices(result, com._1c.g5.v8.dt.dcs.model.common.DcsPackage.Literals
            .DATA_COMPOSITION_DATA_SET_FIELD_ROLE, "role."); //$NON-NLS-1$
        EClass restriction = com._1c.g5.v8.dt.dcs.model.schema.DcsPackage.Literals
            .DATA_COMPOSITION_SCHEMA_FIELD_USE_RESTRICTION;
        addModelChoices(result, restriction, "useRestriction."); //$NON-NLS-1$
        addModelChoices(result, restriction, "attributeUseRestriction."); //$NON-NLS-1$
    }

    private static void addItemChoices(List<Option> result, String type)
    {
        switch (type)
        {
            case "filter": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                addEnum(result, "application", DataCompositionFilterApplicationType.values()); //$NON-NLS-1$
                addEnum(result, "groupType", DataCompositionFilterItemsGroupType.values()); //$NON-NLS-1$
                addEnum(result, "comparisonType", DataCompositionComparisonType.values()); //$NON-NLS-1$
                break;
            case "order": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                addEnum(result, "orderType", DataCompositionSortDirection.values()); //$NON-NLS-1$
                break;
            case "dataParameter": //$NON-NLS-1$
            case "outputParameter": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                break;
            case "conditionalAppearance": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                for (String member : new String[] {"useInGroup", "useInHierarchicalGroup", //$NON-NLS-1$ //$NON-NLS-2$
                    "useInOverall", "useInFieldsHeader", "useInHeader", "useInParameters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    "useInFilter", "useInResourceFieldsHeader", "useInOverallHeader", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "useInOverallResourceFieldsHeader"}) //$NON-NLS-1$
                {
                    addEnum(result, member, DataCompositionConditionalAppearanceUse.values());
                }
                break;
            case "table": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                addEnum(result, "rowsViewMode", DataCompositionSettingsItemViewMode.values()); //$NON-NLS-1$
                addEnum(result, "columnsViewMode", DataCompositionSettingsItemViewMode.values()); //$NON-NLS-1$
                break;
            case "chart": //$NON-NLS-1$
                addEnum(result, DcsSettingsWriter.KEY_VIEW_MODE, DataCompositionSettingsItemViewMode.values());
                addChartAxes(result);
                break;
            default:
                break;
        }
    }

    private static void addChartAxes(List<Option> result)
    {
        addEnum(result, "pointsViewMode", DataCompositionSettingsItemViewMode.values()); //$NON-NLS-1$
        addEnum(result, "seriesViewMode", DataCompositionSettingsItemViewMode.values()); //$NON-NLS-1$
        for (String axis : new String[] {"points", "series"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            addEnum(result, axis + "[].groupFields.items[].groupType", //$NON-NLS-1$
                DataCompositionGroupType.values());
            addEnum(result, axis + "[].groupFields.items[].periodAdditionType", //$NON-NLS-1$
                DataCompositionPeriodAdditionType.values());
        }
    }

    private static <T extends Enum<T> & Enumerator> void addEnum(List<Option> result, String member,
        T[] values)
    {
        if (values.length == 0) return;
        result.add(new Option("body enum", member, //$NON-NLS-1$
            values[0].getClass().getSimpleName(),
            DcsSettingsEnums.enumeratorLiterals(values[0])));
    }

    private static void addModelChoices(List<Option> result, EClass model, String prefix)
    {
        for (var feature : model.getEAllAttributes())
        {
            if (feature.getEAttributeType() instanceof EEnum)
            {
                EEnum type = (EEnum)feature.getEAttributeType();
                String kind = "role.".equals(prefix) && !"periodType".equals(feature.getName()) //$NON-NLS-1$ //$NON-NLS-2$
                    ? "model enum (XML only)" : "model enum"; //$NON-NLS-1$ //$NON-NLS-2$
                result.add(new Option(kind, prefix + feature.getName(), type.getName(),
                    type.getELiterals().stream().map(literal -> literal.getLiteral()).toList()));
            }
            else if (feature.getEAttributeType() == EcorePackage.Literals.EBOOLEAN)
            {
                result.add(new Option("body flag", prefix + feature.getName(), "Boolean", //$NON-NLS-1$ //$NON-NLS-2$
                    List.of("true", "false"))); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }
}
