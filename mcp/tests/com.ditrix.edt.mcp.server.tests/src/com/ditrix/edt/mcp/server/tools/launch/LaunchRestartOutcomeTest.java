/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.launch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.launch.ApplicationLaunch.ApplicationTarget;
import com.ditrix.edt.mcp.server.tools.launch.ClientLaunchResult.AlreadyRunningContext;
import com.ditrix.edt.mcp.server.tools.launch.ClientPreflight.ApplicationResolution;
import com.ditrix.edt.mcp.server.tools.launch.LaunchRequest.LaunchOptions;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ExistingClientSession;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.clientwindow.WindowRequest;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** #1361: every launch exit after a restartIfRunning stop says whether the call changed something. */
public class LaunchRestartOutcomeTest
{
    private static final String STOPPED = "restartIfRunning=true already terminated the running session of '"; //$NON-NLS-1$

    private static final String UNCONFIRMED = "but its end was not confirmed"; //$NON-NLS-1$

    private static final String MAY_HAVE_LAUNCHED = "EDT may have started the new launch before this failure"; //$NON-NLS-1$

    private static RestartTermination terminated(RestartTermination.State state)
    {
        RestartTermination terminated = new RestartTermination();
        if (state != RestartTermination.State.NONE)
        {
            terminated.attempting();
            terminated.ended(state == RestartTermination.State.CONFIRMED);
        }
        assertEquals(state, terminated.state());
        return terminated;
    }

    private static LaunchOptions options(RestartTermination terminated, boolean updateBeforeLaunch)
    {
        return new LaunchOptions(updateBeforeLaunch, true, ExternalInfobaseChangesPolicy.DEFAULT,
            StandaloneServerPortConflictPolicy.DEFAULT, null, null, LaunchTool.MODE_DEBUG,
            WindowRequest.parse(null, null), 20, terminated);
    }

    /** No launch: a confirmed stop is a committed mutation, an unconfirmed one an unknown outcome. */
    private static void assertNotLaunched(RestartTermination.State state, String answer, String target)
    {
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, answer.contains(MAY_HAVE_LAUNCHED));
        if (state == RestartTermination.State.CONFIRMED)
        {
            assertTrue(answer, json.get(ToolResult.KEY_MUTATION_COMMITTED).getAsBoolean());
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
            assertTrue(answer, answer.contains(STOPPED + target + "', and no new client was launched")); //$NON-NLS-1$
        }
        else
        {
            assertTrue(answer, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
            assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
            assertTrue(answer, answer.contains("tried to terminate the running session of '" + target + "', " //$NON-NLS-1$ //$NON-NLS-2$
                + UNCONFIRMED));
            assertTrue(answer, answer.contains("No new client was launched")); //$NON-NLS-1$
        }
    }

