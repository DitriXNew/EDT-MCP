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

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.NotReadyReason;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.UnsavedModelContexts;
import com.ditrix.edt.mcp.server.utils.WorkHold;

/** Refuses a work tree rewrite before Git can replace the files under unsaved EDT editors. */
public final class GitModelGuard
{
    private static final String CHECK = "Check unsaved EDT model changes before Git"; //$NON-NLS-1$
    private static final String SAVE = "save or discard the edits in EDT"; //$NON-NLS-1$
    private static final String RETRY = "Check list_projects and wait briefly for 'ready'. If a project's model " //$NON-NLS-1$
        + "stays unreadable, ask the user to save any edits first, then " + BmModelResolver.MODEL_RECOVERY; //$NON-NLS-1$
    private static final String UNVERIFIED = "Could not verify unsaved EDT model changes in this work tree. " + RETRY; //$NON-NLS-1$

    private GitModelGuard()
    {
    }

    /** A known refusal before entering Git, including when a queued checkout discovers it. */
    public static final class Refusal extends IllegalStateException implements Refusals.Marker
    {
        private static final long serialVersionUID = 1L;
        private final boolean dirty;

        Refusal(String reason)
        {
            this(reason, false);
        }

        private Refusal(String reason, boolean dirty)
        {
            super(reason);
            this.dirty = dirty;
        }

        public String nothingChanged(String tool)
        {
            return dirty ? GitCheckoutJobs.nothingChanged(tool, getMessage(),
                McpConstants.NOTHING_RAN + " " + AgentTexts.askUserThenRetry(SAVE)) //$NON-NLS-1$
                : GitCheckoutJobs.nothingChanged(tool, getMessage());
        }

        /** The ref already exists. Never tell the caller to repeat the creation. */
        public String afterCreation()
        {
            return dirty ? getMessage() + ". Ask the user to " + SAVE : getMessage(); //$NON-NLS-1$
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
            return e.nothingChanged(tool);
        }
    }

    /** EGit checks out the addressed project and its siblings, excluding nested repositories. */
    static void checkCheckout(IProject addressed, File workTree)
    {
        check(HostKind.current(),
            () -> GitCheckoutRefresh.projectsToRefresh(addressed, WorkTreeProjects.checkedOutWith(workTree)));
    }

    /** Native Git can recurse into submodules. Cover every project its post-command refresh visits. */
    public static void checkCommand(File workTree)
    {
        check(HostKind.current(), () -> WorkTreeProjects.inside(workTree));
    }

    // A lock holder must never wait indefinitely for model access. Only the read can outlive this wait.
    static void check(HostKind host, Supplier<List<IProject>> projects)
    {
        if (host != HostKind.WINDOWED)
        {
            return;
        }
        AtomicReference<Refusal> reason = new AtomicReference<>();
        BoundedJob.Result read;
        try
        {
            read = WorkHold.observing(() -> BoundedJob.run(CHECK, 10_000L, monitor -> reason.set(
                refusal(projects.get(), project -> ProjectStateChecker.checkProjectState(project).getReason()))));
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
            throw reason.get();
        }
    }

    /** Inspect one model per read transaction. Never nest transactions or keep one across Git or a refresh. */
    static Refusal refusal(List<IProject> projects, Function<IProject, NotReadyReason> context)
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
                if (applicable == null)
                {
                    unknown.add(project.getName());
                    continue;
                }
                var resolution = BmModelResolver.resolve(project);
                if (!resolution.isAvailable())
                {
                    if (resolution.isRegistrationUnknown()
                        || context.apply(project) != NotReadyReason.CONTEXT_NOT_STARTED)
                    {
                        unknown.add(project.getName());
                    }
                    continue;
                }
                var model = resolution.getModel();
                var result = BmTransactions.read(model, CHECK, (tx, monitor) ->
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
            + String.join("', '", dirty) + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        if (unknown.isEmpty())
        {
            return new Refusal(edits, true);
        }
        return new Refusal((edits.isEmpty() ? "" : edits + ". ") + "Could not verify unsaved EDT model changes in '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + String.join("', '", unknown) + "'. " + RETRY, !dirty.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
