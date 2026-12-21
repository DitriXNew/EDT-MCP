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

    /** How every {@link #problemsNote()} starts. */
    public static final String PROBLEMS_NOTE_START = "Checks skipped: "; //$NON-NLS-1$

    /** Checks run everywhere, as far as is known. */
    public static final SkippedChecks NONE = new SkippedChecks(false, List.of());

    /** @return whether EDT was started with its checks disabled */
    public static boolean disabledByJvmFlag()
    {
        return Boolean.getBoolean(JVM_FLAG);
    }

    /** @return whether EDT skips its checks anywhere in the scope */
    public boolean any()
    {
        return everywhere || !projects.isEmpty();
    }

    /** @return which switch is on and where; a clause that has a meaning only when {@link #any()} */
    public String cause()
    {
        return everywhere ? "EDT runs with " + JVM_FLAG_CAUSE //$NON-NLS-1$
            : "the setting '" + PROJECT_SETTING + "' is on in project(s) " + String.join(", ", projects); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** @return the line for a list of problems; empty when the checks run */
    public String problemsNote()
    {
        return any() ? PROBLEMS_NOTE_START + cause() + ", so problems may be missing from this answer." //$NON-NLS-1$
            + namedObjectsAdvice() : ""; //$NON-NLS-1$
    }

    /** @return the sentence for a list of incoming references; empty when the checks run */
    public String referencesNote()
    {
        return any() ? "BSL references may be missing: " + cause() //$NON-NLS-1$
            + ", and EDT indexes them only when it checks a module. " //$NON-NLS-1$
            + "Look for the name with search_in_code before you rely on this list." : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * @param change what changed, such as {@code "the written module"}
     * @return the sentence for a change EDT does not check; empty when the checks run
     */
    public String changeNote(String change)
    {
        return any() ? "EDT does not check " + change + ": " + cause() //$NON-NLS-1$ //$NON-NLS-2$
            + ". New errors are unknown - do not treat it as clean." + namedObjectsAdvice() : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** @return the sentence for a revalidation that checked nothing; empty when the checks run */
    public String nothingCheckedNote()
    {
        return any() ? "Nothing was re-checked: " + cause() + '.' + namedObjectsAdvice() : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The project setting lets a named object through; the JVM flag lets nothing through. */
    private String namedObjectsAdvice()
    {
        return everywhere ? "" : " revalidate_objects with objects still checks the objects you name."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Reads both switches for the project an answer is about.
     *
     * @param projectName the project; {@code null} or empty for every open EDT project
     * @return where checks are skipped, never {@code null}
     */
    public static SkippedChecks of(String projectName)
    {
        return in(projectName == null || projectName.isEmpty() ? startedProjects()
            : started(ProjectContext.of(projectName).project()));
    }

    /** @return every started EDT project of the workspace: the scope of an answer that no project bounds */
    static List<IProject> startedProjects()
    {
        return started(ProjectContext.allProjects());
    }

    private static List<IProject> started(IProject... candidates)
    {
        List<IProject> scope = new ArrayList<>();
        for (IProject project : candidates)
        {
            // Only a started EDT project has check settings to ask for.
            if (project.isOpen()
                && !Boolean.FALSE.equals(ProjectStateChecker.readStarted(EdtAccess.projects(), project)))
            {
                scope.add(project);
            }
        }
        return scope;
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
