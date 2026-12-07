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
}
