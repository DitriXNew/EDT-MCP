// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.nio.file.Path;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.junit.rules.ExternalResource;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;

/** Allow test-owned temporary files without changing the temp directory for unrelated tests (IPC paths are short). */
public final class AllowedRootsFixture extends ExternalResource
{
    private static final String KEY = PreferenceConstants.PREF_ALLOWED_ROOTS;
    private String previous;

    @Override
    protected void before()
    {
        var node = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        previous = node.get(KEY, null);
        Path workspace = ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath();
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        node.put(KEY, workspace + ";" + temp);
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
}
