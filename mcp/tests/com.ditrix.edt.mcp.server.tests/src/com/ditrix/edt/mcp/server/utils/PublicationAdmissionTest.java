// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

/** The mutual exclusion of a base project change and a publication, without EDT. */
public class PublicationAdmissionTest
{
    private static final List<String> CHANGE = List.of("Ext", "OldBase", "NewBase");

    @Test
    public void aReservationRefusesEveryPublicationThatSharesAProjectUntilItIsClosed()
    {
        PublicationAdmission admission = new PublicationAdmission();
        PublicationAdmission.Reservation reservation = admission.reserve(CHANGE, "holder");
        assertTrue(reservation.acquired());
        assertEquals("holder", admission.reservedBy(List.of("NewBase")));

        // the extension itself, either base, or a scope that only touches one of them
        for (List<String> scope : List.of(List.of("Ext"), List.of("OldBase"), List.of("NewBase"),
            List.of("OtherExt", "OldBase")))
        {
            try (PublicationAdmission.Publication refused = admission.admit(scope, "an update"))
            {
                assertFalse(scope.toString(), refused.admitted());
                assertEquals("holder", refused.reservedBy());
            }
            // a refused publication holds nothing: it does not block a later reservation
            assertNull(scope.toString(), admission.publishingFor(scope));
        }
        // an unrelated project is not affected
        try (PublicationAdmission.Publication unrelated = admission.admit(List.of("Unrelated"), "an update"))
        {
            assertTrue(unrelated.admitted());
        }

        reservation.close();
        assertNull(admission.reservedBy(CHANGE));
        try (PublicationAdmission.Publication after = admission.admit(List.of("Ext"), "an update"))
        {
            assertTrue(after.admitted());
        }
        assertEquals(0, admission.entries());
    }

    @Test
    public void aPublicationRefusesTheReservationForAsLongAsItIsHeld()
    {
        PublicationAdmission admission = new PublicationAdmission();
        PublicationAdmission.Publication update = admission.admit(List.of("OtherExt", "OldBase"), "the update");
        assertTrue(update.admitted());

        try (PublicationAdmission.Reservation refused = admission.reserve(CHANGE, "holder"))
        {
            assertFalse(refused.acquired());
            assertEquals("the update", refused.publishing());
            assertNull(refused.heldBy());
            // a refused reservation holds no project, not even the ones nothing publishes for
            assertNull(admission.reservedBy(CHANGE));
        }
        // a base change of projects the publication does not touch goes ahead
        try (PublicationAdmission.Reservation other = admission.reserve(List.of("Ext2", "Base2", "Base3"), "other"))
        {
            assertTrue(other.acquired());
        }

        update.close();
        try (PublicationAdmission.Reservation reservation = admission.reserve(CHANGE, "holder"))
        {
            assertTrue(reservation.acquired());
        }
        assertEquals(0, admission.entries());
    }

    @Test
    public void admissionsNestAndTheLastOneToEndFreesTheProject()
    {
        PublicationAdmission admission = new PublicationAdmission();
        // an operation and the platform call inside it, and a second operation on the same project
        PublicationAdmission.Publication operation = admission.admit(List.of("Base"), "a launch");
        PublicationAdmission.Publication inner = admission.admit(List.of("Base"), "the update");
        PublicationAdmission.Publication second = admission.admit(List.of("Base"), "a launch");
        assertTrue(operation.admitted() && inner.admitted() && second.admitted());

        inner.close();
        inner.close();
        assertFalse("closing one admission twice must not end another", admission.reserve(CHANGE_OF_BASE, "h").acquired());
        operation.close();
        assertFalse(admission.reserve(CHANGE_OF_BASE, "h").acquired());
        second.close();
        try (PublicationAdmission.Reservation reservation = admission.reserve(CHANGE_OF_BASE, "h"))
        {
            assertTrue(reservation.acquired());
        }
        assertEquals(0, admission.entries());
    }

    private static final List<String> CHANGE_OF_BASE = List.of("Ext", "Base", "NewBase");

    @Test
    public void aSecondBaseChangeIsRefusedAndReleasesNothingOfTheFirst()
    {
        PublicationAdmission admission = new PublicationAdmission();
        PublicationAdmission.Reservation first = admission.reserve(CHANGE, "set_extension_base_project for 'Ext'");
        // the same holder name, as a second call for the same extension would use
        PublicationAdmission.Reservation again = admission.reserve(CHANGE, "set_extension_base_project for 'Ext'");
        assertFalse(again.acquired());
        assertEquals("set_extension_base_project for 'Ext'", again.heldBy());
        again.close();
        assertEquals("closing the refused one must not release the first", "set_extension_base_project for 'Ext'",
            admission.reservedBy(List.of("Ext")));

        first.close();
        first.close();
        assertNull(admission.reservedBy(CHANGE));
        assertEquals(0, admission.entries());
    }

    @Test
    public void namesThatAreNotProjectsLeaveNothingBehind()
    {
        PublicationAdmission admission = new PublicationAdmission();
        for (int i = 0; i < 500; i++)
        {
            admission.admit(List.of("NoSuchProject" + i), "a launch").close();
            admission.reserve(List.of("NoSuchExtension" + i, "NoSuchBase" + i), "holder").close();
        }
        assertEquals("an entry lives only while its handle is open", 0, admission.entries());

        // null and blank names key nothing, and an empty scope is always admitted
        PublicationAdmission.Reservation reservation = admission.reserve(Arrays.asList("Ext", null, " "), "holder");
        assertTrue(reservation.acquired());
        assertEquals(1, admission.entries());
        assertTrue(admission.admit(Arrays.asList(null, ""), "x").admitted());
        assertTrue(admission.admit(null, "x").admitted());
        assertTrue(admission.admit(List.of(), "x").admitted());
        assertEquals(1, admission.entries());
        reservation.close();
        assertEquals(0, admission.entries());
    }

