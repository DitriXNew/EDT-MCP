/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.UUID;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Predefined;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.ItemProps;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter.WriteResult;

/** Applies validated properties to a new or existing predefined item. */
final class PredefinedItemChanges
{
    private PredefinedItemChanges()
    {
    }

    static String validateNewItem(EObject owner, String description, ItemProps props)
    {
        String descriptionLengthErr = PredefinedOwnerRules.validateDescriptionLength(owner, description);
        if (descriptionLengthErr != null)
        {
            return descriptionLengthErr;
        }
        if (props.valueTypeSet && (props.valueType == null || props.valueType.isJsonNull()))
        {
            // A JSON-null valueType is a MODIFY concept (clearing an existing value); at create there
            // is nothing to clear - omit the property: a characteristic then takes a copy of its
            // chart's value type, a folder stays untyped (inheritChartValueType). Checked up front
            // (before any mutation, and for every owner), mirroring the code-null-at-create guard below.
            return "'valueType' cannot be JSON null at create - omit the property " //$NON-NLS-1$
                + "instead: on a ChartOfCharacteristicTypes a characteristic then gets a copy of the " //$NON-NLS-1$
                + "chart's own value type, and a folder stays untyped (an explicit null clears an " //$NON-NLS-1$
                + "existing value type via modify_metadata)."; //$NON-NLS-1$
        }
        return null;
    }

    static WriteResult createAndAttach(EObject owner, PredefinedItem parent, String itemName,
        String description, ItemProps props)
    {
        Predefined predefined = PredefinedContainers.getOrCreatePredefined(owner);
        PredefinedItem item = newItem(owner);
        item.setId(UUID.randomUUID());
        item.setName(itemName);
        item.setDescription(description);
        if (props.isFolderSet && props.isFolder != null)
        {
            PredefinedContainers.setFolder(item, props.isFolder);
        }
        String error = applyCodeAndType(owner, item, props, true);
        if (error != null)
        {
            return WriteResult.fail(error);
        }
        PredefinedCharacteristicType.inheritChartValueType(owner, item);
        String ownerPropsErr = applyOwnerSpecificProps(owner, item, props);
        if (ownerPropsErr != null)
        {
            return WriteResult.fail(ownerPropsErr);
        }
        PredefinedContainers.attach(predefined, parent, item);
        return WriteResult.ok(item);
    }

    private static String applyCodeAndType(EObject owner, PredefinedItem item, ItemProps props,
        boolean creating)
    {
        if (props.codeSet)
        {
            // A JSON-null code is a MODIFY concept (clearing an existing value); at create there is
            // nothing to clear - omit the property to leave the code unset.
            if (creating && (props.code == null || props.code.isJsonNull()))
            {
                return "'code' cannot be JSON null at create - omit the property to " //$NON-NLS-1$
                    + "leave the code unset (an explicit null clears an existing code via " //$NON-NLS-1$
                    + "modify_metadata)."; //$NON-NLS-1$
            }
            String codeErr = PredefinedCodes.applyCode(owner, item, props.code);
            if (codeErr != null)
            {
                return codeErr;
            }
        }
        return props.valueTypeSet ? PredefinedCharacteristicType.applyValueType(owner, item, props) : null;
    }

    static String applyItemChanges(EObject owner, PredefinedItem item, String itemName, ItemProps props)
    {
        if (props.descriptionSet)
        {
            String descriptionLengthErr = PredefinedOwnerRules.validateDescriptionLength(owner, props.description);
            if (descriptionLengthErr != null)
            {
                return descriptionLengthErr;
            }
            item.setDescription(props.description);
        }
        String error = applyCodeAndType(owner, item, props, false);
        if (error != null)
        {
            return error;
        }
        if (props.isFolderSet)
        {
            boolean newValue = Boolean.TRUE.equals(props.isFolder);
            if (PredefinedContainers.isFolder(item) && !newValue && !PredefinedContainers.childrenOf(item).isEmpty())
            {
                return "Cannot change '" + itemName + "' from a folder to a plain item: " //$NON-NLS-1$ //$NON-NLS-2$
                    + "it has " + PredefinedContainers.childrenOf(item).size() + " child item(s). Move or delete them first."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            PredefinedContainers.setFolder(item, newValue);
        }
        return applyOwnerSpecificProps(owner, item, props);
    }

    private static PredefinedItem newItem(EObject owner)
    {
        if (owner instanceof Catalog)
        {
            return MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
        }
        if (owner instanceof ChartOfCharacteristicTypes)
        {
            return MdClassFactory.eINSTANCE.createChartOfCharacteristicTypesPredefinedItem();
        }
        if (owner instanceof ChartOfAccounts)
        {
            return MdClassFactory.eINSTANCE.createChartOfAccountsPredefinedItem();
        }
        if (owner instanceof ChartOfCalculationTypes)
        {
            return MdClassFactory.eINSTANCE.createChartOfCalculationTypesPredefinedItem();
        }
        throw new IllegalArgumentException(
            "Owner does not support predefined items: " + owner.eClass().getName()); //$NON-NLS-1$
    }

    /**
     * Applies the owner-specific properties once the owner gate ({@link PredefinedOwnerRules#rejectCrossOwnerProps}) has
     * passed: the {@link ChartOfAccounts} scalar + reference props, or the {@link ChartOfCalculationTypes}
     * flag + sibling-reference lists. Every reference resolves to a LIVE in-resource {@link EObject}
     * inside the caller's write transaction (never a proxy / FQN string); a name that resolves to nothing
     * is a hard, actionable error (the caller then rolls the whole write back).
     *
     * @return {@code null} on success, or a ready, actionable error message
     */
    private static String applyOwnerSpecificProps(EObject owner, PredefinedItem item, ItemProps props)
    {
        if (owner instanceof ChartOfAccounts chart && item instanceof ChartOfAccountsPredefinedItem account)
        {
            return PredefinedChartChanges.applyChartOfAccountsProps(chart, account, props);
        }
        if (owner instanceof ChartOfCalculationTypes chart
            && item instanceof ChartOfCalculationTypesPredefinedItem calc)
        {
            return PredefinedChartChanges.applyChartOfCalculationTypesProps(chart, calc, props);
        }
        return null;
    }
}
