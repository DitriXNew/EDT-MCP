/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.groups.internal.GroupServiceImpl;
import com.ditrix.edt.mcp.server.groups.ui.NavigatorEnhancementManager;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.preferences.UpdateChecker;
import com.ditrix.edt.mcp.server.tags.ui.FilterByTagManager;
import com.ditrix.edt.mcp.server.ui.NavigatorToolbarCustomizer;
import com.ditrix.edt.mcp.server.utils.LaunchShells;
import com.ditrix.edt.mcp.server.utils.WorkmateChatSessionPublisher;

/**
 * Orchestrates the EDT MCP plugin's startup and shutdown side effects that are
 * not the OSGi service trackers (those live in {@link EdtServices}).
 * <p>
 * EDT can activate the bundle on a project lifecycle worker before the workbench
 * exists. Start services immediately and defer the tag toggle and Navigator
 * integrations together to the workbench UI thread.
 * Teardown on {@link #stop(boolean)} disposes the Navigator integrations
 * (non-headless), deactivates the group service, then stops the {@code UpdateChecker}
 * scheduler.
 * <p>
 * This class owns the {@link IGroupService} reference; {@link Activator}
 * delegates {@code getGroupService()} to {@link #getGroupService()} so all
 * existing call sites are unchanged.
 */
public class StartupOrchestrator
{
    private static final long WORKBENCH_RETRY_MS = 250;

    @FunctionalInterface
    interface UiScheduler
    {
        void whenReady(BooleanSupplier active, Runnable step);
    }

    private final UiScheduler uiScheduler;

    /** Invalidates UI initialization work posted by an earlier lifecycle. */
    private final AtomicLong lifecycleGeneration = new AtomicLong();

    /** Group service instance (created directly, not via OSGi DS to avoid circular references) */
    private IGroupService groupService;

    /** Publishes the constant JShell session 1C:Workmate's chat needs to call the bridge. */
    private final WorkmateChatSessionPublisher chatSessionPublisher =
        new WorkmateChatSessionPublisher();

    public StartupOrchestrator()
    {
        this(StartupOrchestrator::whenWorkbenchReady);
    }

    StartupOrchestrator(UiScheduler uiScheduler)
    {
        this.uiScheduler = uiScheduler;
    }

    /**
     * Runs the startup steps in the same order as the original
     * {@code Activator.start}.
     *
     * @param headless whether the runtime is headless (UI parts are skipped)
     */
    public void start(boolean headless)
    {
        long startGeneration = lifecycleGeneration.incrementAndGet();
        startServices(headless);
        if (!headless)
        {
            BooleanSupplier active = () -> lifecycleGeneration.get() == startGeneration;
            uiScheduler.whenReady(active, () -> {
                // stop() can also win after asyncExec has queued the step.
                if (active.getAsBoolean())
                {
                    initializeUi();
                }
            });
        }
    }

    void startServices(boolean headless)
    {
        // Create group service directly (not via OSGi DS to avoid circular references)
        groupService = new GroupServiceImpl();
        ((GroupServiceImpl) groupService).activate();

        if (!headless)
        {
            // Best effort and off the startup path: 1C:Workmate is optional and comes up
            // on its own schedule, so this retries quietly instead of blocking or failing.
            chatSessionPublisher.start();
        }
    }

    private static void whenWorkbenchReady(BooleanSupplier active, Runnable step)
    {
        if (postIfReady(step))
        {
            return;
        }

        Job retry = new Job("Wait for the EDT workbench") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                if (monitor.isCanceled() || !active.getAsBoolean())
                {
                    return Status.CANCEL_STATUS;
                }
                if (!postIfReady(step))
                {
                    schedule(WORKBENCH_RETRY_MS);
                }
                return Status.OK_STATUS;
            }
        };
        retry.setSystem(true);
        retry.setUser(false);
        retry.schedule(WORKBENCH_RETRY_MS);
    }

    /** Returns false only while waiting for a workbench. A disposed display means shutdown. */
    private static boolean postIfReady(Runnable step)
    {
        Display display = LaunchShells.workbenchDisplayOrNull();
        if (display == null)
        {
            return false;
        }
        try
        {
            display.asyncExec(step);
        }
        catch (SWTException e)
        {
            // The workbench can dispose the display between lookup and submission.
            if (!display.isDisposed())
            {
                Log.error("Failed to schedule Navigator initialization", e); //$NON-NLS-1$
            }
        }
        return true;
    }

    void initializeUi()
    {
        FilterByTagManager.resetToggleState();
        try
        {
            NavigatorEnhancementManager.getInstance().initialize();
        }
        catch (Exception e)
        {
            Log.error("Failed to initialize NavigatorEnhancementManager", e); //$NON-NLS-1$
        }

        try
        {
            NavigatorToolbarCustomizer.getInstance().initialize();
        }
        catch (Exception e)
        {
            Log.error("Failed to initialize NavigatorToolbarCustomizer", e); //$NON-NLS-1$
        }
    }

    /**
     * Runs the teardown steps in the same order as the original
     * {@code Activator.stop}.
     *
     * @param headless whether the runtime is headless (UI parts are skipped)
     */
    public void stop(boolean headless)
    {
        lifecycleGeneration.incrementAndGet();
        stopServices(headless);
    }

    void stopServices(boolean headless)
    {
        chatSessionPublisher.stop();

        // Dispose UI components only in non-headless mode.
        // Never wait for the UI thread from here: during full shutdown stop()
        // can run after the workbench event loop has exited, so a syncExec never
        // returns and pins the JVM — EDT keeps running as a background process
        // (#135). Looking up the default display after disposal would create
        // a new one on the shutdown thread.
        // NavigatorEnhancementManager posts its listener teardown to its captured
        // UI display during a live bundle update and never blocks this thread.
        if (!headless)
        {
            try
            {
                NavigatorEnhancementManager.getInstance().dispose();
            }
            catch (Exception e)
            {
                // Ignore - workbench may be closing
            }

            Display display = Display.getCurrent();
            if (display != null && !display.isDisposed())
            {
                try
                {
                    NavigatorToolbarCustomizer.getInstance().dispose();
                }
                catch (Exception e)
                {
                    // Ignore - workbench may be closing
                }
            }
        }

        // Deactivate group service
        if (groupService instanceof GroupServiceImpl impl)
        {
            impl.deactivate();
        }
        groupService = null;

        // Stop update checker scheduler
        UpdateChecker.getInstance().stopScheduler();
    }

    /**
     * Returns the IGroupService for group operations.
     * Used for virtual folder groups in the Navigator.
     *
     * @return group service or null if not available
     */
    public IGroupService getGroupService()
    {
        return groupService;
    }
}
