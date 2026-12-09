// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

/** Per-project indexing state with the run controls, shown on the preference page. */
final class IndexingStatusPanel {
    interface Actions {
        boolean available();
        void start(String project);
        void stop(String project);
        void reindex(String project);
    }
    static Actions of(java.util.function.Supplier<KeywordSearchService> service) {
        return new Actions() {
            @Override public boolean available() { return service.get() != null; }
            @Override public void start(String project) { service.get().start(project); }
            @Override public void stop(String project) { service.get().stop(project); }
            @Override public void reindex(String project) { service.get().reindex(project); }
        };
    }

    final Group group;
    final org.eclipse.swt.widgets.List projects;
    final Button start, stop, reindex, open;
    private final Actions actions;
    private List<StatusWatcher.Row> rows = List.of();

    IndexingStatusPanel(Composite parent, Actions actions, Runnable openView) {
        this.actions = actions;
        group = new Group(parent, SWT.NONE);
        group.setText(text("indexingStatus"));
        group.setLayout(new GridLayout(4, false));
        projects = new org.eclipse.swt.widgets.List(group, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL);
        var data = new GridData(SWT.FILL, SWT.FILL, true, true, 4, 1);
        data.heightHint = 80;
        projects.setLayoutData(data);
        projects.add(text("unknown"));
        projects.addListener(SWT.Selection, e -> update());
        start = button("start", () -> run(actions::start));
        stop = button("stop", () -> run(actions::stop));
        reindex = button("reindex", () -> run(actions::reindex));
        open = button("openView", openView);
        update();
    }
    private Button button(String label, Runnable action) {
        var b = new Button(group, SWT.PUSH);
        b.setText(text(label));
        b.addListener(SWT.Selection, e -> action.run());
        return b;
    }
    private void run(java.util.function.Consumer<String> action) {
        var row = selected();
        if (row == null || !actions.available()) { return; }
        String project = row.project();
        SemanticUi.async(group, () -> action.accept(project));
    }
    void show(List<StatusWatcher.Row> next) {
        if (projects.isDisposed()) { return; }
        var previous = selected();
        rows = List.copyOf(next);
        projects.removeAll();
        for (var row : rows) { projects.add(row.project() + " — " + SemanticStatusContribution.line(row)); }
        int index = previous == null ? -1
            : rows.stream().map(StatusWatcher.Row::project).toList().indexOf(previous.project());
        if (index < 0 && !rows.isEmpty()) { index = 0; }
        if (index >= 0) { projects.select(index); }
        update();
    }
    StatusWatcher.Row selected() {
        int index = projects.getSelectionIndex();
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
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
