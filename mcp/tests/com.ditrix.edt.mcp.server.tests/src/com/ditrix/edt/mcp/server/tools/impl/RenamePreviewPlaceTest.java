/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import com.ditrix.edt.mcp.server.tools.rename.HostedRename;
import com.ditrix.edt.mcp.server.tools.rename.RenameDeadline;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreviewJobs;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreviewPage;
import com.ditrix.edt.mcp.server.tools.rename.RenameTextPolicy;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/**
 * Round 3 of #803: an attached preview answers exactly what its own call would have answered (its
 * spelling, its timeout), and a preview whose UI-thread hand-off timed out keeps its place until
 * EDT actually finishes building it.
 */
public class RenamePreviewPlaceTest
{
    private static final String PREVIEW = "---\naction: preview\ncontentHash: abc\n---\n";
    private static final String ENGLISH_FIELD = "Catalog.Products.Form.ItemForm.Field.Price";
    /** The same element with Russian type, form and kind tokens. */
    private static final String RUSSIAN_FIELD = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Products."
        + "\u0424\u043e\u0440\u043c\u0430.ItemForm.\u041f\u043e\u043b\u0435.Price";
    /** What the service echoes for {@link #RUSSIAN_FIELD}: only the leading type token normalized. */
    private static final String RUSSIAN_FIELD_ECHO = "Catalog.Products."
        + "\u0424\u043e\u0440\u043c\u0430.ItemForm.\u041f\u043e\u043b\u0435.Price";

