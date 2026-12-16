/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.metadata.common.AccountType;
import com._1c.g5.v8.dt.metadata.mdclass.AccountingFlag;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ExtDimensionAccountingFlag;
import com._1c.g5.v8.dt.metadata.mdclass.ExtDimensionType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ExtDimensionTypeSpec;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;

/** Updates chart properties and resolves references against live chart objects. */
final class PredefinedChartChanges
{
    private static final String THAT_DOES_NOT_EXIST_ON = "' that does not exist on "; //$NON-NLS-1$

    private PredefinedChartChanges()
    {
    }

    static String applyChartOfAccountsProps(ChartOfAccounts chart, ChartOfAccountsPredefinedItem item,
        ItemProps props)
    {
        if (props.accountTypeSet)
        {
            AccountType type = PredefinedAccountTypes.resolveAccountType(props.accountType);
            if (type == null)
            {
                return "'accountType' '" + props.accountType + "' is not recognized. Use one of: ACTIVE, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "PASSIVE, ACTIVE_PASSIVE (or their Russian equivalents)."; //$NON-NLS-1$
            }
            item.setAccountType(type);
        }
        if (props.offBalanceSet && props.offBalance != null)
        {
            item.setOffBalance(props.offBalance);
        }
        if (props.orderSet)
        {
            String orderErr = PredefinedCodes.applyOrder(chart, item, props.order);
            if (orderErr != null)
            {
                return orderErr;
            }
        }
        return applyAccountDimensions(chart, item, props);
    }

    private static String applyAccountDimensions(ChartOfAccounts chart, ChartOfAccountsPredefinedItem item,
        ItemProps props)
    {
        if (props.accountingFlagsSet)
        {
            String flagsErr = replaceAccountingFlags(chart, item, props.accountingFlags);
            if (flagsErr != null)
            {
                return flagsErr;
            }
        }
        return props.extDimensionTypesSet ? replaceExtDimensionTypes(chart, item, props.extDimensionTypes) : null;
    }

    static String applyChartOfCalculationTypesProps(ChartOfCalculationTypes chart,
        ChartOfCalculationTypesPredefinedItem item, ItemProps props)
    {
        if (props.actionPeriodIsBaseSet && props.actionPeriodIsBase != null)
        {
            item.setActionPeriodIsBase(props.actionPeriodIsBase);
        }
        if (props.baseSet)
        {
            String err = replaceCalcTypeRefs(chart, item.getBase(), props.base, "base"); //$NON-NLS-1$
            if (err != null)
            {
                return err;
            }
        }
        if (props.displacedSet)
        {
            String err = replaceCalcTypeRefs(chart, item.getDisplaced(), props.displaced, "displaced"); //$NON-NLS-1$
            if (err != null)
            {
                return err;
            }
        }
        if (props.leadingSet)
        {
            String err = replaceCalcTypeRefs(chart, item.getLeading(), props.leading, "leading"); //$NON-NLS-1$
            if (err != null)
            {
                return err;
            }
        }
        return null;
    }

    /**
     * FULL-REPLACE the {@code base}/{@code displaced}/{@code leading} reference list on a calc-type item:
     * every supplied name is resolved to a SIBLING predefined calc type in the SAME chart (a live
     * in-resource {@link EObject}) via the shared {@link PredefinedLookup#findByName} primitive; a name that resolves to
     * nothing (or to a non-calc-type item) is a hard error and NOTHING is left half-written for the
     * caller to roll back. The list is CLEARED first, so an empty input clears it.
     */
    private static String replaceCalcTypeRefs(ChartOfCalculationTypes chart,
        EList<ChartOfCalculationTypesPredefinedItem> target, List<String> names, String propName)
    {
        List<ChartOfCalculationTypesPredefinedItem> resolved = new ArrayList<>();
        if (names != null)
        {
            for (String name : names)
            {
                PredefinedItem sibling = PredefinedLookup.findByName(chart, name);
                if (!(sibling instanceof ChartOfCalculationTypesPredefinedItem calcSibling))
                {
                    return "'" + propName + "' references a predefined calculation type '" + name //$NON-NLS-1$ //$NON-NLS-2$
                        + THAT_DOES_NOT_EXIST_ON + PredefinedOwnerRules.ownerLabel(chart)
                        + ". Create it first, or fix the name."; //$NON-NLS-1$
                }
                resolved.add(calcSibling);
            }
        }
        target.clear();
        target.addAll(resolved);
        return null;
    }

