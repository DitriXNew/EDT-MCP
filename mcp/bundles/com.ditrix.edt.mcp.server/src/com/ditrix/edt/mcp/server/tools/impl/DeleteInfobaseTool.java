/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_DELETE_FAILED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_DEREGISTRATION_FAILED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_NOT_REQUESTED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_NO_DIRECTORY;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_SHARED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_UNKNOWN;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_APPLICATION_KIND;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_CONFIRMATION_REQUIRED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DATABASE_FILES_DELETED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DATABASE_FILES_KEPT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DELETE_REGISTRATION;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_INFOBASE_NAME;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_REGISTRATION_ID;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion;

/**
 * Removes a FILE infobase association from a configuration project and, optionally,
 * deletes the infobase from the global EDT infobases list.
 *
 * <p>Destructive: guarded by a confirm-preview (mirroring {@link DeleteProjectTool}).
 * A bare call (confirm omitted / false) reports what would be removed WITHOUT changing
 * anything; only {@code confirm=true} performs the removal.
 *
 * <p>This is the inverse of {@link CreateInfobaseTool} and is the cleanup step for
 * the create-infobase e2e round-trip.
 */
public class DeleteInfobaseTool implements IMcpTool
{
    /** MCP tool name. */
    public static final String NAME = "delete_infobase"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Remove a project's infobase or its standalone-server registration, optionally deleting the " //$NON-NLS-1$
            + "database files. DESTRUCTIVE and IRREVERSIBLE. Two-phase: call once WITHOUT confirm to " //$NON-NLS-1$
            + "preview, then again with confirm=true to apply. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('delete_infobase')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT configuration project the infobase is bound to (required).", true) //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application ID from get_applications. Either applicationId or infobaseName " //$NON-NLS-1$
                + "is required.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_NAME,
                "Display name of the infobase to remove. Either applicationId or infobaseName " //$NON-NLS-1$
                + "is required.") //$NON-NLS-1$
            .stringProperty(KEY_REGISTRATION_ID,
                "Explicit GLOBAL launcher-entry UUID returned by create_infobase. Requires exact infobaseName, " //$NON-NLS-1$
                + "deleteRegistration=true, deleteDatabaseFiles=false and no applicationId. Clears credentials " //$NON-NLS-1$
                + "before removal; never selects a registration by name alone. Repeat this same UUID on confirm.") //$NON-NLS-1$
            .booleanProperty(KEY_DELETE_REGISTRATION,
                "true = also deregister the infobase from the global EDT infobases list " //$NON-NLS-1$
                + "(equivalent to 'Delete' in the Infobases view); default true.") //$NON-NLS-1$
            .booleanProperty("deleteDatabaseFiles", //$NON-NLS-1$
                "true = ALSO delete the infobase database files/directory from disk (the 1Cv8.1CD " //$NON-NLS-1$
                + "directory) — IRREVERSIBLE. Default false = keep the database files on disk (the " //$NON-NLS-1$
                + "registration is removed but the data stays). Works for both a file infobase and a " //$NON-NLS-1$
                + "standalone server (deletes the served database directory).") //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "true = perform the removal; default false = preview only (no change).") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "Either 'preview' (nothing changed) or 'deleted' (removed).") //$NON-NLS-1$
            .booleanProperty(KEY_CONFIRMATION_REQUIRED,
                "true on a preview (no change made); absent/false once deleted.") //$NON-NLS-1$
            .stringProperty(KEY_APPLICATION_KIND,
                "'infobase' or 'standaloneServer' — the kind of application removed (standalone-server " //$NON-NLS-1$
                + "deletions only).") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "Name of the configuration project.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID, "Application ID that was removed.") //$NON-NLS-1$
            .stringProperty(KEY_REGISTRATION_ID, "Exact global launcher UUID selected for preview/removal.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_NAME, "Display name of the removed infobase.") //$NON-NLS-1$
            .booleanProperty(KEY_DELETE_REGISTRATION,
                "Whether the EDT registry entry was (or would be) removed: the global infobases-list " //$NON-NLS-1$
                + "entry for a file infobase, or the infobases.yaml registry entry for a standalone " //$NON-NLS-1$
                + "server.") //$NON-NLS-1$
            .booleanProperty(KEY_DATABASE_FILES_DELETED,
                "Whether the database files on disk were actually deleted (only when " //$NON-NLS-1$
                + "deleteDatabaseFiles=true; false otherwise or if the directory could not be removed).") //$NON-NLS-1$
            .enumProperty(KEY_DATABASE_FILES_KEPT,
                "WHY the database files were kept; absent exactly when they were (or, on a " //$NON-NLS-1$
                    + "preview, would be) deleted. 'notRequested' = deleteDatabaseFiles was not " //$NON-NLS-1$
                    + "asked for. 'noDirectory' = no on-disk database directory could be resolved. " //$NON-NLS-1$
                    + "'shared' = another workspace project was FOUND using the same database. " //$NON-NLS-1$
                    + "'unknown' = the shared-infobase check did not conclude, so co-ownership was " //$NON-NLS-1$
                    + "never measured - do NOT read it as 'shared'; the next call re-runs the " //$NON-NLS-1$
                    + "check. 'deleteFailed' = the removal did not leave the directory gone: it " //$NON-NLS-1$
                    + "was refused (a filesystem root, or no 1Cv8.1CD - which is also how a " //$NON-NLS-1$
                    + "directory that was already gone looks) or the delete itself failed " //$NON-NLS-1$
                    + "(locked) - check the EDT log and remove it manually if it is still there. " //$NON-NLS-1$
                    + "'deregistrationFailed' = deregistration failed, so the deletion was " //$NON-NLS-1$
                    + "deliberately not attempted, AND no earlier reason applied - a measured " //$NON-NLS-1$
                    + "'shared'/'unknown'/'noDirectory' still wins, so confirm never contradicts " //$NON-NLS-1$
                    + "the preview. The last two arise only on a deletion, never on a preview.", //$NON-NLS-1$
                KEPT_NOT_REQUESTED, KEPT_NO_DIRECTORY, KEPT_SHARED, KEPT_UNKNOWN, KEPT_DELETE_FAILED,
                KEPT_DEREGISTRATION_FAILED)
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public boolean connectsToInfobase()
    {
        // Stopping a standalone server / dissociating an infobase reaches the
        // application/infobase connection layer (issue #270).
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return InfobaseDeletion.execute(params);
    }
}
