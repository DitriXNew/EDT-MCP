/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.Map;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.RegistrationState;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Submits the container export and verifies the post-delete registration after the barrier. */
public final class DeleteRegistration
{
    private final DeleteMetadataService service;

    DeleteRegistration(DeleteMetadataService service)
    {
        this.service = service;
    }

    /**
     * Queues the export of the container the delete just emptied - the SUBMIT half of "submit, then
     * wait".
     * <p>
     * The export barrier this tool inherits only WAITS. A wait is ordered with an export only when
     * the same call put that export in the queue: {@code create_metadata} and the four specialized
     * delete branches call {@code forceExportToDisk} and only then let the barrier run, so by the
     * time they answer, nothing of THEIRS is still queued. (Which is all a drained queue ever
     * proves - the platform logs a per-file write failure and completes the computation anyway, so
     * "drained" never means "the bytes are right".) This branch left the scheduling to EDT's
     * md-refactoring, and the barrier's probe of the export segment could therefore answer "quiet"
     * truthfully and uselessly - observed on run 31728870176: the object's own {@code .mdo} already
     * gone, {@code Configuration.mdo} not yet rewritten, and no barrier-failure marker in the log.
     * Submitting here restores the ordering by construction instead of by timing luck.
     * <p>
     * Two things it deliberately does NOT do, because the platform cannot be asked for them:
     * <ul>
     * <li>the deleted object's OWN {@code .mdo} (or its removal) is not resubmitted - EDT builds a
     * save task by looking the FQN up in the transaction, so an FQN that no longer resolves yields
     * no task at all. That file stays scheduled by the refactoring alone;</li>
     * <li>the cascade's other files - referring objects cleaned in this project, and any dependent
     * extension - are not submitted either. Naming them would mean re-exporting an unbounded set
     * inside one deadline, and a false REFUSAL on a healthy delete costs more than a miss. That
     * boundary is issue #408's, and the tool reporting what it actually wrote is the maintainer's
     * call, not something to be inferred here.
     * </ul>
     * A refusal or a {@link RuntimeException} never becomes a failed delete - the model change
     * already happened, and answering "delete failed" would be a worse lie than answering late. It
     * is REPORTED instead: the caller is told which file may lag, and the log carries the reason.
     * That is also why the submission is wrapped here rather than left to the caller's catch block:
     * an exception thrown on the way to queueing an export says nothing about whether the delete
     * succeeded. An {@link Error} is deliberately NOT caught and reaches the caller's handler - a
     * JVM-level failure is not a fact about this export.
     *
     * @param project the project owning the container
     * @param containerFqn the container's top-object FQN, or {@code null} when it could not be named
     * @return whether the platform accepted an export task for the container
     */
    boolean submitContainerExport(IProject project, String containerFqn)
    {
        if (containerFqn == null || containerFqn.isEmpty())
        {
            Log.info("delete_metadata: the deleted node's container could not be named, so " //$NON-NLS-1$
                + "no .mdo export was queued for it; the export barrier can only report what the " //$NON-NLS-1$
                + "refactoring queued on its own"); //$NON-NLS-1$
            return false;
        }
        try
        {
            if (service.exportSubmitter.submit(project, containerFqn))
            {
                return true;
            }
            Log.info("delete_metadata: the platform accepted no .mdo export task for '" //$NON-NLS-1$
                + containerFqn + "' after the delete; the export barrier can only report what the " //$NON-NLS-1$
                + "refactoring queued on its own"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            Log.error("delete_metadata: queueing the .mdo export of '" + containerFqn //$NON-NLS-1$
                + "' after the delete threw", e); //$NON-NLS-1$
        }
        return false;
    }

    /**
     * Verifies the forced delete's on-disk half only after the shared export barrier has run. A clean
     * result is returned byte-for-byte unchanged: the temporary registering-file fields are removed.
     * A stale or unreadable registration remains a successful executed MODEL change, but gains
     * {@code persisted=false} and retains the exact file/container so clients can treat it as partial.
     * A form-attribute delete's detached files are observed here instead ({@link #observeDetachedFiles}).
     */
    String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            return DeleteExportReport.batch(result, drainEstablished);
        }
        JsonObject object;
        try
        {
            object = JsonParser.parseString(result).getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            Log.error("delete_metadata: could not read the forced-delete result for " //$NON-NLS-1$
                + "on-disk verification", e); //$NON-NLS-1$
            return result;
        }
        // Internal: always stripped here, so it never reaches the caller.
        JsonElement formCheck = object.remove(FormDeleteResult.KEY_FORM_CHECK);
        JsonElement registrationTarget = object.remove(KEY_REGISTRATION_TARGET);
        boolean executed = DeleteMetadataService.VAL_EXECUTED.equals(DeleteExportReport.resultString(object, McpKeys.ACTION));
        if (executed && new DetachedFormFiles(service.deleteFiles, drainEstablished).observe(
            JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME), object, formCheck))
        {
            return GsonProvider.toJson(object);
        }
        if (!executed || !requiresRegistrationCheck(object))
        {
            return registrationTarget == null ? result : GsonProvider.toJson(object);
        }
        return verifyRegistration(params, object, registrationTarget, drainEstablished);
    }

    private static boolean requiresRegistrationCheck(JsonObject object)
    {
        boolean forced = object.has("forced") && object.get("forced").getAsBoolean(); //$NON-NLS-1$ //$NON-NLS-2$
        return (forced || com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS) && object.has(DeleteMetadataService.KEY_REGISTERING_CONTAINER);
    }

    private String verifyRegistration(Map<String, String> params, JsonObject object, JsonElement registrationTarget,
        boolean drainEstablished)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (!drainEstablished && com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS)
        {
            return WriteExportBarrier.notConfirmedAfterMutation(projectName, BuildUtils.DiskExportState.UNOBSERVABLE);
        }
        String targetFqn = registrationTarget != null && registrationTarget.isJsonPrimitive()
            ? registrationTarget.getAsString() : DeleteExportReport.resultString(object, "fqn"); //$NON-NLS-1$
        String registeringFile = DeleteExportReport.resultString(object, DeleteMetadataService.KEY_REGISTERING_FILE);
        String registeringContainer = DeleteExportReport.resultString(object, DeleteMetadataService.KEY_REGISTERING_CONTAINER);
        RegistrationState state = registeringFile == null ? RegistrationState.UNVERIFIABLE
            : service.registrationVerifier.verify(projectName, registeringFile, registeringContainer, targetFqn);
        if (state != RegistrationState.ABSENT && com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS)
        {
            String error = retryRegistration(projectName, registeringFile, registeringContainer, targetFqn);
            if (error != null) return error;
            state = RegistrationState.ABSENT;
        }
        return DeleteExportReport.registration(object, projectName, targetFqn, registeringContainer, registeringFile, state);
    }

    private String retryRegistration(String projectName, String registeringFile, String registeringContainer,
        String targetFqn)
    {
        // A drained queue does not prove the root's bytes; retry its native export once, off SWT/BM.
        var context = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        if (registeringFile != null && context.exists() && submitContainerExport(context.project(), registeringContainer))
        {
            BuildUtils.DiskExportState retry = service.waitForRegistrationRetry(context.project());
            if (retry != BuildUtils.DiskExportState.DRAINED)
            {
                return WriteExportBarrier.notConfirmedAfterMutation(projectName, retry);
            }
            if (service.registrationVerifier.verify(projectName, registeringFile, registeringContainer, targetFqn)
                == RegistrationState.ABSENT)
            {
                return null;
            }
        }
        return ToolResult.errorAfterMutation("The node was deleted from the model, but '" + registeringFile
            + "' still registers it or could not be read. Use resync_to_disk and inspect the file "
            + "before retrying or committing.").put(DeleteMetadataService.KEY_REGISTERING_FILE, registeringFile)
            .put(DeleteMetadataService.KEY_REGISTERING_CONTAINER, registeringContainer).toJson();
    }

    /** Resolves the registering container's project-relative {@code .mdo} path. */
    public static String registeringFilePath(String containerFqn)
    {
        if ("Configuration".equals(containerFqn)) //$NON-NLS-1$
        {
            return "src/Configuration/Configuration.mdo"; //$NON-NLS-1$
        }
        String referencedPath = ReferencedTopObjects.mdoPath(containerFqn);
        return referencedPath != null ? referencedPath : MetadataPathResolver.resolveTopObjectMdoPath(containerFqn);
    }

    /** Reads and structurally checks one registering {@code .mdo}. */
    static RegistrationState verifyRegistrationOnDisk(String projectName,
        String registeringFile, String registeringContainer, String targetFqn)
    {
        return RegistrationState.valueOf(MetadataRegistration.verify(projectName, registeringFile,
            registeringContainer, targetFqn).name());
    }

    /**
     * Internal result member: the canonical address the forced-delete registration check compares when it
     * differs from the echoed {@code fqn}; always stripped in {@link #refreshAfterExportAwait}.
     */
    static final String KEY_REGISTRATION_TARGET = "registrationTarget"; //$NON-NLS-1$
}
