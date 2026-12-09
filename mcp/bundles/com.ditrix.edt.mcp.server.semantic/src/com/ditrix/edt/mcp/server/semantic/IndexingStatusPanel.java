// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

/** Workspace indexing state with the run controls, shown on the preference page. */
final class IndexingStatusPanel {
    interface Actions {
        boolean available();
        void start();
        void stop();
        void reindex();
    }
    static Actions of(java.util.function.Supplier<KeywordSearchService> service) {
        return new Actions() {
            @Override public boolean available() { return service.get() != null; }
            @Override public void start() { service.get().start(); }
            @Override public void stop() { service.get().stop(); }
            @Override public void reindex() { service.get().reindex(); }
        };
    }

    static final int SUMMARY_LINES = 8;
    final Group group;
    private final org.eclipse.swt.widgets.Composite actionsColumn;
    final Label state;
    final Button start, stop, reindex, open;
    private final Actions actions;
    private List<StatusWatcher.Row> rows = List.of();

    IndexingStatusPanel(Composite parent, Actions actions, Runnable openView) {
        this.actions = actions;
        group = new Group(parent, SWT.NONE);
        group.setText(text("indexingStatus"));
        group.setToolTipText(text("indexingStatusTip"));
        // Statistics on the left, the actions stacked on the right: the column of buttons uses the
        // height the summary reserves.
        group.setLayout(new GridLayout(2, false));
        state = new Label(group, SWT.WRAP);
        var stateData = new GridData(SWT.FILL, SWT.TOP, true, false);
        // Room for the longest summary (state, two phases, three sources, a reason, wrapping): the dialog is sized at
        // creation, before the statistics arrive, and must not push the buttons out of view.
        var gc = new org.eclipse.swt.graphics.GC(state);
        try { stateData.heightHint = gc.getFontMetrics().getHeight() * SUMMARY_LINES; } finally { gc.dispose(); }
        stateData.widthHint = 200;
        state.setLayoutData(stateData);
        state.setText(text("unknown"));
        actionsColumn = new org.eclipse.swt.widgets.Composite(group, SWT.NONE);
        var column = new GridLayout(1, true);
        column.marginWidth = 0; column.marginHeight = 0;
        actionsColumn.setLayout(column);
        actionsColumn.setLayoutData(new GridData(SWT.END, SWT.TOP, false, false));
        start = button("start", () -> run(actions::start));
        stop = button("stop", () -> run(actions::stop));
        reindex = button("reindex", () -> run(actions::reindex));
        open = button("openView", openView);
        update();
    }
    private Button button(String label, Runnable action) {
        var b = new Button(actionsColumn, SWT.PUSH);
        b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        b.setText(text(label));
        b.setToolTipText(text(label + "Tip"));
        b.addListener(SWT.Selection, e -> action.run());
        return b;
    }
    private void run(Runnable action) {
        var row = selected();
        if (row == null || !actions.available()) { return; }
        SemanticUi.async(group, action);
    }
    void show(List<StatusWatcher.Row> next) {
        if (state.isDisposed()) { return; }
        rows = List.copyOf(next);
        var row = selected();
        state.setText(row == null ? text("unknown")
            : row.status() == null ? SemanticStatusContribution.line(row) : UiState.detail(row.status().coverage()));
        group.requestLayout();
        update();
    }
    StatusWatcher.Row selected() {
        return rows.isEmpty() ? null : rows.get(0);
    }
    private void update() {
        var row = selected();
        boolean ready = row != null && row.status() != null && actions.available();
        boolean running = ready && row.status().jobId() != null;
        start.setEnabled(ready && !running);
        stop.setEnabled(running);
        reindex.setEnabled(ready && !running);
    }
}
