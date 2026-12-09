// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import org.eclipse.swt.layout.*;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

public final class SemanticStatusContribution extends WorkbenchWindowControlContribution {
    private List<StatusWatcher.Row> rows = List.of();
    private StatusWatcher watcher;
    private String windowProject;
    @Override protected Control createControl(Composite parent) {
        return build(parent, org.eclipse.ui.PlatformUI.isWorkbenchRunning());
    }
    Control build(Composite parent, boolean workbench) {
        var container = new Composite(parent, SWT.NONE);
        var layout = new GridLayout(1, false);
        layout.marginWidth = 2; layout.marginHeight = 0; layout.verticalSpacing = 0;
        container.setLayout(layout);
        var canvas = new Canvas(container, SWT.NONE);
        var data = new GridData(SWT.FILL, SWT.FILL, false, true);
        data.widthHint = 220;
        // The MCP indicator's font: the shared toolbar row is only as tall as its text.
        var fontData = canvas.getFont().getFontData()[0];
        fontData.setHeight(Math.max(1, (int)(fontData.getHeight() * 0.9)));
        var font = new org.eclipse.swt.graphics.Font(canvas.getDisplay(), fontData);
        canvas.setFont(font);
        canvas.addDisposeListener(e -> font.dispose());
        // An empty Canvas prefers 64x64; ask for one text line instead.
        var measure = new org.eclipse.swt.graphics.GC(canvas);
        try { data.heightHint = measure.getFontMetrics().getHeight(); } finally { measure.dispose(); }
        canvas.setLayoutData(data);
        canvas.addPaintListener(e -> {
            var summary = summary();
            int height = canvas.getClientArea().height;
            int icon = Math.max(6, Math.min(height - 2, e.gc.getFontMetrics().getHeight() - 4));
            e.gc.setAntialias(SWT.ON);
            drawIcon(e.gc, kind(selected()), 2, (height - icon) / 2, icon);
            e.gc.setForeground(canvas.getForeground());
            var extent = e.gc.textExtent(summary);
            // Centred like the MCP indicator: the toolbar row can be shorter than the text, which then overflows evenly.
            e.gc.drawText(summary, 2 + icon + 4, (height - extent.y) / 2, true);
        });
        if (!workbench) { return container; }
        canvas.addListener(SWT.MouseDown, e -> {
            watcher.refresh();
            Menu menu = popup(canvas);
            menu.setLocation(canvas.toDisplay(e.x, e.y));
            menu.setVisible(true);
        });
        var window = getWorkbenchWindow();
        if (window != null) {
            org.eclipse.ui.ISelectionListener listener = (part, selection) -> {
                if (part instanceof org.eclipse.ui.IEditorPart editor) {
                    var file = SemanticUi.file(editor);
                    if (file != null) {
                        windowProject = file.getProject().getName();
                        SemanticUi.lastProject = windowProject;
                        if (!canvas.isDisposed()) { canvas.redraw(); }
                    }
                }
            };
            window.getSelectionService().addPostSelectionListener(listener);
            windowProject = SemanticUi.activeProject(window);
            SemanticUi.lastProject = windowProject;
            var activation = new org.eclipse.ui.IWindowListener() {
                @Override public void windowActivated(org.eclipse.ui.IWorkbenchWindow active) {
                    if (active == window) {
                        String project = SemanticUi.activeProject(active);
                        if (project != null) { windowProject = project; }
                        SemanticUi.lastProject = windowProject;
                        if (!canvas.isDisposed()) { canvas.redraw(); }
                    }
                }
                @Override public void windowDeactivated(org.eclipse.ui.IWorkbenchWindow inactive) {}
                @Override public void windowOpened(org.eclipse.ui.IWorkbenchWindow opened) {}
                @Override public void windowClosed(org.eclipse.ui.IWorkbenchWindow closed) {}
            };
            window.getWorkbench().addWindowListener(activation);
            canvas.addDisposeListener(e -> {
                window.getSelectionService().removePostSelectionListener(listener);
                window.getWorkbench().removeWindowListener(activation);
            });
        }
        watcher = new StatusWatcher(canvas, result -> {
            rows = result;
            canvas.setToolTipText(tooltip(rows));
            canvas.redraw();
        });
        return container;
    }
    // One short line per project; the full detail lives in the Semantic search view.
    static String tooltip(List<StatusWatcher.Row> rows) {
        return rows.stream().map(r -> r.project() + ": " + line(r)).collect(java.util.stream.Collectors.joining("\n"));
    }
    static String line(StatusWatcher.Row row) {
        if (row.status() == null) { return brief(row.error()); }
        var coverage = row.status().coverage();
        return UiState.shortState(coverage) + (coverage.problem() == null ? "" : " - " + brief(coverage.problem()));
    }
    // One line, bounded: a multi-line or very long error must not blow up the tooltip.
    static String brief(String text) {
        String flat = String.valueOf(text).replaceAll("\\s+", " ").strip();
        return flat.length() <= 80 ? flat : flat.substring(0, 79) + "\u2026";
    }
    private StatusWatcher.Row selected() { return select(rows, windowProject); }
    // The window's project, else a running job, else the first project with a status.
    static StatusWatcher.Row select(List<StatusWatcher.Row> rows, String windowProject) {
        if (rows.isEmpty()) { return null; }
        return rows.stream().filter(r -> r.project().equals(windowProject)).findFirst()
            .or(() -> rows.stream().filter(r -> r.status() != null && r.status().jobId() != null).findFirst())
            .or(() -> rows.stream().filter(r -> r.status() != null).findFirst())
            .orElse(rows.get(0));
    }
    private String summary() {
        var row = selected();
        if (row == null) { return text("title"); }
        if (row.status() == null) { return text("indicator", text("unknown")); }
        return text("indicator", UiState.shortState(row.status().coverage()));
    }
    enum Kind { IDLE, READY, RUNNING, REFRESHING, STOPPED, ERROR }
    static Kind kind(StatusWatcher.Row row) {
        if (row == null) { return Kind.IDLE; }
        if (row.status() == null) { return Kind.ERROR; }
        var coverage = row.status().coverage();
        if (coverage.problem() != null || coverage.message().contains("breaker open")) { return Kind.ERROR; }
        if (row.status().jobId() != null) {
            var keyword = coverage.keywordProgress();
            return keyword != null && keyword.state().startsWith("Automatic refresh") ? Kind.REFRESHING : Kind.RUNNING;
        }
        return switch (coverage.readiness()) {
            case ready -> Kind.READY;
            case stopped -> Kind.STOPPED;
            case indexing -> Kind.RUNNING;
            case notIndexed -> Kind.IDLE;
        };
    }
    // Play = indexing, two bars = stopped, circular arrow = automatic refresh, cross = error.
    static void drawIcon(org.eclipse.swt.graphics.GC gc, Kind kind, int x, int y, int size) {
        var display = gc.getDevice();
        int color = switch (kind) {
            case RUNNING, READY -> SWT.COLOR_DARK_GREEN;
            case REFRESHING -> SWT.COLOR_DARK_BLUE;
            case STOPPED -> SWT.COLOR_DARK_YELLOW;
            case ERROR -> SWT.COLOR_RED;
            case IDLE -> SWT.COLOR_DARK_GRAY;
        };
        var paint = ((org.eclipse.swt.widgets.Display) display).getSystemColor(color);
        gc.setBackground(paint); gc.setForeground(paint);
        gc.setLineWidth(Math.max(1, size / 6));
        switch (kind) {
            case RUNNING -> gc.fillPolygon(new int[] { x, y, x + size, y + size / 2, x, y + size });
            case STOPPED -> {
                int bar = Math.max(1, size / 3);
                gc.fillRectangle(x, y, bar, size);
                gc.fillRectangle(x + size - bar, y, bar, size);
            }
            case REFRESHING -> {
                gc.drawArc(x + 1, y + 1, size - 2, size - 2, 30, 280);
                int head = Math.max(2, size / 3);
                gc.fillPolygon(new int[] { x + size - head, y, x + size, y + head, x + size - head - 1, y + head });
            }
            case ERROR -> {
                gc.drawLine(x + 1, y + 1, x + size - 1, y + size - 1);
                gc.drawLine(x + size - 1, y + 1, x + 1, y + size - 1);
            }
            case READY, IDLE -> gc.fillOval(x + 1, y + 1, size - 2, size - 2);
        }
        gc.setLineWidth(1);
    }
    private Menu popup(Control owner) {
        var menu = new Menu(owner);
        var service = SemanticUi.service();
        for (var row : rows) {
            var entry = new MenuItem(menu, SWT.CASCADE);
            entry.setText(row.project() + " — " + line(row));
            var actions = new Menu(menu);
            entry.setMenu(actions);
            boolean running = row.status() != null && row.status().jobId() != null;
            add(actions, "start", !running && service != null, () -> SemanticUi.async(owner, () -> service.start(row.project())));
            add(actions, "stop", running && service != null, () -> SemanticUi.async(owner, () -> service.stop(row.project())));
            add(actions, "reindex", !running && service != null, () -> SemanticUi.async(owner, () -> service.reindex(row.project())));
            add(actions, "clearIndex", !running && service != null, () -> confirmClear(owner, row.project(), () -> service.clearIndex(row.project())));
        }
        new MenuItem(menu, SWT.SEPARATOR);
        add(menu, "clearCache", service != null, () -> SemanticUi.clearCache(owner, watcher::refresh));
        add(menu, "openView", true, () -> SemanticUi.show(getWorkbenchWindow()));
        menu.addListener(SWT.Hide, e -> owner.getDisplay().asyncExec(() -> { if (!menu.isDisposed()) { menu.dispose(); } }));
        return menu;
    }
    static void confirmClear(Control owner, String project, Runnable clear) {
        confirmClear(project, message -> org.eclipse.jface.dialogs.MessageDialog.openConfirm(owner.getShell(),
            text("clearIndex"), message), () -> SemanticUi.async(owner, clear));
    }
    static void confirmClear(String project, java.util.function.Predicate<String> confirm, Runnable dispatch) {
        if (confirm.test(text("confirmClearIndex", project))) { dispatch.run(); }
    }
    static void add(Menu menu, String label, boolean enabled, Runnable action) {
        var item = new MenuItem(menu, SWT.PUSH);
        item.setText(text(label)); item.setEnabled(enabled);
        item.addListener(SWT.Selection, e -> action.run());
    }
}
