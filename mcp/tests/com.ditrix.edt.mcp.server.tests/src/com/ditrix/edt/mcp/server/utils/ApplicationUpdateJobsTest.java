// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

public class ApplicationUpdateJobsTest
{
    @Test
    public void findsRunningJobForAnyListedProjectAndIgnoresOthers() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            var submission = updates.start("Base", "app", () -> {
                entered.countDown();
                await(release);
                return "done";
            });
            assertTrue(submission.admitted());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            String id = submission.job().getId();

            assertEquals(id, updates.runningJobIdForAnyProject(Set.of("Ext", "Base")));
            assertEquals(id, updates.runningJobIdForAnyProject(List.of("Base")));
            assertNull(updates.runningJobIdForAnyProject(Set.of("Ext", "Other")));

            release.countDown();
            assertNotNull(jobs.await(id, 5_000));
            assertNull(updates.runningJobIdForAnyProject(Set.of("Base")));
        }
    }

    @Test
    public void emptyOrNullSetFindsNothing() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            assertNull(updates.runningJobIdForAnyProject(Set.of()));
            assertNull(updates.runningJobIdForAnyProject(null));
        }
    }

    @Test
    public void finishedUnclaimedJobIsIgnored() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            var submission = updates.start("Base", "app", () -> "done");
            jobs.await(submission.job().getId(), 5_000);
            // A completed job nobody is waiting on is no longer an obstacle.
            assertNull(updates.runningJobIdForAnyProject(Set.of("Base")));
        }
    }

    @Test
    public void reservationRefusesWhileAnUpdateRunsAndHoldsNothing() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            var submission = updates.start("Base", "app", () -> {
                entered.countDown();
                await(release);
                return "done";
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try (var reservation = updates.reserve(List.of("Ext", "Base"), "holder"))
            {
                assertFalse(reservation.acquired());
                assertEquals(submission.job().getId(), reservation.runningJobId());
                // a refused reservation holds no project
                assertNull(updates.reservedBy(List.of("Ext", "Base")));
            }
            release.countDown();
            assertNotNull(jobs.await(submission.job().getId(), 5_000));
        }
    }

    @Test
    public void reservationBlocksAdmissionUntilClosed() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            var reservation = updates.reserve(List.of("Ext", "OldBase", "NewBase"), "holder");
            assertTrue(reservation.acquired());
            assertEquals("holder", updates.reservedBy(List.of("NewBase")));

            // keyed by the extension itself, by a base, or by another project whose effective project is reserved
            for (var blocked : List.of(updates.start("Ext", "app", () -> "x"),
                updates.start("NewBase", "app", () -> "x"),
                updates.start("Other", "app", () -> "x", List.of("Other", "OldBase"))))
            {
                assertFalse(blocked.admitted());
                assertNull(blocked.job());
                assertEquals("holder", blocked.reservedBy());
            }
            // an unrelated project is not affected
            var unrelated = updates.start("Unrelated", "app", () -> "ok");
            assertTrue(unrelated.admitted());
            assertNull(unrelated.reservedBy());
            assertNotNull(jobs.await(unrelated.job().getId(), 5_000));

            // another holder cannot take an overlapping project
            try (var second = updates.reserve(List.of("NewBase", "Else"), "second"))
            {
                assertFalse(second.acquired());
                assertEquals("holder", second.heldBy());
                assertNull(updates.reservedBy(List.of("Else")));
            }
            reservation.close();
            assertNull(updates.reservedBy(List.of("Ext", "OldBase", "NewBase")));
            var after = updates.start("Ext", "app", () -> "ok");
            assertTrue(after.admitted());
            assertNotNull(jobs.await(after.job().getId(), 5_000));
        }
    }

    @Test
    public void reservationSeesAJobByEveryProjectItInvolvesNotOnlyByItsKey() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            // asked for another extension of the base; the update publishes from the base
            var submission = updates.start("OtherExt", "app", () -> {
                entered.countDown();
                await(release);
                return "done";
            }, List.of("OtherExt", "Base"));
            assertTrue(submission.admitted());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            String id = submission.job().getId();

            assertEquals(id, updates.runningJobIdForAnyProject(Set.of("Ext", "Base", "NewBase")));
            assertEquals(id, updates.runningJobId("OtherExt", "app"));
            try (var reservation = updates.reserve(List.of("Ext", "Base", "NewBase"), "holder"))
            {
                assertFalse("the job publishes from the base, so the base change must wait for it",
                    reservation.acquired());
                assertEquals(id, reservation.runningJobId());
                assertNull(updates.reservedBy(List.of("Ext", "Base", "NewBase")));
            }
            // a base change that shares no project with the job is not held up
            try (var unrelated = updates.reserve(List.of("Ext2", "Base2"), "holder"))
            {
                assertTrue(unrelated.acquired());
            }
            release.countDown();
            assertNotNull(jobs.await(id, 5_000));
            try (var reservation = updates.reserve(List.of("Ext", "Base", "NewBase"), "holder"))
            {
                assertTrue(reservation.acquired());
            }
        }
    }

    @Test
    public void reservationIsRefusedWhileSomethingElsePublishes() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            PublicationAdmission admission = new PublicationAdmission();
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs, admission);
            // a launch, or the platform update of a job this registry no longer lists
            PublicationAdmission.Publication launch = admission.admit(List.of("Base"), "a launch of 'app'");
            try (var reservation = updates.reserve(List.of("Ext", "Base", "NewBase"), "holder"))
            {
                assertFalse(reservation.acquired());
                assertEquals("a launch of 'app'", reservation.publishing());
                assertNull(reservation.runningJobId());
                assertNull(reservation.heldBy());
                assertNull(updates.reservedBy(List.of("Ext", "Base", "NewBase")));
            }
            launch.close();
            try (var reservation = updates.reserve(List.of("Ext", "Base", "NewBase"), "holder"))
            {
                assertTrue(reservation.acquired());
                // and the other way round: nothing is admitted to publish under the reservation
                assertFalse(admission.admit(List.of("OtherExt", "Base"), "a launch").admitted());
            }
            assertTrue(admission.admit(List.of("OtherExt", "Base"), "a launch").admitted());
        }
    }

    @Test
    public void aReservationSurvivesTheReplacementOfTheJobRegistry() throws Exception
    {
        PublicationAdmission admission = new PublicationAdmission();
        ApplicationUpdateJobs.Reservation reservation;
        try (BackgroundJobs before = new BackgroundJobs(8, 1))
        {
            reservation = new ApplicationUpdateJobs(before, admission).reserve(List.of("Ext", "Base"), "holder");
            assertTrue(reservation.acquired());
        }
        // the MCP server restarted: a new job registry, the same admission
        try (BackgroundJobs after = new BackgroundJobs(8, 1))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(after, admission);
            var blocked = updates.start("Base", "app", () -> "x");
            assertFalse(blocked.admitted());
            assertEquals("holder", blocked.reservedBy());
            reservation.close();
            var admitted = updates.start("Base", "app", () -> "ok");
            assertTrue(admitted.admitted());
            assertNotNull(after.await(admitted.job().getId(), 5_000));
        }
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
