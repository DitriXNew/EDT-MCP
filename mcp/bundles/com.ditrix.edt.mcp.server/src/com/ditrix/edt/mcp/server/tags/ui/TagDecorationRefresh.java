/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

import com.ditrix.edt.mcp.server.host.Log;

/** Coalesces decoration refresh requests on the display timer. */
final class TagDecorationRefresh
{
    private static final int REFRESH_DEBOUNCE_MS = 100;

    private final Executor ui;
    private final Runnable armTimer;

    TagDecorationRefresh()
    {
        this(PlatformUI.getWorkbench().getDisplay());
    }

    private TagDecorationRefresh(Display display)
    {
        this(display, display::timerExec, TagDecorationRefresh::update);
    }

    TagDecorationRefresh(Executor ui, BiConsumer<Integer, Runnable> timer, Runnable refresh)
    {
        this.ui = ui;
        // SWT resets the existing timer when given the same Runnable instance.
        armTimer = () -> timer.accept(REFRESH_DEBOUNCE_MS, refresh);
    }

    void schedule()
    {
        try
        {
            // Display.execute runs directly on the UI thread and posts from workspace listeners.
            ui.execute(armTimer);
        }
        catch (RejectedExecutionException | SWTException e)
        {
            Log.debug("Display unavailable for tag refresh: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    private static void update()
    {
        try
        {
            PlatformUI.getWorkbench().getDecoratorManager().update("com.ditrix.edt.mcp.server.tags.decorator"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            Log.debug("Failed to refresh decorations: " + e.getMessage()); //$NON-NLS-1$
        }
    }
}
