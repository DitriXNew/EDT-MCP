/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.BoundedRule;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectReleaseWaiter;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/**
 * Tool to remove an EDT project from the workspace, optionally deleting its
 * files from disk.
 *
 * <p>Destructive: guarded by a confirm-preview (mirroring
 * {@link DeleteMetadataTool}). A bare call
 * resolves the project and reports what would be removed WITHOUT changing
 * anything; only {@code confirm:true} performs the deletion.
 *
 * <p>It is the inverse of {@link ImportConfigurationFromXmlTool} (which creates a
 * project) and the cleanup step for an import round-trip.
 */
public class DeleteProjectTool implements IMcpTool
{
    public static final String NAME = "delete_project"; //$NON-NLS-1$

    /** Input/output param: whether the project's disk files are deleted too. */
    private static final String KEY_DELETE_CONTENT = "deleteContent"; //$NON-NLS-1$

    /** Explicit opt-in to erasing a project folder outside the workspace. */
    private static final String KEY_DELETE_EXTERNAL_CONTENT = "deleteExternalContent"; //$NON-NLS-1$

    /** Bound on asynchronous EDT context release after the Eclipse resource is deleted. */
    static final long RELEASE_TIMEOUT_MS = 30_000L;

    /** How long the name stays held for a release that outlived {@link #RELEASE_TIMEOUT_MS}. */
    static final long LATE_RELEASE_MS = 10 * 60_000L;

    /** How long one check of a late release waits. */
    private static final long RELEASE_POLL_MS = 1_000L;

    /** Bound on the wait for the workspace root rule after consent (#1352). */
    static final long RULE_WAIT_MS = 30_000L;

    /** How long a confirmed deletion may stay unstarted: the rule wait plus the wait for a free job worker. */
    static final long JOB_BUDGET_MS = 4 * RULE_WAIT_MS;

