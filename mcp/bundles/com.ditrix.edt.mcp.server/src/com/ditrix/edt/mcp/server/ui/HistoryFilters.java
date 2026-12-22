/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.RowData;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.DateTime;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;

import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallRecord;
import com.ditrix.edt.mcp.server.history.StatsAggregator;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/** Filter controls and matching shared by the history and statistics tables. */
final class HistoryFilters
{
    // History filter bar (all touched only on the UI thread).
    private Text methodFilterText;
    private Button errorsOnlyCheck;
    private Spinner minDurationSpinner;
    private Button intervalCheck;
    private DateTime fromDate;
    private DateTime fromTime;
    private DateTime toDate;
    private DateTime toTime;

    boolean toolsCallOnly;

    /** Refresh the table on edits. The statistics tab reads these controls when opened. */
    void createFilterBar(Composite parent, Runnable refreshHistoryTable)
    {
        Composite bar = new Composite(parent, SWT.NONE);
        RowLayout barLayout = new RowLayout(SWT.HORIZONTAL);
        barLayout.center = true;
        barLayout.wrap = true;
        barLayout.marginTop = 2;
        barLayout.marginBottom = 2;
        barLayout.marginLeft = 3;
        bar.setLayout(barLayout);
        bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        SelectionAdapter refreshOnChange = new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                refreshHistoryTable.run();
            }
        };

        Label methodLabel = new Label(bar, SWT.NONE);
        methodLabel.setText(Messages.McpHistoryView_FilterMethodLabel);

        methodFilterText = new Text(bar, SWT.BORDER | SWT.SEARCH);
        methodFilterText.setToolTipText(Messages.McpHistoryView_FilterMethodTooltip);
        methodFilterText.setMessage(Messages.McpHistoryView_FilterMethodPlaceholder);
        methodFilterText.setLayoutData(new RowData(160, SWT.DEFAULT));
        methodFilterText.addModifyListener(e -> refreshHistoryTable.run());

        errorsOnlyCheck = new Button(bar, SWT.CHECK);
        errorsOnlyCheck.setText(Messages.McpHistoryView_FilterErrorsOnlyLabel);
        errorsOnlyCheck.setToolTipText(Messages.McpHistoryView_FilterErrorsOnlyTooltip);
        errorsOnlyCheck.addSelectionListener(refreshOnChange);

        Label durationLabel = new Label(bar, SWT.NONE);
        durationLabel.setText(Messages.McpHistoryView_FilterMinDurationLabel);

        minDurationSpinner = new Spinner(bar, SWT.BORDER);
        minDurationSpinner.setMinimum(0);
        minDurationSpinner.setMaximum(Integer.MAX_VALUE);
        minDurationSpinner.setIncrement(50);
        minDurationSpinner.setPageIncrement(500);
        minDurationSpinner.setSelection(0);
        minDurationSpinner.setToolTipText(Messages.McpHistoryView_FilterMinDurationTooltip);
        minDurationSpinner.addSelectionListener(refreshOnChange);

        intervalCheck = new Button(bar, SWT.CHECK);
        intervalCheck.setText(Messages.McpHistoryView_FilterIntervalLabel);
        intervalCheck.setToolTipText(Messages.McpHistoryView_FilterIntervalTooltip);
        intervalCheck.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                setIntervalControlsEnabled(intervalCheck.getSelection());
                refreshHistoryTable.run();
            }
        });

        fromDate = new DateTime(bar, SWT.DATE | SWT.DROP_DOWN | SWT.BORDER);
        fromDate.addSelectionListener(refreshOnChange);
        fromTime = new DateTime(bar, SWT.TIME | SWT.BORDER);
        fromTime.setHours(0);
        fromTime.setMinutes(0);
        fromTime.setSeconds(0);
        fromTime.addSelectionListener(refreshOnChange);

        Label toLabel = new Label(bar, SWT.NONE);
        toLabel.setText(Messages.McpHistoryView_FilterIntervalTo);

        toDate = new DateTime(bar, SWT.DATE | SWT.DROP_DOWN | SWT.BORDER);
        toDate.addSelectionListener(refreshOnChange);
        toTime = new DateTime(bar, SWT.TIME | SWT.BORDER);
        toTime.setHours(23);
        toTime.setMinutes(59);
        toTime.setSeconds(59);
        toTime.addSelectionListener(refreshOnChange);

        // Interval filter defaults OFF -> the DateTime controls start disabled.
        setIntervalControlsEnabled(false);
    }

    private void setIntervalControlsEnabled(boolean enabled)
    {
        for (DateTime control : new DateTime[] {fromDate, fromTime, toDate, toTime})
        {
            if (control != null && !control.isDisposed())
            {
                control.setEnabled(enabled);
            }
        }
    }

    /**
     * Reads the current filter-bar state and returns the ring snapshot filtered by the
     * same AND predicate the history table uses ({@link #matchesFilters}). Shared by the
     * history table and the Statistics tab so the statistics reflect exactly the selected
     * tool/status/duration/time-window slice, not the whole ring. UI-thread only.
     *
     * @return the filtered records, oldest first
     */
    List<McpCallRecord> collectFilteredRecords(McpCallHistory history)
    {
        List<McpCallRecord> snapshot = history.snapshot();

        String textFilter = methodFilterText != null && !methodFilterText.isDisposed()
            ? methodFilterText.getText() : null;
        boolean errorsOnly = errorsOnlyCheck != null && !errorsOnlyCheck.isDisposed()
            && errorsOnlyCheck.getSelection();
        long minDurationMs = minDurationSpinner != null && !minDurationSpinner.isDisposed()
            ? minDurationSpinner.getSelection() : 0L;
        boolean intervalOn = intervalCheck != null && !intervalCheck.isDisposed()
            && intervalCheck.getSelection();
        long fromMs = Long.MIN_VALUE;
        long toMs = Long.MAX_VALUE;
        if (intervalOn)
        {
            fromMs = toEpochMillis(fromDate, fromTime, false);
            toMs = toEpochMillis(toDate, toTime, true);
        }
        TimeWindow window = new TimeWindow(intervalOn, fromMs, toMs);

        List<McpCallRecord> filtered = new ArrayList<>();
        for (McpCallRecord record : snapshot)
        {
            if (matchesFilters(record, toolsCallOnly, textFilter, errorsOnly, minDurationMs, window))
            {
                filtered.add(record);
            }
        }
        return filtered;
    }

    /**
     * The filter grouping key for a record: the tool name for a {@code tools/call}
     * with a non-blank tool, otherwise the JSON-RPC method. This mirrors the
     * package-private {@code StatsAggregator.keyOf} (which is not visible from this
     * package) so the method/tool substring filter matches the same key the
     * Statistics rows are grouped by; the two MUST stay in sync. A record with no
     * method at all yields {@link StatsAggregator#NON_TOOL_METHODS_KEY}, exactly as
     * {@code keyOf} does.
     *
     * @param record the record to key (never {@code null})
     * @return the grouping key, never {@code null}
     */
    static String statKey(McpCallRecord record)
    {
        // Delegates to the single source of truth so the substring filter's key and
        // the Statistics rows can never drift apart.
        return StatsAggregator.keyOf(record);
    }

    /**
     * UI error classifier for a whole record: {@code true} when its recorded response
     * is an error outcome per {@link StatsAggregator#isErrorRecord(McpCallRecord)}. A {@code null} record
     * is not an error. Shared by the Status column and the errors-only filter so the
     * two can never disagree.
     *
     * @param record the record to classify (may be {@code null})
     * @return {@code true} when the record's response represents an error outcome
     */
    static boolean isError(McpCallRecord record)
    {
        return StatsAggregator.isErrorRecord(record);
    }

    /**
     * The inclusive timestamp window {@code [fromMsInclusive, toMsInclusive]} of the history filter; when {@code on}
     * is {@code false} no record is filtered by its timestamp.
     */
    record TimeWindow(boolean on, long fromMsInclusive, long toMsInclusive)
    {
    }

    /**
     * Pure AND-composed predicate for one history row. Combines, in order: the
     * existing {@code tools/call}-only toggle, the case-insensitive method/tool
     * substring, the errors-only toggle, the minimum-duration threshold, and (only
     * when {@code intervalOn}) the inclusive timestamp window. Extracted as a static
     * so it is unit-testable without SWT.
     *
     * @param record the record to test; {@code null} never matches
     * @param toolsCallOnly when {@code true}, keep only {@code tools/call} exchanges
     * @param textFilter a case-insensitive substring the record's
     *            {@link #statKey(McpCallRecord)} must contain; {@code null}/blank means
     *            no text filter
     * @param errorsOnly when {@code true}, keep only records classified as an error
     *            outcome by {@link #isError(McpCallRecord)}
     * @param minDurationMs keep only records with {@code getDurationMs() >=} this
     * @param window the timestamp window, applied only when it is on
     * @return {@code true} when the record passes every active filter
     */
    static boolean matchesFilters(McpCallRecord record, boolean toolsCallOnly, String textFilter,
        boolean errorsOnly, long minDurationMs, TimeWindow window)
    {
        if (record == null)
        {
            return false;
        }
        if (toolsCallOnly && !McpConstants.METHOD_TOOLS_CALL.equals(record.getMethod()))
        {
            return false;
        }
        if (!matchesText(record, textFilter))
        {
            return false;
        }
        if (errorsOnly && !isError(record))
        {
            return false;
        }
        if (record.getDurationMs() < minDurationMs)
        {
            return false;
        }
        return !window.on() || inRange(record.getTimestampMs(), window.fromMsInclusive(), window.toMsInclusive());
    }

    private static boolean matchesText(McpCallRecord record, String textFilter)
    {
        return textFilter == null || textFilter.isBlank()
            || statKey(record).toLowerCase(Locale.ROOT).contains(textFilter.toLowerCase(Locale.ROOT));
    }

    private static boolean inRange(long timestamp, long from, long to)
    {
        return timestamp >= from && timestamp <= to;
    }

    /**
     * Combines a {@link SWT#DATE} widget and a {@link SWT#TIME} widget into an
     * epoch-millisecond instant in the system default time zone. The {@code endOfSecond}
     * flag rounds the millisecond field up to {@code 999} so an inclusive upper bound
     * covers the whole selected second (the widgets have second resolution).
     */
    private static long toEpochMillis(DateTime date, DateTime time, boolean endOfSecond)
    {
        Calendar cal = Calendar.getInstance();
        cal.clear();
        // DateTime.getMonth() is 0-based, matching Calendar's month field.
        cal.set(date.getYear(), date.getMonth(), date.getDay(),
            time.getHours(), time.getMinutes(), time.getSeconds());
        cal.set(Calendar.MILLISECOND, endOfSecond ? 999 : 0);
        return cal.getTimeInMillis();
    }
}
