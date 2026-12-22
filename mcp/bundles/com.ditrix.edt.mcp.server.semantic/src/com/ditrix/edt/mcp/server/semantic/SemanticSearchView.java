// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.List;
import java.util.concurrent.Future;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.*;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.*;
import org.eclipse.ui.part.ViewPart;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

public final class SemanticSearchView extends ViewPart {
    private static final String QUERY_HINT = "queryHint";

    private Text query;
    private StyledText preview;
    ToolItem copyCall, copyPath, copyInfo, showAll, hybrid;
    private org.eclipse.jface.layout.TreeColumnLayout columns;
    private int confidenceWidth;
    private TreeColumn confidence;
    // Percent of the best dense score below which a hit is weak; read at each search from the preferences.
    java.util.function.IntSupplier cutoff = SemanticSearchView::configuredCutoff;
    private ToolItem projectFilter;
    private final Set<String> selectedProjects = new TreeSet<>();
    private List<String> indexedProjects = List.of();
    @Override public void init(IViewSite site, IMemento memento) throws PartInitException {
        super.init(site, memento);
        selectedProjects.addAll(UiState.projectFilter(memento));
    }
    @Override public void saveState(IMemento memento) {
        UiState.saveProjectFilter(memento, selectedProjects);
    }
    private Button follow, deprecated;
    private final Map<Source, Button> sources = new EnumMap<>(Source.class);
    private final Map<ModuleKind, Button> kinds = new EnumMap<>(ModuleKind.class);
    private Tree hits;
    // The preview shows a search's own explanation or error; a status refresh must not replace it.
    private boolean searchOutput;
    private org.eclipse.jface.resource.LocalResourceManager resources;
    private final Map<String, Image> images = new HashMap<>();
    private final Map<Source, Image> icons = new EnumMap<>(Source.class);
    private boolean denseRoute;
    private java.util.List<Hit> results = java.util.List.of(), found = java.util.List.of(); // NOSONAR read by listeners between searches
    private java.util.List<StatusWatcher.Row> status = java.util.List.of();
    private DebouncedQuery debounce;
    private Future<?> queryTask, previewTask;
    private long previewGeneration;
    private boolean programmatic; // NOSONAR guard read by the query modify listener
    private volatile boolean disposed;
    private Location similarLocation;
    private ISelectionListener selectionListener;
    private IPartListener2 activationListener;
    private IWorkbenchPage page;
    @Override public void createPartControl(Composite parent) {
        if (!PlatformUI.isWorkbenchRunning()) { return; }
        build(parent);
        page = getSite().getPage();
        selectionListener = this::editorSelection;
        page.addPostSelectionListener(selectionListener);
        activationListener = new IPartListener2() {
            @Override public void partActivated(IWorkbenchPartReference reference) {
                editorSelection(reference.getPart(false), null);
            }
        };
        page.addPartListener(activationListener);
        StatusWatcher.watchUntilDisposed(parent, this::projectsChanged);
    }
    void projectsChanged(java.util.List<StatusWatcher.Row> rows) {
        status = rows;
        var row = rows.stream().findFirst().orElse(null);
        if (row != null && row.status() != null) {
            var previous = indexedProjects;
            indexedProjects = row.status().coverage().codeLanguages().keySet().stream().sorted().toList();
            // No indexed project yet (cleared, first run): keep the saved filter instead of wiping it.
            boolean dropped = !indexedProjects.isEmpty() && selectedProjects.retainAll(indexedProjects);
            if (dropped || !indexedProjects.equals(previous) && !results.isEmpty()) {
                showHits(List.of());
                filtersChanged();
            }
            updateProjectFilter();
        }
        showStatus();
    }
    Set<String> chosenProjects() { return Set.copyOf(selectedProjects); }
    void chooseProject(String name, boolean checked) {
        if (name == null) { selectedProjects.clear(); }
        else if (checked) { selectedProjects.add(name); }
        else { selectedProjects.remove(name); }
        updateProjectFilter();
        filtersChanged();
    }
    private void updateProjectFilter() {
        projectFilter.setText(UiState.projectLabel(selectedProjects));
        projectFilter.setToolTipText(text("projectFilterTip") + (selectedProjects.isEmpty() ? "" : "\n" + String.join(", ", selectedProjects)));
        projectFilter.getParent().getParent().layout(true);
    }
    Menu projectMenu() {
        var menu = new Menu(projectFilter.getParent());
        var all = new MenuItem(menu, SWT.PUSH);
        all.setText(text("allProjects"));
        all.addListener(SWT.Selection, e -> chooseProject(null, false));
        for (String project : indexedProjects) {
            var item = new MenuItem(menu, SWT.CHECK);
            item.setText(project);
            item.setSelection(selectedProjects.contains(project));
            item.addListener(SWT.Selection, e -> chooseProject(project, item.getSelection()));
        }
        menu.addListener(SWT.Hide, e -> menu.getDisplay().asyncExec(() -> { if (!menu.isDisposed()) { menu.dispose(); } }));
        return menu;
    }
    void editorSelection(IWorkbenchPart part, org.eclipse.jface.viewers.ISelection selection) {
        if (!(part instanceof IEditorPart editor)) { return; }
        var file = SemanticUi.file(editor);
        if (file == null) { return; }
        if (!follow.getSelection()) { return; }
        var selected = SemanticUi.bslSelection(editor, selection);
        String value = selected == null || selected.getText() == null ? "" : selected.getText().strip();
        if (value.length() < 3) {
            return;
        }
        if (similarLocation == null && value.equals(query.getText().strip())) { return; }
        setQuery(value);
        schedule(value, true);
    }
    void build(Composite parent) { build(parent, List.of()); }
    void build(Composite parent, java.util.List<String> projects) {
        resources = new org.eclipse.jface.resource.LocalResourceManager(org.eclipse.jface.resource.JFaceResources.getResources(), parent);
        // One row: the query takes the width, a compact project selector sits on the right.
        parent.setLayout(new GridLayout(2, false));
        query = new Text(parent, SWT.SEARCH | SWT.ICON_CANCEL);
        query.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        query.setMessage(text(QUERY_HINT));
        var modeBar = new ToolBar(parent, SWT.FLAT | SWT.HORIZONTAL);
        hybrid = new ToolItem(modeBar, SWT.CHECK);
        hybrid.setImage(image("icons/opt-hybrid.png"));
        hybrid.setToolTipText(text("hybridTip"));
        indexedProjects = List.copyOf(projects);
        projectFilter = new ToolItem(modeBar, SWT.DROP_DOWN);
        projectFilter.setText(UiState.projectLabel(selectedProjects));
        projectFilter.setToolTipText(text("projectFilterTip") + (selectedProjects.isEmpty() ? "" : "\n" + String.join(", ", selectedProjects)));
        projectFilter.addListener(SWT.Selection, e -> {
            var menu = projectMenu();
            var bounds = projectFilter.getBounds();
            menu.setLocation(modeBar.toDisplay(bounds.x, bounds.y + bounds.height));
            menu.setVisible(true);
        });
        var filters = new Composite(parent, SWT.NONE);
        filters.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        // A grid of two rows, options and sources over module kinds, so the columns line up; every option has an icon.
        var filtersLayout = new GridLayout(Source.values().length + 2, false);
        filtersLayout.marginWidth = 0; filtersLayout.marginHeight = 0; filtersLayout.verticalSpacing = 2;
        filters.setLayout(filtersLayout);
        var options = filters;
        var modules = filters;
        follow = button(options, "follow", false);
        follow.setImage(image("icons/opt-follow.png"));
        deprecated = button(options, "includeDeprecated", true);
        deprecated.setImage(image("icons/opt-deprecated.png"));
        for (Source source : Source.values()) {
            var image = image(SemanticUi.iconPath(source));
            if (image != null) { icons.put(source, image); }
            var b = button(options, source.name(), true);
            b.setImage(image);
            sources.put(source, b);
        }
        for (ModuleKind kind : ModuleKind.values()) {
            var b = button(modules, kind.name(), true);
            b.setImage(image("icons/kind-" + kind.name() + ".png"));
            kinds.put(kind, b);
        }
        sources.values().forEach(SemanticSearchView::reserveCount);
        kinds.values().forEach(SemanticSearchView::reserveCount);
        var sash = new SashForm(parent, SWT.VERTICAL);
        sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
        var treeBox = new Composite(sash, SWT.NONE);
        columns = new org.eclipse.jface.layout.TreeColumnLayout();
        treeBox.setLayout(columns);
        hits = new Tree(treeBox, SWT.SINGLE | SWT.V_SCROLL | SWT.BORDER | SWT.FULL_SELECTION);
        hits.setHeaderVisible(true);
        var resultColumn = new TreeColumn(hits, SWT.LEFT);
        resultColumn.setText(text("resultColumn"));
        confidence = new TreeColumn(hits, SWT.RIGHT);
        confidence.setText(text("confidence"));
        confidence.setToolTipText(text("confidenceTip"));
        confidence.pack();
        columns.setColumnData(resultColumn, new org.eclipse.jface.viewers.ColumnWeightData(100, 120));
        confidenceWidth = Math.max(confidence.getWidth(), 60);
        showConfidence();
        hybrid.addListener(SWT.Selection, e -> filtersChanged());
        // Copy actions between the results and the preview.
        var bottom = new Composite(sash, SWT.NONE);
        var bottomLayout = new GridLayout(2, false); bottomLayout.marginWidth = 0; bottomLayout.marginHeight = 0; bottomLayout.verticalSpacing = 0;
        bottom.setLayout(bottomLayout);
        var actions = new ToolBar(bottom, SWT.FLAT | SWT.HORIZONTAL | SWT.RIGHT);
        actions.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        copyCall = copyItem(actions, image(SemanticUi.iconPath(Source.methods)), "copyCall",
            () -> SemanticUi.callText(results.get(selectedHit())));
        copyPath = copyItem(actions, sharedImage(ISharedImages.IMG_OBJ_FILE), "copyPath",
            () -> { var hit = results.get(selectedHit()); return SemanticUi.relativePath(hit, SemanticUi.projectLocation(hit.location().projectName())); });
        copyInfo = copyItem(actions, sharedImage(ISharedImages.IMG_TOOL_COPY), "copyInfo",
            () -> { var hit = results.get(selectedHit()); return SemanticUi.info(hit, SemanticUi.projectLocation(hit.location().projectName())); });
        var shownBar = new ToolBar(bottom, SWT.FLAT | SWT.HORIZONTAL | SWT.RIGHT);
        shownBar.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
        showAll = new ToolItem(shownBar, SWT.CHECK);
        showAll.setImage(sharedImage(ISharedImages.IMG_TOOL_FORWARD));
        showAll.setText(text("showAllLabel"));
        showAll.setEnabled(false);
        showAll.addListener(SWT.Selection, e -> { showHits(found, denseRoute); if (hits.getItemCount() > 0) { preview(); } });
        preview = new StyledText(bottom, SWT.READ_ONLY | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL | SWT.BORDER);
        preview.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
        preview.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
        sash.setWeights(55, 45);
        debounce = new DebouncedQuery((action, delay) -> {
            var display = query.getDisplay();
            display.timerExec(delay, action);
            return () -> display.timerExec(-1, action);
        });
        query.addModifyListener(e -> { if (!programmatic) { schedule(query.getText(), false); } });
        deprecated.addListener(SWT.Selection, e -> filtersChanged());
        sources.values().forEach(b -> b.addListener(SWT.Selection, e -> filtersChanged()));
        kinds.values().forEach(b -> b.addListener(SWT.Selection, e -> filtersChanged()));
        hits.addListener(SWT.Selection, e -> { updateCopyActions(); preview(); });
        hits.addListener(SWT.DefaultSelection, e -> {
            int i = selectedHit();
            if (i >= 0 && i < results.size()) { SemanticUi.open(getSite().getWorkbenchWindow(), results.get(i)); }
        });
    }
    // One image per icon key for the view's lifetime; null when the icon is absent.
    private Image image(String key) {
        return images.computeIfAbsent(key, k -> {
            var url = SemanticUi.iconUrl(k);
            if (url == null) { return null; }
            try { return resources.create(org.eclipse.jface.resource.ImageDescriptor.createFromURL(url)); }
            catch (RuntimeException e) { return null; }
        });
    }
    // The BSL outline icon (export state plus function/procedure overlay); the code icon without EDT's BSL UI.
    private Image methodImage(MethodHit method) {
        var keys = SemanticUi.methodIcon(method);
        String key = String.join("+", keys);
        if (images.containsKey(key)) { return images.get(key); }
        var base = SemanticUi.iconUrl(keys.get(0));
        var overlay = SemanticUi.iconUrl(keys.get(1));
        Image image;
        if (base == null || overlay == null) { image = image(SemanticUi.iconPath(Source.methods)); }
        else {
            try {
                image = resources.create(new org.eclipse.jface.viewers.DecorationOverlayIcon(
                    org.eclipse.jface.resource.ImageDescriptor.createFromURL(base),
                    org.eclipse.jface.resource.ImageDescriptor.createFromURL(overlay), org.eclipse.jface.viewers.IDecoration.TOP_LEFT));
            } catch (RuntimeException e) { image = image(SemanticUi.iconPath(Source.methods)); }
        }
        images.put(key, image);
        return image;
    }
    private static Button button(Composite parent, String key, boolean value) {
        var b = new Button(parent, SWT.CHECK); b.setText(text(key)); b.setSelection(value);
        b.setToolTipText(text(key + "Tip"));
        b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        return b;
    }
    // Room for a hit count, so the columns do not move when counts appear.
    private static void reserveCount(Button b) {
        String text = b.getText();
        b.setText(text + " (999)");
        ((GridData) b.getLayoutData()).widthHint = b.computeSize(SWT.DEFAULT, SWT.DEFAULT).x;
        b.setText(text);
    }
    void resetSearch() {
        debounce.reset();
        similarLocation = null;
        query.setMessage(text(QUERY_HINT));
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); queryTask = null; }
        if (previewTask != null) { previewTask.cancel(true); }
        previewGeneration++;
        showHits(java.util.List.of());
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
        query.setMessage(text(QUERY_HINT));
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); queryTask = null; }
        if (!selection && value.strip().length() < 3) {
            if (previewTask != null) { previewTask.cancel(true); }
            previewGeneration++;
            showHits(java.util.List.of());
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
        if (disposed || query.isDisposed() || service == null) { return; }
        var selectedKinds = chosen(kinds);
        var selectedSources = chosen(sources);
        // An empty method-kind selection disables methods, not the independent folder sources.
        if (selectedKinds.isEmpty()) { selectedSources.remove(Source.methods); }
        if (selectedSources.isEmpty()) {
            showHits(java.util.List.of()); return;
        }
        var request = new SearchRequest(chosenProjects(), query.getText().strip(), selectedKinds, Visibility.all,
            deprecated.getSelection(), selectedSources, 100, 0, hybrid.getSelection(), SemanticSearchService.MAX_TOP);
        var display = query.getDisplay();
        queryTask = submitQuery(id, () -> runQuery(id, service, request, similar, display));
    }
    // Runs on the search worker; the result or the failure is shown on the UI thread unless a newer search replaced it.
    private void runQuery(long id, KeywordSearchService service, SearchRequest request, Location similar, Display display) {
        try {
            java.util.function.BooleanSupplier superseded = () -> disposed || debounce.generation() != id;
            var result = similar == null ? service.search(request, superseded) : service.similar(request, similar, superseded);
            display.asyncExec(() -> showResult(id, request, result));
        } catch (Exception e) {
            display.asyncExec(() -> showFailure(id, e));
        }
    }
    private void showResult(long id, SearchRequest request, SearchResult result) {
        if (disposed || query.isDisposed() || debounce.generation() != id) { return; }
        if (previewTask != null) { previewTask.cancel(true); }
        previewGeneration++;
        showHits(result.hits(), result.coverage().message() != null && result.coverage().message().startsWith("Dense (KNN)"));
        if (hits.getItemCount() > 0) { preview(); return; }
        // Nothing found: say why in the preview area (not indexed, indexing, a folder source's problem).
        var why = new StringBuilder(text("noResults")).append("\n").append(UiState.summary(result.coverage()));
        for (var source : result.coverage().sources()) {
            if (source.source() != Source.methods && request.sources().contains(source.source())) {
                why.append("\n").append(text(source.source().name())).append(": ").append(source.detail());
            }
        }
        showSearchMessage(why.toString());
    }
    private void showFailure(long id, Exception e) {
        if (!disposed && !query.isDisposed() && debounce.generation() == id) {
            if (previewTask != null) { previewTask.cancel(true); }
            previewGeneration++;
            showHits(java.util.List.of());
            showSearchMessage(String.valueOf(e.getMessage()));
        }
    }
    Future<?> submitQuery(long id, Runnable search) {
        return SemanticUi.WORK.submit(() -> {
            if (debounce.generation() != id) { return; }
            search.run();
        });
    }
    void similar(String comment, Location location) {
        if (queryTask != null) { SemanticUi.cancelSearch(queryTask); }
        debounce.reset();
        similarLocation = comment == null ? location : null;
        setQuery(comment == null ? "" : comment);
        query.setMessage(comment == null ? text("similar") : text(QUERY_HINT));
        execute(debounce.generation(), similarLocation);
    }
    // With no results the preview area shows the project's state in one line, so an empty view explains itself.
    void showSearchMessage(String message) {
        preview.setText(message);
        searchOutput = true;
    }
    private void showStatus() {
        if (!results.isEmpty() || searchOutput) { return; }
        status.stream().findFirst().ifPresent(r ->
            preview.setText(r.status() == null ? String.valueOf(r.error()) : UiState.summary(r.status().coverage())));
    }
    // Confidence compares matches by meaning; a hybrid search ranks by words too, so the column is hidden.
    private void showConfidence() {
        boolean shown = denseRoute;
        columns.setColumnData(confidence, new org.eclipse.jface.viewers.ColumnPixelData(shown ? confidenceWidth : 0, shown, false));
        confidence.setResizable(shown);
        hits.getParent().layout(true);
    }
    boolean confidenceShown() { return confidence.getWidth() > 0; }
    static int configuredCutoff() {
        try { return SemanticPreferences.settings(SemanticPreferences.node()).minRelativeScore(); }
        catch (RuntimeException e) { return 80; }
    }
    // Hits grouped by metadata type and object, in rank order of each group's best hit; filters show their counts.
    // Dense hits below the cutoff share of the best score are hidden until "Show all" is pressed.
    void showHits(java.util.List<Hit> all) {
        showHits(all, all.stream().anyMatch(h -> SemanticUi.knnScore(h) != null)
            && all.stream().noneMatch(SemanticUi::hybrid));
    }
    void showHits(java.util.List<Hit> all, boolean appliedDenseRoute) {
        // A pending leaf preview must never land on replaced results.
        if (previewTask != null) { previewTask.cancel(true); }
        previewGeneration++;
        this.found = all;
        denseRoute = appliedDenseRoute;
        showConfidence();
        Double best = all.stream().map(SemanticUi::knnScore).filter(Objects::nonNull).max(Double::compare).orElse(null);
        int percent = denseRoute ? cutoff.getAsInt() : 0;
        long weak = all.stream().filter(h -> SemanticUi.weak(h, best, percent)).count();
        var shown = showAll.getSelection() ? all : all.stream().filter(h -> !SemanticUi.weak(h, best, percent)).toList();
        showAll.setEnabled(weak > 0);
        showAll.setText(weak > 0 ? text("showAllCount", weak) : text("showAllLabel"));
        showAll.setToolTipText(weak > 0 ? showAllTip(weak, percent) : null);
        showAll.getParent().getParent().layout(true);
        results = shown;
        searchOutput = false;
        hits.removeAll();
        preview.setText("");
        var nodes = new HashMap<java.util.List<String>, TreeItem>();
        var shared = SemanticUi.sharedFileNames(shown);
        TreeItem first = null;
        for (int i = 0; i < shown.size(); i++) {
            var path = SemanticUi.workspaceTreePath(shown.get(i));
            var identity = SemanticUi.workspaceTreeKey(shown.get(i));
            TreeItem parent = groupParent(nodes, path, identity, shared, shown.get(i));
            var leaf = parent == null ? new TreeItem(hits, SWT.NONE) : new TreeItem(parent, SWT.NONE);
            leaf.setText(path.get(path.size() - 1));
            leaf.setData(i);
            styleLeaf(leaf, shown.get(i), best, percent);
            if (first == null) { first = leaf; }
        }
        nodes.values().forEach(node -> node.setExpanded(true));
        if (first != null) { hits.setSelection(first); }
        updateCopyActions();
        var counts = SemanticUi.counts(shown);
        sources.forEach((source, button) -> button.setText(counted(source.name(), counts.get(source.name()), shown)));
        kinds.forEach((kind, button) -> button.setText(counted(kind.name(), counts.get(kind.name()), shown)));
        sources.values().iterator().next().getParent().layout();
    }
    // The group nodes above a hit, made on first use; returns the innermost one, or null for a top-level hit.
    private TreeItem groupParent(Map<List<String>, TreeItem> nodes, List<String> path, List<String> identity,
        Set<String> shared, Hit hit) {
        TreeItem parent = null;
        for (int level = 0; level < path.size() - 1; level++) {
            var key = identity.subList(0, level + 1);
            var node = nodes.get(key);
            if (node == null) {
                node = parent == null ? new TreeItem(hits, SWT.NONE) : new TreeItem(parent, SWT.NONE);
                node.setText(groupLabel(path, level, shared, hit));
                var keys = SemanticUi.groupIcons(hit);
                Image projectIcon = sharedImage(org.eclipse.ui.ide.IDE.SharedImages.IMG_OBJ_PROJECT);
                node.setImage(level == 0 ? projectImage(projectIcon) : image(keys.get(Math.min(level - 1, keys.size() - 1))));
                nodes.put(key, node);
            }
            parent = node;
        }
        return parent;
    }
    // A hit leaf's confidence, icon and, below the cutoff, muted colour.
    private void styleLeaf(TreeItem leaf, Hit hit, Double best, int percent) {
        leaf.setText(1, SemanticUi.confidence(hit, best));
        leaf.setImage(hit instanceof MethodHit method ? methodImage(method) : icons.get(hit.source()));
        if (SemanticUi.weak(hit, best, percent)) {
            leaf.setForeground(new Color(hits.getDisplay(), SemanticUi.muted(hits.getForeground().getRGB(), hits.getBackground().getRGB())));
        }
    }
    // The Show all tooltip, pressed or not, with the weak-hit count and the cutoff.
    private String showAllTip(long weak, int percent) {
        return text(showAll.getSelection() ? "showAllPressed" : "showAll", weak, percent);
    }
    // A group node's label: the workspace folders root, a file name shared by several folders with its folder, or the path segment.
    private static String groupLabel(List<String> path, int level, Set<String> shared, Hit hit) {
        if (level == 0 && path.get(level).isEmpty()) { return text("workspaceFolders"); }
        return level == 2 && shared.contains(path.get(level)) ? SemanticUi.fileWithFolder(hit) : path.get(level);
    }
    // The workbench's project icon, or this bundle's when the workbench has none.
    private Image projectImage(Image projectIcon) {
        return projectIcon == null ? image("icons/project.png") : projectIcon;
    }
    private static String counted(String key, Integer count, java.util.List<Hit> found) {
        if (found.isEmpty()) { return text(key); }
        return text(key) + " (" + (count == null ? 0 : count) + ")";
    }
    private static Image sharedImage(String id) {
        return PlatformUI.isWorkbenchRunning() ? PlatformUI.getWorkbench().getSharedImages().getImage(id) : null;
    }
    private ToolItem copyItem(ToolBar bar, Image image, String key, java.util.function.Supplier<String> text) {
        var item = new ToolItem(bar, SWT.PUSH);
        item.setImage(image);
        item.setText(text(key + "Label"));
        item.setToolTipText(text(key));
        item.setEnabled(false);
        item.addListener(SWT.Selection, e -> {
            if (selectedHit() < 0) { return; }
            String value = text.get();
            if (value == null) { return; }
            var clipboard = new org.eclipse.swt.dnd.Clipboard(bar.getDisplay());
            try {
                clipboard.setContents(new Object[] { value }, new org.eclipse.swt.dnd.Transfer[] { org.eclipse.swt.dnd.TextTransfer.getInstance() });
            } finally { clipboard.dispose(); }
        });
        return item;
    }
    private void updateCopyActions() {
        int i = selectedHit();
        copyCall.setEnabled(i >= 0 && results.get(i) instanceof MethodHit);
        copyPath.setEnabled(i >= 0);
        copyInfo.setEnabled(i >= 0);
    }
    int selectedHit() {
        var selection = hits.getSelection();
        return selection.length == 1 && selection[0].getData() instanceof Integer i ? i : -1;
    }
    private void preview() {
        // Invalidate the pending preview first: a group selection must not keep or receive a leaf's source.
        if (previewTask != null) { previewTask.cancel(true); }
        long id = ++previewGeneration;
        int i = selectedHit();
        if (i < 0 || i >= results.size()) { preview.setText(""); return; }
        Hit hit = results.get(i);
        var display = preview.getDisplay();
        previewTask = SemanticUi.WORK.submit(() -> {
            String body;
            try { body = SemanticUi.preview(hit); } catch (Exception e) { body = text("previewUnavailable") + "\n" + hit.text(); }
            String source = body;
            display.asyncExec(() -> {
                if (!disposed && !preview.isDisposed() && id == previewGeneration) {
                    preview.setText(source);
                    if (hit instanceof MethodHit) { preview.setStyleRanges(styles(source)); }
                    else if (hit instanceof TestHit) { preview.setStyleRanges(ranges(FolderChunker.gherkinTokens(source))); }
                }
            });
        });
    }
    private StyleRange[] styles(String source) { return ranges(BslHighlighter.tokens(source)); }
    // The 1C editor's classic palette on a light background, a lighter one on a dark background;
    // plain text keeps the theme's own colour.
    private StyleRange[] ranges(java.util.List<BslHighlighter.Token> tokens) {
        var display = preview.getDisplay();
        boolean dark = SemanticUi.dark(preview.getBackground().getRGB());
        var ranges = new ArrayList<StyleRange>();
        for (var token : tokens) {
            var rgb = SemanticUi.tokenColor(token.kind(), dark);
            ranges.add(new StyleRange(token.start(), token.length(), rgb == null ? null : new Color(display, rgb), null));
        }
        return ranges.toArray(StyleRange[]::new);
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
