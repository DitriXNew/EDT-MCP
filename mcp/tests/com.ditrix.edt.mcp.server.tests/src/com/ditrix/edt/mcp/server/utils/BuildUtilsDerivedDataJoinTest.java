// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.After;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;

/**
 * The caller-bounded derived-data wait that joins an outstanding one (#1361): the platform call's own timeout is not a
 * bound, and a caller arriving while another wait is out takes that wait's answer within its own budget.
 */
public class BuildUtilsDerivedDataJoinTest
{
    private static final long LONG_BUDGET_MS = 60_000L;

    private final CountDownLatch release = new CountDownLatch(1);
    private Consumer<String> previousObserver;
    private Thread owner;

    @After
    public void tearDown() throws Exception
    {
        release.countDown();
        if (owner != null)
        {
            owner.join(TimeUnit.SECONDS.toMillis(30));
        }
        if (previousObserver != null)
        {
            BuildUtils.observeDerivedDataJoins(previousObserver);
        }
        BuildUtils.forgetExportWaits();
    }

    /** A manager whose wait counts down {@code entered}, then holds until {@link #release}, then answers. */
    private IDerivedDataManager held(CountDownLatch entered, boolean answer) throws Exception
    {
        IDerivedDataManager manager = mock(IDerivedDataManager.class);
        when(manager.waitAllComputations(anyLong())).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(LONG_BUDGET_MS, TimeUnit.MILLISECONDS));
            return answer;
        });
        return manager;
    }

    /**
     * Starts the owner's wait on a thread of its own and returns once its platform call is in. Its clock stands still,
     * so it holds the slot until released, however late the job starts.
     */
    private AtomicReference<DerivedDataState> startOwner(String project, IDerivedDataManager manager,
        CountDownLatch entered) throws Exception
    {
        AtomicReference<DerivedDataState> answer = new AtomicReference<>();
        owner = new Thread(() -> answer.set(BuildUtils.derivedDataStateJoining(project, () -> manager,
            LONG_BUDGET_MS, () -> 0L)), "derived-data owner"); //$NON-NLS-1$
        owner.start();
        assertTrue("the owner's platform call started", entered.await(30, TimeUnit.SECONDS)); //$NON-NLS-1$
        return answer;
    }

    /** Has the next join count down {@code joined}. */
    private CountDownLatch observeJoins()
    {
        CountDownLatch joined = new CountDownLatch(1);
        previousObserver = BuildUtils.observeDerivedDataJoins(name -> joined.countDown());
        return joined;
    }

    /** Releases the held platform call once a joiner is in. */
    private void releaseWhenJoined(CountDownLatch joined)
    {
        Thread releaser = new Thread(() -> {
            try
            {
                if (joined.await(30, TimeUnit.SECONDS))
                {
                    release.countDown();
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }, "derived-data releaser"); //$NON-NLS-1$
        releaser.setDaemon(true);
        releaser.start();
    }

    @Test(timeout = 30_000)
    public void aWaitWhosePlatformCallNeverReturnsEndsAtTheCallersBound() throws Exception
    {
        // The caller's clock stands still until the platform call is in, then passes the deadline: the deadline
        // cannot expire before the job starts, however late a busy machine starts it.
        AtomicLong now = new AtomicLong();
        CountDownLatch entered = new CountDownLatch(1);
        IDerivedDataManager stuck = mock(IDerivedDataManager.class);
        when(stuck.waitAllComputations(anyLong())).thenAnswer(call -> {
            now.addAndGet(TimeUnit.SECONDS.toNanos(1));
            entered.countDown();
            assertTrue(release.await(LONG_BUDGET_MS, TimeUnit.MILLISECONDS));
            return true;
        });

        assertEquals(DerivedDataState.PENDING,
            BuildUtils.derivedDataStateJoining("NeverReturns", () -> stuck, 300L, now::get)); //$NON-NLS-1$

        assertEquals("the platform was asked", 0L, entered.getCount()); //$NON-NLS-1$
        assertEquals("the caller came back while the platform call was still in", 1L, release.getCount()); //$NON-NLS-1$
    }

    @Test(timeout = 30_000)
    public void aSecondCallerJoinsTheOutstandingWaitAndTakesItsAnswer() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        IDerivedDataManager first = held(entered, true);
        AtomicReference<DerivedDataState> ownerAnswer = startOwner("Joined", first, entered); //$NON-NLS-1$
        CountDownLatch joined = observeJoins();
        releaseWhenJoined(joined);
        IDerivedDataManager second = mock(IDerivedDataManager.class);

        assertEquals(DerivedDataState.COMPUTED,
            BuildUtils.derivedDataStateJoining("Joined", () -> second, LONG_BUDGET_MS)); //$NON-NLS-1$

        assertEquals("the answer came from the joined wait", 0L, joined.getCount()); //$NON-NLS-1$
        verifyZeroInteractions(second);
        owner.join(TimeUnit.SECONDS.toMillis(30));
        assertEquals(DerivedDataState.COMPUTED, ownerAnswer.get());
        verify(first, times(1)).waitAllComputations(anyLong());
    }

    @Test(timeout = 30_000)
    public void aJoinerWhoseBudgetEndsFirstIsPendingAndStartsNoSecondWait() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        IDerivedDataManager first = held(entered, true);
        startOwner("JoinTimesOut", first, entered); //$NON-NLS-1$
        CountDownLatch joined = observeJoins();
        IDerivedDataManager second = mock(IDerivedDataManager.class);

        assertEquals(DerivedDataState.PENDING,
            BuildUtils.derivedDataStateJoining("JoinTimesOut", () -> second, 300L)); //$NON-NLS-1$

        assertEquals("it joined rather than answering at once", 0L, joined.getCount()); //$NON-NLS-1$
        assertEquals("the outstanding wait is still in", 1L, release.getCount()); //$NON-NLS-1$
        verifyZeroInteractions(second);
    }

    @Test(timeout = 30_000)
    public void aJoinedWaitThatRanOutIsFollowedByOneOfTheJoinersOwn() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        IDerivedDataManager first = held(entered, false); // its own timeout passed: PENDING
        startOwner("JoinThenOwn", first, entered); //$NON-NLS-1$
        CountDownLatch joined = observeJoins();
        releaseWhenJoined(joined);
        IDerivedDataManager second = mock(IDerivedDataManager.class);
        when(second.waitAllComputations(anyLong())).thenReturn(true);

        assertEquals(DerivedDataState.COMPUTED,
            BuildUtils.derivedDataStateJoining("JoinThenOwn", () -> second, LONG_BUDGET_MS, () -> 0L)); //$NON-NLS-1$

        assertEquals(0L, joined.getCount());
        verify(second, times(1)).waitAllComputations(anyLong());
    }

    @Test(timeout = 30_000)
    public void aPlatformCallInterruptedOnTheWorkerIsUnobservableAndLeavesTheCallerAlone() throws Exception
    {
        IDerivedDataManager interrupted = mock(IDerivedDataManager.class);
        when(interrupted.waitAllComputations(anyLong())).thenThrow(new InterruptedException());

        assertEquals(DerivedDataState.UNOBSERVABLE,
            BuildUtils.derivedDataStateJoining("WorkerInterrupted", () -> interrupted, 5_000L, () -> 0L)); //$NON-NLS-1$

        assertEquals("the caller was not interrupted", false, Thread.currentThread().isInterrupted()); //$NON-NLS-1$
    }

    @Test(timeout = 30_000)
    public void aCallerInterruptedWhileItWaitsGetsUnobservableWithItsInterruptKept() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        IDerivedDataManager stuck = held(entered, true);
        Thread caller = Thread.currentThread();
        Thread interrupter = new Thread(() -> {
            try
            {
                if (entered.await(30, TimeUnit.SECONDS))
                {
                    caller.interrupt();
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }, "interrupter"); //$NON-NLS-1$
        interrupter.start();
        try
        {
            assertEquals(DerivedDataState.UNOBSERVABLE,
                BuildUtils.derivedDataStateJoining("CallerInterrupted", () -> stuck, LONG_BUDGET_MS, () -> 0L)); //$NON-NLS-1$
            assertTrue("the interrupt is kept", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
            assertEquals("back while the platform call was still in", 1L, release.getCount()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted(); // before the join, which would throw on the kept flag
            interrupter.join(TimeUnit.SECONDS.toMillis(30));
        }
    }

    @Test
    public void noTimeLeftNeverReachesThePlatform()
    {
        IDerivedDataManager untouched = mock(IDerivedDataManager.class);
        assertEquals(DerivedDataState.PENDING, BuildUtils.derivedDataStateJoining("NoTime", () -> untouched, 0L)); //$NON-NLS-1$
        assertEquals(DerivedDataState.PENDING, BuildUtils.derivedDataStateJoining("NoTime", () -> untouched, -1L)); //$NON-NLS-1$
        verifyZeroInteractions(untouched);
        // A clock that stands still: the deadline cannot pass before the job has asked for the manager.
        assertEquals(DerivedDataState.UNOBSERVABLE,
            BuildUtils.derivedDataStateJoining("NoManager", () -> null, 5_000L, () -> 0L)); //$NON-NLS-1$
    }
}
