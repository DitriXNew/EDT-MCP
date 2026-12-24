// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.List;
import java.nio.file.Path;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.SCOPES;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.PROVIDER;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.BULK_SESSIONS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.INTRA_THREADS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MODEL_DIR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.SIDECAR_DIR;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.DEVICE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.GPU_BATCH;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.REMOTE_PARALLELISM;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MODEL;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.URL;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.OUTPUT_DIM;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.TRUNCATE_DIM;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.REVISION;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.QUERY_TEMPLATE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.DOCUMENT_TEMPLATE;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.CHAIN;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.DOC_DIRS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.TEST_DIRS;
import static com.ditrix.edt.mcp.server.semantic.SemanticPreferences.MIN_RELATIVE_SCORE;

public final class SemanticPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {
    private static final String BUILTIN = "builtin";
    private static final String OPENAI = "openai";
    private static final String LOCAL_MODEL = "localModel";
    private static final String SECURE_ERROR = "secureError";
    private static final String SCOPE = "scope";
    private static final String CACHE = "cache";

    static final String DOCUMENTATION_URL = "https://github.com/DitriXNew/EDT-MCP/blob/master/docs/semantic-search.md";

    private final Map<String, Text> fields = new LinkedHashMap<>();
    private Button builtinRadio, openaiRadio, none, local;
    private Combo scopeCombo, device;
    private Text key;
    private Label cache, warningLabel; // NOSONAR widgets updated later by refresh and refreshWarnings
    Label gpu;
    private Map<String, String> env;
    private Composite root, builtinGroup, openaiGroup;
    private CTabFolder tabs;
    private CTabItem engineTab, connectionTab;
    IndexingStatusPanel status;
    private String originalKey, indexingBaseline;
    private Map<String, String> stored;
    private SemanticSettings inherited;
    private org.osgi.service.prefs.Preferences preferences;
    @FunctionalInterface interface KeyWriter { void write(String key) throws Exception; } // NOSONAR storage throws StorageException and IOException
    private KeyWriter keyWriter;
    // Asked when a save needs an EDT restart; null (widget tests) asks nothing.
    java.util.function.Consumer<String> restartPrompt;

    public SemanticPreferencePage() {
        // The workbench creates the page reflectively; its fields are filled in createContents.
    }

