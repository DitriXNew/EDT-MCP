/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.ownFileProblem;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.readFailure;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.referencingLabel;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.sharesAnotherBranchRefusal;
import static com.ditrix.edt.mcp.server.tools.git.DependentBindings.checkDependents;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.git.AssociationStoreFile;

/** Checks everything in a project binding file before planning its removal. */
final class BranchBindingFile
{
    private BranchBindingFile()
    {
    }

    /**
     * What deleting the whole binding file of {@code ctx} would take besides the binding being removed - read
     * from both sources, because neither alone shows it all:
     * <ul>
     * <li>EDT's read ({@code getAssociation}, {@code getAssociationContexts}): the other infobases bound
     * there, the branches that keep their binding as a reference to this one, and the dependent extension
     * projects bound there. It shows only infobases EDT can resolve.</li>
     * <li>The persisted files, located as EDT locates them ({@link AssociationStoreFile}): every entry EDT
     * does not show - a UUID no registered infobase has (stale: EDT drops it on every read, but it is still
     * a record, and it binds again once a base with that UUID is registered), a value it cannot parse, a
     * key it does not write. The project's own file must be found where EDT keeps it, since EDT shows the
     * binding there; a dependent without a working location has no file EDT could delete.</li>
     * </ul>
     * A dependent extension project counts only when its own current context differs from {@code ctx}
     * (EDT deletes its file only then); a legacy key is never anyone's current context.
     *
     * @param legacyKey whether the file is the one of the target's legacy short key rather than of its context
     * @param current the context EDT reads now for the project ({@code null} for a legacy key: only used to
     *            word the referencing-branch refusal)
     */
    static WholeFileCheck checkWholeFile(ProjectBindings bindings, String applicationId, BranchContexts.Target target,
        UUID uuid, List<InfobaseReference> inContext, boolean legacyKey, InfobaseAssociationContext current)
    {
        IInfobaseAssociationManager assocManager = bindings.assocManager();
        IProject project = bindings.project();
        InfobaseAssociationContext ctx = legacyKey ? target.legacyContext() : target.context();
        WholeFileCheck check = new WholeFileCheck();
        String label = legacyKey ? target.shortName() : target.fullRef();
        String ownFile = legacyKey ? "this key's binding file" : "this branch's binding file"; //$NON-NLS-1$ //$NON-NLS-2$
        String under = legacyKey ? "under this key" : "to this branch"; //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            checkReferences(check, assocManager.getAssociationContexts(project), applicationId, target,
                ctx, current, ownFile);
            if (check.refusal != null)
            {
                return check;
            }
            Set<UUID> known = knownBindings(check, uuid, inContext);
            checkOwnFile(check, project, ctx, applicationId, label, ownFile, known);
            checkDependents(check, assocManager, bindings.provider(), bindings.dependents(), ctx, legacyKey, under);
        }
        catch (RuntimeException | IOException e)
        {
            check.refusal = readFailure(project, label, e);
        }
        return check;
    }

    private static void checkReferences(WholeFileCheck check, Collection<InfobaseAssociationContext> contexts,
        String applicationId, BranchContexts.Target target, InfobaseAssociationContext ctx,
        InfobaseAssociationContext current, String ownFile)
    {
        if (contexts == null)
        {
            return;
        }
        for (InfobaseAssociationContext stored : contexts)
        {
            if (stored == null || stored.getReference().isEmpty())
            {
                continue;
            }
            InfobaseAssociationContext referenced = stored.getReference().get();
            if (ctx.getContext().equals(stored.getContext()))
            {
                check.refusal = sharesAnotherBranchRefusal(applicationId, target, referenced, current);
                return;
            }
            if (ctx.getContext().equals(referenced.getContext()))
            {
                check.lost.add("the binding of branch '" + referencingLabel(stored) //$NON-NLS-1$
                    + "', which shares " + ownFile); //$NON-NLS-1$
            }
        }
    }

    private static Set<UUID> knownBindings(WholeFileCheck check, UUID uuid, List<InfobaseReference> inContext)
    {
        Set<UUID> known = new HashSet<>();
        known.add(uuid);
        for (InfobaseReference sibling : inContext)
        {
            if (!uuid.equals(sibling.getUuid()))
            {
                check.lost.add("infobase '" + sibling.getName() + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (sibling.getUuid() != null)
            {
                known.add(sibling.getUuid());
            }
        }
        return known;
    }

    private static void checkOwnFile(WholeFileCheck check, IProject project, InfobaseAssociationContext ctx,
        String applicationId, String label, String ownFile, Set<UUID> known) throws IOException
    {
        Path own = AssociationStoreFile.locate(project, ctx);
        if (own == null)
        {
            check.ownProblem = ownFileProblem(applicationId, label, "the project has no EDT working location"); //$NON-NLS-1$
        }
        else if (!Files.isRegularFile(own))
        {
            check.ownProblem = ownFileProblem(applicationId, label,
                "its binding file is not where EDT keeps it (" + own + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            check.ownFile = own;
            for (String entry : AssociationStoreFile.entriesBesides(own, known))
            {
                check.lost.add("an entry EDT does not show in " + ownFile + ": " + entry); //$NON-NLS-1$ //$NON-NLS-2$
                check.hiddenListed = true;
            }
        }
    }
}
