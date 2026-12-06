// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/** Project and destination locks are acquired together across tool and admission instances. */
public class BackgroundJobAdmissionTest
{
    @Test
    public void simultaneousExportsConflictOnEitherResourceAndAllowUnrelatedWork() throws Exception
    {
        for (boolean sameProject : List.of(false, true))
        {
            try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
            {
                var a = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                var b = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                AtomicReference<Runnable> release = new AtomicReference<>();
                var callers = Executors.newFixedThreadPool(2);
                CountDownLatch start = new CountDownLatch(1);
                BackgroundJobs.JobWork work = p -> { release.set(p.retainSlot()); return "done"; }; //$NON-NLS-1$
                try
                {
                    var first = callers.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return a.startProject("A", Path.of("output"), work); //$NON-NLS-1$ //$NON-NLS-2$
                    });
                    var second = callers.submit(() -> {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        return b.startProject(sameProject ? "A" : "B", //$NON-NLS-1$ //$NON-NLS-2$
                            Path.of(sameProject ? "other" : "output/child/.."), work); //$NON-NLS-1$ //$NON-NLS-2$
                    });
                    start.countDown();
                    var x = first.get(5, TimeUnit.SECONDS);
                    var y = second.get(5, TimeUnit.SECONDS);
                    assertNotEquals(x.admitted(), y.admitted());
                    assertEquals(x.job().getId(), y.job().getId());
                    assertTrue(a.startProject("C", Path.of("independent"), p -> null).admitted()); //$NON-NLS-1$ //$NON-NLS-2$
                    jobs.await(x.job().getId(), 5000);
                }
                finally
                {
                    if (release.get() != null) { release.get().run(); }
                    callers.shutdownNow();
                    assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS));
                }
            }
        }
    }

    @Test
    public void revalidationAndExportShareProjectExclusionInBothDirections() throws Exception
    {
        for (boolean exportFirst : List.of(false, true))
        {
            try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
            {
                var export = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                var revalidate = new ProjectRevalidationJobs(jobs);
                AtomicReference<Runnable> release = new AtomicReference<>();
                BackgroundJobs.JobWork work = p -> { release.set(p.retainSlot()); return "done"; }; //$NON-NLS-1$
                String id = exportFirst
                    ? export.startProject("A", Path.of("output"), work).job().getId() //$NON-NLS-1$ //$NON-NLS-2$
                    : revalidate.start("A", work).job().getId(); //$NON-NLS-1$
                try
                {
                    jobs.await(id, 5000);
                    assertTrue(jobs.get(id).isSlotHeld());
                    var duplicate = export.startProject("A", Path.of("other"), p -> null); //$NON-NLS-1$ //$NON-NLS-2$
                    assertFalse(duplicate.admitted());
                    assertEquals(id, duplicate.job().getId());
                    assertFalse(revalidate.start("A", p -> null).admitted()); //$NON-NLS-1$
                    assertTrue(revalidate.start("B", p -> null).admitted()); //$NON-NLS-1$
                }
                finally
                {
                    release.get().run();
                }
            }
        }
    }
}
