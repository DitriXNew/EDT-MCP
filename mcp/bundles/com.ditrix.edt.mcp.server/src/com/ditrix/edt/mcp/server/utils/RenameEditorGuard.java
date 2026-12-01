// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HostKind;

/** Prevents EDT's native rename planner from saving unrelated, unfinished editor changes. */
public final class RenameEditorGuard
{
    static final String UNVERIFIED =
        "Could not verify unsaved editor changes for the affected EDT models. Nothing was renamed or saved. " //$NON-NLS-1$
            + "Retry once the projects finish loading. If verification still fails, check get_server_status."; //$NON-NLS-1$

    private RenameEditorGuard()
    {
    }

    static Collection<IProject> dependents(IProject project)
    {
        var activator = Activator.getDefault();
        return activator == null || activator.getV8ProjectManager() == null ? null
            : IDependentProject.getDependent(project, activator.getV8ProjectManager().getProjects());
    }

    /** A successful check retains the exact immutable project set that was inspected. */
    public record Verification(List<IProject> projects, String refusal)
    {
        public Verification
        {
            projects = List.copyOf(projects);
        }
    }

    public static Verification verify(IProject project, Collection<IProject> alreadyDiscovered)
    {
        return verify(HostKind.current(), project, alreadyDiscovered, RenameEditorGuard::dependents, affected -> {
            var resolution = BmModelResolver.resolve(affected);
            return resolution.isAvailable() ? resolution.getModel() : null;
        });
    }

    static String refusal(HostKind host, IProject project,
        Function<IProject, Collection<IProject>> findDependents, Function<IProject, IBmModel> findModel)
    {
        return refusal(host, project, List.of(), findDependents, findModel);
    }

    static String refusal(HostKind host, IProject project, Collection<IProject> alreadyDiscovered,
        Function<IProject, Collection<IProject>> findDependents, Function<IProject, IBmModel> findModel)
    {
        return verify(host, project, alreadyDiscovered, findDependents, findModel).refusal();
    }

    static Verification verify(HostKind host, IProject project, Collection<IProject> alreadyDiscovered,
        Function<IProject, Collection<IProject>> findDependents, Function<IProject, IBmModel> findModel)
    {
        if (host != HostKind.WINDOWED)
        {
            return new Verification(List.of(), null);
        }
        try
        {
            var dependents = findDependents.apply(project);
            if (dependents == null)
            {
                return new Verification(List.of(), UNVERIFIED);
            }
            var affected = new LinkedHashSet<IProject>();
            affected.add(project);
            affected.addAll(alreadyDiscovered);
            affected.addAll(dependents);
            // The native planner calls save() on these contexts before loading contributors.
            var inspected = UnsavedModelContexts.inspect(affected, findModel);
            if (!inspected.isVerified())
            {
                return new Verification(List.of(),
                    UNVERIFIED + " Unverified project: '" + inspected.unverifiedProject() + "'."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!inspected.dirtyProjects().isEmpty())
            {
                return new Verification(List.of(),
                    "Open EDT editors have unsaved changes in " //$NON-NLS-1$
                    + String.join(", ", inspected.dirtyProjects().stream().map(name -> "'" + name + "'").toList()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ". Building the rename would make EDT save them without asking, so nothing was renamed or saved. " //$NON-NLS-1$
                    + "Save or discard those edits in EDT, then retry."); //$NON-NLS-1$
            }
            return new Verification(List.copyOf(affected), null);
        }
        catch (RuntimeException e)
        {
            return new Verification(List.of(), UNVERIFIED);
        }
    }
}
