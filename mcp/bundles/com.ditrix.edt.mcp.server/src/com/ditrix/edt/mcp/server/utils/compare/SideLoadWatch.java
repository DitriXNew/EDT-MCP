/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;

/**
 * Notices that EDT failed to load one side of a comparison.
 * <p>
 * EDT catches such a failure, logs it and compares without the side's content; neither the session, its status nor
 * the data source tells. The log entry is the only evidence. It belongs to the comparison this server runs meanwhile,
 * because EDT runs one comparison at a time.
 */
public final class SideLoadWatch
    implements AutoCloseable
{
    private static final String PLATFORM_PACKAGE = "com._1c.g5.v8.dt."; //$NON-NLS-1$
    /** {@code IComparisonDataSource.startIfNecessary}, the call that loads a side. */
    private static final String LOADING_CALL = "startIfNecessary"; //$NON-NLS-1$

    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final ILogListener listener = (status, plugin) -> logged(status);

    private SideLoadWatch()
    {
        // Opened through open()
    }

    /** @return a watch over EDT's log until it is closed */
    public static SideLoadWatch open()
    {
        SideLoadWatch watch = new SideLoadWatch();
        Platform.addLogListener(watch.listener);
        return watch;
    }

    /** @return the first failure to load a side, or {@code null} */
    public Throwable failure()
    {
        return failure.get();
    }

    private void logged(IStatus status)
    {
        Throwable logged = status.getSeverity() == IStatus.ERROR ? status.getException() : null;
        if (logged != null && Arrays.stream(logged.getStackTrace()).anyMatch(SideLoadWatch::loadsASide))
        {
            failure.compareAndSet(null, logged);
        }
    }

    private static boolean loadsASide(StackTraceElement frame)
    {
        return LOADING_CALL.equals(frame.getMethodName()) && frame.getClassName().startsWith(PLATFORM_PACKAGE);
    }

    @Override
    public void close()
    {
        Platform.removeLogListener(listener);
    }
}
