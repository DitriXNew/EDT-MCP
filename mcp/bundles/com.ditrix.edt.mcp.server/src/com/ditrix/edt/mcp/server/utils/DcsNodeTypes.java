/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_VARIANTS;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;

import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetLink;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;

/** Classifies schema, settings and dynamic-list nodes, including scalar and collection targets. */
final class DcsNodeTypes
{
    private DcsNodeTypes() {}

    static final String TYPE_SCHEMA = "schema"; //$NON-NLS-1$
    static final String TYPE_DYNAMIC_LIST = "dynamicList"; //$NON-NLS-1$
    static String typeOf(NodeRef node)
    {
        if (node.value instanceof List<?>)
        {
            String type = collectionType(node.collection);
            return type == null && node.owner != null ? typeOf(node.owner) : type;
        }
        if (!(node.value instanceof EObject))
        {
            return scalarType(node);
        }
        String type = typeOf((EObject)node.value, node.owner);
        return type == null ? collectionType(node.collection) : type;
    }

    private static String scalarType(NodeRef node)
    {
        String ownerType = node.owner == null ? null : typeOf(node.owner);
        if (TYPE_DYNAMIC_LIST.equals(ownerType))
        {
            return TYPE_DYNAMIC_LIST;
        }
        if (DcsSchemaWriter.TYPE_DATA_SET.equals(ownerType) && FEATURE_QUERY.equals(node.collection))
        {
            return DcsSchemaWriter.TYPE_DATA_SET;
        }
        return DcsSettingsWriter.TYPE_USER_SETTINGS;
    }

    static String typeOf(EObject object, EObject owner)
    {
        if (object == null) return null;
        String type = typeOf(object);
        if (type != null || owner == null
            || !"SettingsParameterValue".equals(object.eClass().getName())) //$NON-NLS-1$
        {
            return type;
        }
        String ownerType = typeOf(owner);
        return "dataParameter".equals(ownerType) || "outputParameter".equals(ownerType) //$NON-NLS-1$ //$NON-NLS-2$
            ? ownerType : null;
    }

    static String typeOf(EObject object)
    {
        if (object instanceof DataCompositionSchema)
        {
            return TYPE_SCHEMA;
        }
        if (object instanceof DataCompositionSchemaDataSetLink)
        {
            return TYPE_SCHEMA;
        }
        String name = object.eClass().getName();
        if ("DynamicListExtInfo".equals(name)) //$NON-NLS-1$
        {
            return TYPE_DYNAMIC_LIST;
        }
        if (object instanceof DataSet)
        {
            return DcsSchemaWriter.TYPE_DATA_SET;
        }
        if (object instanceof DataCompositionSchemaDataSetFieldFolder)
        {
            return "fieldFolder"; //$NON-NLS-1$
        }
        if (object instanceof DataSetField)
        {
            return "field"; //$NON-NLS-1$
        }
        if (object instanceof DataCompositionSettings)
        {
            return DcsSettingsWriter.TYPE_USER_SETTINGS;
        }
        return schemaTypeName(name);
    }

    private static String structureTypeName(String name)
    {
        if (name.contains("UserField")) //$NON-NLS-1$
        {
            return "userField"; //$NON-NLS-1$
        }
        if (name.contains("DataCompositionGroup")) //$NON-NLS-1$
        {
            return "grouping"; //$NON-NLS-1$
        }
        if (name.contains("DataCompositionTable")) //$NON-NLS-1$
        {
            return "table"; //$NON-NLS-1$
        }
        if (name.contains("DataCompositionChart")) //$NON-NLS-1$
        {
            return "chart"; //$NON-NLS-1$
        }
        return null;
    }

    private static String settingsTypeName(String name)
    {
        if (name.contains("ConditionalAppearance")) //$NON-NLS-1$
        {
            return "conditionalAppearance"; //$NON-NLS-1$
        }
        if (name.contains("Appearance")) //$NON-NLS-1$
        {
            return "conditionalAppearance"; //$NON-NLS-1$
        }
        if (name.contains("Selected")) //$NON-NLS-1$
        {
            return "selection"; //$NON-NLS-1$
        }
        if (name.contains("Filter")) //$NON-NLS-1$
        {
            return "filter"; //$NON-NLS-1$
        }
        if (name.contains("Order")) //$NON-NLS-1$
        {
            return "order"; //$NON-NLS-1$
        }
        if (name.contains("DataParameter")) //$NON-NLS-1$
        {
            return "dataParameter"; //$NON-NLS-1$
        }
        if (name.contains("OutputParameter")) //$NON-NLS-1$
        {
            return "outputParameter"; //$NON-NLS-1$
        }
        return structureTypeName(name);
    }

    private static String schemaTypeName(String name)
    {
        if (name.contains("DataSource")) //$NON-NLS-1$
        {
            return "dataSource"; //$NON-NLS-1$
        }
        if (name.contains("CalculatedField")) //$NON-NLS-1$
        {
            return "calculatedField"; //$NON-NLS-1$
        }
        if (name.contains("TotalField")) //$NON-NLS-1$
        {
            return "totalField"; //$NON-NLS-1$
        }
        if ("SettingsVariant".equals(name)) //$NON-NLS-1$
        {
            return "variant"; //$NON-NLS-1$
        }
        if (name.contains("SchemaParameter")) //$NON-NLS-1$
        {
            return "parameter"; //$NON-NLS-1$
        }
        return settingsTypeName(name);
    }

    private static final Map<String, String> COLLECTION_TYPES = Map.ofEntries(
        Map.entry("dataSources", "dataSource"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("dataSets", DcsSchemaWriter.TYPE_DATA_SET), //$NON-NLS-1$
        Map.entry("dataSetLinks", TYPE_SCHEMA), //$NON-NLS-1$
        Map.entry(DcsTemplateProjection.TEMPLATES, TYPE_SCHEMA),
        Map.entry(DcsTemplateProjection.GROUP_TEMPLATES, TYPE_SCHEMA),
        Map.entry(DcsTemplateProjection.GROUP_HEADER_TEMPLATES, TYPE_SCHEMA),
        Map.entry("fields", "field"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("parameters", "parameter"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("calculatedFields", "calculatedField"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("totalFields", "totalField"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry(FEATURE_VARIANTS, "variant"), //$NON-NLS-1$
        Map.entry("additionalProperties", DcsSettingsWriter.TYPE_USER_SETTINGS)); //$NON-NLS-1$

    private static String collectionType(String collection)
    {
        return collection == null ? DcsSettingsWriter.TYPE_USER_SETTINGS : COLLECTION_TYPES.get(collection);
    }
}
