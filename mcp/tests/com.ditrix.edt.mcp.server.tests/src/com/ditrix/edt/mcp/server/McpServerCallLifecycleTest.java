/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.ditrix.edt.mcp.server.Poller.waitUntil;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.transport.InterruptibleToolExecutor;
import com.ditrix.edt.mcp.server.transport.ToolAdmission;
import com.ditrix.edt.mcp.server.transport.ToolCallResponder;
import com.ditrix.edt.mcp.server.transport.TrackedCalls;
import com.ditrix.edt.mcp.server.utils.BoundedJob;

/**
 * The life of a tool call between its transport and its operation, driven without a socket: what starts, what
 * never starts, who delivers an outcome, and when the permit and the leases of a call come back.
 */
public class McpServerCallLifecycleTest
{
    private static final int RACES = 20_000;

    private final McpCallHistory history = McpCallHistory.getInstance();
    private boolean savedRecording;
    private Object savedActivator;
    private Field activatorField;

    private final McpServer server = new McpServer();
    private final Dispatcher dispatcher = new Dispatcher();
    private final List<Thread> workers = new CopyOnWriteArrayList<>();
    /** Runs on a worker thread before the worker begins; lets a test end the call in that window. */
    private volatile Runnable beforeWorker = () -> { };
    /** Thrown by the worker thread factory instead of a thread, while set. */
    private volatile RuntimeException workerFailure;
    private final InterruptibleToolExecutor executor = new InterruptibleToolExecutor(server, dispatcher, body -> {
        RuntimeException failure = workerFailure;
        if (failure != null)
        {
            throw failure;
        }
        Thread worker = new Thread(() -> {
            beforeWorker.run();
            body.run();
        }, "lifecycle-test-worker");
        worker.setDaemon(true);
        workers.add(worker);
        return worker;
    });
    private final ToolAdmission admission = new ToolAdmission(1, 5);
    private final TrackedCalls tracked = new TrackedCalls();
    private final List<ExecutorService> pools = new ArrayList<>();

    @Before
    public void setUp() throws Exception
    {
        savedRecording = history.isRecordingEnabled();
        history.setRecordingEnabled(false);
        // A job that a tool schedules finds its call through the plugin's server.
        activatorField = Activator.class.getDeclaredField("plugin");
        activatorField.setAccessible(true);
        savedActivator = activatorField.get(null);
        Activator activator = mock(Activator.class);
        when(activator.getMcpServer()).thenReturn(server);
        activatorField.set(null, activator);
    }

    @After
    public void tearDown() throws Exception
    {
        dispatcher.gates.values().forEach(gate -> gate.release(10_000));
        dispatcher.release.release(10_000);
        dispatcher.jobGate.countDown();
        pools.forEach(ExecutorService::shutdownNow);
        awaitWorkers();
        assertEquals("an operation of the test failed", null, dispatcher.operationFailure.get());
        activatorField.set(null, savedActivator);
        history.setRecordingEnabled(savedRecording);
    }

    // ---------------------------------------------------------------- stop against a freed permit

    @Test
    public void aPermitFreedAfterTheEndpointClosedDoesNotStartAWaitingCall() throws Exception
    {
        Recorder first = new Recorder();
        Recorder second = new Recorder();
        start("a", first, admission);
        waitUntil("the first operation started", () -> dispatcher.entered.get() == 1);
        start("b", second, admission);
        assertEquals("the second call waits for the permit", 1, admission.queued());

        // What a listener does first when it stops: close the endpoint and take the calls it must end.
        List<ActiveToolCall> open = tracked.close();
        // Right then an operation returns and hands its permit to the waiting call.
        dispatcher.release.release(1);
        waitUntil("the freed permit was handed on",
            () -> dispatcher.entered.get() == 2 || admission.availablePermits() == 1);
        assertEquals("a call whose endpoint closed before its permit came must not start", 1, dispatcher.entered.get());

        for (ActiveToolCall call : open)
        {
            if (call.select(Outcome.ABORTED, null))
            {
                call.deliver();
            }
        }
        waitUntil("the waiting call was ended", () -> second.closes.get() == 1);
        assertEquals("nothing is sent for a call that never ran", List.of("abandon"), second.writes);
        assertEquals("the permit is free again", 1, admission.availablePermits());
        assertEquals(0, admission.queued());
        waitUntil("its execution lease came back", () -> second.executionClosed.get() == 1);
        waitUntil("and its delivery lease", () -> second.deliveryClosed.get() == 1);
    }

