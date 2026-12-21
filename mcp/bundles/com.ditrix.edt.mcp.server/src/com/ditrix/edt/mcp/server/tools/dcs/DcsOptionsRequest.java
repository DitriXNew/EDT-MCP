/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.currentRoot;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.resolveLanguage;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsOptions;
import com.ditrix.edt.mcp.server.utils.DcsRootReader;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Loads version-specific DCS options on the requested target. */
final class DcsOptionsRequest
{
    private DcsOptionsRequest() { }

    static String executeOptions(String projectName, DcsAddress address, String type,
        String language, Integer limit, int offset)
    {
        try
        {
            ProjectContext.ConfigurationResult context = ProjectContext.resolveMetadataRoot(projectName);
            if (!context.ok()) return context.errorJson();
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
                    + "'. Wait for EDT to finish opening the project, then retry dcs " //$NON-NLS-1$
                    + "action='options'.").toJson(); //$NON-NLS-1$
            }
            DcsTargetResolver.Resolution resolution = DcsTargetResolver.resolve(context, model, address);
            if (!resolution.isSuccess())
            {
                return ToolResult.error(resolution.failure().message()).toJson();
            }
            return readOptions(address, type, limit, offset, context, resolution, model);
        }
        catch (RuntimeException e)
        {
            Log.error("Error reading DCS options for " + address, e); //$NON-NLS-1$
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ToolResult.error("Could not read DCS options for '" + address + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + message + ". Re-open or clean the project, then retry action='options'.").toJson(); //$NON-NLS-1$
        }
    }

    private static String readOptions(DcsAddress address, String type, Integer limit, int offset,
        ProjectContext.ConfigurationResult context, DcsTargetResolver.Resolution resolution, IBmModel model)
    {
        Version version = ProjectContext.platformVersion(context.project());
        if (version == null)
        {
            return ToolResult.error("The platform version is unavailable for DCS target '" //$NON-NLS-1$
                + resolution.target().normalizedRootFqn()
                + "'. Wait for EDT to finish loading the project, then retry.").toJson(); //$NON-NLS-1$
        }
        DcsTargetResolver.Target target = resolution.target();
        return BmTransactions.executeAndRollback(model, "DcsOptions", (tx, monitor) -> //$NON-NLS-1$
        {
            DcsRootReader.Result read = DcsRootReader.read(tx, target);
            if (!read.isSuccess()) return ToolResult.error(read.error()).toJson();
            DcsOptions.Result options = DcsOptions.render(new DcsOptions.OptionsRoot(target.normalizedRootFqn(),
                target.kind(), read.root()), address, type, currentRoot(context).scope().defaultLanguageCode(),
                version, limit, offset);
            return options.isSuccess() ? options.markdown()
                : ToolResult.error(options.error()).toJson();
        });
    }
}
