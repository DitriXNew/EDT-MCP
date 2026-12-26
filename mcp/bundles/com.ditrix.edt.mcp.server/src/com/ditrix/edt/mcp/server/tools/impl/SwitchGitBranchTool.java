/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.jgit.api.CheckoutResult;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutJobs;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutNotes;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitJobAnswer;
import com.ditrix.edt.mcp.server.utils.git.GitModelGuard;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver;
import com.ditrix.edt.mcp.server.utils.git.GitRevisionResolver;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;

/**
 * Switches a project's git repository to another branch via the headless EGit
 * checkout ({@code BranchOperation}) - the non-UI sibling of EDT's own "Switch to"
 * command (issue #281). The application/infobase context that
 * {@code list_git_branches} reports follows the checkout automatically (it is
 * derived live from the repository's checked-out branch), so a successful switch
 * reads back the new context's bindings as proof.
 * <p>
 * <b>Two deliberate safety choices, stated once here:</b>
 * <ul>
 * <li>This tool does NOT participate in the destructive-consent gate
 * ({@code DestructiveConsentGate.GATED_TOOLS} does not list it): a branch switch is
 * reversible (switch back), and the mandatory clean-working-tree pre-check below is
 * the actual safety net, not a human prompt.</li>
 * <li>This tool never opens or authenticates against a 1C infobase - it only reads
 * the association manager's already-resolved bindings - so it needs no
 * infobase-connection bookkeeping (no auth-dialog activity marking).</li>
 * </ul>
 * The checkout itself runs via {@link GitCheckoutSupport#checkout(IProject, Repository, String, GitCheckoutSupport.CheckoutSteps)}
 * - a bounded (120 s) background {@code Job}, never on the UI thread (issue #281
 * phase 2 extracted the Job/refresh mechanics there so {@code create_git_branch}'s
 * optional checkout can share it). After a successful checkout, the SAME Job
 * unconditionally refreshes the project and every other project in the repository's
 * work tree (#922)
 * ({@link IResource#refreshLocal(int, org.eclipse.core.runtime.IProgressMonitor)},
 * {@code DEPTH_INFINITE}) so the Eclipse workspace - and the EDT model built on it -
 * picks up the checkout's file changes: on the EGit-mapped resolution path
 * {@code BranchOperation} already refreshes affected projects itself, so this is a
 * cheap near no-op there; on the {@link GitRepositoryResolver} discovery-fallback
 * path (project not EGit-shared) there is NO other guarantee the workspace notices
 * the checkout at all - native-hook workspace auto-refresh defaults OFF - so this
 * refresh is what keeps the model from going stale. A refresh failure is caught,
 * logged, and surfaced as a short note in the result {@code message}; it never
 * fails the already-successful switch. The call then waits, bounded, until EDT has
 * loaded the checked-out files into those projects' models
 * ({@link GitCheckoutNotes#awaitModelReload}); a project still loading when the wait
 * ends is named in {@code message} - the metadata-write gate refuses writes into it
 * meanwhile, so a write cannot land in the model the reload is about to replace (#922).
 * <p>
 * The pre-checks answer in the call; the lock wait, the checkout, the refresh and the reload wait run as a job
 * ({@link GitCheckoutJobs}, #1080) that answers within {@code waitSeconds} or hands back its {@code jobId}.
 */
public class SwitchGitBranchTool implements IMcpTool
{
    /** MCP tool name. */
    public static final String NAME = "switch_git_branch"; //$NON-NLS-1$

    /** Input param: the branch to switch to (short local name or a full {@code refs/heads/...} ref). */
    private static final String KEY_BRANCH = "branch"; //$NON-NLS-1$

    /** Output key: the branch that was checked out before the switch. */
    private static final String KEY_PREVIOUS_BRANCH = "previousBranch"; //$NON-NLS-1$

    /** Output key: best-effort application-binding read-back for the new branch context. */
    private static final String KEY_BINDINGS = "bindings"; //$NON-NLS-1$

    private static final String REFS_HEADS = "refs/heads/"; //$NON-NLS-1$

    private static final String REFS_REMOTES = "refs/remotes/"; //$NON-NLS-1$

    /** Cap on how many conflicting/undeleted paths are echoed in an error. */
    private static final int MAX_LISTED_PATHS = 20;

    /** Common prefix of every {@link #mapCheckoutResult} error message. */
    private static final String CHECKOUT_OF = "Checkout of '"; //$NON-NLS-1$

