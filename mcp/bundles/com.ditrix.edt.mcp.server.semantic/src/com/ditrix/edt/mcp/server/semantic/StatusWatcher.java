// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.function.Consumer;
import org.eclipse.swt.widgets.Control;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus;

final class StatusWatcher implements AutoCloseable {
    record Row(String project, IndexStatus status, String error) {}
    private final Control control;
    private final org.eclipse.swt.widgets.Display display;
    private final Consumer<List<Row>> receiver;
    private final java.util.function.Supplier<java.util.function.Supplier<IndexStatus>> statusSource;
    private final java.util.concurrent.Executor executor;
    private AutoCloseable registration;
    private volatile boolean closed;
    private boolean running, pending;
    private final Runnable timer = this::refresh;
    // The control disposal listener owns the watcher.
    @SuppressWarnings("resource")
    static void watchUntilDisposed(Control control, Consumer<List<Row>> receiver) {
        new StatusWatcher(control, receiver);
    }

    StatusWatcher(Control control, Consumer<List<Row>> receiver) {
        this.control = control; this.receiver = receiver;
        display = control.getDisplay();
        executor = SemanticUi.WORK;
        statusSource = () -> {
            var service = SemanticUi.service();
            if (service == null) { return null; }
            if (registration == null) {
                registration = service.listen(() -> {
                    if (!closed && !display.isDisposed()) { display.asyncExec(this::refresh); }
                });
            }
            return service::status;
        };
        control.addDisposeListener(e -> close());
        refresh();
    }
    StatusWatcher(Control control, Consumer<List<Row>> receiver,
        java.util.function.Supplier<IndexStatus> status, java.util.concurrent.Executor executor) {
        this.control = control; this.receiver = receiver;
        display = control.getDisplay();
        this.statusSource = () -> status; this.executor = executor;
        control.addDisposeListener(e -> close());
        refresh();
    }
    void refresh() {
        if (closed || control.isDisposed()) { return; }
        display.timerExec(-1, timer);
        if (running) { pending = true; return; }
        var status = statusSource.get();
        if (status == null) { display.timerExec(2000, timer); return; }
        running = true;
        executor.execute(() -> {
            var rows = new ArrayList<Row>();
            boolean failed = false;
            try {
                rows.add(workspaceRow(status));
            } catch (RuntimeException e) {
                failed = true;
            } finally {
                boolean retry = failed;
                List<Row> snapshot = List.copyOf(rows);
                if (!display.isDisposed()) { display.asyncExec(() -> deliver(retry, snapshot)); }
            }
        });
    }
    // On the UI thread: hands the rows to the receiver, then runs a pending refresh or schedules the next one.
    private void deliver(boolean retry, List<Row> snapshot) {
        if (closed || control.isDisposed()) { return; }
        running = false;
        try { if (!retry) { receiver.accept(snapshot); } }
        finally { scheduleNext(retry, snapshot); }
    }
    private void scheduleNext(boolean retry, List<Row> snapshot) {
        if (pending) { pending = false; refresh(); }
        else if (retry || snapshot.stream().anyMatch(r -> r.status() != null && r.status().jobId() != null)) {
            display.timerExec(1000, timer);
        } else if (snapshot.stream().anyMatch(r -> r.status() == null || r.status().coverage().message().contains("still loading"))) {
            // A project not ready at startup emits no event when it becomes ready.
            display.timerExec(5000, timer);
        }
    }
    /** The workspace row; a failed status read becomes a row carrying its message. */
    private static Row workspaceRow(java.util.function.Supplier<IndexStatus> status) {
        try { return new Row(UiMessages.text("workspace"), status.get(), ""); }
        catch (RuntimeException e) { return new Row(UiMessages.text("workspace"), null, String.valueOf(e.getMessage())); }
    }
    @Override public void close() {
        closed = true;
        if (!display.isDisposed()) { display.timerExec(-1, timer); }
        if (registration != null) { try { registration.close(); } catch (Exception ignored) { /* best effort: the watcher is closing anyway */ } }
    }
}
