/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.rename;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals;
import com.ditrix.edt.mcp.server.utils.AutosortWait;
import com.ditrix.edt.mcp.server.utils.AutosortWait.SortedList;
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff;
import com.ditrix.edt.mcp.server.utils.SharedRelease;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;

/** A committed rename's answer around the wait for autosort: always a success, with the note when unconfirmed. */
public class RenameAutosortReportTest
{
    private static final String EXECUTED = "---\naction: executed\nerrors: 0\n---\n\n# Rename Completed\n"; //$NON-NLS-1$
    private static final String NOTE = "is not confirmed on disk yet: `Configuration.mdo` may still change."; //$NON-NLS-1$

    /** Counts the reads of a list that is never in order; the first read can run something. */
    private static final class NeverSorted implements AutosortWait.Environment
    {
        final AtomicInteger reads = new AtomicInteger();
        Runnable onFirstRead = () -> { };

        @Override
        public List<SortedList> disturbed(String projectName, String fqn, String newName)
        {
            return List.of(new SortedList(projectName, "Configuration", Literals.CONFIGURATION__CATALOGS)); //$NON-NLS-1$
        }

        @Override
        public boolean inOrder(SortedList list)
        {
            if (reads.getAndIncrement() == 0)
            {
                onFirstRead.run();
            }
            return false;
        }

        @Override
        public boolean export(SortedList list)
        {
            throw new AssertionError("exported before the order came"); //$NON-NLS-1$
        }

        @Override
        public WriteExportBarrier.Environment exports()
        {
            throw new AssertionError("drained before the order came"); //$NON-NLS-1$
        }
    }

    private static String report(NeverSorted edt, boolean awaitMarkers)
    {
        RenameOperation operation = new RenameOperation(null, null, new RenameReports((p, f, n) -> ""), null, null, //$NON-NLS-1$
            null, null, edt);
        SharedRelease observation = new SharedRelease(() -> { });
        return operation.report(new RenameOperation.Confirmed("Demo", "Catalog.A", "Z", 60_000L, awaitMarkers), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            EXECUTED, AutosortWait.beforeRename(edt, "Demo", "Catalog.A", "Z"), false, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ProjectMarkerDiff.Observation.unobserved(), observation);
    }

    @Test
    public void withoutAwaitMarkersTheAnswerCarriesTheNoteAndWaitsForNothing()
    {
        NeverSorted edt = new NeverSorted();
        String answer = report(edt, false);
        assertEquals(0, edt.reads.get());
        assertTrue(answer, answer.startsWith("---\naction: executed\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains(NOTE));
        assertTrue(answer, answer.indexOf(NOTE) < answer.indexOf("## Validation")); //$NON-NLS-1$
    }

    @Test
    public void aCallCancelledDuringTheWaitStaysASuccessWithTheNote() throws Exception
    {
        NeverSorted edt = new NeverSorted();
        Thread caller = Thread.currentThread();
        edt.onFirstRead = caller::interrupt;
        AtomicBoolean interrupted = new AtomicBoolean();
        String answer;
        try
        {
            answer = report(edt, true);
        }
        finally
        {
            interrupted.set(Thread.interrupted());
        }
        assertTrue("the caller keeps its interrupt", interrupted.get()); //$NON-NLS-1$
        assertTrue(answer, answer.startsWith(EXECUTED.stripTrailing()));
        assertTrue(answer, answer.contains(NOTE));
        assertTrue(answer, answer.contains("inspect get_project_errors")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
    }
}