    private static final String STARTED = "The deletion started: from here it cannot be cancelled."; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Remove an EDT project from the workspace, optionally with its sources on disk. DESTRUCTIVE " //$NON-NLS-1$
            + "and IRREVERSIBLE. Two-phase: call once WITHOUT confirm to preview, then again with " //$NON-NLS-1$
            + "confirm=true to apply. To erase a folder OUTSIDE the workspace, also pass " //$NON-NLS-1$
            + "deleteExternalContent=true; otherwise use deleteContent=false to keep the files. " //$NON-NLS-1$
            + "An unfinished deletion returns a jobId - poll get_job_status, do not repeat it. " //$NON-NLS-1$
            + "Parameters and examples: get_tool_guide('delete_project')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return OperationJob.waitProperty(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Name of the EDT project to remove from the workspace.", true) //$NON-NLS-1$
            .booleanProperty(KEY_DELETE_CONTENT,
                "true = also delete the project's files from disk; default false = only unregister " //$NON-NLS-1$
                + "the project from the workspace (files stay on disk).") //$NON-NLS-1$
            .booleanProperty(KEY_DELETE_EXTERNAL_CONTENT,
                "Required with deleteContent=true for a folder outside the workspace; default false. " //$NON-NLS-1$
                + "Ignored when files are kept or the folder is inside the workspace.") //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "true = perform the removal; default false = preview only (what would be removed, " //$NON-NLS-1$
                + "no change).")) //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return OperationJob.jobProperties(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded. On a running job (status, jobId) true " //$NON-NLS-1$ //$NON-NLS-2$
                + "means only that the deletion was accepted.", true) //$NON-NLS-1$
            .stringProperty(McpKeys.ACTION, "Either 'preview' (nothing changed) or 'deleted' (removed).") //$NON-NLS-1$
            .booleanProperty("confirmationRequired", //$NON-NLS-1$
                "true on a preview (no change made); absent/false once deleted.") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "Name of the targeted project.") //$NON-NLS-1$
            .booleanProperty(KEY_DELETE_CONTENT, "Whether disk files were (or would be) deleted too.") //$NON-NLS-1$
            .stringProperty("state", "EDT context release: released, releasing, or unverified; absent on preview.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.")) //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        boolean deleteContent = JsonUtils.extractBooleanArgument(params, KEY_DELETE_CONTENT, false);
        boolean deleteExternalContent = JsonUtils.extractBooleanArgument(params, KEY_DELETE_EXTERNAL_CONTENT, false);
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        Integer waitSeconds = OperationJob.readWaitSeconds(params);
        if (waitSeconds == null)
        {
            return OperationJob.waitSecondsError(params);
        }

        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        String creating = CreateProjectTool.creationRefusal(projectName);
        if (creating != null)
        {
            return creating;
        }
        IProject project = ctx.project();
        BackgroundJobs jobs = BackgroundJobs.shared();
        String held = confirm ? OperationJob.busyRefusal(jobs, call(projectName, deleteContent)) : null;
        if (held != null)
        {
            return held;
        }

        // The folder the consent prompt names: a project moved since then is not deleted.
        IPath confirmed = project.getLocation();
        return executeForProject(project, deleteContent, deleteExternalContent, confirm,
            preview -> DestructiveConsentGate.getInstance().requireConsent(NAME, preview),
            () -> runJob(jobs, projectName, deleteContent, waitSeconds.intValue(), steps -> deleteWithReleaseWait(project,
                deleteContent, () -> deleteProjectResources(project, deleteContent, deleteExternalContent,
                    gate(steps), confirmed), steps)));
    }

    /**
     * Runs the confirmed deletion as a job holding the project (#1080): the consent and the path checks are done, and
     * the job commits under the workspace rule right before the project is deleted.
     */
    static String runJob(BackgroundJobs jobs, String projectName, boolean deleteContent, int waitSeconds,
        OperationJob.Work deletion)
    {
        return OperationJob.run(jobs, call(projectName, deleteContent), waitSeconds, deletion);
    }

    /** What the answers say about the job of a confirmed deletion, and what it holds. */
    static OperationJob.Call call(String projectName, boolean deleteContent)
    {
        return new OperationJob.Call(NAME, "the deletion of project '" + projectName + "'", //$NON-NLS-1$ //$NON-NLS-2$
            "Check list_projects before calling again: with deleteContent=true part of the files may be gone. Until " //$NON-NLS-1$
                + "then do not create or import a project with this name.", JOB_BUDGET_MS, //$NON-NLS-1$
            OperationJob.Hold.project(ProjectUse.DELETE, projectName),
            Map.of(McpKeys.PROJECT, projectName, KEY_DELETE_CONTENT, deleteContent));
    }

    /** The bound of the rule wait, closed by a cancellation too; the job commits when the gate admits the deletion. */
    static WriteStartGate gate(OperationJob.Steps steps)
    {
        BoundedJob.Deadline ruleWait = new BoundedJob.Deadline(RULE_WAIT_MS);
        return WriteStartGate.of(() -> steps.cancelled() || ruleWait.remainingMs() == 0L,
            () -> ruleWait.admit() && steps.commit(STARTED), RULE_WAIT_MS);
    }

    /** The same guard/preview/consent sequence in production and headless regression tests. */
    static String executeForProject(IProject project, boolean deleteContent, boolean deleteExternalContent,
        boolean confirm, Function<ConsentPreview, DestructiveConsentGate.ConsentDecision> consent,
        Supplier<String> deletion)
    {
        String projectName = project.getName();
        String refusal = contentDeletionRefusal(project, deleteContent, deleteExternalContent);
        if (refusal != null)
        {
            return refusal;
        }

        // Confirm-preview gate (mirrors delete_metadata): a bare call
        // resolves the project and reports what would be removed WITHOUT changing anything; only
        // confirm=true performs the removal. The project is confirmed to exist above, so the
        // preview is trustworthy.
        // The agent's preview names no folder; the IDE consent dialog shows it to the person who decides.
        String contentNote = deleteContent ? contentLocationNote(project, false) : ""; //$NON-NLS-1$
        String consentNote = deleteContent ? contentLocationNote(project, true) : ""; //$NON-NLS-1$
        if (!confirm)
        {
            return ToolResult.success()
                .put(McpKeys.ACTION, "preview") //$NON-NLS-1$
                .put("confirmationRequired", true) //$NON-NLS-1$
                .put(McpKeys.PROJECT, projectName)
                .put(KEY_DELETE_CONTENT, deleteContent)
                .put(McpKeys.MESSAGE, "PREVIEW: this would remove project '" + projectName //$NON-NLS-1$
                    + "' from the workspace" //$NON-NLS-1$
                    + (deleteContent ? " AND delete its files from disk (IRREVERSIBLE)" : " (files kept on disk)") //$NON-NLS-1$ //$NON-NLS-2$
                    + (contentNote.isEmpty() ? "" : ". " + contentNote) //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Re-call with confirm=true to apply it.") //$NON-NLS-1$
                .toJson();
        }

        // The final consent check before deletion. A refusal leaves the project untouched.
        // The external-content guard already passed independently of the consent mode.
        // After consent, the release listener is armed before the deletion.
        String consentSubtitle;
        if (deleteContent)
        {
            consentSubtitle = "This removes project '" + projectName //$NON-NLS-1$
                + "' from the workspace AND deletes its files from disk (irreversible)." //$NON-NLS-1$
                + (consentNote.isEmpty() ? "" : " " + consentNote + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        else
        {
            consentSubtitle = "This removes project '" + projectName //$NON-NLS-1$
                + "' from the workspace (files kept on disk)."; //$NON-NLS-1$
        }
        ConsentPreview preview = new ConsentPreview(
            "Delete project", //$NON-NLS-1$
            consentSubtitle,
            1, java.util.Collections.singletonList(projectName));
        DestructiveConsentGate.ConsentDecision consentDecision =
            consent.apply(preview);
        if (consentDecision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(consentDecision, NAME)).toJson();
        }

        // Consent may have waited while the project location or a symlink changed.
        refusal = contentDeletionRefusal(project, deleteContent, deleteExternalContent);
        return refusal != null ? refusal : deletion.get();
    }

    private static String deleteWithReleaseWait(IProject project, boolean deleteContent, IProjectDeleter deleter,
        OperationJob.Steps steps)
    {
        String projectName = project.getName();
        return deleteProject(project, projectName, deleteContent,
            () -> {
                ProjectReleaseWaiter waiter = LifecycleWaiter.prepareForRelease(project, projectName);
                return waiter == null ? null : new IReleaseWait()
                {
                    @Override
                    public boolean await(long timeoutMs)
                    {
                        steps.reached("The project is deleted; waiting for EDT to release its context."); //$NON-NLS-1$
                        boolean released = waiter.await(timeoutMs);
                        if (!released)
                        {
                            awaitLateRelease(projectName, LATE_RELEASE_MS, () -> releasedNow(project, projectName));
                        }
                        return released;
                    }

                    @Override
                    public void cleanup()
                    {
                        waiter.cleanup();
                    }
                };
            }, deleter);
    }

    /**
     * Goes on waiting for a release that outlived the answer, in a job of this operation: the project's name stays held
     * until EDT has released it, or for {@code timeoutMs} when it never does.
     */
    static void awaitLateRelease(String projectName, long timeoutMs, BooleanSupplier released)
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Job wait = Job.createSystem(NAME + ": wait for the release of " + projectName, (ICoreRunnable)monitor -> { //$NON-NLS-1$
            boolean over = false;
            while (!over && !monitor.isCanceled() && System.nanoTime() < deadline)
            {
                over = released.getAsBoolean() || Thread.currentThread().isInterrupted();
            }
        });
        try
        {
            McpJobs.schedule(wait);
        }
        catch (RuntimeException e) // NOSONAR the project is deleted already: the answer must not turn into a failure
        {
            Log.warning(NAME + ": could not wait for the late release of a project", e); //$NON-NLS-1$
        }
    }

    private static boolean releasedNow(IProject project, String projectName)
    {
        ProjectReleaseWaiter waiter = LifecycleWaiter.prepareForRelease(project, projectName);
        return waiter == null || waiter.await(RELEASE_POLL_MS);
    }

    /** Returns an error before preview, consent or mutation; no consent mode can bypass it. */
    static String contentDeletionRefusal(IProject project, boolean deleteContent, boolean deleteExternalContent)
    {
        if (!deleteContent)
        {
            return null;
        }
        IPath location = project.getLocation();
        if (location == null)
        {
            return ToolResult.error("Cannot determine the folder of project '" + project.getName() //$NON-NLS-1$
                + "'; nothing was deleted. Use deleteContent=false to unregister it and keep its files, " //$NON-NLS-1$
                + "or restore its local location before deleting content.").toJson(); //$NON-NLS-1$
        }
        Path folder = location.toFile().toPath().toAbsolutePath().normalize();
        boolean inside;
        try
        {
            IPath root = project.getWorkspace().getRoot().getLocation();
            if (root == null)
            {
                throw new IOException("workspace location is unknown"); //$NON-NLS-1$
            }
            inside = WorkspacePaths.isWithinWorkspace(folder, root.toFile().toPath());
        }
        catch (IOException | RuntimeException e)
        {
            return ToolResult.error("Cannot verify the real project/workspace locations for the folder of project '" //$NON-NLS-1$
                + project.getName() + "'" //$NON-NLS-1$
                + "; nothing was deleted. Use deleteContent=false to unregister the project and keep its files, " //$NON-NLS-1$
                + "or restore accessible local locations before deleting content.").toJson(); //$NON-NLS-1$
        }
        if (inside || deleteExternalContent)
        {
            return null;
        }
        boolean hasGit = Files.exists(folder.resolve(".git"), LinkOption.NOFOLLOW_LINKS); //$NON-NLS-1$
        return ToolResult.error("Refusing deleteContent=true: the folder of project '" + project.getName() //$NON-NLS-1$
            + "' lies OUTSIDE the workspace. Deletion would erase the entire folder and all its files" //$NON-NLS-1$
            + (hasGit ? ", including .git (the Git checkout metadata)" : "") //$NON-NLS-1$ //$NON-NLS-2$
            + ", irreversibly. Nothing was deleted. Use deleteContent=false to only unregister the project " //$NON-NLS-1$
            + "and keep its files, or explicitly pass deleteExternalContent=true to allow content deletion " //$NON-NLS-1$
            + "(preview first, then confirm=true).").toJson(); //$NON-NLS-1$
    }

    /**
     * Describes the folder a content delete would erase and warns whenever it is not the project's
     * default place ({@code <workspace>/<name>}): a project imported from a git clone
     * ({@code import_existing_project}) or created at a custom location keeps its files there, and
     * {@code deleteContent=true} would wipe that whole folder.
     *
     * @param project the project about to be deleted
     * @param nameFolder whether to spell the folder (the IDE consent dialog) or name it by its project (an answer)
     * @return a sentence without a trailing period, or an empty string when the location is unknown
     */
    static String contentLocationNote(IProject project, boolean nameFolder)
    {
        IPath location = project.getLocation();
        if (location == null)
        {
            return ""; //$NON-NLS-1$
        }
        Path folder = location.toFile().toPath().toAbsolutePath().normalize();
        IPath workspaceLocation = project.getWorkspace() == null ? null
            : project.getWorkspace().getRoot().getLocation();
        boolean nonDefault = workspaceLocation == null || !workspaceLocation.append(project.getName()).equals(location);
        boolean outsideWorkspace = true;
        if (workspaceLocation != null)
        {
            try
            {
                outsideWorkspace = !WorkspacePaths.isWithinWorkspace(folder, workspaceLocation.toFile().toPath());
            }
            catch (IOException | RuntimeException e)
            {
                // A content delete with an unresolvable location was already refused by the strict guard.
            }
        }
        return contentLocationNote(nameFolder ? folder.toString() : "of project '" + project.getName() + "'", //$NON-NLS-1$ //$NON-NLS-2$
            nonDefault || outsideWorkspace, outsideWorkspace,
            Files.exists(folder.resolve(".git"), LinkOption.NOFOLLOW_LINKS)); //$NON-NLS-1$
    }

    /**
     * @param folder the folder that would be erased, as the text after "The folder"
     * @param nonDefault whether it is not the project's default workspace folder
     * @param outsideWorkspace whether it lies outside the workspace folder
     * @param hasGit whether it holds a {@code .git}
     * @return the sentence (no trailing period) added to the preview and consent text
     */
    static String contentLocationNote(String folder, boolean nonDefault, boolean outsideWorkspace, boolean hasGit)
    {
        StringBuilder note = new StringBuilder("The folder ").append(folder).append(" will be erased"); //$NON-NLS-1$ //$NON-NLS-2$
        if (nonDefault)
        {
            note.append(". It is NOT the project's default workspace folder") //$NON-NLS-1$
                .append(outsideWorkspace ? " but lies OUTSIDE the workspace (for example a git clone)" : "") //$NON-NLS-1$ //$NON-NLS-2$
                .append(hasGit ? " and contains .git" : "") //$NON-NLS-1$ //$NON-NLS-2$
                .append(": everything in it is lost, so use deleteContent=false to only unregister the project"); //$NON-NLS-1$
        }
        else if (hasGit)
        {
            note.append(". It contains .git"); //$NON-NLS-1$
        }
        return note.toString();
    }

    /**
     * Deletes the project under the workspace root rule. The gate bounds the wait for the rule (#1352): a gate that
     * closes before {@code project.delete} is entered answers that nothing was deleted, and the deletion never starts
     * later; once entered, every failure reaches {@link #deleteProject}'s outcome.
     *
     * @param confirmed the project folder the consent named; a content deletion of any other folder is refused
     * @return the ordinary safety refusal, or {@code null} once the resource deletion completed
     */
    static String deleteProjectResources(IProject project, boolean deleteContent, boolean deleteExternalContent,
        WriteStartGate gate, IPath confirmed) throws Exception
    {
        IWorkspace workspace = project.getWorkspace();
        ISchedulingRule rule = workspace.getRoot();
        String[] refusal = {null};
        // Deletion releases Eclipse's tree lock internally; exclude other writers and defer notifications.
        ICoreRunnable deletion = monitor -> {
            // A move may have completed while we waited for the rule. Observe its current location here.
            refusal[0] = contentDeletionRefusal(project, deleteContent, deleteExternalContent);
            if (refusal[0] == null && deleteContent && !project.getLocation().equals(confirmed))
            {
                refusal[0] = ToolResult.error("The folder of project '" + project.getName() //$NON-NLS-1$
                    + "' changed after its deletion was confirmed. Nothing was deleted. Preview and confirm the " //$NON-NLS-1$
                    + "deletion again.").toJson(); //$NON-NLS-1$
            }
            if (refusal[0] == null && gate.enter())
            {
                project.delete(deleteContent, true, monitor);
            }
        };
        BoundedRule.run(workspace, rule, gate, deletion);
        if (refusal[0] != null || gate.entered())
        {
            return refusal[0];
        }
        gate.giveUp();
        if (gate.expiredBeforeEntry())
        {
            return gate.refusal(NAME, "the workspace root", rule); //$NON-NLS-1$
        }
        return ToolResult.error(NAME + " was interrupted before the deletion started. Nothing was deleted. " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
    }

    /** The platform mutation and its pre-armed release wait, shared with headless tests. */
    static String deleteProject(IProject project, String projectName, boolean deleteContent,
        Supplier<IReleaseWait> prepare, IProjectDeleter deleter)
    {
        IReleaseWait waiter;
        try
        {
            waiter = prepare.get();
        }
        catch (Exception e)
        {
            String message = "Failed to prepare EDT context release verification for project '" + projectName //$NON-NLS-1$
                + "': " + e.getMessage() + ". Nothing was deleted; retry delete_project when lifecycle " //$NON-NLS-1$ //$NON-NLS-2$
                + "services are available."; //$NON-NLS-1$
            Log.warning(message);
            return ToolResult.error(message).toJson();
        }
        try
        {
            Log.info("Delete project: name=" + projectName //$NON-NLS-1$
                + ", deleteContent=" + deleteContent); //$NON-NLS-1$
            String refusal = deleter.delete();
            if (refusal != null)
            {
                return refusal;
            }
            boolean released = waiter != null && waiter.await(RELEASE_TIMEOUT_MS);
            return deleteOutcome(projectName, deleteContent, released, waiter != null);
        }
        catch (Exception e)
        {
            Log.error("Error deleting project: " + projectName, e); //$NON-NLS-1$
            String message = "Failed to delete project '" + projectName //$NON-NLS-1$
                + "': " + e.getMessage(); //$NON-NLS-1$
            // Derive the strongest honest answer from the workspace. Absence proves the delete
            // landed; presence cannot prove that Eclipse did not remove part of the project first.
            return (!project.exists() ? ToolResult.errorAfterMutation(message)
                : ToolResult.errorWithUnknownMutationOutcome(message)).toJson();
        }
        finally
        {
            if (waiter != null)
            {
                waiter.cleanup();
            }
        }
    }

    /** Reports resource deletion separately from the platform's asynchronous context release. */
    static String deleteOutcome(String projectName, boolean deleteContent, boolean released, boolean verifiable)
    {
        String state;
        String message;
        if (verifiable && released)
        {
            state = "released"; //$NON-NLS-1$
            message = "Project '" + projectName + "' removed from the workspace" //$NON-NLS-1$ //$NON-NLS-2$
                + (deleteContent ? " (files deleted from disk)." : " (files kept on disk).") //$NON-NLS-1$ //$NON-NLS-2$
                + " EDT has released its project context."; //$NON-NLS-1$
        }
        else
        {
            state = verifiable ? "releasing" : "unverified"; //$NON-NLS-1$ //$NON-NLS-2$
            message = "Project '" + projectName + "' files were " + (deleteContent ? "deleted" : "kept") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + " and the project is gone from the workspace, but " //$NON-NLS-1$
                + (verifiable ? "EDT is still releasing its project context after " //$NON-NLS-1$
                    + TimeUnit.MILLISECONDS.toSeconds(RELEASE_TIMEOUT_MS) + " s - it was not released yet. " //$NON-NLS-1$
                    : "EDT context release could not be verified because lifecycle services are unavailable. ") //$NON-NLS-1$
                + "Do not clean_project its base or create_project the same name yet: EDT may try to restart " //$NON-NLS-1$
                + "the deleted project and fail. list_projects shows workspace resources, so absence there " //$NON-NLS-1$
                + "does not prove context release. Let EDT finish its background work; if release cannot be " //$NON-NLS-1$
                + "verified, restart EDT before retrying."; //$NON-NLS-1$
            Log.warning(message);
        }
        return ToolResult.success()
            .put(McpKeys.ACTION, "deleted") //$NON-NLS-1$
            .put(McpKeys.PROJECT, projectName)
            .put(KEY_DELETE_CONTENT, deleteContent)
            .put("state", state) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, message)
            .toJson();
    }

    @FunctionalInterface
    interface IProjectDeleter
    {
        /** @return an ordinary pre-mutation refusal, or null after deletion */
        String delete() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    interface IReleaseWait
    {
        boolean await(long timeoutMs);

        void cleanup();
    }
}
