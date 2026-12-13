/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

import com.ditrix.edt.mcp.server.history.McpCallRecord;

/** Selected history record and clipboard controls. */
final class HistoryDetailPane
{
    private Text detailText;
    private Button copyJsonButton;

    /**
     * The clipboard payload for the currently selected exchange: a single, VALID
     * pretty-printed JSON object {@code {"request": ..., "response": ...}} (each body
     * parsed back to JSON, or kept as a string value when it is truncated/non-JSON).
     * Copy-JSON copies exactly this. The detail Text control shows a separate,
     * human-readable two-section rendering ({@link HistoryExchange#buildDisplayText}); the two are kept
     * distinct so the pane can carry section headers while the clipboard stays valid JSON.
     */
    private String detailJson = ""; //$NON-NLS-1$

    private final HistoryExchange exchange = new HistoryExchange();

    void createDetailPane(Composite parent)
    {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(2, false);
        layout.marginWidth = 3;
        layout.marginHeight = 3;
        composite.setLayout(layout);

        Label header = new Label(composite, SWT.NONE);
        header.setText(Messages.McpHistoryView_DetailHeader);
        header.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        copyJsonButton = new Button(composite, SWT.PUSH);
        copyJsonButton.setText(Messages.McpHistoryView_CopyJson);
        copyJsonButton.setToolTipText(Messages.McpHistoryView_CopyJsonTooltip);
        copyJsonButton.setEnabled(false);
        copyJsonButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                copyDetailToClipboard();
            }
        });

        detailText = new Text(composite,
            SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        detailText.setFont(JFaceResources.getTextFont());
        GridData textData = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
        detailText.setLayoutData(textData);
    }

    // ------------------------------------------------------------- Detail pane

    void updateDetail(TableViewer historyViewer)
    {
        if (detailText == null || detailText.isDisposed())
        {
            return;
        }
        McpCallRecord record = selectedRecord(historyViewer);
        if (record == null)
        {
            if (!detailJson.isEmpty())
            {
                detailJson = ""; //$NON-NLS-1$
                detailText.setText(""); //$NON-NLS-1$
            }
            copyJsonButton.setEnabled(false);
            return;
        }
        copyJsonButton.setEnabled(true);
        String clipboardJson = exchange.buildClipboardJson(record);
        // Refresh only when the shown exchange actually changed, so typing into the
        // method filter (which re-runs refreshHistoryTable but keeps the selection)
        // does not reset the detail pane's scroll/caret to the top on every keystroke.
        if (clipboardJson.equals(detailJson))
        {
            return;
        }
        detailJson = clipboardJson;
        setDetailText(exchange.buildDisplayText(record));
    }

    private McpCallRecord selectedRecord(TableViewer historyViewer)
    {
        IStructuredSelection selection = historyViewer.getStructuredSelection();
        if (!selection.isEmpty() && selection.getFirstElement() instanceof McpCallRecord record)
        {
            return record;
        }
        return null;
    }

    private void setDetailText(String text)
    {
        // Display-only rendering. First turn JSON string-value escaped newlines
        // (\r\n, \n) into real line breaks so multi-line values (e.g. a BSL module
        // body) read naturally instead of showing literal "\n"; then normalise every
        // newline (Gson emits '\n' between tokens) to the platform delimiter so the
        // Text control on every OS renders breaks instead of control glyphs. The
        // Copy-JSON clipboard keeps the untouched, still-valid JSON (escapes intact).
        String rendered = renderEscapedNewlines(text);
        detailText.setText(rendered.replace("\n", Text.DELIMITER)); //$NON-NLS-1$
    }

    /**
     * Display-only transform: replaces JSON string-value escaped newline sequences
     * ({@code \r\n} then {@code \n}) with real line breaks so multi-line values read
     * naturally. Escaped backslashes ({@code \\}) are protected first, so a
     * JSON-encoded backslash immediately followed by {@code n}/{@code r} (e.g. a
     * Windows path serialized as {@code "C:\\node"}) is left intact instead of being
     * mis-rendered as a spurious line break. Never used for the clipboard, so the
     * copied text stays valid JSON.
     */
    static String renderEscapedNewlines(String text)
    {
        // A JSON-encoded escaped backslash ("\\") must not be read as the start of a
        // newline escape. Park every escaped backslash on a sentinel (the NUL char,
        // which pretty-printed JSON always emits as an escape, never literally),
        // unescape the genuine \r\n / \n sequences, then restore the escaped backslashes.
        final String sentinel = "\0"; //$NON-NLS-1$
        return text.replace("\\\\", sentinel) //$NON-NLS-1$
            .replace("\\r\\n", "\n") //$NON-NLS-1$ //$NON-NLS-2$
            .replace("\\n", "\n") //$NON-NLS-1$ //$NON-NLS-2$
            .replace(sentinel, "\\\\"); //$NON-NLS-1$
    }

    private void copyDetailToClipboard()
    {
        if (detailJson == null || detailJson.isEmpty())
        {
            return;
        }
        Clipboard clipboard = new Clipboard(detailText.getDisplay());
        try
        {
            clipboard.setContents(new Object[] {detailJson}, new Transfer[] {TextTransfer.getInstance()});
        }
        finally
        {
            clipboard.dispose();
        }
    }
}
