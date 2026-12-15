// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.IStatus;
import org.junit.Test;

/** Exercises the production lifecycle guards without starting SWT, workspace listeners or background jobs. */
public class StartupOrchestratorTest
{
    private record Pending(BooleanSupplier active, Runnable step) { }

    private final List<Pending> pending = new ArrayList<>();
    private int initializations;
    private final StartupOrchestrator startup = new StartupOrchestrator(
        (active, step) -> pending.add(new Pending(active, step)))
    {
        @Override
        void startServices(boolean headless) { }

        @Override
        void initializeUi() { initializations++; }

        @Override
        void stopServices(boolean headless) { }
    };

    @Test
    public void windowedStartDefersExactlyOneUiStep()
    {
        startup.start(false);

        assertEquals(0, initializations);
        assertEquals(1, pending.size());
        Pending work = pending.get(0);
        assertTrue(work.active().getAsBoolean());
        work.step().run();
        assertEquals(1, initializations);
    }

    @Test
    public void workbenchRetryDoublesUpToFiveSeconds()
    {
        StartupOrchestrator.WorkbenchRetry retry = new StartupOrchestrator.WorkbenchRetry();
        List<Long> delays = new ArrayList<>();
        for (int i = 0; i < 7; i++)
        {
            retry.scheduleNext(StartupOrchestrator.WORKBENCH_TIMEOUT_MS, delays::add);
        }

        assertEquals(List.of(250L, 500L, 1_000L, 2_000L, 4_000L, 5_000L, 5_000L), delays);
    }

    @Test
    public void workbenchRetryStopsAndWarnsAtTenMinutes()
    {
        assertEquals(600_000L, StartupOrchestrator.WORKBENCH_TIMEOUT_MS);
        StartupOrchestrator.WorkbenchRetry retry = new StartupOrchestrator.WorkbenchRetry();
        List<Long> delays = new ArrayList<>();
        String warning = "Workbench did not start within 10 min. " //$NON-NLS-1$
            + "Tag filter and Navigator integrations were not initialized."; //$NON-NLS-1$
        try (PluginLog log = PluginLog.of(status -> warning.equals(status.getMessage())))
        {
            retry.scheduleNext(StartupOrchestrator.WORKBENCH_TIMEOUT_MS, delays::add);
            // The job may sit in the queue until only one millisecond remains.
            retry.scheduleNext(1, delays::add);
            assertEquals(List.of(250L, 1L), delays);
            assertTrue(log.records().isEmpty());

            retry.scheduleNext(0, delays::add);
            assertEquals(List.of(250L, 1L), delays);
            assertEquals(1, log.records().size());
            assertEquals(IStatus.WARNING, log.records().get(0).getSeverity());
        }
    }

    @Test
    public void stopInvalidatesBothTheRetryAndAnAlreadyPostedStep()
    {
        startup.start(false);
        Pending work = pending.get(0);
        assertTrue(work.active().getAsBoolean());

        startup.stop(false);

        assertFalse(work.active().getAsBoolean());
        work.step().run();
        assertEquals(0, initializations);
    }

    @Test
    public void headlessStartSkipsUiScheduling()
    {
        startup.start(true);

        assertTrue(pending.isEmpty());
        assertEquals(0, initializations);
    }

    @Test
    public void activationSourcesNeverRequestTheDefaultDisplay() throws IOException
    {
        Path server = SourceTree.root().resolve(
            "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
        Pattern call = Pattern.compile("\\bDisplay\\s*\\.\\s*getDefault\\s*\\("); //$NON-NLS-1$
        for (String file : List.of("StartupOrchestrator.java", "tags/ui/FilterByTagManager.java")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse(file, call.matcher(Files.readString(server.resolve(file))).find());
        }
    }
}
