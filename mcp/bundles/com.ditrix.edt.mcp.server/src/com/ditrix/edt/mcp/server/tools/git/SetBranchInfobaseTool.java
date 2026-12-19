/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchApplication.apply;
import static com.ditrix.edt.mcp.server.tools.git.BranchBindingChange.applyLocked;

import java.util.Collection;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver;

/**
 * Attaches or detaches an EXISTING infobase (application) to/from a specific git
 * branch <em>context</em>, so the binding {@code list_git_branches} reports and
 * {@code switch_git_branch} follows automatically is recorded for that branch
 * (issue #281 phase 2). The binding is stored under {@code refs/heads/<branch>}, the
 * context EDT itself reads for the checked-out branch (#684, {@link BranchContexts}).
 * <p>
 * This is a pure EDT workspace-metadata write via
 * {@link IInfobaseAssociationManager} - it never opens or authenticates against a
 * 1C infobase, so it is NOT gated by the destructive-consent dialog
 * ({@code DestructiveConsentGate.GATED_TOOLS} does not list it; the binding is
 * reversible - detach or re-attach with another call) and does not mark infobase-
 * connection activity ({@link #connectsToInfobase()} stays the default
 * {@code false}).
 * <p>
 * The attach settings use {@link com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationSettings#alreadySynchronized}:
 * the caller is registering a base it (or a human) already built/synchronized for
 * this branch, not asking EDT to run a synchronization flow - the unattended-safe
 * choice (no heavy sync {@code Job}, no modal).
 * <p>
 * A detach is guarded against EDT's whole-file deletions (#656): EDT removes a binding from a
 * context other than the one it reads now
 * ({@link BranchContexts#current(IInfobaseAssociationContextProvider, IProject)}) by deleting that
 * context's whole binding file, and the same-named file of each dependent extension project whose
 * own current context differs - the latter on a detach from the checked-out branch too; it removes
 * a binding from a legacy short key the same way. A detach runs only when those deletions can take
 * nothing but the binding being removed - judged from EDT's read AND from the persisted files, since
 * EDT's read hides stale entries ({@link com.ditrix.edt.mcp.server.utils.git.AssociationStoreFile}) - and this tool's binding changes
 * and this server's checkouts are serialized ({@link BranchBindingLock}); see {@link #applyResolved}.
 */
public class SetBranchInfobaseTool implements IMcpTool
{
    /** MCP tool name. */
    public static final String NAME = "set_branch_infobase"; //$NON-NLS-1$

    /**
     * Input param: the branch whose context to bind/unbind - its short name or its
     * {@code refs/heads/...} ref; the binding is stored under the full ref ({@link BranchContexts}).
     */
    static final String KEY_BRANCH = "branch"; //$NON-NLS-1$

    /** Input param: {@code attach} (default) or {@code detach}. */
    static final String KEY_ACTION = "action"; //$NON-NLS-1$

    /** Input param: attach only - also make the application the branch context's default infobase. */
    private static final String KEY_SET_DEFAULT = "setDefault"; //$NON-NLS-1$

    /** Enum value: bind the application to the branch context. */
    static final String ACTION_ATTACH = "attach"; //$NON-NLS-1$

    /** Enum value: remove an existing binding. */
    static final String ACTION_DETACH = "detach"; //$NON-NLS-1$

    /** Output key: read-back of the branch context's bindings after the change. */
    static final String KEY_BOUND = "bound"; //$NON-NLS-1$

    /** Output/read-back key: the infobase names bound to the context. */
    static final String KEY_INFOBASES = "infobases"; //$NON-NLS-1$

    /** Output/read-back key: the context's default infobase name (may be {@code null}). */
    static final String KEY_DEFAULT_INFOBASE = "defaultInfobase"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Associate an existing infobase with a Git branch of an EDT project. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('set_branch_infobase')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project whose branch-infobase binding to change (required).", true) //$NON-NLS-1$
            .stringProperty(KEY_BRANCH,
                "Short branch name (e.g. 'feature/x') whose context to bind/unbind (required).", true) //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "Application id from get_applications - the infobase to attach/detach (required).", true) //$NON-NLS-1$
            .enumProperty(KEY_ACTION,
                "'attach' (default) binds the application to the branch context; 'detach' removes " //$NON-NLS-1$
                + "an existing binding.", //$NON-NLS-1$
                ACTION_ATTACH, ACTION_DETACH)
            .booleanProperty(KEY_SET_DEFAULT,
                "attach only: also make this the DEFAULT infobase for the branch context. Ignored " //$NON-NLS-1$
                + "(and documented as such) for detach. Default false.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the binding change succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_ACTION, "The action performed: 'attach' or 'detach'.") //$NON-NLS-1$
            .stringProperty(KEY_BRANCH, "The branch context that was changed.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID, "The target application id.") //$NON-NLS-1$
            .objectProperty(KEY_BOUND,
                "Read-back of the branch context after the change: {infobases: [...], " //$NON-NLS-1$
                + "defaultInfobase}. Proves the base is now bound (attach) or gone (detach).") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE,
                "Present only when the change needs a note: a detach removed a legacy short-key binding " //$NON-NLS-1$
                + "or the only binding of a branch that is not checked out, or an attach succeeded but EDT " //$NON-NLS-1$
                + "did not record the requested default.") //$NON-NLS-1$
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
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_BRANCH, McpKeys.APPLICATION_ID);
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String branch = JsonUtils.extractStringArgument(params, KEY_BRANCH);
        String applicationId = JsonUtils.extractStringArgument(params, McpKeys.APPLICATION_ID);
        String action = JsonUtils.extractStringArgument(params, KEY_ACTION);
        boolean setDefault = JsonUtils.extractBooleanArgument(params, KEY_SET_DEFAULT, false);

