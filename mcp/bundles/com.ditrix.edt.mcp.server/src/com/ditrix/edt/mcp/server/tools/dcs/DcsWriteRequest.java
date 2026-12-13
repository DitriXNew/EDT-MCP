/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsHashChecks.readFirstError;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.vendorSupportRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.resolveLanguage;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.resolveWriteServices;

import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.ValidationScope;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsRootReader;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.google.gson.JsonObject;

/** Resolves the project, target and versioned services for a DCS mutation. */
final class DcsWriteRequest
{
    private DcsWriteRequest() { }

    static String executeWrite(String projectName, DcsAddress address, String action, String type,
        JsonObject body, String expectedHash, String language, AtomicReference<ValidationScope> validation)
    {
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
            String readError = checkReadBeforeWrite(address, action, expectedHash, model, context, target);
            if (readError != null) return readError;
            return resolveWriteServices(address, action, type, body, expectedHash, language, validation, model, context, target, effectiveLanguage);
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

    private static String checkReadBeforeWrite(DcsAddress address, String action, String expectedHash,
        IBmModel model, ProjectContext.ConfigurationResult context, DcsTargetResolver.Target target)
    {
        if (expectedHash == null && target.kind() != TargetKind.DYNAMIC_LIST
            && target.kind() != TargetKind.FORM)
        {
            // Refuse an unread write into an existing schema before any query check or planning;
            // the write transaction repeats the rule against the state it commits on.
            String readFirst = BmTransactions.executeAndRollback(model, "DcsReadFirst", (tx, monitor) -> //$NON-NLS-1$
            {
                // A vendor-locked owner refuses every write, read or not, so that refusal wins.
                String locked = vendorSupportRefusal(tx, context, target, address);
                if (locked != null) return locked;
                DcsRootReader.Result current = DcsRootReader.read(tx, target);
                return current.isSuccess() && current.root() != null
                    ? readFirstError(DcsHash.compute(current.root()), action, address,
                        target.normalizedRootFqn(), target.kind())
                    : null;
            });
            if (readFirst != null)
            {
                return ToolResult.error(readFirst).toJson();
            }
        }
        return null;
    }
}
