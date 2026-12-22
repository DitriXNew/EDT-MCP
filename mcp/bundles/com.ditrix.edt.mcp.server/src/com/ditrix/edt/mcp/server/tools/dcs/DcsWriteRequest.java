/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsHashChecks.hashRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.vendorSupportRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.resolveLanguage;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.resolveWriteServices;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsQueryEdits;
import com.ditrix.edt.mcp.server.utils.DcsQueryEdits.Source;
import com.ditrix.edt.mcp.server.utils.DcsRootReader;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Resolves the project, target and versioned services for a DCS mutation. */
final class DcsWriteRequest
{
    private DcsWriteRequest() { }

    static String executeWrite(String projectName, DcsWriteServices.Mutation mutation)
    {
        DcsAddress address = mutation.address();
        String action = mutation.action();
        String language = mutation.language();
        try
        {
            ProjectContext.ConfigurationResult context = ProjectContext.resolveMetadataRoot(projectName);
            if (!context.ok())
            {
                return context.errorJson();
            }
            String effectiveLanguage = ReadToolExecution.readOnHost(context.project(), "Resolve DCS language", () -> resolveLanguage(context, language));
            if (effectiveLanguage != null && effectiveLanguage.startsWith("ERROR:")) //$NON-NLS-1$
            {
                return ToolResult.error(effectiveLanguage.substring("ERROR:".length())).toJson(); //$NON-NLS-1$
            }
            IBmModelManager manager = EdtAccess.projects().getBmModelManager();
            IBmModel model = manager == null ? null : BmModelResolver.resolve(context.project(), manager).getModel();
            if (model == null)
            {
                return ToolResult.error("BM model is not available for project '" + projectName //$NON-NLS-1$
                    + "'. Wait for EDT to finish opening the project, then retry action='" //$NON-NLS-1$
                    + action + "'.").toJson(); //$NON-NLS-1$
            }
            DcsTargetResolver.Resolution resolution = DcsTargetResolver.resolveForWrite(context, model, address);
            if (!resolution.isSuccess())
            {
                return ToolResult.error(resolution.failure().message()).toJson();
            }
            DcsTargetResolver.Target target = resolution.target();
            String readError = checkReadBeforeWrite(mutation, model, context, target);
            if (readError != null) return readError;
            return resolveWriteServices(mutation, model, context, target, effectiveLanguage);
        }
        catch (RuntimeException e)
        {
            return writeFailure(address, e);
        }
    }

    private static String writeFailure(DcsAddress address, RuntimeException e)
    {
        String validationJson = FormValidationException.jsonOf(e);
        if (validationJson != null)
        {
            return WriteScope.markCurrentErrorAfterRecordedWrite(validationJson);
        }
        Log.error("Error writing DCS target " + address, e); //$NON-NLS-1$
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return WriteScope.markCurrentErrorAfterRecordedWrite(
            ToolResult.error("Could not write DCS target '" + address + "': " + message //$NON-NLS-1$ //$NON-NLS-2$
                + ". Re-open or clean the project, run dcs action='get', then retry.").toJson()); //$NON-NLS-1$
    }

    private static String checkReadBeforeWrite(DcsWriteServices.Mutation mutation,
        IBmModel model, ProjectContext.ConfigurationResult context, DcsTargetResolver.Target target)
    {
        boolean edits = DcsQueryEdits.requested(mutation.body());
        if (target.kind() == TargetKind.DYNAMIC_LIST || target.kind() == TargetKind.FORM)
        {
            return edits ? ToolResult.error("body.queryEdits requires a schema root. Copy a query data set "
                + "address from dcs action='get'.").toJson() : null;
        }
        if (!edits && mutation.expectedHash() != null) return null;

        // As in get, roll back lazy template loading. The write repeats both guards at commit time.
        Source source = BmTransactions.executeAndRollback(model, "DcsReadFirst", (tx, monitor) -> //$NON-NLS-1$
        {
            String locked = vendorSupportRefusal(tx, context, target, mutation.address());
            if (locked != null) return Source.refused(locked);
            DcsRootReader.Result current = DcsRootReader.read(tx, target);
            if (!current.isSuccess()) return edits ? Source.refused(current.error()) : null;
            return readBeforeWrite(mutation, (DataCompositionSchema)current.root(),
                target.normalizedRootFqn(), target.kind());
        });
        if (source == null) return null;
        String refusal = source.expand(mutation.address(), mutation.body());
        return refusal == null ? null : ToolResult.error(refusal).toJson();
    }

    /** Check the hash of the very schema supplying the query, before looking for any fragments. */
    static Source readBeforeWrite(DcsWriteServices.Mutation mutation, DataCompositionSchema schema,
        String rootFqn, TargetKind kind)
    {
        String refusal = hashRefusal(mutation.expectedHash(), schema != null, DcsHash.compute(schema),
            mutation.action(), mutation.address(), rootFqn, kind);
        if (refusal != null) return Source.refused(refusal);
        return DcsQueryEdits.requested(mutation.body()) ? DcsQueryEdits.read(schema, mutation.address()) : null;
    }
}
