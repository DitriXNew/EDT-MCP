/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.State;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.handlers.RegistryToggleState;
import org.eclipse.ui.navigator.CommonNavigator;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.navigator.NavigatorConstants;

/** Workbench access and toolbar state for the Navigator tag filter. */
final class TagFilterWorkbench
{
    private TagFilterWorkbench() { }

    /**
     * Updates the toggle state of the filter command button.
     *
     * @param active true if filter is active, false otherwise
     */
    static void updateToggleState(boolean active) {
        try {
            ICommandService commandService = PlatformUI.getWorkbench().getService(ICommandService.class);
            if (commandService != null) {
                Command command = commandService.getCommand("com.ditrix.edt.mcp.server.tags.filterByTag");
                if (command != null) {
                    State state = command.getState(RegistryToggleState.STATE_ID);
                    if (state != null) {
                        state.setValue(active);
                        commandService.refreshElements("com.ditrix.edt.mcp.server.tags.filterByTag", null);
                    }
                }
            }
        } catch (Exception e) {
            // Ignore - just visual feedback
        }
    }

    static CommonNavigator getNavigator() {
        try {
            IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (window != null) {
                return (CommonNavigator) window.getActivePage().findView(NavigatorConstants.NAVIGATOR_VIEW_ID);
            }
        } catch (Exception e) {
            Log.error("Failed to get navigator", e);
        }
        return null;
    }

    static Shell getActiveShell() {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window != null) {
            return window.getShell();
        }
        return Display.getDefault().getActiveShell();
    }

    static IV8ProjectManager getV8ProjectManager() {
        // Get from PluginContext's service tracker
        try {
            return EdtAccess.projects().getV8ProjectManager();
        } catch (Exception e) {
            Log.error("Failed to get V8ProjectManager", e);
            return null;
        }
    }
}
