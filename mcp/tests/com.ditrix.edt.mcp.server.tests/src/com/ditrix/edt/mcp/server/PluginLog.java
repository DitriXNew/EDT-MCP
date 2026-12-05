/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;

/**
 * What the plugin logs while a test runs, the plugin's counterpart of the proxy's {@code ProblemLog}: it records the
 * statuses of {@link Activator#PLUGIN_ID} that a filter keeps, from {@link #of} until {@link #close()}.
 */
public final class PluginLog implements ILogListener, AutoCloseable
{
    private final Predicate<IStatus> kept;
    private final List<IStatus> records = new CopyOnWriteArrayList<>();

    private PluginLog(Predicate<IStatus> kept)
    {
        this.kept = kept;
        Platform.addLogListener(this);
    }

    /**
     * Starts recording what the plugin logs; {@link #close()} stops it.
     *
     * @param kept which of its statuses are recorded
     * @return the recorder
     */
    public static PluginLog of(Predicate<IStatus> kept)
    {
        return new PluginLog(kept);
    }

    /** @return the statuses recorded so far */
    public List<IStatus> records()
    {
        return List.copyOf(records);
    }

    @Override
    public void logging(IStatus status, String plugin)
    {
        if (Activator.PLUGIN_ID.equals(status.getPlugin()) && kept.test(status))
        {
            records.add(status);
        }
    }

    @Override
    public void close()
    {
        Platform.removeLogListener(this);
    }
}
