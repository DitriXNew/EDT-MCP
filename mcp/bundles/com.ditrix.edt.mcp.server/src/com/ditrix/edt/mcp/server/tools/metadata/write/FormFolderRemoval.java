/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.FormFolderCleanup;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Identifies the owned form folder and reports its asynchronous removal. */
public final class FormFolderRemoval
{
    private FormFolderRemoval()
    {
    }

    /**
     * Internal result member: the project-relative resource folder of a deleted form, whose removal
     * {@link #awaitDiskExport} reports; always stripped there.
     */
    public static final String KEY_FORM_FOLDER = "formFolderToRemove"; //$NON-NLS-1$

    /** Internal result member: that folder's {@link FolderRemoval}, absent when there was nothing to remove. */
    public static final String KEY_FORM_FOLDER_REMOVAL = "formFolderRemoval"; //$NON-NLS-1$

    /** Preview item key: true when EDT's export of the confirmed delete removes the detached object's {@code file}. */
    static final String KEY_DELETED_FROM_DISK = "deletedFromDisk"; //$NON-NLS-1$

    /** Outcome of an orphan-resource cleanup - never conflate "not found" with "removed". */
    public enum ResourceCleanup
    {
        /** The resource existed and was deleted. */
        REMOVED,
        /** No resource at the resolved path (nothing was removed). */
        NOT_FOUND,
        /** The path could not be resolved or the delete attempt failed. */
        FAILED,
        /** Still there because a form of that name was created again after the delete: it is that form's. */
        KEPT,
        /** The removal job had not finished when the call answered; it still runs in the background. */
        SCHEDULED
    }

    /** The message fragment describing the form-folder cleanup outcome (leading space included). */
    static String folderCleanupMessage(ResourceCleanup cleanup)
    {
        return ' ' + resourceCleanupMessage(cleanup, "The form resource folder"); //$NON-NLS-1$
    }

    /** "{@code subject} was removed from disk." and its NOT_FOUND / FAILED counterparts. */
    static String resourceCleanupMessage(ResourceCleanup cleanup, String subject)
    {
        switch (cleanup)
        {
        case REMOVED:
            return subject + " was removed from disk."; //$NON-NLS-1$
        case NOT_FOUND:
            return subject + " was not found on disk (nothing was removed)."; //$NON-NLS-1$
        case KEPT:
            return subject + " was kept: a form of the same name was created again after the delete."; //$NON-NLS-1$
        case SCHEDULED:
            return subject + " is still being removed in the background - re-check it shortly."; //$NON-NLS-1$
        case FAILED:
        default:
            return subject + " could not be removed - check it manually."; //$NON-NLS-1$
        }
    }

    /**
     * Deletes one workspace resource through the workspace API, best effort: the model delete already
     * committed, so a failure is logged and reported, never thrown. A missing resource is
     * {@link ResourceCleanup#NOT_FOUND}, never claimed as removed.
     *
     * @param resource the file or folder to delete
     * @return the outcome
     */
    public static ResourceCleanup removeResource(IResource resource)
    {
        try
        {
            if (!resource.exists())
            {
                return ResourceCleanup.NOT_FOUND;
            }
            // force: also when out of sync with disk; a folder goes with its contents.
            resource.delete(true, new NullProgressMonitor());
            return ResourceCleanup.REMOVED;
        }
        catch (Exception e)
        {
            Log.error("Failed to remove " + resource.getFullPath() //$NON-NLS-1$
                + " (the model delete already succeeded; remove it manually if it persists).", e); //$NON-NLS-1$
            return ResourceCleanup.FAILED;
        }
    }

    /**
     * The project-relative resource folder of a deleted owned form
     * ({@code src/<TypeDir>/<Owner>/Forms/<FormName>/}, containing {@code Form.form} and any sub-files),
     * built from the RESOLVED owner / form names (the names the model actually carries), NOT the
     * user-typed FQN segments: the model lookup is case-insensitive while the workspace path is
     * case-sensitive, so a case-variant FQN would otherwise miss the real folder and leave the orphan
     * behind. Only the EXACT {@code Forms/<FormName>} folder is ever targeted, never the parent
     * {@code Forms/} directory (which may hold sibling forms) or the owner folder. An unresolvable path
     * is logged, and the folder is then left in place.
     *
     * @param ownerType the owner metadata TYPE token (English or Russian, as supplied)
     * @param resolvedOwnerName the owner object Name AS RESOLVED on the model
     * @param resolvedFormName the form Name AS RESOLVED on the model
     * @return the folder path, or {@code null} when it cannot be resolved
     */
    static String formResourceFolderPathOrLog(String ownerType, String resolvedOwnerName,
        String resolvedFormName)
    {
        String folderRel = formResourceFolderPath(ownerType, resolvedOwnerName, resolvedFormName);
        if (folderRel == null)
        {
            Log.error("Could not resolve the form resource folder for " + ownerType + "." //$NON-NLS-1$ //$NON-NLS-2$
                + resolvedOwnerName + ".Form." + resolvedFormName + "; leaving any on-disk Forms/" //$NON-NLS-1$ //$NON-NLS-2$
                + resolvedFormName + " folder in place.", null); //$NON-NLS-1$
        }
        return folderRel;
    }

