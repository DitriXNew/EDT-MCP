// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import org.junit.Test;

public class SemanticWidgetsTest {
    @Test public void preferencePageSaveUsesSecureKeyPathAndKeepsInheritedSettings() throws Exception {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        var secureWrites = new java.util.ArrayList<String>();
        String property = "edt.mcp.semantic.bulkSessions";
        String previous = System.getProperty(property);
        System.setProperty(property, "1");
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "old-key", secureWrites::add, "");
            var key = java.util.Arrays.stream(root.getChildren()).filter(c -> c instanceof Text && (c.getStyle() & SWT.PASSWORD) != 0)
                .map(c -> (Text)c).findFirst().orElseThrow();
            var children = root.getChildren();
            Text bulk = null;
            for (int i = 0; i + 1 < children.length; i++) {
                if (children[i] instanceof Label label && label.getText().equals(UiMessages.text("BULK_SESSIONS"))) {
                    bulk = (Text) children[i + 1];
                    break;
                }
            }
            assertNotNull(bulk);
            assertEquals("1", bulk.getMessage());
            key.setText("new-key");
            bulk.setText("0");
            assertFalse("Invalid session count cannot be saved", page.performOk());
            assertTrue(secureWrites.isEmpty());
            bulk.setText("");
            assertTrue(page.performOk());
            assertEquals(java.util.List.of("new-key"), secureWrites);
            assertFalse(disk.containsKey("API_KEY"));
            assertFalse(disk.containsValue("new-key"));
            assertFalse("Untouched inherited value is not a preference", disk.containsKey("BULK_SESSIONS"));
            assertTrue(java.util.Arrays.stream(root.getChildren()).filter(c -> c instanceof Label)
                .map(c -> ((Label)c).getText()).anyMatch(v -> v.contains(property)));
        } finally {
            if (previous == null) { System.clearProperty(property); } else { System.setProperty(property, previous); }
            page.dispose(); shell.dispose(); if (own) { display.dispose(); }
        }
    }

    @Test public void followOffPreservesQueryAndSimilarModeSurvivesProjectCombo() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var view = new SemanticSearchView();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, java.util.List.of("base", "ext"));
            var children = content.getChildren();
            var project = (Combo) children[1];
            var query = (Text) children[3];
            assertTrue(view.selectionProject("ext")); // Empty view may follow active editor.
            query.setText("typed query");
            assertFalse(view.selectionProject("base"));
            assertEquals("ext", project.getText());
            var location = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("ext", "Module.bsl", 1, 1);
            view.similar("ext", null, location);
            assertEquals("", query.getText());
            assertEquals(UiMessages.text("similar"), query.getMessage());
            assertFalse(view.selectionProject("base"));
            project.select(0);
            project.notifyListeners(SWT.Selection, new Event());
            assertEquals("", query.getText());
            assertEquals(UiMessages.text("similar"), query.getMessage());
            query.setText("new query");
            assertEquals("", query.getMessage());
        } finally { view.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void statusWatcherRecoversAfterProjectEnumerationThrows() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var rows = new java.util.ArrayList<StatusWatcher.Row>();
        try (var watcher = new StatusWatcher(shell, rows::addAll, () -> {
            if (attempts.incrementAndGet() == 1) { throw new IllegalStateException("workspace startup"); }
            return java.util.List.of("recovered");
        }, name -> null, Runnable::run)) {
            watcher.refresh(); // Queue a refresh while the first worker's completion is pending.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (rows.isEmpty() && System.nanoTime() < deadline) { display.readAndDispatch(); }
            assertEquals(2, attempts.get());
            assertEquals("recovered", rows.get(0).project());
        } finally { shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void formEditorUsesAdaptedBslEditorAndSelection() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        try {
            var file = proxy(org.eclipse.core.resources.IFile.class, (obj, method, args) ->
                method.getName().equals("getFileExtension") ? "bsl" : null);
            var input = proxy(org.eclipse.ui.IEditorInput.class, (obj, method, args) ->
                method.getName().equals("getAdapter") && args[0] == org.eclipse.core.resources.IFile.class ? file : null);
            var selected = new org.eclipse.jface.text.TextSelection(0, 5);
            var editor = new org.eclipse.xtext.ui.editor.XtextEditor() {
                @Override public org.eclipse.ui.IEditorInput getEditorInput() { return input; }
                @Override public org.eclipse.jface.viewers.ISelectionProvider getSelectionProvider() {
                    return proxy(org.eclipse.jface.viewers.ISelectionProvider.class, (obj, method, args) ->
                        method.getName().equals("getSelection") ? selected : null);
                }
            };
            var form = proxy(org.eclipse.ui.IEditorPart.class, (obj, method, args) ->
                method.getName().equals("getAdapter") && args[0] == org.eclipse.xtext.ui.editor.XtextEditor.class
                    ? editor : null);
            assertSame(editor, SemanticUi.bslEditor(form));
            assertSame(file, SemanticUi.file(form));
            assertSame(selected, SemanticUi.bslSelection(form, org.eclipse.jface.viewers.StructuredSelection.EMPTY));
        } finally { if (own) { display.dispose(); } }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static void assumeDisplay() {
        assumeTrue("SWT UI tests require Windows or an available display",
            System.getProperty("os.name").startsWith("Windows") || System.getenv("DISPLAY") != null
                || System.getenv("WAYLAND_DISPLAY") != null);
    }

    @Test public void createsViewAndIndicatorWidgets() {
        assumeTrue("SWT UI tests require Windows or an available display",
            System.getProperty("os.name").startsWith("Windows") || System.getenv("DISPLAY") != null
                || System.getenv("WAYLAND_DISPLAY") != null);
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var view = new SemanticSearchView();
        var indicator = new SemanticStatusContribution();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, java.util.List.of("base"));
            assertTrue(content.getChildren().length >= 6);
            var status = indicator.build(shell, false);
            assertFalse(status.isDisposed());
            assertEquals(1, ((Composite)status).getChildren().length);
            assertNotNull(((Composite)status).getChildren()[0].getLayoutData());
        } finally {
            view.dispose();
            indicator.dispose();
            shell.dispose();
            if (own) { display.dispose(); }
        }
    }
}
