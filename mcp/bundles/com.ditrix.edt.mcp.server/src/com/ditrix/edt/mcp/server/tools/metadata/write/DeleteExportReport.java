/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_PERSISTED;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_REGISTERING_CONTAINER;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_REGISTERING_FILE;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.VAL_EXECUTED;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRegistration.registeringFilePath;

import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.RegistrationState;

/** Reconciles batch and registration reports with the observed state of the exported files. */
final class DeleteExportReport
{

    private DeleteExportReport() {}

    static String batch(String result, boolean drainEstablished)
    {
        JsonObject batch = JsonParser.parseString(result).getAsJsonObject();
        if (VAL_EXECUTED.equals(resultString(batch, McpKeys.ACTION)))
        {
            batch.addProperty("persistenceState", //$NON-NLS-1$
                persistenceStateOf(batch.get("exportSubmitted").getAsBoolean(), drainEstablished)); //$NON-NLS-1$
        }
        return GsonProvider.toJson(batch);
    }

    /** The batch's {@code persistenceState}: whether its export was submitted and whether its drain was observed. */
    private static String persistenceStateOf(boolean exportSubmitted, boolean drainEstablished)
    {
        if (!exportSubmitted)
        {
            return "exportNotSubmitted"; //$NON-NLS-1$
        }
        return drainEstablished ? "exportDrainedBytesUnverified" : "exportUnobservable"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String registration(JsonObject object, String projectName, String targetFqn, String registeringContainer,
        String registeringFile, RegistrationState state)
    {
        if (state == RegistrationState.ABSENT)
        {
            if (com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                && "Configuration".equals(registeringContainer)) //$NON-NLS-1$
            {
                String directoryError = deletedDirectoryError(projectName, targetFqn);
                if (directoryError != null) return directoryError;
            }
            object.remove(KEY_REGISTERING_FILE);
            object.remove(KEY_REGISTERING_CONTAINER);
            return GsonProvider.toJson(object);
        }

        // The model change completed. Do not turn that fact into a failure; state only that its
        // registering file is not confirmed current.
        String subject = registeringContainer == null || registeringContainer.isEmpty()
            ? "the object that registers it" : "'" + registeringContainer + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String verificationLag;
        if (state == RegistrationState.PRESENT)
        {
            verificationLag = " The .mdo export of " + subject + " did not remove the deleted node from '" //$NON-NLS-1$ //$NON-NLS-2$
                + registeringFile + "', so that file still lists the deleted node; re-check it before " //$NON-NLS-1$
                + "relying on it."; //$NON-NLS-1$
        }
        else if (registeringFile != null)
        {
            verificationLag = " The .mdo export of " + subject + " could not be verified in '" //$NON-NLS-1$ //$NON-NLS-2$
                + registeringFile + "', so that file may still list the deleted node; re-check it " //$NON-NLS-1$
                + "before relying on it."; //$NON-NLS-1$
        }
        else
        {
            // submitContainerExport already emitted the established export-lag wording for this
            // unnameable file; persisted=false supplies the structured partial-result signal.
            verificationLag = ""; //$NON-NLS-1$
        }
        markNotPersisted(object, verificationLag);
        return GsonProvider.toJson(object);
    }

    /** Export completion includes cleanup, but a drained failed cleanup cannot prove removal. */
    private static String deletedDirectoryError(String projectName, String fqn)
    {
        if (fqn == null || fqn.split("\\.").length != 2) return null; //$NON-NLS-1$
        if (containedInConfiguration(fqn)) return null;
        String file = registeringFilePath(MetadataTypeUtils.toCanonicalEnglishFqn(fqn));
        var context = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        var location = file != null && context.exists() ? context.project().getFile(file).getLocation() : null;
        if (location != null && java.nio.file.Files.notExists(location.toFile().toPath().getParent())) return null;
        return ToolResult.errorAfterMutation("The object was deleted from the model, but removal of its directory "
            + "for '" + fqn + "' was not verified after disk export and cleanup. Inspect the directory and "
            + "get_project_errors before retrying or committing.").toJson();
    }

    private static boolean containedInConfiguration(String fqn)
    {
        String featureName = MetadataTypeUtils.getConfigReferenceName(fqn.substring(0, fqn.indexOf('.')));
        EStructuralFeature feature = featureName == null ? null
            : MdClassPackage.Literals.CONFIGURATION.getEStructuralFeature(featureName);
        // Contained configuration entries have no directory; their removal is verified in Configuration.mdo.
        return feature instanceof EReference && ((EReference)feature).isContainment();
    }

    /** The success clause a confirmed form-member delete ends its first sentence with. */
    static final String PERSISTED_CLAUSE = " and persisted to disk."; //$NON-NLS-1$

    /**
     * Marks a completed model change whose on-disk half is not confirmed: {@code persisted=false}, the
     * success clause withdrawn, and {@code lag} appended to the message.
     */
    static void markNotPersisted(JsonObject object, String lag)
    {
        object.addProperty(KEY_PERSISTED, false);
        String message = resultString(object, McpKeys.MESSAGE);
        object.addProperty(McpKeys.MESSAGE, (message == null ? "" //$NON-NLS-1$
            : message.replace(PERSISTED_CLAUSE, " in the model; its export to disk is not confirmed.")) + lag); //$NON-NLS-1$
    }

    static String preserveBatchOutcome(Map<String, String> params, String result, String completed)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS) && ToolResult.isErrorPayload(completed)
            && !ToolResult.isErrorPayload(result))
        {
            return batchExportFailure(result, completed);
        }
        return completed;
    }

    private static String batchExportFailure(String result, String completed)
    {
        JsonObject error = JsonParser.parseString(completed).getAsJsonObject();
        JsonObject original = JsonParser.parseString(result).getAsJsonObject();
        for (String key : List.of("atomic", "applied", "committed", "rollbackPerformed", "items", "remainingState",
            "safeRetry", "exportSubmitted"))
        {
            if (original.has(key))
            {
                error.add(key, original.get(key));
            }
        }
        error.addProperty("persistenceState", "unconfirmed");
        if (!error.has("failedOperation"))
        {
            String reason = error.has("reason") ? error.get("reason").getAsString() : "exportNotConfirmed";
            String message = error.has("error") ? error.get("error").getAsString() : "";
            error.add("failedOperation", GsonProvider.get().toJsonTree(
                MetadataDeleteBatch.failedOperation(-1, null, reason, message)));
        }
        return GsonProvider.toJson(error);
    }

    static String resultString(JsonObject result, String member)
    {
        JsonElement value = result.get(member);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }
}