    /** EDT may have the launch: unknown whatever the stop's confirmation. */
    private static void assertMayHaveLaunched(RestartTermination.State state, String answer, String target)
    {
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertTrue(answer, json.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN).getAsBoolean());
        assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
        assertTrue(answer, answer.contains(MAY_HAVE_LAUNCHED));
        assertFalse("a possible launch must not claim none", answer.contains("no new client was launched") //$NON-NLS-1$
            || answer.contains("No new client was launched")); //$NON-NLS-1$
        assertTrue(answer, answer.contains(state == RestartTermination.State.CONFIRMED ? STOPPED + target
            : UNCONFIRMED));
    }

    private static void assertPlain(String answer)
    {
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(answer, json.has(ToolResult.KEY_MUTATION_COMMITTED));
        assertFalse(answer, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertFalse(answer, answer.contains("restartIfRunning")); //$NON-NLS-1$
    }

    @Test
    public void withoutAStopEveryAnswerIsReturnedByteForByte()
    {
        String error = ToolResult.error("refused").put("availableConfigurations", "x").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertSame(error, RestartTermination.notLaunched(error, RestartTermination.State.NONE, "Cfg")); //$NON-NLS-1$
        assertSame(error, RestartTermination.mayHaveLaunched(error, RestartTermination.State.NONE, "Cfg")); //$NON-NLS-1$
        String success = ToolResult.success().toJson();
        assertSame(success, RestartTermination.notLaunched(success, RestartTermination.State.CONFIRMED, "Cfg")); //$NON-NLS-1$
        assertSame(success, RestartTermination.mayHaveLaunched(success, RestartTermination.State.UNCONFIRMED, "Cfg")); //$NON-NLS-1$
    }

    @Test
    public void anAnnotatedErrorKeepsItsOtherFields()
    {
        String error = ToolResult.error("refused").put("availableConfigurations", "x").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (RestartTermination.State state : new RestartTermination.State[] {RestartTermination.State.CONFIRMED,
            RestartTermination.State.UNCONFIRMED})
        {
            String notLaunched = RestartTermination.notLaunched(error, state, "Cfg"); //$NON-NLS-1$
            assertNotLaunched(state, notLaunched, "Cfg"); //$NON-NLS-1$
            assertTrue(notLaunched, JsonParser.parseString(notLaunched).getAsJsonObject().get(ToolResult.KEY_ERROR)
                .getAsString().startsWith("refused restartIfRunning=true ")); //$NON-NLS-1$
            assertEquals("x", JsonParser.parseString(notLaunched).getAsJsonObject() //$NON-NLS-1$
                .get("availableConfigurations").getAsString()); //$NON-NLS-1$
            assertMayHaveLaunched(state, RestartTermination.mayHaveLaunched(error, state, "Cfg"), "Cfg"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** Exit class: the restart refuses a launch EDT is still starting, after an earlier stop of the same call. */
    @Test(timeout = 60_000)
    public void aStillStartingRefusalAfterAnEarlierStopReportsIt() throws Exception
    {
        ILaunchConfiguration config = mock(ILaunchConfiguration.class);
        when(config.getName()).thenReturn("IRP thin"); //$NON-NLS-1$
        ILaunch starting = mock(ILaunch.class);
        when(starting.getProcesses()).thenReturn(new org.eclipse.debug.core.model.IProcess[0]);
        when(starting.getDebugTargets()).thenReturn(new org.eclipse.debug.core.model.IDebugTarget[0]);
        when(starting.getLaunchConfiguration()).thenReturn(config);
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Job job = new Job("Launching IRP thin") //$NON-NLS-1$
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
            public boolean belongsTo(Object family)
            {
                return config.equals(family);
            }
        };
        job.schedule();
        try
        {
            assertTrue(running.await(5, TimeUnit.SECONDS));
            for (RestartTermination.State state : RestartTermination.State.values())
            {
                AlreadyRunningContext ctx = new AlreadyRunningContext("unused"); //$NON-NLS-1$
                ctx.launchConfiguration = "IRP thin"; //$NON-NLS-1$
                String answer = ClientLaunchSessions.handleExistingClientSession(
                    new ExistingClientSession(starting, null, "debug"), "app", true, terminated(state), ctx); //$NON-NLS-1$ //$NON-NLS-2$
                assertNotNull(answer);
                assertTrue(answer, answer.contains("still starting")); //$NON-NLS-1$
                if (state == RestartTermination.State.NONE)
                {
                    assertPlain(answer);
                }
                else
                {
                    assertNotLaunched(state, answer, "IRP thin"); //$NON-NLS-1$
                }
            }
        }
        finally
        {
            release.countDown();
            job.join();
        }
    }

    /** Exit class: the cancel of a starting launch is refused; the cancel itself is an unconfirmed stop. */
    @Test
    public void aRefusedCancelOfAStartingLaunchIsAnUnknownOutcome() throws Exception
    {
        for (RestartTermination.State earlier : RestartTermination.State.values())
        {
            ILaunch foreign = mock(ILaunch.class);
            when(foreign.getProcesses()).thenReturn(new org.eclipse.debug.core.model.IProcess[0]);
            when(foreign.getDebugTargets()).thenReturn(new org.eclipse.debug.core.model.IDebugTarget[0]);
            RestartTermination terminated = terminated(earlier);
            String answer = ClientLaunchSessions.handleExistingClientSession(
                new ExistingClientSession(foreign, null, "debug"), "app-7", true, terminated, //$NON-NLS-1$ //$NON-NLS-2$
                new AlreadyRunningContext("unused")); //$NON-NLS-1$
            assertNotNull(answer);
            assertTrue(answer, answer.contains(StartingClientLaunch.FOREIGN_STARTING_MESSAGE));
            assertEquals(RestartTermination.State.UNCONFIRMED, terminated.state());
            // Without a configuration name the session is named by its application id.
            assertNotLaunched(RestartTermination.State.UNCONFIRMED, answer, "app-7"); //$NON-NLS-1$
            verify(foreign, never()).terminate();
        }
    }

    /** Exit class: the by-name update preflight only reads, so its refusal launched nothing. */
    @Test
    public void aByNamePreflightRefusalAfterAStopLaunchedNothing()
    {
        String project = "NoSuchProject_" + UUID.randomUUID(); //$NON-NLS-1$
        String plain = ClientPreflight.runUpdatePreflight(false, true, project, "app", //$NON-NLS-1$
            RestartTermination.State.NONE, "Cfg"); //$NON-NLS-1$
        assertNotNull(plain);
        assertPlain(plain);
        for (RestartTermination.State state : new RestartTermination.State[] {RestartTermination.State.CONFIRMED,
            RestartTermination.State.UNCONFIRMED})
        {
            String answer = ClientPreflight.runUpdatePreflight(false, true, project, "app", state, "Cfg"); //$NON-NLS-1$ //$NON-NLS-2$
            String reason = JsonParser.parseString(plain).getAsJsonObject().get(ToolResult.KEY_ERROR).getAsString();
            assertTrue(answer, JsonParser.parseString(answer).getAsJsonObject().get(ToolResult.KEY_ERROR)
                .getAsString().startsWith(reason + " ")); //$NON-NLS-1$
            assertNotLaunched(state, answer, "Cfg"); //$NON-NLS-1$
        }
    }

    /** Exit class: the by-application update step only reads, so its refusal launched nothing. */
    @Test
    public void aByApplicationPreflightRefusalAfterAStopLaunchedNothing()
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P"); //$NON-NLS-1$
        when(project.exists()).thenReturn(false);
        ApplicationResolution resolved = new ApplicationResolution();
        resolved.application = mock(IApplication.class);
        resolved.applicationName = "app"; //$NON-NLS-1$
        ApplicationTarget target = new ApplicationTarget(project, "P", "app", mock(IApplicationManager.class), //$NON-NLS-1$ //$NON-NLS-2$
            resolved);
        String plain = ClientPreflight.applicationPreflight(target, null,
            options(terminated(RestartTermination.State.NONE), true), "Cfg"); //$NON-NLS-1$
        assertTrue(plain, plain.contains("Project is not available: P")); //$NON-NLS-1$
        assertPlain(plain);
        for (RestartTermination.State state : new RestartTermination.State[] {RestartTermination.State.CONFIRMED,
            RestartTermination.State.UNCONFIRMED})
        {
            String answer = ClientPreflight.applicationPreflight(target, null, options(terminated(state), true), "Cfg"); //$NON-NLS-1$
            assertTrue(answer, answer.contains("Project is not available: P")); //$NON-NLS-1$
            assertNotLaunched(state, answer, "Cfg"); //$NON-NLS-1$
        }
    }

    private static ILaunchConfiguration launchConfig(String project) throws Exception
    {
        ILaunchConfiguration config = mock(ILaunchConfiguration.class);
        when(config.getName()).thenReturn("Cfg"); //$NON-NLS-1$
        when(config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, "")).thenReturn(project); //$NON-NLS-1$
        when(config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, "")).thenReturn("app"); //$NON-NLS-1$ //$NON-NLS-2$
        return config;
    }

    private static String dispatch(ILaunchConfiguration config, String leaseProject, RestartTermination.State state)
    {
        return NamedClientLaunch.dispatchClient(null, new LaunchJobs.Lease(leaseProject, "app", //$NON-NLS-1$
            () -> LaunchLifecycleUtils.tryLaunchOperation(leaseProject, "app")), config, false, //$NON-NLS-1$
            options(terminated(state), false), false, () -> ToolResult.success().toJson());
    }

    /** Exit class: the delegate EDT was handed failed (job mode, after the lease): EDT may have the launch. */
    @Test(timeout = 120_000)
    public void aDelegateFailureAfterTheHandOverIsAnUnknownOutcome() throws Exception
    {
        for (RestartTermination.State state : RestartTermination.State.values())
        {
            String project = "LaunchRestart_" + UUID.randomUUID(); //$NON-NLS-1$
            ILaunchConfiguration config = launchConfig(project);
            when(config.launch(any(), any())).thenThrow(new CoreException(new Status(IStatus.ERROR, "test", "refused"))); //$NON-NLS-1$ //$NON-NLS-2$
            String answer = dispatch(config, project, state);
            assertTrue(answer, answer.contains("Failed to launch debug session: refused")); //$NON-NLS-1$
            if (state == RestartTermination.State.NONE)
            {
                assertEquals(ToolResult.error("Failed to launch debug session: refused").toJson(), answer); //$NON-NLS-1$
            }
            else
            {
                assertMayHaveLaunched(state, answer, "Cfg"); //$NON-NLS-1$
            }
        }
    }

    /** Exit class: the dispatch refused before EDT had the launch (its target is busy): nothing was launched. */
    @Test(timeout = 120_000)
    public void aDispatchRefusedBeforeTheHandOverLaunchedNothing() throws Exception
    {
        for (RestartTermination.State state : RestartTermination.State.values())
        {
            String busy = "LaunchRestartBusy_" + UUID.randomUUID(); //$NON-NLS-1$
            var lock = LaunchLifecycleUtils.lockFor(busy, "app"); //$NON-NLS-1$
            CountDownLatch held = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread holder = new Thread(() -> {
                assertTrue(lock.tryAcquire(0, null).acquired());
                try
                {
                    held.countDown();
                    release.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                finally
                {
                    lock.unlock();
                }
            });
            holder.start();
            try
            {
                assertTrue(held.await(5, TimeUnit.SECONDS));
                ILaunchConfiguration config = launchConfig(busy);
                // The job's own lease is free; the configuration's target is not.
                String answer = dispatch(config, "LaunchRestartFree_" + UUID.randomUUID(), state); //$NON-NLS-1$
                assertTrue(answer, answer.contains("Failed to launch debug session") //$NON-NLS-1$
                    && answer.contains("launch lock")); //$NON-NLS-1$
                verify(config, never()).launch(any(), any());
                if (state == RestartTermination.State.NONE)
                {
                    assertPlain(answer);
                }
                else
                {
                    assertNotLaunched(state, answer, "Cfg"); //$NON-NLS-1$
                }
            }
            finally
            {
                release.countDown();
                holder.join(5_000);
            }
        }
    }

    /** Exit class: the catch-all; once dispatch began EDT may have the launch. */
    @Test
    public void theCatchAllAnswersByTheStageItFailedIn()
    {
        RuntimeException failure = new IllegalStateException("boom"); //$NON-NLS-1$
        String plain = ToolResult.error("Unexpected error: " //$NON-NLS-1$
            + com.ditrix.edt.mcp.server.utils.PlatformFailures.describe(failure)).toJson();
        for (boolean dispatching : new boolean[] {false, true})
        {
            assertEquals(plain, NamedClientLaunch.unexpected(failure, dispatching,
                options(terminated(RestartTermination.State.NONE), false), "Cfg")); //$NON-NLS-1$
            for (RestartTermination.State state : new RestartTermination.State[] {RestartTermination.State.CONFIRMED,
                RestartTermination.State.UNCONFIRMED})
            {
                String answer = NamedClientLaunch.unexpected(failure, dispatching, options(terminated(state), false),
                    "Cfg"); //$NON-NLS-1$
                if (dispatching)
                {
                    assertMayHaveLaunched(state, answer, "Cfg"); //$NON-NLS-1$
                }
                else
                {
                    assertNotLaunched(state, answer, "Cfg"); //$NON-NLS-1$
                }
            }
        }
    }
}
