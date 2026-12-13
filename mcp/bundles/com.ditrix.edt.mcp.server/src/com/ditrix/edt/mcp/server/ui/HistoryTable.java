/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Table;

import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallRecord;

/** Stable table input, selection and scrolling for the history tab. */
final class HistoryTable
{
    private static final DateTimeFormatter TIME_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault()); //$NON-NLS-1$

    /**
     * Stable backing list for the history table. Kept as the viewer's fixed input so
     * a live refresh mutates it in place and {@link TableViewer#refresh()} can
     * preserve the user's row selection (and thus the detail pane) by identity.
     */
    private final List<McpCallRecord> tableRows = new ArrayList<>();

    // History tab
    private TableViewer historyViewer;
    private final McpCallHistory history;
    private final HistoryFilters filters;
    private final HistoryDetailPane detail = new HistoryDetailPane();
    boolean autoScroll = true;

    HistoryTable(McpCallHistory history, HistoryFilters filters)
    {
        this.history = history;
        this.filters = filters;
    }

    boolean unavailable()
    {
        return historyViewer == null || historyViewer.getControl().isDisposed();
    }

    // ---------------------------------------------------------------- History tab

    Composite createHistoryTab(Composite parent)
    {
        Composite container = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.verticalSpacing = 0;
        container.setLayout(layout);

        filters.createFilterBar(container, this::refreshHistoryTable);

        SashForm sash = new SashForm(container, SWT.VERTICAL);
        sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        createHistoryTable(sash);
        detail.createDetailPane(sash);

        sash.setWeights(60, 40);
        return container;
    }

    private void createHistoryTable(Composite parent)
    {
        Table table = new Table(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.SINGLE);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);

        historyViewer = new TableViewer(table);
        historyViewer.setContentProvider(ArrayContentProvider.getInstance());

        addHistoryColumn(Messages.McpHistoryView_ColumnTime, 160, new ColumnLabelProvider()
        {
            @Override
            public String getText(Object element)
            {
                return element instanceof McpCallRecord r
                    ? TIME_FORMAT.format(Instant.ofEpochMilli(r.getTimestampMs())) : ""; //$NON-NLS-1$
            }
        });

        addHistoryColumn(Messages.McpHistoryView_ColumnMethodTool, 260, new ColumnLabelProvider()
        {
            @Override
            public String getText(Object element)
            {
                return element instanceof McpCallRecord r ? methodToolLabel(r) : ""; //$NON-NLS-1$
            }
        });

        addHistoryColumn(Messages.McpHistoryView_ColumnDuration, 90, new ColumnLabelProvider()
        {
            @Override
            public String getText(Object element)
            {
                return element instanceof McpCallRecord r ? r.getDurationMs() + " ms" : ""; //$NON-NLS-1$ //$NON-NLS-2$
            }
        });

        addHistoryColumn(Messages.McpHistoryView_ColumnStatus, 80, new ColumnLabelProvider()
        {
            @Override
            public String getText(Object element)
            {
                if (element instanceof McpCallRecord r)
                {
                    return HistoryFilters.isError(r)
                        ? Messages.McpHistoryView_StatusError : Messages.McpHistoryView_StatusOk;
                }
                return ""; //$NON-NLS-1$
            }

            @Override
            public Color getForeground(Object element)
            {
                if (element instanceof McpCallRecord r && HistoryFilters.isError(r))
                {
                    return table.getDisplay().getSystemColor(SWT.COLOR_RED);
                }
                return null;
            }
        });

        historyViewer.addSelectionChangedListener(event -> detail.updateDetail(historyViewer));
        historyViewer.setInput(tableRows);
    }

    private void addHistoryColumn(String header, int width, ColumnLabelProvider provider)
    {
        TableViewerColumn column = new TableViewerColumn(historyViewer, SWT.NONE);
        column.getColumn().setText(header);
        column.getColumn().setWidth(width);
        column.setLabelProvider(provider);
    }

    void refreshHistoryTable()
    {
        if (unavailable())
        {
            return;
        }
        tableRows.clear();
        tableRows.addAll(filters.collectFilteredRecords(history));
        // refresh() (not setInput) so the current row selection survives a live update.
        historyViewer.refresh();
        if (autoScroll)
        {
            revealLatest();
        }
        detail.updateDetail(historyViewer);
    }

    void revealLatest()
    {
        if (unavailable())
        {
            return;
        }
        Table table = historyViewer.getTable();
        int count = table.getItemCount();
        if (count > 0)
        {
            table.showItem(table.getItem(count - 1));
        }
    }

    // ------------------------------------------------------------- Formatting

    private static String methodToolLabel(McpCallRecord record)
    {
        String method = record.getMethod() != null ? record.getMethod() : ""; //$NON-NLS-1$
        String tool = record.getToolName();
        if (tool != null && !tool.isBlank())
        {
            return method.isEmpty() ? tool : method + " : " + tool; //$NON-NLS-1$
        }
        return method;
    }

    void setFocus()
    {
        if (historyViewer != null && !historyViewer.getControl().isDisposed())
        {
            historyViewer.getControl().setFocus();
        }
    }
}