    @Test
    public void aScopeThatMovedBetweenItsReadingAndTheAdmissionIsReadAgain()
    {
        PublicationAdmission admission = new PublicationAdmission();
        // the base of OtherExt changed from OldBase to NewBase right after the scope was read
        AtomicInteger readings = new AtomicInteger();
        PublicationAdmission.Publication publication = admission.admitReading(
            () -> readings.getAndIncrement() == 0 ? List.of("OtherExt", "OldBase") : List.of("OtherExt", "NewBase"),
            "a launch");
        assertTrue(publication.admitted());
        assertEquals("read, admitted, read again, admitted again, read once more to agree", 3, readings.get());
        assertEquals("keyed by the base the project really has", "a launch",
            admission.publishingFor(List.of("NewBase")));
        assertNull("and no longer by the base it had", admission.publishingFor(List.of("OldBase")));
        publication.close();
        assertEquals(0, admission.entries());

        // a scope that does not move is read twice and admitted once
        readings.set(0);
        try (PublicationAdmission.Publication stable = admission.admitReading(() -> {
            readings.incrementAndGet();
            return List.of("OtherExt", "OldBase");
        }, "a launch"))
        {
            assertTrue(stable.admitted());
            assertEquals(2, readings.get());
        }

        // the second reading lands on a reserved project: refused, and the first admission is not left behind
        try (PublicationAdmission.Reservation reservation = admission.reserve(List.of("Ext", "NewBase"), "holder"))
        {
            readings.set(0);
            PublicationAdmission.Publication refused = admission.admitReading(
                () -> readings.getAndIncrement() == 0 ? List.of("OtherExt", "OldBase") : List.of("OtherExt", "NewBase"),
                "a launch");
            assertFalse(refused.admitted());
            assertEquals("holder", refused.reservedBy());
            assertNull(admission.publishingFor(List.of("OtherExt", "OldBase", "NewBase")));
        }

        // a scope that never settles still ends, keyed by its last reading
        readings.set(0);
        PublicationAdmission.Publication restless = admission.admitReading(
            () -> List.of("Restless", "Base" + readings.getAndIncrement()), "a launch");
        assertTrue(restless.admitted());
        assertTrue(readings.get() <= 8);
        restless.close();
        assertEquals(0, admission.entries());
    }

    @Test
    public void aHandleWithoutANameStillHolds()
    {
        // the name is what marks a project as held: a missing one must not read as "free"
        PublicationAdmission admission = new PublicationAdmission();
        try (PublicationAdmission.Reservation reservation = admission.reserve(List.of("Ext", "Base"), null))
        {
            assertTrue(reservation.acquired());
            assertFalse(admission.admit(List.of("Base"), "a launch").admitted());
            assertFalse(admission.reserve(List.of("Base", "Other"), "second").acquired());
        }
        try (PublicationAdmission.Publication publication = admission.admit(List.of("Base"), null))
        {
            assertTrue(publication.admitted());
            assertFalse(admission.reserve(List.of("Ext", "Base"), "holder").acquired());
        }
        assertEquals(0, admission.entries());
    }

    @Test
    public void theRefusalNamesTheHolderAndTheProject()
    {
        String refusal = PublicationAdmission.refusal("set_extension_base_project for 'Ext'", "Base");
        assertTrue(refusal, refusal.contains("base project change is in progress"));
        assertTrue(refusal, refusal.contains("set_extension_base_project for 'Ext'"));
        assertTrue(refusal, refusal.contains("'Base'"));
        assertTrue(refusal, refusal.contains("Retry"));
        // a project that could not be named still gets a sentence, not "'null'"
        assertFalse(PublicationAdmission.refusal("holder", null).contains("null"));
        assertSame(PublicationAdmission.shared(), PublicationAdmission.shared());
    }

    @Test
    public void aReservationAndAPublicationNeverHoldTheSameProjectTogether() throws Exception
    {
        PublicationAdmission admission = new PublicationAdmission();
        AtomicInteger changing = new AtomicInteger();
        AtomicInteger publishing = new AtomicInteger();
        List<String> overlaps = new ArrayList<>();
        int rounds = 4_000;
        CountDownLatch start = new CountDownLatch(1);
        Thread changer = new Thread(() -> {
            await(start);
            for (int i = 0; i < rounds; i++)
            {
                try (PublicationAdmission.Reservation reservation = admission.reserve(CHANGE_OF_BASE, "holder"))
                {
                    if (reservation.acquired())
                    {
                        changing.incrementAndGet();
                        if (publishing.get() != 0)
                        {
                            synchronized (overlaps)
                            {
                                overlaps.add("reserved while publishing");
                            }
                        }
                        changing.decrementAndGet();
                    }
                }
            }
        });
        Thread publisher = new Thread(() -> {
            await(start);
            for (int i = 0; i < rounds; i++)
            {
                try (PublicationAdmission.Publication publication = admission.admit(List.of("Base"), "the update"))
                {
                    if (publication.admitted())
                    {
                        publishing.incrementAndGet();
                        if (changing.get() != 0)
                        {
                            synchronized (overlaps)
                            {
                                overlaps.add("published while reserved");
                            }
                        }
                        publishing.decrementAndGet();
                    }
                }
            }
        });
        changer.start();
        publisher.start();
        start.countDown();
        changer.join(30_000);
        publisher.join(30_000);
        assertFalse(changer.isAlive() || publisher.isAlive());
        assertEquals(List.of(), overlaps);
        assertEquals(0, admission.entries());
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