        String actionError = validateAction(action);
        if (actionError != null)
        {
            return actionError;
        }
        boolean attach = action == null || action.isEmpty() || ACTION_ATTACH.equalsIgnoreCase(action);

        // A pure input check, before any repository access: a remote ref, a tag or a blank name can
        // never be a branch context.
        BranchContexts.Resolution branchTarget = BranchContexts.resolve(branch);
        if (!branchTarget.ok())
        {
            return ToolResult.error(branchTarget.error()).toJson();
        }

        GitRepositoryResolver.Resolution resolution = GitRepositoryResolver.resolve(projectName);
        if (!resolution.ok())
        {
            return resolution.errorJson();
        }

        try
        {
            return apply(resolution.project(), branch, applicationId, attach, setDefault);
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Log.error("set_branch_infobase: failed for project '" + projectName //$NON-NLS-1$
                + "', branch '" + branch + "', application '" + applicationId + "'", e); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return ToolResult.error("Failed to change branch-infobase binding: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        finally
        {
            resolution.closeIfOwned();
        }
    }

    private static String validateAction(String action)
    {
        if (action == null || action.isEmpty() || ACTION_ATTACH.equalsIgnoreCase(action)
            || ACTION_DETACH.equalsIgnoreCase(action))
        {
            return null;
        }
        return ToolResult.error("Invalid action: '" + action + "'. Allowed values: 'attach', 'detach'.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The binding change itself, with the association manager and the application's infobase already
     * resolved (unit-testable without a live workspace).
     * <p>
     * Attach, set-default and the read-back use the context EDT itself keys the branch by,
     * {@code refs/heads/<branch>} ({@link BranchContexts}) - a binding under the short name would
     * never become the current context (#684). Detach removes the binding under that context first;
     * when there is none, it removes one an older version of this tool wrote under the bare short name,
     * and says so, so such entries can be cleaned up. Nothing is migrated automatically. A default EDT
     * refuses after a successful attach (it records one only for an infobase also bound to the
     * checked-out branch) leaves the attach in place and is reported in the answer's message, not as
     * a failure; a platform failure storing the default is reported there too, and logged.
     * <p>
     * A detach is planned before anything changes ({@link BranchDetach#planDetach}): bound means bound by UUID, the
     * key EDT's own dissociation matches by, and any failure to read what the detach would touch refuses
     * it. A detach from the branch EDT reads now rewrites this project's file; a detach that EDT carries out
     * by deleting this project's whole binding file - from a branch that is not checked out, or from a legacy
     * short key, which EDT never reads - runs only when that deletion can take nothing but the binding being
     * removed. Either way EDT also deletes the same-named file of each dependent extension project that does
     * not read the context now, and the detach runs only when those files hold nothing; otherwise it is
     * refused, naming what would be lost.
     * <p>
     * The whole change - plan, re-check, EDT's write and the read-back - runs under {@link BranchBindingLock}, the
     * lock this server's checkouts take too, and the plan is re-checked right before EDT's write
     * ({@link com.ditrix.edt.mcp.server.tools.git.BranchDetach.DetachPlan#recheck()}). A detach is refused while a branch change of this server that outlived its
     * bounded wait is still running for the project or a dependent ({@link BranchBindingChange#runningBranchChange}).
     *
     * @param provider EDT's current-context provider (may be {@code null}: a detach that needs it refuses)
     * @param dependents the project's dependent extension projects; may throw, which refuses a detach
     *            that needs them
     */
    static String applyResolved(IInfobaseAssociationManager assocManager, IInfobaseAssociationContextProvider provider,
        Supplier<Collection<IProject>> dependents, IProject project, String branch, String applicationId,
        InfobaseReference ref, boolean attach, boolean setDefault)
    {
        BranchContexts.Resolution resolution = BranchContexts.resolve(branch);
        if (!resolution.ok())
        {
            return ToolResult.error(resolution.error()).toJson();
        }
        if (!BranchBindingLock.tryLock())
        {
            return ToolResult.error("Did not change the binding: " + BranchBindingLock.busyReason() //$NON-NLS-1$
                + ". Nothing was changed; retry.").toJson(); //$NON-NLS-1$
        }
        try
        {
            return applyLocked(new ProjectBindings(assocManager, provider, dependents, project), branch, applicationId,
                ref, attach, setDefault, resolution.target());
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }

}
