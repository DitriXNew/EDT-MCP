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
    private AutoCloseable registration;
    private volatile boolean closed;
    private boolean running, pending;
    private final Runnable timer = this::refresh;
    StatusWatcher(Control control, Consumer<List<Row>> receiver) {
        this.control = control; this.receiver = receiver;
        display = control.getDisplay();
        var service = SemanticUi.service();
        if (service != null) { registration = service.listen(() -> { if (!closed && !display.isDisposed()) { display.asyncExec(this::refresh); } }); }
        control.addDisposeListener(e -> close());
        refresh();
    }
    void refresh() {
        if (closed || control.isDisposed()) { return; }
        display.timerExec(-1, timer);
        if (running) { pending = true; return; }
        var service = SemanticUi.service();
        if (service == null) { display.timerExec(2000, timer); return; }
        if (registration == null) { registration = service.listen(() -> { if (!closed && !display.isDisposed()) { display.asyncExec(this::refresh); } }); }
        running = true;
        SemanticUi.WORK.execute(() -> {
            var rows = new ArrayList<Row>();
            for (String project : SemanticUi.projects()) {
                try { rows.add(new Row(project, service.status(project), "")); }
                catch (RuntimeException e) { rows.add(new Row(project, null, String.valueOf(e.getMessage()))); }
            }
            display.asyncExec(() -> {
                if (closed || control.isDisposed()) { return; }
                running = false;
                receiver.accept(List.copyOf(rows));
                if (pending) { pending = false; refresh(); }
                else if (rows.stream().anyMatch(r -> r.status() != null && r.status().jobId() != null)) {
                    display.timerExec(1000, timer);
                }
            });
        });
    }
    @Override public void close() {
        closed = true;
        if (registration != null) { try { registration.close(); } catch (Exception ignored) {} }
    }
}