    // ---------------------------------------------------------------- a worker that starts too late

    @Test
    public void aWorkerWhoseCallWasCancelledBeforeItBeganDoesNotRunTheOperation() throws Exception
    {
        Recorder responder = new Recorder();
        beforeWorker = () -> assertTrue(server.cancelToolCall("s", "a"));
        start("a", responder, null);
        waitUntil("the call was ended and cleaned up", () -> responder.deliveryClosed.get() == 1);
        awaitWorkers();
        assertEquals("the operation must not begin", 0, dispatcher.entered.get());
        assertEquals(List.of("abandon"), responder.writes);
        assertEquals("the permit came back once", 1, responder.permitReleased.get());
        assertEquals("the execution lease came back once", 1, responder.executionClosed.get());
        assertEquals("the delivery lease came back once", 1, responder.deliveryClosed.get());
        assertEquals(0, server.registeredCallCount());
        assertTrue(tracked.isEmpty());
    }

    @Test
    public void aWorkerWhoseEndpointClosedBeforeItBeganDoesNotRunTheOperation() throws Exception
    {
        Recorder responder = new Recorder();
        beforeWorker = () -> {
            for (ActiveToolCall call : tracked.close())
            {
                if (call.select(Outcome.ABORTED, null))
                {
                    call.deliver();
                }
            }
        };
        start("a", responder, null);
        awaitWorkers();
        assertEquals("the operation must not begin", 0, dispatcher.entered.get());
        assertEquals(List.of("abandon"), responder.writes);
        assertEquals(1, responder.permitReleased.get());
        assertEquals(1, responder.executionClosed.get());
        assertEquals(1, responder.deliveryClosed.get());
    }

    // ---------------------------------------------------------------- a job that outlives its bounded wait

    @Test
    public void aJobThatOutlivesItsBoundedWaitKeepsThePermitUntilItEnds() throws Exception
    {
        dispatcher.operations.put("a", () -> {
            BoundedJob.Result result = BoundedJob.run("lifecycle test job", 50, monitor -> dispatcher.jobGate.await());
            assertEquals(BoundedJob.Outcome.TIMED_OUT, result.getOutcome());
        });
        Recorder first = new Recorder();
        dispatcher.release.release(1);
        start("a", first, admission);
        waitUntil("the tool returned and its result was written", () -> first.closes.get() == 1);
        awaitWorkers();
        assertEquals("the job the tool stopped waiting for still runs: its call keeps the permit", 0,
            admission.availablePermits());
        assertEquals("and its execution lease", 0, first.executionClosed.get());

        Recorder second = new Recorder();
        dispatcher.release.release(1);
        start("b", second, admission);
        assertEquals("so the next call waits", 1, admission.queued());
        assertEquals(1, dispatcher.entered.get());

        dispatcher.jobGate.countDown();
        waitUntil("the permit moves on when the job ends", () -> dispatcher.entered.get() == 2);
        waitUntil("and comes back once", () -> admission.availablePermits() == 1);
        assertEquals(0, admission.queued());
        assertEquals(1, first.executionClosed.get());
    }

