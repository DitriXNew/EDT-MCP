/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.FieldListSupport;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceLabels;

/** Renders a dynamic EMF value, including collection summaries and wrappers. */
final class MetadataDynamicValues
{
    private MetadataDynamicValues()
    {
    }

    /**
     * Format a dynamic value based on its type.
     */
    static String formatDynamicValue(Object value, String language)
    {
        return formatDynamicValue(value, language, false);
    }

    /**
     * Format a dynamic value based on its type.
     *
     * @param value the value to format
     * @param language language for synonym rendering
     * @param unboundedCollections whether collections should be rendered without the compact size limit
     * @return the formatted value
     */
    static String formatDynamicValue(Object value, String language, boolean unboundedCollections)
    {
        if (value == null)
        {
            return AbstractMetadataFormatter.DASH;
        }

        // Handle EMap (synonyms, presentations, etc.)
        if (value instanceof EMap)
        {
            @SuppressWarnings("unchecked")
            EMap<String, String> map = (EMap<String, String>) value;
            String result = MetadataScalarValues.getSynonym(map, language);
            // If getSynonym returns empty, the map might have non-string values
            if (result != null && !result.isEmpty())
            {
                return result;
            }
            // Fall through to treat as collection
        }

        // Handle TypeDescription
        if (value instanceof TypeDescription)
        {
            return MetadataScalarValues.formatType((TypeDescription) value);
        }

        // Handle boolean
        if (value instanceof Boolean)
        {
            return MetadataScalarValues.formatBoolean((Boolean) value);
        }

        // Handle enum
        if (value.getClass().isEnum())
        {
            return MetadataScalarValues.formatEnum(value);
        }

        // Handle EObject references using EObjectInspector
        return formatStructuredValue(value, unboundedCollections);
    }

    static String formatStructuredValue(Object value, boolean unboundedCollections)
    {
        if (value instanceof EObject)
        {
            return formatEObjectValue((EObject) value);
        }

        // Handle collections
        if (value instanceof Collection)
        {
            return formatCollectionValue((Collection<?>) value, unboundedCollections);
        }

        // Default: toString
        return value.toString();
    }

    /**
     * Formats a single {@link EObject} value via {@link EObjectInspector}, choosing the
     * rendering by its detected {@code FormatStyle}: a simple wrapper yields its primary
     * value, every other style (reference, expand, default) yields the formatted
     * reference. Matches the inline EObject switch of {@link #formatDynamicValue}. A command
     * group is the exception: a standard group is such a wrapper, but its primary value is the
     * category its whole panel shares, so it is printed by name (issue #733).
     *
     * @param eObj the object to render (non-{@code null})
     * @return the formatted value string
     */
    static String formatEObjectValue(EObject eObj)
    {
        if (eObj instanceof CommandGroup)
        {
            String label = MetadataReferenceLabels.commandGroupLabel(eObj);
            if (label != null)
            {
                return label;
            }
        }

        // Use EObjectInspector to determine the best format style
        EObjectInspector.FormatStyle style = EObjectInspector.getFormatStyle(eObj);

        switch (style)
        {
            case SIMPLE_VALUE:
                // Simple wrapper (like StandardCommandGroup) - get primary value
                return EObjectPrimaryValue.getPrimaryValueAsString(eObj);

            case REFERENCE:
                // MdObject reference - show as Type.Name
                return EObjectReferenceText.formatReference(eObj);

            case EXPAND:
                // Complex object - show basic info (expansion handled elsewhere)
                return EObjectReferenceText.formatReference(eObj);

            default:
                return EObjectReferenceText.formatReference(eObj);
        }
    }

    /**
     * Formats a collection value for {@link #formatDynamicValue}: empty yields
     * {@link AbstractMetadataFormatter#DASH}; items are joined inline (per-item via
     * {@link #formatCollectionItem}), unless the compact size limit applies, in which
     * case larger collections collapse to an {@code [N items]} count.
     *
     * @param coll the collection to render (non-{@code null})
     * @param unboundedCollections whether to render every collection item
     * @return the formatted value string
     */
    static String formatCollectionValue(Collection<?> coll, boolean unboundedCollections)
    {
        if (coll.isEmpty())
        {
            return AbstractMetadataFormatter.DASH;
        }
        // Full-only All Properties needs every item; compact paths keep the five-item limit.
        if (unboundedCollections || coll.size() <= 5)
        {
            StringBuilder sb = new StringBuilder();
            for (Object item : coll)
            {
                if (sb.length() > 0) sb.append(", "); //$NON-NLS-1$
                formatCollectionItem(sb, item);
            }
            return sb.toString();
        }
        return "[" + coll.size() + " items]"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Appends one inline-collection item to {@code sb}, dispatching on its runtime type
     * exactly as the inner loop of {@link #formatDynamicValue} did: a {@link java.util.Map.Entry}
     * contributes its non-null value, an {@link MdObject} its {@code Type.Name} FQN, any
     * other {@link EObject} its formatted reference, and any other non-null item its
     * {@code toString()}. The leading separator is the caller's responsibility.
     *
     * @param sb the buffer being built
     * @param item the item to render (may be {@code null}, in which case nothing is appended)
     */
    static void formatCollectionItem(StringBuilder sb, Object item)
    {
        // Handle Map.Entry (LocalStringMapEntry, etc.)
        if (item instanceof java.util.Map.Entry)
        {
            java.util.Map.Entry<?, ?> entry = (java.util.Map.Entry<?, ?>) item;
            Object entryValue = entry.getValue();
            if (entryValue != null)
            {
                sb.append(entryValue.toString());
            }
        }
        else if (item instanceof MdObject)
        {
            // Show full FQN: Type.Name (e.g. Catalog.Products); a nested subsystem by its whole chain
            sb.append(MetadataReferenceRows.mdObjectFqn((MdObject) item));
        }
        else if (item instanceof Field)
        {
            // An entry of inputByString / dataLockFields: the address the .mdo stores and
            // modify_metadata takes (Catalog.X.StandardAttribute.Code), not the field's EClass name.
            String address = FieldListSupport.addressOf(item);
            sb.append(address != null ? address : MetadataScalarValues.formatEObjectReference((EObject) item));
        }
        else if (item instanceof EObject)
        {
            sb.append(MetadataScalarValues.formatEObjectReference((EObject) item));
        }
        else if (item != null)
        {
            sb.append(item.toString());
        }
    }
}
