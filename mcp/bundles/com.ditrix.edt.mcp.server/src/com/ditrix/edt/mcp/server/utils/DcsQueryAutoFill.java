/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.bm.index.emf.IBmEmfIndexManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.dcs.DcsDataSetInfoException;
import com._1c.g5.v8.dt.dcs.DcsDataSetInfoV8LocalQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.settings.SettingsContext;
import com._1c.g5.v8.dt.md.MdPlugin;
import com._1c.g5.v8.dt.md.typeinfo.IMdTypeIndex;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Synchronous designer query fill, joined to the caller's BM write and subsequent export. */
public final class DcsQueryAutoFill
{
    private DcsQueryAutoFill() { }

    /** The address, type and body of the write whose query data sets are filled. */
    public record Written(DcsAddress address, String type, JsonObject body) { }

    public static int fill(ProjectContext.ConfigurationResult context, IBmModel model,
        IBmTransaction tx, IProgressMonitor monitor, DataCompositionSchema schema,
        Written written, String language)
    {
        List<DataCompositionSchemaDataSetQuery> targets = targets(schema, written.address(), written.type(),
            written.body());
        if (targets.isEmpty()) return 0;
        IV8Project project = EdtAccess.projects().getV8ProjectManager().getProject(context.project());
        var injector = MdPlugin.getDefault().getInjector();
        SettingsContext settings = new SettingsContext(project.getDtProject(), model,
            injector.getInstance(IMdTypeIndex.class), injector.getInstance(IBmEmfIndexManager.class));
        int alias = project.getScriptVariant().getValue();
        IBmEditingContext editing = new IBmEditingContext()
        {
            @Override public <T> T execute(IBmTask<T> task) { return task.execute(tx, monitor); }
            @Override public IBmModel getModel() { return model; }
        };
        for (var dataSet : targets)
        {
            try
            {
                var info = new DcsDataSetInfoV8LocalQuery(settings);
                info.init(project, dataSet, language, alias, true);
                DcsQueryDefaults.fillFields(dataSet, info, language, alias, editing);
                DcsQueryDefaults.addParameters(schema, info.getAvailableParameters(), language, alias);
            }
            catch (DcsDataSetInfoException | RuntimeException e)
            {
                throw Refusals.state("Cannot auto-fill query data set '" + dataSet.getName()
                    + "': " + e.getMessage() + ". Run validate_query with dcsMode=true and resolve "
                    + "its sources, or supply fields/parameters explicitly with autoFillFields=false; "
                    + "nothing was written.");
            }
        }
        return targets.size();
    }

    static List<DataCompositionSchemaDataSetQuery> targets(DataCompositionSchema schema,
        DcsAddress address, String type, JsonObject body)
    {
        List<DataCompositionSchemaDataSetQuery> result = new ArrayList<>();
        if (body == null) return result;
        if ("schema".equals(type)) collect(schema.getDataSets(), body.get("dataSets"), result);
        else if ("dataSet".equals(type))
        {
            DcsAddress selected = address;
            String renamed = DcsSchemaJson.stringMember(body, "name");
            var segments = new ArrayList<>(address.segments());
            if (renamed != null && !segments.isEmpty() && segments.size() % 2 == 0)
            {
                segments.set(segments.size() - 1, renamed);
                selected = DcsAddress.parse(DcsAddress.render(address.rootFqn(), segments)).address();
            }
            var node = DcsReadPointers.resolveOptionsNode(address.rootFqn(), schema, selected);
            if (node.value instanceof DataSet) collect((DataSet)node.value, body, result);
            else if (node.value instanceof List<?>)
                collectNamed((List<?>)node.value, body, result);
            else collectNamed(schema.getDataSets(), body, result);
        }
        return result;
    }

    private static void collect(List<? extends DataSet> dataSets, JsonElement bodies,
        List<DataCompositionSchemaDataSetQuery> result)
    {
        if (bodies == null || !bodies.isJsonArray()) return;
        for (var body : bodies.getAsJsonArray())
            if (body.isJsonObject()) collectNamed(dataSets, body.getAsJsonObject(), result);
    }

    private static void collectNamed(List<?> dataSets, JsonObject body,
        List<DataCompositionSchemaDataSetQuery> result)
    {
        String name = DcsSchemaJson.stringMember(body, "name");
        for (var item : dataSets)
            if (item instanceof DataSet && ((DataSet)item).getName().equals(name))
                collect((DataSet)item, body, result);
    }

    private static void collect(DataSet dataSet, JsonObject body,
        List<DataCompositionSchemaDataSetQuery> result)
    {
        if (dataSet instanceof DataCompositionSchemaDataSetQuery
            && ((DataCompositionSchemaDataSetQuery)dataSet).isAutoFillAvailableFields()
            && (body.has("query") || body.has("autoFillFields")) && !result.contains(dataSet))
            result.add((DataCompositionSchemaDataSetQuery)dataSet);
        if (dataSet instanceof DataCompositionSchemaDataSetUnion)
            collect(((DataCompositionSchemaDataSetUnion)dataSet).getItems(), body.get("items"), result);
    }
}
