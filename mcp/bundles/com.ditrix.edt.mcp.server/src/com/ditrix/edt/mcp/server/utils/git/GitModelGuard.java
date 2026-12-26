// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import java.io.File;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.UnsavedModelContexts;

/** Refuses a work tree rewrite before Git can replace the files under unsaved EDT editors. */
public final class GitModelGuard
{
    private static final String CHECK = "Check unsaved EDT model changes before Git"; //$NON-NLS-1$
    private static final String RETRY = "Check list_projects and retry once the projects are ready"; //$NON-NLS-1$
    private static final String UNVERIFIED = "Could not verify unsaved EDT model changes in this work tree. " + RETRY; //$NON-NLS-1$

    private GitModelGuard()
    {
    }

    /** A known refusal before entering Git, including when a queued checkout discovers it. */
    public static final class Refusal extends IllegalStateException implements Refusals.Marker
    {
        private static final long serialVersionUID = 1L;

        Refusal(String reason)
        {
            super(reason);
        }
    }

    /** Refuse in the call, in particular before create_git_branch creates a ref for a requested checkout. */
    public static String checkoutRefusal(String tool, IProject addressed, File workTree)
    {
        try
        {
            checkCheckout(addressed, workTree);
            return null;
        }
        catch (Refusal e)
        {
            return GitCheckoutJobs.nothingChanged(tool, e.getMessage());
        }
    }

    /** EGit checks out the addressed project and its siblings, excluding nested repositories. */
    static void checkCheckout(IProject addressed, File workTree)
    {
        check(() -> GitCheckoutRefresh.projectsToRefresh(addressed, WorkTreeProjects.checkedOutWith(workTree)));
    }

    /** Native Git can recurse into submodules. Cover every project its post-command refresh visits. */
    public static void checkCommand(File workTree)
    {
        check(() -> WorkTreeProjects.inside(workTree));
    }

    // A lock holder must never wait indefinitely for model access. Only the read can outlive this wait.
    private static void check(Supplier<List<IProject>> projects)
    {
        AtomicReference<String> reason = new AtomicReference<>();
        BoundedJob.Result read;
        try
        {
            read = BoundedJob.run(CHECK, 10_000L, monitor -> reason.set(
                refusal(projects.get(), project -> BmModelResolver.resolve(project).getModel())));
        }
        catch (RuntimeException e) // The job manager may already be shutting down.
        {
            throw new Refusal(UNVERIFIED);
        }
        if (!read.isSuccess())
        {
            throw new Refusal(UNVERIFIED);
        }
        if (reason.get() != null)
        {
            throw new Refusal(reason.get());
        }
    }

    /** Inspect one model per read transaction. Never nest transactions or keep one across Git or a refresh. */
    static String refusal(List<IProject> projects, Function<IProject, IBmModel> findModel)
    {
        Set<String> dirty = new TreeSet<>();
        Set<String> unknown = new TreeSet<>();
        for (IProject project : projects)
        {
            try
            {
                if (!project.isOpen())
                {
                    continue;
                }
                Boolean applicable = ProjectStateChecker.hasBmModelProjectNature(project);
                if (Boolean.FALSE.equals(applicable))
                {
                    continue;
                }
                IBmModel model = applicable == null ? null : findModel.apply(project);
                var result = model == null ? null : BmTransactions.read(model, CHECK, (tx, monitor) ->
                    UnsavedModelContexts.inspect(List.of(project), ignored -> model));
                if (result == null || !result.isVerified())
                {
                    unknown.add(project.getName());
                }
                else
                {
                    dirty.addAll(result.dirtyProjects());
                }
            }
            catch (RuntimeException e) // A closing model is unverified. Never echo platform exception text.
            {
                unknown.add(project.getName());
            }
        }
        if (dirty.isEmpty() && unknown.isEmpty())
        {
            return null;
        }
        String edits = dirty.isEmpty() ? "" : "Unsaved EDT model changes in '" //$NON-NLS-1$ //$NON-NLS-2$
            + String.join("', '", dirty) + "'. Save or discard the edits in EDT before retrying"; //$NON-NLS-1$ //$NON-NLS-2$
        if (unknown.isEmpty())
        {
            return edits;
        }
        return (edits.isEmpty() ? "" : edits + ". ") + "Could not verify unsaved EDT model changes in '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + String.join("', '", unknown) + "'. " + RETRY; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