    @Test
    public void thePermitAndTheLeaseComeBackExactlyOnceHoweverTheJobEnds() throws Exception
    {
        Map<String, Runnable> endings = new java.util.LinkedHashMap<>();
        // The job ends before the tool returns.
        endings.put("before", () -> assertEquals(BoundedJob.Outcome.COMPLETED,
            BoundedJob.run("ends first", 5000, monitor -> { }).getOutcome()));
        // The tool stops waiting; the job is cancelled and unwinds afterwards.
        endings.put("cancelled", () -> assertEquals(BoundedJob.Outcome.TIMED_OUT,
            BoundedJob.run("cancelled", 50, monitor -> {
                while (!monitor.isCanceled())
                {
                    Thread.sleep(5);
                }
                Thread.sleep(100);
            }).getOutcome()));
        // The job never reaches the job manager at all.
        endings.put("unscheduled", () -> assertEquals(BoundedJob.Outcome.NOT_RUN,
            BoundedJob.run("never scheduled", 50, monitor -> { }, null, job -> { }).getOutcome()));
        // The job cannot be scheduled.
        endings.put("refused", () -> {
            try
            {
                BoundedJob.run("refused", 50, monitor -> { }, null, job -> {
                    throw new IllegalStateException("no scheduler for the test");
                });
                fail("the scheduler's failure must reach the tool");
            }
            catch (IllegalStateException expected)
            {
                // the tool reports it
            }
        });
        for (Map.Entry<String, Runnable> ending : endings.entrySet())
        {
            String id = ending.getKey();
            dispatcher.operations.put(id, ending.getValue());
            Recorder responder = new Recorder();
            dispatcher.gates.put(id, new Semaphore(1));
            start(id, responder, null);
            waitUntil(id + ": the result was written", () -> responder.closes.get() == 1);
            waitUntil(id + ": the permit came back", () -> responder.permitReleased.get() == 1);
            waitUntil(id + ": the execution lease came back", () -> responder.executionClosed.get() == 1);
            Thread.sleep(300);
            assertEquals(id + ": once", 1, responder.permitReleased.get());
            assertEquals(id + ": once", 1, responder.executionClosed.get());
            assertEquals(id, List.of("send"), responder.writes);
        }
    }

    @Test
    public void aNotStartedAnswerCountsTheOperationsThatOnlyFinishBackgroundWork() throws Exception
    {
        ToolAdmission oneSlot = new ToolAdmission(1, 0);
        dispatcher.operations.put("a",
            () -> BoundedJob.run("lifecycle test job", 50, monitor -> dispatcher.jobGate.await()));
        Recorder first = new Recorder();
        dispatcher.release.release(1);
        start("a", first, oneSlot);
        waitUntil("the tool returned and its result was written", () -> first.closes.get() == 1);
        awaitWorkers();

        Recorder refused = new Recorder();
        start("b", refused, oneSlot);
        waitUntil("the second call was answered", () -> refused.closes.get() == 1);
        assertTrue(refused.lastResponse, refused.lastResponse.contains("did not start"));
        assertTrue("the slot is held by a job whose tool has returned, and the answer says so: " + refused.lastResponse,
            refused.lastResponse.contains("1 earlier operation"));
    }

