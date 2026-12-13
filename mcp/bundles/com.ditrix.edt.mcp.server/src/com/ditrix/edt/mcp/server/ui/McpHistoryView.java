/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.part.ViewPart;

import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallRecord;

/**
 * In-EDT view over the MCP request/response history recorded at the transport choke
 * point ({@code McpProtocolHandler.processRequest}). It reads the shared
 * {@link McpCallHistory} ring exclusively through {@link McpCallHistory#snapshot()}
 * and never mutates a record.
 *
 * <p>The view has two tabs:</p>
 * <ul>
 *   <li><b>History</b> &mdash; a table (time / method-tool / duration / status) over a
 *       pretty-printed JSON detail pane, with a <i>Copy JSON</i> action.</li>
 *   <li><b>Statistics</b> &mdash; the per-tool context-usage rows produced by
 *       {@link StatsAggregator}, a run-wide summary, and the top-3 context consumers.</li>
 * </ul>
 *
 * <p>Every user-visible string is externalized through the package NLS bundle
 * ({@link Messages}) so the view follows the EDT locale (English default,
 * {@code messages_ru.properties} Russian), exactly like the settings form and the
 * Tags UI. The MCP tool surface (tool names/descriptions on the wire) is unaffected
 * and stays English.</p>
 *
 * <p><b>Threading.</b> The view subscribes to the ring as a
 * {@link McpCallHistory.HistoryListener}; {@code onRecord} runs on the producer
 * (transport) thread and only <em>schedules</em> a coalesced repaint via
 * {@link Display#asyncExec(Runnable)} &mdash; every widget touch happens on the UI
 * thread. The <i>Pause</i> toolbar toggle pauses only this view's refresh; recording
 * itself is governed by the MCP Server preferences and keeps running while paused.</p>
 *
 * <p>The view owns no disposable SWT resources: the detail font comes from JFace
 * (not disposed here) and status colours are system colours; the only lifecycle duty
 * is unregistering the history listener in {@link #dispose()}.</p>
 */
public class McpHistoryView extends ViewPart implements McpCallHistory.HistoryListener
{
    /** The view ID as declared in plugin.xml. */
    public static final String ID = "com.ditrix.edt.mcp.server.history.historyView"; //$NON-NLS-1$

    private final McpCallHistory history = McpCallHistory.getInstance();

    /** Coalesces a burst of producer-thread records into a single UI refresh. */
    private final AtomicBoolean refreshScheduled = new AtomicBoolean(false);

    // Statistics tab
    private CTabFolder tabFolder;
    private CTabItem statsTab;
    private final HistoryFilters filters = new HistoryFilters();
    private final HistoryTable table = new HistoryTable(history, filters);
    private final HistoryStatsTable statistics = new HistoryStatsTable();
    private final HistoryToolbar toolbar = new HistoryToolbar();

    @Override
    public void createPartControl(Composite parent)
    {
        parent.setLayout(new FillLayout());

        tabFolder = new CTabFolder(parent, SWT.BORDER);

        CTabItem historyTab = new CTabItem(tabFolder, SWT.NONE);
        historyTab.setText(Messages.McpHistoryView_TabHistory);
        historyTab.setControl(table.createHistoryTab(tabFolder));

        statsTab = new CTabItem(tabFolder, SWT.NONE);
        statsTab.setText(Messages.McpHistoryView_TabStatistics);
        statsTab.setControl(statistics.createStatisticsTab(tabFolder));

        tabFolder.setSelection(historyTab);
        tabFolder.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                if (tabFolder.getSelection() == statsTab)
                {
                    statistics.refreshStatistics(filters, history);
                }
            }
        });

        toolbar.create(getViewSite().getActionBars().getToolBarManager(), history, table, filters,
            this::refreshAll, this::updateStatusLine);

        history.addListener(this);
        refreshAll();
    }

    // ------------------------------------------------------------------ Refresh

    /**
     * Producer-thread callback: never touches a widget directly, only schedules a
     * coalesced UI refresh (skipped entirely while the view is paused).
     */
    @Override
    public void onRecord(McpCallRecord record)
    {
        scheduleRefresh();
    }

    @Override
    public void onUpdate(McpCallRecord record)
    {
        scheduleRefresh();
    }

    /**
     * Recorder-config-change callback (recording toggled or ring resized via the MCP
     * Server preferences). Runs on the caller thread, so it only marshals the refresh
     * onto the UI thread. The status line is updated even while the view is paused (so a
     * "Recording: off" toggle shows at once); the table and statistics are refreshed only
     * when not paused (a shrunk ring may have evicted rows the view still shows).
     */
    @Override
    public void onConfigChanged()
    {
        Display display = Display.getDefault();
        if (display == null || display.isDisposed())
        {
            return;
        }
        display.asyncExec(() ->
        {
            if (table.unavailable())
            {
                return;
            }
            if (toolbar.paused)
            {
                updateStatusLine();
            }
            else
            {
                refreshAll();
            }
        });
    }

    private void scheduleRefresh()
    {
        if (toolbar.paused)
        {
            return;
        }
        if (!refreshScheduled.compareAndSet(false, true))
        {
            return;
        }
        Display display = Display.getDefault();
        if (display == null || display.isDisposed())
        {
            refreshScheduled.set(false);
            return;
        }
        display.asyncExec(() ->
        {
            refreshScheduled.set(false);
            if (!toolbar.paused)
            {
                refreshAll();
            }
        });
    }

    private void refreshAll()
    {
        table.refreshHistoryTable();
        if (tabFolder != null && !tabFolder.isDisposed() && tabFolder.getSelection() == statsTab)
        {
            statistics.refreshStatistics(filters, history);
        }
        updateStatusLine();
    }

    private void updateStatusLine()
    {
        String recording = history.isRecordingEnabled()
            ? Messages.McpHistoryView_RecordingOn : Messages.McpHistoryView_RecordingOff;
        String updates = toolbar.paused ? Messages.McpHistoryView_UpdatesPaused : Messages.McpHistoryView_UpdatesLive;
        setContentDescription(NLS.bind(Messages.McpHistoryView_ContentDescription,
            new Object[] {recording, updates, Integer.valueOf(history.size())}));
    }

    // ------------------------------------------------------------- Lifecycle

    @Override
    public void setFocus()
    {
        table.setFocus();
    }

    @Override
    public void dispose()
    {
        history.removeListener(this);
        super.dispose();
    }
}
