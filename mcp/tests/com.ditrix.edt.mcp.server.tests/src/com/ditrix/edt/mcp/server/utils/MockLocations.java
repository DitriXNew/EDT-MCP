/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.mockito.Mockito.when;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;

/**
 * Gives mocked resources a local location under a folder that is never created, derived from their workspace
 * path, so the physical containment check ({@link WorkspacePaths#physicallyInside}) sees them inside their project
 * as a real local project would be. Nothing is written to disk.
 */
public final class MockLocations
{
    private static final IPath BASE = new Path(System.getProperty("java.io.tmpdir")).append("mcp-mock-workspace"); //$NON-NLS-1$ //$NON-NLS-2$

    private MockLocations()
    {
    }

    /** @return the location the workspace path {@code fullPath} has under the mock workspace */
    public static IPath of(IPath fullPath)
    {
        return BASE.append(fullPath);
    }

    /**
     * Stubs {@code getLocation()} from the resource's {@code getFullPath()}, read when called, so a full path
     * stubbed later is honoured. Re-stub the location with {@code doReturn}: {@code when(getLocation())} would run
     * this answer and stub {@code getFullPath()} instead.
     */
    public static <R extends IResource> R stub(R resource)
    {
        when(resource.getLocation()).thenAnswer(call -> {
            IPath fullPath = resource.getFullPath();
            return fullPath == null ? null : of(fullPath);
        });
        return resource;
    }

    /** Stubs {@code getLocation()} with a fixed workspace path, for a mock without a stubbed full path. */
    public static <R extends IResource> R stub(R resource, String fullPath)
    {
        when(resource.getLocation()).thenReturn(of(new Path(fullPath)));
        return resource;
    }
}
