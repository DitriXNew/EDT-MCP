/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.FORM_CHECK_ATTRIBUTE;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.FORM_CHECK_COLUMN;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.FORM_CHECK_FILES;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.FORM_CHECK_TABLE_PATH;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.KEY_DETACHED;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.KEY_FILE;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.KEY_FILE_REMOVAL;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_ITEMS;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.DetachedFileState;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.RegistrationState;

/** Checks detached resources and the form files that referenced them after EDT export. */
final class DetachedFormFiles
{
    private static final String ITS_FILE = "Its file "; //$NON-NLS-1$


    private final DeleteFiles service;
    private final boolean drainEstablished;

    DetachedFormFiles(DeleteFiles service, boolean drainEstablished)
    {
        this.service = service;
        this.drainEstablished = drainEstablished;
    }

    /**
     * Observes, after the export barrier, each detached object's file a confirmed form-attribute delete
     * named: EDT's own save deletes it. Gone is {@link DetachedFileState#REMOVED}; still there or
     * unobservable makes the result partial ({@code persisted=false}). Nothing is deleted here.
     *
     * @return whether the result carried a detached object at all
     */
    boolean observe(String projectName, JsonObject result, JsonElement check)
    {
        boolean seen = false;
        boolean confirmed = true;
        StringBuilder notes = new StringBuilder();
        for (JsonElement element : itemsOf(result))
        {
            if (!element.isJsonObject() || !element.getAsJsonObject().has(KEY_DETACHED))
            {
                continue;
            }
            seen = true;
            confirmed &= checkDetachedFile(projectName, element.getAsJsonObject(), notes);
        }
        if (!seen)
        {
            return false;
        }
        if (drainEstablished)
        {
            confirmed &= checkFormFiles(projectName, check, notes);
        }
        String message = DeleteExportReport.resultString(result, McpKeys.MESSAGE);
        result.addProperty(McpKeys.MESSAGE, (message == null ? "" : message) + notes); //$NON-NLS-1$
        if (!confirmed)
        {
            DeleteExportReport.markNotPersisted(result, ""); //$NON-NLS-1$
        }
        return true;
    }

    private static JsonArray itemsOf(JsonObject result)
    {
        JsonElement items = result.get(KEY_ITEMS);
        return items != null && items.isJsonArray() ? items.getAsJsonArray() : new JsonArray();
    }

    private boolean checkDetachedFile(String projectName, JsonObject item, StringBuilder notes)
    {
        String path = DeleteExportReport.resultString(item, KEY_FILE);
        if (path == null)
        {
            // Unresolved before the delete: already UNVERIFIED and noted in the message.
            return false;
        }
        Boolean present = service.fileOnDisk(projectName, path);
        DetachedFileState state;
        if (present == null)
        {
            state = DetachedFileState.UNVERIFIED;
        }
        else
        {
            state = Boolean.TRUE.equals(present) ? DetachedFileState.STILL_PRESENT : DetachedFileState.REMOVED;
        }
        item.addProperty(KEY_FILE_REMOVAL, state.name());
        notes.append(' ').append(detachedFileMessage(state, path, drainEstablished));
        // An absent file proves EDT deleted it, not that the form write finished too.
        return state == DetachedFileState.REMOVED && drainEstablished;
    }

    private boolean checkFormFiles(String projectName, JsonElement check, StringBuilder notes)
    {
        JsonObject formCheck = check != null && check.isJsonObject() ? check.getAsJsonObject() : null;
        boolean confirmed = true;
        // EDT writes each form file and deletes the detached file as separate exports; a failed form
        // write drains too and would leave the old form naming a missing file.
        List<String> formFiles = new ArrayList<>();
        JsonElement listed = formCheck == null ? null : formCheck.get(FORM_CHECK_FILES);
        if (listed != null && listed.isJsonArray())
        {
            listed.getAsJsonArray().forEach(file -> formFiles.add(file.getAsString()));
        }
        if (formFiles.isEmpty())
        {
            confirmed = false;
            notes.append(" The form's Form.form could not be resolved, so it is not confirmed free of the " //$NON-NLS-1$
                + "deleted attribute; re-check it before relying on it."); //$NON-NLS-1$
        }
        for (String formFile : formFiles)
        {
            confirmed &= checkFormFile(projectName, formFile, formCheck, notes);
        }
        return confirmed;
    }

    private boolean checkFormFile(String projectName, String formFile, JsonObject formCheck, StringBuilder notes)
    {
        if (formFile.isEmpty())
        {
            notes.append(" The base form's Form.form could not be resolved, so it is not confirmed free " //$NON-NLS-1$
                + "of the deleted attribute; re-check it before relying on it."); //$NON-NLS-1$
            return false;
        }
        RegistrationState formState = FormAttributeRegistration.formAttributeState(service.formBytes(projectName, formFile),
            DeleteExportReport.resultString(formCheck, FORM_CHECK_ATTRIBUTE), DeleteExportReport.resultString(formCheck, FORM_CHECK_COLUMN),
            DeleteExportReport.resultString(formCheck, FORM_CHECK_TABLE_PATH));
        if (formState != RegistrationState.ABSENT)
        {
            notes.append(" Form.form ").append(formFile).append(formState == RegistrationState.PRESENT //$NON-NLS-1$
                ? " still declares the deleted attribute after EDT's export; EDT may have failed " //$NON-NLS-1$
                    + "to write it - check the EDT log and re-check before relying on it." //$NON-NLS-1$
                : " could not be read after EDT's export, so it is not confirmed free of the " //$NON-NLS-1$
                    + "deleted attribute; re-check it before relying on it."); //$NON-NLS-1$
            return false;
        }
        return true;
    }

    /** What the observation saw for one detached file, as one sentence. */
    private static String detachedFileMessage(DetachedFileState state, String path, boolean drainEstablished)
    {
        switch (state)
        {
        case REMOVED:
            return ITS_FILE + path + (drainEstablished ? " is not on disk after EDT's export." //$NON-NLS-1$
                : " is not on disk, but EDT's export was not observed to finish; re-check the form before relying on it."); //$NON-NLS-1$
        case STILL_PRESENT:
            return ITS_FILE + path + (drainEstablished
                ? " is still on disk after EDT's export finished; remove it or re-check before relying on it." //$NON-NLS-1$
                : " is still on disk and EDT's export was not observed to finish; re-check it before relying on it."); //$NON-NLS-1$
        case UNVERIFIED:
        default:
            return ITS_FILE + path + " could not be checked on disk; re-check it before relying on it."; //$NON-NLS-1$
        }
    }
}
