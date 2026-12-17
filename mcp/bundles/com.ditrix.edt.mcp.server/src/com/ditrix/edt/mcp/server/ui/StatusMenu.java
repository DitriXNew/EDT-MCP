/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import java.io.IOException;

import java.util.function.Supplier;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;

import com.ditrix.edt.mcp.server.preferences.ReleaseNotesDialog;
import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerLifecycleReason;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.preferences.UpdateChecker;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;

/** Status bar menu, server lifecycle commands and in-flight tool signals. */
final class StatusMenu
{
    private Menu popupMenu;
    private final Runnable updateStatus;
    private final Supplier<Composite> container;

    StatusMenu(Supplier<Composite> container, Runnable updateStatus)
    {
        this.container = container;
        this.updateStatus = updateStatus;
    }

    void attach(Canvas statusCanvas)
    {
        createPopupMenu(statusCanvas);
        statusCanvas.addMouseListener(new MouseAdapter()
        {
            @Override
            public void mouseUp(MouseEvent e)
            {
                if (e.button == 1) // Left click
                {
                    updateMenuItems();
                    popupMenu.setVisible(true);
                }
            }
        });

    }

    private void createPopupMenu(Canvas statusCanvas)
    {
        popupMenu = new Menu(statusCanvas);

        // Signal menu items (shown only when tool is executing)
        MenuItem cancelItem = new MenuItem(popupMenu, SWT.PUSH);
        cancelItem.setText("Cancel Operation"); //$NON-NLS-1$
        cancelItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                sendSignal(UserSignal.SignalType.CANCEL, "Cancel Operation");
            }
        });

        MenuItem retryItem = new MenuItem(popupMenu, SWT.PUSH);
        retryItem.setText("Retry"); //$NON-NLS-1$
        retryItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                sendSignal(UserSignal.SignalType.RETRY, "Retry");
            }
        });

        MenuItem backgroundItem = new MenuItem(popupMenu, SWT.PUSH);
        backgroundItem.setText("Continue in Background"); //$NON-NLS-1$
        backgroundItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                sendSignal(UserSignal.SignalType.BACKGROUND, "Continue in Background");
            }
        });

        MenuItem expertItem = new MenuItem(popupMenu, SWT.PUSH);
        expertItem.setText("Ask Expert"); //$NON-NLS-1$
        expertItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                sendSignal(UserSignal.SignalType.EXPERT, "Ask Expert");
            }
        });

        MenuItem customItem = new MenuItem(popupMenu, SWT.PUSH);
        customItem.setText("Send Custom Message..."); //$NON-NLS-1$
        customItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                sendSignal(UserSignal.SignalType.CUSTOM, "Custom Message");
            }
        });

        // Separator
        new MenuItem(popupMenu, SWT.SEPARATOR);

        // Server control items
        MenuItem startItem = new MenuItem(popupMenu, SWT.PUSH);
        startItem.setText("Start"); //$NON-NLS-1$
        startItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                startServer();
            }
        });

        MenuItem restartItem = new MenuItem(popupMenu, SWT.PUSH);
        restartItem.setText("Restart"); //$NON-NLS-1$
        restartItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                restartServer();
            }
        });

        MenuItem stopItem = new MenuItem(popupMenu, SWT.PUSH);
        stopItem.setText("Stop"); //$NON-NLS-1$
        stopItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                stopServer();
            }
        });

        // Update separator and download item (items[9] and items[10])
        new MenuItem(popupMenu, SWT.SEPARATOR);

        MenuItem updateItem = new MenuItem(popupMenu, SWT.PUSH);
        updateItem.setText("No updates available"); //$NON-NLS-1$
        updateItem.setEnabled(false);
        updateItem.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                UpdateChecker checker = UpdateChecker.getInstance();
                ReleaseNotesDialog dialog = new ReleaseNotesDialog(
                    container.get().getShell(),
                    checker.getLatestVersion(),
                    checker.getReleaseNotes(),
                    checker.getReleaseUrl());
                dialog.open();
            }
        });
    }

    private void sendSignal(UserSignal.SignalType type, String title)
    {
        ServerRuntime server = ServerAccess.current();

        if (server == null || !server.isToolExecuting())
        {
            return;
        }

        com.ditrix.edt.mcp.server.execution.ActiveToolCall call = server.getActiveToolCall();
        // Show dialog to edit message
        UserSignalDialog dialog = new UserSignalDialog(
            container.get().getShell(), type, title);

        if (dialog.open() == org.eclipse.jface.window.Window.OK)
        {
            UserSignal signal = new UserSignal(type, dialog.getMessage());

            // Interrupt the tool call and send response immediately
            boolean interrupted = server.interruptToolCall(call, signal);
            if (interrupted)
            {
                Log.info("Tool call interrupted with signal: " + type.name()); //$NON-NLS-1$
            }
            else
            {
                // Fallback: store signal for when tool completes
                server.setUserSignal(call, signal);
                Log.info("User signal queued: " + type.name()); //$NON-NLS-1$
            }
        }
    }

    private void updateMenuItems()
    {
        ServerRuntime server = ServerAccess.current();
        boolean running = server != null && server.isRunning();
        boolean isExecuting = server != null && server.isToolExecuting();

        // Menu structure:
        // 0: Cancel Operation
        // 1: Retry
        // 2: Continue in Background
        // 3: Ask Expert
        // 4: Send Custom Message
        // 5: Separator
        // 6: Start
        // 7: Restart
        // 8: Stop
        // 9: Separator (update)
        // 10: Update download item
        MenuItem[] items = popupMenu.getItems();
        if (items.length >= 9)
        {
            // Signal items - only enabled when tool is executing
            items[0].setEnabled(isExecuting); // Cancel Operation
            items[1].setEnabled(isExecuting); // Retry
            items[2].setEnabled(isExecuting); // Continue in Background
            items[3].setEnabled(isExecuting); // Ask Expert
            items[4].setEnabled(isExecuting); // Send Custom Message
            // items[5] is separator

            // Server control items
            items[6].setEnabled(!running); // Start
            items[7].setEnabled(running);  // Restart
            items[8].setEnabled(running);  // Stop
        }

        // Update download item
        if (items.length >= 11)
        {
            boolean updateAvailable = UpdateChecker.getInstance().isUpdateAvailable();
            String latestVer = UpdateChecker.getInstance().getLatestVersion();
            items[10].setEnabled(updateAvailable);
            if (updateAvailable && !latestVer.isEmpty())
            {
                items[10].setText("\u26A0 New version " + latestVer + " available \u2014 Download"); //$NON-NLS-1$
            }
            else
            {
                items[10].setText("No updates available"); //$NON-NLS-1$
            }
        }
    }

    private void startServer()
    {
        ServerRuntime server = ServerAccess.current();

        if (server == null || server.isRunning())
        {
            return;
        }

        try
        {
            int port = PluginState.current().getPreferenceStore()
                .getInt(PreferenceConstants.PREF_PORT);
            server.start(port, ServerLifecycleReason.STATUS_MENU_START);
            updateStatus.run();
        }
        catch (IOException e)
        {
            Log.error("Failed to start MCP server from status bar", e); //$NON-NLS-1$
        }
    }

    private void restartServer()
    {
        ServerRuntime server = ServerAccess.current();

        if (server == null)
        {
            return;
        }

        try
        {
            int port = PluginState.current().getPreferenceStore()
                .getInt(PreferenceConstants.PREF_PORT);
            server.restart(port, ServerLifecycleReason.STATUS_MENU_RESTART);
            updateStatus.run();
        }
        catch (IOException e)
        {
            Log.error("Failed to restart MCP server from status bar", e); //$NON-NLS-1$
        }
    }

    private void stopServer()
    {
        ServerRuntime server = ServerAccess.current();

        if (server == null || !server.isRunning())
        {
            return;
        }

        server.stop(ServerLifecycleReason.STATUS_MENU_STOP);
        updateStatus.run();
    }

    void dispose()
    {
        if (popupMenu != null && !popupMenu.isDisposed())
        {
            popupMenu.dispose();
        }
    }
}
