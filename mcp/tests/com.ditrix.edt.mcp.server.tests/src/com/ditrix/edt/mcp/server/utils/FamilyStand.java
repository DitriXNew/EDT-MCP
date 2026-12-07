/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.mockito.Mockito.*;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectStateResult;

/**
 * A mutable workspace for {@link CleanFamilyPreflight}: every reading the gate makes is a field a test can set or
 * make throw, and every reading can change between two checks.
 */
public class FamilyStand implements CleanFamilyPreflight.Platform
{
    /** What the platform answers for one project. */
    public static final class Node
    {
        public final IProject project;
        public final IDtProject dtProject;
        public boolean open = true;
        public boolean registered = true;
        public boolean registrationThrows;
        /** The parent EDT's graph names, or {@code null} for none. */
        public String parent;
        public boolean parentThrows;
        public Boolean nature = Boolean.TRUE;
        public DeclaredBase declared = new DeclaredBase(DeclaredBaseProject.NONE, null);
        public Boolean started = Boolean.TRUE;
        public ProjectStateResult state = new ProjectStateResult(ProjectState.READY, "Project is ready"); //$NON-NLS-1$
        public boolean stateThrows;

        Node(String name)
        {
            project = mock(IProject.class);
            when(project.getName()).thenReturn(name);
            when(project.isOpen()).thenAnswer(call -> open);
            dtProject = mock(IDtProject.class);
            when(dtProject.getName()).thenReturn(name);
        }

        /** An extension (or external objects) of {@code base}, by the graph and by its manifest. */
        public Node extensionOf(String base)
        {
            parent = base;
            declared = new DeclaredBase(DeclaredBaseProject.DECLARED, base);
            return this;
        }

        /** Derived data still computing, in the words the checker uses for a model synchronisation. */
        public Node building()
        {
            state = new ProjectStateResult(ProjectState.BUILDING,
                "Project is building: stage NORMAL, pipeline WAITING_STAGE_PROCCESING_END, model sync active"); //$NON-NLS-1$
            return this;
        }

        public Node ready()
        {
            state = new ProjectStateResult(ProjectState.READY, "Project is ready"); //$NON-NLS-1$
            return this;
        }
    }

    public final Map<String, Node> nodes = new LinkedHashMap<>();
    public boolean listThrows;
    public boolean listNull;
    /** Counts every platform reading, so a test can show what was or was not read. */
    public int reads;

    public Node add(String name)
    {
        Node node = new Node(name);
        nodes.put(name, node);
        return node;
    }

    public Node node(String name)
    {
        return nodes.get(name);
    }

    private Node of(IProject project)
    {
        return nodes.values().stream().filter(node -> node.project == project).findFirst().orElseThrow();
    }

    private Node of(IDtProject project)
    {
        return nodes.values().stream().filter(node -> node.dtProject == project).findFirst().orElseThrow();
    }

    @Override
    public IProject[] workspaceProjects()
    {
        reads++;
        if (listThrows)
        {
            throw new IllegalStateException("workspace unavailable"); //$NON-NLS-1$
        }
        return listNull ? null : nodes.values().stream().map(node -> node.project).toArray(IProject[]::new);
    }

    @Override
    public IDtProject registered(IProject project)
    {
        reads++;
        Node node = of(project);
        if (node.registrationThrows)
        {
            throw new IllegalStateException("registry unavailable"); //$NON-NLS-1$
        }
        return node.registered ? node.dtProject : null;
    }

    @Override
    public IDtProject parent(IDtProject project)
    {
        reads++;
        Node node = of(project);
        if (node.parentThrows)
        {
            throw new IllegalStateException("graph unavailable"); //$NON-NLS-1$
        }
        return node.parent == null ? null : nodes.get(node.parent) == null ? named(node.parent)
            : nodes.get(node.parent).dtProject;
    }

    private static IDtProject named(String name)
    {
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    @Override
    public Boolean bmNature(IProject project)
    {
        reads++;
        return of(project).nature;
    }

    @Override
    public DeclaredBase declaredBase(IProject project)
    {
        reads++;
        return of(project).declared;
    }

    @Override
    public Boolean started(IProject project)
    {
        reads++;
        return of(project).started;
    }

    @Override
    public ProjectStateResult derivedData(IDtProject project)
    {
        reads++;
        Node node = of(project);
        if (node.stateThrows)
        {
            throw new IllegalStateException("derived data unavailable"); //$NON-NLS-1$
        }
        return node.state;
    }

    /** Base + extensions A and B, and an unrelated configuration Other with its extension C; all ready. */
    public static FamilyStand twoConfigurations()
    {
        FamilyStand stand = new FamilyStand();
        stand.add("Base"); //$NON-NLS-1$
        stand.add("A").extensionOf("Base"); //$NON-NLS-1$ //$NON-NLS-2$
        stand.add("B").extensionOf("Base"); //$NON-NLS-1$ //$NON-NLS-2$
        stand.add("Other"); //$NON-NLS-1$
        stand.add("C").extensionOf("Other"); //$NON-NLS-1$ //$NON-NLS-2$
        return stand;
    }
}
