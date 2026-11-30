/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;

/**
 * Scripted {@link ApplicationSupport.DependentProjects}: a test declares which mocked projects are
 * dependent, what each one's runtime base is, and what the manifest says when the base is not wired.
 */
public final class FakeDependentProjects implements ApplicationSupport.DependentProjects
{
    private final Set<IProject> dependents = new HashSet<>();
    private final Set<IProject> unknown = new HashSet<>();
    private final Set<IProject> externalObjects = new HashSet<>();
    private final Map<IProject, IProject> bases = new HashMap<>();
    private final Map<IProject, DeclaredBaseProject> declared = new HashMap<>();
    private final Map<IProject, String> declaredNames = new HashMap<>();

    /** Marks {@code project} dependent with the given runtime base ({@code null} = not wired). */
    public FakeDependentProjects dependent(IProject project, IProject base)
    {
        dependents.add(project);
        bases.put(project, base);
        return this;
    }

    /** Makes {@code project} a plain (configuration) project again, as when its extension nature goes away. */
    public FakeDependentProjects notDependent(IProject project)
    {
        dependents.remove(project);
        externalObjects.remove(project);
        bases.remove(project);
        return this;
    }

    /** Marks {@code project} as one that cannot be classified (no runtime project, natures unreadable). */
    public FakeDependentProjects unclassifiable(IProject project)
    {
        unknown.add(project);
        return dependent(project, null);
    }

    /** Marks {@code project} as a loaded external-objects project (dependent, not an extension). */
    public FakeDependentProjects externalObjects(IProject project, IProject base)
    {
        externalObjects.add(project);
        return dependent(project, base);
    }

    /** What the manifest of the dependent project declares while its runtime base is {@code null}. */
    public FakeDependentProjects manifest(IProject project, DeclaredBaseProject state, String declaredName)
    {
        declared.put(project, state);
        declaredNames.put(project, declaredName);
        return this;
    }

    @Override
    public boolean isDependent(IProject project)
    {
        return dependents.contains(project);
    }

    @Override
    public boolean isClassificationUnknown(IProject project)
    {
        return unknown.contains(project);
    }

    @Override
    public boolean isExternalObjects(IProject project)
    {
        return externalObjects.contains(project);
    }

    @Override
    public IProject baseOf(IProject project)
    {
        return bases.get(project);
    }

    @Override
    public DeclaredBaseProject declaredBase(IProject project)
    {
        return declared.getOrDefault(project, DeclaredBaseProject.UNREADABLE);
    }

    @Override
    public String declaredBaseName(IProject project)
    {
        return declaredNames.get(project);
    }
}
