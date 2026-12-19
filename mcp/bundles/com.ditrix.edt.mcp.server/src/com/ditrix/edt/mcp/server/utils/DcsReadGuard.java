/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.canonicalFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadProjection.Unmodellable;
import static com.ditrix.edt.mcp.server.utils.DcsReadSelectors.selector;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTable;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;
import com._1c.g5.v8.dt.mcore.Value;

/** Walks writer-visible containment paths and reports values that cannot be restated. */
final class DcsReadGuard
{
    private DcsReadGuard() {}

    /** The catalogues a walk checks values against, the nodes it skips, and where it reports. */
    private record Scan(DcsWriterCatalogues catalogues, Set<EObject> outsideScope, List<Unmodellable> result)
    {
    }

    static void collectUnmodellable(EObject object, String address, String collection,
        DcsWriterCatalogues catalogues, Set<EObject> outsideScope, List<Unmodellable> result)
    {
        collect(object, address, collection, new Scan(catalogues, outsideScope, result));
    }

    private static void collect(EObject object, String address, String collection, Scan scan)
    {
        DcsWriterCatalogues catalogues = scan.catalogues();
        List<Unmodellable> result = scan.result();
        if (isTemplateNode(object, collection))
        {
            // A template or a binding is judged as a unit by the template writer's own dry run;
            // descending would send its cell appearance to the settings catalogues (#662).
            String reason = DcsTemplateBody.restatementRefusal(object, catalogues);
            if (reason != null) result.add(new Unmodellable(object.eClass().getName(), address, reason));
            return;
        }
        boolean unsupported = object instanceof DataSet
            && !(object instanceof DataCompositionSchemaDataSetQuery)
            && !(object instanceof DataCompositionSchemaDataSetObject)
            && !(object instanceof DataCompositionSchemaDataSetUnion)
            || object instanceof DataSetField
                && !(object instanceof DataCompositionSchemaDataSetField)
                && !(object instanceof DataCompositionSchemaDataSetFieldFolder)
            || object instanceof StructureItem && !(object instanceof DataCompositionGroup)
                && !(object instanceof DataCompositionTable) && !(object instanceof DataCompositionChart)
            || "nestedSchemas".equals(collection) //$NON-NLS-1$
            || "fieldTemplates".equals(collection) //$NON-NLS-1$
            || "totalFieldsTemplates".equals(collection); //$NON-NLS-1$
        String reason = unsupported ? "this node is outside the writer's model" : null; //$NON-NLS-1$
        if (reason == null && object instanceof Value)
        {
            reason = DcsValueSlots.valueSlotRefusal((Value)object, catalogues);
        }
        if (object instanceof DataCompositionParameterValue)
        {
            reason = DcsParameterGuard.parameterValueRefusal((DataCompositionParameterValue)object, catalogues);
        }
        if (reason != null)
        {
            result.add(new Unmodellable(object.eClass().getName(), address, reason));
            return;
        }
        checkContainments(object, address, scan);
    }

    private static boolean isTemplateNode(EObject object, String collection)
    {
        return object.eContainer() instanceof DataCompositionSchema
            && DcsTemplateProjection.isCollection(collection) && DcsTemplateProjection.isNode(object);
    }

    static String indexedAddress(EObject object, String feature, String featureAddress,
        EObject childObject, int index)
    {
        return object instanceof DataSet && "fields".equals(feature) && childObject instanceof DataSetField
            ? DcsFieldTables.fieldAddress((DataSet)object, (DataSetField)childObject, featureAddress)
            : child(featureAddress, selector(feature, object, childObject, index));
    }

    private static void checkIndexedChildren(EObject object, String address, Scan scan, String feature,
        String featureAddress, Object value)
    {
        List<?> children = (List<?>)value;
        Set<Object> keys = new LinkedHashSet<>();
        for (int i = 0; i < children.size(); i++)
        {
            Object contained = children.get(i);
            if (contained instanceof EObject)
            {
                EObject childObject = (EObject)contained;
                // An indexed target excludes duplicate siblings from both key accounting
                // and descendant scans, regardless of their position in the collection.
                if (scan.outsideScope().contains(childObject)) continue;
                String childAddress = indexedAddress(object, feature, featureAddress, childObject, i);
                String keyRefusal = DcsReadKeys.collectionKeyRefusal(object, feature, childObject,
                    keys, scan.catalogues());
                if (keyRefusal != null)
                {
                    // A key failure must not hide descendants from a narrower replace.
                    scan.result().add(new Unmodellable(childObject.eClass().getName(),
                        object instanceof DataCompositionAppearance ? address : childAddress,
                        keyRefusal));
                }
                collect(childObject, childAddress, feature, scan);
            }
        }
    }

    private static void checkContainments(EObject object, String address, Scan scan)
    {
        for (EReference reference : object.eClass().getEAllContainments())
        {
            Object value = object.eGet(reference);
            String feature = canonicalFeature(object, reference.getName());
            String featureAddress = child(address, feature);
            if (value == null && DcsReadProjection.valueSlot(reference).requiresValue())
            {
                scan.result().add(new Unmodellable(object.eClass().getName(), address,
                    DcsSettingsValues.untypedValueRefusal(null)));
                continue;
            }
            if (reference.isMany() && value instanceof List<?>)
            {
                checkIndexedChildren(object, address, scan, feature, featureAddress, value);
            }
            else if (value instanceof EObject)
            {
                collect((EObject)value, featureAddress, feature, scan);
            }
        }
    }
}