    /**
     * FULL-REPLACE the {@code accountingFlags} reference list: every supplied name is resolved to one of
     * the chart's OWN {@link AccountingFlag} objects by Name (a live in-resource {@link EObject}); a name
     * that matches no accounting flag is a hard error (never create a flag). Cleared first.
     */
    private static String replaceAccountingFlags(ChartOfAccounts chart, ChartOfAccountsPredefinedItem item,
        List<String> names)
    {
        List<AccountingFlag> resolved = new ArrayList<>();
        if (names != null)
        {
            for (String name : names)
            {
                AccountingFlag flag = PredefinedLookup.findByName(chart.getAccountingFlags(), name);
                if (flag == null)
                {
                    return "'accountingFlags' references an accounting flag '" + name //$NON-NLS-1$
                        + THAT_DOES_NOT_EXIST_ON + PredefinedOwnerRules.ownerLabel(chart)
                        + ". Add it to the chart's AccountingFlags first, or fix the name."; //$NON-NLS-1$
                }
                resolved.add(flag);
            }
        }
        item.getAccountingFlags().clear();
        item.getAccountingFlags().addAll(resolved);
        return null;
    }

    /**
     * FULL-REPLACE the CONTAINED {@code extDimensionTypes} rows: each row is a fresh {@link ExtDimensionType}
     * whose {@code characteristicType} resolves to a predefined item of the chart's LINKED
     * {@link ChartOfCharacteristicTypes} ({@link ChartOfAccounts#getExtDimensionTypes()} on the CHART
     * returns that single linked CCT - a name collision with the item-level list this method fills) and
     * whose {@code extDimensionAccountingFlags} resolve to the chart's own
     * {@link ExtDimensionAccountingFlag}s. A missing target is a hard error. Cleared first.
     */
    private static String replaceExtDimensionTypes(ChartOfAccounts chart, ChartOfAccountsPredefinedItem item,
        List<ExtDimensionTypeSpec> specs)
    {
        List<ExtDimensionType> resolved = new ArrayList<>();
        if (specs != null)
        {
            ChartOfCharacteristicTypes linkedCct = chart.getExtDimensionTypes();
            for (ExtDimensionTypeSpec spec : specs)
            {
                String err = buildExtDimensionType(chart, linkedCct, spec, resolved);
                if (err != null)
                {
                    return err;
                }
            }
        }
        item.getExtDimensionTypes().clear();
        item.getExtDimensionTypes().addAll(resolved);
        return null;
    }

    /** Builds one {@link ExtDimensionType} from {@code spec} into {@code out}, or returns a ready error. */
    private static String buildExtDimensionType(ChartOfAccounts chart, ChartOfCharacteristicTypes linkedCct,
        ExtDimensionTypeSpec spec, List<ExtDimensionType> out)
    {
        if (linkedCct == null)
        {
            return "Cannot resolve 'characteristicType' '" + spec.characteristicType + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PredefinedOwnerRules.ownerLabel(chart) + " has no linked ChartOfCharacteristicTypes (set the chart's " //$NON-NLS-1$
                + "ExtDimensionType property first)."; //$NON-NLS-1$
        }
        PredefinedItem ct = PredefinedLookup.findByName(linkedCct, spec.characteristicType);
        if (!(ct instanceof ChartOfCharacteristicTypesPredefinedItem characteristic))
        {
            return "'extDimensionTypes' references a characteristicType '" + spec.characteristicType //$NON-NLS-1$
                + "' that is not a predefined item of the linked " + PredefinedOwnerRules.ownerLabel(linkedCct) //$NON-NLS-1$
                + ". Create it first, or fix the name."; //$NON-NLS-1$
        }
        // A FOLDER shares the predefined-item class but is a grouping node, not a characteristic: an
        // account whose ext dimension points at one is rejected by the platform, so refuse it here
        // with an actionable message instead of persisting an invalid subkonto.
        if (PredefinedContainers.isFolder(characteristic))
        {
            return "'extDimensionTypes' references a characteristicType '" + spec.characteristicType //$NON-NLS-1$
                + "' that is a FOLDER in " + PredefinedOwnerRules.ownerLabel(linkedCct) //$NON-NLS-1$
                + ". An ext dimension type must be a real predefined characteristic, not a group - " //$NON-NLS-1$
                + "name one of the folder's items instead."; //$NON-NLS-1$
        }
        ExtDimensionType ext = MdClassFactory.eINSTANCE.createExtDimensionType();
        ext.setCharacteristicType(characteristic);
        ext.setTurnover(spec.turnover);
        for (String flagName : spec.extDimensionAccountingFlags)
        {
            ExtDimensionAccountingFlag flag = PredefinedLookup.findByName(chart.getExtDimensionAccountingFlags(), flagName);
            if (flag == null)
            {
                return "'extDimensionAccountingFlags' references '" + flagName //$NON-NLS-1$
                    + THAT_DOES_NOT_EXIST_ON + PredefinedOwnerRules.ownerLabel(chart)
                    + ". Add it to the chart's ExtDimensionAccountingFlags first, or fix the name."; //$NON-NLS-1$
            }
            ext.getExtDimensionAccountingFlags().add(flag);
        }
        out.add(ext);
        return null;
    }
}
