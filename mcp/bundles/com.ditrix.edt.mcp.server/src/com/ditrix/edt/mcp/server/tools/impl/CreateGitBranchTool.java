/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.jgit.api.CheckoutResult;
import org.eclipse.jgit.api.CreateBranchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.InvalidRefNameException;
import org.eclipse.jgit.api.errors.RefAlreadyExistsException;
import org.eclipse.jgit.api.errors.RefNotFoundException;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationSettings;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutNotes;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutJobs;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitJobAnswer;
import com.ditrix.edt.mcp.server.utils.git.GitModelGuard;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver;
import com.ditrix.edt.mcp.server.utils.git.GitRevisionResolver;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Creates a new local git branch, optionally checks it out, and optionally
 * attaches an EXISTING infobase (application) to the new branch's context
 * (issue #281 phase 2) - the non-UI sibling of EDT's own "New Branch" command.
 * <p>
 * Once the branch itself is created (the ONLY step that can fail the whole
 * call), an optional checkout failure or an optional binding failure is
 * reported as a warning in the result {@code message} rather than a total
 * failure - the branch genuinely exists either way, and reporting that
 * dishonestly as an error would leave the caller unsure whether to retry the
 * (idempotent-breaking) creation. {@code checkedOut} / the absence of
 * {@code bound} tell the caller exactly what did NOT happen.
 * <p>
 * NOT gated by the destructive-consent dialog: creating a local branch is
 * reversible (delete it, or simply never use it), and never opens or
 * authenticates against a 1C infobase, so it needs no infobase-connection
 * bookkeeping ({@link #connectsToInfobase()} stays the default {@code false}).
 * <p>
 * With {@code checkout=true} the branch is created in the call, and the checkout and the attach after it run as a
 * job ({@link GitCheckoutJobs}, #1080) that answers within {@code waitSeconds} or hands back its {@code jobId};
 * without a checkout the call stays synchronous.
 */
public class CreateGitBranchTool implements IMcpTool
{
    private static final String BRANCH = "Branch '"; //$NON-NLS-1$

    /** Joins the new branch's name and its start point in the answers. */
    private static final String WAS_CREATED_FROM = "' was created from '"; //$NON-NLS-1$

    /** MCP tool name. */
    public static final String NAME = "create_git_branch"; //$NON-NLS-1$

    /** Input param: the new branch's short name. */
    private static final String KEY_BRANCH = "branch"; //$NON-NLS-1$

    /** Input param: optional start point (branch/ref/commit); defaults to HEAD. */
    private static final String KEY_START_POINT = "startPoint"; //$NON-NLS-1$

    /** Input param: whether to check out the new branch immediately. */
    private static final String KEY_CHECKOUT = "checkout"; //$NON-NLS-1$

    /** Input param: attach this application to the new branch's context. */
    private static final String KEY_SET_DEFAULT = "setDefault"; //$NON-NLS-1$

    /** Output key: whether the branch was created (always true on a non-error result). */
    private static final String KEY_CREATED = "created"; //$NON-NLS-1$

    /** Output key: whether the branch ended up checked out. */
    private static final String KEY_CHECKED_OUT = "checkedOut"; //$NON-NLS-1$

    /** Output key: branch-infobase binding read-back, present only when applicationId was given. */
    private static final String KEY_BOUND = "bound"; //$NON-NLS-1$

    /** Read-back key: the infobase names bound to the context. */
    private static final String KEY_INFOBASES = "infobases"; //$NON-NLS-1$

    /** Read-back key: the context's default infobase name (may be {@code null}). */
    private static final String KEY_DEFAULT_INFOBASE = "defaultInfobase"; //$NON-NLS-1$

    /** Literal reported as {@link #KEY_START_POINT} when no explicit start point was given. */
    private static final String HEAD_LITERAL = "HEAD"; //$NON-NLS-1$

    /** Common prefix of every {@link #checkoutState} warning. */
    private static final String CHECKOUT_OF_NEW_BRANCH = "Checkout of the newly created branch '"; //$NON-NLS-1$

    /** Input param: the per-call wait for the checkout job. */
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** How a checkout of the new branch ended. */
    private enum CheckoutState
    {
        CHECKED_OUT, NOT_CHECKED_OUT,
        /** cancel_job or the job budget won before the checkout was scheduled. */
        ABANDONED,
        /** The lock wait was interrupted: nothing was scheduled, and nothing may follow (a cancel may have won). */
        INTERRUPTED_BEFORE_CHECKOUT
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Start isolated work on a new Git branch for an EDT project. With checkout, returns a jobId when " //$NON-NLS-1$
            + "not finished within waitSeconds; poll get_job_status, do not repeat the call. Parameters and " //$NON-NLS-1$
            + "examples: get_tool_guide('create_git_branch')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project whose git repository to branch (required).", true) //$NON-NLS-1$
            .stringProperty(KEY_BRANCH,
                "New branch's short name (required); must not already exist.", true) //$NON-NLS-1$
            .stringProperty(KEY_START_POINT,
                "Existing branch, ref, or commit to start the new branch from. Optional; defaults " //$NON-NLS-1$
                + "to the current HEAD.") //$NON-NLS-1$
            .booleanProperty(KEY_CHECKOUT,
                "Check out the new branch immediately after creating it (a background job, see " //$NON-NLS-1$
                + "waitSeconds). Default FALSE - the branch is created and the working tree STAYS " //$NON-NLS-1$
                + "on the current branch, so later edits land there unless you pass true.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Optional: application id from get_applications to attach to the new branch's " //$NON-NLS-1$
                + "context (the base is FOR this branch).") //$NON-NLS-1$
            .booleanProperty(KEY_SET_DEFAULT,
                "Only with applicationId: also make it the DEFAULT infobase for the new branch's " //$NON-NLS-1$
                + "context. Default false.") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "With checkout only: per-call wait, default 20, integer 0..45; expiry does not cancel the checkout", 0, //$NON-NLS-1$
                GitCheckoutJobs.MAX_WAIT_SECONDS)
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the branch was created", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_BRANCH, "The new branch's short name.") //$NON-NLS-1$
            .booleanProperty(KEY_CREATED, "Always true on a non-error result.") //$NON-NLS-1$
            .booleanProperty(KEY_CHECKED_OUT,
                "Whether the branch ended up checked out. False when checkout was not requested, " //$NON-NLS-1$
                + "or the new branch did not end up checked out (see message).") //$NON-NLS-1$
            .stringProperty(KEY_START_POINT, "The start point actually used ('HEAD' when none was given).") //$NON-NLS-1$
            .objectProperty(KEY_BOUND,
                "Branch-infobase binding read-back: {infobases: [...], defaultInfobase}. Present " //$NON-NLS-1$
                + "only when applicationId was given and the binding succeeded.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE,
                "Present only when checkout or the infobase binding did not fully succeed, or EDT had " //$NON-NLS-1$
                + "not finished loading the checked-out branch into a project's model within the wait: a " //$NON-NLS-1$
                + "short warning. The branch itself was still created (success stays true).") //$NON-NLS-1$
            .stringProperty(GitJobAnswer.KEY_JOB_ID,
                "The background job's id; while status is running, poll get_job_status with it.") //$NON-NLS-1$
            .stringProperty(GitJobAnswer.KEY_STATUS,
                "The job's status: running, done, failed or cancelled.") //$NON-NLS-1$
            .stringProperty(GitJobAnswer.KEY_NEXT_STEP,
                "Present while the job runs: the stage it reached and what to do next.") //$NON-NLS-1$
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
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            GitCheckoutJobs.DEFAULT_WAIT_SECONDS, GitCheckoutJobs.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                GitCheckoutJobs.DEFAULT_WAIT_SECONDS, GitCheckoutJobs.MAX_WAIT_SECONDS);
        }
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_BRANCH);
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String branch = JsonUtils.extractStringArgument(params, KEY_BRANCH);
        String startPoint = JsonUtils.extractStringArgument(params, KEY_START_POINT);
        boolean checkout = JsonUtils.extractBooleanArgument(params, KEY_CHECKOUT, false);
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        boolean setDefault = JsonUtils.extractBooleanArgument(params, KEY_SET_DEFAULT, false);

        GitRepositoryResolver.Resolution resolution = GitRepositoryResolver.resolve(projectName);
        if (!resolution.ok())
        {
            return resolution.errorJson();
        }

        try
        {
            return createBranch(resolution.project(), resolution.repository(), branch, startPoint,
                checkout ? waitSeconds : null, applicationId, setDefault);
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Log.error("create_git_branch: failed for project '" + projectName //$NON-NLS-1$
                + "', branch '" + branch + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.error("Failed to create branch: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        finally
        {
            resolution.closeIfOwned();
        }
    }

    /**
     * Package-visible for tests.
     *
     * @param checkoutWait the job wait when the new branch is to be checked out, {@code null} for no checkout
     */
    String createBranch(IProject project, Repository repo, String branch, String startPoint,
        Integer checkoutWait, String applicationId, boolean setDefault) throws Exception
    {
        // --- pre-check (before ANY mutation); a checkout waits for no active job of the project ---

        Set<String> rewritten = checkoutWait == null ? Set.of()
            : WorkTreeProjects.rewrittenWith(repo.getWorkTree(), project.getName());
        String refusal = preCheckRefusal(repo, branch, checkoutWait != null, rewritten);
        if (refusal != null)
        {
            return refusal;
        }

        boolean hasStartPoint = startPoint != null && !startPoint.isEmpty();
        Ref created;
        try
        {
            CreateBranchCommand cmd = branchCommand(repo, branch, startPoint);
            if (checkoutWait != null)
            {
                String modelRefusal = GitModelGuard.checkoutRefusal(NAME, project, repo.getWorkTree());
                if (modelRefusal != null)
                {
                    return modelRefusal;
                }
            }
            created = cmd.call();
        }
        catch (RefAlreadyExistsException e)
        {
            return ToolResult.error("Branch already exists: '" + branch + "'.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (RefNotFoundException e)
        {
            return ToolResult.error("startPoint not found: '" + (hasStartPoint ? startPoint : "(none)") //$NON-NLS-1$ //$NON-NLS-2$
                + "'. It must be an existing branch, tag, or commit.").toJson(); //$NON-NLS-1$
        }
        catch (InvalidRefNameException e)
        {
            return ToolResult.error("Invalid branch name: '" + branch + "': " + e.getMessage()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (GitAPIException e)
        {
            Log.error("create_git_branch: branchCreate failed for '" + branch + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.error("Failed to create branch '" + branch + "': " + e.getMessage()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // --- the branch now exists: everything below is reported honestly, never as a total failure ---

        String usedStartPoint = hasStartPoint ? startPoint : HEAD_LITERAL;
        // The binding goes on the ref JGit actually created (refs/heads/<name>), the key EDT reads.
        String createdRef = created != null ? created.getName() : BranchContexts.REFS_HEADS + branch;
        Created made = new Created(project, branch, usedStartPoint, createdRef, applicationId, setDefault);
        if (checkoutWait == null)
        {
            return finish(made, repo, false, new ArrayList<>());
        }
        return startCheckoutJob(made, rewritten, checkoutWait.intValue());
    }

    /** The command that creates the branch at {@code startPoint}, or at HEAD when none is given. */
    private static CreateBranchCommand branchCommand(Repository repo, String branch, String startPoint)
        throws IOException
    {
        CreateBranchCommand cmd = Git.wrap(repo).branchCreate().setName(branch);
        if (startPoint != null && !startPoint.isEmpty())
        {
            Ref local = GitRevisionResolver.localBranch(repo, startPoint);
            cmd.setStartPoint(local == null ? startPoint : local.getName());
        }
        return cmd;
    }

    /**
     * The refusal before any mutation, or {@code null}: an active job of the project when the branch is to be checked
     * out, or a branch of that name that already exists.
     */
    private static String preCheckRefusal(Repository repo, String branch, boolean checkout, Set<String> rewritten)
        throws IOException
    {
        if (checkout)
        {
            String busy = GitCheckoutJobs.activeJobRefusal(rewritten,
                reason -> GitCheckoutJobs.nothingChanged(NAME, reason));
            if (busy != null)
            {
                return busy;
            }
        }
        Ref existing = GitRevisionResolver.findBranchFirst(repo, branch);
        if (existing != null)
        {
            return ToolResult.error("Branch already exists: '" + branch + "' (resolves to '" //$NON-NLS-1$ //$NON-NLS-2$
                + existing.getName() + "'). Use switch_git_branch to check it out, or choose a " //$NON-NLS-1$
                + "different name.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** The branch this call created, and what the call does with it next. Package-visible for tests. */
    record Created(IProject project, String branch, String startPoint, String createdRef,
        String applicationId, boolean setDefault)
    {
        boolean attaches()
        {
            return applicationId != null && !applicationId.isEmpty();
        }
    }

    /** The attach after the optional checkout, and the answer: the same on the synchronous path and in the job. */
    private static String finish(Created made, Repository repo, boolean checkedOutNow, List<String> warnings)
    {
        boolean checkedOut = checkedOutNow;
        ToolResult ok = createdAnswer(made.branch(), made.startPoint());
        if (made.attaches())
        {
            bindApplication(made, ok, warnings);
            // The binding may wait for BranchBindingLock while another checkout moves the repository (#922).
            checkedOut = checkedOut && repo != null
                && stillCheckedOut(repo, made.branch(), "while this call attached the application", warnings); //$NON-NLS-1$
        }
        ok.put(KEY_CHECKED_OUT, checkedOut);

        if (!warnings.isEmpty())
        {
            ok.put(McpKeys.MESSAGE, String.join(" ", warnings)); //$NON-NLS-1$
        }
        return ok.toJson();
    }

    private static ToolResult createdAnswer(String branch, String startPoint)
    {
        return ToolResult.success()
            .put(KEY_BRANCH, branch)
            .put(KEY_CREATED, true)
            .put(KEY_START_POINT, startPoint);
    }

    /** Hands the checkout of the new branch, and the attach after it, to a job (#1080). */
    private static String startCheckoutJob(Created made, Set<String> rewritten, int waitSeconds)
    {
        String projectName = made.project().getName();
        GitCheckoutJobs.Call call = jobCall(projectName, made.branch(), made.startPoint(), made.applicationId());
        String notCheckedOut = notCheckedOutError(made.branch(), made.startPoint(), made.applicationId(),
            "the job budget ran out before its checkout was scheduled"); //$NON-NLS-1$
        return GitCheckoutJobs.run(GitCheckoutJobs.admission(call, notCheckedOut), call, rewritten,
            SwitchGitBranchTool.refreshingStage(made.branch()), waitSeconds,
            steps -> runJob(made, steps),
            reason -> notCheckedOutError(made.branch(), made.startPoint(), made.applicationId(),
                "its checkout job could not be queued: " + reason)); //$NON-NLS-1$
    }

    /** What the checkout job of a new branch says besides its answer. Package-visible for tests. */
    static GitCheckoutJobs.Call jobCall(String projectName, String branch, String startPoint, String applicationId)
    {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put(KEY_BRANCH, branch);
        identity.put(KEY_CREATED, Boolean.TRUE);
        identity.put(KEY_START_POINT, startPoint);
        return new GitCheckoutJobs.Call(NAME, projectName,
            BRANCH + branch + WAS_CREATED_FROM + startPoint + "'. Its checkout waits for the branch-binding " //$NON-NLS-1$
                + "lock (up to " + BranchBindingLock.WAIT_SECONDS + " s); until the checkout is scheduled the working " //$NON-NLS-1$ //$NON-NLS-2$
                + "tree is untouched.", //$NON-NLS-1$
            notCheckedOutError(branch, startPoint, applicationId,
                "its job was cancelled before its checkout was scheduled"), //$NON-NLS-1$
            BRANCH + branch + WAS_CREATED_FROM + startPoint + "', but the job checking it out is no longer " //$NON-NLS-1$
                + "available. " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " + GitCheckoutJobs.WHAT_TO_CHECK //$NON-NLS-1$ //$NON-NLS-2$
                + " The branch does NOT need to be created again.", //$NON-NLS-1$
            identity);
    }

    /**
     * The answer when the branch was created but its checkout never started: the creation committed, the
     * checkout and the attach did not happen. Package-visible for tests.
     */
    static String notCheckedOutError(String branch, String startPoint, String applicationId, String why)
    {
        boolean attaches = applicationId != null && !applicationId.isEmpty();
        return ToolResult.errorAfterMutation(BRANCH + branch + WAS_CREATED_FROM + startPoint + "', but " + why //$NON-NLS-1$
            + ". The branch is not checked out and the working tree was not touched" //$NON-NLS-1$
            + (attaches ? ", and application '" + applicationId + "' was not attached" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Check it out with switch_git_branch" //$NON-NLS-1$
            + (attaches ? " and attach the application with set_branch_infobase" : "") //$NON-NLS-1$ //$NON-NLS-2$
            + "; the branch does NOT need to be created again.") //$NON-NLS-1$
            .put(KEY_BRANCH, branch).put(KEY_CREATED, true).put(KEY_START_POINT, startPoint)
            .put(KEY_CHECKED_OUT, false).toJson();
    }

    private static String errorText(String errorJson)
    {
        com.google.gson.JsonElement error = com.google.gson.JsonParser.parseString(errorJson).getAsJsonObject()
            .get(ToolResult.KEY_ERROR);
        return error != null && error.isJsonPrimitive() ? error.getAsString() : errorJson;
    }

    /**
     * The job's answer once the attach may write a binding: a checkout that never ran left the job uncommitted, so it
     * commits here first and {@code cancel_job} cannot win during the write. Package-visible for tests.
     *
     * @return the answer, or {@code null} when {@code cancel_job} or the budget won (the registry has answered)
     */
    static String finishCommitted(boolean attaches, GitCheckoutJobs.Steps steps, String attaching,
        Supplier<String> finish)
    {
        if (attaches && !steps.beforeWrite(attaching))
        {
            return null;
        }
        return finish.get();
    }

    private static String attachingStage(Created made)
    {
        return "The checkout step ended; attaching application '" + made.applicationId() //$NON-NLS-1$
            + "' to branch '" + made.branch() + "' (it waits for the branch-binding lock up to " //$NON-NLS-1$ //$NON-NLS-2$
            + BranchBindingLock.WAIT_SECONDS + " s)."; //$NON-NLS-1$
    }

    /** The job's work: the repository is resolved again on the job's own thread and closed by it. */
    private static String runJob(Created made, GitCheckoutJobs.Steps steps)
    {
        List<String> warnings = new ArrayList<>();
        GitRepositoryResolver.Resolution resolution = GitRepositoryResolver.resolve(made.project().getName());
        if (!resolution.ok())
        {
            warnings.add(CHECKOUT_OF_NEW_BRANCH + made.branch() + "' was skipped: the repository could not " //$NON-NLS-1$
                + "be resolved again (" + errorText(resolution.errorJson()) //$NON-NLS-1$
                + "); check it out with switch_git_branch."); //$NON-NLS-1$
            return finishCommitted(made.attaches(), steps, attachingStage(made),
                () -> finish(made, null, false, warnings));
        }
        try
        {
            Repository repo = resolution.repository();
            GitCheckoutSupport.CheckoutOutcome outcome = GitCheckoutSupport.checkout(made.project(), repo,
                BranchContexts.REFS_HEADS + made.branch(), steps);
            if (outcome.jobError() instanceof GitModelGuard.Refusal refusal)
            {
                return notCheckedOutError(made.branch(), made.startPoint(), made.applicationId(),
                    "EDT refused the checkout. " + refusal.afterCreation()); //$NON-NLS-1$
            }
            CheckoutState state = checkoutState(outcome, repo, made.branch(), warnings, steps);
            if (state == CheckoutState.ABANDONED)
            {
                // cancel_job or the job budget won before the checkout was scheduled; the registry has answered.
                return null;
            }
            if (state == CheckoutState.INTERRUPTED_BEFORE_CHECKOUT)
            {
                return notCheckedOutError(made.branch(), made.startPoint(), made.applicationId(),
                    "its job was interrupted while the checkout waited for the branch-binding lock"); //$NON-NLS-1$
            }
            return finishCommitted(made.attaches(), steps, attachingStage(made),
                () -> finish(made, repo, state == CheckoutState.CHECKED_OUT, warnings));
        }
        catch (RuntimeException e) // NOSONAR unattended-safety: no exception may escape the job
        {
            Log.error("create_git_branch: checkout job failed for branch '" + made.branch() + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.errorAfterMutation(BRANCH + made.branch() + "' was created, but its checkout job " //$NON-NLS-1$
                + "failed: " + e.getMessage() + ". " + (steps.committed() //$NON-NLS-1$ //$NON-NLS-2$
                    ? "The checkout may have rewritten part of the working tree. " + GitCheckoutJobs.WHAT_TO_CHECK //$NON-NLS-1$
                    : "The working tree was not touched; check it out with switch_git_branch.")) //$NON-NLS-1$
                .put(KEY_BRANCH, made.branch()).put(KEY_CREATED, true).toJson();
        }
        finally
        {
            resolution.closeIfOwned();
        }
    }

    /**
     * Maps the shared checkout outcome after ruling out a model refusal.
     */
    private static CheckoutState checkoutState(GitCheckoutSupport.CheckoutOutcome outcome, Repository repo,
        String branch, List<String> warnings, GitCheckoutJobs.Steps steps)
    {
        if (outcome.abandoned())
        {
            return CheckoutState.ABANDONED;
        }
        if (outcome.busy())
        {
            warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' did not run: " + BranchBindingLock.busyReason() //$NON-NLS-1$
                + "; the branch was created but is not checked out - check it out with switch_git_branch."); //$NON-NLS-1$
            return CheckoutState.NOT_CHECKED_OUT;
        }
        if (outcome.timedOut())
        {
            warnings.add(timedOutCheckoutWarning(branch));
            return CheckoutState.NOT_CHECKED_OUT;
        }
        if (outcome.interrupted())
        {
            if (!steps.committed())
            {
                return CheckoutState.INTERRUPTED_BEFORE_CHECKOUT;
            }
            warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' was interrupted; the " //$NON-NLS-1$
                + "branch was created but is not checked out."); //$NON-NLS-1$
            return CheckoutState.NOT_CHECKED_OUT;
        }
        if (outcome.jobError() != null)
        {
            Log.error("create_git_branch: checkout failed for branch '" + branch + "'", //$NON-NLS-1$ //$NON-NLS-2$
                outcome.jobError());
            warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' failed: " //$NON-NLS-1$
                + outcome.jobError().getMessage() + "; the branch was created but is not checked out."); //$NON-NLS-1$
            return CheckoutState.NOT_CHECKED_OUT;
        }

        CheckoutResult result = outcome.result();
        CheckoutResult.Status status = result != null ? result.getStatus() : CheckoutResult.Status.ERROR;
        if (GitCheckoutSupport.changesBranch(status))
        {
            if (status == CheckoutResult.Status.NONDELETED)
            {
                // HEAD moved to the new branch; JGit only could not remove some paths (#922).
                warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' switched the repository, but some files could " //$NON-NLS-1$
                    + "not be deleted (likely locked or dirty): " + SwitchGitBranchTool.joinBounded( //$NON-NLS-1$
                        result.getUndeletedList()) + "."); //$NON-NLS-1$
            }
            steps.reached("Checked out '" + branch + "' and refreshed the workspace; waiting for EDT to load it " //$NON-NLS-1$ //$NON-NLS-2$
                + "into the models (up to " + GitCheckoutNotes.MODEL_RELOAD_WAIT_SECONDS + " s)."); //$NON-NLS-1$ //$NON-NLS-2$
            String note = GitCheckoutNotes.joinNotes(outcome.refreshWarning(),
                GitCheckoutNotes.awaitModelReload(outcome));
            if (note != null)
            {
                warnings.add(note);
            }
            // The reload wait runs outside BranchBindingLock (#922): another checkout may have moved the repository.
            return stillCheckedOut(repo, branch, "while this call waited for EDT to load it", warnings) //$NON-NLS-1$
                ? CheckoutState.CHECKED_OUT : CheckoutState.NOT_CHECKED_OUT;
        }
        warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' did not complete cleanly " //$NON-NLS-1$
            + "(status: " + status + "); the branch was created but is not checked out."); //$NON-NLS-1$ //$NON-NLS-2$
        return CheckoutState.NOT_CHECKED_OUT;
    }

    /**
     * Whether the new branch is still the one checked out, re-read after work that ran outside
     * {@link BranchBindingLock}; when another checkout has moved the repository, a warning names where it is now
     * (#922). Package-visible for tests.
     *
     * @param repo the repository
     * @param branch the new branch's short name
     * @param during what this call was doing meanwhile, for the warning
     * @param warnings receives the warning
     * @return {@code false} when the repository has moved away from the new branch
     */
    static boolean stillCheckedOut(Repository repo, String branch, String during, List<String> warnings)
    {
        String now = GitCheckoutSupport.movedAwayFrom(repo, BranchContexts.REFS_HEADS + branch);
        if (now == null)
        {
            return true;
        }
        if (GitCheckoutSupport.UNREADABLE.equals(now))
        {
            warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' succeeded, but " + during + " the repository's " //$NON-NLS-1$ //$NON-NLS-2$
                + "current branch became unreadable, so the new branch is not confirmed to be the one checked out."); //$NON-NLS-1$
            return false;
        }
        warnings.add(CHECKOUT_OF_NEW_BRANCH + branch + "' succeeded, but " + during + " another checkout moved " //$NON-NLS-1$ //$NON-NLS-2$
            + "the repository to '" + now + "'; the new branch is not the one checked out now."); //$NON-NLS-1$ //$NON-NLS-2$
        return false;
    }

    /**
     * The warning for a checkout of the new branch whose Job outlived its bounded wait
     * ({@link GitCheckoutSupport#CHECKOUT_TIMEOUT_SECONDS}). The branch exists; the Job was asked to cancel but
     * may still be finishing, and {@link GitCheckoutSupport} records it as a branch change still running until it
     * ends, so meanwhile a {@code set_branch_infobase} detach of the repository's projects is refused (#656).
     * Whether the branch ends up checked out is not known when the call returns, so the warning does not say.
     */
    static String timedOutCheckoutWarning(String branch)
    {
        return CHECKOUT_OF_NEW_BRANCH + branch + "' timed out after " //$NON-NLS-1$
            + GitCheckoutSupport.CHECKOUT_TIMEOUT_SECONDS
            + " seconds; the branch was created, and its checkout may still be finishing - a " //$NON-NLS-1$
            + "set_branch_infobase detach of the repository's projects is refused until it ends."; //$NON-NLS-1$
    }

    /**
     * Attaches {@code applicationId} to the new branch's context - the created full ref
     * {@code refs/heads/<branch>}, the key EDT itself reads for a checked-out branch (#684,
     * {@link BranchContexts}); the same context whether or not the branch was also checked
     * out. A resolution or association failure
     * never fails the already-successful branch creation - it is appended to
     * {@code warnings} and {@link #KEY_BOUND} is simply omitted. A refused default after a
     * successful attach (EDT records a default only for an infobase also bound to the checked-out
     * branch) is a warning too, and {@link #KEY_BOUND} is still reported - the attach stands; a
     * platform failure storing the default is such a warning as well, and is logged.
     * <p>
     * The attach and its default are binding writes, so they run under {@link BranchBindingLock}, the lock
     * {@code set_branch_infobase}'s binding changes and this server's checkouts take (#656) - after the checkout
     * has released it. A call that waits {@link BranchBindingLock#WAIT_SECONDS} for it attaches nothing and says
     * so in {@code warnings}.
     */
    private static void bindApplication(Created made, ToolResult ok, List<String> warnings)
    {
        IInfobaseAssociationManager assocManager = EdtAccess.applications().getInfobaseAssociationManager();
        if (assocManager == null)
        {
            warnings.add("Could not attach application '" + made.applicationId() + "' to branch '" //$NON-NLS-1$ //$NON-NLS-2$
                + made.branch() + "': IInfobaseAssociationManager service is not available."); //$NON-NLS-1$
            return;
        }

        ApplicationReferenceResolution appRef = resolveApplicationReference(made.project(), made.applicationId());
        if (appRef.warning() != null)
        {
            warnings.add(appRef.warning());
            return;
        }
        bindResolved(assocManager, made, appRef.reference(), ok, warnings);
    }

    /**
     * The binding itself, with the association manager and the application's infobase already
     * resolved (unit-testable without a live workspace). {@code made.createdRef()} is the ref that was
     * created ({@code refs/heads/<branch>}); the binding, the default and the read-back all use it.
     */
    static void bindResolved(IInfobaseAssociationManager assocManager, Created made, InfobaseReference ref,
        ToolResult ok, List<String> warnings)
    {
        IProject project = made.project();
        String branch = made.branch();
        String applicationId = made.applicationId();
        BranchContexts.Resolution resolution = BranchContexts.resolve(made.createdRef());
        if (!resolution.ok())
        {
            warnings.add(BRANCH + branch + "' was created, but application '" + applicationId //$NON-NLS-1$
                + "' was not attached to it: " + resolution.error()); //$NON-NLS-1$
            return;
        }
        InfobaseAssociationContext ctx = resolution.target().context();
        if (!BranchBindingLock.tryLock())
        {
            warnings.add(BRANCH + branch + "' was created, but application '" + applicationId //$NON-NLS-1$
                + "' was not attached to it: " + BranchBindingLock.busyReason() //$NON-NLS-1$
                + "; attach it with set_branch_infobase."); //$NON-NLS-1$
            return;
        }
        try
        {
            if (!writeBinding(assocManager, made, ref, resolution.target(), warnings))
            {
                return;
            }
        }
        finally
        {
            BranchBindingLock.unlock();
        }

        Map<String, Object> bound = readBack(assocManager, project, ctx);
        if (!bound.isEmpty())
        {
            ok.put(KEY_BOUND, bound);
        }
    }

    /**
     * {@link #bindResolved}'s binding writes - the attach and the optional default - under
     * {@link BranchBindingLock}.
     *
     * @return {@code false} when the attach itself failed (a warning says so), {@code true} once it stands
     */
    private static boolean writeBinding(IInfobaseAssociationManager assocManager, Created made,
        InfobaseReference ref, BranchContexts.Target target, List<String> warnings)
    {
        IProject project = made.project();
        String branch = made.branch();
        String applicationId = made.applicationId();
        InfobaseAssociationContext ctx = target.context();
        try
        {
            assocManager.associate(project, ref, InfobaseAssociationSettings.alreadySynchronized(ctx));
        }
        catch (InfobaseAssociationException e)
        {
            Log.error("create_git_branch: attach failed for branch '" + branch + "', application '" //$NON-NLS-1$ //$NON-NLS-2$
                + applicationId + "'", e); //$NON-NLS-1$
            warnings.add(BRANCH + branch + "' was created, but attaching application '" + applicationId //$NON-NLS-1$
                + "' failed: " + e.getMessage()); //$NON-NLS-1$
            return false;
        }
        if (made.setDefault())
        {
            // The attach above is done: a refused default must neither hide it nor fail the creation.
            // EDT refuses a default for a branch that is not checked out, unless the checked-out branch
            // already has this base bound (BranchContexts#defaultNotSetNote).
            try
            {
                assocManager.setDefaultInfobase(project, ref, ctx);
            }
            catch (IllegalArgumentException e)
            {
                // EDT's refusal (the base is not bound to the checked-out branch): a remedy, not a fault.
                warnings.add(BranchContexts.defaultNotSetNote(applicationId, target, e));
            }
            catch (InfobaseAssociationException e)
            {
                Log.error("create_git_branch: setDefault failed for branch '" + branch //$NON-NLS-1$
                    + "', application '" + applicationId + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
                warnings.add(BranchContexts.defaultNotSetNote(applicationId, target, e));
            }
        }
        return true;
    }

    private static Map<String, Object> readBack(IInfobaseAssociationManager assocManager, IProject project,
        InfobaseAssociationContext ctx)
    {
        try
        {
            Optional<IInfobaseAssociation> assoc = assocManager.getAssociation(project, ctx);
            List<String> names = new ArrayList<>();
            String defaultName = null;
            if (assoc.isPresent())
            {
                if (assoc.get().getInfobases() != null)
                {
                    for (InfobaseReference ib : assoc.get().getInfobases())
                    {
                        if (ib != null)
                        {
                            names.add(ib.getName());
                        }
                    }
                }
                InfobaseReference def = assoc.get().getDefaultInfobase();
                defaultName = def != null ? def.getName() : null;
            }
            Map<String, Object> bound = new LinkedHashMap<>();
            bound.put(KEY_INFOBASES, names);
            bound.put(KEY_DEFAULT_INFOBASE, defaultName);
            return bound;
        }
        catch (RuntimeException e)
        {
            Log.error("create_git_branch: bindings read-back failed for project '" //$NON-NLS-1$
                + project.getName() + "'", e); //$NON-NLS-1$
            return Collections.emptyMap();
        }
    }

    /**
     * Resolves {@code applicationId} to an {@link IApplication} (mirrors how
     * {@code SetInfobaseCredentialsTool} / {@code CreateLaunchConfigTool} resolve an
     * applicationId) and then its {@link InfobaseReference} via
     * {@link InfobaseAccessSupport#resolveInfobaseReference(IApplication)}. Unlike
     * {@code SetBranchInfobaseTool}'s equivalent, failures here are plain warning
     * text (not a JSON error) - a resolution failure here must not fail the
     * already-successful branch creation.
     */
    private static ApplicationReferenceResolution resolveApplicationReference(IProject project, String applicationId)
    {
        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        if (appManager == null)
        {
            return ApplicationReferenceResolution.warning(
                "Could not attach application '" + applicationId + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + ApplicationSupport.MANAGER_UNAVAILABLE + "."); //$NON-NLS-1$
        }
        // Bounded (#622). The branch already exists at this point, so an expired deadline takes the
        // SAME degradation as a raised lookup: a warning on an otherwise successful create.
        ApplicationSupport.BoundedRead<Optional<IApplication>> read =
            ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!read.concluded())
        {
            Log.warning("create_git_branch: " + read.deadlineFailure()); //$NON-NLS-1$
            return ApplicationReferenceResolution.warning(
                "Could not resolve application '" + applicationId + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + read.deadlineFailure() + ". The branch was created; the application was not " //$NON-NLS-1$
                + "attached to it. Attach it with set_branch_infobase once EDT is responsive - " //$NON-NLS-1$
                + "the branch does NOT need to be created again."); //$NON-NLS-1$
        }
        Optional<IApplication> appOpt;
        try
        {
            appOpt = read.valueOrRethrow();
        }
        catch (Exception e) // NOSONAR EDT application lookup — surface as an actionable warning
        {
            Log.error("create_git_branch: error resolving application '" + applicationId + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ApplicationReferenceResolution.warning(
                "Could not resolve application '" + applicationId + "': " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (appOpt.isEmpty())
        {
            return ApplicationReferenceResolution.warning("Application not found: " + applicationId //$NON-NLS-1$
                + ". Use get_applications to get valid application IDs."); //$NON-NLS-1$
        }
        InfobaseReference ref = InfobaseAccessSupport.resolveInfobaseReference(appOpt.get());
        if (ref == null)
        {
            return ApplicationReferenceResolution.warning("Application '" + applicationId //$NON-NLS-1$
                + "' has no infobase reference — it cannot be bound to a branch context."); //$NON-NLS-1$
        }
        return ApplicationReferenceResolution.resolved(ref);
    }

    /**
     * Outcome of {@link #resolveApplicationReference}: either the resolved
     * {@link InfobaseReference}, or a plain warning string (NOT a JSON error - a
     * binding failure never fails the already-successful branch creation).
     */
    private static final class ApplicationReferenceResolution
    {
        private final InfobaseReference reference;

        private final String warning;

        private ApplicationReferenceResolution(InfobaseReference reference, String warning)
        {
            this.reference = reference;
            this.warning = warning;
        }

        static ApplicationReferenceResolution resolved(InfobaseReference reference)
        {
            return new ApplicationReferenceResolution(reference, null);
        }

        static ApplicationReferenceResolution warning(String warning)
        {
            return new ApplicationReferenceResolution(null, warning);
        }

        InfobaseReference reference()
        {
            return reference;
        }

        String warning()
        {
            return warning;
        }
    }
}
