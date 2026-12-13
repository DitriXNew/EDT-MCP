/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsHashChecks.hashRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaExport.exportSchema;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaRouting.schemaBodyRoute;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsStructuredMutation.commitStructured;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_XML;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.vendorSupportRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsXmlMutation.commitXml;

import com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaExport.WriteOutcome;
import com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaRouting.SchemaBodyRoute;
import com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.DcsWriteFailure;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.QueryWriteValidation;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsRootReader;
import com.ditrix.edt.mcp.server.utils.DcsSchemaContent;
import com.ditrix.edt.mcp.server.utils.DcsSchemaWriter;
import com.ditrix.edt.mcp.server.utils.DcsSettingsInput;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;
import com.google.gson.JsonObject;

/** Reads and prepares a schema write and checks the live target in its transaction. */
final class DcsSchemaMutation
{
    private DcsSchemaMutation() { }

    static String executeSchemaWrite(WriteOperation request)
    {
        DcsSchemaContent.Services services = DcsSchemaContent.resolveServices(request.context(), request.model());
        if (!services.isSuccess())
        {
            return ToolResult.error(services.error()).toJson();
        }

        if (request.body() != null && request.body().has(FORMAT_XML))
        {
            return importXml(request, services);
        }
        return prepareSchemaWrite(request, services, null);
    }

    record XmlImport(DataCompositionSchema schema, DcsXmlCodec codec, String submitted) {}

    private static String importXml(WriteOperation request, DcsSchemaContent.Services services)
    {
        DcsXmlCodec.ResolveResult codecResult = DcsXmlCodec.resolve(request.context().project());
        if (!codecResult.isSuccess())
        {
            return ToolResult.error(codecResult.error()).toJson();
        }
        DcsXmlCodec importCodec = codecResult.codec();
        String submittedXml = request.body().get(FORMAT_XML).getAsString();
        DcsXmlCodec.SchemaResult decoded = importCodec.deserialize(submittedXml);
        if (!decoded.isSuccess())
        {
            return ToolResult.error(decoded.error()).toJson();
        }
        DataCompositionSchema importedSchema = decoded.schema();
        String referenceError = DcsSchemaWriter.validateAssembledReferences(importedSchema,
            request.target().normalizedRootFqn());
        if (referenceError != null)
        {
            return ToolResult.error(referenceError).toJson();
        }
        return prepareSchemaWrite(request, services, new XmlImport(importedSchema, importCodec, submittedXml));
    }

    private static String prepareSchemaWrite(WriteOperation request, DcsSchemaContent.Services services, XmlImport xml)
    {
        DataCompositionSchema detachedImport = xml == null ? null : xml.schema();
        SchemaBodyRoute route = detachedImport != null ? new SchemaBodyRoute(null, false, request.body())
            : schemaBodyRoute(request.action(), request.type(), request.address(), request.body());
        if (route.membersError() != null)
        {
            return ToolResult.error(route.membersError()).toJson();
        }
        boolean settingsWrite = route.settingsWrite();
        DcsSchemaWriter.PrepareResult prepared = detachedImport != null ? null
            : prepareStructuredBody(request, route.schemaBody());
        if (prepared != null && !prepared.isSuccess())
        {
            return ToolResult.error(prepared.error()).toJson();
        }

        QueryWriteValidation.Batch queryValidation = QueryWriteValidation.validate(request.context().project(),
            QueryWriteValidation.dcs(request.type(), request.body(), detachedImport));
        if (queryValidation.errorJson() != null) return queryValidation.errorJson();

        return writeSchema(request, services, xml, settingsWrite, prepared, queryValidation);
    }

    private static DcsSchemaWriter.PrepareResult prepareStructuredBody(WriteOperation request, JsonObject schemaBody)
    {
        if (DcsSettingsInput.supports(request.type())) return null;
        if ("schema".equals(request.type()) && schemaBody != null && schemaBody.size() == 0
            && !ACTION_REPLACE.equals(request.action())) return null;
        return DcsSchemaWriter.prepare(request.action(), request.type(), request.address(), schemaBody, request.languages());
    }

    private static String writeSchema(WriteOperation request, DcsSchemaContent.Services services, XmlImport xml,
        boolean settingsWrite, DcsSchemaWriter.PrepareResult prepared, QueryWriteValidation.Batch queryValidation)
    {
        WriteOutcome outcome;
        try
        {
            outcome = BmTransactions.write(request.model(), "DcsSchemaWrite", (tx, monitor) -> //$NON-NLS-1$
            {
                checkSchemaTarget(request, tx);
                DcsSchemaContent.ResolveResult content = DcsSchemaContent.resolve(tx, request.target(), services);
                if (!content.isSuccess())
                {
                    throw DcsWriteFailure.message(content.error());
                }
                if (xml != null && xml.schema() != null)
                {
                    return commitXml(request, tx, content, xml);
                }
                return commitStructured(request, tx, monitor, services, content, settingsWrite, prepared);
            });
        }
        catch (DcsWriteFailure e)
        {
            return e.errorJson;
        }

        return exportSchema(request, outcome, queryValidation);
    }

    private static void checkSchemaTarget(WriteOperation request, IBmTransaction tx)
    {
        String locked = vendorSupportRefusal(tx, request.context(), request.target(), request.address());
        if (locked != null)
        {
            throw DcsWriteFailure.message(locked);
        }
        DcsRootReader.Result current = DcsRootReader.read(tx, request.target());
        if (!current.isSuccess())
        {
            throw DcsWriteFailure.message(current.error());
        }
        checkSchemaHash(request, current);
    }

    private static void checkSchemaHash(WriteOperation request, DcsRootReader.Result current)
    {
        if (current.root() != null
            && !(current.root() instanceof DataCompositionSchema))
        {
            throw DcsWriteFailure.message("DCS root '" + request.target().normalizedRootFqn() //$NON-NLS-1$
                + "' is no longer a DataCompositionSchema. Re-run dcs action='get'."); //$NON-NLS-1$
        }
        String currentHash = DcsHash.compute(current.root());
        String hashError = hashRefusal(request.expectedHash(), current.root() != null, currentHash,
            request.action(), request.address(), request.target().normalizedRootFqn(), request.target().kind());
        if (hashError != null)
        {
            throw DcsWriteFailure.message(hashError);
        }
    }
}
