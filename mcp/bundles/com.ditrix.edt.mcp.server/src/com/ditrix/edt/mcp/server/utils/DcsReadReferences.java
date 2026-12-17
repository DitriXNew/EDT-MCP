/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.canonicalFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.parentAddress;

import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetLink;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;

/** Collects canonical schema references, including links and hierarchy parameters. */
final class DcsReadReferences
{
    private DcsReadReferences() {}

    static void collectReferences(EObject object, String address, String kind,
        String identity, Set<String> result)
    {
        collectValueReferences(object, address, kind, identity, result);
        collectLinkReferences(object, address, kind, identity, result);
        collectHierarchyReferences(object, address, kind, identity, result);
        collectOwnerReferences(object, address, kind, identity, result);
        // Expressions name fields by data path and parameters as '&Name'. Query text names only
        // parameters in this identity surface; query source/alias tokens are not DCS field nodes.
        if (fieldReferenceKind(kind) || DcsSchemaWriter.TYPE_PARAMETER.equals(kind))
        {
            DcsExpressionReferences.collectTextReferences(object, address, kind, identity, result);
        }
        collectChildReferences(object, address, kind, identity, result);
    }

    private static boolean fieldReferenceKind(String kind)
    {
        return "field".equals(kind) || "fieldFolder".equals(kind)
            || "calculatedField".equals(kind) || "totalField".equals(kind)
            || "userField".equals(kind);
    }

    private static void collectValueReferences(EObject object, String address, String kind, String identity,
        Set<String> result)
    {
        if (fieldReferenceKind(kind)
            && object instanceof DataCompositionField
            && DcsExpressionReferences.sameIdentity(identity, ((DataCompositionField)object).getValue()))
        {
            result.add(parentAddress(address));
        }
        if (DcsSchemaWriter.TYPE_PARAMETER.equals(kind) && object instanceof DataCompositionParameter
            && DcsExpressionReferences.sameIdentity(identity, ((DataCompositionParameter)object).getValue()))
        {
            result.add(parentAddress(address));
        }
    }

    private static void collectLinkReferences(EObject object, String address, String kind, String identity,
        Set<String> result)
    {
        if (DcsSchemaWriter.TYPE_PARAMETER.equals(kind) && object instanceof DataCompositionSchemaDataSetLink
            && DcsExpressionReferences.sameIdentity(identity, ((DataCompositionSchemaDataSetLink)object).getParameter()))
        {
            result.add(address);
        }
        if ("dataSet".equals(kind) && object instanceof DataCompositionSchemaDataSetLink) //$NON-NLS-1$
        {
            DataCompositionSchemaDataSetLink link = (DataCompositionSchemaDataSetLink)object;
            if (DcsExpressionReferences.sameIdentity(identity, link.getSourceDataSet())
                || DcsExpressionReferences.sameIdentity(identity, link.getDestinationDataSet()))
            {
                result.add(address);
            }
        }
    }

    private static void collectHierarchyReferences(EObject object, String address, String kind,
        String identity, Set<String> result)
    {
        if (object instanceof DataCompositionSchemaDataSetField)
        {
            DataCompositionSchemaDataSetField field =
                (DataCompositionSchemaDataSetField)object;
            if (("dataSet".equals(kind) //$NON-NLS-1$
                && DcsExpressionReferences.sameIdentity(identity, field.getInHierarchyDataSet()))
                || (DcsSchemaWriter.TYPE_PARAMETER.equals(kind)
                    && DcsExpressionReferences.sameIdentity(identity, field.getInHierarchyDataSetParameter())))
            {
                result.add(address);
            }
        }
    }

    private static void collectOwnerReferences(EObject object, String address, String kind, String identity,
        Set<String> result)
    {
        if ("template".equals(kind) && DcsExpressionReferences.sameIdentity(identity, DcsExpressionReferences.templateReference(object))) //$NON-NLS-1$
        {
            result.add(address);
        }
        if ("dataSource".equals(kind)) //$NON-NLS-1$
        {
            String dataSource;
            if (object instanceof DataCompositionSchemaDataSetQuery)
            {
                dataSource = ((DataCompositionSchemaDataSetQuery)object).getDataSource();
            }
            else if (object instanceof DataCompositionSchemaDataSetObject)
            {
                dataSource = ((DataCompositionSchemaDataSetObject)object).getDataSource();
            }
            else
            {
                dataSource = null;
            }
            if (DcsExpressionReferences.sameIdentity(identity, dataSource))
            {
                result.add(address);
            }
        }
    }

    private static void collectChildReferences(EObject object, String address, String kind, String identity,
        Set<String> result)
    {
        for (EReference reference : object.eClass().getEAllContainments())
        {
            Object value = object.eGet(reference);
            String feature = canonicalFeature(object, reference.getName());
            String featureAddress = child(address, feature);
            if (reference.isMany() && value instanceof List<?>)
            {
                List<?> children = (List<?>)value;
                for (int i = 0; i < children.size(); i++)
                {
                    Object contained = children.get(i);
                    if (contained instanceof EObject)
                    {
                        EObject childObject = (EObject)contained;
                        String childAddress = DcsReadGuard.indexedAddress(object, feature, featureAddress, childObject, i);
                        collectReferences(childObject, childAddress, kind, identity, result);
                    }
                }
            }
            else if (value instanceof EObject)
            {
                collectReferences((EObject)value, featureAddress, kind, identity, result);
            }
        }
    }
}
