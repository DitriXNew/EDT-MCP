/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccountsPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

/** Renders item codes, reference names and characteristic value types. */
public final class PredefinedDisplay
{
    private PredefinedDisplay()
    {
    }

    /**
     * The item's display code: for a {@link CatalogPredefinedItem} /
     * {@link ChartOfCalculationTypesPredefinedItem} the wrapped {@code Value} (String/Number) is
     * unwrapped to plain text; for a {@link ChartOfCharacteristicTypesPredefinedItem} /
     * {@link ChartOfAccountsPredefinedItem} the plain {@code String} code is returned as-is.
     *
     * @param item the predefined item
     * @return the display code, or {@code null} when unset / unrecognized
     */
    public static String displayCode(PredefinedItem item)
    {
        if (item instanceof CatalogPredefinedItem)
        {
            return PredefinedValueCode.display(((CatalogPredefinedItem)item).getCode());
        }
        if (item instanceof ChartOfCalculationTypesPredefinedItem)
        {
            return PredefinedValueCode.display(((ChartOfCalculationTypesPredefinedItem)item).getCode());
        }
        if (item instanceof ChartOfCharacteristicTypesPredefinedItem)
        {
            return ((ChartOfCharacteristicTypesPredefinedItem)item).getCode();
        }
        if (item instanceof ChartOfAccountsPredefinedItem)
        {
            return ((ChartOfAccountsPredefinedItem)item).getCode();
        }
        return null;
    }

    /**
     * The item's display VALUE TYPE (issue #296 P2): only a
     * {@link ChartOfCharacteristicTypesPredefinedItem} carries one ({@code getType()}); rendered via
     * {@link #formatValueType}. {@code null} for a {@link CatalogPredefinedItem} (no such concept) or
     * when the CCT item's type is unset.
     *
     * @param item the predefined item
     * @return the rendered value type, or {@code null}
     */
    public static String displayValueType(PredefinedItem item)
    {
        if (item instanceof ChartOfCharacteristicTypesPredefinedItem cctItem)
        {
            return formatValueType(cctItem.getType());
        }
        return null;
    }

    /**
     * Renders a {@link TypeDescription}'s type list as a human-readable, comma-joined string (e.g.
     * {@code "String, CatalogRef.Products"}) - the SAME {@link McoreUtil#getTypeName}/
     * {@link McoreUtil#getTypeNameRu} fallback chain the plugin's other type renderers
     * ({@code AbstractMetadataFormatter#formatType}, {@code MetadataPropertyIntrospector#renderType})
     * already use, never a bespoke type-name derivation.
     *
     * @param typeDesc the value type (e.g. a CCT predefined item's {@code getType()}), or {@code null}
     * @return the rendered type list, or {@code null} when unset/empty
     */
    public static String formatValueType(TypeDescription typeDesc)
    {
        if (typeDesc == null)
        {
            return null;
        }
        EList<TypeItem> types = typeDesc.getTypes();
        if (types == null || types.isEmpty())
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (TypeItem typeItem : types)
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(displayTypeName(typeItem));
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static String displayTypeName(TypeItem typeItem)
    {
        String typeName = McoreUtil.getTypeName(typeItem);
        if (typeName == null || typeName.isEmpty())
        {
            typeName = McoreUtil.getTypeNameRu(typeItem);
        }
        if (typeName == null || typeName.isEmpty())
        {
            typeName = typeItem.getClass().getSimpleName();
        }
        return typeName;
    }

    /**
     * A predefined-item reference's Name for DISPLAY, hardened against a DANGLING reference: a
     * {@code null}, an unresolved EMF proxy, or a {@code null} Name (e.g. left behind when the
     * referenced item was removed with {@code force=true} and the project was reloaded) renders
     * {@code "?"} instead of throwing. Without this, {@code new StringBuilder(proxy.getName())} would
     * {@code NullPointerException} and fail the whole {@code get_metadata_details} render (issue #296 P3).
     */
    static String safeName(PredefinedItem it)
    {
        if (it == null || it.eIsProxy())
        {
            return "?"; //$NON-NLS-1$
        }
        String name = it.getName();
        return name != null ? name : "?"; //$NON-NLS-1$
    }

    /**
     * The {@link MdObject} overload of {@link #safeName(PredefinedItem)}, for a chart's
     * {@code AccountingFlag} / {@code ExtDimensionAccountingFlag} reference: a force-deleted flag
     * still cited by a predefined account leaves a dangling proxy / null Name, which would make
     * {@code String.join} render "null" (or abort on a hard proxy). Renders {@code "?"} instead.
     */
    static String safeName(MdObject obj)
    {
        if (obj == null || obj.eIsProxy())
        {
            return "?"; //$NON-NLS-1$
        }
        String name = obj.getName();
        return name != null ? name : "?"; //$NON-NLS-1$
    }
}
