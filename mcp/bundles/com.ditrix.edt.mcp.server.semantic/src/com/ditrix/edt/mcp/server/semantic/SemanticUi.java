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
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

final class SemanticUi {
    private SemanticUi() {
    }

    private static final String TITLE = "title";
    private static final String DOWNLOAD_TITLE = "downloadTitle";
    private static final String PREVIEW_UNAVAILABLE = "previewUnavailable";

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
    static SearchRequest request(String query, int limit) {
        return new SearchRequest(Set.of(), query, Set.of(), Visibility.all, true, Set.of(Source.methods), limit, 0, false,
            SemanticSearchService.MAX_TOP);
    }
    static void async(Control owner, Runnable operation) {
        var display = owner.getDisplay();
        WORK.execute(() -> {
            try { operation.run(); }
            catch (Exception e) {
                display.asyncExec(() -> {
                    if (!owner.isDisposed()) { MessageDialog.openError(owner.getShell(), text(TITLE), String.valueOf(e.getMessage())); }
                });
            }
        });
    }
    /**
     * Starts indexing from the UI. When the built-in engine still lacks files, the user chooses: download them,
     * point at folders that already hold them, or index without the engine. Off the UI thread.
     */
    static void confirmedStart(KeywordSearchService service, boolean rebuild) {
        var plan = service.downloadPlan();
        if (plan.empty() || !PlatformUI.isWorkbenchRunning()) { service.start(rebuild, false); return; }
        var display = PlatformUI.getWorkbench().getDisplay();
        int[] choice = {org.eclipse.swt.SWT.DEFAULT};
        display.syncExec(() -> choice[0] = new MessageDialog(display.getActiveShell(), text(DOWNLOAD_TITLE), null,
            UiState.downloadMessage(plan), MessageDialog.QUESTION, 0, text("downloadAccept"), text("downloadChoose"),
            text("downloadSkip")).open());
        // The folder is used after a restart, under the device setting saved now; probe adapters off the UI thread.
        boolean gpu = choice[0] == 1 && ProviderFactory.gpuSetting(SemanticPreferences.settings(SemanticPreferences.node()).device(),
            "win32".equals(Platform.getOS()));
        switch (choice[0]) {
            case 0 -> service.start(rebuild, true);
            case 1 -> display.syncExec(() -> chooseFolders(display.getActiveShell(), service, plan, gpu));
            case 2 -> service.start(rebuild, false);
            default -> { /* Closed: start nothing. */ }
        }
    }
    // Each missing part gets a folder the user already has; both are checked before anything is saved.
    private static void chooseFolders(Shell shell, KeywordSearchService service, SidecarEmbeddingProvider.DownloadPlan plan,
        boolean gpu) {
        String model = null, sidecar = null;
        if (plan.modelBytes() > 0) {
            model = chooseFolder(shell, text("chooseModelFolder"), folder -> UiState.modelFolderProblem(folder, gpu));
            if (model == null) { return; }
        }
        if (plan.sidecarBytes() > 0) {
            boolean windows = "win32".equals(Platform.getOS());
            sidecar = chooseFolder(shell, text("chooseSidecarFolder", SidecarStore.executableName(windows)),
                folder -> UiState.sidecarFolderProblem(folder, windows));
            if (sidecar == null) { return; }
        }
        // Only these keys change; SemanticPreferences.save would drop every key it is not given.
        var prefs = SemanticPreferences.node();
        if (model != null) { prefs.put("MODEL_DIR", model); }
        if (sidecar != null) { prefs.put("SIDECAR_DIR", sidecar); }
        try { prefs.flush(); }
        catch (org.osgi.service.prefs.BackingStoreException e) {
            MessageDialog.openError(shell, text(DOWNLOAD_TITLE), String.valueOf(e.getMessage()));
            return;
        }
        service.fireChanged();
        offerRestart(shell, text(DOWNLOAD_TITLE), text("foldersSaved"));
    }
    static void offerRestart(Shell shell, String title, String message) {
        if (new MessageDialog(shell, title, null, message, MessageDialog.QUESTION, 0,
            text("restartNow"), text("restartLater")).open() == 0) {
            // Restart after the calling dialog (Preferences) has returned.
            shell.getDisplay().asyncExec(() -> PlatformUI.getWorkbench().restart());
        }
    }
    private static String chooseFolder(Shell shell, String message, Function<Path, String> problem) {
        while (true) {
            var dialog = new DirectoryDialog(shell);
            dialog.setText(text(DOWNLOAD_TITLE));
            dialog.setMessage(message);
            String chosen = dialog.open();
            if (chosen == null) { return null; }
            String why = problem.apply(Path.of(chosen));
            if (why == null) { return chosen; }
            if (!MessageDialog.openQuestion(shell, text(DOWNLOAD_TITLE), text("folderUnfit", chosen, why))) { return null; }
        }
    }
    static void clearCache(Control owner, Runnable refreshed) {
        var service = service();
        if (service == null) { return; }
        var display = owner.getDisplay();
        async(owner, () -> {
            CacheStatus status;
            try { status = service.cacheStatus(); }
            catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
            display.asyncExec(() -> confirmClear(owner, display, service, status, refreshed));
        });
    }
    // On the UI thread: asks before clearing the cache, then clears it in the background.
    private static void confirmClear(Control owner, Display display, KeywordSearchService service, CacheStatus status,
        Runnable refreshed) {
        if (!owner.isDisposed() && MessageDialog.openConfirm(owner.getShell(), text("clearCache"), UiState.clearMessage(status))) {
            async(owner, () -> {
                try { service.clearCache(); }
                catch (java.io.IOException e) { throw new IllegalStateException(e.getMessage()); }
                display.asyncExec(() -> { if (!owner.isDisposed()) { refreshed.run(); } });
            });
        }
    }
    static SemanticSearchView show(IWorkbenchWindow window) {
        if (!PlatformUI.isWorkbenchRunning() || window == null || window.getActivePage() == null) { return null; }
        try {
            var view = (SemanticSearchView) window.getActivePage().showView(VIEW);
            view.setFocus();
            return view;
        } catch (PartInitException e) {
            MessageDialog.openError(window.getShell(), text(TITLE), e.getMessage());
            return null;
        }
    }
    static IFile file(Location location) {
        return ResourcesPlugin.getWorkspace().getRoot().getProject(location.projectName()).getFile("src/" + location.path());
    }
    static String preview(Hit hit) throws Exception {
        if (hit instanceof TestHit) { return scenarioPreview(hit); }
        if (!(hit instanceof MethodHit)) { return hit.text(); }
        var location = hit.location();
        var file = file(location);
        if (!file.exists()) { return text(PREVIEW_UNAVAILABLE) + "\n" + hit.text(); }
        try (var in = file.getContents()) {
            var lines = new String(in.readAllBytes(), java.nio.charset.Charset.forName(file.getCharset())).lines().toList();
            int from = Math.max(0, location.startLine() - 1);
            if (from >= lines.size() || location.endLine() > lines.size()) { return text(PREVIEW_UNAVAILABLE) + "\n" + hit.text(); }
            return String.join("\n", lines.subList(withHeader(lines, from), Math.min(lines.size(), location.endLine())));
        }
    }
    // The feature header, the enclosing rule, then the whole scenario with its steps, read from the file.
    static String scenarioPreview(Hit hit) throws java.io.IOException {
        Path path = Path.of(hit.location().path());
        // A link anywhere on the way may now point elsewhere (the corpus never follows one): show the indexed text.
        try {
            var entry = FolderCorpus.checkedFile(Source.tests, path);
            if (entry != null) {
                var content = FolderCorpus.read(entry);
                if (content.problem().isEmpty()) {
                    String shown = FolderChunker.scenarioPreview(content.text(), hit.location().startLine(), hit.location().endLine());
                    if (shown != null) { return shown; }
                }
            }
        } catch (java.io.IOException | SecurityException unavailable) { /* Show the indexed text. */ }
        return text(PREVIEW_UNAVAILABLE) + "\n" + hit.text();
    }
    // The method's comment and annotations directly above its declaration.
    static int withHeader(List<String> lines, int from) {
        int top = from;
        while (top > 0) {
            String line = lines.get(top - 1).strip();
            if (!line.startsWith("//") && !line.startsWith("&")) { break; }
            top--;
        }
        return top;
    }
    static String iconPath(Source source) {
        return switch (source) {
            case methods -> "icons/hit-code.png";
            case documentation -> "icons/hit-doc.png";
            case tests -> "icons/hit-feature.png";
        };
    }
    static final String MD_ICONS = "com._1c.g5.v8.dt.md.ui.shared";
    static final String BSL_ICONS = "com._1c.g5.v8.dt.bsl.ui";
    // An icon key: "md/<name>" is EDT's metadata icon, "bsl/<path>" its BSL outline icon, anything else a path
    // in this bundle; null when absent.
    static java.net.URL iconUrl(String key) {
        return iconLocator.apply(key);
    }
    // The documentation screenshots run without EDT's UI bundles and point this at an EDT install.
    static java.util.function.Function<String, java.net.URL> iconLocator = SemanticUi::bundleIconUrl;
    private static java.net.URL bundleIconUrl(String key) {
        boolean md = key.startsWith("md/"), bsl = key.startsWith("bsl/");
        org.osgi.framework.Bundle bundle;
        String path;
        if (md) {
            bundle = Platform.getBundle(MD_ICONS);
            path = "icons/obj16/" + key.substring(3) + ".png";
        } else if (bsl) {
            bundle = Platform.getBundle(BSL_ICONS);
            path = "icons/" + key.substring(4) + ".png";
        } else {
            bundle = org.osgi.framework.FrameworkUtil.getBundle(SemanticUi.class);
            path = key;
        }
        return bundle == null ? null : org.eclipse.core.runtime.FileLocator.find(bundle, new org.eclipse.core.runtime.Path(path));
    }
    // The index head says "private" for a plain non-exported method and "non-exported" for one in an API region.
    static boolean exported(MethodHit method) {
        var fields = java.util.Arrays.stream(method.text().split("\\R", 2)[0].split(";")).map(String::strip).toList();
        return !fields.contains("private") && !fields.contains("non-exported");
    }
    // The BSL outline's method icon: exported or not, with the function or procedure overlay.
    static List<String> methodIcon(MethodHit method) {
        boolean exported = exported(method);
        String declaration = method.signature() == null ? "" : method.signature().strip().toLowerCase(Locale.ROOT);
        for (String prefix : List.of("async ", "\u0430\u0441\u0438\u043d\u0445 ")) {
            if (declaration.startsWith(prefix)) { declaration = declaration.substring(prefix.length()).strip(); }
        }
        boolean function = declaration.startsWith("function") || declaration.startsWith("\u0444\u0443\u043d\u043a\u0446\u0438\u044f");
        return List.of(exported ? "bsl/obj16/meth_exp_obj" : "bsl/obj16/meth_obj", function ? "bsl/ovr16/function_co" : "bsl/ovr16/procedure_co");
    }
    private static final java.util.regex.Pattern KNN_SCORE = java.util.regex.Pattern.compile("; KNN score: ([0-9.Ee+-]+)");
    // The dense similarity the index reports, or null (keyword or hybrid hits).
    static Double knnScore(Hit hit) {
        if (hit instanceof DocumentationHit documentation) { return documentation.similarity() == null ? null : documentation.similarity().doubleValue(); }
        if (hit instanceof TestHit test) { return test.similarity() == null ? null : test.similarity().doubleValue(); }
        var match = KNN_SCORE.matcher(hit.text().split("\\R", 2)[0]);
        try { return match.find() ? Double.valueOf(match.group(1)) : null; } catch (NumberFormatException e) { return null; }
    }
    // KNN always returns the nearest neighbours; hits far below the best one are the tail, not matches.
    // The confidence column: the share of the best dense score.
    static String confidence(Hit hit, Double best) {
        Double score = knnScore(hit);
        if (score == null || best == null || best <= 0) { return ""; }
        return Math.max(0, Math.round(score / best * 100)) + "%";
    }
    static boolean dark(org.eclipse.swt.graphics.RGB background) {
        return background.red * 299 + background.green * 587 + background.blue * 114 < 128_000;
    }
    // Preview colours per token kind; null keeps the theme's text colour.
    static org.eclipse.swt.graphics.RGB tokenColor(BslHighlighter.Kind kind, boolean dark) {
        return switch (kind) {
            case KEYWORD, OPERATOR -> dark ? new org.eclipse.swt.graphics.RGB(255, 128, 115) : new org.eclipse.swt.graphics.RGB(255, 0, 0);
            case IDENTIFIER -> dark ? new org.eclipse.swt.graphics.RGB(120, 175, 255) : new org.eclipse.swt.graphics.RGB(0, 0, 255);
            case COMMENT -> dark ? new org.eclipse.swt.graphics.RGB(120, 190, 110) : new org.eclipse.swt.graphics.RGB(0, 128, 0);
            case PREPROCESSOR -> dark ? new org.eclipse.swt.graphics.RGB(220, 165, 105) : new org.eclipse.swt.graphics.RGB(150, 50, 0);
            case STRING, NUMBER -> null;
        };
    }
    // A weak hit's text: halfway between the tree's text and background, so it reads in light and dark themes.
    static org.eclipse.swt.graphics.RGB muted(org.eclipse.swt.graphics.RGB text, org.eclipse.swt.graphics.RGB background) {
        return new org.eclipse.swt.graphics.RGB((text.red + background.red) / 2, (text.green + background.green) / 2, (text.blue + background.blue) / 2);
    }
    // A hit of a hybrid ranking, which also counts the query's words.
    static boolean hybrid(Hit hit) {
        if (hit instanceof DocumentationHit documentation) { return documentation.match() != null; }
        if (hit instanceof TestHit test) { return test.match() != null; }
        return hit.text().split("\\R", 2)[0].contains("; hybrid: ");
    }
    // Only a pure dense hit can be weak: a hybrid hit also matched the query's words.
    static boolean weak(Hit hit, Double best, int percent) {
        if (hybrid(hit)) { return false; }
        Double score = knnScore(hit);
        // Similarities can be negative: a share of a non-positive best means nothing, and 0 hides nothing.
        return percent > 0 && best != null && best > 0 && score != null && score < best * percent / 100.0;
    }
    private static final Map<String, String> TYPE_ICONS = Map.ofEntries(
        Map.entry("AccumulationRegisters", "accumulation_register"), Map.entry("AccountingRegisters", "accounting_register"),
        Map.entry("BusinessProcesses", "business_process"), Map.entry("CalculationRegisters", "calculation_register"),
        Map.entry("Catalogs", "catalog"), Map.entry("ChartsOfAccounts", "chart_of_accounts"),
        Map.entry("ChartsOfCalculationTypes", "chart_of_calculation_types"),
        Map.entry("ChartsOfCharacteristicTypes", "chart_of_characteristic_types"), Map.entry("CommonCommands", "common_command"),
        Map.entry("CommonForms", "common_form"), Map.entry("CommonModules", "common_module"), Map.entry("Configuration", "configuration"),
        Map.entry("Constants", "constant"), Map.entry("DataProcessors", "data_processor"),
        Map.entry("ExternalDataProcessors", "data_processor"), Map.entry("ExternalReports", "report"), Map.entry("DocumentJournals", "document_journal"),
        Map.entry("Documents", "document"), Map.entry("Enums", "enum"), Map.entry("ExchangePlans", "exchange_plan"),
        Map.entry("FilterCriteria", "filter_criterion"), Map.entry("InformationRegisters", "information_register"),
        Map.entry("Reports", "report"), Map.entry("SettingsStorages", "settings_storage"), Map.entry("Tasks", "task"),
        Map.entry("WebServices", "web_service"), Map.entry("HTTPServices", "http"), Map.entry("ExternalDataSources", "external_data_source"));
    // Icon keys for the tree's group levels: the metadata type, then the object (a form shows the form icon).
    static List<String> groupIcons(Hit hit) {
        if (!(hit instanceof MethodHit)) { return List.of(iconPath(hit.source()), iconPath(hit.source())); }
        var path = treePath(hit);
        String type = "md/" + TYPE_ICONS.getOrDefault(path.get(0), "common");
        boolean form = path.get(0).equals("CommonForms") || path.get(1).contains(".Forms.");
        return List.of(type, form ? "md/form" : type);
    }
    // Tree position: metadata type, object (with a non-default module), then the hit; folder hits by source and file.
    static List<String> workspaceTreePath(Hit hit) {
        var path = new ArrayList<String>();
        path.add(hit.location().projectName());
        path.addAll(treePath(hit));
        return path;
    }
    // The tree path with the file level replaced by the full path, so two files with one name stay apart.
    static List<String> workspaceTreeKey(Hit hit) {
        var key = new ArrayList<>(workspaceTreePath(hit));
        if (!(hit instanceof MethodHit) && key.size() > 3) { key.set(2, hit.location().path()); }
        return key;
    }
    // File names that more than one folder hit file carries.
    static java.util.Set<String> sharedFileNames(List<Hit> hits) {
        var paths = new HashMap<String, java.util.Set<String>>();
        for (var hit : hits) {
            if (hit instanceof MethodHit) { continue; }
            paths.computeIfAbsent(workspaceTreePath(hit).get(2), k -> new java.util.HashSet<>()).add(hit.location().path());
        }
        var shared = new java.util.HashSet<String>();
        paths.forEach((name, files) -> { if (files.size() > 1) { shared.add(name); } });
        return shared;
    }
    // "name.md (folder)": the file name with its parent folder.
    static String fileWithFolder(Hit hit) {
        String file = FolderRules.separators(hit.location().path());
        int slash = file.lastIndexOf('/');
        int parent = slash > 0 ? file.lastIndexOf('/', slash - 1) : -1;
        return slash < 0 ? file : file.substring(slash + 1) + " (" + file.substring(parent + 1, slash) + ")";
    }
    static List<String> treePath(Hit hit) {
        if (hit instanceof MethodHit method) {
            String[] parts = hit.location().path().split("/");
            String file = parts[parts.length - 1];
            String stem = file.endsWith(".bsl") ? file.substring(0, file.length() - 4) : file;
            String object = parts.length > 2 ? String.join(".", Arrays.asList(parts).subList(1, parts.length - 1)) : "";
            if (object.isEmpty()) { object = stem; }
            else if (!stem.equals("Module")) { object += " (" + stem + ")"; }
            return List.of(parts.length > 1 ? parts[0] : stem, object,
                method.methodName() + "(" + String.join(", ", parameters(method.signature())) + ")" + hitSuffix(method));
        }
        String file = FolderRules.separators(hit.location().path());
        file = file.substring(file.lastIndexOf('/') + 1);
        String title = hitTitle(hit);
        return List.of(text(hit.source().name()), file, title.isBlank() ? file : title);
    }
    // Hits per source and per module kind, keyed by the filter's message key.
    static Map<String, Integer> counts(List<Hit> hits) {
        var counts = new HashMap<String, Integer>();
        for (var hit : hits) {
            counts.merge(hit.source().name(), 1, Integer::sum);
            if (hit instanceof MethodHit) { counts.merge(MethodExtractor.kind(hit.location().path()).name(), 1, Integer::sum); }
        }
        return counts;
    }
    // What to paste into code: Module.Method(parameters) for common and manager modules, Method(parameters) elsewhere.
    static String callText(Hit hit) {
        if (!(hit instanceof MethodHit method)) { return null; }
        var kind = MethodExtractor.kind(hit.location().path());
        String head = method.text().split("\\R", 2)[0];
        // Only an exported method of a common or manager module is callable through the module.
        boolean qualified = (kind == ModuleKind.common || kind == ModuleKind.manager) && exported(method);
        String call = qualified ? head.split(";", 2)[0].strip() : method.methodName();
        return call + "(" + String.join(", ", parameters(method.signature())) + ")";
    }
    static List<String> parameters(String signature) {
        if (signature == null) { return List.of(); }
        int open = signature.indexOf('(');
        int close = signature.lastIndexOf(')');
        if (open < 0 || close <= open) { return List.of(); }
        var result = new ArrayList<String>();
        int depth = 0, start = open + 1;
        boolean quoted = false;
        for (int i = open + 1; i <= close; i++) {
            char c = signature.charAt(i);
            if (c == '"') { quoted = !quoted; }
            else if (!quoted && c == '(') { depth++; }
            else if (!quoted && c == ')' && depth > 0) { depth--; }
            else if (!quoted && depth == 0 && (c == ',' || i == close)) {
                addParameter(result, signature.substring(start, i));
                start = i + 1;
            }
        }
        return result;
    }
    // Adds a parameter's name, without its default value and its Val keyword (either language), unless it is empty.
    private static void addParameter(List<String> result, String declaration) {
        String parameter = declaration.split("=", 2)[0].strip();
        String lower = parameter.toLowerCase(Locale.ROOT);
        if (lower.startsWith("val ")) { parameter = parameter.substring(4).strip(); }
        else if (lower.startsWith("\u0437\u043d\u0430\u0447 ")) { parameter = parameter.substring(5).strip(); }
        if (!parameter.isEmpty()) { result.add(parameter); }
    }
    static Path projectLocation(String project) {
        if (project.isEmpty()) { return null; }
        try {
            var location = ResourcesPlugin.getWorkspace().getRoot().getProject(project).getLocation();
            return location == null ? null : location.toFile().toPath();
        } catch (RuntimeException | LinkageError e) { return null; }
    }
    static Path absolutePath(Hit hit, Path project) {
        if (hit instanceof MethodHit) { return project == null ? null : project.resolve("src").resolve(hit.location().path()); }
        return Path.of(hit.location().path());
    }
    // Relative to the project when the file is inside it.
    static String relativePath(Hit hit, Path project) {
        if (hit instanceof MethodHit) { return "src/" + hit.location().path(); }
        var file = Path.of(hit.location().path());
        return project != null && file.isAbsolute() && file.startsWith(project)
            ? FolderRules.separators(project.relativize(file).toString()) : file.toString();
    }
    // Key: value lines to hand to an AI agent.
    static String info(Hit hit, Path project) {
        var lines = new LinkedHashMap<String, String>();
        var location = hit.location();
        lines.put("Project", location.projectName());
        if (project != null) { lines.put("Project path", project.toString()); }
        lines.put("File", relativePath(hit, project));
        var absolute = absolutePath(hit, project);
        if (absolute != null) { lines.put("Absolute path", absolute.toString()); }
        lines.put("Lines", location.startLine() + "-" + location.endLine());
        lines.put("Source", hit.source().name());
        if (hit instanceof MethodHit method) {
            lines.put("Module kind", MethodExtractor.kind(location.path()).name());
            lines.put("Method", method.methodName());
            lines.put("Call", callText(hit));
            lines.put("Declaration", method.signature());
            if (method.deprecated()) { lines.put("Deprecated", "yes"); }
            String[] text = method.text().split("\\R", 3);
            if (text.length > 1 && !text[1].isBlank()) { lines.put("Description", text[1].strip()); }
        } else if (hit instanceof DocumentationHit documentation) {
            lines.put("Headings", String.join(" > ", documentation.headings()));
        } else if (hit instanceof TestHit test) {
            lines.put("Feature", test.feature());
            lines.put("Scenario", test.scenario());
            if (!test.tags().isEmpty()) { lines.put("Tags", String.join(" ", test.tags())); }
        }
        var result = new StringBuilder();
        lines.forEach((key, value) -> result.append(key).append(": ").append(value).append('\n'));
        return result.toString();
    }
    static void open(IWorkbenchWindow window, Hit hit) {
        try {
            IEditorPart editor;
            if (hit instanceof MethodHit) {
                editor = IDE.openEditor(window.getActivePage(), file(hit.location()), true);
            } else {
                var entry = checkedFolderFile(hit);
                editor = IDE.openEditor(window.getActivePage(), entry.file().toUri(), "org.eclipse.ui.DefaultTextEditor", true);
            }
            if (editor instanceof ITextEditor textEditor) {
                var document = textEditor.getDocumentProvider().getDocument(editor.getEditorInput());
                int line = hit.location().startLine() - 1;
                if (line >= 0 && line < document.getNumberOfLines()) {
                    textEditor.selectAndReveal(document.getLineOffset(line), 0);
                }
            }
        } catch (Exception e) { MessageDialog.openError(window.getShell(), text(TITLE), e.getMessage()); }
    }
    /** The folder file behind a hit, checked again; a moved or deleted file fails without its path. */
    private static FolderCorpus.FileEntry checkedFolderFile(Hit hit) throws java.io.IOException {
        // This is an explicit GUI action, not a tool-supplied filesystem path.
        Path path = Path.of(hit.location().path());
        FolderCorpus.FileEntry entry;
        // A moved or deleted file must not surface as a bare path in the error.
        try { entry = FolderCorpus.checkedFile(hit.source(), path); }
        catch (java.io.IOException gone) { throw new java.io.IOException(text(PREVIEW_UNAVAILABLE), gone); }
        if (entry == null) {
            throw new java.io.IOException(text(PREVIEW_UNAVAILABLE));
        }
        return entry;
    }
    private static String hitSuffix(MethodHit method) {
        String[] lines = method.text().split("\\R", 3);
        return (lines.length > 1 && !lines[1].isBlank() ? " — " + lines[1] : "")
            + (lines[0].contains("; non-exported") ? " [" + text("nonExported") + "]" : "")
            + (method.deprecated() ? " [" + text("deprecated") + "]" : "");
    }
    // A documentation hit's heading path or a test hit's feature and scenario; empty for other hits.
    private static String hitTitle(Hit hit) {
        if (hit instanceof DocumentationHit documentation) { return String.join(" > ", documentation.headings()); }
        return hit instanceof TestHit test ? test.feature() + " > " + test.scenario() : "";
    }
    static String hitLabel(Hit hit) {
        if (hit instanceof MethodHit method) {
            String[] lines = method.text().split("\\R", 3);
            return lines[0].split(";", 2)[0] + hitSuffix(method);
        }
        String title = hitTitle(hit);
        return "[" + text(hit.source().name()) + "] " + title + " — " + hit.location().path();
    }
}
