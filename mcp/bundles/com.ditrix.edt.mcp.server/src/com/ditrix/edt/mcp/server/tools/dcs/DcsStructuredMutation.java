/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsReplacementGuard.replaceCatalogues;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsReplacementGuard.replaceRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.colorsForTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.typesForTransaction;

import org.eclipse.core.runtime.IProgressMonitor;

import com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaExport.WriteOutcome;
import com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.DcsWriteFailure;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com.ditrix.edt.mcp.server.utils.DcsChartReferences;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsQueryAutoFill;
import com.ditrix.edt.mcp.server.utils.DcsReadProjection;
import com.ditrix.edt.mcp.server.utils.DcsSchemaContent;
import com.ditrix.edt.mcp.server.utils.DcsSchemaWriter;
import com.ditrix.edt.mcp.server.utils.DcsSettingsInput;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter;
import com.ditrix.edt.mcp.server.utils.DcsWriterCatalogues;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter;
import com.ditrix.edt.mcp.server.utils.DcsWriter;
import com.google.gson.JsonObject;

/** Applies the schema, settings and templates within the active write transaction. */
final class DcsStructuredMutation
{
    private DcsStructuredMutation() { }

    static WriteOutcome commitStructured(WriteOperation request, IBmTransaction tx, IProgressMonitor monitor,
        DcsSchemaContent.Services services, DcsSchemaContent.ResolveResult content,
        boolean settingsWrite, DcsSchemaWriter.PrepareResult prepared)
    {
        DcsChartReferences.Census chartsBefore =
            DcsChartReferences.census(content.schema(), request.address().rootFqn());
        DcsWriterCatalogues catalogues = replaceCatalogues(request.target().kind(), services.version(),
            request.languages(), null, colorsForTransaction(request.context(), request.version(), tx, request.namedColors()));
        DcsSettingsWriter.SchemaResult settings = settingsWrite
            ? planSettings(request, tx, services, content, catalogues) : null;
        DcsWriter.Result counts = null;
        DcsTemplateWriter.Summary templates = null;
        if (prepared != null)
        {
            DcsSchemaWriter.Result applied = applySchemaBody(request, tx, content, prepared, services, catalogues);
            counts = applied.applied();
            templates = applied.templates();
        }
        if (settings != null)
        {
            settings.plan().commit(content.schema());
        }
        int filled = fillQuery(request, tx, monitor, content);
        // The end state of the whole call, so a chart may measure a resource the call
        // declares and a schema edit that breaks an unchanged chart is refused too.
        String chartError = DcsChartReferences.error(chartsBefore,
            DcsChartReferences.census(content.schema(), request.address().rootFqn()));
        if (chartError != null)
        {
            throw DcsWriteFailure.message(chartError);
        }
        return new WriteOutcome(DcsHash.compute(content.schema()), content.contentFqn(),
            counts, settingsWrite,
            filled == 0 ? null : DcsReadProjection.schemaCounts(content.schema()), templates);
    }

    private static DcsSchemaWriter.Result applySchemaBody(WriteOperation request, IBmTransaction tx,
        DcsSchemaContent.ResolveResult content, DcsSchemaWriter.PrepareResult prepared,
        DcsSchemaContent.Services services, DcsWriterCatalogues catalogues)
    {
        DcsSchemaWriter.Result applied =
            DcsSchemaWriter.apply(content.schema(), prepared.request(), typesForTransaction(request.context(), request.version(), tx, request.typeResolver()),
                services.version(), colorsForTransaction(request.context(), request.version(), tx, request.namedColors()), catalogues);
        if (!applied.isSuccess())
        {
            throw applied.isErrorJson() ? DcsWriteFailure.json(applied.error())
                : DcsWriteFailure.message(applied.error());
        }
        return applied;
    }

    private static DcsSettingsWriter.SchemaResult planSettings(WriteOperation request, IBmTransaction tx,
        DcsSchemaContent.Services services, DcsSchemaContent.ResolveResult content,
        DcsWriterCatalogues catalogues)
    {
        if (ACTION_REPLACE.equals(request.action()))
        {
            String refusal = replaceRefusal(content.schema(),
                content.schema().getDefaultSettings(), request.type(), request.address(), catalogues, request.body());
            if (refusal != null) throw DcsWriteFailure.message(refusal);
        }
        JsonObject settingsBody = "schema".equals(request.type()) //$NON-NLS-1$
            ? DcsSettingsInput.schemaMembers(request.body()) : request.body();
        DcsSettingsWriter.SchemaResult settings = DcsSettingsWriter.planSchema(content.schema(), request.action(), request.type(),
            request.address(), settingsBody, new DcsWriter.Vocabulary(null, request.languages(), services.version(),
                colorsForTransaction(request.context(), request.version(), tx, request.namedColors())));
        if (!settings.isSuccess())
        {
            throw DcsWriteFailure.message(settings.error());
        }
        return settings;
    }

    private static int fillQuery(WriteOperation request, IBmTransaction tx, IProgressMonitor monitor, DcsSchemaContent.ResolveResult content)
    {
        try
        {
            return DcsQueryAutoFill.fill(request.context(), request.model(), tx, monitor, content.schema(),
                new DcsQueryAutoFill.Written(request.address(), request.type(), request.body()),
                request.languages().configurationCode());
        }
        catch (RuntimeException e)
        {
            throw DcsWriteFailure.message("Query auto-fill failed: " + e.getMessage() //$NON-NLS-1$
                + ". Retry after project loading, or supply fields/parameters with " //$NON-NLS-1$
                + "autoFillFields=false; nothing was written."); //$NON-NLS-1$
        }
    }
}
