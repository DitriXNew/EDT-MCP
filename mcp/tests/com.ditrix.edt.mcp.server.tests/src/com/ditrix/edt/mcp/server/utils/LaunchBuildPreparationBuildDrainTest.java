// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.BuildUtils.BuildWait;

/** The pre-launch workspace build drain is bounded and never certifies an unfinished build (#1352). */
public class LaunchBuildPreparationBuildDrainTest
{
    private static final String PROJECT_NAME = "DrainProject"; //$NON-NLS-1$

    private Field plugin;
    private Object previousPlugin;
    private IDerivedDataManager derivedData;

    @Before
    public void setUp() throws Exception
    {
        plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        previousPlugin = plugin.get(null);
        Activator activator = mock(Activator.class);
        plugin.set(null, activator);
        IDtProjectManager projects = mock(IDtProjectManager.class);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        IDtProject dtProject = mock(IDtProject.class);
        IV8ProjectManager v8Projects = mock(IV8ProjectManager.class);
        derivedData = mock(IDerivedDataManager.class);
        when(activator.getDtProjectManager()).thenReturn(projects);
        when(activator.getDerivedDataManagerProvider()).thenReturn(provider);
        when(activator.getV8ProjectManager()).thenReturn(v8Projects);
        when(v8Projects.getProject(dtProject)).thenReturn(mock(IConfigurationProject.class));
        when(projects.getDtProject(any(IProject.class))).thenReturn(dtProject);
        when(provider.get(dtProject)).thenReturn(derivedData);
        when(derivedData.waitAllComputations(anyLong())).thenReturn(true);
        PreLaunchChangeTracker.resetForTest();
        PreLaunchChangeTracker.setDiskSyncForTest(project -> true);
        // Prepared at the current content: the project is unchanged, so only the drain runs.
        PreLaunchChangeTracker.setFingerprinterForTest(project -> "same"); //$NON-NLS-1$
        PreLaunchChangeTracker.setStoreForTest(new PreLaunchChangeTracker.FingerprintStore()
        {
            @Override
            public String load(IProject project)
            {
                return "same"; //$NON-NLS-1$
            }

            @Override
            public void save(IProject project, String fingerprint)
            {
                // Not asserted here.
            }

            @Override
            public void clear(IProject project)
            {
                // Not asserted here.
            }
        });
    }

    @After
    public void tearDown() throws Exception
    {
        plugin.set(null, previousPlugin);
        PreLaunchChangeTracker.resetForTest();
        BuildUtils.forgetExportWaits();
    }

    private static IProject openProject()
    {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn(PROJECT_NAME);
        return project;
    }

    private static void assertIncomplete(IllegalStateException e)
    {
        assertTrue(e.getMessage(), e.getMessage().startsWith("Pre-launch preparation incomplete")); //$NON-NLS-1$
        assertTrue(e.getMessage(), e.getMessage().contains("The infobase was not updated")); //$NON-NLS-1$
    }

