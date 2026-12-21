// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.nio.file.Path;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.rules.ExternalResource;

import com.ditrix.edt.mcp.server.Activator;

/** Allows the workspace and the temp directory as named roots, without changing the temp directory (IPC paths are short). */
public final class AllowedRootsFixture extends ExternalResource
{
    /** The root the temp directory is allowed under. */
    public static final String TEMP = "tmp";
    private static final String KEY = ToolPreferences.PREF_ALLOWED_ROOTS;
    private String previous;

    @Override
    protected void before()
    {
        var node = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        previous = node.get(KEY, null);
        Path workspace = ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath();
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        node.put(KEY, AllowedRoots.WORKSPACE + "=" + workspace + ";" + TEMP + "=" + temp);
    }

    @Override
    protected void after()
    {
        var node = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        if (previous == null)
        {
            node.remove(KEY);
        }
        else
        {
            node.put(KEY, previous);
        }
    }

    /**
     * A test-owned location as a tool takes it.
     *
     * @param path an absolute location under the workspace or the temp directory
     * @return {@code <root>/<relative path>}
     */
    public static String rooted(java.io.File file)
    {
        return rooted(file.toPath());
    }

    /**
     * A test-owned location as a tool takes it.
     *
     * @param path an absolute location under the workspace or the temp directory
     * @return {@code <root>/<relative path>}
     */
    public static String rooted(Path path)
    {
        String shown = AllowedRoots.display(path.toAbsolutePath().normalize());
        if (shown == null)
        {
            throw new IllegalArgumentException("Not under an Allowed root: " + path);
        }
        return shown;
    }

    /**
     * How an answer prints a location after the root folders are hidden.
     *
     * @param path an absolute location under the workspace or the temp directory
     * @return the location with its root folder replaced by the root name
     */
    public static String shown(Path path)
    {
        return LocationScrubber.current().scrub(path.toString());
    }
}
