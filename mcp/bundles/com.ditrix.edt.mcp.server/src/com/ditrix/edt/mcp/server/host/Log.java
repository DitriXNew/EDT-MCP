/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.host;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Plugin logging, extracted from {@code Activator} (which now delegates here for
 * backward compatibility). Resolves the bundle {@link org.eclipse.core.runtime.ILog}
 * via the standard {@link Platform#getLog(Bundle)} API, so it has no dependency on
 * the {@code Activator} singleton or its start/stop lifecycle — logging works the
 * same regardless of plugin activation state.
 * <p>
 * First step of the {@code slim-down-activator} decomposition (Log / EdtServices /
 * StartupOrchestrator). Behaviour is identical to the former {@code Activator.logXxx}
 * methods: same destination (the plugin {@code ILog}) and same {@code PLUGIN_ID}.
 */
public final class Log
{
    /** The owning bundle, resolved once. Non-null at runtime inside OSGi. */
    private static final Bundle BUNDLE = FrameworkUtil.getBundle(Log.class);

    /** Status plugin id = the bundle symbolic name (== PluginContext.PLUGIN_ID). */
    private static final String PLUGIN_ID =
        BUNDLE != null ? BUNDLE.getSymbolicName() : "com.ditrix.edt.mcp.server"; //$NON-NLS-1$

    /**
     * Standard Eclipse tracing option for verbose/debug output. Enabled by the
     * platform when {@code <pluginId>/debug=true} is set in a {@code .options}
     * file and Eclipse is launched with {@code -debug}. Off by default, so the
     * production INFO log stays terse.
     */
    private static final String DEBUG_OPTION = PLUGIN_ID + "/debug"; //$NON-NLS-1$

    /**
     * Default gate: consults the standard Eclipse debug-tracing flag via
     * {@link Platform#getDebugBoolean(String)}. Returns {@code false} unless the
     * tracing option is explicitly turned on, keeping debug output suppressed by
     * default.
     */
    private static final BooleanSupplier DEFAULT_DEBUG_GATE = () -> Platform.getDebugBoolean(DEBUG_OPTION);

    /**
     * The active gate controlling {@link #debug(String)}. Defaults to the Eclipse
     * tracing flag; overridable (e.g. from tests) via {@link #setDebugGate}.
     * Never {@code null}.
     */
    private static final AtomicReference<BooleanSupplier> debugGate = new AtomicReference<>(DEFAULT_DEBUG_GATE);

    private Log()
    {
        // Utility class
    }

    /**
     * Reports whether debug logging is currently enabled (i.e. whether a
     * subsequent {@link #debug(String)} call would emit anything).
     *
     * @return {@code true} when the debug gate is open
     */
    public static boolean isDebugEnabled()
    {
        return debugGate.get().getAsBoolean();
    }

    /**
     * Overrides the gate that controls {@link #debug(String)}. Intended for tests
     * that need to force debug output on or off deterministically. Pass
     * {@code null} to restore the production default (the Eclipse tracing flag).
     *
     * @param gate the new gate, or {@code null} to restore the default
     */
    static void setDebugGate(BooleanSupplier gate)
    {
        debugGate.set(gate != null ? gate : DEFAULT_DEBUG_GATE);
    }

    /**
     * Logs an info message.
     *
     * @param message the message
     */
    public static void info(String message)
    {
        log(IStatus.INFO, message, null);
    }

    /**
     * Logs a debug message, but only when debug logging is enabled (see
     * {@link #isDebugEnabled()}). Disabled by default, so the production INFO log
     * stays terse; enable it with the standard Eclipse {@code <pluginId>/debug}
     * tracing option (a {@code .options} file plus {@code -debug}).
     *
     * @param message the debug message
     */
    public static void debug(String message)
    {
        if (isDebugEnabled())
        {
            log(IStatus.INFO, "[DEBUG] " + message, null); //$NON-NLS-1$
        }
    }

    /**
     * Logs a warning message.
     *
     * @param message the warning message
     */
    public static void warning(String message)
    {
        log(IStatus.WARNING, message, null);
    }

    public static void warning(String message, Throwable error)
    {
        log(IStatus.WARNING, message, error);
    }


    /**
     * Logs an error with an optional exception.
     *
     * @param message the message
     * @param e the exception (may be {@code null})
     */
    public static void error(String message, Throwable e)
    {
        log(IStatus.ERROR, message, e);
    }

    /**
     * Logs without ever throwing, for a caller that is in the middle of ending something that must still end:
     * an info line without a failure, an error with one.
     *
     * @param message the message
     * @param failure the failure, or {@code null} for an info line
     */
    public static void quietly(String message, Throwable failure)
    {
        try
        {
            if (failure == null)
            {
                info(message);
            }
            else
            {
                error(message, failure);
            }
        }
        catch (Throwable ignored) // NOSONAR the log line is best effort; what the caller is ending must still end
        {
            // nothing more to do
        }
    }

    /**
     * The status plugin id this class logs under. Package-visible so a sibling that builds its own
     * {@link IStatus} ({@link Refusals#statusFor}) logs under the same id without repeating the
     * bundle lookup.
     *
     * @return the bundle symbolic name
     */
    public static String pluginId()
    {
        return PLUGIN_ID;
    }

    /**
     * Logs a pre-built status, for a caller that decides the severity and whether a stack is
     * attached ({@link Refusals#statusFor}). Keeps this class the single owner of the destination.
     *
     * @param status the status to emit
     */
    public static void log(IStatus status)
    {
        if (BUNDLE != null)
        {
            Platform.getLog(BUNDLE).log(status);
        }
    }

    private static void log(int severity, String message, Throwable e)
    {
        if (BUNDLE != null)
        {
            Platform.getLog(BUNDLE).log(new Status(severity, PLUGIN_ID, message, e));
        }
    }
}
