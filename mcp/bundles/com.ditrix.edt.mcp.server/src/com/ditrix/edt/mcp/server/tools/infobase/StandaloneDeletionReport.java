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
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_APPLICATION_KIND;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_CONFIRMATION_REQUIRED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DELETE_REGISTRATION;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_INFOBASE_NAME;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.VAL_DELETED;

import java.nio.file.Path;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.ApplicationRemovalCheck.ReadBack;
import com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.DbFileOutcome;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionReport.IbIdentity;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;

/** Reports the outcome of server removal and optional registry cleanup. */
final class StandaloneDeletionReport
{
    private StandaloneDeletionReport()
    {
    }

    /**
     * Builds the confirm-preview payload for a standalone-server deletion (pure string
     * building — no side effects). Returns {@code null} when {@code confirm} is true, so
     * the caller proceeds to the real deletion.
     *
     * @return the preview JSON payload, or {@code null} when {@code confirm} is true
     */
    static String buildStandaloneServerPreview(boolean confirm, IbIdentity id,
        boolean deleteRegistration, boolean deleteDatabaseFiles, Path dbDir,
        SharedDatabase dbShared)
    {
        if (confirm)
        {
            return null;
        }
        return applyProspectiveDatabaseFilesKept(ToolResult.success()
            .put(McpKeys.ACTION, "preview") //$NON-NLS-1$
            .put(KEY_CONFIRMATION_REQUIRED, true)
            .put(KEY_APPLICATION_KIND, "standaloneServer") //$NON-NLS-1$
            .put(McpKeys.PROJECT, id.projectName)
            .put(McpKeys.APPLICATION_ID, id.resolvedId)
            .put(KEY_INFOBASE_NAME, id.resolvedName)
            .put(KEY_DELETE_REGISTRATION, deleteRegistration), deleteDatabaseFiles, dbDir, dbShared)
            .put(McpKeys.MESSAGE, "PREVIEW: this would delete standalone server '" + id.resolvedName //$NON-NLS-1$
                + "' (stop it, remove the WST server and its server config folder)" //$NON-NLS-1$
                + (deleteRegistration ? " AND clean its infobases.yaml registry entry" //$NON-NLS-1$
                    : " (infobases.yaml entry kept)") //$NON-NLS-1$
                + databasePreviewNote(deleteDatabaseFiles, dbDir, dbShared)
                + " for project '" + id.projectName //$NON-NLS-1$
                + "'. This is irreversible. Re-call with confirm=true to apply.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Builds the success payload for a completed standalone-server deletion (pure string
     * building — no side effects).
     *
     * @return the success JSON payload
     */
    static String buildDeletedResult(IbIdentity id, boolean deleteRegistration, DbFileOutcome db,
        StandaloneServerSupport.RegistryCleanup cleanup, ReadBack removed)
    {
        return applyDatabaseFilesOutcome(ToolResult.success()
            .put(McpKeys.ACTION, VAL_DELETED)
            .put(KEY_APPLICATION_KIND, "standaloneServer") //$NON-NLS-1$
            .put(McpKeys.PROJECT, id.projectName)
            .put(McpKeys.APPLICATION_ID, id.resolvedId)
            .put(KEY_INFOBASE_NAME, id.resolvedName)
            .put(KEY_DELETE_REGISTRATION, deleteRegistration), db)
            .put(McpKeys.MESSAGE, "Standalone server '" + id.resolvedName //$NON-NLS-1$
                + "' deleted from project '" + id.projectName //$NON-NLS-1$
                + "' (server stopped, WST server and its server config folder removed)" //$NON-NLS-1$
                + (deleteRegistration ? registryNote(cleanup)
                    : " (infobases.yaml registry entry kept).") //$NON-NLS-1$
                + databaseResultNote(db)
                + readBackNote(removed))
            .toJson();
    }

    /**
     * The tail naming what the post-deletion read-back established. An {@link ReadBack#UNREADABLE}
     * read-back gets its own sentence: it is not a confirmation, and it is not evidence that the
     * application is still there either.
     */
    static String readBackNote(ReadBack readBack)
    {
        switch (readBack)
        {
            case STILL_LISTED:
                return " NOTE: it may still appear in get_applications briefly."; //$NON-NLS-1$
            case UNREADABLE:
                return " NOTE: the removal could not be CONFIRMED — the application list could not " //$NON-NLS-1$
                    + "be read back (see the EDT log). The deletion itself reported success; check " //$NON-NLS-1$
                    + "with get_applications."; //$NON-NLS-1$
            default:
                return ""; //$NON-NLS-1$
        }
    }

    /** Human-readable note describing the infobases.yaml cleanup outcome (deleteRegistration=true). */
    static String registryNote(StandaloneServerSupport.RegistryCleanup cleanup)
    {
        switch (cleanup)
        {
            case REMOVED:
                return " and its infobases.yaml registry entry cleaned."; //$NON-NLS-1$
            case NOT_PRESENT:
                return " (no stale infobases.yaml registry entry to clean)."; //$NON-NLS-1$
            default:
                return "; the infobases.yaml entry could not be cleaned now (cosmetic — it self-heals " //$NON-NLS-1$
                    + "on the next EDT restart)."; //$NON-NLS-1$
        }
    }
}