    @Override public void init(IWorkbench workbench) {
        // The page reads its state in createContents, so there is nothing to prepare here.
    }
    @Override protected Control createContents(Composite parent) {
        if (!PlatformUI.isWorkbenchRunning()) { return new Composite(parent, SWT.NONE); }
        String savedKey = null;
        try { savedKey = SemanticPreferences.apiKey(); } catch (Exception ignored) { /* Secure storage unavailable. */ }
        var control = build(parent, SemanticPreferences.node(), savedKey, ProviderFactory::storeApiKey,
            SemanticPreferences.nativeProblem());
        showGpu(GpuProbe.detect());
        restartPrompt = message -> SemanticUi.offerRestart(getShell(), text("title"), message);
        return control;
    }
    Control build(Composite parent, org.osgi.service.prefs.Preferences prefs, String savedKey,
        KeyWriter writer, String problem) {
        return build(parent, prefs, savedKey, writer, problem, System.getenv());
    }
    Control build(Composite parent, org.osgi.service.prefs.Preferences prefs, String savedKey,
        KeyWriter writer, String problem, Map<String, String> environment) {
        preferences = prefs;
        env = environment;
        keyWriter = writer;
        root = new Composite(parent, SWT.NONE);
        root.setLayout(new GridLayout(2, false));
        var documentation = new Link(root, SWT.NONE);
        documentation.setText("<a>" + text("documentationLink") + "</a>");
        documentation.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        documentation.addListener(SWT.Selection, e -> openDocumentation());
        documentation.setToolTipText(text("documentationLinkTip"));
        stored = SemanticPreferences.load(prefs);
        var settings = SemanticSettings.from(env, SemanticPreferences.explicit(stored));
        inherited = SemanticSettings.from(env);
        var effective = settings.environment();
        var values = stored;
        // Tabs; a provider's own tab exists only while that provider is selected.
        // CTabFolder, not the native TabFolder: the dark theme styles it (the native one paints white).
        tabs = new CTabFolder(root, SWT.BORDER | SWT.TOP);
        tabs.setSimple(true);
        tabs.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
        var generalPage = new Composite(tabs, SWT.NONE);
        generalPage.setLayout(new GridLayout(1, false));
        tab(text("generalTab"), generalPage).setToolTipText(text("generalTabTip"));
        tabs.setSelection(0);
        var provider = group(generalPage, "provider");
        builtinRadio = radio(provider, BUILTIN); builtinRadio.setEnabled(problem.isEmpty());
        openaiRadio = radio(provider, OPENAI); none = radio(provider, "none");
        if (!problem.isEmpty()) { new Label(provider, SWT.WRAP).setText(problem); }
        switch (settings.providerKind()) {
            case OPENAI -> openaiRadio.setSelection(true);
            case "none" -> none.setSelection(true);
            default -> builtinRadio.setSelection(true);
        }
        for (var radio : List.of(builtinRadio, openaiRadio, none)) { radio.addListener(SWT.Selection, e -> updateZones()); }
        builtinGroup = section(tabs, "builtinGroup");
        builtinGroup.setVisible(false);
        tip(new Label(builtinGroup, SWT.NONE), DEVICE).setText(text(DEVICE));
        var deviceRow = new Composite(builtinGroup, SWT.NONE);
        var rowLayout = new GridLayout(2, false); rowLayout.marginWidth = 0; rowLayout.marginHeight = 0;
        deviceRow.setLayout(rowLayout);
        deviceRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        device = new Combo(deviceRow, SWT.READ_ONLY);
        tip(device, DEVICE);
        gpu = new Label(deviceRow, SWT.NONE);
        gpu.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        device.setItems(new String[] {"auto", "cpu", "gpu"});
        device.select(List.of("auto", "cpu", "gpu").indexOf(settings.device()));
        field(builtinGroup, GPU_BATCH, hint(GPU_BATCH, inherited), values, false);
        field(builtinGroup, BULK_SESSIONS, hint(BULK_SESSIONS, inherited), values, false);
        field(builtinGroup, INTRA_THREADS, hint(INTRA_THREADS, inherited), values, false);
        field(builtinGroup, SIDECAR_DIR, "", values, false);
        tip(new Label(builtinGroup, SWT.NONE), LOCAL_MODEL).setText(text("modelSource"));
        local = new Button(builtinGroup, SWT.CHECK); local.setText(text(LOCAL_MODEL)); tip(local, LOCAL_MODEL);
        local.setSelection(effective.containsKey(SemanticPreferences.PREFIX + MODEL_DIR));
        field(builtinGroup, MODEL_DIR, "", values, false);
        local.addListener(SWT.Selection, e -> {
            if (!local.getSelection() && inherited.environment().containsKey(SemanticPreferences.PREFIX + MODEL_DIR)) {
                fields.get(MODEL_DIR).setText("");
                local.setSelection(true);
            }
            updateZones();
        });
        openaiGroup = section(tabs, "openaiGroup");
        openaiGroup.setVisible(false);
        field(openaiGroup, URL, hint(URL, inherited), values, false);
        tip(new Label(openaiGroup, SWT.NONE), "apiKey").setText(text("apiKey"));
        key = new Text(openaiGroup, SWT.BORDER | SWT.PASSWORD);
        key.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        key.setMessage(text("apiKeyHint"));
        originalKey = savedKey;
        if (savedKey != null) { key.setText(savedKey); }
        else { setErrorMessage(text(SECURE_ERROR)); }
        for (String id : List.of(MODEL, TIMEOUT_SECONDS, REMOTE_PARALLELISM, QUERY_TEMPLATE, DOCUMENT_TEMPLATE, CHAIN,
            OUTPUT_DIM, TRUNCATE_DIM, REVISION)) {
            field(openaiGroup, id, hint(id, inherited), values, false);
        }
        // Any field that feeds a model hint refreshes them, including when an override is cleared.
        for (String id : List.of(MODEL, OUTPUT_DIM, QUERY_TEMPLATE, DOCUMENT_TEMPLATE, CHAIN, TRUNCATE_DIM)) {
            fields.get(id).addModifyListener(e -> refreshModelHints());
        }
        var indexing = section(generalPage, "indexingGroup");
        tip(new Label(indexing, SWT.NONE), SCOPE).setText(text(SCOPE));
        scopeCombo = new Combo(indexing, SWT.READ_ONLY);
        tip(scopeCombo, SCOPE);
        scopeCombo.setItems(new String[] { text("scopeDefault"), text("scopeExported"), text("scopeAll") });
        scopeCombo.select(Math.max(0, List.of(SemanticSettings.SCOPE_DEFAULT, "exported", "all")
            .indexOf(effective.getOrDefault(SemanticPreferences.PREFIX + SCOPES, SemanticSettings.SCOPE_DEFAULT))));
        field(indexing, DOC_DIRS, "", values, true);
        field(indexing, TEST_DIRS, "", values, true);
        var rules = new Label(indexing, SWT.WRAP);
        var rulesData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
        rulesData.widthHint = 300;
        rules.setLayoutData(rulesData);
        rules.setText(text("folderRules"));
        // Say at once, before Apply, that an edited scope or folder list needs an indexing pass.
        indexingBaseline = indexingInput();
        scopeCombo.addListener(SWT.Selection, e -> indexingEdited());
        fields.get(DOC_DIRS).addModifyListener(e -> indexingEdited());
        fields.get(TEST_DIRS).addModifyListener(e -> indexingEdited());
        var search = section(generalPage, "searchGroup");
        field(search, MIN_RELATIVE_SCORE, hint(MIN_RELATIVE_SCORE, inherited), values, false);
        var cacheGroup = group(generalPage, CACHE);
        updateZones();
        cache = new Label(cacheGroup, SWT.NONE); cache.setText(text("unknown")); tip(cache, CACHE);
        button(cacheGroup, "exportCache", () -> transfer(true));
        button(cacheGroup, "importCache", () -> transfer(false));
        button(cacheGroup, "clearCache", () -> SemanticUi.clearCache(root, this::refresh));
        new Label(generalPage, SWT.WRAP).setText(text("restart"));
        status = new IndexingStatusPanel(root, IndexingStatusPanel.of(SemanticUi::service));
        status.group.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        if (PlatformUI.isWorkbenchRunning()) { StatusWatcher.watchUntilDisposed(status.group, status::show); }
        warningLabel = new Label(root, SWT.WRAP);
        warningLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        refreshWarnings(settings);
        refreshModelHints();
        refresh();
        return root;
    }
    // What device=auto will pick, found off the UI thread with the sidecar's own adapter enumeration.
    void showGpu(java.util.concurrent.CompletableFuture<String> verdict) {
        gpu.setText(text("gpuDetecting"));
        verdict.thenAccept(text -> root.getDisplay().asyncExec(() -> {
            if (!gpu.isDisposed()) { gpu.setText(text); gpu.setToolTipText(text); gpu.getParent().layout(); }
        }));
    }
    private static void openDocumentation() {
        try {
            PlatformUI.getWorkbench().getBrowserSupport().getExternalBrowser()
                .openURL(java.net.URI.create(DOCUMENTATION_URL).toURL());
        } catch (Exception e) {
            org.eclipse.core.runtime.Platform.getLog(org.osgi.framework.FrameworkUtil.getBundle(SemanticPreferencePage.class))
                .warn("Cannot open semantic search documentation", e);
        }
    }
    private String indexingInput() {
        return scopeCombo.getSelectionIndex() + "|" + folders(DOC_DIRS) + "|" + folders(TEST_DIRS);
    }
    private String folders(String id) {
        return String.join(java.io.File.pathSeparator, fields.get(id).getText().lines().map(String::strip).filter(v -> !v.isEmpty()).toList());
    }
    private void indexingEdited() {
        setMessage(indexingInput().equals(indexingBaseline) ? null : text("foldersEdited"),
            org.eclipse.jface.dialogs.IMessageProvider.WARNING);
    }
    private void refreshWarnings(SemanticSettings settings) {
        boolean secure = !key.getText().isBlank();
        var warnings = settings.inheritedProblems();
        warningLabel.setText(warnings.isEmpty() ? "" : text("inheritedWarnings") + "\n" + String.join("\n", warnings));
        ((GridData)warningLabel.getLayoutData()).exclude = warnings.isEmpty();
        warningLabel.setVisible(!warnings.isEmpty());
        key.setToolTipText(text("apiKeyTip") + (secure ? "\n\n" + text("secureKeySource") : ""));
        root.layout(true, true);
    }
    // Every control explains itself on hover: the text of its key plus "Tip".
    private static <T extends Control> T tip(T control, String key) {
        control.setToolTipText(text(key + "Tip"));
        return control;
    }
    private Composite group(Composite parent, String label) {
        var group = new Group(parent, SWT.NONE); group.setText(text(label)); tip(group, label);
        if (parent.getLayout() instanceof GridLayout) { group.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false)); }
        group.setLayout(new RowLayout(SWT.HORIZONTAL)); return group;
    }
    private Composite section(Composite parent, String label) {
        var group = new Group(parent, SWT.NONE); group.setText(text(label)); tip(group, label);
        if (parent.getLayout() instanceof GridLayout) { group.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false)); }
        group.setLayout(new GridLayout(2, false)); return group;
    }
    private CTabItem tab(String label, Control control) { return tab(label, control, tabs.getItemCount()); }
    private CTabItem tab(String label, Control control, int index) {
        var item = new CTabItem(tabs, SWT.NONE, index); item.setText(label); item.setControl(control); return item;
    }
    // The input hint: the value in effect when the field stays empty (a format example where there is none).
    static String hint(String id, SemanticSettings settings) {
        return switch (id) {
            case TIMEOUT_SECONDS -> Long.toString(settings.embeddingTimeout().toSeconds());
            case REMOTE_PARALLELISM -> Integer.toString(settings.remoteParallelism());
            case GPU_BATCH -> Integer.toString(settings.gpuBatch());
            case MIN_RELATIVE_SCORE -> Integer.toString(settings.minRelativeScore());
            case BULK_SESSIONS -> Integer.toString(settings.bulkSessions());
            case INTRA_THREADS -> Integer.toString(settings.intraThreads());
            default -> hint(id, settings.environment());
        };
    }
    // Mirrors ProviderFactory.create over validated settings: a set value wins, except that a known
    // model always brings its own output dimension.
    static String hint(String id, Map<String, String> environment) {
        String model = environment.getOrDefault(SemanticPreferences.PREFIX + MODEL, ProviderDescriptor.USER2.model());
        var known = java.util.stream.Stream.of(ProviderDescriptor.USER2, ProviderDescriptor.E5)
            .filter(d -> d.model().equals(model)).findFirst();
        String set = environment.get(SemanticPreferences.PREFIX + id);
        if (id.equals(OUTPUT_DIM)) {
            return known.map(d -> Integer.toString(d.outputDim())).orElse(set != null ? set : "1536");
        }
        if (set != null) { return set; }
        return switch (id) {
            case URL -> "http://localhost:1234/v1";
            case MODEL -> ProviderDescriptor.USER2.model();
            case QUERY_TEMPLATE -> known.map(ProviderDescriptor::queryTemplate).orElse(text("templateHint"));
            case DOCUMENT_TEMPLATE -> known.map(ProviderDescriptor::documentTemplate).orElse(text("templateHint"));
            case CHAIN -> known.map(ProviderDescriptor::chain).orElse("endpoint");
            case TRUNCATE_DIM -> known.map(d -> Integer.toString(d.truncateDim()))
                .orElse(environment.getOrDefault(SemanticPreferences.PREFIX + OUTPUT_DIM, "1536"));
            case REVISION -> text("revisionHint");
            default -> "";
        };
    }
    private static final List<String> MODEL_HINTS = List.of(QUERY_TEMPLATE, DOCUMENT_TEMPLATE, CHAIN, OUTPUT_DIM, TRUNCATE_DIM);
    // The model-dependent hints follow the form as typed: the raw environment and system properties plus
    // the form, validated afresh as Apply would, so a dimension invalid for the typed model is dropped.
    private void refreshModelHints() {
        var prefixed = new HashMap<String, String>();
        fields.forEach((id, field) -> {
            if (!field.getText().isBlank() && !id.endsWith("_DIRS")) { prefixed.put(SemanticPreferences.PREFIX + id, field.getText().strip()); }
        });
        // These hints describe the OpenAI-compatible tab, whose values apply only to that provider.
        prefixed.put(SemanticPreferences.PREFIX + PROVIDER, OPENAI);
        SemanticSettings validated;
        try { validated = SemanticSettings.from(env, SemanticPreferences.explicit(prefixed)); }
        catch (RuntimeException e) { validated = inherited; }
        var environment = validated.environment();
        for (String id : MODEL_HINTS) {
            var field = fields.get(id);
            String hint = hint(id, environment);
            field.setMessage(hint);
            field.setToolTipText(inheritedTip(id, hint, validated));
        }
    }
    // Only the selected provider's zone is editable; dormant values are still kept and saved.
    private void updateZones() {
        engineTab = toggle(engineTab, builtinRadio.getSelection(), "builtinGroup", builtinGroup);
        connectionTab = toggle(connectionTab, openaiRadio.getSelection(), "openaiGroup", openaiGroup);
        for (var child : builtinGroup.getChildren()) {
            child.setEnabled(builtinRadio.getSelection() && (child != fields.get(MODEL_DIR) || local.getSelection()));
        }
        for (var child : openaiGroup.getChildren()) {
            child.setEnabled(openaiRadio.getSelection() && (child != key || originalKey != null));
        }
    }
    private CTabItem toggle(CTabItem item, boolean show, String label, Composite control) {
        if (show && item == null) { var created = tab(text(label), control, 1); created.setToolTipText(text(label + "Tip")); return created; }
        if (!show && item != null) { item.dispose(); control.setVisible(false); return null; }
        return item;
    }
    private Button radio(Composite parent, String label) {
        var b = new Button(parent, SWT.RADIO); b.setText(text(label)); return tip(b, label);
    }
    private void button(Composite parent, String label, Runnable action) {
        var b = new Button(parent, SWT.PUSH); b.setText(text(label)); tip(b, label); b.addListener(SWT.Selection, e -> action.run());
    }
    private void field(Composite parent, String id, String fallback, Map<String, String> values, boolean multi) {
        Label result = null;
        Button check = null;
        if (multi) {
            // A folder field is one block: caption, Check result and button on top, the full-width field below.
            var row = new Composite(parent, SWT.NONE);
            row.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
            var layout = new GridLayout(3, false);
            layout.marginWidth = 0;
            layout.marginHeight = 0;
            row.setLayout(layout);
            tip(new Label(row, SWT.NONE), id).setText(text(id));
            result = new Label(row, SWT.RIGHT);
            result.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
            check = new Button(row, SWT.PUSH);
            check.setText(text("checkFolders"));
            tip(check, "checkFolders");
        } else {
            tip(new Label(parent, SWT.NONE), id).setText(text(id));
        }
        var field = new Text(parent, SWT.BORDER | (multi ? SWT.MULTI | SWT.V_SCROLL : SWT.SINGLE));
        var data = new GridData(SWT.FILL, SWT.CENTER, true, false, multi ? 2 : 1, 1);
        if (multi) {
            data.heightHint = 64;
            // Paths and .gitignore patterns line up in a fixed-width font.
            field.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
        }
        field.setLayoutData(data);
        String value = values.getOrDefault(SemanticPreferences.PREFIX + id, "");
        field.setText(multi ? FolderRules.editorText(value) : value);
        // The value in effect when the field stays empty: inherited, never the stored override.
        String hint = inherited.environment().getOrDefault(SemanticPreferences.PREFIX + id, fallback);
        field.setMessage(hint);
        field.setToolTipText(inheritedTip(id, hint, inherited));
        fields.put(id, field);
        if (multi) {
            Label shown = result;
            Button button = check;
            button.addListener(SWT.Selection, e -> checkFolders(id, shown, button));
            // An edit makes a shown or running check stale: clear it, and a running one is dropped when it ends.
            field.addModifyListener(e -> {
                checkEdits.merge(id, 1, Integer::sum);
                if (!shown.getText().isEmpty()) { showCheck(shown, ""); }
            });
        }
    }
    private final Map<String, Integer> checkEdits = new HashMap<>();
    private void checkFolders(String id, Label result, Button check) {
        var service = SemanticUi.service();
        if (service == null) { showCheck(result, text("checkNoService")); return; }
        var source = DOC_DIRS.equals(id) ? com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source.documentation
            : com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source.tests;
        var lines = checkLines(id);
        int edits = checkEdits.getOrDefault(id, 0);
        check.setEnabled(false);
        showCheck(result, text("checkRunning"));
        var display = result.getDisplay();
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return checkSummary(new IndexConfiguration(service).checkFolders(source, lines), source); }
            catch (java.io.IOException | RuntimeException e) { return text("checkFailed", String.valueOf(e.getMessage())); }
        }).thenAccept(summary -> display.asyncExec(() -> {
            if (result.isDisposed()) { return; }
            check.setEnabled(true);
            if (checkEdits.getOrDefault(id, 0) == edits) { showCheck(result, summary); }
        }));
    }
    /** The lines Apply would put in effect: the field, or the inherited value when the field is blank. */
    List<String> checkLines(String id) {
        var lines = fields.get(id).getText().lines().map(String::strip).filter(v -> !v.isEmpty()).toList();
        return lines.isEmpty() ? FolderRules.split(inherited.environment().getOrDefault(SemanticPreferences.PREFIX + id, "")) : lines;
    }
    private static void showCheck(Label result, String summary) {
        result.setText(summary);
        result.setToolTipText(summary);
        result.getParent().layout();
    }
    /** Files the lines select now (those over the size limit apart), plus what was ignored or could not be read. */
    static String checkSummary(FolderCorpus.Scan scan, com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source source) {
        long max = FolderCorpus.maxBytes(source);
        long over = scan.files().stream().filter(f -> f.size() > max).count();
        var parts = new ArrayList<String>();
        parts.add(text("checkFound", scan.files().size() - over, scan.searched().size()));
        if (scan.ignored() > 0) { parts.add(text("briefIgnored", scan.ignored())); }
        if (over > 0) { parts.add(text("checkOversize", over, max / (1024 * 1024))); }
        if (!scan.missing().isEmpty()) { parts.add(text("checkProblems", scan.missing().size(), scan.missing().get(0))); }
        return String.join("; ", parts);
    }
    // What the field is for, then the value an empty field uses and where that value comes from.
    // The source comes from the freshly validated settings the hint was computed from: an environment
    // variable or JVM property only while that configuration still uses its value.
    String inheritedTip(String id, String hint, SemanticSettings validated) {
        String purpose = text(id + "Tip");
        if (hint == null || hint.isEmpty()) { return purpose; }
        String preferenceKey = SemanticPreferences.PREFIX + id;
        var values = validated.environment();
        boolean knownDimension = id.equals(OUTPUT_DIM) && java.util.stream.Stream.of(ProviderDescriptor.USER2, ProviderDescriptor.E5)
            .anyMatch(d -> d.model().equals(values.getOrDefault(SemanticPreferences.PREFIX + MODEL, ProviderDescriptor.USER2.model())));
        String source = validated.sources().get(preferenceKey);
        boolean fromEnv = !knownDimension && hint.equals(values.get(preferenceKey)) && source != null && !source.startsWith("plugin preference ");
        return purpose + "\n\n" + (fromEnv ? text("inheritedFromEnv", preferenceKey, hint) : text("inheritedDefault", hint));
    }
    private void refresh() {
        var service = SemanticUi.service();
        if (service == null) { return; }
        var display = root.getDisplay();
        SemanticUi.async(root, () -> {
            try {
                var cacheStatus = service.cacheStatus();
                display.asyncExec(() -> {
                    if (!cache.isDisposed()) {
                        cache.setText(text("cacheSize", cacheStatus.vectorBytes() / 1048576.0, cacheStatus.registeredWorkspaces()));
                        cache.getParent().layout();
                    }
                });
            } catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
        });
    }
    private void transfer(boolean export) {
        var service = SemanticUi.service();
        if (service == null) { return; }
        var chooser = new FileDialog(root.getShell(), export ? SWT.SAVE : SWT.OPEN);
        chooser.setOverwrite(export);
        String path = chooser.open();
        if (path == null) { return; }
        var display = root.getDisplay();
        SemanticUi.async(root, () -> {
            try {
                if (export) { service.exportCache(Path.of(path)); }
                else {
                    var result = service.importCache(Path.of(path));
                    display.asyncExec(() -> {
                        if (!root.isDisposed()) {
                            org.eclipse.jface.dialogs.MessageDialog.openInformation(root.getShell(), text(CACHE),
                                text("importResult", result.imported(), result.skipped()));
                            refresh();
                        }
                    });
                }
            } catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
        });
    }
    @Override protected void performDefaults() {
        if (root == null || builtinRadio == null) { return; }
        stored = Map.of();
        inherited = SemanticSettings.from(env);
        builtinRadio.setSelection(inherited.providerKind().equals(BUILTIN));
        openaiRadio.setSelection(inherited.providerKind().equals(OPENAI));
        none.setSelection(inherited.providerKind().equals("none"));
        fields.forEach((id, field) -> {
            field.setText("");
            String hint = inherited.environment().getOrDefault(SemanticPreferences.PREFIX + id, hint(id, inherited));
            field.setMessage(hint);
            field.setToolTipText(inheritedTip(id, hint, inherited));
        });
        refreshModelHints();
        local.setSelection(inherited.environment().containsKey(SemanticPreferences.PREFIX + MODEL_DIR));
        updateZones();
        device.select(List.of("auto", "cpu", "gpu").indexOf(inherited.device()));
        scopeCombo.select(inherited.scope().ordinal());
        indexingEdited();
        setErrorMessage(null);
        refreshWarnings(inherited);
        super.performDefaults();
    }
    /** The provider kind the radio buttons select. */
    private String selectedProvider() {
        if (openaiRadio.getSelection()) { return OPENAI; }
        return none.getSelection() ? "none" : BUILTIN;
    }
    private void rememberChoice(Map<String, String> values, String id, String value, String fallback) {
        if (stored.containsKey(SemanticPreferences.PREFIX + id) || !value.equals(fallback)) { values.put(id, value); }
    }
    @Override protected void performApply() { performOk(); }

    @Override public boolean performOk() {
        if (root == null || key == null) { return true; }
        var values = new HashMap<String, String>();
        fields.forEach((id, field) -> putField(values, id, field));
        if (!local.getSelection()) { values.remove(MODEL_DIR); }
        else if (!values.containsKey(MODEL_DIR) && !inherited.environment().containsKey(SemanticPreferences.PREFIX + MODEL_DIR)) { setErrorMessage(text("folderRequired")); return false; }
        rememberChoice(values, PROVIDER, selectedProvider(), inherited.providerKind());
        rememberChoice(values, DEVICE, device.getText(), inherited.device());
        rememberChoice(values, SCOPES, List.of(SemanticSettings.SCOPE_DEFAULT, "exported", "all").get(scopeCombo.getSelectionIndex()),
            inherited.scope().name().toLowerCase(Locale.ROOT));
        var prefixed = new HashMap<String, String>();
        values.forEach((id, value) -> prefixed.put(SemanticPreferences.PREFIX + id, value));
        var settings = SemanticSettings.from(env, SemanticPreferences.explicit(prefixed));
        if (!settings.preferenceProblems().isEmpty()) {
            setErrorMessage(String.join("; ", settings.preferenceProblems())); return false;
        }
        return save(values, settings);
    }
    /** A field's non-empty value; folder lists are stored one stripped line per entry. */
    private static void putField(Map<String, String> values, String id, Text field) {
        String value = field.getText();
        if (id.equals(DOC_DIRS) || id.equals(TEST_DIRS)) {
            value = String.join(java.io.File.pathSeparator, value.lines().map(String::strip).filter(v -> !v.isEmpty()).toList());
        }
        if (!value.isEmpty()) { values.put(id, value); }
    }
    /** Stores the validated values and the key, then refreshes the page; false when the secure store fails. */
    private boolean save(Map<String, String> values, SemanticSettings settings) {
        try {
            boolean keyChanged = originalKey != null && !key.getText().equals(originalKey);
            // What is persisted now: Restore Defaults clears the page's copy, not the store.
            var saved = SemanticSettings.from(env, SemanticPreferences.explicit(SemanticPreferences.load(preferences)));
            if (keyChanged) { keyWriter.write(key.getText()); }
            SemanticPreferences.save(preferences, values);
            var semantic = SemanticUi.service();
            boolean restart = UiState.restartNeeded(saved, settings, semantic, keyChanged);
            if (semantic != null) { semantic.fireChanged(); }
            if (originalKey != null) { originalKey = key.getText(); }
            // Saved but not indexed yet: the next step is Start indexing.
            boolean indexingChanged = !indexingInput().equals(indexingBaseline);
            indexingBaseline = indexingInput();
            setMessage(indexingChanged ? text("foldersApplied") : null, org.eclipse.jface.dialogs.IMessageProvider.WARNING);
            stored = SemanticPreferences.load(preferences);
            inherited = SemanticSettings.from(env);
            refreshWarnings(settings);
            setErrorMessage(originalKey == null ? text(SECURE_ERROR) : null);
            if (restart && restartPrompt != null) { restartPrompt.accept(text("providerRestart")); }
            return super.performOk();
        } catch (Exception e) { setErrorMessage(text(SECURE_ERROR)); return false; }
    }
}
