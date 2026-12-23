/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PreLaunchResult;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitJobSubmission.JobExecution;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitLaunchContext.LaunchContext;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitPreparation.PrepRequest;

/** Resolves a YAXUnit request and chooses a debug or report-producing launch. */
final class YaxunitRun
{
    private YaxunitRun() { }

    /** Tracks the phase exposed through the owning background job's progress journal. */
    static final class CallState
    {
        private final AtomicReference<String> current = new AtomicReference<>(RunYaxunitTestsTool.PHASE_RESOLVE);
        private final ProgressReporter progress;

        CallState()
        {
            this(null);
        }

        CallState(ProgressReporter progress)
        {
            this.progress = progress;
        }

        /** The stage the call has entered and not yet left. */
        void set(String phase)
        {
            String previous = current.getAndSet(phase);
            if (progress != null && phase != null && !phase.equals(previous))
            {
                progress.add("Phase: " + phase + "."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        /** @return the current stage label, never {@code null} */
        String label()
        {
            String value = current.get();
            return value != null ? value : RunYaxunitTestsTool.PHASE_RESOLVE;
        }
    }

    /**
     * Immutable carrier for the parsed {@code execute} arguments threaded through
     * {@link #runTests} and {@link YaxunitClientLaunch#spawnOrReuseLaunch}. Pure value object — bundling
     * these keeps both methods below the 7-parameter limit without changing any value
     * (the resolved {@code projectName}/{@code applicationId} derived from the launch
     * config are kept as method locals in {@link #runTests}, never written back here).
     */
    static final class RunRequest
    {
        final String configName;
        final String projectName;
        final String applicationId;
        final String extensions;
        final String modules;
        final String tests;
        final String tags;
        final int timeout;
        final boolean updateBeforeLaunch;
        final String updateScope;
        final ExternalInfobaseChangesPolicy externalChanges;
        /** How EDT's standalone-server port-conflict modal is answered for this run. */
        final StandaloneServerPortConflictPolicy portConflict;
        final boolean debug;

        RunRequest(String configName, String projectName, String applicationId, String extensions, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                String modules, String tests, String tags, int timeout, boolean updateBeforeLaunch,
                String updateScope, ExternalInfobaseChangesPolicy externalChanges,
                StandaloneServerPortConflictPolicy portConflict, boolean debug)
        {
            this.configName = configName;
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.extensions = extensions;
            this.modules = modules;
            this.tests = tests;
            this.tags = tags;
            this.timeout = timeout;
            this.updateBeforeLaunch = updateBeforeLaunch;
            this.updateScope = updateScope;
            this.externalChanges = externalChanges;
            this.portConflict = portConflict;
            this.debug = debug;
        }
    }

    /**
     * Main test execution flow.
     *
     * Registry-job execution with state tracking. Behaviour:
     * <ol>
     *   <li>Compute the stable runKey (see {@link YaxunitRunKey#buildRunKey}) from everything that decides
     *       what the run executes.</li>
     *   <li>Claim that key for the owning background job, or mirror the live job that already
     *       claimed it.</li>
     *   <li>Reuse a tracked launch when present; otherwise prepare and start a new one.</li>
     *   <li>Poll until the launch terminates, parse the report, and retain it in the registry.</li>
     * </ol>
     *
     * A completed job is never selected by its run key: a new start after completion re-executes
     * the tests, while get_job_status can still fetch the completed result by job id.
     *
     * {@code debug=true} skips this polling lifecycle entirely and returns a launch handle at
     * once (see {@link YaxunitDebugLaunch#launchDebugMode}); {@code updateScope} narrows the pre-launch
     * auto-chain recompute+update (see {@link RunYaxunitTestsTool#UPDATE_SCOPE_DESCRIPTION}).
     *
     * The temp directory is never deleted in finally; the registry retains the parsed result and
     * a later fresh run cleans the stable directory before launching.
     */
    static String runTests(RunRequest req, CallState state, long deadlineMs,
        JobExecution execution)
    {
        // The owning registry job passes an effectively unbounded deadline and outlives the MCP
        // call. The parameter remains for the bounded preparation seam and defensive poll path;
        // only startOrAttach limits how long the transport waits.
        try
        {
            ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
            if (launchManager == null)
            {
                return ToolResult.error("Launch manager is not available").toJson(); //$NON-NLS-1$
            }

            state.set(RunYaxunitTestsTool.PHASE_RESOLVE);
            String earlyScopeError = YaxunitLaunchContext.validateUpdateScopeEarly(req.projectName, req.updateScope,
                req.updateBeforeLaunch);
            if (earlyScopeError != null)
            {
                return earlyScopeError;
            }

            LaunchContext context = YaxunitLaunchContext.resolveLaunchContext(launchManager, req.configName,
                req.projectName, req.applicationId);
            if (context.error != null)
            {
                return context.error;
            }
            return runResolved(req, state, deadlineMs, execution, launchManager, context);
        }
        catch (CoreException e)
        {
            Log.error("Error running YAXUnit tests", e); //$NON-NLS-1$
            return ToolResult.error(
                "Launch failed: " + PlatformFailures.describe(e)).toJson(); //$NON-NLS-1$
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ToolResult.error("Test execution was interrupted").toJson(); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Log.error("Unexpected error running YAXUnit tests", e); //$NON-NLS-1$
            return ToolResult.error(PlatformFailures.describe(e)).toJson();
        }
    }

    private static String runResolved(RunRequest req, CallState state, long deadlineMs,
        JobExecution execution, ILaunchManager launchManager, LaunchContext context) throws Exception
    {
        ILaunchConfiguration matchingConfig = context.config;
        String projectName = context.projectName;
        String applicationId = context.applicationId;
        IProject project = context.project;
        IApplicationManager appManager = context.appManager;

        String runKey = YaxunitRunKey.buildRunKey(matchingConfig.getName(), projectName, applicationId, req);
        String jobRunKey = req.debug ? "debug:" + runKey : runKey; //$NON-NLS-1$
        String existingJobId = execution.claimOrExisting(jobRunKey);
        if (existingJobId != null)
        {
            return execution.awaitExisting(existingJobId);
        }

        // DEBUG mode shares the whole setup above (resolve/validate/effective
        // project+app), including the live-job run-key guard, then spawns a DEBUG launch
        // and returns at once for wait_for_break — it does not poll for a test report.
        if (req.debug)
        {
            return YaxunitDebugLaunch.launchDebugMode(matchingConfig, project, projectName, applicationId,
                appManager, launchManager, req, deadlineMs, state, execution);
        }

        Path reportDir = YaxunitRunKey.stableReportDir(runKey);

        // If a launch is already running for this key, just poll it.
        ILaunch existing = YaxunitLaunchRegistry.ACTIVE_LAUNCHES.get(runKey);
        if (existing != null)
        {
            execution.trackLaunch(existing, reportDir);
            state.set(RunYaxunitTestsTool.PHASE_RUN);
            return YaxunitLaunchRegistry.handleExistingLaunch(existing, reportDir, deadlineMs, runKey,
                    projectName, applicationId);
        }

        // Phase 1 (quick, JVM-wide): try to reuse an active launch for this runKey.
        ILaunch launch = YaxunitLaunchRegistry.reuseActiveLaunch(runKey);

        // Phase 2: pre-launch preparation (terminate stale launch + recompute
        // + DB update) runs in an Eclipse background Job under a 25-second wait slice.
        // The owning registry job waits on the latch repeatedly until preparation finishes;
        // only the original MCP call returns at its own timeout. One in-flight entry
        // per PREPARATION (see PrepRequest.prepKey: the project and the
        // application, plus the conflict policy and the rebuild scope)
        // prevents a second job for the same one from starting while it
        // is already running — and lets two calls that asked for DIFFERENT
        // preparations of the same infobase each get the one they asked for.
        //
        // Phase 3 (spawn) still runs under the per-key lock — this serialises
        // the spawn across both YAXUnit tools for the same IB and closes the
        // narrow window between workingCopy.launch() and registerOwnedLaunch
        // where a concurrent call could otherwise terminate this launch before
        // it's registered. Different (project, applicationId) pairs are unaffected.
        return runClient(req, state, deadlineMs, execution, launchManager, context,
            new ClientRun(runKey, reportDir, launch));
    }

    /** The run key, its stable report directory, and the launch reused for it ({@code null} to spawn one). */
    private record ClientRun(String runKey, Path reportDir, ILaunch reusedLaunch)
    {
    }

    private static String runClient(RunRequest req, CallState state, long deadlineMs, JobExecution execution,
        ILaunchManager launchManager, LaunchContext context, ClientRun run)
        throws Exception // NOSONAR passes on CoreException, IOException and InterruptedException unchanged
    {
        String runKey = run.runKey();
        Path reportDir = run.reportDir();
        ILaunch launch = run.reusedLaunch();
        String projectName = context.projectName;
        String applicationId = context.applicationId;
        PreLaunchResult preLaunch = null;
        if (launch == null && req.updateBeforeLaunch)
        {
                // Preparation can terminate a client and update the infobase on a separate
                // Eclipse Job. Once scheduled it cannot be recalled by interrupting this
                // registry worker, so commit BEFORE that hand-off, not only before launch().
                if (!execution.tryCommit())
                {
                    return ToolResult.error("The YAXUnit job was cancelled before pre-launch " //$NON-NLS-1$
                        + "preparation started. Start run_yaxunit_tests again if the tests " //$NON-NLS-1$
                        + "still need to run.").toJson(); //$NON-NLS-1$
                }
                // What identifies this preparation is derived from the request that drives it
                // (see PrepRequest.prepKey): a piggybacking call must never inherit a DIFFERENT
                // caller's answer to the external-changes modal (one of the answers rewrites
                // project sources) nor a DIFFERENT rebuild scope.
                final PreLaunchResult[] resultHolder = new PreLaunchResult[1];
                PrepRequest prepReq = new PrepRequest(projectName, launchManager, context.project,
                    applicationId, context.appManager, req.updateScope, req.externalChanges,
                    "YAXUnit pre-launch preparation for " + projectName); //$NON-NLS-1$

                String pendingOrError = YaxunitPreparation.awaitPreparedOrPending(prepReq, resultHolder,
                    deadlineMs, state);
                if (pendingOrError != null)
                {
                    return pendingOrError;
                }
                preLaunch = resultHolder[0];
            }

        if (launch == null)
        {
            // Phase 3 (spawn-or-reuse) runs under the per-key lock — the spawn
            // body itself (re-check racer / cleanup+write-params+launch+register)
            // is extracted but stays INLINE under the SAME two locks here so the
            // lock scopes are byte-for-byte the inline behaviour.
            state.set(RunYaxunitTestsTool.PHASE_SPAWN);
            LaunchLifecycleUtils.LaunchLock spawnLock =
                LaunchLifecycleUtils.lockFor(projectName, applicationId);
            LaunchLifecycleUtils.Acquisition spawnAcquisition =
                spawnLock.tryAcquire(LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS, null);
            if (!spawnAcquisition.acquired())
            {
                return ToolResult.error(LaunchLifecycleUtils.lockNotAcquiredMessage(
                    spawnAcquisition, projectName, applicationId,
                    LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS)
                    + " No test run was started. Wait for that operation to finish and call " //$NON-NLS-1$
                    + "run_yaxunit_tests again.").toJson(); //$NON-NLS-1$
            }
            try
            {
                synchronized (YaxunitLaunchRegistry.ACTIVE_LAUNCHES)
                {
                    launch = YaxunitClientLaunch.spawnOrReuseLaunch(req, context.config, applicationId,
                        runKey, reportDir, execution);
                }
            }
            finally
            {
                spawnLock.unlock();
            }
        }

        execution.trackLaunch(launch, reportDir);
        state.set(RunYaxunitTestsTool.PHASE_RUN);
        String pollResult = YaxunitReportPolling.pollLaunch(launch, reportDir, deadlineMs, runKey,
                projectName, applicationId, YaxunitLaunchRegistry.reportLockTimeoutMs(deadlineMs));
        if (pollResult != null)
        {
            return YaxunitReportPolling.prependPreLaunchInfo(preLaunch, pollResult);
        }

        // The registry job normally polls without a deadline. This remains a defensive
        // response for package-level seams and for a future bounded internal caller.
        return YaxunitReportPolling.prependPreLaunchInfo(preLaunch, YaxunitReportPolling.buildPendingMessage(reportDir));
    }

    /**
     * Milliseconds left before {@code deadlineMs}, never below zero.
     *
     * @param deadlineMs the absolute wall-clock deadline of the call
     * @return the milliseconds a further wait may use
     */
    static long remainingMillis(long deadlineMs)
    {
        return Math.max(0L, deadlineMs - System.currentTimeMillis());
    }
}
