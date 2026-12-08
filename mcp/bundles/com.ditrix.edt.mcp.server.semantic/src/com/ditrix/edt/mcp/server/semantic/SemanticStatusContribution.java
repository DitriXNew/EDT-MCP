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
        // An empty Canvas prefers 64x64; the status trim then grows past the window and the
        // centred text lands below the visible strip. Ask for one text line instead.
        var measure = new org.eclipse.swt.graphics.GC(canvas);
        try { data.heightHint = measure.getFontMetrics().getHeight(); } finally { measure.dispose(); }
        canvas.setLayoutData(data);
        canvas.addPaintListener(e -> {
            var summary = summary();
            e.gc.setForeground(canvas.getForeground());
            var extent = e.gc.textExtent(summary);
            e.gc.drawText(summary, 2, Math.max(0, (canvas.getClientArea().height - extent.y) / 2), true);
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
            canvas.setToolTipText(rows.stream().map(r -> r.project() + ": " +
                (r.status() == null ? r.error() : UiState.detail(r.status().coverage())))
                .collect(java.util.stream.Collectors.joining("\n\n")));
            canvas.redraw();
        });
        return container;
    }
    private String summary() {
        if (rows.isEmpty()) { return text("title"); }
        var active = rows.stream().filter(r -> r.status() != null && r.status().jobId() != null).findFirst();
        var row = rows.stream().filter(r -> r.project().equals(windowProject)).findFirst()
            .orElseGet(() -> active.orElse(rows.get(0)));
        if (row.status() == null) { return text("indicator", text("unknown")); }
        return text("indicator", UiState.shortState(row.status().coverage()));
    }
    private Menu popup(Control owner) {
        var menu = new Menu(owner);
        var service = SemanticUi.service();
        for (var row : rows) {
            var entry = new MenuItem(menu, SWT.CASCADE);
            entry.setText(row.project() + " — " + (row.status() == null ? row.error() : UiState.shortState(row.status().coverage())));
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
