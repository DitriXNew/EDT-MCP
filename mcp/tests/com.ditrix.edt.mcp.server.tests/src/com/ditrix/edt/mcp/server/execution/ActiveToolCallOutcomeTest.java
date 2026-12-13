/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.execution;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.RecordingResponder;
import com.ditrix.edt.mcp.server.Race;
import com.ditrix.edt.mcp.server.ToolAnswers;
import com.ditrix.edt.mcp.server.Poller;
import com.ditrix.edt.mcp.server.GatedDispatcher;

/** One outcome per call, selected without I/O and delivered once. */
public class ActiveToolCallOutcomeTest
{

    @Test
    public void onlyTheFirstOutcomeWinsAndItIsDeliveredOnce()
    {
        for (Outcome first : Outcome.values())
        {
            for (Outcome second : Outcome.values())
            {
                RecordingResponder transport = new RecordingResponder();
                AtomicInteger cleanups = new AtomicInteger();
                ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
                call.whenDelivered(cleanups::incrementAndGet);
                assertTrue(call.select(first, first == Outcome.CANCELLED || first == Outcome.ABORTED ? null : "{}"));
                assertFalse(first + " then " + second, call.select(second, "{}"));
                assertEquals(first, call.getOutcome());
                call.deliver();
                call.deliver();
                assertEquals(1, cleanups.get());
                assertEquals("one transport action, then close", 2, transport.actions.size());
                assertEquals(RecordingResponder.CLOSE, transport.actions.get(1));
            }
        }
    }

    @Test
    public void outcomesWithoutAResponseEndTheRequestWithoutAMessage()
    {
        for (Outcome outcome : List.of(Outcome.CANCELLED, Outcome.ABORTED))
        {
            RecordingResponder transport = new RecordingResponder();
            ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
            call.select(outcome, null);
            call.deliver();
            assertEquals(List.of(RecordingResponder.ABANDON, RecordingResponder.CLOSE), transport.actions);
            assertFalse(call.isResponseDelivered());
        }
    }

    @Test
    public void theResultUsesTheNormalFramingAndInterruptionsTheImmediateOne()
    {
        RecordingResponder result = new RecordingResponder();
        ActiveToolCall normal = new ActiveToolCall(result, "tool", 1, null);
        normal.select(Outcome.RESULT, "{}");
        normal.deliver();
        assertEquals(RecordingResponder.SEND, result.actions.get(0));
        assertTrue(normal.isResponseDelivered());

        RecordingResponder signal = new RecordingResponder();
        ActiveToolCall interrupted = new ActiveToolCall(signal, "tool", 1, null);
        assertTrue(interrupted.selectSignal(new UserSignal(UserSignal.SignalType.CANCEL, "stop")));
        interrupted.deliver();
        assertEquals(RecordingResponder.SEND_IMMEDIATE, signal.actions.get(0));

        RecordingResponder late = new RecordingResponder();
        ActiveToolCall timedOut = new ActiveToolCall(late, "tool", 1, null);
        assertTrue(timedOut.selectTimeout(ToolAnswers.DEADLINE_S));
        timedOut.deliver();
        assertEquals(RecordingResponder.SEND_IMMEDIATE, late.actions.get(0));
    }

    @Test
    public void concurrentSelectionsHaveExactlyOneWinnerWithItsOwnResponse() throws Exception
    {
        for (int round = 0; round < Race.RACES; round++)
        {
            RecordingResponder transport = new RecordingResponder();
            ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
            Race.Both<Boolean, Boolean> won = Race.run(() -> call.select(Outcome.RESULT, "result"),
                () -> call.select(Outcome.TIMED_OUT, "deadline"));
            boolean resultWon = won.first();
            boolean deadlineWon = won.second();
            assertTrue(resultWon ^ deadlineWon);
            call.deliver();
            assertEquals(List.of(resultWon ? "result" : "deadline"), transport.responses);
        }
    }

    @Test
    public void theTimeoutAnswerSaysTheOutcomeIsUnknownAndPromisesNothing()
    {
        RecordingResponder transport = new RecordingResponder();
        ActiveToolCall call = new ActiveToolCall(transport, "write_module_source", 1, null);
        assertTrue(call.selectTimeout(ToolAnswers.DEADLINE_S));
        call.deliver();
        String text = transport.lastResponse;
        assertTrue(text, text.contains(String.format(java.util.Locale.ROOT, com.ditrix.edt.mcp.server.protocol.McpConstants.OPERATION_DID_NOT_FINISH, "write_module_source",
            ToolAnswers.DEADLINE_S)));
        // That text tells the agent to check the project before a write is repeated, and offers history only as far
        // as it was recorded.
        ToolAnswers.assertOutcomeUnknown(text);
        assertFalse("nothing promises that the result arrives later: " + text, text.contains("will be attached"));
    }

