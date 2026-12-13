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
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.execution.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.execution.InFlightToolCalls;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.tools.impl.CancelJobTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool;
import com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool;
import com.ditrix.edt.mcp.server.transport.InterruptibleToolExecutor;
import com.ditrix.edt.mcp.server.transport.IpcConnection;
import com.ditrix.edt.mcp.server.execution.ToolLane;
import com.ditrix.edt.mcp.server.execution.TrackedCalls;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.McpJobs;

/**
 * The life of a tool call between its transport and its operation, driven without a socket: what starts, what
 * never starts, who delivers an outcome, and when the permit and the leases of a call come back.
 */
public class McpServerCallLifecycleTest
{

    private final McpCallHistory history = McpCallHistory.getInstance();
    private boolean savedRecording;
    private ActivatorSwap swap;

    private final McpServer server = new McpServer();
    private final GatedDispatcher dispatcher = new GatedDispatcher();
    /** Holds the jobs the operations of a test schedule until the test lets them end. */
    private final CountDownLatch jobGate = new CountDownLatch(1);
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
    private final ToolLane admission = new ToolLane(1, 5);
    /** The calls the test's endpoint ended as it went away; the test ends them when it chooses. */
    private final List<ActiveToolCall> closedOver = new CopyOnWriteArrayList<>();
    private final TrackedCalls tracked = new TrackedCalls(closedOver::add);
    private final List<ExecutorService> pools = new ArrayList<>();

    @Before
    public void setUp() throws Exception
    {
        savedRecording = history.isRecordingEnabled();
        history.setRecordingEnabled(false);
        // A job that a tool schedules finds its call through the plugin's server.
        swap = ActivatorSwap.install(activator -> when(activator.getMcpServer()).thenReturn(server));
    }

    @After
    public void tearDown() throws Exception
    {
        dispatcher.releaseAll();
        jobGate.countDown();
        pools.forEach(ExecutorService::shutdownNow);
        awaitWorkers();
        assertEquals("an operation of the test failed", null, dispatcher.operationFailure.get());
        swap.close();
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
        tracked.close();
        // Right then an operation returns and hands its permit to the waiting call.
        dispatcher.release.release(1);
        waitUntil("the freed permit was handed on",
            () -> dispatcher.entered.get() == 2 || admission.availablePermits() == 1);
        assertEquals("a call whose endpoint closed before its permit came must not start", 1, dispatcher.entered.get());

        abortAll(closedOver);
        waitUntil("the waiting call was ended", () -> second.closes.get() == 1);
        assertEquals("a call that never ran is told so", List.of(RecordingResponder.SEND_IMMEDIATE), second.writes());
        ToolAnswers.assertStoppedBeforeItStarted(second.lastResponse);
        assertEquals("the permit is free again", 1, admission.availablePermits());
        assertEquals(0, admission.queued());
        waitUntil("its execution lease came back", () -> second.executionClosed.get() == 1);
        waitUntil("and its delivery lease", () -> second.deliveryClosed.get() == 1);
    }

