/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaFields.dataSetFields;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.findDataSet;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;

/** Applies planned folder entries to the assembled data set tree. */
final class DcsFieldFolderWriter
{
    private DcsFieldFolderWriter() {}

    static String apply(DataCompositionSchema schema, List<FolderSpec> folders)
    {
        for (FolderSpec spec : folders)
        {
            String error = applyFolder(schema, spec);
            if (error != null) return error;
        }
        return null;
    }

    private static String applyFolder(DataCompositionSchema schema, FolderSpec spec)
    {
        DataSet set = resolveDataSetPath(schema.getDataSets(), spec.dataSetPath);
        if (set == null)
        {
            return "Could not resolve data set path '" + String.join("/", spec.dataSetPath) //$NON-NLS-1$ //$NON-NLS-2$
                + "' while applying field folder '" + spec.dataPath + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<DataSetField> matches = dataSetFields(set, spec.dataPath);
        if (matches.size() > 1)
        {
            return "Field-folder natural key '" + spec.dataPath //$NON-NLS-1$
                + "' is ambiguous after assembling the data set."; //$NON-NLS-1$
        }
        if (!matches.isEmpty()
            && !(matches.get(0) instanceof DataCompositionSchemaDataSetFieldFolder))
        {
            return "Field-folder natural key '" + spec.dataPath //$NON-NLS-1$
                + "' collides with existing subtype '" + matches.get(0).eClass().getName() + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        DataCompositionSchemaDataSetFieldFolder folder = matches.isEmpty()
            ? DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetFieldFolder()
            : (DataCompositionSchemaDataSetFieldFolder)matches.get(0);
        if (matches.isEmpty())
        {
            folder.setDataPath(spec.dataPath);
            set.getFields().add(folder);
        }
        applyFolderMembers(folder, spec);
        return null;
    }

    private static void applyFolderMembers(DataCompositionSchemaDataSetFieldFolder folder, FolderSpec spec)
    {
        if (spec.titlePresent)
        {
            folder.setTitle(DcsPresentationParser.build(spec.title));
        }
        if (spec.restrictionPresent)
        {
            folder.setUseRestriction(spec.restriction == null ? null
                : EcoreUtil.copy(spec.restriction));
        }
    }

    private static DataSet resolveDataSetPath(List<DataSet> level, List<String> path)
    {
        DataSet current = null;
        for (int i = 0; i < path.size(); i++)
        {
            current = findDataSet(level, path.get(i));
            if (current == null) return null;
            if (i + 1 < path.size())
            {
                if (!(current instanceof DataCompositionSchemaDataSetUnion)) return null;
                level = ((DataCompositionSchemaDataSetUnion)current).getItems();
            }
        }
        return current;
    }
}
