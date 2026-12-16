/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.referenceChange;
import static com.ditrix.edt.mcp.server.tools.git.BranchBindings.referenceOf;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.changedRefusal;
import static com.ditrix.edt.mcp.server.tools.git.BranchDetachFailures.readFailure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com.ditrix.edt.mcp.server.utils.BranchContexts;
import com.ditrix.edt.mcp.server.utils.git.AssociationStoreFile;

/** What {@link BranchBindingFile#checkWholeFile} found; the plan built from it re-checks what it relied on. */
final class WholeFileCheck
{
    private static final String EXTENSION_PROJECT = "extension project '"; //$NON-NLS-1$

    /** A refusal decided outright (a read failure, a referencing branch), or {@code null}. */
    String refusal;

    /** What the deletion would take besides the binding being removed. */
    final List<String> lost = new ArrayList<>();

    /** Whether a dependent extension project's binding is among {@link #lost}. */
    boolean dependentLost;

    /** Whether a persisted entry EDT does not show is among {@link #lost}. */
    boolean hiddenListed;

    /** Why the project's own file could not be checked, or {@code null}. */
    String ownProblem;

    /** The project's own file, checked to hold nothing but the binding being removed. */
    Path ownFile;

    /** Dependents' files EDT would delete, checked to hold nothing, with the project they belong to. */
    final Map<Path, IProject> emptyDependentFiles = new LinkedHashMap<>();

    /** Every dependent extension project the plan checked. */
    final List<IProject> plannedDependents = new ArrayList<>();

    /** Whether the context is a legacy short key, which is never anyone's current context. */
    boolean legacyKey;

    /**
     * Dependents whose file holds something but EDT keeps it because they read the context now: they must
     * still read it right before the write.
     */
    final List<IProject> currentDependents = new ArrayList<>();

    /** The note explaining the entries EDT does not show, when any is listed. */
    String hiddenEntriesNote()
    {
        if (!hiddenListed)
        {
            return ""; //$NON-NLS-1$
        }
        return " An entry EDT does not show is still a record in the file: an infobase entry is a UUID no " //$NON-NLS-1$
            + "infobase registered in EDT has (EDT drops it when it reads the file, binds it again once a base " //$NON-NLS-1$
            + "with that UUID is registered, and drops it for good whenever it rewrites the file), and any " //$NON-NLS-1$
            + "other entry is a key EDT does not write."; //$NON-NLS-1$
    }

