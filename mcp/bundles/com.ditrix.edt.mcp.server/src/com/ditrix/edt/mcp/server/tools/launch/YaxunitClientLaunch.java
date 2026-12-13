/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.OwnedLaunches;
import com.ditrix.edt.mcp.server.utils.LaunchAttribution;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitJobSubmission.JobExecution;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/** Creates the parameter file and starts or reuses the run-mode client. */
final class YaxunitClientLaunch
{
    private YaxunitClientLaunch() { }

    /**
     * Phase 3 reuse-or-spawn body for the RUN path — extracted verbatim from the
     * inner {@code synchronized (ACTIVE_LAUNCHES)} block of {@link YaxunitRun#runTests}. The
     * CALLER still holds BOTH locks ({@code lockFor(project, applicationId)} then
     * {@code ACTIVE_LAUNCHES}); this method runs entirely inside that scope, so the
     * mutating {@code workingCopy.launch} + {@code registerOwnedLaunch} +
     * {@code ACTIVE_LAUNCHES.put} sequence keeps the exact same serialisation it had
     * inline. Re-checks {@link YaxunitLaunchRegistry#ACTIVE_LAUNCHES} for a launch a racing identical call
     * spawned during the auto-chain and reuses it; otherwise cleans the report dir,
     * writes the params file and spawns a fresh RUN-mode launch.
     *
     * @return the reused or freshly spawned launch (never {@code null})
     */
    static ILaunch spawnOrReuseLaunch(RunRequest req, ILaunchConfiguration matchingConfig,
            String applicationId, String runKey, Path reportDir, JobExecution execution)
        throws CoreException, IOException
    {
        ILaunch racer = YaxunitLaunchRegistry.ACTIVE_LAUNCHES.get(runKey);
        if (racer != null && !racer.isTerminated())
        {
            Log.info("Reusing YAXUnit launch spawned during auto-chain: runKey=" //$NON-NLS-1$
                + runKey);
            return racer;
        }

        YaxunitReportPolling.cleanupTempDir(reportDir);
        Files.createDirectories(reportDir);
        Path paramsFile = reportDir.resolve("xUnitParams.json"); //$NON-NLS-1$
        String paramsJson = YaxunitParameters.buildParamsJson(reportDir.resolve(RunYaxunitTestsTool.VAL_JUNIT_XML).toString(), req);
        Files.write(paramsFile, paramsJson.getBytes(StandardCharsets.UTF_8));
        Log.info("YAXUnit params written to: " + paramsFile); //$NON-NLS-1$

        ILaunchConfigurationWorkingCopy workingCopy = matchingConfig.getWorkingCopy();
        String startupOption = "RunUnitTests=" + paramsFile.toString(); //$NON-NLS-1$
        workingCopy.setAttribute(LaunchConfigUtils.ATTR_STARTUP_OPTION, startupOption);
        // Stamp the resolved applicationId onto the launch so the spawned
        // client carries it (an app-less config would otherwise launch with
        // an empty id), keeping it matchable by the terminate-before-launch
        // sweep keyed on applicationId.
        if (applicationId != null && !applicationId.isEmpty())
        {
            workingCopy.setAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, applicationId);
        }

        Log.info("Launching YAXUnit tests: config=" + matchingConfig.getName() //$NON-NLS-1$
                + ", startup=" + startupOption); //$NON-NLS-1$

        // Auto-confirm EDT's blocking "Application update" modal
        // for the duration of this launch only (the dependent
        // test extension keeps the app in INCREMENTAL_UPDATE_REQUIRED,
        // which no pre-update durably clears) — but ONLY when the
        // caller did not opt out via updateBeforeLaunch=false:
        // auto-pressing "Update then run" would silently perform
        // the very DB update the caller disabled, so with the
        // opt-out the platform's dialogs are left for a human.
        // Manual EDT launches outside this window still prompt
        // normally.
        boolean[] armFlags = YaxunitLaunchPolicy.runPathArmFlags(req.updateBeforeLaunch);
        // The conflict matcher follows the same opt-out as the update matcher, and matters
        // most for a STANDALONE-SERVER application: there the pre-launch update is deferred
        // to EDT's launch delegate, so this window is the ONLY one covering that update.
        // Name the infobase so the conflict press stays ATTRIBUTABLE in this window: EDT states
        // it in the dialog message, and only a dialog naming an armed infobase may be answered
        // with a writing choice.
        // The project comes from the launch CONFIGURATION, not from req: a caller addressing the
        // run by launchConfigurationName leaves req.projectName null.
        ProjectContext launchCtx = ProjectContext.of(YaxunitLaunchPolicy.configProjectName(matchingConfig));
        // ONE bounded read for both names. The server's OWN name is what the port-conflict dialog
        // quotes - the infobase name inside it is not enough to tell "Base" from "My Base", and
        // the answer rewrites whichever server the dialog belongs to - but it comes off the same
        // application, so reading it separately only doubled what a wedged manager costs here.
        LaunchLifecycleUtils.AttributionNames names = LaunchAttribution.attributionNames(
            EdtAccess.applications().getApplicationManager(),
            launchCtx.isOpen() ? launchCtx.project() : null, applicationId);
        YaxunitDialogGuard guard = new YaxunitDialogGuard(req, applicationId, armFlags, names);
        ILaunch launch = dispatch(workingCopy, execution, guard);
        // Register BEFORE leaving the per-key lock so a concurrent
        // auto-chain on the same IB sees this launch as owned and
        // refuses to terminate it.
        OwnedLaunches.registerOwnedLaunch(launch);
        YaxunitLaunchRegistry.ACTIVE_LAUNCHES.put(runKey, launch);
        return launch;
    }

    private static ILaunch dispatch(ILaunchConfigurationWorkingCopy workingCopy, JobExecution execution,
        YaxunitDialogGuard guard) throws CoreException
    {
        ILaunch launch;
        try
        {
            // With no auto-chain this is the first irreversible hand-off. With the auto-chain
            // the job is already committed, and this idempotent check closes the launch race.
            if (!execution.tryCommit())
            {
                throw new CoreException(new Status(IStatus.CANCEL, PluginContext.PLUGIN_ID,
                    "The YAXUnit job was cancelled before the launch was handed to EDT.")); //$NON-NLS-1$
            }
            launch = StandaloneServerStateRecovery.launchWithRecovery(workingCopy,
                ILaunchManager.RUN_MODE, new NullProgressMonitor());
        }
        catch (CoreException ex)
        {
            // The cancel can also ABORT the launch instead of letting it return: the reason is
            // still in the window, and it explains the failure far better than the delegate's own
            // message does.
            String cancelled = guard.declined();
            if (cancelled != null)
            {
                throw new CoreException(new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, cancelled, ex));
            }
            throw ex;
        }
        finally
        {
            guard.close();
        }
        String declined = guard.declined();
        if (declined != null)
        {
            // The client started, but the infobase it needs was never updated - it would run against
            // the old configuration. Stop it and report the cause instead of polling for a report
            // that cannot come. NOT registered as owned: that flag protects a launch from being
            // swept, which is the opposite of what this one needs.
            YaxunitLaunchPolicy.terminateQuietly(launch);
            throw new CoreException(new Status(IStatus.ERROR, PluginContext.PLUGIN_ID, declined));
        }
        return launch;
    }
}
