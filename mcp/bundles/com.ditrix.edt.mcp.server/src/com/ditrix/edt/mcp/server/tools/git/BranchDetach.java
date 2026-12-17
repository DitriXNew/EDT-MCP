/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchBindingFile.checkWholeFile;
import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.boundInfobases;
import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.containsUuid;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.changedRefusal;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.readFailure;
import static com.ditrix.edt.mcp.server.tools.git.DependentBindings.checkDependents;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.BranchContexts;

/** Plans detachment according to the context EDT will actually remove. */
final class BranchDetach
{
    private static final String APPLICATION = "Application '"; //$NON-NLS-1$
    private static final String BRANCH = "Branch '"; //$NON-NLS-1$

    private BranchDetach()
    {
    }

    /**
     * Decides, before anything changes, where a detach dissociates and whether it may (#656).
     * <ul>
     * <li>"Bound" is decided by UUID, the key EDT's {@code dissociate} matches by; a same-named base with
     * another UUID is not bound. A base without a UUID cannot be matched and is refused.</li>
     * <li>The branch's own context {@code refs/heads/<branch>} wins; the legacy short key is the
     * fallback, as before.</li>
     * <li>When the branch's context is the one EDT reads now, EDT rewrites the file without this binding,
     * but it still deletes the same-named file of every dependent extension project whose own current
     * context differs (one in another repository, or one EDT sees no repository for); the detach runs only
     * when those files hold nothing ({@link #planCurrentBranchDetach}).</li>
     * <li>Otherwise - a branch that is not checked out, and always a legacy short key, which is never the
     * current context - EDT deletes the context's whole binding file, and the same-named file of every
     * dependent extension project whose own current context differs, when it holds a synchronization for
     * the project, which on a running EDT it practically always does. The detach then runs only when that
     * deletion can take nothing else ({@link BranchBindingFile#checkWholeFile}).</li>
     * <li>Any failure to read one of these facts refuses the detach: nothing after the call shows a loss
     * (EDT logs none), so an unread fact cannot be reported later.</li>
     * </ul>
     * What the plan relied on is re-checked right before EDT's write ({@link DetachPlan#recheck()}); the
     * window that remains is named at {@link com.ditrix.edt.mcp.server.utils.BranchBindingLock}.
     */
    static DetachPlan planDetach(IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents, IProject project,
        String applicationId, BranchContexts.Target target, InfobaseReference ref)
    {
        UUID uuid = ref.getUuid();
        if (uuid == null)
        {
            return DetachPlan.refused(APPLICATION + applicationId + "' has an infobase without a UUID; EDT " //$NON-NLS-1$
                + "matches bindings by UUID, so it cannot be told which binding to remove. Nothing was changed."); //$NON-NLS-1$
        }
        InfobaseAssociationContext ctx = target.context();
        List<InfobaseReference> inBranch;
        try
        {
            inBranch = boundInfobases(assocManager, project, ctx);
        }
        catch (RuntimeException e)
        {
            return DetachPlan.refused(readFailure(project, target.fullRef(), e));
        }
        if (containsUuid(inBranch, uuid))
        {
            return planBranchDetach(assocManager, provider, dependents, project, applicationId, target, uuid,
                inBranch);
        }

        InfobaseAssociationContext legacy = target.legacyContext();
        if (legacy != null)
        {
            List<InfobaseReference> inLegacy;
            try
            {
                inLegacy = boundInfobases(assocManager, project, legacy);
            }
            catch (RuntimeException e)
            {
                return DetachPlan.refused(readFailure(project, target.shortName(), e));
            }
            if (containsUuid(inLegacy, uuid))
            {
                return planLegacyDetach(assocManager, dependents, project, applicationId, target, uuid, inLegacy);
            }
        }
        return DetachPlan.refused(APPLICATION + applicationId + "' is not bound to branch '" //$NON-NLS-1$
            + target.shortName() + "' (context '" + target.fullRef() + "'), nor under the legacy " //$NON-NLS-1$ //$NON-NLS-2$
            + "short key '" + target.shortName() + "'; nothing to detach. Use list_git_branches " //$NON-NLS-1$ //$NON-NLS-2$
            + "to see current bindings."); //$NON-NLS-1$
    }