    @Test
    public void testRussianAndEnglishFormElementSpellingsEachGetTheirOwnAnswer() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            try
            {
                RenameMetadataObjectTool tool = tool(jobs);
                String english = jobId(start(tool, ENGLISH_FIELD, "Cost", 0, 5_000L, (progress, monitor) -> {
                    await(release);
                    return "objectFqn: " + ENGLISH_FIELD;
                }));
                // Attached to the English job this would be its Pending answer; on its own job the
                // Russian call gets the preview its own synchronous call would have returned.
                String russian = start(tool, RUSSIAN_FIELD, "Cost", 5, 5_000L,
                    (progress, monitor) -> "objectFqn: " + RUSSIAN_FIELD_ECHO);
                assertEquals("objectFqn: " + RUSSIAN_FIELD_ECHO, russian);
                release.countDown();
                assertEquals("objectFqn: " + ENGLISH_FIELD, jobs.await(english, 5_000L).getResult());
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test
    public void testTheSameSpellingAndTheTypeTokenAliasStillAttach() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            try
            {
                RenameMetadataObjectTool tool = tool(jobs);
                HostedRename.IRenameAction blocked = blocked(release);
                String first = jobId(start(tool, RUSSIAN_FIELD, "Cost", 0, 5_000L, blocked));
                assertEquals(first, jobId(start(tool, RUSSIAN_FIELD, "Cost", 0, 5_000L, blocked)));
                // The service echoes a Russian type token as the English one, so both answers match.
                assertEquals(first, jobId(start(tool, RUSSIAN_FIELD_ECHO, "Cost", 0, 5_000L, blocked)));
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test
    public void testADifferentTimeoutStartsItsOwnPreview() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            try
            {
                RenameMetadataObjectTool tool = tool(jobs);
                HostedRename.IRenameAction blocked = blocked(release);
                String first = jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, blocked));
                String longer = jobId(start(tool, "Catalog.Products", "Goods", 0, 6_000L, blocked));
                assertNotEquals("A call must not run under another caller's timeout", first, longer);
                assertEquals(first, jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, blocked)));
                String refused = start(tool, "Catalog.Products", "Goods", 0, 7_000L, blocked);
                assertTrue("A third timeout is a third preview, subject to the limit: " + refused,
                    refused.contains("the limit for rename previews"));
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test(timeout = 60_000)
    public void testATimedOutPreviewKeepsItsPlaceUntilEdtFinishesBuildingIt() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            RenameMetadataObjectTool tool = tool(jobs);
            try
            {
                HostedRename.IRenameAction stuck = blocked(release);
                String first = jobId(start(tool, "Catalog.Products", "Goods", 0, 500L, stuck));
                String second = jobId(start(tool, "Catalog.Other", "Items", 0, 500L, stuck));
                for (String id : new String[] {first, second})
                {
                    JobSnapshot failed = jobs.await(id, 20_000L);
                    assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
                    assertTrue(failed.getErrorMessage(), failed.getErrorMessage().contains("This was a PREVIEW"));
                }

                String third = start(tool, "Catalog.Third", "More", 0, 500L, stuck);
                assertTrue("Two orphaned hand-offs still hold both places: " + third,
                    third.contains("2 other rename previews are already running, the limit for rename "
                        + "previews. 2 of them already ended (a timeout or cancel_job), but EDT's own "
                        + "refactoring pass for them is still running in the background: our part "
                        + "stopped, EDT's pass cannot be interrupted, so such a place is freed only when "
                        + "that pass returns. Nothing was renamed. Retry shortly;"));

                String again = start(tool, "Catalog.Products", "Goods", 0, 500L, stuck);
                assertTrue("The same preview must not start on top of the orphaned one: " + again,
                    again.contains("A previous preview of 'Catalog.Products' -> 'Goods' (job '" + first
                        + "') already ended (a timeout or cancel_job), but EDT's own refactoring pass "
                        + "for it is still running in the background"));
                assertEquals(2, heldPlaces(tool));

                release.countDown();
                long deadline = System.nanoTime() + 20_000_000_000L;
                while (heldPlaces(tool) != 0 && System.nanoTime() < deadline)
                {
                    Thread.sleep(20L);
                }
                assertEquals("The places come back once EDT finishes the hand-offs", 0, heldPlaces(tool));
                assertEquals(PREVIEW, start(tool, "Catalog.Third", "More", 5, 5_000L, (progress, monitor) -> PREVIEW));
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test
    public void testGuideNamesTheAttachKeyAndTheHeldPlace()
    {
        String guide = new RenameMetadataObjectTool().getGuide();
        assertTrue(guide.contains("the same project, objectFqn, newName and effective `timeout` attaches"));
        assertTrue(guide.contains("runs its own preview, and so does a different timeout"));
        assertTrue(guide.contains("A preview is computed in the background, not on EDT's UI thread, so "
            + "EDT stays responsive while it runs."));
        assertTrue(guide.contains("`cancel_job` stops a preview at any point, since a preview changes "
            + "nothing: while it settles the work never starts, and later its passes stop at their next "
            + "check."));
        assertFalse("A preview is no longer committed at a UI-thread hand-off",
            guide.contains("`cancel_job` reports `alreadyCommitted`"));
        assertFalse(guide.contains("(timeout or cancellation)"));
        assertTrue(guide.contains("A preview whose job ended (a timeout or `cancel_job`) while that pass "
            + "was still running keeps its place until the pass returns"));
        assertTrue(guide.contains("a new preview of the same project, objectFqn and newName is refused "
            + "whatever its `timeout` - retry shortly. A pass that never returns blocks new previews "
            + "until EDT is restarted."));
        assertFalse("No time cap releases a held place", guide.contains("at most an hour"));
        assertFalse(guide.contains("A preview that reported a timeout keeps its place"));
        assertFalse(guide.contains("attach to one job"));
        assertFalse(guide.contains("keeps the timeout budget of the first submission"));
    }

    /**
     * A preview still in its settle has no hand-off in flight, but its job is RUNNING: it keeps its
     * attach entry and its place. Giving the place back there would start a duplicate job for the
     * same call and let a third preview past the limit.
     */
    @Test(timeout = 60_000)
    public void testAPreviewStillSettlingKeepsItsAttachEntryAndItsPlace() throws Exception
    {
        CountDownLatch settle = new CountDownLatch(1);
        AtomicInteger settling = new AtomicInteger();
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            RenameMetadataObjectTool tool = tool(jobs, (project, timeout) -> {
                settling.incrementAndGet();
                await(settle);
                return null;
            });
            try
            {
                String first = jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, (progress, monitor) -> PREVIEW));
                awaitCount(settling, 1);
                assertEquals("A call during the settle attaches to the running job", first,
                    jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, (progress, monitor) -> PREVIEW)));
                String second = jobId(start(tool, "Catalog.Other", "Items", 0, 5_000L, (progress, monitor) -> PREVIEW));
                awaitCount(settling, 2);
                assertEquals("Both settling previews hold a place", 2, heldPlaces(tool));
                String third = start(tool, "Catalog.Third", "More", 0, 5_000L, (progress, monitor) -> PREVIEW);
                assertTrue("A third preview is refused while two settle: " + third,
                    third.contains("2 other rename previews are already running, the limit for rename "
                        + "previews. Poll them with get_job_status"));
                assertEquals("No duplicate job was started", 2, settling.get());

                settle.countDown();
                assertEquals(PREVIEW, jobs.await(first, 20_000L).getResult());
                assertEquals(PREVIEW, jobs.await(second, 20_000L).getResult());
            }
            finally
            {
                settle.countDown();
            }
        }
    }

    /**
     * A job that left RUNNING while it was still settling gave its place back, so its body must not
     * go on to the UI-thread hand-off: that work would run uncounted. A registry cancel cannot
     * produce this state - the job stays RUNNING until its worker unwinds - but stopping the
     * registry fails it at once, exactly as the registry deadline does.
     */
    @Test(timeout = 60_000)
    public void testAPreviewWhoseJobEndedWhileSettlingNeverStartsItsUiThreadWork() throws Exception
    {
        CountDownLatch settle = new CountDownLatch(1);
        CountDownLatch inSettle = new CountDownLatch(1);
        CountDownLatch settled = new CountDownLatch(1);
        AtomicInteger uiWork = new AtomicInteger();
        BackgroundJobs jobs = new BackgroundJobs(10, 4);
        Thread closer = new Thread(jobs::close, "rename-preview-place-test-close");
        try
        {
            RenameMetadataObjectTool tool = tool(jobs, (project, timeout) -> {
                inSettle.countDown();
                awaitSwallowingInterrupts(settle);
                settled.countDown();
                return null;
            });
            String id = jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, (progress, monitor) -> {
                uiWork.incrementAndGet();
                return PREVIEW;
            }));
            assertTrue("The job must reach its settle", inSettle.await(20, TimeUnit.SECONDS));

            closer.start();
            long deadline = System.nanoTime() + 20_000_000_000L;
            while (isRunning(jobs, id) && System.nanoTime() < deadline)
            {
                Thread.sleep(10L);
            }
            JobSnapshot ended = jobs.get(id);
            assertNotNull(ended);
            assertEquals(BackgroundJobs.Status.FAILED, ended.getStatus());
            assertTrue(ended.getErrorMessage(), ended.getErrorMessage().contains("EDT-MCP is stopping"));
            assertEquals("The place comes back once the job left RUNNING", 0, heldPlaces(tool));

            // Released well before close() escalates to shutdownNow (after its 2 s grace), so the
            // body runs on with its interrupt already swallowed by the settle.
            settle.countDown();
            assertTrue(settled.await(20, TimeUnit.SECONDS));
            long quiet = System.nanoTime() + 3_000_000_000L;
            while (uiWork.get() == 0 && System.nanoTime() < quiet)
            {
                Thread.sleep(10L);
            }
            assertEquals("The job body must not hand off after its place was given back", 0, uiWork.get());
            closer.join(30_000L);
            assertFalse("close() must return once the worker unwound", closer.isAlive());
        }
        finally
        {
            settle.countDown();
            if (!closer.isAlive())
            {
                jobs.close();
            }
        }
    }

    /**
     * A retry with a larger timeout - what the preview's own timeout error suggests - is the same
     * rename: while EDT still builds the earlier preview it is refused, not queued behind it.
     */
    @Test(timeout = 60_000)
    public void testALargerTimeoutIsRefusedWhileEdtStillBuildsTheEarlierPreview() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            RenameMetadataObjectTool tool = tool(jobs);
            try
            {
                String first = jobId(start(tool, "Catalog.Products", "Goods", 0, 500L, blocked(release)));
                JobSnapshot failed = jobs.await(first, 20_000L);
                assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
                assertTrue(failed.getErrorMessage(), failed.getErrorMessage().contains("EDT did not finish "
                    + "computing the change points in time, so the preview was stopped: its own passes end "
                    + "at their next check, but EDT's refactoring pass cannot be interrupted and runs to "
                    + "its end in the background (EDT's UI thread stays free). A new preview of this "
                    + "rename, with any timeout, is refused until the stopped work has ended. Then retry "
                    + "with a larger bound, or rename the object in EDT's metadata editor."));

                AtomicInteger uiWork = new AtomicInteger();
                String larger = start(tool, "Catalog.Products", "Goods", 0, 5_000L, (progress, monitor) -> {
                    uiWork.incrementAndGet();
                    return PREVIEW;
                });
                assertTrue("A larger timeout must not start on top of the still-building preview: " + larger,
                    larger.contains("A previous preview of 'Catalog.Products' -> 'Goods' (job '" + first
                        + "') already ended (a timeout or cancel_job), but EDT's own refactoring pass for "
                        + "it is still running in the background: our part stopped, EDT's pass cannot be "
                        + "interrupted. A new preview of the same rename is not started beside it, whatever "
                        + "its timeout. Nothing was renamed. Retry shortly; this refusal stops once that "
                        + "pass returns."));
                assertEquals(1, heldPlaces(tool));

                release.countDown();
                long deadline = System.nanoTime() + 20_000_000_000L;
                while (heldPlaces(tool) != 0 && System.nanoTime() < deadline)
                {
                    Thread.sleep(20L);
                }
                assertEquals(0, heldPlaces(tool));
                assertEquals(PREVIEW, start(tool, "Catalog.Products", "Goods", 5, 5_000L, (progress, monitor) -> {
                    uiWork.incrementAndGet();
                    return PREVIEW;
                }));
                assertEquals("Only the retry after EDT finished built a preview", 1, uiWork.get());
            }
            finally
            {
                release.countDown();
            }
        }
    }

    /** The first progress line names the spelling every attached call shares, not the first caller's. */
    @Test
    public void testTheAcceptedLineNamesTheNormalizedTarget() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            try
            {
                String pending = start(tool(jobs), "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Products",
                    "Goods", 0, 5_000L, blocked(release));
                // The renderer escapes '>' in progress lines.
                assertTrue(pending, pending.contains("Accepted the rename preview for Catalog.Products -\\> Goods."));
                assertFalse(pending, pending.contains("preview for \u0421\u043f\u0440\u0430\u0432"));
            }
            finally
            {
                release.countDown();
            }
        }
    }

    /**
     * A place whose UI-thread work has not ended is released by the Job's end signal and by
     * nothing else - in particular not by time. Work that never ends is a wedged UI thread, and a
     * new preview would only queue behind it, so no timer may hand its place back.
     */
    @Test(timeout = 60_000)
    public void testAHeldPlaceIsReleasedOnlyByTheEndSignalNeverByTime() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger ended = new AtomicInteger();
        try
        {
            String answer = RenameDeadline.runRenameBounded("Catalog.Products", "Goods", false,
                300L, blocked(release), ended::incrementAndGet);
            assertTrue("The wait times out while EDT still builds: " + answer,
                ToolResult.isErrorPayload(answer));
            assertFalse("No timer may be armed to release the place", liveThreadNamed("preview place cap"));

            Thread.sleep(1_500L);
            assertEquals("Long after the wait ended the place is still held", 0, ended.get());
            assertFalse("No timer may be armed to release the place", liveThreadNamed("preview place cap"));

            release.countDown();
            long deadline = System.nanoTime() + 20_000_000_000L;
            while (ended.get() == 0 && System.nanoTime() < deadline)
            {
                Thread.sleep(10L);
            }
            assertEquals("The Job's end signal releases the place exactly once", 1, ended.get());
            Thread.sleep(200L);
            assertEquals(1, ended.get());
        }
        finally
        {
            release.countDown();
        }
    }

    /**
     * close() ends the job while its settle ignores the interrupt, and NO other request arrives
     * before the settle returns - so nothing ever calls the release that would mark the place
     * given back. The hand-off must still see that the job is no longer RUNNING and never start
     * EDT's UI-thread work after the FAILED outcome was published.
     */
    @Test(timeout = 60_000)
    public void testAJobEndedWithNoRequestInBetweenNeverHandsOff() throws Exception
    {
        CountDownLatch settle = new CountDownLatch(1);
        CountDownLatch inSettle = new CountDownLatch(1);
        CountDownLatch settled = new CountDownLatch(1);
        AtomicInteger uiWork = new AtomicInteger();
        BackgroundJobs jobs = new BackgroundJobs(10, 4);
        Thread closer = new Thread(jobs::close, "rename-preview-place-test-close-quiet");
        try
        {
            RenameMetadataObjectTool tool = tool(jobs, (project, timeout) -> {
                inSettle.countDown();
                awaitSwallowingInterrupts(settle);
                settled.countDown();
                return null;
            });
            String id = jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, (progress, monitor) -> {
                uiWork.incrementAndGet();
                return PREVIEW;
            }));
            assertTrue("The job must reach its settle", inSettle.await(20, TimeUnit.SECONDS));

            closer.start();
            long deadline = System.nanoTime() + 20_000_000_000L;
            while (isRunning(jobs, id) && System.nanoTime() < deadline)
            {
                Thread.sleep(10L);
            }
            JobSnapshot ended = jobs.get(id);
            assertNotNull(ended);
            assertEquals(BackgroundJobs.Status.FAILED, ended.getStatus());
            assertTrue(ended.getErrorMessage(), ended.getErrorMessage().contains("EDT-MCP is stopping"));

            // Deliberately no start() or heldPlaces() here: either would run the release.
            settle.countDown();
            assertTrue(settled.await(20, TimeUnit.SECONDS));
            long quiet = System.nanoTime() + 3_000_000_000L;
            while (uiWork.get() == 0 && System.nanoTime() < quiet)
            {
                Thread.sleep(10L);
            }
            assertEquals("A job that left RUNNING must not hand off, released flag or not", 0, uiWork.get());
            closer.join(30_000L);
            assertFalse("close() must return once the worker unwound", closer.isAlive());
            assertEquals("No hand-off holds the place", 0, heldPlaces(tool));
        }
        finally
        {
            settle.countDown();
            if (!closer.isAlive())
            {
                jobs.close();
            }
        }
    }

    /**
     * A preview mutates nothing, so it is never committed (#975): a cancel_job while its work runs is
     * a real stop and the job ends cancelled. Work that does not poll its monitor - EDT's own
     * refactoring pass - is not interrupted, so the place stays held until that work returns.
     */
    @Test(timeout = 60_000)
    public void testACancelWhileThePreviewRunsCancelsItAndThePlaceWaitsForTheUncancellableWork()
        throws Exception
    {
        CountDownLatch inWork = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            RenameMetadataObjectTool tool = tool(jobs);
            try
            {
                String id = jobId(start(tool, "Catalog.Products", "Goods", 0, 20_000L, (progress, monitor) -> {
                    inWork.countDown();
                    await(release); // like EDT's pass: polls nothing
                    return PREVIEW;
                }));
                assertTrue("The preview must reach its work", inWork.await(20, TimeUnit.SECONDS));

                String outcome = new CancelJobTool(jobs).execute(Map.of("jobId", id, "confirm", "true"));
                assertTrue("A running preview is cancellable: " + outcome,
                    outcome.startsWith("# Background job cancellation: cancelled"));
                JobSnapshot ended = jobs.await(id, 20_000L);
                assertEquals(BackgroundJobs.Status.CANCELLED, ended.getStatus());
                assertEquals("The work that ignores cancellation still holds the place", 1, heldPlaces(tool));

                release.countDown();
                long deadline = System.nanoTime() + 20_000_000_000L;
                while (heldPlaces(tool) != 0 && System.nanoTime() < deadline)
                {
                    Thread.sleep(20L);
                }
                assertEquals(0, heldPlaces(tool));
            }
            finally
            {
                release.countDown();
            }
        }
    }

    /**
     * A cancel_job that wins the commit handshake while the preview still settles keeps its word:
     * the hand-off is aborted, EDT's UI-thread work never runs, and the job ends cancelled.
     */
    @Test(timeout = 60_000)
    public void testACancelThatWinsBeforeTheHandOffNeverRunsTheUiThreadWork() throws Exception
    {
        CountDownLatch settle = new CountDownLatch(1);
        CountDownLatch inSettle = new CountDownLatch(1);
        AtomicInteger uiWork = new AtomicInteger();
        try (BackgroundJobs jobs = new BackgroundJobs(10, 4))
        {
            RenameMetadataObjectTool tool = tool(jobs, (project, timeout) -> {
                inSettle.countDown();
                awaitSwallowingInterrupts(settle);
                return null;
            });
            try
            {
                String id = jobId(start(tool, "Catalog.Products", "Goods", 0, 5_000L, (progress, monitor) -> {
                    uiWork.incrementAndGet();
                    return PREVIEW;
                }));
                assertTrue("The job must reach its settle", inSettle.await(20, TimeUnit.SECONDS));

                String outcome = new CancelJobTool(jobs).execute(Map.of("jobId", id, "confirm", "true"));
                assertTrue("The cancel wins before the hand-off: " + outcome,
                    outcome.startsWith("# Background job cancellation: cancelled"));

                settle.countDown();
                JobSnapshot ended = jobs.await(id, 20_000L);
                assertEquals(BackgroundJobs.Status.CANCELLED, ended.getStatus());
                long quiet = System.nanoTime() + 3_000_000_000L;
                while (uiWork.get() == 0 && System.nanoTime() < quiet)
                {
                    Thread.sleep(10L);
                }
                assertEquals("A cancelled preview must not hand off to EDT's UI thread", 0, uiWork.get());
                assertEquals("No hand-off holds the place", 0, heldPlaces(tool));
            }
            finally
            {
                settle.countDown();
            }
        }
    }

    private static boolean liveThreadNamed(String fragment)
    {
        for (Thread thread : Thread.getAllStackTraces().keySet())
        {
            if (thread.isAlive() && thread.getName().contains(fragment))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean isRunning(BackgroundJobs jobs, String id)
    {
        JobSnapshot job = jobs.get(id);
        return job != null && job.getStatus() == BackgroundJobs.Status.RUNNING;
    }

    private static void awaitCount(AtomicInteger counter, int expected) throws InterruptedException
    {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (counter.get() < expected && System.nanoTime() < deadline)
        {
            Thread.sleep(10L);
        }
        assertTrue("expected " + expected + " but was " + counter.get(), counter.get() >= expected);
    }

    /** Like EDT work that never polls cancellation: an interrupt neither ends nor survives the wait. */
    private static void awaitSwallowingInterrupts(CountDownLatch latch)
    {
        while (latch.getCount() != 0)
        {
            try
            {
                latch.await();
            }
            catch (InterruptedException e)
            {
                // swallowed on purpose
            }
        }
    }

    private static HostedRename.IRenameAction blocked(CountDownLatch release)
    {
        return (progress, monitor) -> {
            await(release);
            return PREVIEW;
        };
    }

    private static RenameMetadataObjectTool tool(BackgroundJobs jobs) throws Exception
    {
        return tool(jobs, (project, timeout) -> null);
    }

    private static RenameMetadataObjectTool tool(BackgroundJobs jobs,
        RenamePreflight.CascadeSettler settler) throws Exception
    {
        Constructor<RenameMetadataObjectTool> ctor = RenameMetadataObjectTool.class.getDeclaredConstructor(
            RenamePreflight.CascadeSettler.class, BackgroundJobs.class);
        ctor.setAccessible(true);
        return ctor.newInstance(settler, jobs);
    }

    private static String start(RenameMetadataObjectTool tool, String fqn, String name, int wait,
        long timeoutMs, HostedRename.IRenameAction action) throws Exception
    {
        Method method = RenameMetadataObjectTool.class.getDeclaredMethod("startOrAttachJob",
            RenamePreviewJobs.PreviewRequest.class, int.class, HostedRename.IRenameAction.class);
        method.setAccessible(true);
        return (String)method.invoke(tool, new RenamePreviewJobs.PreviewRequest("Demo", fqn, name, RenameTextPolicy.DEFAULT,
            new RenamePreviewPage(0, 20), timeoutMs),
            wait, action);
    }

    private static int heldPlaces(RenameMetadataObjectTool tool) throws Exception
    {
        Method method = RenamePreviewJobs.class.getDeclaredMethod("heldPreviewPlaces");
        method.setAccessible(true);
        return ((Integer)method.invoke(tool.previews)).intValue();
    }

    private static String jobId(String answer)
    {
        Matcher matcher = Pattern.compile("(?m)^\\| jobId \\| ([^|]+) \\|\\s*$").matcher(answer);
        assertTrue("Missing jobId: " + answer, matcher.find());
        return matcher.group(1).trim();
    }

    /** Waits ignoring interrupts, like EDT's UI-thread work that does not poll cancellation. */
    private static void await(CountDownLatch latch)
    {
        boolean interrupted = false;
        while (latch.getCount() != 0)
        {
            try
            {
                latch.await();
            }
            catch (InterruptedException e)
            {
                interrupted = true;
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }
}
