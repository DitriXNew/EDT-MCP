/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.transport.ToolCallResponder;

/** One outcome per call, selected without I/O and delivered once. */
public class ActiveToolCallOutcomeTest
{
    /** Records what the transport was asked to do. */
    private static final class Recorder implements ToolCallResponder
    {
        final List<String> actions = new ArrayList<>();

        @Override public synchronized void send(String response) { actions.add("send"); }
        @Override public synchronized void sendImmediate(String response) { actions.add("immediate"); }
        @Override public synchronized void acknowledge() { actions.add("ack"); }
        @Override public synchronized void abandon() { actions.add("abandon"); }
        @Override public synchronized void close() { actions.add("close"); }
    }

    @Test
    public void onlyTheFirstOutcomeWinsAndItIsDeliveredOnce()
    {
        for (Outcome first : Outcome.values())
        {
            for (Outcome second : Outcome.values())
            {
                Recorder transport = new Recorder();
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
                assertEquals("close", transport.actions.get(1));
            }
        }
    }

    @Test
    public void outcomesWithoutAResponseEndTheRequestWithoutAMessage()
    {
        for (Outcome outcome : List.of(Outcome.CANCELLED, Outcome.ABORTED))
        {
            Recorder transport = new Recorder();
            ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
            call.select(outcome, null);
            call.deliver();
            assertEquals(List.of("abandon", "close"), transport.actions);
            assertFalse(call.isResponseDelivered());
        }
    }

    @Test
    public void theResultUsesTheNormalFramingAndInterruptionsTheImmediateOne()
    {
        Recorder result = new Recorder();
        ActiveToolCall normal = new ActiveToolCall(result, "tool", 1, null);
        normal.select(Outcome.RESULT, "{}");
        normal.deliver();
        assertEquals("send", result.actions.get(0));
        assertTrue(normal.isResponseDelivered());

        Recorder signal = new Recorder();
        ActiveToolCall interrupted = new ActiveToolCall(signal, "tool", 1, null);
        assertTrue(interrupted.selectSignal(new UserSignal(UserSignal.SignalType.CANCEL, "stop")));
        interrupted.deliver();
        assertEquals("immediate", signal.actions.get(0));

        Recorder late = new Recorder();
        ActiveToolCall timedOut = new ActiveToolCall(late, "tool", 1, null);
        assertTrue(timedOut.selectTimeout(570));
        timedOut.deliver();
        assertEquals("immediate", late.actions.get(0));
    }

    @Test
    public void concurrentSelectionsHaveExactlyOneWinnerWithItsOwnResponse() throws Exception
    {
        for (int round = 0; round < 2000; round++)
        {
            List<String> written = new ArrayList<>();
            ActiveToolCall call = new ActiveToolCall(new ToolCallResponder() {
                @Override public synchronized void send(String response) { written.add(response); }
                @Override public synchronized void sendImmediate(String response) { written.add(response); }
            }, "tool", 1, null);
            CyclicBarrier go = new CyclicBarrier(2);
            CompletableFuture<Boolean> a = CompletableFuture.supplyAsync(() -> { await(go); return call.select(Outcome.RESULT, "result"); });
            CompletableFuture<Boolean> b = CompletableFuture.supplyAsync(() -> { await(go); return call.select(Outcome.TIMED_OUT, "deadline"); });
            boolean resultWon = a.get(5, TimeUnit.SECONDS);
            boolean deadlineWon = b.get(5, TimeUnit.SECONDS);
            assertTrue(resultWon ^ deadlineWon);
            call.deliver();
            assertEquals(List.of(resultWon ? "result" : "deadline"), written);
        }
    }

    @Test
    public void theTimeoutAnswerSaysTheOutcomeIsUnknownAndPromisesNothing()
    {
        String[] sent = new String[1];
        ActiveToolCall call = new ActiveToolCall(new ToolCallResponder() {
            @Override public void send(String response) { sent[0] = response; }
        }, "write_module_source", 1, null);
        assertTrue(call.selectTimeout(570));
        call.deliver();
        String text = sent[0];
        assertTrue(text, text.contains("did not finish within 570 s"));
        assertTrue(text, text.contains("outcome is unknown"));
        assertTrue("the agent is told to check the project before a write is repeated: " + text,
            text.contains("verify the state of the project"));
        assertTrue("history is offered only as far as it was recorded: " + text, text.contains("if history recorded"));
        assertFalse("nothing promises that the result arrives later: " + text, text.contains("will be attached"));
    }

