/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import java.util.List;

import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;

import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.StatsAggregator;
import com.ditrix.edt.mcp.server.history.StatsAggregator.StatsResult;
import com.ditrix.edt.mcp.server.history.ToolStats;

/** Statistics for the current filtered slice of the MCP call history. */
final class HistoryStatsTable
{
    private TableViewer statsViewer;
    private Label statsSummaryLabel;
    private Label statsTopLabel;

    // ------------------------------------------------------------- Statistics tab

    Composite createStatisticsTab(Composite parent)
    {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        composite.setLayout(layout);

        statsSummaryLabel = new Label(composite, SWT.WRAP);
        statsSummaryLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        statsTopLabel = new Label(composite, SWT.WRAP);
        statsTopLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Label separator = new Label(composite, SWT.HORIZONTAL | SWT.SEPARATOR);
        separator.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Table table = new Table(composite, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        statsViewer = new TableViewer(table);
        statsViewer.setContentProvider(ArrayContentProvider.getInstance());

        addStatsColumn(Messages.McpHistoryView_StatsToolMethod, SWT.LEFT, 240, ToolStats::getToolName);
        addStatsColumn(Messages.McpHistoryView_StatsCalls, SWT.RIGHT, 70, ts -> Long.toString(ts.getCalls()));
        addStatsColumn(Messages.McpHistoryView_StatsShare, SWT.RIGHT, 70,
            ts -> String.format("%.1f%%", ts.getSharePercent())); //$NON-NLS-1$
        addStatsColumn(Messages.McpHistoryView_StatsAvg, SWT.RIGHT, 80, ts -> ts.getAvgDurationMs() + " ms"); //$NON-NLS-1$
        addStatsColumn(Messages.McpHistoryView_StatsReqChars, SWT.RIGHT, 90,
            ts -> Long.toString(ts.getRequestChars()));
        addStatsColumn(Messages.McpHistoryView_StatsRespChars, SWT.RIGHT, 90,
            ts -> Long.toString(ts.getResponseChars()));
        addStatsColumn(Messages.McpHistoryView_StatsTokens, SWT.RIGHT, 80, ToolStats::getApproxTokensDisplay);
        addStatsColumn(Messages.McpHistoryView_StatsErrors, SWT.RIGHT, 70, ts -> Long.toString(ts.getErrorCount()));
        addStatsColumn(Messages.McpHistoryView_StatsContextWeight, SWT.RIGHT, 110,
            ts -> Long.toString(ts.getContextWeight()));

        return composite;
    }

    private void addStatsColumn(String header, int style, int width,
        java.util.function.Function<ToolStats, String> textFn)
    {
        TableViewerColumn column = new TableViewerColumn(statsViewer, style);
        column.getColumn().setText(header);
        column.getColumn().setWidth(width);
        column.setLabelProvider(new ColumnLabelProvider()
        {
            @Override
            public String getText(Object element)
            {
                return element instanceof ToolStats ts ? textFn.apply(ts) : ""; //$NON-NLS-1$
            }
        });
    }

    void refreshStatistics(HistoryFilters filters, McpCallHistory history)
    {
        if (statsViewer == null || statsViewer.getControl().isDisposed())
        {
            return;
        }
        // Aggregate the SAME filtered slice the history table shows, so the summary, rows
        // and top-3 reflect the selected tool/status/duration/time-window filters.
        StatsResult result = StatsAggregator.aggregate(filters.collectFilteredRecords(history));
        statsViewer.setInput(result.getRows());
        statsSummaryLabel.setText(buildSummary(result));
        statsTopLabel.setText(buildTop3(result));
        statsSummaryLabel.getParent().layout();
    }

    private static String buildSummary(StatsResult result)
    {
        return NLS.bind(Messages.McpHistoryView_Summary, new Object[] {
            Long.valueOf(result.getTotalCalls()), result.getApproxTotalTokensDisplay(),
            Long.valueOf(result.getTotalOutputChars()), Long.valueOf(result.getTotalErrors())});
    }

    private static String buildTop3(StatsResult result)
    {
        List<ToolStats> top = result.getTop3();
        if (top.isEmpty())
        {
            return Messages.McpHistoryView_Top3None;
        }
        StringBuilder sb = new StringBuilder(Messages.McpHistoryView_Top3Prefix);
        for (int i = 0; i < top.size(); i++)
        {
            ToolStats ts = top.get(i);
            if (i > 0)
            {
                sb.append("    "); //$NON-NLS-1$
            }
            sb.append(i + 1).append(") ").append(ts.getToolName()) //$NON-NLS-1$
                .append(" (").append(ts.getApproxTokensDisplay()).append(')'); //$NON-NLS-1$
        }
        return sb.toString();
    }
}
