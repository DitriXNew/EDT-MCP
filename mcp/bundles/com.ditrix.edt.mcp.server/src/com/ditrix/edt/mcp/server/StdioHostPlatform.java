// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server;

import java.time.Duration;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.osgi.service.datalocation.Location;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com._1c.g5.v8.dt.core.lifecycle.CoreServiceLifecycleUtils;
import com._1c.g5.v8.dt.core.lifecycle.ServiceLifecycleJob;
import com._1c.g5.wiring.ServiceInitialization;
import com.ditrix.edt.mcp.server.transport.StdioPluginSupport;
import com.ditrix.edt.mcp.server.utils.BoundedJob;

/** Platform operations used by the windowless application; no workbench API. */
final class StdioHostPlatform implements StdioHostApplication.Runtime
{
    /** The limit EDT itself puts on waiting for a starting project. */
    private static final Duration CONTEXT_START_LIMIT = Duration.ofMinutes(10);

    private Location location;
    private org.osgi.framework.ServiceRegistration<?> questions;
    @Override public boolean lockWorkspace() throws Exception {
        location = Platform.getInstanceLocation();
        return location != null && location.isSet() && location.lock();
    }
    @Override public void initialize() {
        if (HostKind.current() == HostKind.HEADLESS) {
            questions = com.ditrix.edt.mcp.server.utils.HeadlessPlatformQuestions.register(
                org.osgi.framework.FrameworkUtil.getBundle(StdioHostPlatform.class).getBundleContext());
        }
        ServiceInitialization.startInitialization();
        ServiceInitialization.join();
    }
    @Override public void armHostShutdown(McpServer.HostShutdown shutdown) {
        // The immersive host is the only one allowed to accept the request; the windowed EDT
        // leaves the channel empty and logs the refusal. A host whose plugin is not active keeps
        // running without a channel rather than failing to start over one optional request.
        Activator activator = Activator.getDefault();
        if (activator == null || activator.getMcpServer() == null) {
            Activator.logError("Cannot arm the host shutdown channel: the MCP plugin is not active", null);
            return;
        }
        activator.getMcpServer().setHostShutdown(shutdown);
    }
    @Override public void startCore(HeadlessLifetime lifetime) {
        Activator.getDefault().startHeadlessCore(lifetime);
    }
    @Override public boolean ipcRunning() { return StdioPluginSupport.isIpcRunning(); }
    @Override public void stopTransport() { StdioPluginSupport.stop(); }
    @Override public void stopContexts() {
        // EDT starts an imported project from a background job, and a stop that overlaps it breaks the start or hangs.
        try {
            if (!awaitJobs(ServiceLifecycleJob.FAMILY, CONTEXT_START_LIMIT)) {
                Activator.logWarning("EDT is still starting projects after " + CONTEXT_START_LIMIT.toMinutes()
                    + " minutes; the headless host stops without waiting longer");
            }
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        CoreServiceLifecycleUtils.stopDefaultContexts();
    }
    /** Waits until no job of the family is scheduled or running; {@code false} when the limit passed first. */
    static boolean awaitJobs(Object family, Duration limit) throws InterruptedException {
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(limit.toMillis());
        // A finished job may have scheduled the next one, so the family is asked again.
        for (Job[] jobs = Job.getJobManager().find(family); jobs.length > 0; jobs = Job.getJobManager().find(family)) {
            long left = deadline.remainingMs();
            // Zero would make join wait without a limit.
            if (left == 0L || !jobs[0].join(left, null)) { return false; }
        }
        return true;
    }
    @Override public void waitForContexts() { CoreServiceLifecycleUtils.waitForStartingContexts(); }
    @Override public void save() throws Exception {
        saveWorkspace(ResourcesPlugin.getWorkspace());
        Activator.logInfo("EDT MCP headless workspace saved");
    }
    static void saveWorkspace(IWorkspace workspace) throws CoreException {
        var status = workspace.save(true, new NullProgressMonitor());
        // Eclipse can report a failed save participant as a warning without throwing.
        if (!status.isOK()) { throw new CoreException(status); }
    }
    @Override public void release() {
        try { if (questions != null) { questions.unregister(); } }
        finally { questions = null; location.release(); }
    }
    @Override public void failure(String message, Throwable error) { Activator.logError(message, error); }
}
