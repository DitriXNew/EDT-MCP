/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.Predicate;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.CancellationSlots;

/**
 * A server whose steps the test holds or changes: the registration of a call (the window between the transport
 * reading the call and the registry), the sweep of a closed session's waiting calls, the installation of a timer,
 * the publication of the interrupt target and the delivery of an outcome. A hook left as it is runs the
 * production step.
 */
public class Hooked extends McpServer
{
    /** What runs once the server tried to register a call. */
    @FunctionalInterface
    public interface RegistrationHook
    {
        void registered(Object owner, ActiveToolCall call, CancellationSlots.Registration registration);
    }

    /** Counted down when a registration that {@link #registrationWaits} begins to wait. */
    public final CountDownLatch atRegistration = new CountDownLatch(1);
    /** Lets the registrations that wait go on. */
    public final CountDownLatch proceed = new CountDownLatch(1);
    public final AtomicBoolean sweepFails = new AtomicBoolean();
    /** Runs before a call is registered, on the thread that registers it. */
    public volatile Consumer<ActiveToolCall> beforeRegistration = call -> { };
    /** Whether the registration of this call waits for {@link #proceed}. */
    public volatile Predicate<ActiveToolCall> registrationWaits = call -> false;
    public volatile RegistrationHook afterRegistration = (owner, call, registered) -> { };
    /** Whether a timer with this delay is refused, as a scheduler that cannot take it refuses it. */
    public volatile LongPredicate refusesTimer = delay -> false;
    /** Runs while the queue-wait timer of a call is being installed, once the call is in the queue. */
    public volatile Runnable atQueueWait = () -> { };
    /** Runs once a call was published as the interrupt target. */
    public volatile Consumer<ActiveToolCall> atPublication = call -> { };
    /** Delivers an outcome on the thread that selected it, not on the delivery pool. */
    public volatile boolean deliversInline;
    /** Holds every delivery until this opens; {@code null} for none. */
    public volatile CountDownLatch deliveryHeldUntil;
    /** The HTTP session the test opened on this server, if it opened one. */
    public String session;

    @Override public CancellationSlots.Registration registerToolCall(Object owner, ActiveToolCall call)
    {
        beforeRegistration.accept(call);
        if (registrationWaits.test(call))
        {
            atRegistration.countDown();
            await(proceed);
        }
        CancellationSlots.Registration registration = super.registerToolCall(owner, call);
        afterRegistration.registered(owner, call, registration);
        return registration;
    }

    @Override public void endQueuedCallsOf(Object closed)
    {
        if (sweepFails.get())
        {
            throw new IllegalStateException("the sweep fails for the test");
        }
        super.endQueuedCallsOf(closed);
    }

    @Override public ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis)
    {
        if (refusesTimer.test(delayMillis))
        {
            throw new java.util.concurrent.RejectedExecutionException("no timer for the test");
        }
        ScheduledFuture<?> timer = super.scheduleDeadline(task, delayMillis);
        if (delayMillis == getToolQueueWaitMs())
        {
            atQueueWait.run();
        }
        return timer;
    }

    @Override public void publishActiveToolCall(ActiveToolCall call)
    {
        super.publishActiveToolCall(call);
        atPublication.accept(call);
    }

    @Override public void deliverLater(ActiveToolCall call)
    {
        CountDownLatch held = deliveryHeldUntil;
        if (deliversInline)
        {
            call.deliver();
        }
        else if (held != null)
        {
            new Thread(() -> {
                await(held);
                super.deliverLater(call);
            }).start();
        }
        else
        {
            super.deliverLater(call);
        }
    }

    /**
     * Waits for a latch the test opens, on a thread that cannot throw a checked exception, and fails when it is not
     * opened within {@link Poller#PATIENCE_MS}.
     *
     * @param latch the latch
     */
    public static void await(CountDownLatch latch)
    {
        if (!Poller.quietly(latch))
        {
            throw new AssertionError("latch not released");
        }
    }

    /**
     * Holds a client's write until the test releases it: a client that does not read. It holds for longer than any
     * wait of the test, so whatever the test waits for meanwhile happens while the client still does not read; the
     * bound only ends the hold of a test that fails before it releases.
     *
     * @param release the latch the test opens when the client reads again
     */
    public static void holdUntil(CountDownLatch release)
    {
        Poller.quietly(release, 2 * Poller.PATIENCE_MS);
    }
}
