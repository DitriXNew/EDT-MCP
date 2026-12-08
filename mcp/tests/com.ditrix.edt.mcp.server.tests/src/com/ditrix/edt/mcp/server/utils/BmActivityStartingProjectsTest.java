/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

/**
 * The starting-projects field of get_bm_activity must come from reads that cannot wait for the BM gate: it is the
 * tool for the case where the gate is jammed.
 */
public class BmActivityStartingProjectsTest
{
    /** A platform that fails on every read the BM-gate-bound full lifecycle read makes. */
    private static final class SafeReadsOnly implements ProjectLifecycle.Platform
    {
        boolean registered = true;
        boolean started = true;
        boolean ownQueued;

        @Override
        public boolean existsAndOpen(IProject project)
        {
            return true;
        }

        @Override
        public Boolean hasEdtNature(IProject project)
        {
            throw new AssertionError("the nature read is not a safe read"); //$NON-NLS-1$
        }

        @Override
        public Boolean dtProjectRegistered(IProject project)
        {
            return registered;
        }

        @Override
        public Boolean contextStarted(IProject project)
        {
            return started;
        }

        @Override
        public Boolean restartPending(IProject project)
        {
            throw new AssertionError("the full restart read (base, job scan) is not a safe read"); //$NON-NLS-1$
        }

        @Override
        public Boolean ownRestartQueued(IProject project)
        {
            return ownQueued;
        }

        @Override
        public Boolean bmModelRegistered(IProject project)
        {
            throw new AssertionError("the BM model manager may wait for the gate"); //$NON-NLS-1$
        }
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    @Test
    public void listsStartingAndRestartingProjectsWithoutTheFullRead()
    {
        SafeReadsOnly starting = new SafeReadsOnly();
        starting.started = false;
        assertEquals(List.of("A"), BmActivityReader.startingProjects(new IProject[] { project("A") }, starting)); //$NON-NLS-1$ //$NON-NLS-2$

        SafeReadsOnly restarting = new SafeReadsOnly();
        restarting.ownQueued = true;
        assertEquals(List.of("B"), BmActivityReader.startingProjects(new IProject[] { project("B") }, restarting)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aStartedOrUnregisteredProjectIsNotListed()
    {
        SafeReadsOnly started = new SafeReadsOnly();
        assertEquals(List.of(), BmActivityReader.startingProjects(new IProject[] { project("A") }, started)); //$NON-NLS-1$

        SafeReadsOnly unregistered = new SafeReadsOnly();
        unregistered.registered = false;
        assertEquals(List.of(), BmActivityReader.startingProjects(new IProject[] { project("A") }, unregistered)); //$NON-NLS-1$
    }
}
