/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.OwnedLaunches;
import com.ditrix.edt.mcp.server.utils.LaunchSessionLookup;
import com.ditrix.edt.mcp.server.utils.LaunchAttribution;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DebugSessionRegistry;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PreLaunchResult;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.CallState;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitJobSubmission.JobExecution;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitPreparation.PrepRequest;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/** Fresh debug sessions and their report directories. */
final class YaxunitDebugLaunch
{
    private YaxunitDebugLaunch() { }

    /** Per-launch counter for the unique debug-mode report directory name. */
    private static final AtomicLong DEBUG_LAUNCH_COUNTER = new AtomicLong(0);

    /** The YAXUnit parameters file inside a debug run's report directory. */
    private static final String PARAMS_FILE_NAME = "xUnitParams.json"; //$NON-NLS-1$

    /**
     * With {@code debug=true}, spawns the test run in DEBUG mode so
     * breakpoints fire, then returns a Markdown launch handle immediately. Unlike
     * the polling path it does NOT wait for {@code junit.xml}; the caller is
     * expected to call {@code wait_for_break} next. The report is still written to
     * {@code reportDir} once the run finishes.
     *
     * <p>The debug path ignores {@code timeout} for POLLING (there is nothing to poll — it
     * hands back a launch handle), but it still shares the call's deadline: the pre-launch
     * preparation it waits on is the same one, and a wait that outlives the transport is no
     * more useful here than on the polling path.
     */
    static String launchDebugMode(ILaunchConfiguration matchingConfig, IProject project, // NOSONAR the request IS the parameter object; the rest are the RESOLVED context, which the request deliberately does not carry
            String projectName, String applicationId, IApplicationManager appManager,
            ILaunchManager launchManager, RunRequest req, long deadlineMs, CallState state,
            JobExecution execution)
        throws IOException, CoreException
    {
        // Native path separators: YAXUnit builds file:// URIs and breaks on forward slashes on Windows.
        Path reportDir = Paths.get(System.getProperty("java.io.tmpdir"), //$NON-NLS-1$
            "edt-mcp-yaxunit-debug", projectName + "-" + System.currentTimeMillis() //$NON-NLS-1$ //$NON-NLS-2$
                + "-" + DEBUG_LAUNCH_COUNTER.getAndIncrement()); //$NON-NLS-1$
        Files.createDirectories(reportDir);
        Path paramsFile = reportDir.resolve(PARAMS_FILE_NAME);
        Path junitFile = reportDir.resolve(RunYaxunitTestsTool.VAL_JUNIT_XML);
        Files.write(paramsFile,
            YaxunitParameters.buildParamsJson(junitFile.toString(), req).getBytes(StandardCharsets.UTF_8));

        // Suspend listener must be live before the launch starts producing events.
        DebugSessionRegistry.get().ensureListenerRegistered();

        // Phase 2 (debug path): prep runs in a background Job under a 25-second
        // budget, same as the RUN path. The sweep + launch (Phase 3) runs
        // synchronously after prep completes, under the per-key lock.
        PreLaunchResult preLaunch = null;
        if (req.updateBeforeLaunch)
        {
            // The shared preparation job can terminate a client and update the infobase after
            // this worker stops waiting, so cancellation must lose before it is scheduled.
            if (!execution.tryCommit())
            {
                return ToolResult.error("The YAXUnit debug job was cancelled before pre-launch " //$NON-NLS-1$
                    + "preparation started. Start it again if the debug launch is still needed.") //$NON-NLS-1$
                    .toJson();
            }
            final PreLaunchResult[] resultHolder = new PreLaunchResult[1];
            PrepRequest prepReq = new PrepRequest(projectName, launchManager, project,
                applicationId, appManager, req.updateScope, req.externalChanges,
                "YAXUnit debug pre-launch preparation for " + projectName); //$NON-NLS-1$

            String pendingOrError = YaxunitPreparation.awaitPreparedOrPending(prepReq, resultHolder,
                deadlineMs, state);
            if (pendingOrError != null)
            {
                return pendingOrError;
            }
            preLaunch = resultHolder[0];
        }

        state.set(RunYaxunitTestsTool.PHASE_SPAWN);
        LaunchLifecycleUtils.LaunchLock debugSpawnLock =
            LaunchLifecycleUtils.lockFor(projectName, applicationId);
        LaunchLifecycleUtils.Acquisition debugSpawnAcquisition =
            debugSpawnLock.tryAcquire(LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS, null);
        if (!debugSpawnAcquisition.acquired())
        {
            return ToolResult.error(LaunchLifecycleUtils.lockNotAcquiredMessage(
                debugSpawnAcquisition, projectName, applicationId,
                LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS)
                + " No debug launch was started. Wait for that operation to finish and call " //$NON-NLS-1$
                + "run_yaxunit_tests again.").toJson(); //$NON-NLS-1$
        }
        try
        {
            String error = dispatchDebug(matchingConfig, project, applicationId, appManager, req, execution,
                reportDir);
            if (error != null)
            {
                return error;
            }
        }
        finally
        {
            debugSpawnLock.unlock();
        }
        return buildDebugLaunchMarkdown(matchingConfig.getName(), projectName, applicationId,
            reportDir, junitFile, preLaunch);
    }

