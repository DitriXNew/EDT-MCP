/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.core.platform.IDtProject;

/**
 * The admission of {@code clean_project} over the configuration family of its targets (#1106): a clean restarts
 * the project services of its target and of the target's dependents, so it must not begin while another project
 * of the same configuration - the base, a sibling extension, an external-objects project - is still computing.
 *
 * <p>Busy first, relation second: the workspace is read for busy projects and family membership is decided only
 * for them. The configuration of a project is the parent EDT's graph names, else the {@code Base-Project} its
 * {@code DT-INF/PROJECT.PMF} declares, else the project itself. Only a definite different configuration proves a
 * busy project unrelated; any reading that fails is unknown and refuses (a rare false refusal, never a false
 * "free").
 */
public final class CleanFamilyPreflight
{
    /** The platform readings the gate makes; a seam for the headless tests. */
    public interface Platform
    {
        /** Every project of the workspace, open or closed; {@code null} when it cannot be listed. */
        IProject[] workspaceProjects();

        /** The DT project EDT holds for {@code project}: {@code null} = definitely none; throws = unknown. */
        IDtProject registered(IProject project);

        /** The parent EDT's graph names: {@code null} = definitely none; throws = unknown. */
        IDtProject parent(IDtProject project);

        /** Whether the project carries a BM-model nature; {@code null} = unreadable. */
        Boolean bmNature(IProject project);

        /** The base the project's manifest declares, by EDT's rules. */
        ExtensionOriginUtils.DeclaredBase declaredBase(IProject project);

        /** Whether EDT reports the project's context started; {@code null} = unknown. */
        Boolean started(IProject project);

        /**
         * What a registered project is computing, or {@code null} when it is not working (ready, or idle with
         * incomplete derived data and no model sync - cleaning is the way out of that); throws = unreadable.
         */
        String activeComputation(IDtProject project);
    }

    /**
     * Why the clean is refused: a clause for {@code EDT did not start the clean build: <why>.}, and the busy projects
     * it names.
     */
    public record Refusal(String why, List<String> busyProjects)
    {
    }

    /**
     * A project the call is about to clean.
     *
     * @param name the project name
     * @param project its workspace handle
     * @param lifecycleApplicable whether it may be an EDT project (only a definitely plain one is not)
     */
    public record Target(String name, IProject project, boolean lifecycleApplicable)
    {
    }

    private CleanFamilyPreflight()
    {
    }

    /**
     * @param targets the projects the call is about to clean
     * @param platform the readings
     * @return the refusal, or {@code null} when no project of the targets' configurations is busy
     */
    public static Refusal check(List<Target> targets, Platform platform)
    {
        IProject[] projects;
        try
        {
            projects = platform.workspaceProjects();
        }
        catch (RuntimeException e)
        {
            projects = null;
        }
        if (projects == null)
        {
            return new Refusal("the workspace projects could not be listed, so it is unknown whether another " //$NON-NLS-1$
                + "project of the same configuration is still building", List.of()); //$NON-NLS-1$
        }
        Map<String, IProject> handles = new LinkedHashMap<>();
        Map<String, String> busy = new LinkedHashMap<>();
        for (IProject project : projects)
        {
            String name = project == null ? null : project.getName();
            if (name == null)
            {
                return new Refusal("the workspace listed a project without a name, so it is unknown whether " //$NON-NLS-1$
                    + "another project of the same configuration is still building", List.of()); //$NON-NLS-1$
            }
            handles.put(name, project);
            String state = busyState(project, platform);
            if (state != null)
            {
                busy.put(name, state);
            }
        }
        if (busy.isEmpty())
        {
            return null;
        }

        Set<String> targetNames = new LinkedHashSet<>();
        Set<String> configurations = new LinkedHashSet<>();
        String targetsUnknown = readTargets(targets, platform, targetNames, configurations);

        Findings findings = classify(busy, handles, targetNames, configurations, targetsUnknown, platform);
        if (findings.related.isEmpty() && findings.unknown.isEmpty())
        {
            return null; // Every busy project belongs to another configuration (F3).
        }
        return new Refusal(findings.refusalClause(targetsUnknown), List.copyOf(findings.named));
    }

    /**
     * Collects the target names and the configurations of the targets that may be EDT projects.
     *
     * @return why the configuration of a target could not be read (the last such target), or {@code null}
     */
    private static String readTargets(List<Target> targets, Platform platform, Set<String> targetNames,
        Set<String> configurations)
    {
        String targetsUnknown = null;
        for (Target target : targets)
        {
            targetNames.add(target.name());
            if (!target.lifecycleApplicable())
            {
                continue;
            }
            try
            {
                String configuration = configurationOf(target.project(), target.name(), platform);
                if (configuration != null)
                {
                    configurations.add(configuration);
                }
            }
            catch (RuntimeException e)
            {
                targetsUnknown = "the configuration of " + quoted(target.name()) + " could not be read (" //$NON-NLS-1$ //$NON-NLS-2$
                    + reason(e) + ")"; //$NON-NLS-1$
            }
        }
        return targetsUnknown;
    }