    /** The detach of a binding stored under the branch's own context; see {@link #planDetach}. */
    static DetachPlan planBranchDetach(IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents, IProject project,
        String applicationId, BranchContexts.Target target, UUID uuid, List<InfobaseReference> inBranch)
    {
        InfobaseAssociationContext ctx = target.context();
        BranchContexts.Current current = BranchContexts.current(provider, project);
        if (!current.ok())
        {
            return DetachPlan.refused(current.error());
        }
        InfobaseAssociationContext readNow = current.context();
        if (ctx.equals(readNow))
        {
            return planCurrentBranchDetach(assocManager, provider, dependents, project, applicationId, target,
                readNow);
        }

        WholeFileCheck check = checkWholeFile(assocManager, provider, dependents, project, applicationId, target,
            ctx, uuid, inBranch, false, readNow);
        if (check.refusal != null)
        {
            return DetachPlan.refused(check.refusal);
        }
        if (!check.lost.isEmpty())
        {
            return DetachPlan.refused(BRANCH + target.shortName() + "' is not checked out. EDT may remove a " //$NON-NLS-1$
                + "binding from a branch that is not checked out by deleting the branch's whole binding file, " //$NON-NLS-1$
                + "so detaching application '" + applicationId + "' here may also remove: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join("; ", check.lost) + ". Nothing was changed. " //$NON-NLS-1$ //$NON-NLS-2$
                + notCheckedOutRemedy(target, readNow, check.dependentLost) + check.hiddenEntriesNote());
        }
        if (check.ownProblem != null)
        {
            return DetachPlan.refused(check.ownProblem);
        }
        return DetachPlan.of(ctx, BRANCH + target.shortName() + "' is not checked out, and EDT may remove a " //$NON-NLS-1$
            + "binding from such a branch by deleting its whole binding file; that file held no other " //$NON-NLS-1$
            + "binding, so no other binding was removed.", //$NON-NLS-1$
            () -> check.recheck(assocManager, provider, dependents, project, ctx, target.fullRef(), uuid));
    }

    /**
     * The detach of a binding from the branch EDT reads now; see {@link #planDetach}. EDT rewrites this
     * project's file without the binding, but it still deletes the same-named file of each dependent extension
     * project whose own current context differs (one in another repository, or one EDT sees no repository for),
     * so those files are checked as every whole-file deletion is ({@link DependentBindings#checkDependents}). The re-check right
     * before EDT's write re-checks the dependents ({@link WholeFileCheck#recheckDependents}) and then, as its last
     * read, requires that EDT still reads this branch for the project - after a checkout the write would delete
     * this project's whole file.
     */
    static DetachPlan planCurrentBranchDetach(IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents, IProject project,
        String applicationId, BranchContexts.Target target, InfobaseAssociationContext readNow)
    {
        InfobaseAssociationContext ctx = target.context();
        WholeFileCheck check = new WholeFileCheck();
        try
        {
            checkDependents(check, assocManager, provider, dependents, ctx, false, "to this branch"); //$NON-NLS-1$
        }
        catch (RuntimeException | IOException e)
        {
            return DetachPlan.refused(readFailure(project, target.fullRef(), e));
        }
        if (check.refusal != null)
        {
            return DetachPlan.refused(check.refusal);
        }
        if (!check.lost.isEmpty())
        {
            return DetachPlan.refused(BRANCH + target.shortName() + "' is the branch EDT reads now, so EDT keeps " //$NON-NLS-1$
                + "this project's other bindings to it, but it deletes the same-named binding file of each dependent " //$NON-NLS-1$
                + "extension project that does not read this branch now (one in another repository, or one EDT sees " //$NON-NLS-1$
                + "no git repository for), so detaching application '" + applicationId + "' here would also remove: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join("; ", check.lost) + ". Nothing was changed. EDT keeps such a file only while the " //$NON-NLS-1$ //$NON-NLS-2$
                + "extension project reads this same branch (the branch checked out in its own repository)." //$NON-NLS-1$
                + check.hiddenEntriesNote());
        }
        return DetachPlan.of(ctx, null, () -> {
            String dependentsChanged = check.recheckDependents(assocManager, provider, dependents, project, ctx,
                target.fullRef());
            return dependentsChanged != null ? dependentsChanged
                : checkoutUnchanged(provider, project, target, readNow);
        });
    }

    /**
     * The way out of a refused detach from a branch that is not checked out.
     * <ul>
     * <li>A checkout helps only when EDT maps the project to a repository. When the context EDT reads now is
     * {@code empty()}, EDT reads the project-level bindings and no checkout makes the branch the one it
     * reads (a repository EGit does not map, even one {@code GitRepositoryResolver} finds), so checkout
     * advice there could never work.</li>
     * <li>After a checkout EDT rewrites this project's file without the binding, but it still deletes the
     * same-named file of a dependent extension project whose own current context does not follow the
     * checkout (another repository), so that detach is refused too ({@link #planCurrentBranchDetach}). So
     * "only this binding" is claimed only when no dependent binding was listed; otherwise the advice says
     * the detach from the checked-out branch goes through only once such an extension reads that branch
     * too.</li>
     * </ul>
     */
    private static String notCheckedOutRemedy(BranchContexts.Target target, InfobaseAssociationContext current,
        boolean dependentLost)
    {
        if (current.getContext().isEmpty())
        {
            return "EDT does not see a git repository for this project (it reads the project's own bindings, " //$NON-NLS-1$
                + "not a branch's), so no checkout makes branch '" + target.shortName() + "' the one it reads, " //$NON-NLS-1$ //$NON-NLS-2$
                + "and this binding cannot be removed alone until EDT sees the repository."; //$NON-NLS-1$
        }
        String remedy = "Check the branch out (switch_git_branch '" + target.shortName() //$NON-NLS-1$
            + "') and detach again: from the checked-out branch EDT "; //$NON-NLS-1$
        if (!dependentLost)
        {
            return remedy + "removes only this binding."; //$NON-NLS-1$
        }
        return remedy + "keeps this project's other bindings, but it still deletes the binding file of a dependent " //$NON-NLS-1$
            + "extension project listed above that does not follow the checkout (one in another repository), so that " //$NON-NLS-1$
            + "detach is refused as well unless the extension reads this branch too."; //$NON-NLS-1$
    }