    @Test
    public void aSelectionThatWonSaysSoEvenWhenItsHistoryRowCannotBeWritten()
    {
        Recorder transport = new Recorder();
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
        assertEquals(List.of("send", "close"), transport.actions);
    }

    @Test
    public void selectingAnOutcomeTouchesTheTransportOnlyAtDelivery()
    {
        for (Outcome outcome : Outcome.values())
        {
            Recorder transport = new Recorder();
            ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
            assertTrue(call.select(outcome, outcome == Outcome.CANCELLED || outcome == Outcome.ABORTED ? null : "{}"));
            assertTrue(outcome + ": selected", call.hasResponded());
            assertEquals(outcome + ": a selection writes nothing and closes nothing", List.of(), transport.actions);
            assertFalse(call.isResponseDelivered());
            call.deliver();
            assertEquals(outcome + ": one write, then the close", 2, transport.actions.size());
            assertEquals("close", transport.actions.get(1));
        }
    }

    @Test
    public void whatIsRegisteredForAMomentRunsOnceAtThatMomentOrAtOnceAfterIt()
    {
        ActiveToolCall call = new ActiveToolCall(new Recorder(), "tool", 1, null);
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
        ActiveToolCall call = new ActiveToolCall(new Recorder(), "tool", 1, null);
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
        Recorder transport = new Recorder();
        ActiveToolCall call = new ActiveToolCall(transport, "tool", 1, null);
        AtomicInteger cleanups = new AtomicInteger();
        call.whenDelivered(cleanups::incrementAndGet);
        call.abandonDelivery(Runnable::run);
        assertEquals("nothing to abandon before an outcome is selected", 0, cleanups.get());

        assertTrue(call.selectTimeout(570));
        call.abandonDelivery(Runnable::run);
        call.abandonDelivery(Runnable::run);
        call.deliver();
        assertEquals("closed without a write, once", List.of("close"), transport.actions);
        assertEquals(1, cleanups.get());
        assertFalse(call.isResponseDelivered());
    }

    @Test
    public void theExecutionEndsOnceWhenTheWorkerAndEveryRetainedJobHaveFinished()
    {
        ActiveToolCall call = new ActiveToolCall(new Recorder(), "tool", 1, null);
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
    public void readingTheCallStateDoesNotWaitForTheSignalWrite() throws Exception
    {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ActiveToolCall call = new ActiveToolCall(new ToolCallResponder() {
            @Override public void send(String response)
            {
                writing.countDown();
                try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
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
            assertTrue(CompletableFuture.supplyAsync(call::hasResponded).get(1, TimeUnit.SECONDS));
            assertFalse("selected, not yet delivered", call.isResponseDelivered());
            assertFalse("a competing outcome loses at once",
                CompletableFuture.supplyAsync(() -> call.select(Outcome.RESULT, "{}")).get(1, TimeUnit.SECONDS));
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
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger cleanups = new AtomicInteger();
        ActiveToolCall call = new ActiveToolCall(new ToolCallResponder() {
            @Override public void send(String response) throws IOException
            {
                attempts.incrementAndGet();
                throw new IOException("Broken pipe");
            }
        }, "tool", 1, null);
        call.whenDelivered(cleanups::incrementAndGet);
        call.select(Outcome.RESULT, "{}");
        call.deliver();
        call.deliver();
        assertEquals(1, attempts.get());
        assertEquals(1, cleanups.get());
        assertFalse(call.isResponseDelivered());
    }

    private static void await(CyclicBarrier barrier)
    {
        try { barrier.await(5, TimeUnit.SECONDS); }
        catch (Exception e) { throw new AssertionError(e); }
    }
}
