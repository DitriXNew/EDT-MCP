// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.NotReadyReason;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;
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
    private static final String EDITORS_UNVERIFIED = "Could not verify unsaved text in module editors. Wait until " //$NON-NLS-1$
        + "EDT has started and its window responds. If this repeats, ask the user to save any edits and " //$NON-NLS-1$
        + "restart EDT"; //$NON-NLS-1$
    private static final String IDLE_EDITOR = " (if such an editor shows no unsaved changes, close it)"; //$NON-NLS-1$
    private static final int MAX_NAMED_MODULES = 10;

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
        Set<String> guarded = new HashSet<>();
        Set<String> dirty = new TreeSet<>();
        Set<String> unknown = new TreeSet<>();
        for (IProject project : projects)
        {
            inspectModel(project, context, guarded, dirty, unknown);
        }
        List<String> edits = new ArrayList<>();
        List<String> unverified = new ArrayList<>();
        if (!dirty.isEmpty())
        {
            edits.add("Unsaved EDT model changes in '" + String.join("', '", dirty) + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (!unknown.isEmpty())
        {
            unverified.add("Could not verify unsaved EDT model changes in '" //$NON-NLS-1$
                + String.join("', '", unknown) + "'. " + RETRY); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!guarded.isEmpty())
        {
            try
            {
                String modules = unsavedModules(guarded, SavedModuleSource.dirtyModuleUris(guarded));
                if (modules != null)
                {
                    edits.add(modules);
                }
            }
            catch (RuntimeException | LinkageError e) // A failed editor check is not a clean editor. Never echo its text.
            {
                Log.warning("Cannot list unsaved module editors before Git: " + e.getClass().getName()); //$NON-NLS-1$
                unverified.add(EDITORS_UNVERIFIED);
            }
        }
        boolean edited = !edits.isEmpty();
        edits.addAll(unverified);
        return edits.isEmpty() ? null : new Refusal(String.join(". ", edits), edited); //$NON-NLS-1$
    }

    /** Adds a project that may have a model to {@code guarded}, and to {@code dirty} or {@code unknown} by its state. */
    private static void inspectModel(IProject project, Function<IProject, NotReadyReason> context, Set<String> guarded,
        Set<String> dirty, Set<String> unknown)
    {
        try
        {
            if (!project.isOpen())
            {
                return;
            }
            Boolean applicable = ProjectStateChecker.hasBmModelProjectNature(project);
            if (Boolean.FALSE.equals(applicable))
            {
                return;
            }
            guarded.add(project.getName());
            if (applicable == null)
            {
                unknown.add(project.getName());
                return;
            }
            var resolution = BmModelResolver.resolve(project);
            if (!resolution.isAvailable())
            {
                if (resolution.isRegistrationUnknown()
                    || context.apply(project) != NotReadyReason.CONTEXT_NOT_STARTED)
                {
                    unknown.add(project.getName());
                }
                return;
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

    /** Names the modules of {@code projects} by their address, never by a file system path; {@code null} for none. */
    private static String unsavedModules(Set<String> projects, List<URI> dirtyModules)
    {
        Map<String, Set<String>> byProject = new TreeMap<>();
        for (URI uri : dirtyModules)
        {
            var path = new Path(uri.toPlatformString(true));
            if (projects.contains(path.segment(0)))
            {
                byProject.computeIfAbsent(path.segment(0), name -> new TreeSet<>())
                    .add(ModuleAddressAnswer.ofPath(path.removeFirstSegments(1).toString()).label());
            }
        }
        if (byProject.isEmpty())
        {
            return null;
        }
        List<String> shown = new ArrayList<>();
        int left = MAX_NAMED_MODULES;
        int total = 0;
        for (var entry : byProject.entrySet())
        {
            var labels = entry.getValue().stream().limit(left).toList();
            if (!labels.isEmpty())
            {
                shown.add("'" + entry.getKey() + "': " + String.join(", ", labels)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            left -= labels.size();
            total += entry.getValue().size();
        }
        return "Unsaved module editors in " + String.join("; ", shown) //$NON-NLS-1$ //$NON-NLS-2$
            + (total > MAX_NAMED_MODULES ? " and " + (total - MAX_NAMED_MODULES) + " more" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + IDLE_EDITOR;
    }
}
