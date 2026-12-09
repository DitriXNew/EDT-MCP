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

    final Group group;
    final Label state;
    final Button start, stop, reindex, open;
    private final Actions actions;
    private List<StatusWatcher.Row> rows = List.of();

    IndexingStatusPanel(Composite parent, Actions actions, Runnable openView) {
        this.actions = actions;
        group = new Group(parent, SWT.NONE);
        group.setText(text("indexingStatus"));
        group.setToolTipText(text("indexingStatusTip"));
        group.setLayout(new GridLayout(4, false));
        state = new Label(group, SWT.WRAP);
        state.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));
        state.setText(text("unknown"));
        start = button("start", () -> run(actions::start));
        stop = button("stop", () -> run(actions::stop));
        reindex = button("reindex", () -> run(actions::reindex));
        open = button("openView", openView);
        update();
    }
    private Button button(String label, Runnable action) {
        var b = new Button(group, SWT.PUSH);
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
        group.layout(true);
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
