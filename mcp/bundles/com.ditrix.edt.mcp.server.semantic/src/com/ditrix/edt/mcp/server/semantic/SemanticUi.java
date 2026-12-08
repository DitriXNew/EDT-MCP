// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import java.nio.file.Path;
import org.eclipse.core.resources.*;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.*;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.xtext.ui.editor.XtextEditor;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

final class SemanticUi {
    static volatile String lastProject;
    static final String VIEW = SemanticPreferences.ID + ".view";
    static final ExecutorService WORK = Executors.newCachedThreadPool(r -> {
        var t = new Thread(r, "Semantic UI worker"); t.setDaemon(true); return t;
    });
    static void cancelSearch(Future<?> task) {
        // A sidecar protocol call must finish once sent. Interrupting it destroys the resident.
        if (task != null) { task.cancel(false); }
    }
    static KeywordSearchService service() {
        if (!PlatformUI.isWorkbenchRunning()) { return null; }
        return SemanticComponent.guiService();
    }
    static List<String> projects() {
        return Arrays.stream(ResourcesPlugin.getWorkspace().getRoot().getProjects())
            .filter(p -> p.isOpen() && p.getFolder("src").exists()).map(IProject::getName).sorted().toList();
    }
    static IFile file(IEditorPart editor) {
        var bsl = bslEditor(editor);
        return bsl == null ? null : bsl.getEditorInput().getAdapter(IFile.class);
    }
    static XtextEditor bslEditor(IEditorPart editor) {
        if (editor == null) { return null; }
        var adapted = editor instanceof XtextEditor xtext ? xtext
            : editor.getAdapter(XtextEditor.class);
        if (adapted == null) { return null; }
        var input = adapted.getEditorInput();
        var file = input == null ? null : input.getAdapter(IFile.class);
        return file != null && "bsl".equalsIgnoreCase(file.getFileExtension()) ? adapted : null;
    }
    static ITextSelection bslSelection(IEditorPart editor, org.eclipse.jface.viewers.ISelection fallback) {
        var bsl = bslEditor(editor);
        if (bsl == null) { return null; }
        var provider = bsl.getSelectionProvider();
        var selection = provider == null ? fallback : provider.getSelection();
        return selection instanceof ITextSelection text ? text : null;
    }
    static String activeProject(IWorkbenchWindow window) {
        var page = window == null ? null : window.getActivePage();
        var file = page == null ? null : file(page.getActiveEditor());
        return file == null ? null : file.getProject().getName();
    }
    static SearchRequest request(String project, String query, int limit) {
        return new SearchRequest(project, query, Set.of(), Visibility.all, true, Set.of(Source.methods), limit, 0);
    }
    static void async(Control owner, Runnable operation) {
        var display = owner.getDisplay();
        WORK.execute(() -> {
            try { operation.run(); }
            catch (Exception e) {
                display.asyncExec(() -> {
                    if (!owner.isDisposed()) { MessageDialog.openError(owner.getShell(), text("title"), String.valueOf(e.getMessage())); }
                });
            }
        });
    }
    static void clearCache(Control owner, Runnable refreshed) {
        var service = service();
        if (service == null) { return; }
        var display = owner.getDisplay();
        async(owner, () -> {
            CacheStatus status;
            try { status = service.cacheStatus(); }
            catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
            display.asyncExec(() -> {
                if (!owner.isDisposed() && MessageDialog.openConfirm(owner.getShell(), text("clearCache"), UiState.clearMessage(status))) {
                    async(owner, () -> {
                        try { service.clearCache(); }
                        catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
                        display.asyncExec(() -> { if (!owner.isDisposed()) { refreshed.run(); } });
                    });
                }
            });
        });
    }
    static SemanticSearchView show(IWorkbenchWindow window) {
        if (!PlatformUI.isWorkbenchRunning() || window == null || window.getActivePage() == null) { return null; }
        try {
            var view = (SemanticSearchView) window.getActivePage().showView(VIEW);
            view.setFocus();
            return view;
        } catch (PartInitException e) {
            MessageDialog.openError(window.getShell(), text("title"), e.getMessage());
            return null;
        }
    }
    static IFile file(Location location) {
        return ResourcesPlugin.getWorkspace().getRoot().getProject(location.projectName()).getFile("src/" + location.path());
    }
    static String preview(Hit hit) throws Exception {
        if (!(hit instanceof MethodHit)) { return hit.text(); }
        var location = hit.location();
        var file = file(location);
        if (!file.exists()) { return text("previewUnavailable") + "\n" + hit.text(); }
        try (var in = file.getContents()) {
            var lines = new String(in.readAllBytes(), java.nio.charset.Charset.forName(file.getCharset())).lines().toList();
            int from = Math.max(0, location.startLine() - 1);
            if (from >= lines.size() || location.endLine() > lines.size()) { return text("previewUnavailable") + "\n" + hit.text(); }
            return String.join("\n", lines.subList(from, Math.min(lines.size(), location.endLine())));
        }
    }
    static void open(IWorkbenchWindow window, Hit hit) {
        try {
            IEditorPart editor;
            if (hit instanceof MethodHit) {
                editor = IDE.openEditor(window.getActivePage(), file(hit.location()), true);
            } else {
                // This is an explicit GUI action, not a tool-supplied filesystem path.
                Path path = Path.of(hit.location().path());
                if (!java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || !path.equals(path.toRealPath())) {
                    throw new java.io.IOException(text("previewUnavailable"));
                }
                editor = IDE.openEditor(window.getActivePage(), path.toUri(), "org.eclipse.ui.DefaultTextEditor", true);
            }
            if (editor instanceof ITextEditor textEditor) {
                var document = textEditor.getDocumentProvider().getDocument(editor.getEditorInput());
                int line = hit.location().startLine() - 1;
                if (line >= 0 && line < document.getNumberOfLines()) {
                    textEditor.selectAndReveal(document.getLineOffset(line), 0);
                }
            }
        } catch (Exception e) { MessageDialog.openError(window.getShell(), text("title"), e.getMessage()); }
    }
    static String hitLabel(Hit hit) {
        if (hit instanceof MethodHit method) {
            String[] lines = method.text().split("\\R", 3);
            String call = lines[0].split(";", 2)[0];
            return call + (lines.length > 1 && !lines[1].isBlank() ? " — " + lines[1] : "")
                + (lines[0].contains("; non-exported") ? " [" + text("nonExported") + "]" : "")
                + (method.deprecated() ? " [" + text("deprecated") + "]" : "");
        }
        String title = hit instanceof DocumentationHit documentation ? String.join(" > ", documentation.headings())
            : hit instanceof TestHit test ? test.feature() + " > " + test.scenario() : "";
        return "[" + text(hit.source().name()) + "] " + title + " — " + hit.location().path();
    }
}
