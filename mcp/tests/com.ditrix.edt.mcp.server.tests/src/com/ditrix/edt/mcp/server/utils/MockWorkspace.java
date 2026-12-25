/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;

/** The workspace mock for tests that put it in place of the platform's own workspace. */
public final class MockWorkspace
{
    private MockWorkspace()
    {
    }

    /**
     * Creates the mock; call it while the platform's workspace is still installed. Names are checked by that
     * workspace, because {@link ProjectContext#of} asks for a verdict on every project name.
     *
     * @return a mock of the platform's workspace class
     * @throws ClassNotFoundException when the platform has no such class
     */
    public static IWorkspace create() throws ClassNotFoundException
    {
        IWorkspace platform = ResourcesPlugin.getWorkspace();
        IWorkspace workspace = (IWorkspace)mock(Class.forName("org.eclipse.core.internal.resources.Workspace")); //$NON-NLS-1$
        when(workspace.validateName(any(), anyInt())).thenAnswer(
            call -> platform.validateName(call.getArgument(0), call.<Integer>getArgument(1).intValue()));
        return workspace;
    }
}