    /**
     * A scheduled folder removal, as it travels from the UI thread to {@link #awaitDiskExport}: the
     * removal job's family, and what the folder's disk path names - its owner's FQN and the form name -
     * so that a form created again at that same path can be told from the deleted one's leftovers.
     */
    public static final class FolderRemoval
    {
        private static final String KEY_FAMILY = "family"; //$NON-NLS-1$
        private static final String OWNER_FQN = "ownerFqn"; //$NON-NLS-1$
        private static final String FORM_NAME = "formName"; //$NON-NLS-1$

        public final String family;
        /** The owner's top-object FQN, {@code null} when it could not be named. */
        public final String ownerFqn;
        public final String formName;

        public FolderRemoval(String family, String ownerFqn, String formName)
        {
            this.family = family;
            this.ownerFqn = ownerFqn;
            this.formName = formName;
        }

        public JsonObject toJson()
        {
            JsonObject json = new JsonObject();
            json.addProperty(KEY_FAMILY, family);
            json.addProperty(OWNER_FQN, ownerFqn);
            json.addProperty(FORM_NAME, formName);
            return json;
        }

        private static boolean isPrimitive(JsonElement element)
        {
            return element != null && element.isJsonPrimitive();
        }

        /** The removal a result member carries, or {@code null} when the member is absent or malformed. */
        public static FolderRemoval fromJson(JsonElement element)
        {
            if (element == null || !element.isJsonObject())
            {
                return null;
            }
            JsonObject json = element.getAsJsonObject();
            JsonElement family = json.get(KEY_FAMILY);
            JsonElement owner = json.get(OWNER_FQN);
            JsonElement name = json.get(FORM_NAME);
            if (!isPrimitive(family) || !isPrimitive(name) || !validOwner(owner))
            {
                return null;
            }
            return new FolderRemoval(family.getAsString(),
                owner == null || owner.isJsonNull() ? null : owner.getAsString(), name.getAsString());
        }

        private static boolean validOwner(JsonElement owner)
        {
            return owner == null || owner.isJsonNull() || owner.isJsonPrimitive();
        }
    }

    /**
     * States the outcome of a form delete's folder removal (see {@link #performFormObjectDelete}) in the
     * result's message, and strips the internal members. Any other result - an error, another kind of
     * delete - is returned unchanged, byte for byte.
     *
     * @param projectName the project the delete ran in
     * @param result the tool's own result
     * @param cleanup waits for the removal and reports it
     * @return the result without the internal folder members, its message completed
     */
    public static String reportFormFolderRemoval(String projectName, String result, FormFolderCleanup cleanup)
    {
        return reportFormFolderRemoval(projectName, result, cleanup, Job.getJobManager().currentRule() == null);
    }

    static String reportFormFolderRemoval(String projectName, String result, FormFolderCleanup cleanup,
        boolean mayJoin)
    {
        if (result == null || !result.contains(KEY_FORM_FOLDER))
        {
            return result;
        }
        JsonObject object;
        try
        {
            object = JsonParser.parseString(result).getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            Log.error("delete_metadata: could not read the form-delete result to report its " //$NON-NLS-1$
                + "resource folder", e); //$NON-NLS-1$
            return result;
        }
        JsonElement folder = object.remove(KEY_FORM_FOLDER);
        if (folder == null)
        {
            return result;
        }
        FolderRemoval removal = FolderRemoval.fromJson(object.remove(KEY_FORM_FOLDER_REMOVAL));
        ResourceCleanup outcome = folder.isJsonPrimitive()
            ? cleanup.await(projectName, folder.getAsString(), removal, mayJoin) : ResourceCleanup.FAILED;
        String message = DeleteExportReport.resultString(object, McpKeys.MESSAGE);
        object.addProperty(McpKeys.MESSAGE, (message == null ? "" : message) + folderCleanupMessage(outcome)); //$NON-NLS-1$
        return GsonProvider.toJson(object);
    }

    /**
     * The project-relative resource folder of an owned form
     * ({@code src/<TypeDir>/<Owner>/Forms/<FormName>}), built from the RESOLVED owner / form names via
     * the shared {@link MetadataPathResolver} mapping (same disk layout create_metadata writes), or
     * {@code null} when the type token is unknown. Pure; package-visible for tests.
     */
    public static String formResourceFolderPath(String ownerType, String resolvedOwnerName,
        String resolvedFormName)
    {
        return MetadataPathResolver.resolveFormFolderPath(
            FormMemberAddress.formPathOf(ownerType, resolvedOwnerName, resolvedFormName));
    }
}
