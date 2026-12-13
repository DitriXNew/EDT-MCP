/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionTarget.INFOBASE_APP_TYPE;
import static com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.isSharedWithOtherApplications;

import java.nio.file.Path;
import java.nio.file.Paths;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

/** Identifies the specific file registration and records whether the files may be deleted. */
final class FileDeletionTarget
{
    private FileDeletionTarget()
    {
    }

    /**
     * Resolves the file-infobase deletion target (read-only): verifies the application is a file
     * infobase (not some other unmanaged type), reads its {@link InfobaseReference}, the on-disk
     * database directory and the shared-files guard. Returns a {@link FileDeletionPlan} whose
     * {@code error} carries the SAME refusal JSON the inline cast-check produced when the application
     * is neither a file infobase nor a standalone server; otherwise {@code error} is {@code null} and
     * the plan fields are populated. Extracted verbatim from {@link #deleteInfobase}.
     */
    static FileDeletionPlan resolveFileDeletionPlan(IApplication targetApp, IProject project,
            IApplicationManager appManager, boolean deleteRegistration,
            boolean deleteDatabaseFiles)
    {
        // Verify it is a file infobase application (not some other type we do not manage here).
        if (!(targetApp instanceof IInfobaseApplication))
        {
            return FileDeletionPlan.failed(ToolResult.error("Application '" + targetApp.getName() //$NON-NLS-1$
                + "' (id=" + targetApp.getId() //$NON-NLS-1$
                + ") is neither a file infobase (" + INFOBASE_APP_TYPE //$NON-NLS-1$
                + ") nor a standalone server (" + StandaloneServerSupport.WST_SERVER_APP_TYPE //$NON-NLS-1$
                + ") application; this tool cannot remove it.").toJson()); //$NON-NLS-1$
        }
        IInfobaseApplication ibApp = (IInfobaseApplication) targetApp;
        InfobaseReference ibRef = ibApp.getInfobase();
        String resolvedName = targetApp.getName();
        String resolvedId = targetApp.getId();
        // Resolve the on-disk infobase directory now (for deleteDatabaseFiles), before dissociation.
        final Path dbDir = resolveFileInfobaseDir(ibRef);
        // A file infobase can be bound to SEVERAL projects; wiping the shared data would break the
        // others. If asked to delete files, check (before dissociating) whether any OTHER application
        // still uses this infobase — if so we keep the files.
        final SharedDatabase dbShared = deleteDatabaseFiles && dbDir != null
            ? isSharedWithOtherApplications(appManager, project, targetApp, dbDir) : SharedDatabase.NOT_SHARED;
        return FileDeletionPlan.of(ibRef, resolvedName, resolvedId, dbDir, dbShared,
            deleteRegistration);
    }

    /**
     * Holder for the file-infobase deletion resolved by
     * {@link #resolveFileDeletionPlan(IApplication, IProject, IApplicationManager, boolean,
     * boolean)}: the {@link InfobaseReference}, the resolved name / id, the on-disk database directory,
     * the shared-files guard and the deleteRegistration flag. When {@code error} is non-null it carries
     * a ready tool-result JSON (the cast-check refusal) and the other fields are unset; otherwise
     * {@code error} is {@code null} and the fields are populated ({@code ibRef} / {@code dbDir} may be
     * {@code null} as in the original inline code).
     */
    static final class FileDeletionPlan
    {
        final String error;
        final InfobaseReference ibRef;
        final InfobaseReference registrationSnapshot;
        final String resolvedName;
        final String resolvedId;
        final Path dbDir;
        final SharedDatabase dbShared;
        final boolean deleteRegistration;

        private FileDeletionPlan(String error, InfobaseReference ibRef, String resolvedName,
                String resolvedId, Path dbDir, SharedDatabase dbShared, boolean deleteRegistration)
        {
            this.error = error;
            this.ibRef = ibRef;
            this.registrationSnapshot = ibRef == null ? null : org.eclipse.emf.ecore.util.EcoreUtil.copy(ibRef);
            this.resolvedName = resolvedName;
            this.resolvedId = resolvedId;
            this.dbDir = dbDir;
            this.dbShared = dbShared;
            this.deleteRegistration = deleteRegistration;
        }

        static FileDeletionPlan failed(String error)
        {
            return new FileDeletionPlan(error, null, null, null, null, SharedDatabase.NOT_SHARED,
                false);
        }

        static FileDeletionPlan of(InfobaseReference ibRef, String resolvedName, String resolvedId,
                Path dbDir, SharedDatabase dbShared, boolean deleteRegistration)
        {
            return new FileDeletionPlan(null, ibRef, resolvedName, resolvedId, dbDir,
                dbShared, deleteRegistration);
        }
    }

    /**
     * Resolves the on-disk directory of a FILE infobase from its {@link InfobaseReference}: the FILE
     * connection string's path ({@link FileConnectionString#getFile()}). Returns {@code null} for a
     * non-file (server/web) reference or when the path is empty — the caller then skips file deletion.
     */
    static Path resolveFileInfobaseDir(InfobaseReference ibRef)
    {
        try
        {
            return fileInfobaseDirOrThrow(ibRef);
        }
        catch (Exception e)
        {
            Log.error("delete_infobase: could not resolve the file-infobase directory", e); //$NON-NLS-1$
        }
        return null;
    }

    /** {@link #resolveFileInfobaseDir}, but an unreadable reference RAISES instead of answering {@code null}. */
    static Path fileInfobaseDirOrThrow(InfobaseReference ibRef)
    {
        IConnectionString cs = (ibRef != null) ? ibRef.getConnectionString() : null;
        if (cs instanceof FileConnectionString)
        {
            String path = ((FileConnectionString)cs).getFile();
            if (path != null && !path.trim().isEmpty())
            {
                return Paths.get(path.trim());
            }
        }
        return null;
    }
}