    /**
     * The detach of a binding stored under the legacy short key; see {@link #planDetach}. EDT never reads a
     * legacy key, so it is never the current context and EDT always removes a binding from it by deleting
     * its whole file. A legacy entry is dead and harmless where it is, so the detach goes through only when
     * it deletes nothing but this binding, and is refused otherwise: no call can remove one binding of such
     * a file without the others.
     */
    static DetachPlan planLegacyDetach(IInfobaseAssociationManager assocManager,
        Supplier<Collection<IProject>> dependents, IProject project, String applicationId,
        BranchContexts.Target target, UUID uuid, List<InfobaseReference> inLegacy)
    {
        InfobaseAssociationContext legacy = target.legacyContext();
        WholeFileCheck check = checkWholeFile(assocManager, null, dependents, project, applicationId, target, legacy,
            uuid, inLegacy, true, null);
        if (check.refusal != null)
        {
            return DetachPlan.refused(check.refusal);
        }
        if (!check.lost.isEmpty())
        {
            return DetachPlan.refused(APPLICATION + applicationId + "' is bound only under the legacy short " //$NON-NLS-1$
                + "key '" + target.shortName() + "' (written by an older version of this tool), not under '" //$NON-NLS-1$ //$NON-NLS-2$
                + target.fullRef() + "'. EDT never reads legacy entries: they are dead and harmless where they " //$NON-NLS-1$
                + "are. But EDT removes a binding from such a key by deleting the key's whole binding file, so " //$NON-NLS-1$
                + "detaching it would also remove: " + String.join("; ", check.lost) //$NON-NLS-1$ //$NON-NLS-2$
                + ". There is no way to remove one binding of such a file without the others, so nothing was " //$NON-NLS-1$
                + "changed; leave the legacy entry in place." + check.hiddenEntriesNote()); //$NON-NLS-1$
        }
        if (check.ownProblem != null)
        {
            return DetachPlan.refused(check.ownProblem);
        }
        return DetachPlan.of(legacy, "Removed the binding stored under the legacy short key '" + target.shortName() //$NON-NLS-1$
            + "' (written by an older version of this tool; EDT never read it as a branch " //$NON-NLS-1$
            + "context). No binding existed under '" + target.fullRef() + "'. That key's binding file held no " //$NON-NLS-1$ //$NON-NLS-2$
            + "other binding, so no other binding was removed.", //$NON-NLS-1$
            () -> check.recheck(assocManager, null, dependents, project, legacy, target.shortName(), uuid));
    }

    /** The re-check of a detach from the branch EDT reads now: EDT must still read it. */
    private static String checkoutUnchanged(IInfobaseAssociationContextProvider provider, IProject project,
        BranchContexts.Target target, InfobaseAssociationContext readNow)
    {
        BranchContexts.Current now = BranchContexts.current(provider, project);
        if (!now.ok())
        {
            return now.error();
        }
        if (!readNow.equals(now.context()))
        {
            return changedRefusal(target.fullRef(), "the branch EDT reads for this project changed from '" //$NON-NLS-1$
                + BranchContexts.displayName(readNow) + "' to '" + BranchContexts.displayName(now.context()) + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * The outcome of {@link #planDetach}: the context to dissociate in, the answer's note and the re-check to
     * run right before EDT's write - or a refusal.
     */
    static final class DetachPlan
    {
        private final InfobaseAssociationContext context;

        private final String note;

        private final String refusal;

        private final Supplier<String> recheck;

        private DetachPlan(InfobaseAssociationContext context, String note, String refusal, Supplier<String> recheck)
        {
            this.context = context;
            this.note = note;
            this.refusal = refusal;
            this.recheck = recheck;
        }

        static DetachPlan of(InfobaseAssociationContext context, String note, Supplier<String> recheck)
        {
            return new DetachPlan(context, note, null, recheck);
        }

        static DetachPlan refused(String refusal)
        {
            return new DetachPlan(null, null, refusal, null);
        }

        InfobaseAssociationContext context()
        {
            return context;
        }

        String note()
        {
            return note;
        }

        String refusal()
        {
            return refusal;
        }

        /**
         * Runs the re-check, under the same lock as the plan and EDT's write, right before the write: what the
         * plan relied on must still hold.
         *
         * @return the refusal when it no longer holds, otherwise {@code null}
         */
        String recheck()
        {
            return recheck == null ? null : recheck.get();
        }
    }
}
