/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.applyDatabaseFilesOutcome;
import static com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.applyProspectiveDatabaseFilesKept;
import static com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.databasePreviewNote;
import static com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.databaseResultNote;
import static com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.prospectiveDatabaseFilesKept;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_DEREGISTRATION_FAILED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_NOT_REQUESTED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_CONFIRMATION_REQUIRED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DATABASE_FILES_DELETED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DATABASE_FILES_KEPT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DELETE_REGISTRATION;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_INFOBASE_NAME;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_REGISTRATION_ID;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.MSG_FROM_PROJECT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.VAL_DELETED;

import java.nio.file.Path;
import java.util.UUID;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.DbFileOutcome;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;

/** Renders a deletion preview, a partial failure or a completed removal. */
final class InfobaseDeletionReport
{
    private InfobaseDeletionReport()
    {
    }

    static ToolResult registrationResult(String project, String name, UUID registrationId, boolean deleted)
    {
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, deleted ? VAL_DELETED : "preview") //$NON-NLS-1$
            .put(McpKeys.PROJECT, project).put(KEY_INFOBASE_NAME, name)
            .put(KEY_REGISTRATION_ID, registrationId.toString()).put(KEY_DELETE_REGISTRATION, true)
            .put(KEY_DATABASE_FILES_DELETED, false).put(KEY_DATABASE_FILES_KEPT, KEPT_NOT_REQUESTED)
            .put(McpKeys.MESSAGE, deleted ? "The exact global launcher entry and its credentials were removed; database files were kept." //$NON-NLS-1$
                : "Preview: clear credentials and remove this exact global launcher UUID; database files will be kept. Repeat registrationId and infobaseName with confirm=true."); //$NON-NLS-1$
        return deleted ? result : result.put(KEY_CONFIRMATION_REQUIRED, true);
    }

    /**
     * Identity quartet shared by the result-builders: the project name plus the resolved application
     * id / name (and, for the success builders, the deleteRegistration flag is passed alongside). A
     * parameter-object that keeps the builders below the 7-parameter bar; carries no behaviour.
     */
    static final class IbIdentity
    {
        final String projectName;
        final String resolvedId;
        final String resolvedName;

        IbIdentity(String projectName, String resolvedId, String resolvedName)
        {
            this.projectName = projectName;
            this.resolvedId = resolvedId;
            this.resolvedName = resolvedName;
        }
    }

    /**
     * Builds the confirm-preview tool-result JSON for a file infobase (no change is made).
     */
    static String buildPreviewResult(IbIdentity id, boolean deleteRegistration,
            boolean deleteDatabaseFiles, Path dbDir, SharedDatabase dbShared)
    {
        return applyProspectiveDatabaseFilesKept(ToolResult.success()
            .put(McpKeys.ACTION, "preview") //$NON-NLS-1$
            .put(KEY_CONFIRMATION_REQUIRED, true)
            .put(McpKeys.PROJECT, id.projectName)
            .put(McpKeys.APPLICATION_ID, id.resolvedId)
            .put(KEY_INFOBASE_NAME, id.resolvedName)
            .put(KEY_DELETE_REGISTRATION, deleteRegistration), deleteDatabaseFiles, dbDir, dbShared)
            .put(McpKeys.MESSAGE, "PREVIEW: this would dissociate infobase '" + id.resolvedName //$NON-NLS-1$
                + MSG_FROM_PROJECT + id.projectName + "'" //$NON-NLS-1$
                + (deleteRegistration
                    ? " AND deregister it from the EDT infobases list" //$NON-NLS-1$
                    : " (EDT infobases list entry kept)") //$NON-NLS-1$
                + databasePreviewNote(deleteDatabaseFiles, dbDir, dbShared)
                + ". Re-call with confirm=true to apply.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Builds the tool-result JSON for the partial-success case where the infobase was dissociated but
     * could NOT be deregistered from the EDT list. The database files are reported as KEPT (the safe
     * choice when deregistration failed). Read-only — the dissociation has already happened at the
     * call site.
     *
     * <p>The keep REASON is the one {@link DatabaseFileOutcome#prospectiveDatabaseFilesKept} already established,
     * and only when that has nothing to say does the deregistration failure name itself. This
     * branch is reached AFTER the shared-database check has run, so answering
     * {@code deregistrationFailed} unconditionally overwrote a MEASURED co-ownership: a database
     * this very call had found shared with another project came back as
     * "remove the directory manually if intended", and the preview of the same input said
     * {@code shared}. Preview and confirm must not disagree about a fact neither of them changed.
     *
     * @param id the resolved infobase identity
     * @param db the on-disk outcome cluster as measured BEFORE the deletion step (never deleted:
     *     this branch returns before it)
     * @param e what {@code IInfobaseManager.delete} raised
     * @return the serialized partial-success payload
     */
    static String buildDeregisterFailedResult(IbIdentity id, DbFileOutcome db, Exception e)
    {
        return buildDeregisterFailedResult(id, db, e, null);
    }

    static String buildDeregisterFailedResult(IbIdentity id, DbFileOutcome db, Exception e,
            InfobaseReference registration)
    {
        String measured = prospectiveDatabaseFilesKept(db.deleteDatabaseFiles, db.dbDir, db.dbShared);
        boolean deregistrationIsTheReason = measured == null;
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_DELETED)
            .put(McpKeys.PROJECT, id.projectName)
            .put(McpKeys.APPLICATION_ID, id.resolvedId)
            .put(KEY_INFOBASE_NAME, id.resolvedName)
            .put(KEY_DELETE_REGISTRATION, false)
            .put(KEY_DATABASE_FILES_DELETED, false)
            .put(KEY_DATABASE_FILES_KEPT,
                deregistrationIsTheReason ? KEPT_DEREGISTRATION_FAILED : measured)
            .put(McpKeys.MESSAGE, "Infobase '" + id.resolvedName //$NON-NLS-1$
                + "' was dissociated from project '" + id.projectName //$NON-NLS-1$
                + "' but could not be deregistered from the EDT list: " //$NON-NLS-1$
                + e.getClass().getSimpleName()
                + ". Inspect the launcher and secure storage, then retry delete_infobase with registrationId and exact infobaseName; database files were kept." //$NON-NLS-1$
                + deregisterFailedDatabaseNote(db, deregistrationIsTheReason));
        if (registration != null)
        {
            result.put(KEY_REGISTRATION_ID, registration.getUuid().toString())
                .put(KEY_INFOBASE_NAME, registration.getName());
        }
        return result.toJson();
    }

    /**
     * The database sentence of {@link #buildDeregisterFailedResult}: it says the same thing as the
     * declared keep reason, so the prose cannot tell the user to delete a directory the
     * machine-readable field says belongs to another project (or says does not exist).
     *
     * @param db the measured on-disk outcome cluster
     * @param deregistrationIsTheReason whether the deregistration failure is what kept the files
     * @return the sentence to append, possibly empty
     */
    static String deregisterFailedDatabaseNote(DbFileOutcome db,
            boolean deregistrationIsTheReason)
    {
        if (!db.deleteDatabaseFiles)
        {
            return ""; //$NON-NLS-1$
        }
        if (deregistrationIsTheReason)
        {
            return " The database files on disk were KEPT (deregistration failed); " //$NON-NLS-1$
                + "remove the directory manually if intended."; //$NON-NLS-1$
        }
        // A measured reason: the SAME sentence the completed deletion would have produced, so the
        // two paths cannot describe one unchanged fact differently.
        return databaseResultNote(db);
    }

    /**
     * Builds the final success tool-result JSON, carrying the confirmed removed launcher UUID.
     * Read-only — all mutations
     * (dissociate / deregister / file deletion) have already happened at the call site.
     */
    static String buildDeleteSuccessResult(IbIdentity id, boolean deleteRegistration, UUID registrationId,
            DbFileOutcome db)
    {
        ToolResult result = applyDatabaseFilesOutcome(ToolResult.success()
            .put(McpKeys.ACTION, VAL_DELETED)
            .put(McpKeys.PROJECT, id.projectName)
            .put(McpKeys.APPLICATION_ID, id.resolvedId)
            .put(KEY_INFOBASE_NAME, id.resolvedName)
            .put(KEY_DELETE_REGISTRATION, deleteRegistration), db);
        if (deleteRegistration && registrationId != null)
        {
            result.put(KEY_REGISTRATION_ID, registrationId.toString());
        }
        return result.put(McpKeys.MESSAGE, "Infobase '" + id.resolvedName //$NON-NLS-1$
                + "' removed from project '" + id.projectName + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (deleteRegistration ? " and deregistered from the EDT infobases list." //$NON-NLS-1$
                    : " (EDT infobases list entry kept).") //$NON-NLS-1$
                + databaseResultNote(db))
            .toJson();
    }
}
