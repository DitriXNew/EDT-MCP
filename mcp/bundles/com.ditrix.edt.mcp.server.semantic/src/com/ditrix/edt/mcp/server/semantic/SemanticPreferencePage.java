// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import java.util.List;
import java.nio.file.Path;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

public final class SemanticPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {
    static final String DOCUMENTATION_URL = "https://github.com/DitriXNew/EDT-MCP/blob/master/docs/semantic-search.md";

    private final Map<String, Text> fields = new LinkedHashMap<>();
    private Button builtin, openai, none, local;
    private Combo scope, device;
    private Text key;
    private Label cache, sourceLabel, warningLabel;
    private Map<String, String> env;
    private Composite root, builtinGroup, openaiGroup;
    private String originalKey;
    private String nativeProblem;
    private Map<String, String> stored, effective;
    private SemanticSettings inherited;
    private org.osgi.service.prefs.Preferences preferences;
    @FunctionalInterface interface KeyWriter { void write(String key) throws Exception; }
    private KeyWriter keyWriter;

    public SemanticPreferencePage() {}

    @Override public void init(IWorkbench workbench) {}
    @Override protected Control createContents(Composite parent) {
        if (!PlatformUI.isWorkbenchRunning()) { return new Composite(parent, SWT.NONE); }
        String savedKey = null;
        try { savedKey = SemanticPreferences.apiKey(); } catch (Exception ignored) { /* Secure storage unavailable. */ }
        return build(parent, SemanticPreferences.node(), savedKey, ProviderFactory::storeApiKey,
            SemanticPreferences.nativeProblem());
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
        stored = SemanticPreferences.load(prefs);
        var settings = SemanticSettings.from(env, SemanticPreferences.explicit(stored));
        inherited = SemanticSettings.from(env);
        effective = settings.environment();
        var values = stored;
        nativeProblem = problem;
        var provider = group("provider");
        builtin = radio(provider, "builtin"); builtin.setEnabled(nativeProblem.isEmpty());
        openai = radio(provider, "openai"); none = radio(provider, "none");
        if (!nativeProblem.isEmpty()) { new Label(provider, SWT.WRAP).setText(nativeProblem); }
        switch (settings.providerKind()) {
            case "openai" -> openai.setSelection(true);
            case "none" -> none.setSelection(true);
            default -> builtin.setSelection(true);
        }
        for (var radio : List.of(builtin, openai, none)) { radio.addListener(SWT.Selection, e -> updateZones()); }
        builtinGroup = section("builtinGroup");
        new Label(builtinGroup, SWT.NONE).setText(text("DEVICE"));
        device = new Combo(builtinGroup, SWT.READ_ONLY);
        device.setItems(new String[] {"auto", "cpu", "gpu"});
        device.select(List.of("auto", "cpu", "gpu").indexOf(settings.device()));
        field(builtinGroup, "GPU_BATCH", Integer.toString(settings.gpuBatch()), values, false);
        field(builtinGroup, "BULK_SESSIONS", Integer.toString(settings.bulkSessions()), values, false);
        field(builtinGroup, "INTRA_THREADS", Integer.toString(settings.intraThreads()), values, false);
        field(builtinGroup, "SIDECAR_DIR", "", values, false);
        new Label(builtinGroup, SWT.NONE).setText(text("modelSource"));
        local = new Button(builtinGroup, SWT.CHECK); local.setText(text("localModel"));
        local.setSelection(effective.containsKey(SemanticPreferences.PREFIX + "MODEL_DIR"));
        field(builtinGroup, "MODEL_DIR", "", values, false);
        local.addListener(SWT.Selection, e -> {
            if (!local.getSelection() && inherited.environment().containsKey(SemanticPreferences.PREFIX + "MODEL_DIR")) {
                fields.get("MODEL_DIR").setText("");
                local.setSelection(true);
            }
            updateZones();
        });
        openaiGroup = section("openaiGroup");
        field(openaiGroup, "URL", "http://localhost:1234/v1", values, false);
        new Label(openaiGroup, SWT.NONE).setText(text("apiKey"));
        key = new Text(openaiGroup, SWT.BORDER | SWT.PASSWORD);
        key.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        originalKey = savedKey;
        if (savedKey != null) { key.setText(savedKey); }
        else { setErrorMessage(text("secureError")); }
        field(openaiGroup, "MODEL", ProviderDescriptor.USER2.model(), values, false);
        field(openaiGroup, "TIMEOUT_SECONDS", "", values, false);
        field(openaiGroup, "QUERY_TEMPLATE", "", values, false);
        field(openaiGroup, "DOCUMENT_TEMPLATE", "", values, false);
        field(openaiGroup, "CHAIN", "", values, false);
        field(openaiGroup, "OUTPUT_DIM", "", values, false);
        field(openaiGroup, "TRUNCATE_DIM", "", values, false);
        field(openaiGroup, "REVISION", "", values, false);
        var indexing = section("indexingGroup");
        new Label(indexing, SWT.NONE).setText(text("scope"));
        scope = new Combo(indexing, SWT.READ_ONLY);
        scope.setItems(new String[] { text("scopeDefault"), text("scopeExported"), text("scopeAll") });
        scope.select(Math.max(0, List.of("default", "exported", "all").indexOf(effective.getOrDefault(SemanticPreferences.PREFIX + "SCOPES", "default"))));
        field(indexing, "DOC_DIRS", "", values, true);
        field(indexing, "TEST_DIRS", "", values, true);
        updateZones();
        var cacheGroup = group("cache");
        cache = new Label(cacheGroup, SWT.NONE); cache.setText(text("unknown"));
        button(cacheGroup, "exportCache", () -> transfer(true));
        button(cacheGroup, "importCache", () -> transfer(false));
        button(cacheGroup, "clearCache", () -> SemanticUi.clearCache(root, this::refresh));
        sourceLabel = new Label(root, SWT.WRAP);
        sourceLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        warningLabel = new Label(root, SWT.WRAP);
        warningLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        refreshSources(settings);
        new Label(root, SWT.WRAP).setText(text("restart"));
        refresh();
        return root;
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
    private void refreshSources(SemanticSettings settings) {
        boolean secure = !key.getText().isBlank();
        var externalSources = settings.sources().entrySet().stream()
            .filter(e -> !e.getValue().startsWith("plugin preference"))
            .filter(e -> !e.getKey().endsWith("_API_KEY") || !secure)
            .sorted(Map.Entry.comparingByKey()).map(e -> e.getKey() + ": " + e.getValue()).toList();
        sourceLabel.setText(text("settingSources") + "\n" + String.join("\n", externalSources));
        var warnings = settings.inheritedProblems();
        warningLabel.setText(warnings.isEmpty() ? "" : text("inheritedWarnings") + "\n" + String.join("\n", warnings));
        ((GridData)warningLabel.getLayoutData()).exclude = warnings.isEmpty();
        warningLabel.setVisible(!warnings.isEmpty());
        key.setToolTipText(secure ? text("secureKeySource") : null);
        root.layout(true, true);
    }
    private Composite group(String label) {
        var group = new Group(root, SWT.NONE); group.setText(text(label));
        group.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        group.setLayout(new RowLayout(SWT.HORIZONTAL)); return group;
    }
    private Composite section(String label) {
        var group = new Group(root, SWT.NONE); group.setText(text(label));
        group.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        group.setLayout(new GridLayout(2, false)); return group;
    }
    // Only the selected provider's zone is editable; dormant values are still kept and saved.
    private void updateZones() {
        for (var child : builtinGroup.getChildren()) {
            child.setEnabled(builtin.getSelection() && (child != fields.get("MODEL_DIR") || local.getSelection()));
        }
        for (var child : openaiGroup.getChildren()) {
            child.setEnabled(openai.getSelection() && (child != key || originalKey != null));
        }
    }
    private Button radio(Composite parent, String label) {
        var b = new Button(parent, SWT.RADIO); b.setText(text(label)); return b;
    }
    private void button(Composite parent, String label, Runnable action) {
        var b = new Button(parent, SWT.PUSH); b.setText(text(label)); b.addListener(SWT.Selection, e -> action.run());
    }
    private void field(Composite parent, String id, String fallback, Map<String, String> values, boolean multi) {
        new Label(parent, SWT.NONE).setText(text(id));
        var field = new Text(parent, SWT.BORDER | (multi ? SWT.MULTI | SWT.V_SCROLL : SWT.SINGLE));
        var data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        if (multi) { data.heightHint = 52; }
        field.setLayoutData(data);
        String value = values.getOrDefault(SemanticPreferences.PREFIX + id, "");
        field.setText(multi ? value.replace(java.io.File.pathSeparator, "\n") : value);
        String hint = effective.getOrDefault(SemanticPreferences.PREFIX + id, fallback);
        field.setMessage(hint);
        if (!hint.isEmpty()) { field.setToolTipText(hint); }
        fields.put(id, field);
    }
    private void refresh() {
        var service = SemanticUi.service();
        if (service == null) { return; }
        var display = root.getDisplay();
        SemanticUi.async(root, () -> {
            try {
                var status = service.cacheStatus();
                display.asyncExec(() -> {
                    if (!cache.isDisposed()) {
                        cache.setText(text("cacheSize", status.vectorBytes(), status.registeredWorkspaces()));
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
                            org.eclipse.jface.dialogs.MessageDialog.openInformation(root.getShell(), text("cache"),
                                text("importResult", result.imported(), result.skipped()));
                            refresh();
                        }
                    });
                }
            } catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
        });
    }
    @Override protected void performDefaults() {
        if (root == null || builtin == null) { return; }
        stored = Map.of();
        inherited = SemanticSettings.from(env);
        builtin.setSelection(inherited.providerKind().equals("builtin"));
        openai.setSelection(inherited.providerKind().equals("openai"));
        none.setSelection(inherited.providerKind().equals("none"));
        fields.forEach((id, field) -> {
            field.setText("");
            String hint = inherited.environment().getOrDefault(SemanticPreferences.PREFIX + id, switch (id) {
                case "URL" -> "http://localhost:1234/v1";
                case "MODEL" -> ProviderDescriptor.USER2.model();
                case "GPU_BATCH" -> Integer.toString(inherited.gpuBatch());
                case "BULK_SESSIONS" -> Integer.toString(inherited.bulkSessions());
                case "INTRA_THREADS" -> Integer.toString(inherited.intraThreads());
                default -> "";
            });
            field.setMessage(hint);
            field.setToolTipText(hint.isEmpty() ? null : hint);
        });
        local.setSelection(inherited.environment().containsKey(SemanticPreferences.PREFIX + "MODEL_DIR"));
        updateZones();
        device.select(List.of("auto", "cpu", "gpu").indexOf(inherited.device()));
        scope.select(inherited.scope().ordinal());
        setErrorMessage(null);
        refreshSources(inherited);
        super.performDefaults();
    }
    private void rememberChoice(Map<String, String> values, String id, String value, String fallback) {
        if (stored.containsKey(SemanticPreferences.PREFIX + id) || !value.equals(fallback)) { values.put(id, value); }
    }
    @Override protected void performApply() { performOk(); }