    /**
     * Re-reads, right before EDT's write of a whole-file deletion, what this check relied on: no stored branch
     * of the project may keep a reference to or from {@code ctx}, the dependents must still hold
     * ({@link #recheckDependents}), and - the last read, of the file the write deletes - the project's own
     * file must still hold nothing but {@code uuid}.
     *
     * @return the refusal when that no longer holds, otherwise {@code null}
     */
    String recheck(IInfobaseAssociationManager assocManager, IInfobaseAssociationContextProvider provider,
        Supplier<Collection<IProject>> dependents, IProject project, InfobaseAssociationContext ctx, String label,
        UUID uuid)
    {
        try
        {
            String referenceNow = referenceChange(assocManager, project, ctx);
            if (referenceNow != null)
            {
                return changedRefusal(label, referenceNow);
            }
        }
        catch (RuntimeException e)
        {
            return readFailure(project, label, e);
        }
        String dependentsChanged = recheckDependents(assocManager, provider, dependents, project, ctx, label);
        if (dependentsChanged != null)
        {
            return dependentsChanged;
        }
        try
        {
            if (!Files.isRegularFile(ownFile))
            {
                return changedRefusal(label, "its binding file is gone"); //$NON-NLS-1$
            }
            List<String> now = AssociationStoreFile.entriesBesides(ownFile, Set.of(uuid));
            if (!now.isEmpty())
            {
                return changedRefusal(label, "its binding file now also holds: " + String.join(", ", now)); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        catch (RuntimeException | IOException e)
        {
            return readFailure(project, label, e);
        }
        return null;
    }

    /**
     * Re-reads, right before EDT's write, what the dependents' part of this check relied on
     * ({@link DependentBindings#checkDependents}), in this order:
     * <ol>
     * <li>no dependent extension project the plan did not check;</li>
     * <li>the branch each dependent reads now - the slow part, a question to EDT per project, so it comes before
     * the files. EDT keeps the file of a dependent that reads {@code ctx}, whatever it holds; a dependent the
     * plan spared because it read {@code ctx} must still read it - a checkout of the extension in between would
     * make EDT delete its file. A legacy key is never anyone's current context, so none is read for it;</li>
     * <li>then the file of each dependent EDT would delete whose file the plan found empty: it must still hold
     * nothing, with no reference of the dependent for {@code ctx}. Its branch is not needed for that - an empty
     * file loses nothing whichever branch the extension reads - so one EDT cannot name is judged by its
     * file.</li>
     * </ol>
     *
     * @return the refusal when that no longer holds, otherwise {@code null}
     */
    String recheckDependents(IInfobaseAssociationManager assocManager,
        IInfobaseAssociationContextProvider provider, Supplier<Collection<IProject>> dependents, IProject project,
        InfobaseAssociationContext ctx, String label)
    {
        try
        {
            for (IProject dependent : dependents.get())
            {
                if (!plannedDependents.contains(dependent))
                {
                    return changedRefusal(label, EXTENSION_PROJECT + dependent.getName()
                        + "' now depends on this project"); //$NON-NLS-1$
                }
            }
            Set<IProject> readingCtx = new HashSet<>();
            String changed = recheckContexts(provider, ctx, label, readingCtx);
            if (changed != null)
            {
                return changed;
            }
            return recheckEmptyFiles(assocManager, ctx, label, readingCtx);
        }
        catch (RuntimeException | IOException e)
        {
            return readFailure(project, label, e);
        }
    }

    private String recheckContexts(IInfobaseAssociationContextProvider provider, InfobaseAssociationContext ctx,
        String label, Set<IProject> readingCtx)
    {
        for (IProject dependent : plannedDependents)
        {
            boolean spared = currentDependents.contains(dependent);
            if (legacyKey || !spared && !emptyDependentFiles.containsValue(dependent))
            {
                continue;
            }
            BranchContexts.Current now = BranchContexts.current(provider, dependent);
            if (now.ok() && ctx.equals(now.context()))
            {
                readingCtx.add(dependent);
            }
            else if (spared)
            {
                return !now.ok() ? now.error()
                    : changedRefusal(label, EXTENSION_PROJECT + dependent.getName()
                        + "' no longer reads this branch (it reads '" + BranchContexts.displayName(now.context()) //$NON-NLS-1$
                        + "' now), so EDT would delete the binding it keeps for this branch"); //$NON-NLS-1$
            }
        }
        return null;
    }

    private String recheckEmptyFiles(IInfobaseAssociationManager assocManager, InfobaseAssociationContext ctx,
        String label, Set<IProject> readingCtx) throws IOException
    {
        for (Map.Entry<Path, IProject> dependentFile : emptyDependentFiles.entrySet())
        {
            if (readingCtx.contains(dependentFile.getValue()))
            {
                continue;
            }
            String extension = dependentFile.getValue().getName();
            List<String> dependentNow = AssociationStoreFile.entriesBesides(dependentFile.getKey(), Set.of());
            if (!dependentNow.isEmpty())
            {
                return changedRefusal(label, "the binding file of extension project '" //$NON-NLS-1$
                    + extension + "' now holds: " + String.join(", ", dependentNow)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            InfobaseAssociationContext dependentReference = referenceOf(assocManager, dependentFile.getValue(),
                ctx);
            if (dependentReference != null)
            {
                return changedRefusal(label, EXTENSION_PROJECT + extension
                    + "' now keeps its binding here as a reference to branch '" //$NON-NLS-1$
                    + BranchContexts.displayName(dependentReference) + "'"); //$NON-NLS-1$
            }
        }
        return null;
    }
}
