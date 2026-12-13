/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import java.util.concurrent.atomic.AtomicLong;


import com.ditrix.edt.mcp.server.preferences.UpdateChecker;
import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.groups.internal.GroupServiceImpl;
import com.ditrix.edt.mcp.server.utils.WorkmateChatSessionPublisher;

/**
 * Orchestrates the EDT MCP plugin's startup and shutdown side effects that are
 * not the OSGi service trackers (those live in {@link EdtServices}).
 * <p>
 * Extracted from {@link Activator#start(BundleContext)} /
 * {@link Activator#stop(BundleContext)} so the activator only wires the pieces
 * together. The steps run in exactly the same order as before:
 * <ol>
 *   <li>create + activate the {@link IGroupService};</li>
 *   <li>(non-headless) initialize {@code FilterByTagManager} to reset toggle state;</li>
 *   <li>(non-headless) initialize the Navigator enhancement activation manager and
 *       {@code NavigatorToolbarCustomizer} on the UI thread
 *       via {@code Display.asyncExec}.</li>
 * </ol>
 * Teardown reverses these on {@link #stop()}: dispose the Navigator integrations
 * (non-headless), deactivate the group service, then stop the {@code UpdateChecker}
 * scheduler.
 * <p>
 * This class owns the {@link IGroupService} reference; {@link Activator}
 * delegates {@code getGroupService()} to {@link #getGroupService()} so all
 * existing call sites are unchanged.
 */
public class StartupOrchestrator
{
    /** Invalidates UI initialization work posted by an earlier lifecycle. */
    private final AtomicLong lifecycleGeneration = new AtomicLong();

    /** Group service instance (created directly, not via OSGi DS to avoid circular references) */
    private IGroupService groupService;

    /** Publishes the constant JShell session 1C:Workmate's chat needs to call the bridge. */
    private final WorkmateChatSessionPublisher chatSessionPublisher =
        new WorkmateChatSessionPublisher();

    /**
     * Runs the startup steps in the same order as the original
     * {@code Activator.start}.
     *
     * @param headless whether the runtime is headless (UI parts are skipped)
     */
    public void start(boolean headless)
    {
        long startGeneration = lifecycleGeneration.incrementAndGet();

        // Create group service directly (not via OSGi DS to avoid circular references)
        groupService = new GroupServiceImpl();
        ((GroupServiceImpl) groupService).activate();

        // Initialize UI components only in non-headless mode
        if (!headless)
        {
            // Best effort and off the startup path: 1C:Workmate is optional and comes up
            // on its own schedule, so this retries quietly instead of blocking or failing.
            chatSessionPublisher.start();

            // Initialize filter manager to reset toggle state on startup
            com.ditrix.edt.mcp.server.tags.ui.FilterByTagManager.getInstance();

            // Initialize Navigator integrations.
            org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> {
                if (lifecycleGeneration.get() != startGeneration)
                {
                    return;
                }

                try
                {
                    com.ditrix.edt.mcp.server.groups.ui.NavigatorEnhancementManager
                        .getInstance().initialize();
                }
                catch (Exception e)
                {
                    Activator.logError("Failed to initialize NavigatorEnhancementManager", e); //$NON-NLS-1$
                }

                try
                {
                    com.ditrix.edt.mcp.server.ui.NavigatorToolbarCustomizer.getInstance().initialize();
                }
                catch (Exception e)
                {
                    Activator.logError("Failed to initialize NavigatorToolbarCustomizer", e); //$NON-NLS-1$
                }
            });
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
        chatSessionPublisher.stop();

        // Dispose UI components only in non-headless mode.
        // Never wait for the UI thread from here: during full shutdown stop()
        // can run after the workbench event loop has exited, so a syncExec never
        // returns and pins the JVM — EDT keeps running as a background process
        // (#135). Display.getDefault() is also forbidden here: with the display
        // already disposed it would CREATE a new one on the shutdown thread.
        // NavigatorEnhancementManager posts its listener teardown to its captured
        // UI display during a live bundle update and never blocks this thread.
        if (!headless)
        {
            try
            {
                com.ditrix.edt.mcp.server.groups.ui.NavigatorEnhancementManager
                    .getInstance().dispose();
            }
            catch (Exception e)
            {
                // Ignore - workbench may be closing
            }

            org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getCurrent();
            if (display != null && !display.isDisposed())
            {
                try
                {
                    com.ditrix.edt.mcp.server.ui.NavigatorToolbarCustomizer.getInstance().dispose();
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