    /** Sorts the busy projects into those of the targets' configurations and those of an unknown one. */
    private static Findings classify(Map<String, String> busy, Map<String, IProject> handles, Set<String> targetNames,
        Set<String> configurations, String targetsUnknown, Platform platform)
    {
        Findings findings = new Findings();
        for (Map.Entry<String, String> entry : busy.entrySet())
        {
            String name = entry.getKey();
            String state = entry.getValue();
            if (targetNames.contains(name))
            {
                findings.addRelated(name, quoted(name) + " (a project to clean): " + state); //$NON-NLS-1$
            }
            else if (targetsUnknown != null)
            {
                findings.addUnknown(name, quoted(name) + ": " + state); //$NON-NLS-1$
            }
            else
            {
                classifyByConfiguration(handles.get(name), name, state, configurations, platform, findings);
            }
        }
        return findings;
    }

    /** Files a busy project that is not a target by the configuration it belongs to. */
    private static void classifyByConfiguration(IProject handle, String name, String state, Set<String> configurations,
        Platform platform, Findings findings)
    {
        try
        {
            String configuration = configurationOf(handle, name, platform);
            if (configuration != null && (configurations.contains(configuration)
                || configurations.contains(name)))
            {
                findings.addRelated(name, quoted(name) + " (configuration " + quoted(configuration) + "): " + state); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        catch (RuntimeException e)
        {
            findings.addUnknown(name, quoted(name) + ": " + state + "; its configuration could not be read (" //$NON-NLS-1$ //$NON-NLS-2$
                + reason(e) + ")"); //$NON-NLS-1$
        }
    }

    /** The busy projects of the targets' configurations, those of an unknown one, and every project named. */
    private static final class Findings
    {
        private final List<String> related = new ArrayList<>();
        private final List<String> unknown = new ArrayList<>();
        private final List<String> named = new ArrayList<>();

        void addRelated(String name, String line)
        {
            related.add(line);
            named.add(name);
        }

        void addUnknown(String name, String line)
        {
            unknown.add(line);
            named.add(name);
        }

        /** The refusal clause naming the related and the unknown busy projects. */
        String refusalClause(String targetsUnknown)
        {
            StringBuilder why = new StringBuilder();
            if (!related.isEmpty())
            {
                why.append("a clean restarts the services of the whole configuration, and a project of it is " //$NON-NLS-1$
                    + "still building - ").append(String.join("; ", related)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!unknown.isEmpty())
            {
                if (why.length() > 0)
                {
                    why.append("; also, "); //$NON-NLS-1$
                }
                why.append("it is unknown whether these busy projects belong to the configuration being cleaned"); //$NON-NLS-1$
                if (targetsUnknown != null)
                {
                    why.append(" (").append(targetsUnknown).append(')'); //$NON-NLS-1$
                }
                why.append(" - ").append(String.join("; ", unknown)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return why.toString();
        }
    }

    /**
     * Why the project is busy, or {@code null} when it is not: a project EDT does not hold, or whose context EDT
     * definitely reports stopped, has nothing computing - and a clean is how such a context is recovered, so the
     * gate never refuses for it.
     */
    private static String busyState(IProject project, Platform platform)
    {
        IDtProject dtProject;
        try
        {
            if (!project.isOpen())
            {
                return null;
            }
            dtProject = platform.registered(project);
        }
        catch (RuntimeException e)
        {
            return "its EDT state could not be read (" + reason(e) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (dtProject == null)
        {
            return null;
        }
        String working;
        try
        {
            working = platform.activeComputation(dtProject);
        }
        catch (RuntimeException e)
        {
            if (Boolean.FALSE.equals(platform.started(project)))
            {
                return null;
            }
            return "its derived-data state could not be read (" + reason(e) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Only an actually working project is busy: an idle one with incomplete derived data is what a clean fixes.
        if (working == null || Boolean.FALSE.equals(platform.started(project)))
        {
            return null;
        }
        return working;
    }

    /**
     * The name of the configuration a project belongs to, {@code null} for a project that is definitely not an
     * EDT project; throws when it cannot be decided.
     */
    private static String configurationOf(IProject project, String name, Platform platform)
    {
        if (project == null)
        {
            throw new IllegalStateException("no workspace project"); //$NON-NLS-1$
        }
        IDtProject dtProject = platform.registered(project);
        if (dtProject != null)
        {
            IDtProject parent = platform.parent(dtProject);
            if (parent != null)
            {
                String parentName = parent.getName();
                if (parentName == null)
                {
                    throw new IllegalStateException("EDT's project graph returned a parent without a name"); //$NON-NLS-1$
                }
                return parentName;
            }
        }
        else if (Boolean.FALSE.equals(platform.bmNature(project)))
        {
            return null;
        }
        ExtensionOriginUtils.DeclaredBase declared = platform.declaredBase(project);
        return declaredConfiguration(name, declared);
    }

    private static String declaredConfiguration(String name, ExtensionOriginUtils.DeclaredBase declared)
    {
        if (declared == null || declared.state() == ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE)
        {
            throw new IllegalStateException("DT-INF/PROJECT.PMF is unreadable"); //$NON-NLS-1$
        }
        return declared.state() == ExtensionOriginUtils.DeclaredBaseProject.DECLARED ? declared.name() : name;
    }

    private static String quoted(String name)
    {
        return "'" + name + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String reason(RuntimeException e)
    {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
