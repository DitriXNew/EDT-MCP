/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.Map;
import java.util.UUID;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionTarget.DeleteContext;
import com.ditrix.edt.mcp.server.utils.InfobaseRegistration;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;

/** Validates a deletion request before attempting to resolve any removable target. */
public final class InfobaseDeletion
{
    private InfobaseDeletion()
    {
    }

    /** Output key: confirmation-required flag (true on a preview). */
    public static final String KEY_CONFIRMATION_REQUIRED = "confirmationRequired"; //$NON-NLS-1$

    /** Output key: the kind of application removed. */
    public static final String KEY_APPLICATION_KIND = "applicationKind"; //$NON-NLS-1$

    /** Output key: whether the database files on disk were deleted. */
    public static final String KEY_DATABASE_FILES_DELETED = "databaseFilesDeleted"; //$NON-NLS-1$

    /**
     * Output key: the DECLARED reason the database files were (or, on a preview, would be) KEPT.
     *
     * <p>{@code databaseFilesDeleted=false} has six causes and only the prose told them apart, so
     * a programmatic client could not distinguish a MEASURED co-owner from a shared-infobase check
     * that never concluded — the one distinction #622 exists to keep.
     */
    public static final String KEY_DATABASE_FILES_KEPT = "databaseFilesKept"; //$NON-NLS-1$

    /** {@link #KEY_DATABASE_FILES_KEPT}: deleteDatabaseFiles was not requested. */
    public static final String KEPT_NOT_REQUESTED = "notRequested"; //$NON-NLS-1$

    /** {@link #KEY_DATABASE_FILES_KEPT}: no on-disk database directory could be resolved. */
    public static final String KEPT_NO_DIRECTORY = "noDirectory"; //$NON-NLS-1$

    /** {@link #KEY_DATABASE_FILES_KEPT}: another workspace project was FOUND using the same database. */
    public static final String KEPT_SHARED = "shared"; //$NON-NLS-1$

    /** {@link #KEY_DATABASE_FILES_KEPT}: the shared-infobase check did not conclude — nothing measured. */
    public static final String KEPT_UNKNOWN = "unknown"; //$NON-NLS-1$

    /** {@link #KEY_DATABASE_FILES_KEPT}: the removal ran or was refused and the directory is not gone. */
    public static final String KEPT_DELETE_FAILED = "deleteFailed"; //$NON-NLS-1$

    /**
     * {@link #KEY_DATABASE_FILES_KEPT}: deregistration failed, so the deletion was not attempted —
     * and nothing measured earlier already explained the keep. It is the LAST reason, never one
     * that overwrites a co-ownership answer the same call had already established.
     */
    public static final String KEPT_DEREGISTRATION_FAILED = "deregistrationFailed"; //$NON-NLS-1$

    /** Output value for {@link McpKeys#ACTION}: the infobase was removed. */
    static final String VAL_DELETED = "deleted"; //$NON-NLS-1$

    /** Output key: display name of the infobase. */
    public static final String KEY_INFOBASE_NAME = "infobaseName"; //$NON-NLS-1$

    /** Output key: whether the EDT registry entry was (or would be) removed. */
    public static final String KEY_DELETE_REGISTRATION = "deleteRegistration"; //$NON-NLS-1$
    public static final String KEY_REGISTRATION_ID = "registrationId"; //$NON-NLS-1$

    /** Consent-subtitle fragment appended when deleteDatabaseFiles=true (irreversible file deletion). */
    static final String CONSENT_DELETE_FILES_SUFFIX =
        " and may delete its database files from disk (irreversible)."; //$NON-NLS-1$

    /** Message fragment joining an infobase/server name to its owning project name. */
    static final String MSG_FROM_PROJECT = "' from project '"; //$NON-NLS-1$

    public static String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        String infobaseName = JsonUtils.extractStringArgument(params, KEY_INFOBASE_NAME);
        String registrationId = JsonUtils.extractStringArgument(params, KEY_REGISTRATION_ID);
        boolean deleteRegistration =
            JsonUtils.extractBooleanArgument(params, KEY_DELETE_REGISTRATION, true);
        boolean deleteDatabaseFiles =
            JsonUtils.extractBooleanArgument(params, "deleteDatabaseFiles", false); //$NON-NLS-1$
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$

        boolean hasId = applicationId != null && !applicationId.isEmpty();
        boolean hasName = infobaseName != null && !infobaseName.isEmpty();
        String registrationError = registrationArgumentError(registrationId, applicationId, infobaseName,
            deleteRegistration, deleteDatabaseFiles);
        if (registrationError != null)
        {
            return ToolResult.error(registrationError).toJson();
        }
        if (!hasId && !hasName)
        {
            return ToolResult.error("Either applicationId (from get_applications) or " //$NON-NLS-1$
                + "infobaseName is required.").toJson(); //$NON-NLS-1$
        }

        // Refuse only the transient BUILDING state.
        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        // --- Resolve project + services ---
        DeleteContext context = InfobaseDeletionTarget.resolveContext(projectName);
        if (context.error != null)
        {
            return context.error;
        }
        return new InfobaseRemoval().deleteInfobase(context, new InfobaseRemoval.DeleteRequest(projectName,
            applicationId, infobaseName, registrationId, deleteRegistration, deleteDatabaseFiles, confirm),
            () -> InfobaseRegistration.currentContext(context.project));
    }

    static String registrationArgumentError(String registrationId, String applicationId, String name,
            boolean deleteRegistration, boolean deleteDatabaseFiles)
    {
        if (registrationId == null || registrationId.isEmpty())
        {
            return null;
        }
        if ((applicationId != null && !applicationId.isEmpty()) || name == null || name.isBlank()
            || !deleteRegistration || deleteDatabaseFiles)
        {
            return "registrationId requires exact infobaseName, deleteRegistration=true, " //$NON-NLS-1$
                + "deleteDatabaseFiles=false and no applicationId. Use get_applications for project applications."; //$NON-NLS-1$
        }
        return validateRegistrationId(registrationId);
    }

    static String validateRegistrationId(String registrationId)
    {
        try
        {
            if (UUID.fromString(registrationId).toString().equalsIgnoreCase(registrationId))
            {
                return null;
            }
        }
        catch (IllegalArgumentException e)
        {
            // Do not echo arbitrary text supplied in a UUID field.
        }
        return "Invalid registrationId; use the full UUID returned by create_infobase or its rollback result."; //$NON-NLS-1$
    }
}
