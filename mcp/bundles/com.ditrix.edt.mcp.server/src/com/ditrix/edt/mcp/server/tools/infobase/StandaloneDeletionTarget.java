/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.isSharedWithOtherApplications;

import java.nio.file.Path;
import java.nio.file.Paths;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Records the backing server, served module and database location before deletion. */
final class StandaloneDeletionTarget
{
    private StandaloneDeletionTarget()
    {
    }

    /**
     * Resolves the standalone-server service, its backing WST server, the served-DB
     * directory and the shared-files guard (read-only — acquires services and reads paths,
     * deletes nothing). On a missing service or unresolvable server the returned context
     * carries an {@code error} JSON payload that the caller should return as-is.
     *
     * @param targetApp the application being deleted
     * @param appManager the application manager (for the shared-files guard)
     * @param project the owning project
     * @param resolvedName the application name (for error messages)
     * @param resolvedId the application id (for error messages)
     * @param deleteDatabaseFiles whether the caller intends to delete the served DB files
     *     (the shared-files guard is only computed when true)
     * @return a {@link DeletionContext}; its {@code error} is non-null only on a resolution
     *     failure
     */
    static DeletionContext resolveDeletionContext(IApplication targetApp,
        IApplicationManager appManager, IProject project, String resolvedName, String resolvedId,
        boolean deleteDatabaseFiles)
    {
        DeletionContext ctx = new DeletionContext();

        // Resolve the standalone-server service reflectively (no Require-Bundle on the optional feature).
        Object service = StandaloneServerSupport.acquireService();
        if (service == null)
        {
            ctx.error = ToolResult.error("Standalone-server service is not available; the EDT " //$NON-NLS-1$
                + "standalone-server feature is missing. Cannot delete server application '" //$NON-NLS-1$
                + resolvedName + "'.").toJson(); //$NON-NLS-1$
            return ctx;
        }

        // Resolve the backing WST IServer: direct IServerApplication.getServer(), else a name scan.
        Object server = StandaloneServerSupport.serverOfApplication(targetApp);
        if (server == null)
        {
            server = StandaloneServerSupport.findServerByModuleName(service, resolvedName);
        }
        if (server == null)
        {
            ctx.error = ToolResult.error("Could not resolve the WST server backing application '" //$NON-NLS-1$
                + resolvedName + "' (id=" + resolvedId //$NON-NLS-1$
                + "). It may already be deleted — re-run get_applications.").toJson(); //$NON-NLS-1$
            return ctx;
        }

        // Capture the module, its infobaseId AND the served-DB directory (database.path) BEFORE
        // deletion — the module/config is torn down by deleteServer. The module + infobaseId drive the
        // yaml cleanup (value-identity first, raw-id key fallback — the map key scheme differs per EDT
        // version, see StandaloneServerSupport.removeFromInfobaseRegistry); the DB directory is used
        // only when deleteDatabaseFiles=true (deleteServer itself never deletes it).
        ctx.service = service;
        ctx.server = server;
        inspectModule(ctx, targetApp, appManager, project, deleteDatabaseFiles);
        return ctx;
    }

    static void inspectModule(DeletionContext ctx, IApplication targetApp,
        IApplicationManager appManager, IProject project, boolean deleteDatabaseFiles)
    {
        Object module = StandaloneServerSupport.moduleOfApplication(targetApp);
        final String infobaseId = module != null ? StandaloneServerSupport.infobaseIdOf(module) : null;
        final String dbDirStr = module != null ? StandaloneServerSupport.databaseDirOf(module) : null;
        final Path dbDir = (dbDirStr != null && !dbDirStr.isEmpty()) ? Paths.get(dbDirStr) : null;
        // A server's served DB is normally dedicated, but EDT does not forbid another project from
        // registering the same directory as a FILE infobase — so apply the same shared-files guard.
        final SharedDatabase dbShared = deleteDatabaseFiles && dbDir != null
            ? isSharedWithOtherApplications(appManager, project, targetApp, dbDir) : SharedDatabase.NOT_SHARED;

        ctx.module = module;
        ctx.infobaseId = infobaseId;
        ctx.dbDir = dbDir;
        ctx.dbShared = dbShared;
    }

    /**
     * Holder for {@link #resolveDeletionContext}: the resolved service, WST server, live
     * {@code StandaloneServerInfobase} module (the value-identity target of the infobases.yaml
     * cleanup), infobaseId, served-DB directory and shared-files guard, or an {@code error}
     * payload the caller returns as-is.
     */
    static class DeletionContext
    {
        Object service;
        Object server;
        Object module;
        String infobaseId;
        Path dbDir;
        SharedDatabase dbShared;
        String error;
    }
}
