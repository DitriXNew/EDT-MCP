/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PreLaunchResult;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Mock-driven tests for {@link LaunchPreparation#prepareForFreshLaunch}.
 * A {@code null} updateScope means the full "all" scope (the configuration plus
 * its dependent extensions) — the same default the production call sites use.
 *
 * <p>Covers the auto-chain's behaviour against live launches whose
 * {@code applicationId} does not match the one being prepared — specifically
 * stale Attach launches, which carry a synthetic {@code "attach:<name>"} id
 * that can never equal a runtime client's real application UUID. Before the
 * fix, such launches were silently skipped, leaving the system in a state
 * where the next {@code workingCopy.launch()} would hang on a locked IB.
 */
public class LaunchLifecycleUtilsPrepareTest
{
    private static final String PROJECT_NAME = "MyProject";
    private static final String RUNTIME_APP_ID = "real-app-uuid";

    private Field plugin;
    private Object previousPlugin;
    private Activator activator;
    private IDerivedDataManager derivedData;
    private IDtProject dtProject;
    private IV8ProjectManager v8Projects;

    @Before
    public void shrinkTimings() throws Exception
    {
        plugin = Activator.class.getDeclaredField("plugin");
        plugin.setAccessible(true);
        previousPlugin = plugin.get(null);
        activator = mock(Activator.class);
        plugin.set(null, activator);
        IDtProjectManager projects = mock(IDtProjectManager.class);
        IDerivedDataManagerProvider provider = mock(IDerivedDataManagerProvider.class);
        dtProject = mock(IDtProject.class);
        derivedData = mock(IDerivedDataManager.class);
        v8Projects = mock(IV8ProjectManager.class);
        when(activator.getDtProjectManager()).thenReturn(projects);
        when(activator.getDerivedDataManagerProvider()).thenReturn(provider);
        when(activator.getV8ProjectManager()).thenReturn(v8Projects);
        when(v8Projects.getProject(dtProject)).thenReturn(mock(IConfigurationProject.class));
        when(projects.getDtProject(any(IProject.class))).thenReturn(dtProject);
        when(provider.get(dtProject)).thenReturn(derivedData);
        when(derivedData.waitAllComputations(anyLong())).thenReturn(true);
        // The up-to-date app manager reads UPDATED; without shrinking, the new
        // settle-before-decide window (default 5s) would make each terminate test
        // sleep needlessly. 20ms settle keeps these terminate-phase tests fast.
        LaunchSyncStates.setSyncTimingsForTest(20L, 200L, 5L);
        // The change gate is static state shared with every other test in the JVM: start from
        // the production bindings and an empty dirty map, so a verdict left behind by another
        // class cannot decide this class's phases.
        PreLaunchChangeTracker.resetForTest();
        PreLaunchChangeTracker.setDiskSyncForTest(project -> true);
        PreLaunchChangeTracker.setFingerprinterForTest(project -> "initial");
    }

    @After
    public void restoreTimings() throws Exception
    {
        plugin.set(null, previousPlugin);
        LaunchSyncStates.resetSyncTimingsForTest();
        // The change gate is static state shared with every other test in the JVM: restore the
        // production fingerprinter/store/disk-sync and drop the dirty map, or a scope this class
        // prepared would decide another class's verdict.
        PreLaunchChangeTracker.resetForTest();
        BuildUtils.forgetExportWaits();
    }

    private static IProject mockOpenProject()
    {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn(PROJECT_NAME);
        return project;
    }

    /**
     * Wires the given mock launch so {@code isTerminated()} flips to true the
     * moment {@code terminate()} is invoked — required for
     * {@link LaunchTermination#terminateAndWait} to observe success without
     * spinning until the polling timeout.
     */
    private static AtomicBoolean wireSelfTerminating(ILaunch launch) throws Exception
    {
        AtomicBoolean terminated = new AtomicBoolean(false);
        when(launch.isTerminated()).thenAnswer(inv -> terminated.get());
        doAnswer(inv -> {
            terminated.set(true);
            return null;
        }).when(launch).terminate();
        return terminated;
    }

    private static ILaunchConfiguration mockAttachConfig(String name, String projectName)
            throws Exception
    {
        ILaunchConfigurationType type = mock(ILaunchConfigurationType.class);
        when(type.getIdentifier()).thenReturn(LaunchConfigUtils.TYPE_LOCAL_RUNTIME);

        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getType()).thenReturn(type);
        when(cfg.getName()).thenReturn(name);
        when(cfg.getAttribute(eq(LaunchConfigUtils.ATTR_PROJECT_NAME), anyString()))
            .thenReturn(projectName);
        when(cfg.getAttribute(eq(LaunchConfigUtils.ATTR_APPLICATION_ID), nullable(String.class)))
            .thenReturn(null);
        return cfg;
    }

    private static ILaunchConfiguration mockRuntimeConfig(String name, String projectName,
            String applicationId) throws Exception
    {
        ILaunchConfigurationType type = mock(ILaunchConfigurationType.class);
        when(type.getIdentifier()).thenReturn(LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID);

        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getType()).thenReturn(type);
        when(cfg.getName()).thenReturn(name);
        when(cfg.getAttribute(eq(LaunchConfigUtils.ATTR_PROJECT_NAME), anyString()))
            .thenReturn(projectName);
        when(cfg.getAttribute(eq(LaunchConfigUtils.ATTR_APPLICATION_ID), nullable(String.class)))
            .thenReturn(applicationId);
        return cfg;
    }

    /**
     * Stubs {@code appManager} so that {@link LaunchApplicationUpdate#updateApplicationIfNeeded}
     * short-circuits as a no-op (state already UPDATED). Lets the test focus on
     * the terminate phase without dragging in the update mock surface.
     */
    private static IApplicationManager mockUpToDateAppManager() throws Exception
    {
        IApplication app = mock(IApplication.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplication(any(IProject.class), eq(RUNTIME_APP_ID)))
            .thenReturn(Optional.of(app));
        when(mgr.getUpdateState(app)).thenReturn(ApplicationUpdateState.UPDATED);
        return mgr;
    }

    @Test
    public void testStaleAttachOnSameProjectIsSwept() throws Exception
    {
        // The user's scenario: a previous debug session left an attach launch
        // hanging around. Its applicationId is the synthetic "attach:<name>",
        // which never equals the runtime client's real UUID. Before the fix
        // this launch was silently skipped — and the next workingCopy.launch()
        // would block on the locked IB. After the fix it must be disconnected.
        ILaunchConfiguration attachCfg = mockAttachConfig(
            "Процесс отладки 1С", PROJECT_NAME);
        ILaunch attachLaunch = mock(ILaunch.class);
        when(attachLaunch.getLaunchConfiguration()).thenReturn(attachCfg);
        wireSelfTerminating(attachLaunch);

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[] { attachLaunch });

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2, null);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertEquals("stale attach must be counted as swept",
            1, result.getTerminatedCount());
        verify(attachLaunch, atLeastOnce()).terminate();
    }

    @Test
    public void testOwnedAttachIsProtected() throws Exception
    {
        // If the lingering attach launch is owned by another MCP tool
        // (registered via registerOwnedLaunch), the auto-chain must refuse to
        // disconnect it — symmetric with the existing protection for owned
        // runtime launches — so concurrent MCP calls don't sabotage each other.
        ILaunchConfiguration attachCfg = mockAttachConfig(
            "Owned Debug Session", PROJECT_NAME);
        ILaunch attachLaunch = mock(ILaunch.class);
        when(attachLaunch.getLaunchConfiguration()).thenReturn(attachCfg);
        // Belt-and-suspenders: even though the implementation must check
        // OWNED_LAUNCHES *before* terminateAndWait (and verify(never).terminate
        // below proves we did), wire self-termination so a future refactor that
        // reorders the checks fails loudly with verify() instead of hanging the
        // suite for `timeoutSeconds` per iteration.
        wireSelfTerminating(attachLaunch);

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[] { attachLaunch });

        try
        {
            OwnedLaunches.registerOwnedLaunch(attachLaunch);

            PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
                launchManager, mockOpenProject(), RUNTIME_APP_ID,
                mockUpToDateAppManager(), 2, null);

            assertFalse("owned attach must block the chain", result.isOk());
            assertTrue("error must mention the owning launch by name",
                result.getError() != null
                    && result.getError().contains("Owned Debug Session"));
            verify(attachLaunch, never()).terminate();
        }
        finally
        {
            OwnedLaunches.unregisterOwnedLaunch(attachLaunch);
        }
    }

    @Test
    public void testRuntimeLaunchWithMatchingAppIdStillTerminated() throws Exception
    {
        // Guard against regressions in the original per-applicationId terminate
        // pass: a live runtime launch on the same (project, applicationId) must
        // still be terminated even after we add the attach-sweep second pass.
        ILaunchConfiguration runtimeCfg = mockRuntimeConfig(
            "MyApp.RuntimeClient", PROJECT_NAME, RUNTIME_APP_ID);
        ILaunch runtimeLaunch = mock(ILaunch.class);
        when(runtimeLaunch.getLaunchConfiguration()).thenReturn(runtimeCfg);
        wireSelfTerminating(runtimeLaunch);

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[] { runtimeLaunch });

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2, null);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertEquals(1, result.getTerminatedCount());
        verify(runtimeLaunch, atLeastOnce()).terminate();
    }

    /** What a base project change of {@code project} would be told right now: the publication in flight, or null. */
    private static String publishingNow(String project)
    {
        try (PublicationAdmission.Reservation probe =
            PublicationAdmission.shared().reserve(List.of(project), "probe"))
        {
            return probe.acquired() ? null : probe.publishing();
        }
    }

    @Test
    public void testChainIsRefusedWhileABaseProjectChangeHoldsTheProjectBeforeAnythingIsTerminated()
        throws Exception
    {
        // The chain ends in a database update, so it must not start under a base project change: refused
        // before a single live launch is looked at, let alone terminated.
        ILaunchConfiguration runtimeCfg = mockRuntimeConfig(
            "MyApp.RuntimeClient", PROJECT_NAME, RUNTIME_APP_ID);
        ILaunch runtimeLaunch = mock(ILaunch.class);
        when(runtimeLaunch.getLaunchConfiguration()).thenReturn(runtimeCfg);
        wireSelfTerminating(runtimeLaunch);
        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[] { runtimeLaunch });
        IApplicationManager appManager = mockUpToDateAppManager();

        try (PublicationAdmission.Reservation change = PublicationAdmission.shared()
            .reserve(List.of("SomeExtension", PROJECT_NAME), "set_extension_base_project for 'SomeExtension'"))
        {
            assertTrue(change.acquired());
            PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
                launchManager, mockOpenProject(), RUNTIME_APP_ID, appManager, 2, null);

            assertFalse("the chain must be refused under a base project change", result.isOk());
            assertTrue(result.getError(), result.getError().contains("base project change is in progress"));
            assertTrue(result.getError(),
                result.getError().contains("set_extension_base_project for 'SomeExtension'"));
            assertTrue(result.getError(), result.getError().contains("Nothing was terminated"));
            assertEquals(0, result.getTerminatedCount());
        }
        verify(runtimeLaunch, never()).terminate();
        verify(launchManager, never()).getLaunches();
        verify(appManager, never()).getUpdateState(any());
        assertFalse("the refusal gives the infobase lock back",
            LaunchLifecycleUtils.lockFor(PROJECT_NAME, RUNTIME_APP_ID).isHeldByCurrentThread());
        assertEquals("a refused chain holds nothing", null, publishingNow(PROJECT_NAME));

        // the change is over: the same chain runs
        PreLaunchResult after = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, appManager, 2, null);
        assertTrue("auto-chain must succeed: " + after.getError(), after.isOk());
    }

    @Test
    public void testChainHoldsItsAdmissionFromItsFirstStepUntilItReturns() throws Exception
    {
        // A base project change must be refused for as long as the chain runs: from before its first side
        // effect (the terminate pass) to the end of the database update.
        String[] atTerminate = new String[1];
        String[] atUpdateState = new String[1];
        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenAnswer(invocation -> {
            if (atTerminate[0] == null)
            {
                atTerminate[0] = String.valueOf(publishingNow(PROJECT_NAME));
            }
            return new ILaunch[0];
        });
        IApplication app = mock(IApplication.class);
        IApplicationManager appManager = mock(IApplicationManager.class);
        when(appManager.getApplication(any(IProject.class), eq(RUNTIME_APP_ID))).thenReturn(Optional.of(app));
        when(appManager.getUpdateState(app)).thenAnswer(invocation -> {
            atUpdateState[0] = String.valueOf(publishingNow(PROJECT_NAME));
            return ApplicationUpdateState.UPDATED;
        });

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, appManager, 2, null);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertTrue("admitted before the terminate pass: " + atTerminate[0],
            atTerminate[0] != null && atTerminate[0].contains(RUNTIME_APP_ID));
        assertTrue("still admitted when the update state is read: " + atUpdateState[0],
            atUpdateState[0] != null && atUpdateState[0].contains(RUNTIME_APP_ID));
        assertEquals("released when the chain has returned", null, publishingNow(PROJECT_NAME));
    }

    @Test
    public void testUnknownUpdateScopeFailsFastBeforeTerminating() throws Exception
    {
        // A typo'd extension name in updateScope must be a HARD
        // ERROR raised BEFORE any live launch is terminated — a stale-green guard
        // must not cost the user a running client. Headless, no extension
        // projects are discoverable, so the requested name is guaranteed unknown.
        ILaunchConfiguration runtimeCfg = mockRuntimeConfig(
            "MyApp.RuntimeClient", PROJECT_NAME, RUNTIME_APP_ID);
        ILaunch runtimeLaunch = mock(ILaunch.class);
        when(runtimeLaunch.getLaunchConfiguration()).thenReturn(runtimeCfg);
        wireSelfTerminating(runtimeLaunch);

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[] { runtimeLaunch });

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2,
            "extension:NoSuchExtension");

        assertFalse("an unknown extension name must fail the chain", result.isOk());
        assertTrue("error must name the unknown extension",
            result.getError() != null && result.getError().contains("NoSuchExtension"));
        verify(runtimeLaunch, never()).terminate();
    }

    @Test
    public void testSettleWindowAlwaysKeptAfterRecompute() throws Exception
    {
        // The post-recompute settle window is UNCONDITIONAL: the lagging
        // UPDATE_STATE_CHANGED push it exists for is emitted by the
        // applications-layer infobase-sync checker AFTER the recompute drain, so
        // no during-drain observation can prove it will not come. Even with no
        // update event delivered at all, the state must be re-polled beyond the
        // single cheap entry read before "no update needed" is trusted.
        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[0]);

        IApplication app = mock(IApplication.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplication(any(IProject.class), eq(RUNTIME_APP_ID)))
            .thenReturn(Optional.of(app));
        when(mgr.getUpdateState(app)).thenReturn(ApplicationUpdateState.UPDATED);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mgr, 2, null);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        verify(mgr, atLeast(2)).getUpdateState(app);
    }

    @Test
    public void testRuntimePlusAttachSweepCountedTogether() throws Exception
    {
        // Both passes should fire and the counter should reflect both — useful
        // signal in the pre-launch summary that something non-trivial was
        // cleaned up before the new spawn.
        ILaunchConfiguration runtimeCfg = mockRuntimeConfig(
            "MyApp.RuntimeClient", PROJECT_NAME, RUNTIME_APP_ID);
        ILaunch runtimeLaunch = mock(ILaunch.class);
        when(runtimeLaunch.getLaunchConfiguration()).thenReturn(runtimeCfg);
        wireSelfTerminating(runtimeLaunch);

        ILaunchConfiguration attachCfg = mockAttachConfig(
            "Process Debug 1С", PROJECT_NAME);
        ILaunch attachLaunch = mock(ILaunch.class);
        when(attachLaunch.getLaunchConfiguration()).thenReturn(attachCfg);
        wireSelfTerminating(attachLaunch);

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches())
            .thenReturn(new ILaunch[] { runtimeLaunch, attachLaunch });

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2, null);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertEquals("both runtime and attach must be counted",
            2, result.getTerminatedCount());
        verify(runtimeLaunch, atLeastOnce()).terminate();
        verify(attachLaunch, atLeastOnce()).terminate();
    }

    // ============ server-application update deferred to the launch delegate ============

    /** A standalone-server application id — the literal {@code ServerApplication.} prefix. */
    private static final String SERVER_APP_ID = "ServerApplication.MyServer";

    @Test
    public void testServerApplicationSkipsProgrammaticUpdate() throws Exception
    {
        // For a ServerApplication.* id the auto-chain must NOT run
        // the programmatic DB update — IApplicationManager.update on a standalone-server
        // application starts the server in RUN mode and caches a designer-agent
        // connection whose teardown wedges the launch delegate's debug restart. The
        // chain still succeeds (ok=true) so the caller proceeds to workingCopy.launch,
        // where the armed update confirmer covers the delegate's coordinated update
        // dialog — but the application manager must never be touched.
        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[0]);
        IApplicationManager mgr = mock(IApplicationManager.class);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), SERVER_APP_ID, mgr, 2, null);

        assertTrue("auto-chain must succeed for a server application: " + result.getError(),
            result.isOk());
        verify(mgr, never()).update(any(), any(), any(), any());
        verify(mgr, never()).getUpdateState(any());
        verify(mgr, never()).getApplication(any(IProject.class), anyString());
    }

    @Test
    public void testServerApplicationStillSweepsStaleLaunches() throws Exception
    {
        // The server-application gate skips ONLY the update step: the terminate-stale pass (which does
        // not open infobase connections) must still sweep a live launch carrying the
        // same ServerApplication.* id, and the counter must reflect it — while the
        // update itself stays deferred to the launch delegate.
        ILaunchConfiguration runtimeCfg = mockRuntimeConfig(
            "MyServer.ThinClient", PROJECT_NAME, SERVER_APP_ID);
        ILaunch runtimeLaunch = mock(ILaunch.class);
        when(runtimeLaunch.getLaunchConfiguration()).thenReturn(runtimeCfg);
        wireSelfTerminating(runtimeLaunch);

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[] { runtimeLaunch });
        IApplicationManager mgr = mock(IApplicationManager.class);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), SERVER_APP_ID, mgr, 2, null);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertEquals("the stale launch must still be swept", 1, result.getTerminatedCount());
        verify(runtimeLaunch, atLeastOnce()).terminate();
        verify(mgr, never()).update(any(), any(), any(), any());
    }

    // ============ #357 — the published phase must describe what is running NOW ============

    @Test
    public void testEachStageIsPublishedOnEntryNotAfterItFinished() throws Exception
    {
        // #357: the phase a Pending reports is the only thing a polling caller can act on, and it
        // was fiction — stamped "recompute" before the whole chain and "db-update" only AFTER the
        // chain had already returned. So every Pending said "recompute" whatever the server was
        // doing, and "db-update" was reachable only when there was nothing left to wait for.
        //
        // Order alone would not catch a label written on EXIT (the sequence is the same), so the
        // update mock records what the phase said WHILE the update was running.
        List<String> stages = new ArrayList<>();
        AtomicReference<String> phaseDuringUpdate = new AtomicReference<>();

        IApplication app = mock(IApplication.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplication(any(IProject.class), eq(RUNTIME_APP_ID)))
            .thenReturn(Optional.of(app));
        when(mgr.getUpdateState(app)).thenAnswer(inv -> {
            phaseDuringUpdate.set(stages.isEmpty() ? null : stages.get(stages.size() - 1));
            return ApplicationUpdateState.UPDATED;
        });

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[0]);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mgr, 2, null,
            ExternalInfobaseChangesPolicy.DEFAULT, stages::add);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertEquals("every stage must be published, in the order it runs",
            Arrays.asList(LaunchLifecycleUtils.PHASE_TERMINATE,
                LaunchLifecycleUtils.PHASE_CHECK_CHANGES, LaunchLifecycleUtils.PHASE_SETTLE,
                LaunchLifecycleUtils.PHASE_DB_UPDATE),
            stages);
        assertEquals("the db-update label must be published BEFORE the update runs, not after it "
            + "finished — a caller told 'recompute' while the infobase is being written is being "
            + "pointed at the wrong stage",
            LaunchLifecycleUtils.PHASE_DB_UPDATE, phaseDuringUpdate.get());
    }

    // ============ #310 — "recompute" must not be announced before the gate decides ============

    /**
     * Wires the change gate so the scope reads as CHANGED, recording the phase that was live at
     * the moment the gate asked for the project's fingerprint — i.e. while the decision was
     * still being made.
     */
    private void wireGate(String currentFingerprint, String preparedFingerprint,
            List<String> stages, AtomicReference<String> phaseDuringDetection)
    {
        PreLaunchChangeTracker.setDiskSyncForTest(project -> true);
        PreLaunchChangeTracker.setStoreForTest(new PreLaunchChangeTracker.FingerprintStore() {
            @Override
            public String load(IProject project)
            {
                return preparedFingerprint;
            }

            @Override
            public void save(IProject project, String fingerprint)
            {
                // The prepared marker is not what these tests assert.
            }

            @Override
            public void clear(IProject project)
            {
                // The prepared marker is not what these tests assert.
            }
        });
        PreLaunchChangeTracker.setFingerprinterForTest(project -> {
            phaseDuringDetection.set(stages.isEmpty() ? null : stages.get(stages.size() - 1));
            return currentFingerprint;
        });
    }

    @Test
    public void testChangeGateRunsUnderItsOwnPhaseNotUnderRecompute() throws Exception
    {
        // #310: "recompute" was published BEFORE the gate had decided anything, so the first
        // Pending of every preparation announced a full rebuild - including the preparations
        // that went on to skip it. Order alone would not catch that (the sequence still ends in
        // a recompute here), so the fingerprinter - which the gate calls while deciding -
        // records what the phase said AT THAT MOMENT.
        List<String> stages = new ArrayList<>();
        AtomicReference<String> phaseDuringDetection = new AtomicReference<>();
        wireGate("fp-now", null, stages, phaseDuringDetection); // never prepared -> changed

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[0]);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2, null,
            ExternalInfobaseChangesPolicy.DEFAULT, stages::add);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertEquals("a changed configuration drains the platform's incremental contexts after the gate",
            Arrays.asList(LaunchLifecycleUtils.PHASE_TERMINATE,
                LaunchLifecycleUtils.PHASE_CHECK_CHANGES, LaunchLifecycleUtils.PHASE_SETTLE,
                LaunchLifecycleUtils.PHASE_DB_UPDATE),
            stages);
        assertEquals("while the gate is still deciding, the phase must name the gate - a caller "
            + "told 'recompute' there is being promised work that may never run",
            LaunchLifecycleUtils.PHASE_CHECK_CHANGES, phaseDuringDetection.get());
    }

    @Test
    public void testUnchangedScopeNeverPublishesRecompute() throws Exception
    {
        // The reporter's case: nothing changed, the gate skips the recompute entirely (#377) -
        // and the label still said "recompute", which is what made a skipped rebuild look like a
        // permanent one. An unchanged scope must never publish that label at all.
        List<String> stages = new ArrayList<>();
        AtomicReference<String> phaseDuringDetection = new AtomicReference<>();
        wireGate("fp-same", "fp-same", stages, phaseDuringDetection); // prepared at this content

        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[0]);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2, null,
            ExternalInfobaseChangesPolicy.DEFAULT, stages::add);

        assertTrue("auto-chain must succeed: " + result.getError(), result.isOk());
        assertFalse("a preparation that recomputes nothing must never publish 'recompute': "
            + stages, stages.contains(LaunchLifecycleUtils.PHASE_RECOMPUTE));
        assertEquals("the unchanged scope gets the gate and then the cheap drain",
            Arrays.asList(LaunchLifecycleUtils.PHASE_TERMINATE,
                LaunchLifecycleUtils.PHASE_CHECK_CHANGES, LaunchLifecycleUtils.PHASE_SETTLE,
                LaunchLifecycleUtils.PHASE_DB_UPDATE),
            stages);
        assertEquals("the gate must still run under its own phase",
            LaunchLifecycleUtils.PHASE_CHECK_CHANGES, phaseDuringDetection.get());
    }

    @Test
    public void testPhaseSinkIsOptionalForCallersThatDoNotReportProgress() throws Exception
    {
        // The 7-argument overload (launch and friends) must keep working unchanged.
        ILaunchManager launchManager = mock(ILaunchManager.class);
        when(launchManager.getLaunches()).thenReturn(new ILaunch[0]);

        PreLaunchResult result = LaunchPreparation.prepareForFreshLaunch(
            launchManager, mockOpenProject(), RUNTIME_APP_ID, mockUpToDateAppManager(), 2, null);

        assertTrue("a caller without a phase sink must still succeed: " + result.getError(),
            result.isOk());
    }

    @Test
    public void testOneChangedModuleOnlyDrainsExistingContexts() throws Exception
    {
        wireGate("after-module-edit", "before-module-edit", new ArrayList<>(), new AtomicReference<>());
        IApplicationManager applications = mockUpToDateAppManager();

        PreLaunchResult result = prepare(applications);

        assertTrue(result.getError(), result.isOk());
        verify(derivedData).waitAllComputations(anyLong());
        // EDT already queued the changed module: no recompute/update call may expand that scope.
        verifyNoMoreInteractions(derivedData);
        verify(applications, never()).update(any(), any(), any(), any());
    }

    @Test
    public void testDirtyExtensionStillRecomputesBeforeDraining() throws Exception
    {
        wireGate("edited-extension", "old-extension", new ArrayList<>(), new AtomicReference<>());
        when(v8Projects.getProject(dtProject)).thenReturn(mock(IExtensionProject.class));
        List<String> phases = new ArrayList<>();
        LaunchBuildPreparation.recomputeAndSettleIfDirty(Arrays.asList(mockOpenProject()), phases::add);

        org.mockito.InOrder order = inOrder(derivedData);
        order.verify(derivedData).recomputeAll();
        order.verify(derivedData).waitAllComputations(anyLong());
        order.verifyNoMoreInteractions();
        assertEquals(Arrays.asList(LaunchLifecycleUtils.PHASE_RECOMPUTE,
            LaunchLifecycleUtils.PHASE_SETTLE), phases);
    }

    @Test
    public void testUnchangedExtensionSkipsRecompute() throws Exception
    {
        wireGate("same", "same", new ArrayList<>(), new AtomicReference<>());
        when(v8Projects.getProject(dtProject)).thenReturn(mock(IExtensionProject.class));

        assertTrue(prepare(mockUpToDateAppManager()).isOk());

        verify(derivedData).waitAllComputations(anyLong());
        verifyNoMoreInteractions(derivedData);
    }

    @Test
    public void testTimedOutDerivedDataBlocksUpdateAndDoesNotCertifyContent() throws Exception
    {
        wireGate("edited", "old", new ArrayList<>(), new AtomicReference<>());
        RecordingFingerprintStore prepared = new RecordingFingerprintStore();
        PreLaunchChangeTracker.setStoreForTest(prepared);
        when(derivedData.waitAllComputations(anyLong())).thenReturn(false);
        IApplicationManager applications = mockUpToDateAppManager();

        PreLaunchResult result = prepare(applications);

        assertFalse(result.isOk());
        assertTrue(result.getError().contains(PROJECT_NAME));
        assertTrue(result.getError().contains("Wait for EDT"));
        verify(applications, never()).getApplication(any(), anyString());
        assertEquals("a timed-out preparation must not save a prepared marker", 0, prepared.saves);
    }

    @Test
    public void testInterruptedDerivedDataBlocksUpdateAndRestoresInterrupt() throws Exception
    {
        // The platform wait runs on a worker: the caller is interrupted while that worker is still held.
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(derivedData.waitAllComputations(anyLong())).thenAnswer(call -> {
            entered.countDown();
            release.await(30, TimeUnit.SECONDS);
            return true;
        });
        IApplicationManager applications = mockUpToDateAppManager();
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
            assertFalse(prepare(applications).isOk());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals("refused while the platform call was still in", 1L, release.getCount()); //$NON-NLS-1$
            verify(applications, never()).getApplication(any(), anyString());
        }
        finally
        {
            release.countDown();
            Thread.interrupted(); // before the join, which would throw on the kept flag
            interrupter.join(TimeUnit.SECONDS.toMillis(30));
        }
    }

    @Test
    public void testDerivedDataWaitInterruptedOnTheWorkerBlocksUpdate() throws Exception
    {
        // The platform call is interrupted on the worker, not the caller: "could not be waited for", never COMPUTED.
        when(derivedData.waitAllComputations(anyLong())).thenThrow(new InterruptedException());
        IApplicationManager applications = mockUpToDateAppManager();

        assertFalse(prepare(applications).isOk());

        assertFalse("the caller was not interrupted", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        verify(applications, never()).getApplication(any(), anyString());
    }

    @Test
    public void testMissingDerivedDataServiceBlocksUpdate() throws Exception
    {
        when(activator.getDerivedDataManagerProvider()).thenReturn(null);
        IApplicationManager applications = mockUpToDateAppManager();

        assertFalse(prepare(applications).isOk());

        verify(applications, never()).getApplication(any(), anyString());
    }

    @Test
    public void testExtensionRecomputeFailureBlocksUpdate() throws Exception
    {
        wireGate("edited", "old", new ArrayList<>(), new AtomicReference<>());
        when(v8Projects.getProject(dtProject)).thenReturn(mock(IExtensionProject.class));
        doThrow(new IllegalStateException("recompute unavailable")).when(derivedData).recomputeAll();
        IApplicationManager applications = mockUpToDateAppManager();

        assertFalse(prepare(applications).isOk());

        verify(applications, never()).getApplication(any(), anyString());
    }

    @Test
    public void testUnknownProjectKindCannotBypassExtensionFreshness() throws Exception
    {
        when(v8Projects.getProject(dtProject)).thenReturn(null);
        IApplicationManager applications = mockUpToDateAppManager();

        assertFalse(prepare(applications).isOk());

        verify(applications, never()).getApplication(any(), anyString());
        verifyNoMoreInteractions(derivedData);
    }

    @Test
    public void testSuccessfulDrainAndUpdateCertifiesTheSnapshot() throws Exception
    {
        wireGate("edited", "old", new ArrayList<>(), new AtomicReference<>());
        RecordingFingerprintStore prepared = new RecordingFingerprintStore();
        PreLaunchChangeTracker.setStoreForTest(prepared);

        assertTrue(prepare(mockUpToDateAppManager()).isOk());

        assertEquals(1, prepared.saves);
        assertEquals("edited", prepared.fingerprint);
    }

    @Test
    public void testFailedDiskRefreshCannotPrepareTheOldModel() throws Exception
    {
        wireGate("same", "same", new ArrayList<>(), new AtomicReference<>());
        PreLaunchChangeTracker.setDiskSyncForTest(project -> false);
        IApplicationManager applications = mockUpToDateAppManager();

        assertFalse(prepare(applications).isOk());

        verify(applications, never()).getApplication(any(), anyString());
        verifyNoMoreInteractions(derivedData);
    }

    @Test
    public void testUnreadableSourcesCannotPrepareTheOldModel() throws Exception
    {
        wireGate(null, "old", new ArrayList<>(), new AtomicReference<>());
        IApplicationManager applications = mockUpToDateAppManager();

        assertFalse(prepare(applications).isOk());

        verify(applications, never()).getApplication(any(), anyString());
        verifyNoMoreInteractions(derivedData);
    }

    @Test
    public void testMixedScopeRecomputesOnlyTheChangedExtension() throws Exception
    {
        wireGate("edited", "old", new ArrayList<>(), new AtomicReference<>());
        IProject configuration = mockOpenProject();
        IProject extension = mockOpenProject();
        when(extension.getName()).thenReturn("Tests");
        IDtProject extensionDtProject = mock(IDtProject.class);
        IDerivedDataManager extensionData = mock(IDerivedDataManager.class);
        when(activator.getDtProjectManager().getDtProject(extension)).thenReturn(extensionDtProject);
        when(activator.getDerivedDataManagerProvider().get(extensionDtProject)).thenReturn(extensionData);
        when(v8Projects.getProject(extensionDtProject)).thenReturn(mock(IExtensionProject.class));
        when(extensionData.waitAllComputations(anyLong())).thenReturn(true);

        LaunchBuildPreparation.recomputeAndSettleIfDirty(Arrays.asList(configuration, extension));

        org.mockito.InOrder order = inOrder(extensionData, derivedData);
        order.verify(extensionData).recomputeAll();
        order.verify(derivedData).waitAllComputations(anyLong());
        order.verify(extensionData).waitAllComputations(anyLong());
        order.verifyNoMoreInteractions();
    }

    private PreLaunchResult prepare(IApplicationManager applications)
    {
        ILaunchManager launches = mock(ILaunchManager.class);
        when(launches.getLaunches()).thenReturn(new ILaunch[0]);
        return LaunchPreparation.prepareForFreshLaunch(launches, mockOpenProject(),
            RUNTIME_APP_ID, applications, 2, "configuration");
    }

    private static final class RecordingFingerprintStore implements PreLaunchChangeTracker.FingerprintStore
    {
        private String fingerprint = "old";
        private int saves;

        @Override
        public String load(IProject project)
        {
            return fingerprint;
        }

        @Override
        public void save(IProject project, String value)
        {
            fingerprint = value;
            saves++;
        }

        @Override
        public void clear(IProject project)
        {
            fingerprint = null;
        }
    }
}
