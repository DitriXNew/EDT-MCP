// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.host;

import static org.junit.Assert.*;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class HeadlessLifetimeTest
{
    private static final Duration IDLE = Duration.ofMinutes(30);
    private static class Clock implements HeadlessLifetime.Timer {
        final List<Runnable> tasks = new CopyOnWriteArrayList<>();
        final List<Long> delays = new CopyOnWriteArrayList<>();
        final CountDownLatch graceArmed = new CountDownLatch(1);
        @Override public AutoCloseable schedule(Runnable task, long delay) {
            tasks.add(task); delays.add(delay);
            if (delay == HeadlessLifetime.STOP_GRACE.toNanos()) { graceArmed.countDown(); }
            return () -> { };
        }
        void fire() { tasks.get(tasks.size() - 1).run(); }
    }

    @Test public void initialIdleExpiresOnce() {
        Clock clock = new Clock(); AtomicInteger exits = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, exits::incrementAndGet)) {
            assertEquals(IDLE.toNanos(), clock.delays.get(0).longValue());
            clock.fire(); clock.fire(); assertEquals(1, exits.get());
        }
    }

    @Test public void boundedLeaseExpiresOnceAndRearmsIdle() throws Exception {
        Clock clock = new Clock(); AtomicInteger expired = new AtomicInteger(); AtomicInteger exits = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, exits::incrementAndGet)) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), expired::incrementAndGet);
            assertEquals(Duration.ofHours(6).toNanos(), clock.delays.get(1).longValue());
            clock.tasks.get(0).run();
            assertEquals(0, exits.get());
            Runnable expiry = clock.tasks.get(1);
            expiry.run(); expiry.run();
            await(clock.graceArmed);
            assertEquals(0, exits.get());
            assertEquals(HeadlessLifetime.STOP_GRACE.toNanos(), clock.delays.get(2).longValue());
            lease.close();
            assertEquals(1, expired.get());
            clock.fire();
            assertEquals(1, exits.get());
        }
    }

    @Test public void releasedLeaseCannotExpire() {
        Clock clock = new Clock(); AtomicInteger expired = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> { })) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), expired::incrementAndGet);
            Runnable expiry = clock.tasks.get(1);
            lease.close(); expiry.run();
            assertEquals(0, expired.get());
            assertEquals(3, clock.tasks.size());
        }
    }

    @Test public void preDrainRunsBeforeDrainAndContainsFailure() throws Exception {
        Clock clock = new Clock(); AtomicInteger order = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> { })) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), () -> fail("Unexpected expiry"));
            lifetime.registerPreDrain(() -> {
                assertEquals(0, order.getAndIncrement());
                lease.close();
            });
            lifetime.registerPreDrain(() -> { throw new IllegalStateException("contained"); });
            var drained = new CountDownLatch(1);
            lifetime.requestShutdown(() -> { order.getAndIncrement(); drained.countDown(); });
            await(drained);
            assertEquals(2, order.get());
            assertNull(lifetime.tool());
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue("Barrier not reached", latch.await(5, TimeUnit.SECONDS));
    }

    private static HeadlessLifetime controlled(Clock clock, boolean headless, List<String> warnings) {
        return new HeadlessLifetime(Duration.ZERO, clock, () -> { }, headless,
            Duration.ofMillis(30), HeadlessLifetime.STOP_GRACE, warnings::add);
    }

    @Test public void blockedPreDrainReturnsImmediatelyAndForceReleasesAfterGraceWithoutInterrupting() throws Exception {
        Clock clock = new Clock();
        var warnings = new CopyOnWriteArrayList<String>();
        var entered = new CountDownLatch(1);
        var allowReturn = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        var callbackExited = new CountDownLatch(1);
        var drained = new CountDownLatch(1);
        AtomicInteger interrupts = new AtomicInteger();
        try (var lifetime = controlled(clock, true, warnings)) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), () -> fail("Unexpected expiry"));
            lifetime.registerPreDrain(() -> {
                entered.countDown();
                try { allowReturn.await(); }
                catch (InterruptedException e) { interrupts.incrementAndGet(); }
                finally { callbackExited.countDown(); }
            });
            Thread request = new Thread(() -> {
                lifetime.requestShutdown(drained::countDown);
                returned.countDown();
            });
            request.start();
            await(entered);
            await(returned);
            assertNull(lifetime.tool());
            await(clock.graceArmed);
            assertEquals(1, drained.getCount());
            assertEquals(1, callbackExited.getCount());
            clock.fire();
            await(drained);
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).contains("did not confirm"));
            lease.close();
            allowReturn.countDown();
            await(callbackExited);
            assertEquals(0, interrupts.get());
        } finally { allowReturn.countDown(); }
    }

    @Test public void requestShutdownReturnsBeforeCallbackCanComplete() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        var drained = new CountDownLatch(1);
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, () -> { })) {
            lifetime.registerPreDrain(() -> {
                entered.countDown();
                try { release.await(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            });
            var thread = new Thread(() -> {
                lifetime.requestShutdown(drained::countDown);
                returned.countDown();
            });
            thread.start();
            await(entered);
            assertTrue("requestShutdown must signal and return", returned.await(1, TimeUnit.SECONDS));
            assertEquals(1, drained.getCount());
            release.countDown();
            await(drained);
        } finally { release.countDown(); }
    }

    @Test public void expiryStartsCallbackThreadWhileHoldingAdmissionLock() {
        Clock clock = new Clock();
        var lifetimeRef = new java.util.concurrent.atomic.AtomicReference<HeadlessLifetime>();
        AtomicInteger starts = new AtomicInteger();
        java.util.concurrent.ThreadFactory factory = task -> new Thread(task) {
            @Override public synchronized void start() {
                assertTrue("callback admission must be atomic with close", Thread.holdsLock(lifetimeRef.get()));
                setDaemon(true);
                starts.incrementAndGet();
                super.start();
            }
        };
        var lifetime = new HeadlessLifetime(Duration.ZERO, clock, () -> { }, true,
            new HeadlessLifetime.Budgets(Duration.ofMillis(30), HeadlessLifetime.STOP_GRACE), message -> { },
            new HeadlessLifetime.Threads(factory));
        lifetimeRef.set(lifetime);
        try (lifetime) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), () -> { });
            Runnable expiry = clock.tasks.get(0);
            expiry.run();
            lifetime.close();
            expiry.run();
            assertEquals(1, starts.get());
            lease.close();
        }
    }
    @Test public void callbackThreadStartFailureDoesNotStrandDrain() throws Exception {
        var drained = new CountDownLatch(1);
        java.util.concurrent.ThreadFactory broken = task -> new Thread(task) {
            @Override public void start() { throw new OutOfMemoryError("cannot create native thread"); }
        };
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, new Clock(), () -> { }, true,
            new HeadlessLifetime.Budgets(HeadlessLifetime.CALLBACK_BUDGET, HeadlessLifetime.STOP_GRACE), message -> { },
            new HeadlessLifetime.Threads(broken))) {
            var ran = new AtomicInteger();
            lifetime.registerPreDrain(ran::incrementAndGet);
            lifetime.requestShutdown(drained::countDown);
            assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
            await(drained);
            lifetime.quiesce();
            assertEquals("a callback whose thread never started does not run", 0, ran.get());
        }
    }

    @Test public void leaseStopThreadStartFailureStillBoundsTheExpiredLease() throws Exception {
        Clock clock = new Clock();
        var warnings = new CopyOnWriteArrayList<String>();
        var drained = new CountDownLatch(1);
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, clock, () -> { }, true,
            new HeadlessLifetime.Budgets(HeadlessLifetime.CALLBACK_BUDGET, HeadlessLifetime.STOP_GRACE), warnings::add,
            new HeadlessLifetime.Threads(com.ditrix.edt.mcp.server.host.DaemonThreads.named("callback"),
                com.ditrix.edt.mcp.server.host.DaemonThreads.named("coordinator"),
                task -> { throw new OutOfMemoryError("cannot create lease stop thread"); }))) {
            lifetime.boundedLease(Duration.ofHours(6), () -> { });
            clock.tasks.get(0).run();
            assertEquals("the grace is armed without the waiting thread", 0, clock.graceArmed.getCount());
            clock.fire();
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).contains("did not confirm"));
            lifetime.requestShutdown(drained::countDown);
            await(drained);
        }
    }

    @Test public void leaseStopGraceTimerFailureForceReleasesTheExpiredLease() throws Exception {
        var released = new CountDownLatch(1);
        var drained = new CountDownLatch(1);
        var expiry = new java.util.concurrent.atomic.AtomicReference<Runnable>();
        HeadlessLifetime.Timer timer = (task, delay) -> {
            if (delay == HeadlessLifetime.STOP_GRACE.toNanos()) {
                throw new java.util.concurrent.RejectedExecutionException("timer stopped");
            }
            expiry.compareAndSet(null, task);
            return () -> { };
        };
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, timer, () -> { }, true,
            HeadlessLifetime.CALLBACK_BUDGET, HeadlessLifetime.STOP_GRACE, message -> released.countDown())) {
            lifetime.boundedLease(Duration.ofHours(6), () -> { });
            expiry.get().run();
            await(released);
            lifetime.requestShutdown(drained::countDown);
            await(drained);
        }
    }

    @Test public void coordinatorThreadStartFailureFallsBackToInlineDrain() throws Exception {
        var callbacks = new AtomicInteger();
        var drained = new CountDownLatch(1);
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, new Clock(), () -> { }, true,
            new HeadlessLifetime.Budgets(HeadlessLifetime.CALLBACK_BUDGET, HeadlessLifetime.STOP_GRACE), message -> { },
            new HeadlessLifetime.Threads(com.ditrix.edt.mcp.server.host.DaemonThreads.named("callback"),
                task -> { throw new OutOfMemoryError("cannot create coordinator"); }))) {
            lifetime.registerPreDrain(callbacks::incrementAndGet);
            lifetime.requestShutdown(drained::countDown);
            await(drained);
            assertEquals(1, callbacks.get());
            lifetime.quiesce();
        }
    }

    @Test public void graceTimerFailureReleasesWorkerAndCompletesDrain() throws Exception {
        var drained = new CountDownLatch(1);
        var warnings = new AtomicInteger();
        HeadlessLifetime.Timer timer = (task, delay) -> {
            if (delay == HeadlessLifetime.STOP_GRACE.toNanos()) {
                throw new java.util.concurrent.RejectedExecutionException("timer stopped");
            }
            return () -> { };
        };
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, timer, () -> { }, true,
            HeadlessLifetime.CALLBACK_BUDGET, HeadlessLifetime.STOP_GRACE, message -> {
                warnings.incrementAndGet();
                throw new IllegalStateException("logger failed");
            })) {
            lifetime.boundedLease(Duration.ofHours(6), () -> { });
            lifetime.boundedLease(Duration.ofHours(6), () -> { });
            lifetime.requestShutdown(drained::countDown);
            assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
            await(drained);
            assertEquals(2, warnings.get());
            lifetime.quiesce();
        }
    }

    @Test public void confirmedExitBeforeGraceDrainsWithoutWarning() throws Exception {
        Clock clock = new Clock();
        var warnings = new CopyOnWriteArrayList<String>();
        var drained = new CountDownLatch(1);
        try (var lifetime = controlled(clock, true, warnings)) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), () -> fail("Unexpected expiry"));
            lifetime.requestShutdown(drained::countDown);
            await(clock.graceArmed);
            assertEquals(1, drained.getCount());
            lease.close();
            await(drained);
            clock.fire();
            assertTrue(warnings.isEmpty());
        }
    }

    @Test public void guiLeaseDoesNotScheduleExpiryButQuiesces() throws Exception {
        Clock clock = new Clock();
        var warnings = new CopyOnWriteArrayList<String>();
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, clock, () -> { }, false,
            HeadlessLifetime.CALLBACK_BUDGET, HeadlessLifetime.STOP_GRACE, warnings::add)) {
            var lease = lifetime.boundedLease(Duration.ofHours(6), () -> fail("GUI expiry"));
            assertTrue(clock.tasks.isEmpty());
            var called = new CountDownLatch(1);
            lifetime.registerPreDrain(() -> { called.countDown(); lease.close(); });
            lifetime.quiesce();
            await(called);
            assertTrue(clock.tasks.isEmpty());
            assertTrue(warnings.isEmpty());
        }
    }

    @Test public void expiryAdmittedBeforeDisposalCannotAdmitAnotherCallback() throws Exception {
        Clock clock = new Clock();
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var exited = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger interrupts = new AtomicInteger();
        var lifetime = controlled(clock, true, new CopyOnWriteArrayList<>());
        var lease = lifetime.boundedLease(Duration.ofHours(6), () -> {
            calls.incrementAndGet();
            entered.countDown();
            try { finish.await(); }
            catch (InterruptedException e) { interrupts.incrementAndGet(); }
            finally { exited.countDown(); }
        });
        var expiry = clock.tasks.get(0);
        try {
            expiry.run();
            await(entered);
            lifetime.close();
            expiry.run();
            assertEquals(1, calls.get());
            assertThrows(java.util.concurrent.RejectedExecutionException.class,
                () -> lifetime.registerPreDrain(() -> fail("Closed")));
        } finally { finish.countDown(); lease.close(); lifetime.close(); }
        await(exited);
        assertEquals(0, interrupts.get());
    }
    @Test public void closedLifetimeDoesNotDeliverQueuedLeaseExpiry() {
        Clock clock = new Clock(); AtomicInteger expired = new AtomicInteger();
        var lifetime = new HeadlessLifetime(IDLE, clock, () -> { });
        var lease = lifetime.boundedLease(Duration.ofHours(6), expired::incrementAndGet);
        Runnable expiry = clock.tasks.get(1);
        lifetime.close();
        expiry.run(); lease.close();
        assertEquals(0, expired.get());
    }

    @Test public void zeroDisablesTheTimer() {
        Clock clock = new Clock();
        try (var lifetime = new HeadlessLifetime(Duration.ZERO, clock, () -> fail("Disabled"))) {
            lifetime.connect().close(); lifetime.tool().close(); assertTrue(clock.tasks.isEmpty());
        }
    }

    @Test public void connectAtExpiryInvalidatesEvenAlreadyQueuedCallback() {
        Clock clock = new Clock();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Client connected"))) {
            Runnable queued = clock.tasks.get(0);
            var client = lifetime.connect(); assertNotNull(client); queued.run();
            client.close(); queued.run(); assertEquals(2, clock.tasks.size());
        }
    }

    @Test public void expiryWinsAdmissionAndNeverAdmitsMoreWork() {
        Clock clock = new Clock(); AtomicInteger exits = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, exits::incrementAndGet)) {
            clock.fire(); assertNull(lifetime.connect()); assertNull(lifetime.tool()); assertEquals(1, exits.get());
        }
    }

    @Test public void runningToolBlocksExpiryAfterClientDisconnects() {
        Clock clock = new Clock(); AtomicInteger exits = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, exits::incrementAndGet)) {
            Runnable old = clock.tasks.get(0);
            var client = lifetime.connect(); var tool = lifetime.tool(); client.close();
            old.run(); clock.fire(); assertEquals(0, exits.get()); assertEquals(1, clock.tasks.size());
            tool.close(); assertEquals(2, clock.tasks.size());
            assertEquals(IDLE.toNanos(), clock.delays.get(1).longValue());
            old.run(); assertEquals(0, exits.get()); clock.fire(); assertEquals(1, exits.get());
        }
    }

    @Test public void longToolOutlivesMultipleOldTimerDeliveries() {
        Clock clock = new Clock(); AtomicInteger exits = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, exits::incrementAndGet)) {
            var tool = lifetime.tool();
            for (int i = 0; i < 100; i++) { clock.fire(); }
            assertEquals(0, exits.get()); tool.close(); clock.fire(); assertEquals(1, exits.get());
        }
    }

    @Test public void lastClientAndLastToolMustBothFinishAndLeasesAreIdempotent() {
        Clock clock = new Clock();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Still busy"))) {
            var a = lifetime.connect(); var b = lifetime.connect(); var tool = lifetime.tool(); var secondTool = lifetime.tool();
            a.close(); a.close(); tool.close(); clock.fire(); assertEquals(1, clock.tasks.size());
            b.close(); b.close(); assertEquals(1, clock.tasks.size());
            secondTool.close(); assertEquals(2, clock.tasks.size());
        }
    }

    @Test public void simultaneousExpiryAndConnectHaveOneLinearizedWinner() throws Exception {
        for (int i = 0; i < 100; i++) {
            Clock clock = new Clock(); AtomicInteger exits = new AtomicInteger();
            try (var lifetime = new HeadlessLifetime(IDLE, clock, exits::incrementAndGet)) {
                CyclicBarrier barrier = new CyclicBarrier(2);
                Thread timer = new Thread(() -> {
                    try { barrier.await(); clock.fire(); } catch (Exception e) { throw new AssertionError(e); }
                });
                timer.start(); barrier.await(); var client = lifetime.connect(); timer.join(3000);
                assertFalse(timer.isAlive()); assertEquals(client == null ? 1 : 0, exits.get());
                if (client != null) { client.close(); }
            }
        }
    }

    @Test public void requestedShutdownDrainsToolsButDoesNotWaitForItsOwnConnection() throws Exception {
        Clock clock = new Clock(); AtomicInteger drained = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Idle fired during shutdown"));
             var requester = lifetime.connect(); var first = lifetime.tool(); var last = lifetime.tool()) {
            var completed = new CountDownLatch(1);
            lifetime.requestShutdown(() -> { drained.incrementAndGet(); completed.countDown(); });
            lifetime.requestShutdown(() -> fail("Duplicate"));
            assertNull(lifetime.connect()); assertNull(lifetime.tool());
            assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
            first.close(); clock.fire(); assertEquals(0, drained.get());
            last.close(); assertEquals(1, drained.get()); await(completed);
        }
    }

    @Test public void theDrainLetsAnInFlightOperationFinishItsOwnFollowUp() throws Exception {
        // The work a running tool schedules after its commit is what the drain is waiting for:
        // refusing it would leave the operation half-done. New top-level work is still refused.
        Clock clock = new Clock(); AtomicInteger drained = new AtomicInteger();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Idle fired during shutdown"));
             var tool = lifetime.tool()) {
            var completed = new CountDownLatch(1);
            lifetime.requestShutdown(() -> { drained.incrementAndGet(); completed.countDown(); });
            assertNull("New top-level work is refused", lifetime.tool());
            try (var nested = lifetime.nestedTool()) { assertNotNull("Follow-up work must be admitted", nested); }
            assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
            assertEquals("The drain waits for the outer lease", 0, drained.get());
            tool.close();
            assertEquals("The drain completes once the operation ends", 1, drained.get());
            await(completed);
            assertNull("Nothing is admitted after the drain", lifetime.nestedTool());
        }
    }

    @Test public void followUpWorkIsRefusedInTheOneWordingOnceTheDrainAdmitsNothing() {
        // Every place that starts work of an admitted call asks for its lease the same way, and is refused the same way.
        assertNull("no headless lifetime: nothing to lease", HeadlessLifetime.nestedToolOrRefuse(null));
        Clock clock = new Clock();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Idle fired during shutdown"))) {
            try (var nested = HeadlessLifetime.nestedToolOrRefuse(lifetime)) { assertNotNull(nested); }
            lifetime.requestShutdown(() -> { });
            var refused = assertThrows(java.util.concurrent.RejectedExecutionException.class,
                () -> HeadlessLifetime.nestedToolOrRefuse(lifetime));
            assertEquals(com.ditrix.edt.mcp.server.protocol.McpConstants.HOST_SHUTTING_DOWN, refused.getMessage());
        }
    }

    @Test public void aNestedLeaseWithoutShutdownIsAnOrdinaryLease() {
        Clock clock = new Clock();
        try (var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Idle fired"))) {
            try (var nested = lifetime.nestedTool()) { assertNotNull(nested); }
            assertEquals("A finished nested lease re-arms the idle timer", 2, clock.tasks.size());
        }
    }

    @Test public void closeDisarmsQueuedExpiry() {
        Clock clock = new Clock();
        var lifetime = new HeadlessLifetime(IDLE, clock, () -> fail("Closed"));
        lifetime.close(); clock.fire(); assertNull(lifetime.connect());
    }
}
