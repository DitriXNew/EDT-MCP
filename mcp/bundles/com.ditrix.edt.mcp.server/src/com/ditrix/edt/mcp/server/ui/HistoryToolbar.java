/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.plugin.AbstractUIPlugin;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.history.McpCallHistory;

/** Toolbar actions and producer-visible pause state for the history view. */
final class HistoryToolbar
{
    volatile boolean paused;

    void create(IToolBarManager toolbar, McpCallHistory history, HistoryTable table, HistoryFilters filters,
        Runnable refreshAll, Runnable updateStatusLine)
    {
        Action pauseAction = new Action(Messages.McpHistoryView_PauseAction, IAction.AS_CHECK_BOX)
        {
            @Override
            public void run()
            {
                paused = isChecked();
                if (!paused)
                {
                    refreshAll.run();
                }
                updateStatusLine.run();
            }
        };
        pauseAction.setToolTipText(Messages.McpHistoryView_PauseTooltip);
        pauseAction.setImageDescriptor(pluginImage("icons/stop.png")); //$NON-NLS-1$

        Action clearAction = new Action(Messages.McpHistoryView_ClearAction)
        {
            @Override
            public void run()
            {
                history.clear();
                refreshAll.run();
            }
        };
        clearAction.setToolTipText(Messages.McpHistoryView_ClearTooltip);
        clearAction.setImageDescriptor(sharedImage(ISharedImages.IMG_ELCL_REMOVEALL));

        Action filterAction = new Action(Messages.McpHistoryView_FilterAction, IAction.AS_CHECK_BOX)
        {
            @Override
            public void run()
            {
                filters.toolsCallOnly = isChecked();
                table.refreshHistoryTable();
            }
        };
        filterAction.setToolTipText(Messages.McpHistoryView_FilterTooltip);

        Action autoScrollAction = new Action(Messages.McpHistoryView_AutoScrollAction, IAction.AS_CHECK_BOX)
        {
            @Override
            public void run()
            {
                table.autoScroll = isChecked();
                if (table.autoScroll)
                {
                    table.revealLatest();
                }
            }
        };
        autoScrollAction.setToolTipText(Messages.McpHistoryView_AutoScrollTooltip);
        autoScrollAction.setChecked(true);
        autoScrollAction.setImageDescriptor(sharedImage(ISharedImages.IMG_ELCL_SYNCED));

        toolbar.add(pauseAction);
        toolbar.add(autoScrollAction);
        toolbar.add(new Separator());
        toolbar.add(filterAction);
        toolbar.add(clearAction);
    }

    private static ImageDescriptor pluginImage(String path)
    {
        return AbstractUIPlugin.imageDescriptorFromPlugin(PluginContext.PLUGIN_ID, path);
    }

    private static ImageDescriptor sharedImage(String symbolicName)
    {
        return PlatformUI.getWorkbench().getSharedImages().getImageDescriptor(symbolicName);
    }
}