    private static String dispatchDebug(ILaunchConfiguration matchingConfig, IProject project, String applicationId,
        IApplicationManager appManager, RunRequest req, JobExecution execution, Path reportDir)
        throws CoreException
    {
        Path paramsFile = reportDir.resolve(PARAMS_FILE_NAME);
        // Fresh-run guarantee — PART OF THE updateBeforeLaunch AUTO-CHAIN: with
        // updateBeforeLaunch=true a YAXUnit debug run is ALWAYS a new session —
        // detect and non-interactively terminate any existing live CLIENT session
        // of this application BEFORE workingCopy.launch, so EDT's launch delegate
        // never raises its blocking code-1003 "Debug session already exists"
        // modal. This covers BOTH the ILaunchManager view and EDT's debug target
        // manager (a UI-started "Debug As" session lives ONLY there:
        // prepareForFreshLaunch's sweep keys on getApplicationIdFor and never
        // matches it). The detect is CLIENT-typed-thread-discriminated, so a
        // debug-mode standalone server session is never matched and never
        // terminated. A launch OWNED by another MCP tool (e.g. a concurrent
        // run_yaxunit_tests RUN launch of the same app) is exempt from the sweep —
        // it is managed by its own tool. With updateBeforeLaunch=false the sweep
        // is SKIPPED along with the rest of the auto-chain (the documented legacy
        // delegate behaviour): an existing session is left alone and the
        // delegate's own 1003 check decides — the always-armed race-net matcher
        // below presses the non-destructive keep-button if that modal appears.
        // applicationId here is already the delegate-resolved id
        // (ATTR_APPLICATION_ID else project default — see
        // resolveDefaultApplicationId above) and is stamped onto the working copy
        // below, so it is exactly the key the delegate's 1003 check uses.
        if (YaxunitLaunchPolicy.shouldSweepExistingClientSession(req.updateBeforeLaunch)
            && LaunchSessionLookup.ensureNoExistingClientSession(project, applicationId))
        {
            Log.info("YAXUnit debug: terminated an existing client session before " //$NON-NLS-1$
                + "the fresh debug launch: applicationId=" + applicationId); //$NON-NLS-1$
        }

        ILaunchConfigurationWorkingCopy workingCopy = matchingConfig.getWorkingCopy();
        String startupOption = "RunUnitTests=" + paramsFile.toString(); //$NON-NLS-1$
        workingCopy.setAttribute(LaunchConfigUtils.ATTR_STARTUP_OPTION, startupOption);
        // Stamp the resolved applicationId so the spawned ILaunch carries it:
        // DebugSessionRegistry keys the suspend snapshot by this id and the
        // handle below hands the SAME id to wait_for_break.
        if (applicationId != null && !applicationId.isEmpty())
        {
            workingCopy.setAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, applicationId);
        }
        Log.info("Launching YAXUnit tests in DEBUG mode: config=" + matchingConfig.getName() //$NON-NLS-1$
            + ", startup=" + startupOption); //$NON-NLS-1$
        // Auto-confirm EDT's blocking launch modals for the launch window only:
        // the "Application update" matcher gated on updateBeforeLaunch (auto-
        // pressing it after the caller opted out of the DB update would silently
        // perform the very update they disabled — mirror LaunchTool's
        // gating), PLUS the code-1003 "Debug session already exists" matcher as
        // the unconditional race net behind ensureNoExistingClientSession — if a
        // session slips in (or a terminate times out) between the sweep above and
        // the delegate's check, or the sweep was skipped via
        // updateBeforeLaunch=false, the armed confirmer presses the
        // non-destructive "Keep existing and start new" so an unattended call
        // never hangs on the modal.
        boolean[] armFlags = YaxunitLaunchPolicy.debugPathArmFlags(req.updateBeforeLaunch);
        // Same as the RUN path: gated on the update opt-out, the only armed window around a
        // standalone-server application's delegate-performed update, and ONE bounded read for
        // both names - this one is taken while the launch lock is held, so its cost is paid by
        // every other operation on the infobase.
        LaunchLifecycleUtils.AttributionNames names =
            LaunchAttribution.attributionNames(appManager, project, applicationId);
        YaxunitDialogGuard guard = new YaxunitDialogGuard(req, applicationId, armFlags, names);
        ILaunch spawned;
        try
        {
            // DEBUG launch attaches the debugger and starts code in the client. Interrupting
            // the registry worker cannot recall that hand-off, so commit immediately before
            // launch(). The owner-declared consent capability may later terminate the client,
            // but it cannot roll back infobase changes already made by the tests.
            if (!execution.tryCommit())
            {
                return ToolResult.error("The YAXUnit debug job was cancelled before the " //$NON-NLS-1$
                    + "launch was handed to EDT. Start it again if it is still needed.") //$NON-NLS-1$
                    .toJson();
            }
            spawned = StandaloneServerStateRecovery.launchWithRecovery(workingCopy,
                ILaunchManager.DEBUG_MODE, new NullProgressMonitor());
        }
        catch (CoreException ex)
        {
            Log.error("Failed to launch YAXUnit in debug mode", ex); //$NON-NLS-1$
            // Same as the RUN path: a cancel that aborted the launch is reported with its own
            // cause, not with the delegate's generic message.
            String cancelled = guard.declined();
            return ToolResult.error(cancelled != null ? cancelled
                : "Launch failed: " + PlatformFailures.describe(ex)).toJson(); //$NON-NLS-1$
        }
        finally
        {
            guard.close();
        }
        String declined = guard.declined();
        if (declined != null)
        {
            // Registered only AFTER this check: the owned flag protects a launch from being
            // swept, so marking one we are about to refuse would leave it live and protected
            // if the termination below cannot go through.
            YaxunitLaunchPolicy.terminateQuietly(spawned);
            return ToolResult.error(declined).toJson();
        }
        OwnedLaunches.registerOwnedLaunch(spawned);
        execution.trackLaunch(spawned, reportDir);
        return null;
    }

    /** Markdown launch handle returned by DEBUG mode — readable, with the wait_for_break next step. */
    private static String buildDebugLaunchMarkdown(String configName, String projectName,
            String applicationId, Path reportDir, Path junitFile, PreLaunchResult preLaunch)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("# YAXUnit Debug Launch\n\n"); //$NON-NLS-1$
        sb.append("Debug launch **queued** for `").append(configName).append("`.\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("- **applicationId:** `").append(applicationId == null ? "" : applicationId).append("`\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append("- **projectName:** `").append(projectName).append("`\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("- **reportDir:** `").append(reportDir).append("`\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("- **junitXml:** `").append(junitFile).append("`\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (preLaunch != null && preLaunch.getTerminatedCount() > 0)
        {
            sb.append("- **preLaunch:** ").append(preLaunch.summary()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\n**Next step:** call `wait_for_break` (the applicationId is auto-resolved when this is " //$NON-NLS-1$
            + "the only active debug launch) to block until a breakpoint is hit, then `get_variables` / " //$NON-NLS-1$
            + "`evaluate_expression` / `step` / `resume`. Set breakpoints with `set_breakpoint` BEFORE the " //$NON-NLS-1$
            + "test reaches them. The `junit.xml` report is still written to `reportDir` after the run.\n"); //$NON-NLS-1$
        return sb.toString();
    }
}
