// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Set;

import org.junit.Test;

/** A workbench that cannot list its changed editors is never taken for one that has none. */
public class WorkbenchModuleEditorsTest
{
    /** A UI thread of its own: the listing runs there, after the caller has started waiting. */
    private static BoundedUiCall.UiExecutor uiThread()
    {
        return new BoundedUiCall.UiExecutor()
        {
            @Override
            public boolean isCurrentThread()
            {
                return false;
            }

            @Override
            public void asyncExec(Runnable work)
            {
                Thread ui = new Thread(work, "test-ui"); //$NON-NLS-1$
                ui.setDaemon(true);
                ui.start();
            }
        };
    }

    private static BoundedUiCall.UiExecutor executor(boolean uiThread, boolean runs)
    {
        return new BoundedUiCall.UiExecutor()
        {
            @Override
            public boolean isCurrentThread()
            {
                return uiThread;
            }

            @Override
            public void asyncExec(Runnable work)
            {
                if (runs)
                {
                    work.run();
                }
            }
        };
    }

    @Test
    public void noDisplayATimeoutAndAFailingListingAllThrow()
    {
        Set<String> projects = Set.of("Base");
        // No workbench display at all.
        assertThrows(IllegalStateException.class, () -> WorkbenchModuleEditors.fromWorkbench(projects, null, 20));
        // The UI never runs the listing within the wait.
        var late = assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(projects, executor(false, false), 20));
        assertTrue(late.getMessage(), late.getMessage().endsWith("TIMED_OUT"));
        // The listing runs but fails (no workbench in this test runtime): on a UI thread of its own, where nothing
        // but the listing's own record can carry the failure back, and inline when the caller is the UI thread.
        var failed = assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(projects, uiThread(), 10_000));
        assertTrue(failed.getMessage(), failed.getMessage().endsWith("COMPLETED"));
        assertThrows(IllegalStateException.class,
            () -> WorkbenchModuleEditors.fromWorkbench(projects, executor(true, true), 1_000));
    }
}