    @Test
    public void aStopAnswersWhetherTheOperationHadBegun()
    {
        RecordingResponder before = new RecordingResponder();
        ActiveToolCall notBegun = new ActiveToolCall(before, "write_module_source", 1, null);
        assertTrue(notBegun.selectAborted());
        notBegun.deliver();
        assertEquals(RecordingResponder.SEND_IMMEDIATE, before.actions.get(0));
        ToolAnswers.assertStoppedBeforeItStarted(before.lastResponse);

        RecordingResponder during = new RecordingResponder();
        ActiveToolCall begun = new ActiveToolCall(during, "write_module_source", 1, null);
        begun.beginExecution(() -> { });
        assertTrue(begun.selectAborted());
        assertFalse("only the first selection counts", begun.selectAborted());
        begun.deliver();
        assertEquals(RecordingResponder.SEND_IMMEDIATE, during.actions.get(0));
        ToolAnswers.assertStoppedWhileItRan(during.lastResponse);
    }

    @Test
    public void aCallToldItDidNotStartNeverRunsWhateverTheRaceWithItsStart() throws Exception
    {
        for (int round = 0; round < Race.RACES; round++)
        {
            RecordingResponder transport = new RecordingResponder();
            ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
            // What a launch does: begin the execution, then run the operation unless the call has ended meanwhile.
            Race.Both<Boolean, Boolean> raced = Race.run(() -> {
                call.beginExecution(() -> { });
                return !call.forbidsStart();
            }, call::selectAborted);
            boolean ran = raced.first();
            assertTrue(raced.second());
            call.deliver();
            if (ran)
            {
                // An operation that ran must not be called not started.
                ToolAnswers.assertOutcomeUnknown(transport.lastResponse);
            }
        }
    }

