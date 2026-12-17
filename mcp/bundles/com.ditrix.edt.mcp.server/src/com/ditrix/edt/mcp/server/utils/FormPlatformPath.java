/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.DataPathPlan;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormTableBindingRules.TableBinding;
import static com.ditrix.edt.mcp.server.utils.FormDataServices.dataSourcesSource;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.PropertyInfo;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.form.util.PropertyInfoUtil;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;

/** Resolves nested paths through EDT's data tree while preserving requested indices. */
final class FormPlatformPath
{
    private FormPlatformPath()
    {
    }

    static DataPathPlan platformDataPath(Form form, Kind kind, String path, List<String> segments)
    {
        try
        {
            IDataSourceInfoAssociationService dataSources = dataSourcesSource.get();
            if (dataSources == null)
            {
                throw new IllegalStateException("service unavailable"); //$NON-NLS-1$
            }
            DataPath query = FormFactory.eINSTANCE.createDataPath();
            query.getSegments().addAll(segments);
            PropertyInfo info = dataSources.findPropertyInfo(form, query);
            if (info == null)
            {
                return unresolvedPath(form, path, segments, dataSources);
            }
            if (kind == Kind.TABLE && !PropertyInfoUtil.isTable(info))
            {
                return new DataPathPlan(path, null, "dataPath '" + path //$NON-NLS-1$
                    + "' resolves in EDT, but is not a table row source. Bind the table to a collection " //$NON-NLS-1$
                    + "and add its properties as Fields under that table."); //$NON-NLS-1$
            }
            return canonicalPath(info, kind, segments);
        }
        catch (RuntimeException e)
        {
            throw FormModelAccess.modelLacks("Cannot resolve dataPath '" + path //$NON-NLS-1$
                + "': EDT's IDataSourceInfoAssociationService or form data tree is not ready. " //$NON-NLS-1$
                + "Retry when the form model and service are ready. " + e.getMessage()); //$NON-NLS-1$
        }
    }

    private static DataPathPlan unresolvedPath(Form form, String path, List<String> segments,
        IDataSourceInfoAssociationService dataSources)
    {
        DataPath prefix = FormFactory.eINSTANCE.createDataPath();
        for (String segment : segments)
        {
            prefix.getSegments().add(segment);
            if (dataSources.findPropertyInfo(form, prefix) == null)
            {
                return new DataPathPlan(path, null, "dataPath '" + path //$NON-NLS-1$
                    + "' does not resolve in EDT's data tree; first unresolved segment '" //$NON-NLS-1$
                    + segment + "'. Choose a path offered by EDT for this form attribute."); //$NON-NLS-1$
            }
        }
        throw new IllegalStateException("the data tree changed while resolving the path"); //$NON-NLS-1$
    }

    private static DataPathPlan canonicalPath(PropertyInfo info, Kind kind, List<String> segments)
    {
        AbstractDataPath english = info.getDataPath(ScriptVariant.ENGLISH);
        if (english == null || english.getSegments().size() != segments.size())
        {
            throw new IllegalStateException("EDT did not provide the path's English segments"); //$NON-NLS-1$
        }
        List<String> canonical = withRequestedIndices(english.getSegments(), segments);
        TableBinding binding;
        if (kind == Kind.TABLE)
        {
            binding = info.getSource() instanceof BasicTabularSection ? TableBinding.TABULAR_SECTION
                : TableBinding.PLATFORM_COLLECTION;
        }
        else
        {
            binding = null;
        }
        return new DataPathPlan(String.join(".", canonical), binding, null); //$NON-NLS-1$
    }

    /**
     * The English segments EDT resolved, with each requested row-index suffix kept: PropertyInfo
     * builds names without runtime indices ({@code ConditionalAppearance[0]}).
     */
    static List<String> withRequestedIndices(List<String> english, List<String> requested)
    {
        List<String> canonical = new ArrayList<>(english);
        for (int i = 0; i < requested.size() && i < canonical.size(); i++)
        {
            int bracket = requested.get(i).indexOf('[');
            if (bracket >= 0)
            {
                canonical.set(i, canonical.get(i) + requested.get(i).substring(bracket));
            }
        }
        return canonical;
    }
}