    @Test
    public void aWaitingCallWhoseCheckOfItsSessionFailsStillStartsWhenItsPermitComes() throws Exception
    {
        start("a", new Recorder(), admission);
        waitUntil("the first operation started", () -> dispatcher.entered.get() == 1);
        Recorder waiting = new Recorder();
        start("b", "probe", waiting, admission, () -> {
            throw new IllegalStateException("the session cannot be checked, for the test");
        });
        assertEquals("the second call waits for the permit", 1, admission.queued());

        dispatcher.release.release(2);
        waitUntil("a check that fails leaves the call wanted: it starts", () -> dispatcher.entered.get() == 2);
        waitUntil("and is answered with its result", () -> waiting.closes.get() == 1);
        assertEquals(List.of(RecordingResponder.SEND), waiting.writes());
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
        assertEquals(List.of(RecordingResponder.ABANDON), responder.writes());
        assertEquals("the permit came back once", 1, responder.ownSlot.availablePermits());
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
            tracked.close();
            abortAll(closedOver);
        };
        start("a", responder, null);
        awaitWorkers();
        assertEquals("the operation must not begin", 0, dispatcher.entered.get());
        assertEquals(List.of(RecordingResponder.SEND_IMMEDIATE), responder.writes());
        // Its execution had begun, so the answer promises nothing.
        ToolAnswers.assertOutcomeUnknown(responder.lastResponse);
        assertEquals(1, responder.ownSlot.availablePermits());
        assertEquals(1, responder.executionClosed.get());
        assertEquals(1, responder.deliveryClosed.get());
    }

    // ---------------------------------------------------------------- a job that outlives its bounded wait

    @Test
    public void aJobThatOutlivesItsBoundedWaitKeepsThePermitUntilItEnds() throws Exception
    {
        dispatcher.operations.put("a", () -> {
            BoundedJob.Result result = BoundedJob.run("lifecycle test job", 50, monitor -> jobGate.await());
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
        assertEquals("only the job's end gives them back: no timer is counting its hold", 0, server.scheduledTimers());

        Recorder second = new Recorder();
        dispatcher.release.release(1);
        start("b", second, admission);
        assertEquals("so the next call waits", 1, admission.queued());
        assertEquals(1, dispatcher.entered.get());

        jobGate.countDown();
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
            dispatcher.gate(id).release(1);
            start(id, responder, null);
            waitUntil(id + ": the result was written", () -> responder.closes.get() == 1);
            waitUntil(id + ": the permit came back", () -> responder.ownSlot.availablePermits() == 1);
            waitUntil(id + ": the execution lease came back", () -> responder.executionClosed.get() == 1);
            assertFalse(id + ": once", Poller.sees(
                () -> responder.ownSlot.availablePermits() != 1 || responder.executionClosed.get() != 1, 300));
            assertEquals(id, List.of(RecordingResponder.SEND), responder.writes());
        }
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
        waitUntil("a job that was never scheduled holds nothing: the permit is back",
            () -> responder.ownSlot.availablePermits() == 1);
        waitUntil("and the execution lease", () -> responder.executionClosed.get() == 1);
        assertEquals("both once", 1, responder.ownSlot.availablePermits());
        assertEquals(1, responder.executionClosed.get());
    }

    @Test
    public void anExecutionLeaseWhoseCloseFailsStillGivesThePermitBack() throws Exception
    {
        Recorder responder = new Recorder();
        dispatcher.release.release(1);
        String body = TestFrames.call(TestFrames.quoted("a"), "probe");
        executor.start(new InterruptibleToolExecutor.Start(responder, body, JsonRpcRequest.fromJson(body),
            System.nanoTime(), null, "s", () -> {
                throw new IllegalStateException("the lease cannot be closed, for the test");
            }, responder.deliveryClosed::incrementAndGet, tracked, 0, admission, McpServer.TOOL_QUEUE_WAIT_MS,
            () -> true));
        waitUntil("the result was written", () -> responder.closes.get() == 1);
        waitUntil("the permit came back all the same", () -> admission.availablePermits() == 1);
    }

    @Test
    public void anExecutionLeaseWhoseCloseFailsStillGivesTheDeliveryLeaseBack() throws Exception
    {
        start("a", new Recorder(), admission);
        waitUntil("the first operation holds the one permit", () -> dispatcher.entered.get() == 1);
        Recorder responder = new Recorder();
        String body = TestFrames.call(TestFrames.quoted("b"), "probe");
        executor.start(new InterruptibleToolExecutor.Start(responder, body, JsonRpcRequest.fromJson(body),
            System.nanoTime(), null, "s", () -> {
                throw new IllegalStateException("the lease cannot be closed, for the test");
            }, responder.deliveryClosed::incrementAndGet, tracked, 0, admission, McpServer.TOOL_QUEUE_WAIT_MS,
            () -> true));
        assertEquals("the call waits for the permit", 1, admission.queued());
        // Ended before it ever ran: its execution lease is closed only once its outcome was delivered.
        assertTrue(server.cancelToolCall("s", "b"));
        waitUntil("its outcome was delivered", () -> responder.closes.get() == 1);
        waitUntil("and its delivery lease came back all the same", () -> responder.deliveryClosed.get() == 1);
    }

    @Test
    public void aJobWhoseHostLeaseFailsToCloseStillGivesThePermitBack() throws Exception
    {
        HeadlessLifetime lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { });
        swap.close();
        swap = ActivatorSwap.install(activator -> {
            when(activator.getMcpServer()).thenReturn(server);
            ActivatorSwap.carries(activator, lifetime);
        });
        CountDownLatch jobEnded = new CountDownLatch(1);
        dispatcher.operations.put("a", () -> scheduleHeldJob(jobEnded));
        Recorder first = new Recorder();
        dispatcher.release.release(1);
        start("a", first, admission);
        waitUntil("the tool returned and its result was written", () -> first.closes.get() == 1);
        // The host drains while the job runs; its drained step, run by the job's lease as it closes, fails.
        var leaseReleasePath = new java.util.concurrent.atomic.AtomicBoolean();
        var drained = new CountDownLatch(1);
        lifetime.requestShutdown(() -> {
            leaseReleasePath.set(StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().startsWith(HeadlessLifetime.class.getName() + "$")
                    && frame.getMethodName().equals("close"))));
            drained.countDown();
            throw new IllegalStateException("the drained step fails, for the test");
        });
        assertTrue(lifetime.awaitPreDrain(java.time.Duration.ofSeconds(5)));
        assertEquals(1, drained.getCount());
        assertEquals("the job keeps the permit", 0, admission.availablePermits());

        jobGate.countDown();
        assertTrue("the job ended", jobEnded.await(10, TimeUnit.SECONDS));
        assertTrue(drained.await(5, TimeUnit.SECONDS));
        assertTrue("drained ran during lease release", leaseReleasePath.get());
        waitUntil("the permit came back all the same", () -> admission.availablePermits() == 1);
        lifetime.close();
    }

    // ---------------------------------------------------------------- what a "not started" answer counts

    @Test
    public void aNotStartedAnswerCountsTheSlotsOfItsOwnAdmissionOnly() throws Exception
    {
        ToolLane own = new ToolLane(2, 0);
        ToolLane other = new ToolLane(2, 0);
        // On each admission one operation runs and holds a slot...
        ActiveToolCall ownRunning = start("a", "own_tool", new Recorder(), own);
        ActiveToolCall otherRunning = start("o", "other_tool", new Recorder(), other);
        waitUntil("both operations started", () -> dispatcher.entered.get() == 2);
        // ...and one tool has returned while its job still holds the other slot.
        for (String id : new String[] { "b", "p" })
        {
            dispatcher.operations.put(id, () -> BoundedJob.run("lifecycle test job", 50, monitor -> jobGate.await()));
            dispatcher.gate(id).release(1);
            Recorder finishing = new Recorder();
            start(id, finishing, "b".equals(id) ? own : other);
            waitUntil("the tool " + id + " returned", () -> finishing.closes.get() == 1);
        }
        assertEquals(1, other.finishing());

        // The running tools are listed as executing, each with the admission it holds a slot of.
        try (InFlightToolCalls.Handle ownTool = InFlightToolCalls.begin("own_tool", null, ownRunning);
            InFlightToolCalls.Handle otherTool = InFlightToolCalls.begin("other_tool", null, otherRunning))
        {
            Recorder refused = new Recorder();
            start("c", refused, own);
            waitUntil("the call past the slots was answered", () -> refused.closes.get() == 1);
            String text = refused.lastResponse;
            ToolAnswers.assertNotStarted(text);
            assertTrue("the running tool that holds one of its slots is named: " + text, text.contains("own_tool"));
            assertFalse("one that holds a slot of another admission is not: " + text, text.contains("other_tool"));
            assertTrue("the slot the job holds is counted: " + text, text.contains("and 1 earlier operation "));
            assertFalse("the one another admission's job holds is not: " + text, text.contains("2 earlier operations"));
        }
    }

    @Test
    public void aNotStartedAnswerCountsTheOperationsStillWritingTheirResult() throws Exception
    {
        int permits = McpServer.EXECUTION_SLOTS;
        ToolLane slots = new ToolLane(permits, 0);
        CountDownLatch writing = new CountDownLatch(permits);
        CountDownLatch read = new CountDownLatch(1);
        try
        {
            dispatcher.gate("w-").release(permits);
            // A client that does not read: the tool has returned, its result is still being written.
            dispatcher.fillSlots("w-", permits, id -> start(id, new Recorder() {
                @Override public void send(String response) throws java.io.IOException
                {
                    writing.countDown();
                    try
                    {
                        read.await(30, TimeUnit.SECONDS);
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                    }
                    super.send(response);
                }
            }, slots));
            assertTrue("every result is being written", writing.await(10, TimeUnit.SECONDS));
            Recorder refused = new Recorder();
            start(GatedDispatcher.afterSlots("w-", permits), refused, slots);
            waitUntil("the call past the slots was answered", () -> refused.closes.get() == 1);
            assertTrue("the slots held by results still being written are counted: " + refused.lastResponse,
                refused.lastResponse.contains(permits + " earlier operations whose tool has returned"));
        }
        finally
        {
            read.countDown();
        }
    }

    @Test
    public void aNotStartedAnswerOfTheExecutionSlotsDoesNotNameACallOfAnotherTransport() throws Exception
    {
        // A stdio or IPC call, and a call of the in-process bridge, runs without any of the HTTP slots.
        ActiveToolCall http = new ActiveToolCall(new Recorder(), "held_tool", 1, null);
        http.admittedBy(server.laneFor("probe"));
        try (InFlightToolCalls.Handle stdio = InFlightToolCalls.begin("stdio_tool", null, null);
            InFlightToolCalls.Handle held = InFlightToolCalls.begin("held_tool", null, http))
        {
            String refused = answeredPastTheBound("x", "probe", server.laneFor("probe"));
            ToolAnswers.assertNotStarted(refused);
            assertFalse("a call that holds none of the execution slots is not named among their holders: " + refused,
                refused.contains("stdio_tool"));
            assertTrue("a call that holds one of them is: " + refused, refused.contains("held_tool"));
        }
    }

    @Test
    public void aNotStartedAnswerOfTheListProjectsLaneNamesOnlyWhatHoldsItsSlots() throws Exception
    {
        String listProjects = ListProjectsTool.NAME;
        ToolLane lane = server.laneFor(listProjects);
        dispatcher.operations.put("lp-1", () -> BoundedJob.run("lifecycle test job", 50, monitor -> jobGate.await()));
        dispatcher.gate("lp-1").release(1);
        Recorder finishing = new Recorder();
        start("lp-1", listProjects, finishing, lane);
        waitUntil("the list_projects tool returned", () -> finishing.closes.get() == 1);
        waitUntil("and its exchange gave its place back",
            () -> server.freeDeferredExchanges() == McpServer.DEFERRED_EXCHANGE_LIMIT);

        try (InFlightToolCalls.Handle other = InFlightToolCalls.begin("probe", null, null))
        {
            String refused = answeredPastTheBound("lp-2", listProjects, lane);
            ToolAnswers.assertNotStarted(refused);
            assertFalse("a tool that holds none of the lane's slots is not named: " + refused,
                refused.contains("probe"));
            assertTrue("the lane's slot the job holds is counted: " + refused, refused.contains("1 earlier operation"));
        }
    }

    @Test
    public void aNotStartedAnswerOfTheExecutionSlotsNamesTheToolsThatStillAnswer() throws Exception
    {
        String refused = answeredPastTheBound("x", "probe", server.laneFor("probe"));
        ToolAnswers.assertNotStarted(refused);
        for (String tool : McpServer.CONTROL_TOOLS)
        {
            assertTrue("the way out of busy execution slots is named - " + tool + ": " + refused,
                refused.contains(tool));
        }
        String history = "check " + GetMcpHistoryTool.NAME;
        assertTrue("the call history answers beside busy execution slots: " + refused, refused.contains(history));
        String listProjects = answeredPastTheBound("z", ListProjectsTool.NAME, server.laneFor(ListProjectsTool.NAME));
        ToolAnswers.assertNotStarted(listProjects);
        assertTrue("and beside busy list_projects slots: " + listProjects, listProjects.contains(history));
        String control = answeredPastTheBound("y", CancelJobTool.NAME, server.laneFor(CancelJobTool.NAME));
        ToolAnswers.assertNotStarted(control);
        assertFalse("a control call is not sent to the lane it was refused from: " + control,
            control.contains("slots of their own"));
        assertFalse("nor to the call history, which waits for those same slots: " + control, control.contains(history));
        assertTrue("it is told what holds them: " + control,
            control.contains("The control slots are taken by other calls of the same tools. " + McpConstants.RETRY_SAME_CALL_LATER));
    }

    // ---------------------------------------------------------------- the control lane

    @Test
    public void aControlToolStartsWhileEveryExecutionSlotIsHeldAndTakesNoneOfThem() throws Exception
    {
        ToolLane main = server.laneFor("probe");
        // One execution slot is held by a job whose tool has returned...
        dispatcher.operations.put("job", () -> scheduleHeldJob(new CountDownLatch(1)));
        dispatcher.gate("job").release(1);
        Recorder returned = new Recorder();
        start("job", returned, main);
        waitUntil("the tool returned and its result was written", () -> returned.closes.get() == 1);
        // ...and the others by tools that still run.
        int running = McpServer.EXECUTION_SLOTS - 1;
        dispatcher.fillSlots("run-", running, id -> start(id, new Recorder(), main));
        assertEquals("every execution slot is taken", 0, main.availablePermits());
        start(GatedDispatcher.afterSlots("run-", running), new Recorder(), main);
        assertEquals("an ordinary call waits", 1, main.queued());

        ToolLane control = server.laneFor(CancelJobTool.NAME);
        dispatcher.gate("cancel").release(1);
        Recorder cancel = new Recorder();
        start("cancel", CancelJobTool.NAME, cancel, control);
        waitUntil("cancel_job ran at once and was answered", () -> cancel.closes.get() == 1);
        assertEquals(List.of(RecordingResponder.SEND), cancel.writes());
        assertEquals("it took none of the execution slots", 0, main.availablePermits());
        assertEquals("and the ninth ordinary call still waits", 1, main.queued());
        waitUntil("its own slot is back", () -> control.availablePermits() == McpServer.CONTROL_SLOTS);
    }

    // ---------------------------------------------------------------- an exchange and its place

    @Test
    public void aStartedCallKeepsItsPlaceUntilItsExchangeIsClosed() throws Exception
    {
        HangingClose hanging = new HangingClose();
        start("a", hanging, admission);
        waitUntil("the operation started", () -> dispatcher.entered.get() == 1);
        assertEquals(McpServer.DEFERRED_EXCHANGE_LIMIT - 1, server.freeDeferredExchanges());

        assertTrue(server.cancelToolCall("s", "a"));
        assertTrue("the delivery is closing the exchange", hanging.stuck.await(5, TimeUnit.SECONDS));
        assertEquals("the place is held until the close has run", McpServer.DEFERRED_EXCHANGE_LIMIT - 1,
            server.freeDeferredExchanges());

        hanging.unstick.countDown();
        waitUntil("the place came back with the close",
            () -> server.freeDeferredExchanges() == McpServer.DEFERRED_EXCHANGE_LIMIT);
    }

    // ---------------------------------------------------------------- a delivery thread for every place

    @Test
    public void aPlaceGivenBackBeforeItsDeliveryThreadIsFreeStillGetsADeliveryThread() throws Exception
    {
        int limit = McpServer.DEFERRED_EXCHANGE_LIMIT;
        AtomicInteger cleanups = new AtomicInteger();
        List<HangingClose> held = new ArrayList<>();
        CountDownLatch tail = new CountDownLatch(1);
        try
        {
            // Every delivery thread but two closes an exchange that hangs, and holds its place meanwhile.
            for (int i = 0; i < limit - 2; i++)
            {
                HangingClose hanging = new HangingClose();
                held.add(hanging);
                abandon(hanging, cleanups, true);
                assertTrue("a delivery thread is closing", hanging.stuck.await(5, TimeUnit.SECONDS));
            }
            // Two more have given their place back and are still on their delivery thread, running what their
            // delivery gives back after the place (the last registered runs first).
            for (int i = 0; i < 2; i++)
            {
                assertTrue(server.reserveDeferredExchange());
                ActiveToolCall call = new ActiveToolCall(new Recorder(), "tool", "tail-" + i, null);
                call.whenDelivered(() -> Hooked.holdUntil(tail));
                call.whenDelivered(server::releaseDeferredExchange);
                assertTrue(call.select(Outcome.ABORTED, null));
                server.deliverLater(call);
            }
            waitUntil("both tails gave their place back", () -> server.freeDeferredExchanges() == 2);

            // Two calls take those places now. Each must be delivered, not closed unanswered, however long the
            // threads that gave the places back still take.
            List<Recorder> late = List.of(new Recorder(), new Recorder());
            for (Recorder responder : late)
            {
                abandon(responder, cleanups, true);
            }
            tail.countDown();
            held.forEach(hanging -> hanging.unstick.countDown());
            for (Recorder responder : late)
            {
                waitUntil("a late call was delivered", () -> responder.closes.get() == 1);
                assertEquals("a call that holds a place is delivered", List.of(RecordingResponder.ABANDON),
                    responder.writes());
            }
            waitUntil("every place came back", () -> server.freeDeferredExchanges() == limit);
        }
        finally
        {
            tail.countDown();
            held.forEach(hanging -> hanging.unstick.countDown());
        }
    }

    @Test
    public void aStreamOfIpcCancellationsTakesNoDeliveryThreadOfTheHttpCalls() throws Exception
    {
        int limit = McpServer.DEFERRED_EXCHANGE_LIMIT;
        AtomicInteger cleanups = new AtomicInteger();
        List<HangingClose> held = new ArrayList<>();
        List<String> frames = new CopyOnWriteArrayList<>();
        AtomicBoolean clientStopsReading = new AtomicBoolean();
        CountDownLatch writeStuck = new CountDownLatch(1);
        CountDownLatch clientReads = new CountDownLatch(1);
        IpcConnection ipc = new IpcConnection(server, dispatcher, frame -> {
            if (clientStopsReading.get())
            {
                writeStuck.countDown();
                Hooked.holdUntil(clientReads);
            }
            frames.add(frame);
        });
        try
        {
            // Every HTTP delivery thread but one closes an exchange that hangs, and holds its place meanwhile.
            for (int i = 0; i < limit - 1; i++)
            {
                HangingClose hanging = new HangingClose();
                held.add(hanging);
                abandon(hanging, cleanups, true);
                assertTrue("a delivery thread is closing", hanging.stuck.await(5, TimeUnit.SECONDS));
            }
            // An IPC call runs, and the UI signal that ends it is written to a client that has stopped reading.
            ipc.accept(TestFrames.initialize("1"));
            ipc.accept(TestFrames.initialized());
            ipc.accept(TestFrames.call(TestFrames.quoted("sig"), "probe"));
            waitUntil("the IPC operation started", () -> dispatcher.entered.get() == 1);
            clientStopsReading.set(true);
            assertTrue(server.interruptToolCall(server.getActiveToolCall(), new UserSignal(SignalType.BACKGROUND,
                "Return")));
            assertTrue("the signal is being written", writeStuck.await(5, TimeUnit.SECONDS));
            // Its client goes on sending: calls it cancelled before they arrived, more than any queue takes.
            for (int i = 0; i <= limit; i++)
            {
                String id = TestFrames.quoted("c" + i);
                ipc.accept(TestFrames.cancellation(id));
                ipc.accept(TestFrames.call(id, "probe"));
            }

            // An HTTP call that takes the one place left is still delivered.
            Recorder late = new Recorder();
            abandon(late, cleanups, true);
            waitUntil("the HTTP call was delivered", () -> late.closes.get() == 1);
            assertEquals("an HTTP call that holds a place is delivered", List.of(RecordingResponder.ABANDON),
                late.writes());

            clientReads.countDown();
            waitUntil("the signal reached the IPC client",
                () -> frames.stream().anyMatch(frame -> frame.contains("\"id\":\"sig\"")));
            assertFalse("a cancelled IPC call is never answered: " + frames,
                frames.stream().anyMatch(frame -> frame.contains("\"id\":\"c")));
            assertEquals("none of the cancelled calls ran", 1, dispatcher.entered.get());
            waitUntil("every IPC call was cleaned up", () -> server.registeredCallCount() == 0);
        }
        finally
        {
            clientReads.countDown();
            held.forEach(hanging -> hanging.unstick.countDown());
            ipc.close();
        }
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
        assertEquals("no response is written when nothing can deliver it", List.of(), responder.writes());
        assertFalse("and the closing is not done by the selecting thread either",
            responder.threads.contains(Thread.currentThread()));
        assertFalse(call.isResponseDelivered());
        assertEquals("the cleanup ran once", 1, responder.deliveryClosed.get());
    }

    @Test
    public void anOutcomeIsAbandonedNotLostWhenTheDeliveryPoolFailsInAnyWay() throws Exception
    {
        // No delivery thread can be created, or the pool fails another way: the selector never writes it either.
        for (Throwable failure : new Throwable[] { new OutOfMemoryError("unable to create native thread"),
            new IllegalStateException("no thread for the test") })
        {
            ThreadPoolExecutor broken = new ThreadPoolExecutor(0, 4, 1L, TimeUnit.SECONDS, new SynchronousQueue<>(),
                task -> {
                    if (failure instanceof Error error)
                    {
                        throw error;
                    }
                    throw (RuntimeException)failure;
                });
            pools.add(broken);
            server.deliveries = broken;
            Recorder responder = new Recorder();
            ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
            AtomicInteger cleanups = new AtomicInteger();
            call.whenDelivered(cleanups::incrementAndGet);
            assertTrue(call.selectTimeout(ToolAnswers.DEADLINE_S));
            try
            {
                server.deliverLater(call);
            }
            catch (RuntimeException e)
            {
                throw new AssertionError("a selected outcome was left with nobody to deliver it", e);
            }
            waitUntil("the exchange was closed", () -> responder.closes.get() == 1);
            waitUntil("and then the call cleaned up", () -> cleanups.get() == 1);
            assertEquals(failure.toString(), List.of(), responder.writes());
            assertFalse(responder.threads.contains(Thread.currentThread()));
        }
    }

    @Test
    public void anExchangeThatIsNotClosedYetStillHoldsItsPlace() throws Exception
    {
        server.deliveries = refusing();
        HangingClose hanging = new HangingClose();
        AtomicInteger cleanups = new AtomicInteger();
        abandon(hanging, cleanups, true);
        assertTrue("the closer took the hanging close", hanging.stuck.await(5, TimeUnit.SECONDS));
        List<Recorder> behind = new ArrayList<>();
        for (int i = 0; i < 5; i++)
        {
            Recorder responder = new Recorder();
            behind.add(responder);
            abandon(responder, cleanups, true);
        }
        // The bound is on exchanges that exist: one waiting to be closed has not gone yet.
        assertEquals("an exchange that is not closed yet still holds its place", McpServer.DEFERRED_EXCHANGE_LIMIT - 6,
            server.freeDeferredExchanges());
        assertEquals(0, cleanups.get());

        hanging.unstick.countDown();
        for (Recorder responder : behind)
        {
            waitUntil("a waiting close ran", () -> responder.closes.get() == 1);
        }
        waitUntil("every place came back with its close",
            () -> server.freeDeferredExchanges() == McpServer.DEFERRED_EXCHANGE_LIMIT);
        assertEquals(6, cleanups.get());
    }

    @Test
    public void aWorkerThatCannotBeCreatedGivesThePermitAndTheLeaseBackExactlyOnce() throws Exception
    {
        Recorder failed = new Recorder();
        workerFailure = new IllegalStateException("no worker for the test");
        ActiveToolCall call = start("a", failed, admission);
        workerFailure = null;
        waitUntil("the call was answered", () -> failed.closes.get() == 1);
        assertEquals(List.of(RecordingResponder.SEND_IMMEDIATE), failed.writes());
        ToolAnswers.assertNotRun(failed.lastResponse);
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
        assertEquals("nothing is written and nothing is closed on the calling thread", List.of(), responder.writes());
        assertEquals(0, responder.closes.get());
    }

    @Test
    public void aCloseThatHangsHoldsUpNeitherItsCallerNorMoreThanABoundedNumberOfCloses() throws Exception
    {
        server.deliveries = refusing();
        HangingClose hanging = new HangingClose();
        AtomicInteger cleanups = new AtomicInteger();
        abandon(hanging, cleanups, false);
        assertTrue("the closer took the hanging close", hanging.stuck.await(5, TimeUnit.SECONDS));

        // Every one of these returns at once: its close waits behind the hanging one.
        List<Recorder> waiting = new ArrayList<>();
        for (int i = 0; i < McpServer.DEFERRED_EXCHANGE_LIMIT; i++)
        {
            Recorder responder = new Recorder();
            waiting.add(responder);
            abandon(responder, cleanups, false);
        }
        Recorder beyond = new Recorder();
        abandon(beyond, cleanups, false);
        assertEquals("only the call the closer could not take was cleaned up by its caller", 1, cleanups.get());
        assertEquals("what waits for the closer is bounded", McpServer.DEFERRED_EXCHANGE_LIMIT,
            ((ThreadPoolExecutor)server.deliveryCloser).getQueue().size());

        hanging.unstick.countDown();
        for (Recorder responder : waiting)
        {
            waitUntil("a waiting close ran", () -> responder.closes.get() == 1);
        }
        waitUntil("every call whose close ran was cleaned up with it",
            () -> cleanups.get() == McpServer.DEFERRED_EXCHANGE_LIMIT + 2);
        assertEquals("the one past the bound was never queued", 0, beyond.closes.get());
        assertEquals(List.of(), beyond.writes());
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
        assertEquals(List.of(RecordingResponder.SEND_IMMEDIATE), responder.writes());
        assertTrue("the tool name is quoted back shortened: " + responder.lastResponse.length(),
            responder.lastResponse.length() < 2000);
        ToolAnswers.assertNotStarted(responder.lastResponse);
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
        McpServer target = new McpServer();
        for (int i = 0; i < Race.RACES; i++)
        {
            ActiveToolCall call = new ActiveToolCall(new Recorder(), "tool", i, null);
            call.whenSelected(() -> target.clearActiveToolCall(call));
            Race.run(() -> { target.publishActiveToolCall(call); return null; }, () -> call.select(Outcome.CANCELLED, null));
            assertNotSame("an ended call is not the interrupt target, in whichever order the two ran", call,
                target.getActiveToolCall());
        }
    }

    // ---------------------------------------------------------------- harness

    private ActiveToolCall start(String id, Recorder responder, ToolLane permits)
    {
        return start(id, "probe", responder, permits);
    }

    private ActiveToolCall start(String id, String tool, Recorder responder, ToolLane permits)
    {
        return start(id, tool, responder, permits, () -> true);
    }

    /** @param stillWanted what the call answers when the queue hands it a permit */
    private ActiveToolCall start(String id, String tool, Recorder responder, ToolLane permits,
        java.util.function.BooleanSupplier stillWanted)
    {
        String body = TestFrames.call(TestFrames.quoted(id), tool);
        JsonRpcRequest request = JsonRpcRequest.fromJson(body);
        return executor.start(new InterruptibleToolExecutor.Start(responder, body, request, System.nanoTime(), null,
            "s", responder.executionClosed::incrementAndGet, responder.deliveryClosed::incrementAndGet,
            tracked, 0, permits == null ? responder.ownSlot : permits,
            McpServer.TOOL_QUEUE_WAIT_MS, stillWanted));
    }

    /**
     * Starts a call while every place for a deferred exchange is taken: its admission answers it "not started" at
     * once, on this thread.
     *
     * @return the text of that answer
     */
    private String answeredPastTheBound(String id, String tool, ToolLane lane)
    {
        int reserved = 0;
        try
        {
            while (server.reserveDeferredExchange())
            {
                reserved++;
            }
            Recorder refused = new Recorder();
            assertEquals(Outcome.NOT_STARTED, start(id, tool, refused, lane).getOutcome());
            return refused.lastResponse;
        }
        finally
        {
            for (int i = 0; i < reserved; i++)
            {
                server.releaseDeferredExchange();
            }
        }
    }

    /**
     * Selects an outcome without a response for a call that owns {@code responder}, and hands it to the server's
     * delivery.
     *
     * @param holdsAPlace whether the call holds one of the places for deferred exchanges, given back on delivery
     */
    private void abandon(Recorder responder, AtomicInteger cleanups, boolean holdsAPlace)
    {
        if (holdsAPlace)
        {
            assertTrue(server.reserveDeferredExchange());
        }
        ActiveToolCall call = new ActiveToolCall(responder, "tool", 1, null);
        if (holdsAPlace)
        {
            call.whenDelivered(server::releaseDeferredExchange);
        }
        call.whenDelivered(cleanups::incrementAndGet);
        assertTrue(call.select(Outcome.ABORTED, null));
        server.deliverLater(call);
    }

    /**
     * Schedules, from the tool's own thread, a job that runs until the test opens {@link #jobGate}; the tool does
     * not wait for it.
     *
     * @param ended counted down once the job has ended and its end was reported to the call
     */
    private void scheduleHeldJob(CountDownLatch ended)
    {
        Job job = new Job("lifecycle test held job") {
            @Override protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    jobGate.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            }
        };
        job.setSystem(true);
        McpJobs.schedule(job);
        // Added after the one McpJobs.schedule added, so it hears of the end after the call did.
        job.addJobChangeListener(new JobChangeAdapter() {
            @Override public void done(IJobChangeEvent event)
            {
                ended.countDown();
            }
        });
    }

    /** Ends the calls the way a stopping HTTP listener does: each one whose outcome is still open is aborted. */
    private static void abortAll(List<ActiveToolCall> calls)
    {
        for (ActiveToolCall call : calls)
        {
            ActiveToolCall.handOver(call.selectAborted(), call, ActiveToolCall::deliver);
        }
    }

    private ExecutorService refusing()
    {
        ThreadPoolExecutor refusing = new ThreadPoolExecutor(1, 1, 1L, TimeUnit.SECONDS, new SynchronousQueue<>());
        refusing.shutdown();
        return refusing;
    }

    /** Waits for every worker thread the executor made, those that never reached the operation included. */
    private void awaitWorkers() throws InterruptedException
    {
        GatedDispatcher.awaitEnded(workers);
    }

    /** A recording responder that also counts what the call gave back. */
    private static class Recorder extends RecordingResponder
    {
        /**
         * The slot a call started without an admission of the test's takes: one of two, the other taken for good, so
         * that a permit given back twice shows as two free ones. Back exactly once, one is free.
         */
        final ToolLane ownSlot = new ToolLane(2, 0);

        Recorder()
        {
            assertEquals("the other slot is taken", ToolLane.Admit.RUN,
                ownSlot.admit(new ToolLane.Waiting(null, null, () -> { })));
        }
        final AtomicInteger executionClosed = new AtomicInteger();
        final AtomicInteger deliveryClosed = new AtomicInteger();
    }

    /** A responder whose close hangs until {@link #unstick} is released. */
    private static final class HangingClose extends Recorder
    {
        final CountDownLatch stuck = new CountDownLatch(1);
        final CountDownLatch unstick = new CountDownLatch(1);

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
    }
}