    @Test
    public void aBuildHeldPastTheBoundFailsThePreparationAndKeepsTheProjectDirty() throws Exception
    {
        IProject project = openProject();
        List<Long> budgets = new ArrayList<>();
        BuildWait[] build = { BuildWait.TIMED_OUT };
        assertNull("precondition: the project is prepared", //$NON-NLS-1$
            PreLaunchChangeTracker.getDirtyGenerationForTest(PROJECT_NAME));
        try
        {
            LaunchBuildPreparation.recomputeAndSettleIfDirty(List.of(project), phase -> { }, ms -> {
                budgets.add(ms);
                return build[0];
            });
            fail("an unfinished build must not settle the preparation"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertIncomplete(e);
        }
        assertEquals(List.of(LaunchBuildPreparation.BUILD_SETTLE_TIMEOUT_MS), budgets);
        verify(derivedData, never()).waitAllComputations(anyLong());
        assertNotNull("the preparation must stay dirty for the next launch", //$NON-NLS-1$
            PreLaunchChangeTracker.getDirtyGenerationForTest(PROJECT_NAME));

        // The build ends; the next preparation settles and waits for derived data.
        build[0] = BuildWait.DRAINED;
        LaunchBuildPreparation.recomputeAndSettleIfDirty(List.of(project), phase -> { }, ms -> build[0]);
        verify(derivedData).waitAllComputations(anyLong());
    }

    @Test
    public void aSuspendedOrInterruptedDrainIsIncompleteToo() throws Exception
    {
        for (BuildWait outcome : new BuildWait[] { BuildWait.SUSPENDED, BuildWait.INTERRUPTED })
        {
            try
            {
                LaunchBuildPreparation.recomputeAndSettleIfDirty(List.of(openProject()), phase -> { },
                    ms -> outcome);
                fail(outcome + " must not settle the preparation"); //$NON-NLS-1$
            }
            catch (IllegalStateException e)
            {
                assertIncomplete(e);
                assertTrue(e.getMessage(), e.getMessage().contains(outcome.name().toLowerCase())); //$NON-NLS-1$
            }
        }
        verify(derivedData, never()).waitAllComputations(anyLong());
    }

    @Test
    public void aFailedBuildIsDrainedAgainWithinTheSameBudget()
    {
        List<Long> budgets = new ArrayList<>();
        BuildWait[] answers = { BuildWait.FAILED, BuildWait.DRAINED };
        assertEquals(BuildWait.DRAINED, LaunchBuildPreparation.drainBuild(ms -> {
            budgets.add(ms);
            return answers[budgets.size() - 1];
        }, 60_000L));
        assertEquals(2, budgets.size());
        assertTrue(budgets.toString(), budgets.get(1) <= 60_000L);
        // A build that keeps failing past the budget is reported, not waited for again.
        assertEquals(BuildWait.FAILED, LaunchBuildPreparation.drainBuild(ms -> BuildWait.FAILED, 0L));
    }

    @Test
    public void aRealBuildJobHeldPastTheBoundIsNotWaitedForThenSettlesOnceReleased() throws Exception
    {
        Object family = new Object();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        Job build = new Job("held build") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                running.countDown();
                try
                {
                    release.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo(Object other)
            {
                return other == family;
            }
        };
        build.setSystem(true);
        build.schedule();
        try
        {
            assertTrue(running.await(10, TimeUnit.SECONDS));
            long start = System.nanoTime();
            try
            {
                LaunchBuildPreparation.recomputeAndSettleIfDirty(List.of(openProject()), phase -> { },
                    ms -> BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), Math.min(ms, 300L)));
                fail("a build held past the bound must not settle the preparation"); //$NON-NLS-1$
            }
            catch (IllegalStateException e)
            {
                assertIncomplete(e);
            }
            assertTrue("the drain must give up at its bound", //$NON-NLS-1$
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 10);
            verify(derivedData, never()).waitAllComputations(anyLong());
        }
        finally
        {
            release.countDown();
            build.join();
        }
        LaunchBuildPreparation.recomputeAndSettleIfDirty(List.of(openProject()), phase -> { },
            ms -> BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), Math.min(ms, 300L)));
        verify(derivedData).waitAllComputations(anyLong());
    }

    @Test(timeout = 60_000)
    public void theSettleJoinsAnOutstandingDerivedDataWaitInsteadOfAskingThePlatformAgain() throws Exception
    {
        // #1361: the settle waits for the project's derived data within its own bound, joining a wait already out
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(derivedData.waitAllComputations(anyLong())).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(30, TimeUnit.SECONDS));
            return true;
        });
        IProject project = openProject();
        // The earlier wait's clock stands still, so it holds the project's slot until released, however late it starts.
        Thread earlier = new Thread(() -> BuildUtils.derivedDataStateJoining(PROJECT_NAME, () -> derivedData, 30_000L,
            () -> 0L), "earlier wait"); //$NON-NLS-1$
        earlier.start();
        CountDownLatch joined = new CountDownLatch(1);
        Consumer<String> previous = BuildUtils.observeDerivedDataJoins(name -> {
            joined.countDown();
            release.countDown();
        });
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try
        {
            assertTrue("the earlier wait is in the platform", entered.await(30, TimeUnit.SECONDS)); //$NON-NLS-1$
            LaunchBuildPreparation.recomputeAndSettleIfDirty(List.of(project), phase -> { }, ms -> BuildWait.DRAINED);
        }
        catch (Throwable e)
        {
            failure.set(e);
        }
        finally
        {
            release.countDown();
            earlier.join(TimeUnit.SECONDS.toMillis(30));
            BuildUtils.observeDerivedDataJoins(previous);
        }
        assertNull("the settle completed on the joined answer", failure.get()); //$NON-NLS-1$
        assertEquals("the settle joined the outstanding wait", 0L, joined.getCount()); //$NON-NLS-1$
        verify(derivedData, times(1)).waitAllComputations(anyLong());
    }
}