    /** Input param: the per-call wait for the job. */
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Change the active version of an EDT project through Git branch checkout. Returns a jobId when " //$NON-NLS-1$
            + "not finished within waitSeconds; poll get_job_status, do not repeat the call. Parameters and " //$NON-NLS-1$
            + "examples: get_tool_guide('switch_git_branch')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project whose git repository to switch (required).", true) //$NON-NLS-1$
            .stringProperty(KEY_BRANCH,
                "Branch to switch to (required): a short local name (e.g. 'feature/x') or a full " //$NON-NLS-1$
                + "ref ('refs/heads/feature/x'). A remote-tracking ref (e.g. 'origin/feature/x') is " //$NON-NLS-1$
                + "rejected - create a local branch first.", //$NON-NLS-1$
                true)
            .integerProperty(KEY_WAIT_SECONDS,
                "Per-call wait, default 20, integer 0..45; expiry does not cancel the switch", 0, //$NON-NLS-1$
                GitCheckoutJobs.MAX_WAIT_SECONDS)
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the switch succeeded; true while its job still runs", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_PREVIOUS_BRANCH, "The branch (or detached-HEAD commit) checked out BEFORE the switch.") //$NON-NLS-1$
            .stringProperty(KEY_BRANCH, "The branch now checked out.") //$NON-NLS-1$
            .objectProperty(KEY_BINDINGS,
                "Best-effort application-binding read-back for the new branch context: " //$NON-NLS-1$
                + "{infobases: [...], defaultInfobase}. Absent when unavailable.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE,
                "Present only when the post-checkout workspace refresh failed, or EDT had not finished " //$NON-NLS-1$
                + "loading the new branch into a project's model within the wait: a short warning naming " //$NON-NLS-1$
                + "the projects whose model may still show the previous branch. The switch itself still " //$NON-NLS-1$
                + "succeeded (success stays true).") //$NON-NLS-1$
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

        GitRepositoryResolver.Resolution resolution = GitRepositoryResolver.resolve(projectName);
        if (!resolution.ok())
        {
            return resolution.errorJson();
        }

        try
        {
            return switchBranch(resolution.project(), resolution.repository(), branch, waitSeconds.intValue());
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Log.error("switch_git_branch: failed for project '" + projectName //$NON-NLS-1$
                + "', branch '" + branch + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.error("Failed to switch branch: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        finally
        {
            resolution.closeIfOwned();
        }
    }

    /** Package-visible for tests. */
    String switchBranch(IProject project, Repository repo, String branch, int waitSeconds) throws Exception
    {
        // --- pre-checks (before ANY mutation); an active job may be moving the repository they read ---

        Set<String> rewritten = WorkTreeProjects.rewrittenWith(repo.getWorkTree(), project.getName());
        String busy = GitCheckoutJobs.activeJobRefusal(rewritten,
            reason -> GitCheckoutJobs.nothingChanged(NAME, reason));
        if (busy != null)
        {
            return busy;
        }

        Ref targetRef = GitRevisionResolver.findBranchFirst(repo, branch);
        if (targetRef == null)
        {
            String current = safeCurrentBranch(repo);
            return ToolResult.error("Branch not found: '" + branch + "' (currently on '" + current //$NON-NLS-1$ //$NON-NLS-2$
                + "'). Use list_git_branches to see available branches.").toJson(); //$NON-NLS-1$
        }

        String refName = targetRef.getName();
        if (refName.startsWith(REFS_REMOTES))
        {
            return ToolResult.error("'" + branch + "' resolves to the remote-tracking ref '" + refName //$NON-NLS-1$ //$NON-NLS-2$
                + "', which is not checked out directly in v1. Create a local branch tracking it first " //$NON-NLS-1$
                + "(e.g. via EDT's Team menu), then switch to that local branch.").toJson(); //$NON-NLS-1$
        }
        if (!refName.startsWith(REFS_HEADS))
        {
            return ToolResult.error("'" + branch + "' resolves to '" + refName //$NON-NLS-1$ //$NON-NLS-2$
                + "', which is not a branch (e.g. a tag). Use list_git_branches to see available " //$NON-NLS-1$
                + "branches.").toJson(); //$NON-NLS-1$
        }

        String previousFullBranch = repo.getFullBranch();
        String previousShort = safeCurrentBranch(repo);
        if (refName.equals(previousFullBranch))
        {
            return ToolResult.error("Already on branch '" + previousShort + "'.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        boolean uncommitted;
        try
        {
            uncommitted = Git.wrap(repo).status().call().hasUncommittedChanges();
        }
        catch (Exception e)
        {
            return ToolResult.error("Could not read the working-tree status: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        if (uncommitted)
        {
            return ToolResult.error("The working tree has uncommitted changes; commit or stash them " //$NON-NLS-1$
                + "before switching branches. (Untracked files alone do not block a switch.)").toJson(); //$NON-NLS-1$
        }

        String refusal = GitModelGuard.checkoutRefusal(NAME, project, repo.getWorkTree());
        if (refusal != null)
        {
            return refusal;
        }

        // --- the checkout and what follows it run as a job (#1080) ---

        return startJob(project.getName(), rewritten, refName, previousShort, waitSeconds);
    }

    /** Hands the checkout to a job; the job resolves the repository again, since it may outlive this call. */
    private String startJob(String projectName, Set<String> rewritten, String refName, String previousShort,
        int waitSeconds)
    {
        String targetShort = refName.substring(REFS_HEADS.length());
        GitCheckoutJobs.Call call = jobCall(projectName, previousShort, targetShort);
        return GitCheckoutJobs.run(GitCheckoutJobs.admission(call,
            GitCheckoutJobs.nothingChanged(NAME, "the job budget ran out before the checkout was scheduled")), //$NON-NLS-1$
            call, rewritten, refreshingStage(targetShort), waitSeconds,
            steps -> runJob(projectName, refName, previousShort, steps),
            reason -> GitCheckoutJobs.nothingChanged(NAME, reason));
    }

    /** What the job of switching {@code projectName} to {@code targetShort} says besides its answer. Package-visible for tests. */
    static GitCheckoutJobs.Call jobCall(String projectName, String previousShort, String targetShort)
    {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put(KEY_PREVIOUS_BRANCH, previousShort);
        identity.put(KEY_BRANCH, targetShort);
        return new GitCheckoutJobs.Call(NAME, projectName,
            "Switching '" + projectName + "' from '" + previousShort + "' to '" + targetShort + "': waiting for the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + "branch-binding lock (up to " + BranchBindingLock.WAIT_SECONDS + " s). Until the checkout is " //$NON-NLS-1$ //$NON-NLS-2$
                + "scheduled the working tree is untouched.", //$NON-NLS-1$
            ToolResult.error("The switch to '" + targetShort + "' was cancelled while it waited for the " //$NON-NLS-1$ //$NON-NLS-2$
                + "branch-binding lock: the checkout was never scheduled, the working tree was not touched and the " //$NON-NLS-1$
                + "repository is still on '" + previousShort + "'.").toJson(), //$NON-NLS-1$
            "The switch_git_branch job to '" + targetShort + "' is no longer available. " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " + GitCheckoutJobs.WHAT_TO_CHECK, //$NON-NLS-1$
            identity);
    }

    /** The progress line once the checkout ended and the workspace refresh starts. */
    static String refreshingStage(String targetShort)
    {
        return "The checkout of '" + targetShort + "' ended; the repository's projects are being refreshed (up to " //$NON-NLS-1$ //$NON-NLS-2$
            + GitCheckoutSupport.REFRESH_TIMEOUT_SECONDS + " s), then EDT loads the branch into their models (up to " //$NON-NLS-1$
            + GitCheckoutNotes.MODEL_RELOAD_WAIT_SECONDS + " s)."; //$NON-NLS-1$
    }

    /** The job's work: the repository is resolved again on the job's own thread and closed by it. */
    private String runJob(String projectName, String refName, String previousShort, GitCheckoutJobs.Steps steps)
    {
        GitRepositoryResolver.Resolution resolution = GitRepositoryResolver.resolve(projectName);
        if (!resolution.ok())
        {
            return resolution.errorJson();
        }
        try
        {
            return checkoutBranch(resolution.project(), resolution.repository(), refName, previousShort, steps);
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the job
        {
            Log.error("switch_git_branch: failed for project '" + projectName + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            String error = "Failed to switch branch: " + e.getMessage(); //$NON-NLS-1$
            return steps.committed() ? ToolResult.errorWithUnknownMutationOutcome(error + " " //$NON-NLS-1$
                + GitCheckoutJobs.WHAT_TO_CHECK).toJson() : ToolResult.error(error).toJson();
        }
        finally
        {
            resolution.closeIfOwned();
        }
    }

    private String checkoutBranch(IProject project, Repository repo,
        String refName, String previousShort, GitCheckoutJobs.Steps steps)
    {
        String targetShort = refName.substring(REFS_HEADS.length());
        GitCheckoutSupport.CheckoutOutcome outcome = GitCheckoutSupport.checkout(project, repo, refName, steps);

        if (outcome.abandoned())
        {
            // cancel_job or the job budget won before the checkout was scheduled; the registry has answered.
            return null;
        }
        if (outcome.busy())
        {
            return ToolResult.error("Did not switch to branch '" + targetShort + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + BranchBindingLock.busyReason() + ". Nothing was changed; retry.").toJson(); //$NON-NLS-1$
        }
        if (outcome.timedOut())
        {
            return timedOutError(targetShort);
        }
        if (outcome.interrupted())
        {
            return steps.committed()
                ? ToolResult.errorWithUnknownMutationOutcome("Switching branch was interrupted after the checkout " //$NON-NLS-1$
                    + "was scheduled. " + GitCheckoutJobs.WHAT_TO_CHECK).toJson() //$NON-NLS-1$
                : ToolResult.error("Switching branch was interrupted while it waited for the branch-binding lock; " //$NON-NLS-1$
                    + "the working tree was not touched.").toJson(); //$NON-NLS-1$
        }
        if (outcome.jobError() instanceof GitModelGuard.Refusal refusal)
        {
            return GitCheckoutJobs.nothingChanged(NAME, refusal.getMessage());
        }
        if (outcome.jobError() != null)
        {
            Log.error("switch_git_branch: checkout failed for branch '" + targetShort + "'", //$NON-NLS-1$ //$NON-NLS-2$
                outcome.jobError());
            return ToolResult.errorWithUnknownMutationOutcome("Checkout failed: " + outcome.jobError().getMessage() //$NON-NLS-1$
                + ". The checkout may have rewritten part of the working tree. " + GitCheckoutJobs.WHAT_TO_CHECK) //$NON-NLS-1$
                .toJson();
        }

        // #922: answer only once EDT has loaded the new branch into the models of the refreshed projects (bounded),
        // or say which ones are still loading - a write sent in that window is refused by the write gate.
        String note = outcome.refreshWarning();
        // NONDELETED moved HEAD too (some paths could not be removed): the models reload all the same (#922).
        if (outcome.result() != null && GitCheckoutSupport.changesBranch(outcome.result().getStatus()))
        {
            steps.reached("Checked out '" + targetShort + "' and refreshed the workspace; waiting for EDT to load " //$NON-NLS-1$ //$NON-NLS-2$
                + "it into the models (up to " + GitCheckoutNotes.MODEL_RELOAD_WAIT_SECONDS + " s)."); //$NON-NLS-1$ //$NON-NLS-2$
            note = GitCheckoutNotes.joinNotes(note, GitCheckoutNotes.awaitModelReload(outcome));
            // The wait runs outside BranchBindingLock: another branch change may have checked out something else
            // meanwhile, and the answer must not claim a branch the repository is no longer on.
            String now = GitCheckoutSupport.movedAwayFrom(repo, refName);
            if (now != null)
            {
                return movedAwayError(targetShort, now);
            }
        }
        return mapCheckoutResult(outcome.result(), project, previousShort, targetShort, note);
    }

    /**
     * The answer for a checkout that outlived its wait: it was asked to stop, may still finish, and a late finish is
     * still refreshed. Package-visible for tests.
     */
    static String timedOutError(String targetShort)
    {
        return ToolResult.errorWithUnknownMutationOutcome("Switching to branch '" + targetShort + "' timed out after " //$NON-NLS-1$ //$NON-NLS-2$
            + GitCheckoutSupport.CHECKOUT_TIMEOUT_SECONDS + " seconds; the checkout was asked to stop but may still be " //$NON-NLS-1$
            + "finishing, and a late finish is still refreshed into the workspace. " + GitCheckoutJobs.WHAT_TO_CHECK //$NON-NLS-1$
            + " Check them before switching again.").toJson(); //$NON-NLS-1$
    }

    /**
     * The answer when the repository left the switched-to branch while the call waited for EDT's reload (#922).
     * The checkout itself happened. Package-visible for tests.
     */
    static String movedAwayError(String targetShort, String now)
    {
        if (GitCheckoutSupport.UNREADABLE.equals(now))
        {
            return ToolResult.errorAfterMutation("Switched to branch '" + targetShort + "', but after waiting for EDT to load it " //$NON-NLS-1$ //$NON-NLS-2$
                + "the repository's current branch could not be read, so it is not confirmed to be on '" //$NON-NLS-1$
                + targetShort + "'. Check list_git_branches before relying on it.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.errorAfterMutation("Switched to branch '" + targetShort + "', but while this call waited for EDT to " //$NON-NLS-1$ //$NON-NLS-2$
            + "load it another checkout moved the repository to '" + now + "'; it is on '" + now //$NON-NLS-1$ //$NON-NLS-2$
            + "' now, not on '" + targetShort + "'. Check list_git_branches and switch again if needed.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    static String mapCheckoutResult(CheckoutResult result, IProject project, String previousShort,
        String targetShort, String refreshWarning)
    {
        if (result == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(CHECKOUT_OF + targetShort + "' failed (no checkout result). The " //$NON-NLS-1$
                + "working tree may be left on the ORIGINAL branch '" + previousShort + "'.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        switch (result.getStatus())
        {
            case OK:
            {
                ToolResult ok = ToolResult.success()
                    .put(KEY_PREVIOUS_BRANCH, previousShort)
                    .put(KEY_BRANCH, targetShort);
                Map<String, Object> bindings = readBackBindings(project);
                if (!bindings.isEmpty())
                {
                    ok.put(KEY_BINDINGS, bindings);
                }
                if (refreshWarning != null)
                {
                    ok.put(McpKeys.MESSAGE, refreshWarning);
                }
                return ok.toJson();
            }
            case CONFLICTS:
                return ToolResult.error(CHECKOUT_OF + targetShort + "' left uncommitted-change " //$NON-NLS-1$
                    + "conflicts; the working tree was left on the ORIGINAL branch '" + previousShort //$NON-NLS-1$
                    + "'. Conflicting paths: " + joinBounded(result.getConflictList())).toJson(); //$NON-NLS-1$
            case NONDELETED:
                return ToolResult.errorAfterMutation(CHECKOUT_OF + targetShort + "' succeeded, but some files " //$NON-NLS-1$
                    + "could not be deleted (likely locked or dirty): " //$NON-NLS-1$
                    + joinBounded(result.getUndeletedList())).toJson(); //$NON-NLS-1$
            default:
                return ToolResult.errorWithUnknownMutationOutcome(CHECKOUT_OF + targetShort + "' failed (status: " + result.getStatus() //$NON-NLS-1$
                    + "). The working tree may be left on the ORIGINAL branch '" + previousShort //$NON-NLS-1$
                    + "'.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Best-effort read-back of the CURRENT application/infobase binding after a
     * successful switch - the proof that the context followed the checkout. Any
     * failure (manager absent, {@link InfobaseAssociationException}, no binding
     * recorded) yields an empty map (the caller then omits the {@code bindings}
     * key) rather than failing the already-successful switch.
     */
    private static Map<String, Object> readBackBindings(IProject project)
    {
        IInfobaseAssociationManager assocManager = EdtAccess.applications().getInfobaseAssociationManager();
        if (assocManager == null)
        {
            return Collections.emptyMap();
        }
        try
        {
            Optional<IInfobaseAssociation> assoc = assocManager.getAssociation(project);
            if (assoc.isEmpty())
            {
                return Collections.emptyMap();
            }
            Collection<InfobaseReference> infobases = assoc.get().getInfobases();
            InfobaseReference def = assoc.get().getDefaultInfobase();
            List<String> names = new ArrayList<>();
            if (infobases != null)
            {
                for (InfobaseReference ib : infobases)
                {
                    names.add(ib.getName());
                }
            }
            Map<String, Object> bindings = new LinkedHashMap<>();
            bindings.put("infobases", names); //$NON-NLS-1$
            bindings.put("defaultInfobase", def != null ? def.getName() : null); //$NON-NLS-1$
            return bindings;
        }
        catch (RuntimeException e)
        {
            Log.error("switch_git_branch: bindings read-back failed for project '" //$NON-NLS-1$
                + project.getName() + "'", e); //$NON-NLS-1$
            return Collections.emptyMap();
        }
    }

    private static String safeCurrentBranch(Repository repo)
    {
        try
        {
            String branch = repo.getBranch();
            return branch != null ? branch : "(unknown)"; //$NON-NLS-1$
        }
        catch (Exception e)
        {
            return "(unknown)"; //$NON-NLS-1$
        }
    }

    /** Package-visible (not private) so it is directly unit-testable. */
    static String joinBounded(List<String> paths)
    {
        if (paths == null || paths.isEmpty())
        {
            return "(none)"; //$NON-NLS-1$
        }
        int shown = Math.min(paths.size(), MAX_LISTED_PATHS);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < shown; i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(paths.get(i));
        }
        if (paths.size() > shown)
        {
            sb.append(" ...and ").append(paths.size() - shown).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.toString();
    }
}
