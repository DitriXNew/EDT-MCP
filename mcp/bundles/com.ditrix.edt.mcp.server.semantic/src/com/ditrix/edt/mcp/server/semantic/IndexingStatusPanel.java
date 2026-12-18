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
            @Override public void start() { SemanticUi.confirmedStart(service.get(), false); }
            @Override public void stop() { service.get().stop(); }
            @Override public void reindex() { SemanticUi.confirmedStart(service.get(), true); }
        };
    }

    static final int SUMMARY_LINES = 9;
    final Group group;
    private final org.eclipse.swt.widgets.Composite actionsColumn;
    final Label state;
    final Button start, stop, reindex;
    private final Actions actions;
    private final int reserved;
    private List<StatusWatcher.Row> rows = List.of();

    IndexingStatusPanel(Composite parent, Actions actions) {
        this.actions = actions;
        group = new Group(parent, SWT.NONE);
        group.setText(text("indexingStatus"));
        group.setToolTipText(text("indexingStatusTip"));
        // Statistics on the left, the actions stacked on the right: the column of buttons uses the
        // height the summary reserves.
        group.setLayout(new GridLayout(2, false));
        state = new Label(group, SWT.WRAP);
        var stateData = new GridData(SWT.FILL, SWT.TOP, true, false);
        // Room for the longest summary (state, two phases, three sources, the swap fix, a reason): the dialog is sized
        // at creation, before the statistics arrive; a longer text still grows the label below the top-aligned buttons.
        var gc = new org.eclipse.swt.graphics.GC(state);
        try { reserved = gc.getFontMetrics().getHeight() * SUMMARY_LINES; } finally { gc.dispose(); }
        stateData.heightHint = reserved;
        stateData.widthHint = 200;
        state.setLayoutData(stateData);
        state.setText(text("unknown"));
        actionsColumn = new org.eclipse.swt.widgets.Composite(group, SWT.NONE);
        var column = new GridLayout(1, true);
        column.marginWidth = 0; column.marginHeight = 0;
        actionsColumn.setLayout(column);
        actionsColumn.setLayoutData(new GridData(SWT.END, SWT.TOP, false, false));
        var resources = new org.eclipse.jface.resource.LocalResourceManager(
            org.eclipse.jface.resource.JFaceResources.getResources(), group);
        start = button("start", "icons/run-start.png", resources, () -> run(actions::start));
        stop = button("stop", "icons/run-stop.png", resources, () -> run(actions::stop));
        reindex = button("reindex", "icons/run-reindex.png", resources, () -> run(actions::reindex));
        update();
    }
    private Button button(String label, String icon, org.eclipse.jface.resource.ResourceManager resources, Runnable action) {
        var b = new Button(actionsColumn, SWT.PUSH);
        b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        b.setText(text(label));
        var url = SemanticUi.iconUrl(icon);
        if (url != null) { b.setImage(resources.create(org.eclipse.jface.resource.ImageDescriptor.createFromURL(url))); }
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
        state.setText(stateText(row));
        var data = (GridData) state.getLayoutData();
        int width = state.getSize().x > 0 ? state.getSize().x : data.widthHint;
        data.heightHint = Math.max(reserved, state.computeSize(width, SWT.DEFAULT).y);
        group.requestLayout();
        update();
    }
    /** The status line for the selected row, or the unknown state when there is none. */
    private static String stateText(StatusWatcher.Row row) {
        if (row == null) { return text("unknown"); }
        return row.status() == null ? SemanticStatusContribution.line(row) : UiState.detail(row.status().coverage());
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
