/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchBindingReport.result;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetach.planDetach;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.ACTION_ATTACH;
import static com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool.ACTION_DETACH;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationSettings;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.git.BranchDetach.DetachPlan;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.BranchContexts;

/** Applies one binding change under the branch lock, checking detach safety immediately before use. */
final class BranchBindingChange
{
    private BranchBindingChange()
    {
    }

    /** {@link SetBranchInfobaseTool#applyResolved} under {@link BranchBindingLock}. */
    static String applyLocked(IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents, IProject project,
        String branch, String applicationId, InfobaseReference ref, boolean attach, boolean setDefault,
        BranchContexts.Target target)
    {
        InfobaseAssociationContext ctx = target.context();
        String note = null;

        if (!attach)
        {
            DetachPlan plan = checkedDetach(assocManager, provider, dependents, project, applicationId, target, ref);
            if (plan.refusal() != null)
            {
                return ToolResult.error(plan.refusal()).toJson();
            }
            ctx = plan.context();
            note = plan.note();
        }

        try
        {
            if (attach)
            {
                assocManager.associate(project, ref, InfobaseAssociationSettings.alreadySynchronized(ctx));
                if (setDefault)
                {
                    note = setDefaultAfterAttach(assocManager, project, applicationId, ref, target);
                }
            }
            else
            {
                assocManager.dissociate(project, ref, ctx);
            }
        }
        catch (InfobaseAssociationException e)
        {
            String verb = attach ? ACTION_ATTACH : ACTION_DETACH;
            Log.error("set_branch_infobase: " + verb + " failed for branch '" + branch //$NON-NLS-1$ //$NON-NLS-2$
                + "', application '" + applicationId + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.error("Failed to " + verb + " application '" + applicationId + "' " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (attach ? "to" : "from") + " branch '" + branch + "': " + e.getMessage()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }

        return result(assocManager, project, ctx, branch, applicationId, attach, note);
    }

    private static DetachPlan checkedDetach(IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents, IProject project,
        String applicationId, BranchContexts.Target target, InfobaseReference ref)
    {
        String running = runningBranchChange(project, dependents);
        if (running != null)
        {
            return DetachPlan.refused(running);
        }
        DetachPlan plan = planDetach(assocManager, provider, dependents, project, applicationId, target, ref);
        if (plan.refusal() != null)
        {
            return plan;
        }
        running = runningBranchChange(project, dependents);
        if (running != null)
        {
            return DetachPlan.refused(running);
        }
        String changed = plan.recheck();
        if (changed != null)
        {
            return DetachPlan.refused(changed);
        }
        return plan;
    }

    /**
     * The refusal of a detach while a branch change of this server is still running for the project or one of its
     * dependent extension projects ({@link BranchBindingLock#awaitOrTrack}: a checkout Job, or the refresh after a
     * {@code git} checkout, that outlived its bounded wait), or {@code null}. When it lands it changes the branch
     * EDT reads, and with it what EDT's write deletes, so neither the plan nor the re-check could rely on what
     * they read. Checked before the plan and again before the re-check. The second check cannot fire today: a change
     * is recorded only under {@link BranchBindingLock}, which the detach holds across the plan and the re-check; it
     * guards against a change recorded reentrantly from the planning thread (the lock is reentrant), which is what
     * its pin exercises. The dependents are listed only while such
     * a change is recorded; when they cannot be listed then, any recorded change refuses.
     */
    private static String runningBranchChange(IProject project, Supplier<Collection<IProject>> dependents)
    {
        if (!BranchBindingLock.anyInFlight())
        {
            return null;
        }
        List<String> names = new ArrayList<>();
        names.add(project.getName());
        try
        {
            for (IProject dependent : dependents.get())
            {
                names.add(dependent.getName());
            }
        }
        catch (RuntimeException e) // NOSONAR fail closed: a dependent that cannot be listed cannot be ruled out
        {
            String running = BranchBindingLock.inFlightAmong(names);
            return BranchBindingLock.inFlightRefusal(running);
        }
        String running = BranchBindingLock.inFlightAmong(names);
        return running == null ? null : BranchBindingLock.inFlightRefusal(running);
    }

    /**
     * Records the requested default after a successful attach. EDT refuses a default for a branch that
     * is not checked out, unless the checked-out branch already has this base bound
     * ({@link BranchContexts#defaultNotSetNote}); the attach then stands, and the
     * refusal is returned as the answer's note instead of turning a done attach into a failure.
     *
     * @return {@code null} when the default was recorded, otherwise the note for the answer
     */
    private static String setDefaultAfterAttach(IInfobaseAssociationManager assocManager, IProject project,
        String applicationId, InfobaseReference ref, BranchContexts.Target target)
    {
        try
        {
            assocManager.setDefaultInfobase(project, ref, target.context());
            return null;
        }
        catch (IllegalArgumentException e)
        {
            // EDT's refusal (the base is not bound to the checked-out branch): a remedy, not a fault.
            return BranchContexts.defaultNotSetNote(applicationId, target, e);
        }
        catch (InfobaseAssociationException e)
        {
            Log.error("set_branch_infobase: setDefault failed for branch '" + target.shortName() //$NON-NLS-1$
                + "', application '" + applicationId + "'", e); //$NON-NLS-1$ //$NON-NLS-2$
            return BranchContexts.defaultNotSetNote(applicationId, target, e);
        }
    }
}
