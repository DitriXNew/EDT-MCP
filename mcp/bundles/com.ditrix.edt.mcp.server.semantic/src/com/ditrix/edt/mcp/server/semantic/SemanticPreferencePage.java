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
    private final Map<String, Text> fields = new LinkedHashMap<>();
    private Button builtin, openai, none, local;
    private Combo scope;
    private Text key;
    private Label cache;
    private Composite root;
    private String originalKey;
    private String nativeProblem;
    @Override public void init(IWorkbench workbench) {}
    @Override protected Control createContents(Composite parent) {
        root = new Composite(parent, SWT.NONE);
        root.setLayout(new GridLayout(2, false));
        if (!PlatformUI.isWorkbenchRunning()) { return root; }
        var values = SemanticPreferences.load(SemanticPreferences.node());
        nativeProblem = SemanticPreferences.nativeProblem();
        var provider = group("provider");
        builtin = radio(provider, "builtin"); builtin.setEnabled(nativeProblem.isEmpty());
        openai = radio(provider, "openai"); none = radio(provider, "none");
        if (!nativeProblem.isEmpty()) { new Label(provider, SWT.WRAP).setText(nativeProblem); }
        switch (values.getOrDefault(SemanticPreferences.PREFIX + "PROVIDER", "builtin")) {
            case "openai" -> openai.setSelection(true);
            case "none" -> none.setSelection(true);
            default -> builtin.setSelection(true);
        }
        field("URL", "http://localhost:1234/v1", values, false);
        new Label(root, SWT.NONE).setText(text("apiKey"));
        key = new Text(root, SWT.BORDER | SWT.PASSWORD);
        key.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        try { originalKey = SemanticPreferences.apiKey(); key.setText(originalKey); }
        catch (Exception e) { key.setEnabled(false); setErrorMessage(text("secureError")); }
        field("MODEL", ProviderDescriptor.USER2.model(), values, false);
        field("QUERY_TEMPLATE", "", values, false);
        field("DOCUMENT_TEMPLATE", "", values, false);
        field("CHAIN", "", values, false);
        field("OUTPUT_DIM", "", values, false);
        field("TRUNCATE_DIM", "", values, false);
        field("REVISION", "", values, false);
        field("TIMEOUT_SECONDS", "", values, false);
        new Label(root, SWT.NONE).setText(text("modelSource"));
        local = new Button(root, SWT.CHECK); local.setText(text("localModel"));
        local.setSelection(values.containsKey(SemanticPreferences.PREFIX + "MODEL_DIR"));
        field("MODEL_DIR", "", values, false);
        fields.get("MODEL_DIR").setEnabled(local.getSelection());
        local.addListener(SWT.Selection, e -> fields.get("MODEL_DIR").setEnabled(local.getSelection()));
        new Label(root, SWT.NONE).setText(text("scope"));
        scope = new Combo(root, SWT.READ_ONLY);
        scope.setItems(new String[] { text("scopeDefault"), text("scopeExported"), text("scopeAll") });
        scope.select(Math.max(0, List.of("default", "exported", "all").indexOf(values.getOrDefault(SemanticPreferences.PREFIX + "SCOPES", "default"))));
        field("DOC_DIRS", "", values, true);
        field("TEST_DIRS", "", values, true);
        var cacheGroup = group("cache");
        cache = new Label(cacheGroup, SWT.NONE); cache.setText(text("unknown"));
        button(cacheGroup, "exportCache", () -> transfer(true));
        button(cacheGroup, "importCache", () -> transfer(false));
        button(cacheGroup, "clearCache", () -> SemanticUi.clearCache(root, this::refresh));
        new Label(root, SWT.WRAP).setText(text("restart"));
        refresh();
        return root;
    }
    private Composite group(String label) {
        var group = new Group(root, SWT.NONE); group.setText(text(label));
        group.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        group.setLayout(new RowLayout(SWT.HORIZONTAL)); return group;
    }
    private Button radio(Composite parent, String label) {
        var b = new Button(parent, SWT.RADIO); b.setText(text(label)); return b;
    }
    private void button(Composite parent, String label, Runnable action) {
        var b = new Button(parent, SWT.PUSH); b.setText(text(label)); b.addListener(SWT.Selection, e -> action.run());
    }
    private void field(String id, String fallback, Map<String, String> values, boolean multi) {
        new Label(root, SWT.NONE).setText(text(id));
        var field = new Text(root, SWT.BORDER | (multi ? SWT.MULTI | SWT.V_SCROLL : SWT.SINGLE));
        var data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        if (multi) { data.heightHint = 52; }
        field.setLayoutData(data);
        String value = values.getOrDefault(SemanticPreferences.PREFIX + id, fallback);
        field.setText(multi ? value.replace(java.io.File.pathSeparator, "\n") : value);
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
        builtin.setSelection(true); openai.setSelection(false); none.setSelection(false);
        fields.forEach((id, field) -> field.setText(switch (id) {
            case "URL" -> "http://localhost:1234/v1";
            case "MODEL" -> ProviderDescriptor.USER2.model();
            default -> "";
        }));
        local.setSelection(false);
        fields.get("MODEL_DIR").setEnabled(false);
        scope.select(0);
        setErrorMessage(null);
        super.performDefaults();
    }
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
        else if (!values.containsKey("MODEL_DIR")) { setErrorMessage(text("folderRequired")); return false; }
        values.put("PROVIDER", openai.getSelection() ? "openai" : none.getSelection() ? "none" : "builtin");
        values.put("SCOPES", List.of("default", "exported", "all").get(scope.getSelectionIndex()));
        var env = new HashMap<String, String>();
        values.forEach((id, value) -> env.put(SemanticPreferences.PREFIX + id, value));
        var settings = SemanticSettings.from(env);
        if (!settings.problems().isEmpty()) { setErrorMessage(String.join("; ", settings.problems())); return false; }
        try {
            if (originalKey != null && !key.getText().equals(originalKey)) { ProviderFactory.storeApiKey(key.getText()); }
            SemanticPreferences.save(SemanticPreferences.node(), values);
            return super.performOk();
        } catch (Exception e) { setErrorMessage(text("secureError")); return false; }
    }
}
