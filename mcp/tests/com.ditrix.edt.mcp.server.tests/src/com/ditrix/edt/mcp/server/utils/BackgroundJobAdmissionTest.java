// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.nio.file.Files;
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
    public void unresolvableDestinationIsRefusedBeforeAdmission() throws Exception
    {
        for (java.io.IOException failure : List.of(new java.nio.file.AccessDeniedException("unreadable"), //$NON-NLS-1$
            new java.nio.file.NoSuchFileException("unmounted-root"))) //$NON-NLS-1$
        {
            try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
            {
                Path unavailable = org.mockito.Mockito.mock(Path.class);
                org.mockito.Mockito.when(unavailable.toAbsolutePath()).thenReturn(unavailable);
                org.mockito.Mockito.when(unavailable.normalize()).thenReturn(unavailable);
                org.mockito.Mockito.when(unavailable.toRealPath()).thenThrow(failure);
                var admission = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                var rejected = assertThrows(java.io.UncheckedIOException.class,
                    () -> admission.startProject("A", unavailable, p -> { fail("export ran"); return null; })); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(failure.getClass(), rejected.getCause().getClass());
            }
        }
    }

    @Test
    public void ancestorAndDescendantDestinationsConflictInBothOrders() throws Exception
    {
        Path parent = Files.createTempDirectory("export-admission"); //$NON-NLS-1$
        try
        {
            for (boolean childFirst : List.of(false, true))
            {
                Path tree = parent.resolve("tree"); //$NON-NLS-1$
                assertDestinationConflict(childFirst ? tree.resolve("sub") : tree, //$NON-NLS-1$
                    childFirst ? tree : tree.resolve("sub"), parent.resolve("tree-other")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        finally { assertTrue(BinaryToXmlConverter.deleteQuietly(parent)); }
    }

    @Test
    public void symlinkedExistingPrefixesConflictWithTheRealTree() throws Exception
    {
        Path parent = Files.createTempDirectory("export-admission-alias"); //$NON-NLS-1$
        try
        {
            Path real = Files.createDirectory(parent.resolve("real")); //$NON-NLS-1$
            Path alias = Files.createSymbolicLink(parent.resolve("alias"), real); //$NON-NLS-1$
            for (boolean aliasFirst : List.of(false, true))
            {
                Path missing = real.resolve("missing/out"); //$NON-NLS-1$
                Path aliased = alias.resolve("missing/out"); //$NON-NLS-1$
                assertDestinationConflict(aliasFirst ? aliased : missing, aliasFirst ? missing : aliased,
                    alias.resolve("different/out")); //$NON-NLS-1$
            }
            assertDestinationConflict(real, alias.resolve("missing/sub"), parent.resolve("elsewhere")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally { assertTrue(BinaryToXmlConverter.deleteQuietly(parent)); }
    }

    private void assertDestinationConflict(Path first, Path second, Path unrelated) throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            var a = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            var b = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            AtomicReference<Runnable> release = new AtomicReference<>();
            var admitted = a.startProject("A", first, p -> { release.set(p.retainSlot()); return null; }); //$NON-NLS-1$
            try
            {
                jobs.await(admitted.job().getId(), 5000);
                var refused = b.startProject("B", second, p -> { fail("conflicting export ran"); return null; }); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(admitted.admitted());
                assertFalse(refused.admitted());
                assertEquals(admitted.job().getId(), refused.job().getId());
                assertTrue(b.startProject("C", unrelated, p -> null).admitted()); //$NON-NLS-1$
            }
            finally { release.get().run(); }
        }
    }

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

    /** A job that blocks until released, so its reservation stays held while the test probes it. */
    private static BackgroundJobs.JobWork blocked(CountDownLatch release)
    {
        return p -> { assertTrue(release.await(10, TimeUnit.SECONDS)); return "done"; }; //$NON-NLS-1$
    }

    @Test
    public void allProjectsConflictsWithEveryProjectTargetBothWays() throws Exception
    {
        for (boolean allFirst : List.of(false, true))
        {
            try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
            {
                var clean = new BackgroundJobAdmission(jobs, "clean", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                var revalidate = new ProjectRevalidationJobs(jobs);
                var export = new BackgroundJobAdmission(jobs, "export", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                CountDownLatch release = new CountDownLatch(1);
                try
                {
                    String id = allFirst ? clean.startExclusive(null, true, blocked(release)).job().getId()
                        : revalidate.start("A", blocked(release)).job().getId(); //$NON-NLS-1$
                    if (allFirst)
                    {
                        var other = revalidate.start("A", p -> null); //$NON-NLS-1$
                        assertFalse(other.admitted());
                        assertEquals(id, other.job().getId());
                    }
                    else
                    {
                        var other = clean.startExclusive(null, true, p -> null);
                        assertFalse(other.admitted());
                        assertEquals(id, other.job().getId());
                    }
                    if (allFirst)
                    {
                        assertFalse(export.startProject("Z", Path.of("out"), p -> null).admitted()); //$NON-NLS-1$ //$NON-NLS-2$
                        assertFalse(clean.startExclusive(null, true, p -> null).admitted());
                    }
                }
                finally { release.countDown(); }
            }
        }
    }

    @Test
    public void exclusiveKeySerializesCleansOnly() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            var clean = new BackgroundJobAdmission(jobs, "clean", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            var revalidate = new ProjectRevalidationJobs(jobs);
            CountDownLatch release = new CountDownLatch(1);
            try
            {
                var cleanX = clean.startExclusive("X", false, blocked(release)); //$NON-NLS-1$
                assertTrue(cleanX.admitted());
                assertTrue(revalidate.start("Y", blocked(release)).admitted()); //$NON-NLS-1$
                // Z is held by nothing, yet the second clean is refused by the tool-wide key alone.
                var cleanZ = clean.startExclusive("Z", false, p -> null); //$NON-NLS-1$
                assertFalse(cleanZ.admitted());
                assertEquals(cleanX.job().getId(), cleanZ.job().getId());
                assertFalse(revalidate.start("X", p -> null).admitted()); //$NON-NLS-1$
            }
            finally { release.countDown(); }
        }
    }

    @Test
    public void exclusiveReservationLivesUntilTheRetainedSlotIsReleased() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            var clean = new BackgroundJobAdmission(jobs, "clean", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            AtomicReference<Runnable> release = new AtomicReference<>();
            String id = clean.startExclusive("X", false, p -> { release.set(p.retainSlot()); return "done"; }) //$NON-NLS-1$ //$NON-NLS-2$
                .job().getId();
            jobs.await(id, 5000);
            assertTrue(jobs.get(id).isSlotHeld());
            assertFalse(clean.startExclusive("Y", false, p -> null).admitted()); //$NON-NLS-1$
            assertFalse(clean.startExclusive(null, true, p -> null).admitted());
            release.get().run();
            assertTrue(clean.startExclusive(null, true, p -> null).admitted());
        }
    }

    @Test
    public void workInsideAJobJoinsItsReservationButOtherJobsStillRefuse() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            var writer = new BackgroundJobAdmission(jobs, "resync_to_disk", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            var clean = new BackgroundJobAdmission(jobs, "clean_project", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull("the test thread runs no job", BackgroundJobAdmission.heldByCurrentThread(jobs)); //$NON-NLS-1$
            CountDownLatch otherClean = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<String> own = new AtomicReference<>();
            AtomicReference<BackgroundJobAdmission.Submission> underOwn = new AtomicReference<>();
            AtomicReference<BackgroundJobAdmission.Submission> underOther = new AtomicReference<>();
            String holder = writer.startProject("A", null, progress -> { //$NON-NLS-1$
                BackgroundJobAdmission.Held held = BackgroundJobAdmission.heldByCurrentThread(jobs);
                own.set(held.jobId());
                underOwn.set(clean.reserveExclusiveUnder(held, "A", false)); //$NON-NLS-1$
                assertTrue(otherClean.await(10, TimeUnit.SECONDS));
                underOther.set(clean.reserveExclusiveUnder(held, "A", false)); //$NON-NLS-1$
                release.await(10, TimeUnit.SECONDS);
                return null;
            }).job().getId();
            try
            {
                for (int i = 0; i < 100 && underOwn.get() == null; i++)
                {
                    Thread.sleep(20);
                }
                assertEquals("the held reservation is the job's own", holder, own.get()); //$NON-NLS-1$
                assertTrue("its own project key does not refuse it", underOwn.get().admitted()); //$NON-NLS-1$
                assertEquals(holder, underOwn.get().job().getId());
                // the clean key joined the holder: a clean of another project is refused by the holder
                var refused = clean.startExclusive("B", false, p -> null); //$NON-NLS-1$
                assertFalse(refused.admitted());
                assertEquals(holder, refused.job().getId());
            }
            finally
            {
                otherClean.countDown();
            }
            for (int i = 0; i < 100 && underOther.get() == null; i++)
            {
                Thread.sleep(20);
            }
            assertTrue("the same holder may join twice", underOther.get().admitted()); //$NON-NLS-1$
            release.countDown();
            jobs.await(holder, 5000);
            boolean freed = false;
            for (int i = 0; i < 100 && !freed; i++)
            {
                freed = clean.startExclusive("B", false, p -> null).admitted(); //$NON-NLS-1$
                Thread.sleep(freed ? 0 : 20);
            }
            assertTrue("the joined keys end with the holder", freed); //$NON-NLS-1$
        }
    }

    @Test
    public void workInsideAJobIsRefusedByAnotherJobsKey() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            var writer = new BackgroundJobAdmission(jobs, "resync_to_disk", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            var clean = new BackgroundJobAdmission(jobs, "clean_project", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            CountDownLatch release = new CountDownLatch(1);
            String other = clean.startExclusive("B", false, p -> { //$NON-NLS-1$
                release.await(10, TimeUnit.SECONDS);
                return null;
            }).job().getId();
            try
            {
                String holder = writer.startProject("A", null, progress -> //$NON-NLS-1$
                    clean.reserveExclusiveUnder(BackgroundJobAdmission.heldByCurrentThread(jobs), "A", false)) //$NON-NLS-1$
                    .job().getId();
                var result = (BackgroundJobAdmission.Submission)jobs.await(holder, 5000).getResult();
                assertFalse("one clean per server: another clean job refuses it", result.admitted()); //$NON-NLS-1$
                assertEquals(other, result.job().getId());
            }
            finally
            {
                release.countDown();
                jobs.await(other, 5000);
            }
        }
    }
}
