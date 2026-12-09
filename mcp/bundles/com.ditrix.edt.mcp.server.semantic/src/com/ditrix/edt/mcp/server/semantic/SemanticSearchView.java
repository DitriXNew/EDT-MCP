// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.List;
import java.util.concurrent.Future;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.*;
import org.eclipse.ui.part.ViewPart;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

public final class SemanticSearchView extends ViewPart {
    private Text query, preview, readiness;
    private Combo project;
    private Button follow, deprecated, index;
    private final Map<Source, Button> sources = new EnumMap<>(Source.class);
    private final Map<ModuleKind, Button> kinds = new EnumMap<>(ModuleKind.class);
    private org.eclipse.swt.widgets.List hits;
    private java.util.List<Hit> results = java.util.List.of();
    private java.util.List<StatusWatcher.Row> status = java.util.List.of();
    private DebouncedQuery debounce;
    private Future<?> queryTask, previewTask;
    private long previewGeneration;
    private boolean programmatic;
    private volatile boolean disposed;
    private String lastQueryStatus;
    private Location similarLocation;
    private ISelectionListener selectionListener;
    private IPartListener2 activationListener;
    private IWorkbenchPage page;
    @Override public void createPartControl(Composite parent) {
        if (!PlatformUI.isWorkbenchRunning()) { return; }
        build(parent);
        page = getSite().getPage();
        selectProject(SemanticUi.activeProject(getSite().getWorkbenchWindow()));
        selectionListener = this::editorSelection;
        page.addPostSelectionListener(selectionListener);
        activationListener = new IPartListener2() {
            @Override public void partActivated(IWorkbenchPartReference reference) {
                editorSelection(reference.getPart(false), null);
            }
        };
        page.addPartListener(activationListener);
        new StatusWatcher(parent, this::projectsChanged);
    }
    void projectsChanged(java.util.List<StatusWatcher.Row> rows) {
            status = rows;
            String selected = project.getText();
            boolean listed = project.indexOf(selected) >= 0;
            project.setItems(rows.stream().map(StatusWatcher.Row::project).toArray(String[]::new));
            int position = project.indexOf(selected);
            if (position >= 0) { project.select(position); }
            else {
                if (project.getItemCount() > 0) { project.select(0); }
                // The searched project was closed or deleted: its hits must not stay under another project.
                if (listed && !selected.isBlank()) { resetSearch(); return; }
            }
            if (queryTask == null || queryTask.isDone() || rows.stream().anyMatch(r -> r.project().equals(project.getText())
                && r.status() != null && r.status().jobId() != null)) { showStatus(); }
    }
    void editorSelection(IWorkbenchPart part, org.eclipse.jface.viewers.ISelection selection) {
        if (!(part instanceof IEditorPart editor)) { return; }
        var file = SemanticUi.file(editor);
        if (file == null) { return; }
        boolean projectChanged = selectionProject(file.getProject().getName());
        if (!follow.getSelection()) { return; }
        var selected = SemanticUi.bslSelection(editor, selection);
        String value = selected == null || selected.getText() == null ? "" : selected.getText().strip();
        if (value.length() < 3) {
            if (projectChanged) { schedule(query.getText(), false); }
            return;
        }
        if (!projectChanged && similarLocation == null && value.equals(query.getText().strip())) { return; }
        setQuery(value);
        schedule(value, true);
    }
    void build(Composite parent) { build(parent, SemanticUi.projects()); }
    void build(Composite parent, java.util.List<String> projects) {
        // One row: a compact project selector, the query, then Start/Stop indexing.
        parent.setLayout(new GridLayout(5, false));
        new Label(parent, SWT.NONE).setText(text("project"));
        project = new Combo(parent, SWT.READ_ONLY);
        var projectData = new GridData(SWT.BEGINNING, SWT.CENTER, false, false);
        projectData.widthHint = 200;
        project.setLayoutData(projectData);
        project.setItems(projects.toArray(String[]::new));
        if (project.getItemCount() > 0) { project.select(0); }
        new Label(parent, SWT.NONE).setText(text("query"));
        query = new Text(parent, SWT.SEARCH | SWT.ICON_CANCEL);
        query.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        index = new Button(parent, SWT.PUSH);
        index.setText(text("start"));
        index.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
        var filters = new Composite(parent, SWT.NONE);
        filters.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 5, 1));
        filters.setLayout(new RowLayout(SWT.HORIZONTAL));
        follow = button(filters, "follow", false);
        deprecated = button(filters, "includeDeprecated", true);
        for (Source source : Source.values()) { sources.put(source, button(filters, source.name(), source == Source.methods)); }
        for (ModuleKind kind : ModuleKind.values()) { kinds.put(kind, button(filters, kind.name(), true)); }
        readiness = new Text(parent, SWT.READ_ONLY | SWT.WRAP | SWT.MULTI | SWT.V_SCROLL);
        var readyData = new GridData(SWT.FILL, SWT.CENTER, true, false, 5, 1);
        readyData.heightHint = 64; readiness.setLayoutData(readyData);
        var sash = new SashForm(parent, SWT.VERTICAL);
        sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 5, 1));
        hits = new org.eclipse.swt.widgets.List(sash, SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL | SWT.BORDER);
        preview = new Text(sash, SWT.READ_ONLY | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL | SWT.BORDER);
        preview.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
        sash.setWeights(55, 45);
        debounce = new DebouncedQuery((action, delay) -> {
            var display = query.getDisplay();
            display.timerExec(delay, action);
            return () -> display.timerExec(-1, action);
        });
        query.addModifyListener(e -> { if (!programmatic) { schedule(query.getText(), false); } });
        project.addListener(SWT.Selection, e -> { filtersChanged(); showStatus(); });
        index.addListener(SWT.Selection, e -> toggleIndexing());
        deprecated.addListener(SWT.Selection, e -> filtersChanged());
        sources.values().forEach(b -> b.addListener(SWT.Selection, e -> filtersChanged()));
        kinds.values().forEach(b -> b.addListener(SWT.Selection, e -> filtersChanged()));
        hits.addListener(SWT.Selection, e -> preview());
        hits.addListener(SWT.DefaultSelection, e -> {
            int i = hits.getSelectionIndex();
            if (i >= 0 && i < results.size()) { SemanticUi.open(getSite().getWorkbenchWindow(), results.get(i)); }
        });
    }
    private static Button button(Composite parent, String key, boolean value) {
        var b = new Button(parent, SWT.CHECK); b.setText(text(key)); b.setSelection(value); return b;
    }
    boolean selectionProject(String name) {
        return (follow.getSelection() || (results.isEmpty() && query.getText().isBlank() && similarLocation == null))
            && selectProject(name);
    }
    private boolean selectProject(String name) {
        if (name == null || project == null || name.equals(project.getText())) { return false; }
        if (project.indexOf(name) == -1) { project.add(name); }
        project.select(project.indexOf(name));
        resetSearch();
        return true;
    }
    void resetSearch() {
        debounce.reset();
        lastQueryStatus = null;
        similarLocation = null;
        query.setMessage("");
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); queryTask = null; }
        if (previewTask != null) { previewTask.cancel(true); }
        previewGeneration++;
        results = java.util.List.of();
        hits.removeAll(); preview.setText("");
        showStatus();
    }
    private void setQuery(String value) {
        programmatic = true;
        try { query.setText(value); } finally { programmatic = false; }
    }
    private void filtersChanged() {
        if (similarLocation == null) { schedule(query.getText(), false); return; }
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); }
        debounce.reset();
        execute(debounce.generation(), similarLocation);
    }
    private void schedule(String value, boolean selection) {
        similarLocation = null;
        query.setMessage("");
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); queryTask = null; }
        lastQueryStatus = null;
        if (!selection && value.strip().length() < 3) {
            if (previewTask != null) { previewTask.cancel(true); }
            previewGeneration++;
            results = java.util.List.of(); hits.removeAll(); preview.setText("");
            showStatus();
        }
        debounce.submit(value, selection, id -> execute(id, null));
    }
    private <T extends Enum<T>> Set<T> chosen(Map<T, Button> map) {
        var set = new HashSet<T>();
        map.forEach((key, button) -> { if (button.getSelection()) { set.add(key); } });
        return set;
    }
    private void execute(long id, Location similar) {
        var service = SemanticUi.service();
        if (disposed || query.isDisposed() || service == null || project.getText().isBlank()) { return; }
        var selectedKinds = chosen(kinds);
        var selectedSources = chosen(sources);
        // An empty method-kind selection disables methods, not the independent folder sources.
        if (selectedKinds.isEmpty()) { selectedSources.remove(Source.methods); }
        if (selectedSources.isEmpty()) {
            results = java.util.List.of(); hits.removeAll(); preview.setText(""); return;
        }
        var request = new SearchRequest(project.getText(), query.getText().strip(), selectedKinds, Visibility.all,
            deprecated.getSelection(), selectedSources, 100, 0);
        var display = query.getDisplay();
        readiness.setText(text("searching"));
        queryTask = submitQuery(id, () -> {
            try {
                java.util.function.BooleanSupplier superseded = () -> disposed || debounce.generation() != id;
                var result = similar == null ? service.search(request, superseded) : service.similar(request, similar, superseded);
                display.asyncExec(() -> {
                    if (disposed || query.isDisposed() || debounce.generation() != id) { return; }
                    if (previewTask != null) { previewTask.cancel(true); }
                    previewGeneration++;
                    results = result.hits();
                    hits.setItems(results.stream().map(SemanticUi::hitLabel).toArray(String[]::new));
                    lastQueryStatus = UiState.detail(result.coverage());
                    readiness.setText(lastQueryStatus);
                    for (var source : result.coverage().sources()) {
                        if (source.source() != Source.methods && request.sources().contains(source.source())) {
                            readiness.append("\n" + text(source.source().name()) + ": " + source.detail());
                        }
                    }
                    if (!results.isEmpty()) { hits.select(0); preview(); } else { preview.setText(""); }
                });
            } catch (Exception e) {
                display.asyncExec(() -> {
                    if (!disposed && !query.isDisposed() && debounce.generation() == id) {
                        if (previewTask != null) { previewTask.cancel(true); }
                        previewGeneration++;
                        results = java.util.List.of(); hits.removeAll(); preview.setText("");
                        readiness.setText(String.valueOf(e.getMessage()));
                    }
                });
            }
        });
    }
    Future<?> submitQuery(long id, Runnable search) {
        return SemanticUi.WORK.submit(() -> {
            if (debounce.generation() != id) { return; }
            search.run();
        });
    }
    void similar(String projectName, String comment, Location location) {
        selectProject(projectName);
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); }
        debounce.reset();
        lastQueryStatus = null;
        similarLocation = comment == null ? location : null;
        setQuery(comment == null ? "" : comment);
        query.setMessage(comment == null ? text("similar") : "");
        execute(debounce.generation(), similarLocation);
    }
    private void toggleIndexing() {
        var service = SemanticUi.service();
        String name = project.getText();
        if (service == null || name.isEmpty()) { return; }
        boolean stop = running();
        SemanticUi.async(index, () -> { if (stop) { service.stop(name); } else { service.start(name); } });
    }
    private boolean running() {
        return status.stream().anyMatch(r -> r.project().equals(project.getText()) && r.status() != null && r.status().jobId() != null);
    }
    private void showStatus() {
        index.setText(text(running() ? "stop" : "start"));
        index.setEnabled(project.getItemCount() > 0);
        index.getParent().layout();
        status.stream().filter(r -> r.project().equals(project.getText())).findFirst().ifPresent(r -> {
            String current = r.status() == null ? r.error() : UiState.detail(r.status().coverage());
            readiness.setText(lastQueryStatus != null && r.status() != null && r.status().jobId() == null
                ? current + "\n" + text("lastQuery") + ": " + lastQueryStatus : current);
        });
    }
    private void preview() {
        int i = hits.getSelectionIndex();
        if (i < 0 || i >= results.size()) { return; }
        if (previewTask != null) { previewTask.cancel(true); }
        long id = ++previewGeneration;
        Hit hit = results.get(i);
        var display = preview.getDisplay();
        previewTask = SemanticUi.WORK.submit(() -> {
            String body;
            try { body = SemanticUi.preview(hit); } catch (Exception e) { body = text("previewUnavailable") + "\n" + hit.text(); }
            String source = body;
            display.asyncExec(() -> { if (!disposed && !preview.isDisposed() && id == previewGeneration) { preview.setText(source); } });
        });
    }
    @Override public void setFocus() { if (query != null && !query.isDisposed()) { query.setFocus(); } }
    @Override public void dispose() {
        disposed = true;
        if (page != null && selectionListener != null) { page.removePostSelectionListener(selectionListener); }
        if (page != null && activationListener != null) { page.removePartListener(activationListener); }
        if (debounce != null) { debounce.reset(); }
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); }
        if (previewTask != null) { previewTask.cancel(true); }
        super.dispose();
    }
}
