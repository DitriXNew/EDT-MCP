// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CloneCallEvidenceTest
{
    static final String OBJECT = "{\"success\":true,\"fqn\":\"Catalog.Copy\","
        + "\"resources\":[{\"file\":\"Copy.mdo\"}]}";
    static final String SET = "{\"success\":true,\"cloneModelHashes\":{\"Catalog.Copy\":\"hash\",\"Role.Copy\":\"hash\"},"
        + "\"objects\":[{\"fqn\":\"Catalog.Copy\"},{\"fqn\":\"Role.Copy\"}],"
        + "\"resources\":[{\"file\":\"Copy.mdo\"},{\"file\":\"Role.mdo\"}]}";

    static JsonObject json(String value) { return JsonParser.parseString(value).getAsJsonObject(); }

    static void await(CountDownLatch latch)
    {
        try { assertTrue("latch deadline", latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    static void join(Thread worker) throws Exception
    {
        worker.join(5000);
        assertFalse("worker ended", worker.isAlive());
    }

    static void plan(CloneCallEvidence evidence, boolean set)
    {
        evidence.enterTransaction();
        if (set) evidence.plan(List.of("Catalog.Copy", "Role.Copy"));
        else evidence.plan("Catalog.Copy");
    }

    static void committed(JsonObject result, boolean set, boolean pending)
    {
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.toString(), result.get("mutationCommitted").getAsBoolean());
        assertFalse(result.toString(), result.has("mutationOutcomeUnknown"));
        assertFalse(result.get("persisted").getAsBoolean());
        if (set) assertEquals(List.of("Catalog.Copy", "Role.Copy"), result.getAsJsonArray("fqns").asList()
            .stream().map(e -> e.getAsString()).toList());
        else assertEquals("Catalog.Copy", result.get("fqn").getAsString());
        assertEquals(pending, result.has("manifestPending"));
        if (pending)
        {
            assertTrue(result.get("manifestPending").getAsBoolean());
            assertFalse(result.has("resources"));
            assertTrue(result.get("error").getAsString().contains("manifest is pending"));
        }
        else assertEquals(json(set ? SET : OBJECT).get("resources"), result.get("resources"));
        assertTrue(result.get("error").getAsString().contains("Do not repeat confirm"));
    }

    /** BM throws an Error out of a deadlocked body, rolls it back and runs the body again. */
    @Test
    public void aBodyRunAgainAfterADeadlockRecordsItsOwnPlanAndARevokedCallNeverRuns()
    {
        CloneCallEvidence evidence = new CloneCallEvidence();
        String result = evidence.write(() -> {
            evidence.enterTransaction();
            evidence.plan("Catalog.First");
            evidence.enterTransaction();
            evidence.plan("Catalog.Copy");
            return OBJECT;
        });
        assertEquals(OBJECT, result);
        assertEquals("Catalog.Copy", json(evidence.result(ToolResult.error("late").toJson())).get("fqn").getAsString());
        assertThrows("the call has ended", IllegalStateException.class, evidence::enterTransaction);

        CloneCallEvidence revoked = new CloneCallEvidence();
        assertTrue(revoked.revoke());
        assertThrows(IllegalStateException.class, revoked::enterTransaction);
    }

    @Test
    public void aCommittedTransactionIsNotEnteredAgainWhileItsCallStillRuns()
    {
        CloneCallEvidence evidence = new CloneCallEvidence();
        plan(evidence, false);
        evidence.committed();
        assertThrows(IllegalStateException.class, evidence::enterTransaction);
        committed(json(evidence.result(ToolResult.error("late").toJson())), false, true);
    }

    /** Signals actual entry into the production publication wait; the publisher is released only after this. */
    private static final class Publication extends CountDownLatch
    {
        final CountDownLatch waiting = new CountDownLatch(1);
        Publication() { super(1); }
        @Override public boolean await(long timeout, TimeUnit unit) throws InterruptedException
        {
            waiting.countDown();
            return super.await(timeout, unit);
        }
    }

    private static void publicationRace(boolean interrupted, boolean pending, boolean interruptWhileWaiting)
        throws Exception
    {
        for (boolean set : List.of(false, true))
        {
            Publication publication = new Publication();
            CountDownLatch capturing = new CountDownLatch(1);
            CountDownLatch publish = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CloneCallEvidence evidence = new CloneCallEvidence(value -> {
                capturing.countDown();
                await(publish);
                return CommittedCloneInventory.capture(value);
            }, pending ? 25 : 5000, publication);
            Thread worker = new Thread(() -> {
                try { evidence.write(() -> { plan(evidence, set); return set ? SET : OBJECT; }); }
                catch (Throwable e) { failure.set(e); }
            }, "clone-commit");
            worker.start();
            await(capturing); // BM returned and COMMITTED is recorded; inventory is still unpublished.
            AtomicReference<String> response = new AtomicReference<>();
            AtomicReference<Boolean> interruptPreserved = new AtomicReference<>();
            Thread caller = new Thread(() -> {
                try
                {
                    if (interrupted) Thread.currentThread().interrupt();
                    response.set(evidence.result(MutationMarkers.markErrorWithUnknownMutationOutcome(
                        ToolResult.error(interrupted ? "interrupted" : "timeout").toJson())));
                    interruptPreserved.set(Thread.currentThread().isInterrupted());
                }
                catch (Throwable e) { failure.set(e); }
            }, "clone-caller");
            try
            {
                caller.start();
                if (!pending)
                {
                    await(publication.waiting);
                    if (interruptWhileWaiting) caller.interrupt();
                    publish.countDown();
                }
                join(caller);
                assertNull(failure.get());
                committed(json(response.get()), set, pending);
                assertEquals(interrupted || interruptWhileWaiting, interruptPreserved.get());
            }
            finally
            {
                publish.countDown();
                join(worker);
                join(caller);
            }
            assertNull(failure.get());
            // Publication after the bounded fallback is still retained and replaces the pending marker.
            committed(json(evidence.result(response.get())), set, false);
        }
    }

    @Test public void timeoutWaitsForInFlightPublication() throws Exception { publicationRace(false, false, false); }
    @Test public void interruptWaitsForInFlightPublication() throws Exception { publicationRace(true, false, false); }
    @Test public void timeoutWithUnpublishedManifestStillReportsCommit() throws Exception { publicationRace(false, true, false); }
    @Test public void interruptWithUnpublishedManifestStillReportsCommit() throws Exception { publicationRace(true, true, false); }

    @Test public void interruptionDuringPublicationWaitIsPreserved() throws Exception
    { publicationRace(false, false, true); }

    @Test
    public void failedCaptureKeepsTheCommitAndPlan() throws Exception
    {
        for (boolean set : List.of(false, true))
        {
            CloneCallEvidence evidence = new CloneCallEvidence(value -> { throw new IllegalStateException("capture"); },
                0, new CountDownLatch(1));
            IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> evidence.write(() -> {
                plan(evidence, set);
                return set ? SET : OBJECT;
            }));
            assertTrue(thrown.getMessage(), thrown.getMessage().startsWith("The clone committed, but its result "
                + "could not be recorded"));
            committed(json(evidence.result(ToolResult.error("capture").toJson())), set, true);
        }
    }

    /** An owned-template set answers without model hashes; its inventory names the templates from its objects. */
    @Test
    public void aTemplateSetIsPublishedWithItsObjectsAsTheFqns()
    {
        String template = "Catalog.Catalog.Template.T";
        String templates = "{\"success\":true,\"action\":\"cloned\",\"objects\":[{\"sourceFqn\":\"" + template
            + "\",\"fqn\":\"" + template + "\",\"renamed\":false}],\"resources\":[{\"file\":\"Catalog.mdo\"}],"
            + "\"templateOwners\":[\"Catalog.Catalog\"],\"persisted\":false}";
        CloneCallEvidence evidence = new CloneCallEvidence();
        assertEquals(templates, evidence.write(() -> {
            evidence.enterTransaction();
            evidence.plan(List.of(template));
            return templates;
        }));
        JsonObject failed = json(evidence.result(ToolResult.error("verification").toJson()));
        assertTrue(failed.get("mutationCommitted").getAsBoolean());
        assertEquals(List.of(template), failed.getAsJsonArray("fqns").asList().stream()
            .map(e -> e.getAsString()).toList());
        assertEquals(json(templates).get("resources"), failed.get("resources"));
    }

    @Test
    public void rollbackDoesNotPublishAndRevocationSurvivesCleanup()
    {
        CloneCallEvidence rollback = new CloneCallEvidence();
        assertThrows(IllegalStateException.class, () -> rollback.write(() -> {
            plan(rollback, false);
            throw new IllegalStateException("rollback");
        }));
        String error = ToolResult.error("rollback").toJson();
        assertEquals(error, rollback.result(error));

        CloneCallEvidence revoked = new CloneCallEvidence();
        assertTrue(revoked.revoke());
        revoked.returned();
        assertTrue(revoked.isRevoked());
        assertFalse(revoked.enter());
        assertThrows(IllegalStateException.class, () -> revoked.write(() -> {
            fail("revoked transaction ran");
            return OBJECT;
        }));
        assertEquals(error, revoked.result(error));
    }
}