    @Override public boolean performOk() {
        if (root == null || key == null) { return true; }
        var values = new HashMap<String, String>();
        fields.forEach((id, field) -> {
            String value = field.getText();
            if (id.equals("DOC_DIRS") || id.equals("TEST_DIRS")) {
                value = String.join(java.io.File.pathSeparator, value.lines().map(String::strip).filter(v -> !v.isEmpty()).toList());
            }
            if (!value.isEmpty()) { values.put(id, value); }
        });
        if (!local.getSelection()) { values.remove("MODEL_DIR"); }
        else if (!values.containsKey("MODEL_DIR") && !inherited.environment().containsKey(SemanticPreferences.PREFIX + "MODEL_DIR")) { setErrorMessage(text("folderRequired")); return false; }
        rememberChoice(values, "PROVIDER", openai.getSelection() ? "openai" : none.getSelection() ? "none" : "builtin", inherited.providerKind());
        rememberChoice(values, "DEVICE", device.getText(), inherited.device());
        rememberChoice(values, "SCOPES", List.of("default", "exported", "all").get(scope.getSelectionIndex()),
            inherited.scope().name().toLowerCase(Locale.ROOT));
        var prefixed = new HashMap<String, String>();
        values.forEach((id, value) -> prefixed.put(SemanticPreferences.PREFIX + id, value));
        var settings = SemanticSettings.from(env, SemanticPreferences.explicit(prefixed));
        if (!settings.preferenceProblems().isEmpty()) {
            setErrorMessage(String.join("; ", settings.preferenceProblems())); return false;
        }
        try {
            if (originalKey != null && !key.getText().equals(originalKey)) { keyWriter.write(key.getText()); }
            SemanticPreferences.save(preferences, values);
            if (originalKey != null) { originalKey = key.getText(); }
            stored = SemanticPreferences.load(preferences);
            inherited = SemanticSettings.from(env);
            refreshSources(settings);
            setErrorMessage(originalKey == null ? text("secureError") : null);
            return super.performOk();
        } catch (Exception e) { setErrorMessage(text("secureError")); return false; }
    }
}