    @Test
    public void aJobThatIsNeverScheduledDoesNotKeepThePermit() throws Exception
    {
        // The job manager asks the job first, and this one declines: no event of it will ever come.
        org.eclipse.core.runtime.jobs.Job declined = new org.eclipse.core.runtime.jobs.Job("declines to be scheduled") {
            @Override public boolean shouldSchedule()
            {
                return false;
            }

            @Override protected org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor)
            {
                return org.eclipse.core.runtime.Status.OK_STATUS;
            }
        };
        dispatcher.operations.put("a", () -> com.ditrix.edt.mcp.server.utils.McpJobs.schedule(declined));
        Recorder responder = new Recorder();
        dispatcher.release.release(1);
        start("a", responder, null);
        waitUntil("the tool returned and its result was written", () -> responder.closes.get() == 1);
        awaitWorkers();
        assertTrue("a job that was never scheduled holds nothing: the permit is back",
            Poller.sees(() -> responder.permitReleased.get() == 1, 2000));
        assertEquals(1, responder.executionClosed.get());
    }

    // ---------------------------------------------------------------- an outcome nobody can deliver

    @Test
    public void anOutcomeNoThreadCanDeliverIsNotWrittenByTheThreadThatSelectedIt() throws Exception
    {
        server.deliveries = refusing();
        Recorder responder = new Recorder();
        ActiveToolCall call = start("a", responder, null);
        waitUntil("the operation started", () -> dispatcher.entered.get() == 1);

        // The UI thread: it must never write to a client's socket.
        assertTrue(server.interruptToolCall(call, new UserSignal(SignalType.CANCEL, "Stop")));
        waitUntil("the exchange was closed", () -> responder.closes.get() == 1);
        waitUntil("and then the call cleaned up", () -> responder.deliveryClosed.get() == 1);
        assertEquals(0, server.registeredCallCount());
        assertEquals("no response is written when nothing can deliver it", List.of(), responder.writes);
        assertFalse("and the closing is not done by the selecting thread either",
            responder.threads.contains(Thread.currentThread()));
        assertFalse(call.isResponseDelivered());
        assertEquals("the cleanup ran once", 1, responder.deliveryClosed.get());
    }

    @Test
    public void anOutcomeIsNotWrittenByItsSelectorWhenNoDeliveryThreadCanBeCreated() throws Exception
    {
        ThreadPoolExecutor noThreads = new ThreadPoolExecutor(0, 4, 1L, TimeUnit.SECONDS, new SynchronousQueue<>(),
            task -> {
                throw new OutOfMemoryError("unable to create native thread");
            });
        pools.add(noThreads);
        server.deliveries = noThreads;
        Recorder responder = new Recorder();
        ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
        AtomicInteger cleanups = new AtomicInteger();
        call.whenDelivered(cleanups::incrementAndGet);
        assertTrue(call.selectTimeout(570));

        server.deliverLater(call);
        waitUntil("the exchange was closed", () -> responder.closes.get() == 1);
        waitUntil("and then the call cleaned up", () -> cleanups.get() == 1);
        assertEquals(List.of(), responder.writes);
        assertFalse(responder.threads.contains(Thread.currentThread()));
    }

    @Test
    public void anOutcomeIsAbandonedNotLostWhenTheDeliveryPoolFailsInAnyWay() throws Exception
    {
        ThreadPoolExecutor broken = new ThreadPoolExecutor(0, 4, 1L, TimeUnit.SECONDS, new SynchronousQueue<>(),
            task -> {
                throw new IllegalStateException("no thread for the test");
            });
        pools.add(broken);
        server.deliveries = broken;
        Recorder responder = new Recorder();
        ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
        AtomicInteger cleanups = new AtomicInteger();
        call.whenDelivered(cleanups::incrementAndGet);
        assertTrue(call.selectTimeout(570));
        try
        {
            server.deliverLater(call);
        }
        catch (RuntimeException e)
        {
            throw new AssertionError("a selected outcome was left with nobody to deliver it", e);
        }
        waitUntil("the exchange was closed", () -> responder.closes.get() == 1);
        waitUntil("and the call cleaned up", () -> cleanups.get() == 1);
        assertEquals(List.of(), responder.writes);
    }

    @Test
    public void anExchangeThatIsNotClosedYetStillHoldsItsPlace() throws Exception
    {
        server.deliveries = refusing();
        CountDownLatch unstick = new CountDownLatch(1);
        CountDownLatch stuck = new CountDownLatch(1);
        Recorder hanging = new Recorder() {
            @Override public void close()
            {
                stuck.countDown();
                try
                {
                    unstick.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                super.close();
            }
        };
        AtomicInteger cleanups = new AtomicInteger();
        abandonPlaced(hanging, cleanups);
        assertTrue("the closer took the hanging close", stuck.await(5, TimeUnit.SECONDS));
        List<Recorder> behind = new ArrayList<>();
        for (int i = 0; i < 5; i++)
        {
            Recorder responder = new Recorder();
            behind.add(responder);
            abandonPlaced(responder, cleanups);
        }
        // The bound is on exchanges that exist: one waiting to be closed has not gone yet.
        assertEquals("an exchange that is not closed yet still holds its place", McpServer.DEFERRED_EXCHANGE_LIMIT - 6,
            server.freeDeferredExchanges());
        assertEquals(0, cleanups.get());

        unstick.countDown();
        for (Recorder responder : behind)
        {
            waitUntil("a waiting close ran", () -> responder.closes.get() == 1);
        }
        waitUntil("every place came back with its close",
            () -> server.freeDeferredExchanges() == McpServer.DEFERRED_EXCHANGE_LIMIT);
        assertEquals(6, cleanups.get());
    }

    /** Selects an outcome nobody can deliver for a call that holds one of the exchange places. */
    private void abandonPlaced(Recorder responder, AtomicInteger cleanups)
    {
        assertTrue(server.reserveDeferredExchange());
        ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
        call.whenDelivered(server::releaseDeferredExchange);
        call.whenDelivered(cleanups::incrementAndGet);
        assertTrue(call.select(Outcome.ABORTED, null));
        server.deliverLater(call);
    }

    @Test
    public void aWorkerThatCannotBeCreatedGivesThePermitAndTheLeaseBackExactlyOnce() throws Exception
    {
        Recorder failed = new Recorder();
        workerFailure = new IllegalStateException("no worker for the test");
        ActiveToolCall call = start("a", failed, admission);
        workerFailure = null;
        waitUntil("the call was answered", () -> failed.closes.get() == 1);
        assertEquals(List.of("sendImmediate"), failed.writes);
        assertEquals("the operation never began", 0, dispatcher.entered.get());
        assertEquals(1, failed.executionClosed.get());
        assertEquals("the permit is back", 1, admission.availablePermits());
        // Nothing is left open that a late release could give back a second time.
        call.retainExecution().run();
        assertEquals(1, failed.executionClosed.get());

        start("b", new Recorder(), admission);
        waitUntil("the next call got the permit", () -> dispatcher.entered.get() == 1);
        start("c", new Recorder(), admission);
        assertEquals("and only one call: the permit came back once, not twice", 1, admission.queued());
        assertEquals(1, dispatcher.entered.get());
    }

    @Test
    public void whenEvenTheCloserRefusesTheCallIsCleanedUpAndItsExchangeLeftAlone()
    {
        server.deliveries = refusing();
        server.deliveryCloser = refusing();
        Recorder responder = new Recorder();
        ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
        AtomicInteger cleanups = new AtomicInteger();
        call.whenDelivered(cleanups::incrementAndGet);
        assertTrue(call.select(Outcome.NOT_STARTED, "{}"));

        server.deliverLater(call);
        server.deliverLater(call);
        call.deliver();
        assertEquals("the cleanup ran, once", 1, cleanups.get());
        assertEquals("nothing is written and nothing is closed on the calling thread", List.of(), responder.writes);
        assertEquals(0, responder.closes.get());
    }

    @Test
    public void aCloseThatHangsHoldsUpNeitherItsCallerNorMoreThanABoundedNumberOfCloses() throws Exception
    {
        server.deliveries = refusing();
        CountDownLatch unstick = new CountDownLatch(1);
        CountDownLatch stuck = new CountDownLatch(1);
        Recorder hanging = new Recorder() {
            @Override public void close()
            {
                stuck.countDown();
                try
                {
                    unstick.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                super.close();
            }
        };
        AtomicInteger cleanups = new AtomicInteger();
        abandon(hanging, cleanups);
        assertTrue("the closer took the hanging close", stuck.await(5, TimeUnit.SECONDS));

        // Every one of these returns at once: its close waits behind the hanging one.
        List<Recorder> waiting = new ArrayList<>();
        for (int i = 0; i < McpServer.DEFERRED_EXCHANGE_LIMIT; i++)
        {
            Recorder responder = new Recorder();
            waiting.add(responder);
            abandon(responder, cleanups);
        }
        Recorder beyond = new Recorder();
        abandon(beyond, cleanups);
        assertEquals("only the call the closer could not take was cleaned up by its caller", 1, cleanups.get());
        assertEquals("what waits for the closer is bounded", McpServer.DEFERRED_EXCHANGE_LIMIT,
            ((ThreadPoolExecutor)server.deliveryCloser).getQueue().size());

        unstick.countDown();
        for (Recorder responder : waiting)
        {
            waitUntil("a waiting close ran", () -> responder.closes.get() == 1);
        }
        waitUntil("every call whose close ran was cleaned up with it",
            () -> cleanups.get() == McpServer.DEFERRED_EXCHANGE_LIMIT + 2);
        assertEquals("the one past the bound was never queued", 0, beyond.closes.get());
        assertEquals(List.of(), beyond.writes);
    }

    @Test
    public void aCallPastTheBoundOnDeferredExchangesIsAnsweredByItsOwnThreadAndTakesNothingOn() throws Exception
    {
        for (int i = 0; i < McpServer.DEFERRED_EXCHANGE_LIMIT; i++)
        {
            assertTrue(server.reserveDeferredExchange());
        }
        Recorder responder = new Recorder();
        ActiveToolCall refused = start("x", "t".repeat(5000), responder, admission);
        assertEquals(Outcome.NOT_STARTED, refused.getOutcome());
        assertEquals("answered before start returned", 1, responder.closes.get());
        assertEquals(List.of("sendImmediate"), responder.writes);
        assertTrue("the tool name is quoted back shortened: " + responder.lastResponse.length(),
            responder.lastResponse.length() < 2000);
        assertTrue(responder.lastResponse, responder.lastResponse.contains("Nothing ran, so retrying is safe"));
        assertEquals("it is not registered", 0, server.registeredCallCount());
        assertTrue("nor tracked", tracked.isEmpty());
        assertEquals("nor admitted", 1, admission.availablePermits());
        assertEquals(1, responder.executionClosed.get());
        assertEquals(1, responder.deliveryClosed.get());
        assertEquals("and it holds no place", 0, server.freeDeferredExchanges());

        for (int i = 0; i < McpServer.DEFERRED_EXCHANGE_LIMIT; i++)
        {
            server.releaseDeferredExchange();
        }
        Recorder admitted = new Recorder();
        start("a", admitted, admission);
        waitUntil("started", () -> dispatcher.entered.get() == 1);
        assertEquals("a call that owns its exchange holds a place", McpServer.DEFERRED_EXCHANGE_LIMIT - 1,
            server.freeDeferredExchanges());
        assertTrue(server.cancelToolCall("s", "a"));
        waitUntil("delivered", () -> admitted.closes.get() == 1);
        waitUntil("the place is back with the delivery, while the operation still runs",
            () -> server.freeDeferredExchanges() == McpServer.DEFERRED_EXCHANGE_LIMIT);
        assertEquals("the operation keeps its permit", 0, admission.availablePermits());
    }

    // ---------------------------------------------------------------- the interrupt target

    @Test
    public void aCallThatEndsWhileItIsPublishedNeverStaysTheInterruptTarget() throws Exception
    {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pools.add(pool);
        McpServer target = new McpServer();
        for (int i = 0; i < RACES; i++)
        {
            ActiveToolCall call = new ActiveToolCall(new Recorder(), "tool", i, null);
            call.whenSelected(() -> target.clearActiveToolCall(call));
            CyclicBarrier go = new CyclicBarrier(2);
            Future<?> publish = pool.submit(() -> { go.await(); target.publishActiveToolCall(call); return null; });
            Future<?> end = pool.submit(() -> { go.await(); return call.select(Outcome.CANCELLED, null); });
            publish.get(5, TimeUnit.SECONDS);
            end.get(5, TimeUnit.SECONDS);
            assertNotSame("an ended call is not the interrupt target, in whichever order the two ran", call,
                target.getActiveToolCall());
        }
    }

    // ---------------------------------------------------------------- harness

    private ActiveToolCall start(String id, Recorder responder, ToolAdmission permits)
    {
        return start(id, "probe", responder, permits);
    }

    private ActiveToolCall start(String id, String tool, Recorder responder, ToolAdmission permits)
    {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"method\":\"tools/call\",\"params\":{\"name\":\""
            + tool + "\",\"arguments\":{}}}";
        JsonRpcRequest request = JsonRpcRequest.fromJson(body);
        return executor.start(new InterruptibleToolExecutor.Start(responder, body, request, System.nanoTime(), null,
            "s", responder.executionClosed::incrementAndGet, responder.deliveryClosed::incrementAndGet,
            permits == null ? responder.permitReleased::incrementAndGet : null, tracked,
            failure -> "{\"error\":\"" + failure + "\"}", 0, permits, McpServer.TOOL_QUEUE_WAIT_MS));
    }

    /** Selects an outcome nobody can deliver for a call that owns {@code responder}. */
    private void abandon(Recorder responder, AtomicInteger cleanups)
    {
        ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
        call.whenDelivered(cleanups::incrementAndGet);
        assertTrue(call.select(Outcome.ABORTED, null));
        server.deliverLater(call);
    }

    private ExecutorService refusing()
    {
        ThreadPoolExecutor refusing = new ThreadPoolExecutor(1, 1, 1L, TimeUnit.SECONDS, new SynchronousQueue<>());
        refusing.shutdown();
        return refusing;
    }

    private void awaitWorkers() throws InterruptedException
    {
        for (Thread worker : workers)
        {
            worker.join(5000);
            assertFalse("worker " + worker.getName() + " did not end", worker.isAlive());
        }
    }

    /** Records what is written to a call's transport and on which threads, and what the call gave back. */
    private static class Recorder implements ToolCallResponder
    {
        final List<String> writes = new CopyOnWriteArrayList<>();
        final List<Thread> threads = new CopyOnWriteArrayList<>();
        final AtomicInteger closes = new AtomicInteger();
        final AtomicInteger permitReleased = new AtomicInteger();
        final AtomicInteger executionClosed = new AtomicInteger();
        final AtomicInteger deliveryClosed = new AtomicInteger();
        volatile String lastResponse;

        @Override public void send(String response)
        {
            note("send", response);
        }

        @Override public void sendImmediate(String response)
        {
            note("sendImmediate", response);
        }

        @Override public void acknowledge()
        {
            note("acknowledge", null);
        }

        @Override public void abandon()
        {
            note("abandon", null);
        }

        @Override public void close()
        {
            threads.add(Thread.currentThread());
            closes.incrementAndGet();
        }

        private void note(String what, String response)
        {
            threads.add(Thread.currentThread());
            lastResponse = response;
            writes.add(what);
        }
    }

    /** A dispatcher whose tool calls wait for the test. */
    private final class Dispatcher extends McpProtocolHandler
    {
        final Semaphore release = new Semaphore(0);
        final Map<String, Semaphore> gates = new ConcurrentHashMap<>();
        final Map<String, Runnable> operations = new ConcurrentHashMap<>();
        final CountDownLatch jobGate = new CountDownLatch(1);
        final AtomicInteger entered = new AtomicInteger();
        final java.util.concurrent.atomic.AtomicReference<Throwable> operationFailure =
            new java.util.concurrent.atomic.AtomicReference<>();

        @Override
        public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
            ClientCapabilities sessionCapabilities, Consumer<String> completion)
        {
            String id = String.valueOf(request.getId());
            entered.incrementAndGet();
            try
            {
                if (!gates.getOrDefault(id, release).tryAcquire(30, TimeUnit.SECONDS))
                {
                    throw new AssertionError("the test never released the operation");
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            Runnable operation = operations.get(id);
            if (operation != null)
            {
                try
                {
                    operation.run();
                }
                catch (RuntimeException | Error e)
                {
                    // The transport would turn it into an error response; the test must see it.
                    operationFailure.compareAndSet(null, e);
                    throw e;
                }
            }
            String response = "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"result\":{}}";
            if (completion != null)
            {
                completion.accept(response);
            }
            return response;
        }

        @Override
        public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
            ClientCapabilities sessionCapabilities, Consumer<String> completion, HeadlessLifetime.Lease execution)
        {
            return processRequest(requestBody, request, startNanos, sessionCapabilities, completion);
        }
    }
}