    @Test
    public void aSelectionThatWonSaysSoEvenWhenItsHistoryRowCannotBeWritten()
    {
        RecordingResponder transport = new RecordingResponder();
        AtomicInteger retired = new AtomicInteger();
        ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null) {
            @Override void recordResponse(String response, boolean interrupted)
            {
                throw new IllegalStateException("history is broken");
            }
        };
        call.whenSelected(retired::incrementAndGet);
        boolean won;
        try
        {
            won = call.select(Outcome.RESULT, "{}");
        }
        catch (RuntimeException e)
        {
            throw new AssertionError("the selection won, and nobody was told to deliver it", e);
        }
        assertTrue(won);
        assertEquals("what the outcome retires was retired", 1, retired.get());
        call.deliver();
        assertEquals(List.of(RecordingResponder.SEND, RecordingResponder.CLOSE), transport.actions);
    }

    @Test
    public void selectingAnOutcomeTouchesTheTransportOnlyAtDelivery()
    {
        for (Outcome outcome : Outcome.values())
        {
            RecordingResponder transport = new RecordingResponder();
            ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
            assertTrue(call.select(outcome, outcome == Outcome.CANCELLED || outcome == Outcome.ABORTED ? null : "{}"));
            assertTrue(outcome + ": selected", call.hasResponded());
            assertEquals(outcome + ": a selection writes nothing and closes nothing", List.of(), transport.actions);
            assertFalse(call.isResponseDelivered());
            call.deliver();
            assertEquals(outcome + ": one write, then the close", 2, transport.actions.size());
            assertEquals(RecordingResponder.CLOSE, transport.actions.get(1));
        }
    }

    @Test
    public void whatIsRegisteredForAMomentRunsOnceAtThatMomentOrAtOnceAfterIt()
    {
        ActiveToolCall call = new ActiveToolCall(new RecordingResponder(), "tool", 1, null);
        List<String> ran = new ArrayList<>();
        call.whenSelected(() -> ran.add("selected: first registered"));
        call.whenSelected(() -> ran.add("selected: last registered"));
        call.whenDelivered(() -> ran.add("delivered"));
        assertEquals("nothing runs before its moment", List.of(), ran);

        assertTrue(call.select(Outcome.CANCELLED, null));
        assertEquals("at selection, on the selecting thread, the last published is taken back first",
            List.of("selected: last registered", "selected: first registered"), ran);
        assertFalse(call.select(Outcome.RESULT, "{}"));
        assertEquals("a losing selection runs nothing", 2, ran.size());
        call.whenSelected(() -> ran.add("selected: registered late"));
        assertEquals("what is published after the outcome is taken back at once", 3, ran.size());

        call.deliver();
        call.deliver();
        assertEquals(List.of("selected: last registered", "selected: first registered", "selected: registered late",
            "delivered"), ran);
        call.whenDelivered(() -> ran.add("delivered: registered late"));
        assertEquals("delivered: registered late", ran.get(4));
        assertEquals(5, ran.size());
    }

    @Test
    public void aFailingCleanupStepDoesNotKeepTheOthersFromRunning()
    {
        ActiveToolCall call = new ActiveToolCall(new RecordingResponder(), "tool", 1, null);
        AtomicInteger ran = new AtomicInteger();
        call.whenSelected(ran::incrementAndGet);
        call.whenSelected(() -> { throw new IllegalStateException("a step that fails"); });
        call.whenDelivered(ran::incrementAndGet);
        call.whenDelivered(() -> { throw new IllegalStateException("a step that fails"); });
        assertTrue("the selection still wins", call.select(Outcome.CANCELLED, null));
        call.deliver();
        assertEquals(2, ran.get());
    }

    @Test
    public void anAbandonedDeliveryWritesNothingAndIsTheOnlyDelivery()
    {
        RecordingResponder transport = new RecordingResponder();
        ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
        AtomicInteger cleanups = new AtomicInteger();
        call.whenDelivered(cleanups::incrementAndGet);
        call.abandonDelivery(Runnable::run);
        assertEquals("nothing to abandon before an outcome is selected", 0, cleanups.get());

        assertTrue(call.selectTimeout(ToolAnswers.DEADLINE_S));
        call.abandonDelivery(Runnable::run);
        call.abandonDelivery(Runnable::run);
        call.deliver();
        assertEquals("closed without a write, once", List.of(RecordingResponder.CLOSE), transport.actions);
        assertEquals(1, cleanups.get());
        assertFalse(call.isResponseDelivered());
    }

    @Test
    public void theExecutionEndsOnceWhenTheWorkerAndEveryRetainedJobHaveFinished()
    {
        ActiveToolCall call = new ActiveToolCall(new RecordingResponder(), "tool", 1, null);
        AtomicInteger ended = new AtomicInteger();
        call.retainExecution().run();
        assertEquals("nothing to retain before the execution begins", 0, ended.get());

        Runnable worker = call.beginExecution(ended::incrementAndGet);
        Runnable firstJob = call.retainExecution();
        Runnable secondJob = call.retainExecution();
        firstJob.run();
        firstJob.run();
        assertEquals("the worker and a job still run", 0, ended.get());
        worker.run();
        worker.run();
        assertEquals("a job still runs", 0, ended.get());
        secondJob.run();
        assertEquals(1, ended.get());
        secondJob.run();
        call.retainExecution().run();
        assertEquals("an ended execution is not reopened", 1, ended.get());
    }

    @Test
    public void whatIsRegisteredForDeliveryRunsExactlyOnceWhateverTheRaceWithTheDelivery() throws Exception
    {
        for (int round = 0; round < Race.RACES; round++)
        {
            ActiveToolCall call = new ActiveToolCall(new RecordingResponder(), "tool", 1, null);
            assertTrue(call.select(Outcome.CANCELLED, null));
            AtomicInteger ran = new AtomicInteger();
            Race.run(() -> { call.whenDelivered(ran::incrementAndGet); return null; }, () -> { call.deliver(); return null; });
            assertEquals("round " + round, 1, ran.get());
        }
    }

    @Test
    public void whatIsRegisteredForSelectionRunsExactlyOnceWhateverTheRaceWithTheSelection() throws Exception
    {
        for (int round = 0; round < Race.RACES; round++)
        {
            ActiveToolCall call = new ActiveToolCall(new RecordingResponder(), "tool", 1, null);
            AtomicInteger ran = new AtomicInteger();
            assertTrue(Race.run(() -> { call.whenSelected(ran::incrementAndGet); return null; },
                () -> call.select(Outcome.CANCELLED, null)).second());
            assertEquals("round " + round, 1, ran.get());
        }
    }

    @Test
    public void readingTheCallStateDoesNotWaitForTheSignalWrite() throws Exception
    {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ActiveToolCall call = new ActiveToolCall(new ToolCallResponder() {
            @Override public void send(String response)
            {
                writing.countDown();
                // Longer than the reads below wait: a read that waited for this write could not end before they do.
                Poller.quietly(release, TimeUnit.SECONDS.toMillis(GatedDispatcher.RELEASE_TIMEOUT_S));
            }
        }, "probe", 1, null);
        Thread writer = new Thread(() -> {
            call.selectSignal(new UserSignal(UserSignal.SignalType.CANCEL, "x"));
            call.deliver();
        });
        writer.start();
        try
        {
            assertTrue(writing.await(5, TimeUnit.SECONDS));
            assertTrue(CompletableFuture.supplyAsync(call::hasResponded, Race.STEPS).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
            assertFalse("selected, not yet delivered", call.isResponseDelivered());
            assertFalse("a competing outcome loses at once",
                CompletableFuture.supplyAsync(() -> call.select(Outcome.RESULT, "{}"), Race.STEPS)
                    .get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        }
        finally
        {
            release.countDown();
            writer.join(5000);
        }
    }

    @Test
    public void aFailedWriteIsNotRetriedAndStillCleansUp()
    {
        AtomicInteger cleanups = new AtomicInteger();
        RecordingResponder transport = new RecordingResponder() {
            @Override public void send(String response) throws IOException
            {
                super.send(response);
                throw new IOException("Broken pipe");
            }
        };
        ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
        call.whenDelivered(cleanups::incrementAndGet);
        call.select(Outcome.RESULT, "{}");
        call.deliver();
        call.deliver();
        assertEquals(1, Collections.frequency(transport.actions, RecordingResponder.SEND));
        assertEquals(1, cleanups.get());
        assertFalse(call.isResponseDelivered());
    }

}
