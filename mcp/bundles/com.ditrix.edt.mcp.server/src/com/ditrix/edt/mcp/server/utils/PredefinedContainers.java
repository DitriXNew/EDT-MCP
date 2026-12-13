/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefined;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefined;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefined;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefined;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Predefined;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

/** Adapts the four owner-specific EMF containment models to a common tree. */
public final class PredefinedContainers
{
    private PredefinedContainers()
    {
    }

    /** Whether {@code owner} is one of the four owner kinds that carry authored predefined items. */
    static boolean isSupportedOwner(EObject owner)
    {
        return owner instanceof Catalog || owner instanceof ChartOfCharacteristicTypes
            || owner instanceof ChartOfAccounts || owner instanceof ChartOfCalculationTypes;
    }

    static Predefined getPredefinedContainer(EObject owner)
    {
        if (owner instanceof Catalog)
        {
            return ((Catalog)owner).getPredefined();
        }
        if (owner instanceof ChartOfCharacteristicTypes)
        {
            return ((ChartOfCharacteristicTypes)owner).getPredefined();
        }
        if (owner instanceof ChartOfAccounts)
        {
            return ((ChartOfAccounts)owner).getPredefined();
        }
        if (owner instanceof ChartOfCalculationTypes)
        {
            return ((ChartOfCalculationTypes)owner).getPredefined();
        }
        return null;
    }

    static Predefined getOrCreatePredefined(EObject owner)
    {
        Predefined existing = getPredefinedContainer(owner);
        if (existing != null)
        {
            return existing;
        }
        if (owner instanceof Catalog catalog)
        {
            CatalogPredefined p = MdClassFactory.eINSTANCE.createCatalogPredefined();
            catalog.setPredefined(p);
            return p;
        }
        if (owner instanceof ChartOfCharacteristicTypes types)
        {
            ChartOfCharacteristicTypesPredefined p = MdClassFactory.eINSTANCE.createChartOfCharacteristicTypesPredefined();
            types.setPredefined(p);
            return p;
        }
        if (owner instanceof ChartOfAccounts accounts)
        {
            ChartOfAccountsPredefined p = MdClassFactory.eINSTANCE.createChartOfAccountsPredefined();
            accounts.setPredefined(p);
            return p;
        }
        if (owner instanceof ChartOfCalculationTypes calc)
        {
            ChartOfCalculationTypesPredefined p = MdClassFactory.eINSTANCE.createChartOfCalculationTypesPredefined();
            calc.setPredefined(p);
            return p;
        }
        throw new IllegalArgumentException(
            "Owner does not support predefined items: " + owner.eClass().getName()); //$NON-NLS-1$
    }

    /**
     * The item's CONTAINED children - the only list that ever enters a tree walk. A
     * {@code ChartOfAccountsPredefinedItem} nests sub-accounts via {@code getChildItems()};
     * {@code ChartOfCalculationTypesPredefinedItem} is FLAT (empty). The {@code base}/{@code displaced}/
     * {@code leading} and {@code accountingFlags}/{@code extDimensionTypes} REFERENCE lists are NEVER
     * returned here - feeding a reference list to the recursive walk could loop on a cycle.
     */
    static List<? extends PredefinedItem> childrenOf(PredefinedItem item)
    {
        if (item instanceof CatalogPredefinedItem)
        {
            return ((CatalogPredefinedItem)item).getContent();
        }
        if (item instanceof ChartOfCharacteristicTypesPredefinedItem)
        {
            return ((ChartOfCharacteristicTypesPredefinedItem)item).getContent();
        }
        if (item instanceof ChartOfAccountsPredefinedItem)
        {
            return ((ChartOfAccountsPredefinedItem)item).getChildItems();
        }
        // ChartOfCalculationTypesPredefinedItem is FLAT - no containment children.
        return Collections.emptyList();
    }

    static List<? extends PredefinedItem> topItems(Predefined predefined)
    {
        if (predefined instanceof CatalogPredefined)
        {
            return ((CatalogPredefined)predefined).getItems();
        }
        if (predefined instanceof ChartOfCharacteristicTypesPredefined)
        {
            return ((ChartOfCharacteristicTypesPredefined)predefined).getItems();
        }
        if (predefined instanceof ChartOfAccountsPredefined)
        {
            return ((ChartOfAccountsPredefined)predefined).getItems();
        }
        if (predefined instanceof ChartOfCalculationTypesPredefined)
        {
            return ((ChartOfCalculationTypesPredefined)predefined).getItems();
        }
        return Collections.emptyList();
    }

    /** Attaches {@code item} to {@code parent}'s content list, or {@code predefined}'s top items. */
    static void attach(Predefined predefined, PredefinedItem parent, PredefinedItem item)
    {
        if (parent instanceof CatalogPredefinedItem parentCatalogItem && item instanceof CatalogPredefinedItem)
        {
            parentCatalogItem.getContent().add((CatalogPredefinedItem)item);
            return;
        }
        if (parent instanceof ChartOfCharacteristicTypesPredefinedItem parentTypesItem
            && item instanceof ChartOfCharacteristicTypesPredefinedItem)
        {
            parentTypesItem.getContent().add((ChartOfCharacteristicTypesPredefinedItem)item);
            return;
        }
        if (parent instanceof ChartOfAccountsPredefinedItem parentAccountItem
            && item instanceof ChartOfAccountsPredefinedItem)
        {
            parentAccountItem.getChildItems().add((ChartOfAccountsPredefinedItem)item);
            return;
        }
        attachToRoot(predefined, item);
    }

    private static void attachToRoot(Predefined predefined, PredefinedItem item)
    {
        if (predefined instanceof CatalogPredefined catalogPredefined && item instanceof CatalogPredefinedItem)
        {
            catalogPredefined.getItems().add((CatalogPredefinedItem)item);
            return;
        }
        if (predefined instanceof ChartOfCharacteristicTypesPredefined typesPredefined
            && item instanceof ChartOfCharacteristicTypesPredefinedItem)
        {
            typesPredefined.getItems().add((ChartOfCharacteristicTypesPredefinedItem)item);
            return;
        }
        if (predefined instanceof ChartOfAccountsPredefined accountsPredefined
            && item instanceof ChartOfAccountsPredefinedItem)
        {
            accountsPredefined.getItems().add((ChartOfAccountsPredefinedItem)item);
            return;
        }
        if (predefined instanceof ChartOfCalculationTypesPredefined calcPredefined
            && item instanceof ChartOfCalculationTypesPredefinedItem)
        {
            calcPredefined.getItems().add((ChartOfCalculationTypesPredefinedItem)item);
        }
    }

    /**
     * Whether {@code item} is a FOLDER ({@code isIsFolder()} on either concrete item subtype).
     *
     * @param item the predefined item
     * @return the folder flag, or {@code false} for an unrecognized item type
     */
    public static boolean isFolder(PredefinedItem item)
    {
        if (item instanceof CatalogPredefinedItem)
        {
            return ((CatalogPredefinedItem)item).isIsFolder();
        }
        if (item instanceof ChartOfCharacteristicTypesPredefinedItem)
        {
            return ((ChartOfCharacteristicTypesPredefinedItem)item).isIsFolder();
        }
        return false;
    }

    static void setFolder(PredefinedItem item, boolean value)
    {
        if (item instanceof CatalogPredefinedItem)
        {
            ((CatalogPredefinedItem)item).setIsFolder(value);
        }
        else if (item instanceof ChartOfCharacteristicTypesPredefinedItem)
        {
            ((ChartOfCharacteristicTypesPredefinedItem)item).setIsFolder(value);
        }
    }
}
