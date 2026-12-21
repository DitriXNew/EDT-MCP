// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/**
 * Where EDT does not run its checks, so what only a check pass produces (markers, manager references in the BSL
 * index) may be missing. Both switches belong to the user: this class only reads them.
 *
 * @param everywhere EDT was started with {@code -DdisableProjectChecks=true}
 * @param projects the names of the projects whose {@link #PROJECT_SETTING} is on, in the order asked
 */
public record SkippedChecks(boolean everywhere, List<String> projects)
{
    /** What a report says about an EDT started with the JVM flag. */
    public static final String JVM_FLAG_CAUSE = "project checks disabled (-DdisableProjectChecks)"; //$NON-NLS-1$

    /** The project setting as EDT's properties page labels it. */
    public static final String PROJECT_SETTING = "Disable massive checks computation"; //$NON-NLS-1$

    /** The page that holds {@link #PROJECT_SETTING}. */
    public static final String PROJECT_SETTING_PAGE =
        "Project > Properties > V8 > Validation > Check development preferences"; //$NON-NLS-1$

    private static final String JVM_FLAG = "disableProjectChecks"; //$NON-NLS-1$

    /** Checks run everywhere, as far as is known. */
    static final SkippedChecks NONE = new SkippedChecks(false, List.of());

    /** @return whether EDT was started with its checks disabled */
    public static boolean disabledByJvmFlag()
    {
        return Boolean.getBoolean(JVM_FLAG);
    }

    /**
     * Reads both switches for {@code scope}.
     *
     * @param scope the projects an answer relies on
     * @return where checks are skipped, never {@code null}
     */
    public static SkippedChecks in(Collection<IProject> scope)
    {
        EdtValidationServices validation = EdtAccess.validation();
        return in(scope, disabledByJvmFlag(), validation == null ? null : validation.getCheckRepository());
    }

    /**
     * Package-visible seam. The repository, not the preference file, holds the value EDT's check pass uses. A
     * project whose setting cannot be read is logged and not named.
     */
    static SkippedChecks in(Collection<IProject> scope, boolean jvmFlag, ICheckRepository repository)
    {
        if (repository == null)
        {
            return new SkippedChecks(jvmFlag, List.of());
        }
        List<String> projects = new ArrayList<>();
        for (IProject project : scope)
        {
            try
            {
                if (repository.isMassiveCheckProcessDisabled(project))
                {
                    projects.add(project.getName());
                }
            }
            catch (RuntimeException e)
            {
                // EDT holds no check settings for a project it has not started or is closing.
                Log.warning("Could not read '" + PROJECT_SETTING + "' of project " + project.getName() //$NON-NLS-1$ //$NON-NLS-2$
                    + ": " + e); //$NON-NLS-1$
            }
        }
        return new SkippedChecks(jvmFlag, List.copyOf(projects));
    }
}
