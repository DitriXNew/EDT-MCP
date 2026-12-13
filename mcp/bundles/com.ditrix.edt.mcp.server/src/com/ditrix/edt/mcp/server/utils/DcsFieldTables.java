/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.stringFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadSelectors.selector;

import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Renders field and folder tables with explicit empty strings and canonical addresses. */
final class DcsFieldTables
{
    private DcsFieldTables() {}

    static void appendFieldsTable(StringBuilder result, DataSet dataSet, String address,
        String language)
    {
        EList<DataSetField> fields = dataSet.getFields();
        result.append("## Fields\n\n"); //$NON-NLS-1$
        if (fields.isEmpty())
        {
            result.append("_(none)_\n"); //$NON-NLS-1$
            return;
        }
        result.append(MarkdownUtils.tableHeader("Data path", "Field", "Title", "Kind", "Address")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        String collection = child(address, "fields"); //$NON-NLS-1$
        for (int i = 0; i < fields.size(); i++)
        {
            DataSetField field = fields.get(i);
            String dataPath = stringFeature(field, "dataPath"); //$NON-NLS-1$
            result.append(MarkdownUtils.tableRow(dataPath, stringFeature(field, "field"), //$NON-NLS-1$
                DcsReadPresentation.presentationFeature(field, "title", language), DcsReadPresentation.itemKind(field), //$NON-NLS-1$
                fieldAddress(dataSet, field, collection)));
        }
        result.append('\n');
    }

    /**
     * The writer deliberately accepts empty strings for these required authoring members. EMF/XML
     * may report an empty default as unset after re-load, but omitting it from the typed page would
     * make the value impossible to copy back into a valid write body. Render it literally as an
     * empty value; non-empty query text retains the normal omission/paging policy.
     */
    static void appendExplicitEmptyStrings(StringBuilder result, EObject object)
    {
        String featureName = explicitEmptyStringFeature(object);
        if (featureName == null)
        {
            return;
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature == null || !"".equals(object.eGet(feature))) //$NON-NLS-1$
        {
            return;
        }
        result.append("## Explicit empty strings\n\n- ").append(featureName) //$NON-NLS-1$
            .append(": \n\n"); //$NON-NLS-1$
    }

    static boolean isExplicitEmptyString(EObject object, EAttribute attribute)
    {
        String featureName = explicitEmptyStringFeature(object);
        return featureName != null && featureName.equals(attribute.getName())
            && "".equals(object.eGet(attribute)); //$NON-NLS-1$
    }

    private static String explicitEmptyStringFeature(EObject object)
    {
        if (object instanceof DataCompositionSchemaCalculatedField)
        {
            return "expression"; //$NON-NLS-1$
        }
        if (object instanceof DataCompositionSchemaDataSetObject)
        {
            return "objectName"; //$NON-NLS-1$
        }
        if (object instanceof DataCompositionSchemaDataSetQuery)
        {
            return FEATURE_QUERY;
        }
        return null;
    }

    static void appendFolderFieldsTable(StringBuilder result, DataSet dataSet,
        DataCompositionSchemaDataSetFieldFolder folder, String address, String language)
    {
        List<DataSetField> fields = DcsFieldFolders.children(dataSet, folder);
        result.append("## Fields\n\n"); //$NON-NLS-1$
        if (fields.isEmpty())
        {
            result.append("_(none)_\n"); //$NON-NLS-1$
            return;
        }
        result.append(MarkdownUtils.tableHeader("Data path", "Field", "Title", "Kind", "Address")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        String collection = child(address, "fields"); //$NON-NLS-1$
        for (int i = 0; i < fields.size(); i++)
        {
            DataSetField field = fields.get(i);
            result.append(MarkdownUtils.tableRow(stringFeature(field, "dataPath"), //$NON-NLS-1$
                stringFeature(field, "field"), DcsReadPresentation.presentationFeature(field, "title", language), //$NON-NLS-1$ //$NON-NLS-2$
                DcsReadPresentation.itemKind(field), child(collection, selector("fields", folder, field, i)))); //$NON-NLS-1$
        }
        result.append('\n');
    }

    static String fieldAddress(DataSet dataSet, DataSetField field,
        String rootCollectionAddress)
    {
        String address = rootCollectionAddress;
        DataCompositionSchemaDataSetFieldFolder parent = null;
        for (DataCompositionSchemaDataSetFieldFolder ancestor :
            DcsFieldFolders.ancestors(dataSet, field))
        {
            List<DataSetField> siblings = DcsFieldFolders.children(dataSet, parent);
            EObject owner = parent == null ? dataSet : parent;
            address = child(address, selector("fields", owner, ancestor, //$NON-NLS-1$
                siblings.indexOf(ancestor)));
            address = child(address, "fields"); //$NON-NLS-1$
            parent = ancestor;
        }
        List<DataSetField> siblings = DcsFieldFolders.children(dataSet, parent);
        EObject owner = parent == null ? dataSet : parent;
        return child(address, selector("fields", owner, field, siblings.indexOf(field))); //$NON-NLS-1$
    }
}
