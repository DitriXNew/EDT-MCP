// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;
import org.osgi.service.prefs.Preferences;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

public class SemanticUiModelsTest {
    @Test public void folderPreviewUsesIndexedTextAndNamesSource() throws Exception {
        var location = new Location("P", "missing-file.md", 1, 2);
        var docs = new DocumentationHit(location, List.of("File", "Heading"), "indexed excerpt");
        assertEquals("indexed excerpt", SemanticUi.preview(docs));
        assertTrue(SemanticUi.hitLabel(docs).contains("File > Heading"));
        var test = new TestHit(location, TestKind.scenario, "Feature", "Scenario", List.of("@tag"),
            "Given stock", 0, List.of(), null, null);
        assertEquals("A missing feature file falls back to the indexed text", UiMessages.text("previewUnavailable") + "\nGiven stock", SemanticUi.preview(test));
        assertTrue(SemanticUi.hitLabel(test).contains("Feature > Scenario"));
    }
    @Test public void onlyAStartupBoundChangeAsksForARestart() {
        var base = SemanticSettings.from(Map.of(), Map.of("device", "gpu"));
        assertTrue("the device is bound at startup",
            UiState.restartNeeded(base, SemanticSettings.from(Map.of(), Map.of("device", "cpu")), null, false));
        assertTrue("so is the GPU batch",
            UiState.restartNeeded(base, SemanticSettings.from(Map.of(), Map.of("device", "gpu", "gpuBatch", "8")), null, false));
        for (var live : List.of(Map.of("scopes", "all"), Map.of("docDirs", "docs"), Map.of("testDirs", "tests"),
            Map.of("minRelativeScore", "50"))) {
            var next = new HashMap<String, String>(live);
            next.put("device", "gpu");
            assertFalse(live + " is read live", UiState.restartNeeded(base, SemanticSettings.from(Map.of(), next), null, false));
        }
        assertFalse("an unchanged save", UiState.restartNeeded(base, base, null, false));
        var unset = SemanticSettings.from(Map.of(), Map.of());
        assertFalse("the default set explicitly is the same device",
            UiState.restartNeeded(unset, SemanticSettings.from(Map.of(), Map.of("device", "auto")), null, false));
        assertFalse("so is the default GPU batch",
            UiState.restartNeeded(unset, SemanticSettings.from(Map.of(), Map.of("gpuBatch", "16")), null, false));
        assertFalse("a secure key is not used by the built-in engine", UiState.restartNeeded(base, base, null, true));
        var openai = SemanticSettings.from(Map.of(), Map.of("provider", "openai"));
        assertTrue("an endpoint key is read at startup", UiState.restartNeeded(openai, openai, null, true));
    }
    @Test public void statesAndRateAndConfirmation() {
        var progress = new PhaseProgress("Indexing", 12.5, 200L, 65L, null, null, 25);
        for (var state : Readiness.values()) {
            assertEquals(UiMessages.text(state.name()), UiState.state(new Coverage(state, List.of(), "reason", Map.of())));
        }
        assertEquals(UiMessages.text("keywordOnly"), UiState.state(new Coverage(Readiness.ready, List.of(),
            "Keyword-only (BM25): unavailable", Map.of())));
        assertEquals(UiMessages.text("downloading"), UiState.state(new Coverage(Readiness.indexing, List.of(),
            "Provider: downloading 20/30 bytes", Map.of())));
        assertTrue(UiState.shortState(new Coverage(Readiness.indexing, List.of(),
            "Provider: downloading 20/40 bytes", Map.of())).contains("50%"));
        var rendered = UiState.detail(new Coverage(Readiness.indexing, List.of(), "reason", Map.of("base", "English"),
            progress, new PhaseProgress("Warming up", null, null, null)));
        assertTrue(rendered.contains("25%"));
        assertTrue(rendered.contains("12.5 docs/s"));
        assertTrue(rendered.contains("ETA 1m 5s"));
        assertFalse("The tooltip leaves code languages to semantic_index status", rendered.contains("English"));
        assertTrue(rendered.contains("ETA unavailable"));
        String confirm = UiState.clearMessage(new CacheStatus(48234496L, 3));
        assertTrue(confirm, confirm.contains("46.0 MiB") && confirm.contains("3"));
    }
    @Test public void theDownloadQuestionNamesSizesSourceAndFolders() {
        var models = java.nio.file.Path.of("C:/Users/dev/.edt-mcp/models/user2-1c-onnx/rev");
        var sidecar = java.nio.file.Path.of("C:/Users/dev/.edt-mcp/sidecar/0.1.0/win32-x86_64");
        String both = UiState.downloadMessage(new SidecarEmbeddingProvider.DownloadPlan(150616329L + 4753520L, 18028871L,
            List.of(models, sidecar), List.of("github.com")));
        assertTrue(both, both.contains("USER2-1C-code: 148.2 MiB"));
        assertTrue(both, both.contains("(sidecar): 17.2 MiB"));
        assertTrue(both, both.contains("Source: github.com."));
        assertTrue(both, both.contains(models.toString()) && both.contains(sidecar.toString()));
        assertTrue("The question explains the folder and skip choices: " + both,
            both.contains("Choose folders") && both.contains("Skip indexes without the engine"));
        String modelOnly = UiState.downloadMessage(new SidecarEmbeddingProvider.DownloadPlan(4753520L, 0,
            List.of(models), List.of("github.com")));
        assertFalse("Only what is missing is announced", modelOnly.contains("(sidecar)"));
        assertFalse(modelOnly.contains(sidecar.toString()));
        assertTrue(SidecarEmbeddingProvider.DownloadPlan.NONE.empty());
    }
    @Test public void chosenFoldersAreCheckedBeforeTheyAreSaved() throws Exception {
        var empty = java.nio.file.Files.createTempDirectory("semantic-choose");
        try {
            String model = UiState.modelFolderProblem(empty, false);
            assertNotNull("An empty folder is no model bundle", model);
            assertTrue(model, model.contains("Model bundle missing"));
            assertEquals(UiMessages.text("sidecarMissing", "rcore-sidecar.exe"), UiState.sidecarFolderProblem(empty, true));
            java.nio.file.Files.writeString(empty.resolve("rcore-sidecar.exe"), "");
            assertNull(UiState.sidecarFolderProblem(empty, true));
            java.nio.file.Files.createDirectory(empty.resolve("rcore-sidecar"));
            assertNotNull("A directory is not the executable", UiState.sidecarFolderProblem(empty, false));
            for (var asset : ModelStore.ASSETS) {
                var file = empty.resolve(asset.name());
                java.nio.file.Files.createDirectories(file.getParent());
                java.nio.file.Files.writeString(file, switch (asset.name()) {
                    case "tokenizer_config.json" -> "{\"pad_token\":\"pad\",\"model_max_length\":512}";
                    case "1_Pooling/config.json" -> "{\"pooling_mode\":\"mean\",\"include_prompt\":true}";
                    default -> "{}";
                });
            }
            assertNull("A complete bundle is accepted", UiState.modelFolderProblem(empty, false));
            assertNull("A GPU device without the GPU graph keeps the int8 bundle", UiState.modelFolderProblem(empty, true));
            java.nio.file.Files.delete(empty.resolve(ModelStore.MODEL));
            java.nio.file.Files.writeString(empty.resolve(ModelStore.GPU_MODEL), "{}");
            assertNull("The fp16 release is complete on a GPU device", UiState.modelFolderProblem(empty, true));
            String cpu = UiState.modelFolderProblem(empty, false);
            assertNotNull("A CPU device needs the int8 graph", cpu);
            assertTrue(cpu, cpu.contains("Model bundle missing"));
        } finally {
            try (var walk = java.nio.file.Files.walk(empty)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
    @Test public void thePreviewPaletteFollowsTheBackground() {
        var white = new org.eclipse.swt.graphics.RGB(255, 255, 255);
        var black = new org.eclipse.swt.graphics.RGB(30, 30, 30);
        assertFalse(SemanticUi.dark(white));
        assertTrue(SemanticUi.dark(black));
        assertEquals(new org.eclipse.swt.graphics.RGB(0, 0, 255), SemanticUi.tokenColor(BslHighlighter.Kind.IDENTIFIER, false));
        for (var kind : BslHighlighter.Kind.values()) {
            var color = SemanticUi.tokenColor(kind, true);
            // Every coloured token stays readable on a dark background; plain text keeps the theme colour.
            if (color != null) { assertTrue(kind + " " + color, color.red * 299 + color.green * 587 + color.blue * 114 > 128_000); }
        }
        assertNull(SemanticUi.tokenColor(BslHighlighter.Kind.STRING, false));
        assertEquals(new org.eclipse.swt.graphics.RGB(142, 142, 142), SemanticUi.muted(white, black));
    }
    @Test public void aTestHitPreviewReadsTheScenarioFromTheFile() throws Exception {
        var file = java.nio.file.Files.createTempFile("preview", ".feature");
        try {
            java.nio.file.Files.writeString(file, "\uFEFFFeature: F\n\nScenario: S\n  Given a step\n");
            var hit = new TestHit(new Location("P", file.toString(), 3, 4), TestKind.scenario, "F", "S", List.of(), "S", 0, List.of(),
                null, null);
            assertEquals("Feature: F\n\nScenario: S\n  Given a step", SemanticUi.preview(hit));
        } finally { java.nio.file.Files.delete(file); }
        var gone = new TestHit(new Location("P", file.toString(), 3, 4), TestKind.scenario, "F", "S", List.of(), "excerpt", 0, List.of(),
            null, null);
        assertTrue(SemanticUi.preview(gone).endsWith("\nexcerpt"));
    }
    @Test public void oversizedFeaturePreviewShowsIndexedText() throws Exception {
        var file = java.nio.file.Files.createTempFile("preview", ".feature");
        try {
            java.nio.file.Files.writeString(file, "Feature: F\nScenario: S\n  Given a step\n");
            try (var out = new java.io.RandomAccessFile(file.toFile(), "rw")) {
                out.setLength(FolderCorpus.MAX_FEATURE_BYTES + 1L);
            }
            var hit = new TestHit(new Location("P", file.toString(), 2, 3), TestKind.scenario, "F", "S", List.of(), "excerpt", 0, List.of(),
                null, null);
            assertEquals(UiMessages.text("previewUnavailable") + "\nexcerpt", SemanticUi.preview(hit));
        } finally { java.nio.file.Files.delete(file); }
    }
    @Test public void aTestHitUnderALinkedFolderShowsTheIndexedText() throws Exception {
        var root = java.nio.file.Files.createTempDirectory("preview").toRealPath();
        var real = java.nio.file.Files.createDirectories(root.resolve("real"));
        java.nio.file.Files.writeString(real.resolve("a.feature"), "Feature: Replaced\nScenario: S\n  Given a step\n");
        var linked = root.resolve("linked");
        try {
            try { java.nio.file.Files.createSymbolicLink(linked, real); }
            catch (UnsupportedOperationException | java.io.IOException e) { org.junit.Assume.assumeNoException("No symbolic links here", e); }
            // The indexed path ran through a folder that is now a link to another one.
            var hit = new TestHit(new Location("P", linked.resolve("a.feature").toString(), 2, 3), TestKind.scenario, "F", "S", List.of(), "excerpt", 0, List.of(),
                null, null);
            assertEquals(UiMessages.text("previewUnavailable") + "\nexcerpt", SemanticUi.preview(hit));
            // A folder spelled other than canonically (as configured) is not a link: the file is read.
            var spelled = new TestHit(new Location("P", real.resolve(".").resolve("a.feature").toString(), 2, 3), TestKind.scenario, "F", "S", List.of(), "excerpt", 0, List.of(),
                null, null);
            assertEquals("Feature: Replaced\n\nScenario: S\n  Given a step", SemanticUi.preview(spelled));
        } finally {
            java.nio.file.Files.deleteIfExists(linked);
            java.nio.file.Files.delete(real.resolve("a.feature"));
            java.nio.file.Files.delete(real);
            java.nio.file.Files.delete(root);
        }
    }
    @Test public void debounceCancellationAndSelectionDedupe() {
        var pending = new ArrayList<Runnable>();
        int[] cancelled = {0};
        var debounce = new DebouncedQuery((action, delay) -> {
            assertEquals(400, delay); pending.add(action); return () -> cancelled[0]++;
        });
        var ran = new ArrayList<Long>();
        debounce.submit("ab", true, ran::add);
        assertTrue(pending.isEmpty());
        debounce.submit("alpha", true, ran::add);
        debounce.submit("alpha", true, ran::add);
        debounce.submit("", true, ran::add);
        assertEquals(1, pending.size());
        debounce.submit("beta", false, ran::add);
        pending.get(0).run();
        pending.get(1).run();
        assertEquals(1, ran.size());
        assertEquals(debounce.generation(), (long)ran.get(0));
        assertEquals(1, cancelled[0]);
        debounce.reset();
        pending.get(1).run();
        assertEquals(1, ran.size());
    }
    @Test public void quickAccessLabelRankAndStableId() {
        var hit = new MethodHit(new Location("base", "path", 12, 14), "Find", 2, "hash", true, true,
            "Procedure Find()", "Module.Find; metadata; non-exported\nFirst comment\nSecond comment");
        var element = new SemanticQuickAccess.Element("typed query", 7, hit);
        assertEquals("0007", element.getSortLabel());
        assertEquals("base/path::Find#2", element.getId());
        assertTrue(element.getMatchLabel().contains("typed query"));
        assertTrue(element.getLabel().contains("Module.Find"));
        assertTrue(element.getLabel().contains("First comment"));
        assertFalse(element.getLabel().contains("Second comment"));
        assertTrue(element.getLabel().contains("deprecated"));
        assertTrue(element.getLabel().contains("non-exported"));
        assertEquals(element.getId(), new SemanticQuickAccess.Element("different", 0, hit).getId());
        assertTrue(new SemanticQuickAccess.Element("typed query", 0, null).getMatchLabel().contains("typed query"));
    }
    @Test public void commentsAreNaturalTextNotCodeFragments() {
        assertEquals("find product\nby code", SimilarQuery.comment("// find product\n// by code"));
        assertNull(SimilarQuery.comment("x = 1;"));
        assertNull(SimilarQuery.comment("// comment\nx = 1;"));
        assertNull(SimilarQuery.comment(""));
    }
    @Test public void apiKeyWritesAlwaysUseSecureEncryption() throws Exception {
        var called = new ArrayList<String>();
        var node = (org.eclipse.equinox.security.storage.ISecurePreferences) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{org.eclipse.equinox.security.storage.ISecurePreferences.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "put" -> {
                        assertEquals("apiKey", args[0]);
                        assertEquals("secret", args[1]);
                        assertEquals(Boolean.TRUE, args[2]);
                    }
                    case "remove" -> assertEquals("apiKey", args[0]);
                    case "flush" -> {}
                    default -> throw new UnsupportedOperationException(method.getName());
                }
                called.add(method.getName()); return null;
            });
        ProviderFactory.storeApiKey(node, "secret");
        ProviderFactory.storeApiKey(node, "");
        assertEquals(List.of("put", "flush", "remove", "flush"), called);
    }

    static Preferences preferences(Map<String, String> disk) {
        return (Preferences)java.lang.reflect.Proxy.newProxyInstance(SemanticUiModelsTest.class.getClassLoader(),
            new Class<?>[]{Preferences.class}, (proxy, method, args) -> switch (method.getName()) {
                case "get" -> disk.getOrDefault((String)args[0], (String)args[1]);
                case "put" -> disk.put((String)args[0], (String)args[1]);
                case "remove" -> disk.remove((String)args[0]);
                case "flush" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }
    @Test public void guiSettingsPrecedenceAndKeysWithoutPreferences() throws Exception {
        var disk = new HashMap<String, String>();
        var prefs = preferences(disk);
        var env = Map.of("EDT_MCP_SEMANTIC_BULK_SESSIONS", "1", "EDT_MCP_SEMANTIC_INTRA_THREADS", "3",
            "EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS", "7", "EDT_MCP_SEMANTIC_QUERY_TEMPLATE", "env template");
        var props = Map.of("edt.mcp.semantic.bulkSessions", "3", "edt.mcp.semantic.intraThreads", "2",
            "edt.mcp.semantic.queryTemplate", "property template");
        var headless = SemanticSettings.from(env, props::get, Map.of(), 8);
        assertEquals(3, headless.bulkSessions());
        assertEquals(2, headless.intraThreads());
        assertEquals(headless, SemanticPreferences.settings(prefs, env, props::get, 8));
        disk.put("BULK_SESSIONS", "4");
        disk.put("PROVIDER", "openai");
        disk.put("QUERY_TEMPLATE", "pref template");
        var gui = SemanticPreferences.settings(prefs, env, props::get, 8);
        assertEquals(4, gui.bulkSessions());
        assertEquals(2, gui.intraThreads());
        assertEquals(7, gui.queryTimeout().toSeconds());
        assertEquals("pref template", gui.environment().get("EDT_MCP_SEMANTIC_QUERY_TEMPLATE"));
        assertEquals("plugin preference bulkSessions", gui.sources().get("EDT_MCP_SEMANTIC_BULK_SESSIONS"));
        assertEquals("system property edt.mcp.semantic.intraThreads", gui.sources().get("EDT_MCP_SEMANTIC_INTRA_THREADS"));
        assertEquals("environment variable EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS",
            gui.sources().get("EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS"));
        disk.put("BULK_SESSIONS", "0");
        assertFalse(SemanticPreferences.settings(prefs, env, props::get, 8).problems().isEmpty());
    }

    @Test public void builtinIgnoresOnlyDormantOpenAiPreferences() throws Exception {
        var disk = new HashMap<String, String>();
        var prefs = preferences(disk);
        var endpoint = Map.of("URL", "https://example.test/v1", "MODEL", "text-embedding-3-small",
            "QUERY_TEMPLATE", "query", "DOCUMENT_TEMPLATE", "document", "CHAIN", "endpoint",
            "OUTPUT_DIM", "1536", "TRUNCATE_DIM", "512", "REVISION", "rev", "TIMEOUT_SECONDS", "50");
        var values = new HashMap<>(endpoint);
        values.put("PROVIDER", "openai");
        SemanticPreferences.save(prefs, values);
        var openai = SemanticPreferences.settings(prefs, Map.of(), k -> null, 8);
        endpoint.forEach((k, v) -> assertEquals(k, v, openai.environment().get(SemanticPreferences.PREFIX + k)));
        values.put("PROVIDER", "builtin");
        SemanticPreferences.save(prefs, values);
        var builtin = SemanticPreferences.settings(prefs, Map.of(), k -> null, 8);
        assertEquals("builtin", builtin.providerKind());
        assertTrue(builtin.problems().isEmpty());
        endpoint.forEach((k, v) -> {
            assertFalse(k, builtin.environment().containsKey(SemanticPreferences.PREFIX + k));
            assertFalse(k, builtin.sources().containsKey(SemanticPreferences.PREFIX + k));
            assertEquals(k, v, disk.get(k));
        });
        // An operator's explicit overrides remain intact even when a dormant preference exists.
        var operator = SemanticPreferences.settings(prefs, Map.of("EDT_MCP_SEMANTIC_MODEL", "operator-model",
            "EDT_MCP_SEMANTIC_TRUNCATE_DIM", "128"), k -> k.equals("edt.mcp.semantic.truncateDim") ? "257" : null, 8);
        assertEquals("operator-model", operator.environment().get("EDT_MCP_SEMANTIC_MODEL"));
        assertEquals("257", operator.environment().get("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
        assertEquals("environment variable EDT_MCP_SEMANTIC_MODEL", operator.sources().get("EDT_MCP_SEMANTIC_MODEL"));
        assertEquals("system property edt.mcp.semantic.truncateDim", operator.sources().get("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
        var invalidOperator = SemanticPreferences.settings(prefs, Map.of("EDT_MCP_SEMANTIC_TRUNCATE_DIM", "2048"), k -> null, 8);
        assertEquals(1, invalidOperator.problems().size());
        assertTrue(invalidOperator.problems().get(0).contains("environment variable"));
        // Effective provider, not just the stored radio value, determines the policy.
        disk.remove("PROVIDER");
        assertEquals("512", SemanticPreferences.settings(prefs, Map.of("EDT_MCP_SEMANTIC_PROVIDER", "openai"),
            k -> null, 8).environment().get("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
        assertFalse(SemanticPreferences.settings(prefs, Map.of("EDT_MCP_SEMANTIC_PROVIDER", "openai"),
            k -> k.equals("edt.mcp.semantic.provider") ? "builtin" : null, 8).environment().containsKey("EDT_MCP_SEMANTIC_MODEL"));
        disk.put("PROVIDER", "openai");
        assertEquals(openai, SemanticPreferences.settings(prefs, Map.of(), k -> null, 8));
    }

    @Test public void queryCallSitesNeverInterruptSearchTasks() throws Exception {
        var root = java.nio.file.Path.of("").toAbsolutePath();
        while (root != null && !java.nio.file.Files.exists(root.resolve(".github/workflows/release.yml"))) { root = root.getParent(); }
        assertNotNull("Cannot locate repository", root);
        var directory = root.resolve("mcp/bundles/com.ditrix.edt.mcp.server.semantic/src/com/ditrix/edt/mcp/server/semantic");
        for (String name : List.of("SemanticSearchView", "SemanticQuickAccess")) {
            String source = java.nio.file.Files.readString(directory.resolve(name + ".java"));
            var interrupt = java.util.regex.Pattern.compile("(\\w+)\\s*\\.\\s*cancel\\s*\\(\\s*true\\s*\\)").matcher(source);
            while (interrupt.find()) {
                assertTrue(name + ": interrupting " + interrupt.group(1), name.equals("SemanticSearchView")
                    && interrupt.group(1).equals("previewTask"));
            }
            assertTrue(name + " must use noninterrupting query cancellation", source.contains("SemanticUi.cancelSearch("));
            assertTrue(name + " must pass a superseded guard into search", source.contains("superseded") || source.contains("abandoned::get"));
        }
        String ui = java.nio.file.Files.readString(directory.resolve("SemanticUi.java"));
        var helper = java.util.regex.Pattern.compile("static\\s+void\\s+cancelSearch\\s*\\([^)]*\\)\\s*\\{([^}]*)\\}").matcher(ui);
        assertTrue("SemanticUi.cancelSearch not found", helper.find());
        String body = helper.group(1).replaceAll("\\s+", "");
        assertTrue("SemanticUi.cancelSearch must not interrupt: " + body, body.contains(".cancel(false)") && !body.contains(".cancel(true)"));
    }

    @Test public void projectIndexClearOnlyDispatchesAfterConfirmation() {
        var calls = new ArrayList<String>();
        SemanticStatusContribution.confirmClear( message -> {
            assertTrue(message.contains("workspace")); calls.add("declined"); return false;
        }, () -> fail("Declined operation must not be dispatched"));
        SemanticStatusContribution.confirmClear( message -> {
            assertTrue(message.contains("workspace")); calls.add("confirmed"); return true;
        }, () -> calls.add("dispatch"));
        assertEquals(List.of("declined", "confirmed", "dispatch"), calls);
    }

    @Test public void settingsRoundTripNeverPersistsApiKey() throws Exception {
        Map<String, String> disk = new HashMap<>();
        Preferences prefs = preferences(disk);
        SemanticPreferences.save(prefs, Map.of("PROVIDER", "openai", "SCOPES", "all", "TRUNCATE_DIM", "128",
            "API_KEY", "secret", "DOC_DIRS", "docs" + java.io.File.pathSeparator + "shared", "TEST_DIRS", "features"));
        assertFalse(disk.containsValue("secret"));
        assertFalse(disk.containsKey("API_KEY"));
        var settings = SemanticPreferences.settings(prefs);
        assertEquals("openai", settings.providerKind());
        assertEquals(SemanticSettings.Scope.ALL, settings.scope());
        assertEquals(List.of("docs", "shared"), settings.documentationFolders());
        assertEquals(List.of("features"), settings.testFolders());
        assertEquals("128", settings.environment().get(SemanticPreferences.PREFIX + "TRUNCATE_DIM"));
        assertEquals(List.of("a", "b"), SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_TEST_DIRS",
            "a" + java.io.File.pathSeparator + "b")).testFolders());
    }

    @Test public void gpuVerdictMirrorsTheSidecarAutoChoice() {
        var basic = new GpuProbe.Adapter("Microsoft Basic Render Driver", 0, false, true);
        var software = new GpuProbe.Adapter("WARP", 8L << 30, true, false);
        assertEquals(UiMessages.text("gpuNone"), GpuProbe.verdict(List.of()));
        assertEquals(UiMessages.text("gpuNone"), GpuProbe.verdict(List.of(basic, software)));
        assertEquals(UiMessages.text("gpuNone"), GpuProbe.verdict(List.of(new GpuProbe.Adapter("Old", 4L << 30, false, false))));
        var small = new GpuProbe.Adapter("Intel UHD", 1L << 30, false, true);
        assertEquals(UiMessages.text("gpuSmall", "Intel UHD", "1024"), GpuProbe.verdict(List.of(small)));
        // A nominal 2 GB card that reports slightly less still qualifies (the sidecar's 1900 MB floor).
        var nominal = new GpuProbe.Adapter("Two", 1990L * 1024 * 1024, false, true);
        assertEquals(UiMessages.text("gpuFound", "Two", "1.9"), GpuProbe.verdict(List.of(small, nominal)));
        // The most dedicated memory wins; a tie keeps the first adapter.
        var first = new GpuProbe.Adapter("First", 8L << 30, false, true);
        var second = new GpuProbe.Adapter("Second", 8L << 30, false, true);
        assertEquals(UiMessages.text("gpuFound", "First", "8.0"), GpuProbe.verdict(List.of(small, first, second, basic)));
    }
    @Test public void gpuEnumerationRunsOnWindows() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"));
        var adapters = GpuProbe.adapters();
        assertFalse("DXGI always lists at least the software adapter", adapters.isEmpty());
        assertTrue(adapters.stream().allMatch(a -> a.name() != null && !a.name().isBlank() && a.vram() >= 0));
        assertFalse(GpuProbe.verdict(adapters).isBlank());
    }
    @Test public void bslHighlighterClassifiesRussianAndEnglishTokens() {
        String code = "// \u0412\u043e\u0437\u0432\u0440\u0430\u0449\u0430\u0435\u0442 \u043e\u0441\u0442\u0430\u0442\u043e\u043a.\n&\u041d\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435\n\u0424\u0443\u043d\u043a\u0446\u0438\u044f \u041e\u0441\u0442\u0430\u0442\u043e\u043a(\u0422\u043e\u0432\u0430\u0440) \u042d\u043a\u0441\u043f\u043e\u0440\u0442\n\t\u0417\u0430\u043f\u0440\u043e\u0441 = \"\u0412\u042b\u0411\u0420\u0410\u0422\u042c\n\t|\t1 \u041a\u0410\u041a \u041f\u043e\u043b\u0435\"; // \u0445\u0432\u043e\u0441\u0442\n\t\u0412\u043e\u0437\u0432\u0440\u0430\u0442 \u041d\u0435\u043e\u043f\u0440\u0435\u0434\u0435\u043b\u0435\u043d\u043e;\n\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438";
        var kinds = new LinkedHashMap<String, BslHighlighter.Kind>();
        for (var token : BslHighlighter.tokens(code)) { kinds.put(code.substring(token.start(), token.start() + token.length()), token.kind()); }
        assertEquals(BslHighlighter.Kind.COMMENT, kinds.get("// \u0412\u043e\u0437\u0432\u0440\u0430\u0449\u0430\u0435\u0442 \u043e\u0441\u0442\u0430\u0442\u043e\u043a."));
        assertEquals(BslHighlighter.Kind.PREPROCESSOR, kinds.get("&\u041d\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435"));
        assertEquals(BslHighlighter.Kind.KEYWORD, kinds.get("\u0424\u0443\u043d\u043a\u0446\u0438\u044f"));
        assertEquals(BslHighlighter.Kind.KEYWORD, kinds.get("\u042d\u043a\u0441\u043f\u043e\u0440\u0442"));
        assertEquals(BslHighlighter.Kind.KEYWORD, kinds.get("\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438"));
        assertEquals(BslHighlighter.Kind.KEYWORD, kinds.get("\u041d\u0435\u043e\u043f\u0440\u0435\u0434\u0435\u043b\u0435\u043d\u043e"));
        assertEquals(BslHighlighter.Kind.IDENTIFIER, kinds.get("\u041e\u0441\u0442\u0430\u0442\u043e\u043a"));
        assertEquals("A multi-line query string is one token", BslHighlighter.Kind.STRING, kinds.get("\"\u0412\u042b\u0411\u0420\u0410\u0422\u042c\n\t|\t1 \u041a\u0410\u041a \u041f\u043e\u043b\u0435\""));
        assertEquals(BslHighlighter.Kind.COMMENT, kinds.get("// \u0445\u0432\u043e\u0441\u0442"));
        assertEquals(BslHighlighter.Kind.OPERATOR, kinds.get(";"));
        var english = BslHighlighter.tokens("If a = \"x\"\"y\" Then EndIf");
        assertEquals(BslHighlighter.Kind.KEYWORD, english.get(0).kind());
        assertEquals("Doubled quotes stay inside the string", 6, english.get(3).length());
        assertEquals(BslHighlighter.Kind.KEYWORD, english.get(5).kind());
    }
    @Test public void previewStartsWithTheMethodCommentAndAnnotations() {
        var lines = List.of("EndProcedure", "", "// Returns the balance.", "// Parameters: none.", "&AtServer", "Function Balance()", "EndFunction");
        assertEquals(2, SemanticUi.withHeader(lines, 5));
        assertEquals("A comment at the top of the file is included", 0, SemanticUi.withHeader(List.of("// other", "Function F()"), 1) );
        assertEquals(1, SemanticUi.withHeader(List.of("EndFunction", "Function F()"), 1));
    }
    @Test public void hitsGroupByMetadataTypeAndObjectAndCountPerFilter() {
        var common = method("CommonModules/Stock/Module.bsl", "Balance");
        var manager = method("AccumulationRegisters/R5020B/ManagerModule.bsl", "Total");
        var form = method("Documents/Order/Forms/ItemForm/Module.bsl", "OnOpen");
        var app = method("Configuration/ManagedApplicationModule.bsl", "OnStart");
        assertEquals(List.of("CommonModules", "Stock", "Balance() \u2014 Returns stock."), SemanticUi.treePath(common));
        assertEquals(List.of("AccumulationRegisters", "R5020B (ManagerModule)", "Total() \u2014 Returns stock."), SemanticUi.treePath(manager));
        assertEquals(List.of("Documents", "Order.Forms.ItemForm", "OnOpen() \u2014 Returns stock."), SemanticUi.treePath(form));
        assertEquals("Configuration", SemanticUi.treePath(app).get(0));
        assertEquals("ManagedApplicationModule", SemanticUi.treePath(app).get(1));
        assertEquals(List.of("md/common_module", "md/common_module"), SemanticUi.groupIcons(common));
        assertEquals(List.of("md/accumulation_register", "md/accumulation_register"), SemanticUi.groupIcons(manager));
        assertEquals("A form module shows the form icon", List.of("md/document", "md/form"), SemanticUi.groupIcons(form));
        var withParameters = new MethodHit(new Location("P", "CommonModules/Stock/Module.bsl", 3, 5), "Get", 0, "h", false, false,
            "Function Get(Val Ref, Name = \"\") Export", "Stock.Get; exported");
        assertEquals("The tree shows the parameters", "Get(Ref, Name)", SemanticUi.treePath(withParameters).get(2));
        var docs = new DocumentationHit(new Location("P", "D:/docs/guide.md", 1, 2), List.of("Guide", "Stock"), "text");
        assertEquals(List.of(UiMessages.text("documentation"), "guide.md", "Guide > Stock"), SemanticUi.treePath(docs));
        assertEquals(List.of("icons/hit-doc.png", "icons/hit-doc.png"), SemanticUi.groupIcons(docs));
        var counts = SemanticUi.counts(List.of(common, manager, form, app, docs));
        assertEquals(Integer.valueOf(4), counts.get("methods"));
        assertEquals(Integer.valueOf(1), counts.get("documentation"));
        assertNull(counts.get("tests"));
        assertEquals(Integer.valueOf(1), counts.get("common"));
        assertEquals(Integer.valueOf(1), counts.get("manager"));
        assertEquals(Integer.valueOf(1), counts.get("form"));
    }
    static MethodHit method(String path, String name) {
        return new MethodHit(new Location("P", path, 3, 5), name, 0, "hash", false, false, name + "()",
            "X." + name + "; exported\nReturns stock.");
    }
    @Test public void statusSummaryIsOneShortLine() {
        var progress = new PhaseProgress("ready", 100.0, 22L, 22L, null, null, 0);
        var coverage = new Coverage(Readiness.ready, List.of(), "Vector generation available; Generation a86d7c9-2674; fingerprint ebe09d5019c8",
            Map.of("P", "English"), progress, progress, null);
        String summary = UiState.summary(coverage);
        assertFalse(summary, summary.contains("\n") || summary.contains("Generation") || summary.contains("fingerprint"));
        assertTrue(summary, summary.startsWith(UiState.shortState(coverage)));
        assertFalse("Provider identity stays out of the tooltip", UiState.detail(coverage).contains("fingerprint"));
        var counted = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.methods, "DEFAULT", 8014, 0, 0, "long detail"),
            new SourceCoverage(Source.documentation, "[docs]", 3, 1, 2, "long detail")), "Vector generation available", Map.of("P", "English"), null, null, null);
        assertEquals(String.join("\n", UiState.shortState(counted), UiMessages.text("methods") + ": 8014",
            UiMessages.text("documentation") + ": 3, " + UiMessages.text("briefPending", 1) + ", " + UiMessages.text("briefSkipped", 2)),
            UiState.detail(counted));
        var failed = new Coverage(Readiness.ready, List.of(), "m", Map.of(), progress, progress, "Offline");
        assertTrue(UiState.summary(failed).contains(" - Offline"));
    }
    @Test public void detailShowsWhenTheIndexLastCompletedAndARunningPassApplyingSettings() {
        long last = java.time.LocalDateTime.of(2026, 12, 9, 15, 40).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        var coverage = new Coverage(Readiness.indexing, List.of(), "Keyword-only. Settings changed: documentation folders; the running job is indexing them. Provider: none.",
            Map.of(), null, null, null, new Freshness(FreshnessState.indexing, last, "job", false, null, List.of()));
        String detail = UiState.detail(coverage);
        assertTrue(detail, detail.startsWith(UiState.shortState(coverage) + " · " + UiMessages.text("lastIndexed", "2026-12-09 15:40")));
        assertTrue(detail, detail.endsWith("\nSettings changed: documentation folders; the running job is indexing them."));
    }
    @Test public void folderLinesCountFilesAndNameASwapOnce() {
        var folders = new Coverage(Readiness.ready, List.of(
            new SourceCoverage(Source.documentation, "[docs]", 12, 0, 0, "Indexed folders: [docs]; matching files: 1; excluded or incomplete entries: []"),
            new SourceCoverage(Source.tests, "[docs]", 0, 0, 0, "No .feature files found in [docs]; they hold 1 Markdown file: "
                + "the documentation and test folders settings look swapped. Indexed folders: [docs]; matching files: 0; excluded or incomplete entries: []")),
            "ready", Map.of(), null, null, null);
        assertEquals(String.join("\n", UiState.shortState(folders),
            UiMessages.text("documentation") + ": " + UiMessages.text("folderCounts", "1", "12"),
            UiMessages.text("tests") + ": " + UiMessages.text("folderCounts", "0", "0") + " - " + UiMessages.text("foldersSwapped", "1", "Markdown"),
            UiMessages.text("foldersSwappedFix")), UiState.detail(folders));
        var both = new Coverage(Readiness.ready, List.of(
            new SourceCoverage(Source.documentation, "[f]", 0, 0, 0, "No .md/.markdown files found in [f]; they hold 1340 .feature files: "
                + "the documentation and test folders settings look swapped. Indexed folders: [f]; matching files: 0; excluded"),
            new SourceCoverage(Source.tests, "[d]", 0, 0, 0, "No .feature files found in [d]; they hold 2 Markdown files: "
                + "the documentation and test folders settings look swapped. Indexed folders: [d]; matching files: 0; excluded")),
            "ready", Map.of(), null, null, null);
        String detail = UiState.detail(both);
        assertTrue("Counts keep their digits: " + detail, detail.contains(UiMessages.text("foldersSwapped", "1340", ".feature")));
        var ignoring = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.tests, "[f]", 40, 0, 0,
            "Indexed folders: [f]; matching files: 9; excluded or incomplete entries: []; ignored by -: lines: 31; files above 32 MB: 0")),
            "ready", Map.of(), null, null, null);
        assertTrue(UiState.detail(ignoring), UiState.detail(ignoring).contains(UiMessages.text("tests") + ": "
            + UiMessages.text("folderCounts", "9", "40") + ", " + UiMessages.text("briefIgnored", "31")));
        String fix = UiMessages.text("foldersSwappedFix");
        assertEquals("One fix line for two swapped sources: " + detail, detail.indexOf(fix), detail.lastIndexOf(fix));
        assertFalse("Not indexed yet: no counts to show", UiState.detail(new Coverage(Readiness.ready, List.of(
            new SourceCoverage(Source.documentation, "[d]", 0, 0, 0, "Configured folders not indexed yet; run semantic_index action=start.")),
            "ready", Map.of(), null, null, null)).contains(UiMessages.text("folderCounts", "0", "0")));
    }
    @Test public void copyActionsGiveCallPathAndAgentDetails() {
        var common = new MethodHit(new Location("P", "CommonModules/Stock/Module.bsl", 12, 30), "Balance", 0, "h", false, true,
            "Function Balance(Val Item, Store = Undefined, \u0417\u043d\u0430\u0447 Date = \"a,b\") Export", "Stock.Balance; exported\nReturns the stock balance.");
        assertEquals("Stock.Balance(Item, Store, Date)", SemanticUi.callText(common));
        var manager = SemanticUiModelsTest.method("AccumulationRegisters/R5020B/ManagerModule.bsl", "Total");
        assertEquals("X.Total()", SemanticUi.callText(manager));
        var object = SemanticUiModelsTest.method("Catalogs/Units/ObjectModule.bsl", "Check");
        assertEquals("Object modules are called without a prefix", "Check()", SemanticUi.callText(object));
        // A platform-absolute root: "D:/WS/P" is relative on Linux CI.
        var project = java.nio.file.Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("WS").resolve("P");
        var docs = new DocumentationHit(new Location("P", project.resolve("docs").resolve("guide.md").toString(), 1, 2), List.of("Guide"), "text");
        assertNull(SemanticUi.callText(docs));
        var helper = new MethodHit(new Location("P", "CommonModules/Stock/Module.bsl", 40, 50), "Helper", 1, "h", false, false,
            "Procedure Helper(Value)", "Stock.Helper; non-exported\nInternal.");
        assertEquals("A non-exported method is not callable through its module", "Helper(Value)", SemanticUi.callText(helper));
        assertEquals("src/CommonModules/Stock/Module.bsl", SemanticUi.relativePath(common, project));
        assertEquals("docs/guide.md", SemanticUi.relativePath(docs, project));
        if (java.io.File.separatorChar == '/') {
            // Off Windows a backslash is part of a name: copied paths and tree labels keep it.
            var named = new DocumentationHit(new Location("P", project.resolve("docs").resolve("a\\b.md").toString(), 1, 2), List.of("A"), "text");
            assertEquals("docs/a\\b.md", SemanticUi.relativePath(named, project));
            assertEquals("a\\b.md", SemanticUi.treePath(named).get(1));
        }
        String info = SemanticUi.info(common, project);
        for (String line : List.of("Project: P", "Project path: " + project, "File: src/CommonModules/Stock/Module.bsl",
            "Absolute path: " + project.resolve("src").resolve("CommonModules/Stock/Module.bsl"), "Lines: 12-30", "Source: methods",
            "Module kind: common", "Method: Balance", "Call: Stock.Balance(Item, Store, Date)", "Deprecated: yes",
            "Description: Returns the stock balance.")) {
            assertTrue(info, info.lines().anyMatch(line::equals));
        }
        assertTrue(SemanticUi.info(docs, null).contains("Headings: Guide"));
    }
    @Test public void methodIconsSplitFunctionsAndProceduresAndExportState() {
        var function = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 1, 2), "Get", 0, "h", false, false,
            "Function Get() Export", "S.Get; exported");
        var procedure = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 3, 4), "Run", 1, "h", false, false,
            "Procedure Run()", "S.Run; non-exported");
        var asyncRu = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 5, 6), "A", 2, "h", false, false,
            "\u0410\u0441\u0438\u043d\u0445 \u0424\u0443\u043d\u043a\u0446\u0438\u044f A() \u042d\u043a\u0441\u043f\u043e\u0440\u0442", "S.A; exported");
        assertEquals(List.of("bsl/obj16/meth_exp_obj", "bsl/ovr16/function_co"), SemanticUi.methodIcon(function));
        assertEquals(List.of("bsl/obj16/meth_obj", "bsl/ovr16/procedure_co"), SemanticUi.methodIcon(procedure));
        assertEquals(List.of("bsl/obj16/meth_exp_obj", "bsl/ovr16/function_co"), SemanticUi.methodIcon(asyncRu));
    }
    @Test public void weakDenseHitsAreTheTailBelowTheBest() {
        var best = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 1, 2), "Pause", 0, "h", false, false,
            "Procedure Pause(Time) Export", "S.Pause; common; exported; KNN score: 0.5957773\nPause.");
        var tail = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 3, 4), "Close", 1, "h", false, false,
            "Function Close() Export", "S.Close; common; exported; KNN score: 0.31365708\nClose.");
        var near = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 5, 6), "Wait", 2, "h", false, false,
            "Function Wait() Export", "S.Wait; common; exported; KNN score: 0.52\n");
        var keyword = SemanticUiModelsTest.method("CommonModules/S/Module.bsl", "Other");
        assertEquals(0.5957773, SemanticUi.knnScore(best), 1e-9);
        assertNull(SemanticUi.knnScore(keyword));
        Double top = SemanticUi.knnScore(best);
        assertFalse(SemanticUi.weak(best, top, 80));
        assertFalse(SemanticUi.weak(near, top, 80));
        assertTrue(SemanticUi.weak(tail, top, 80));
        assertEquals("100%", SemanticUi.confidence(best, top));
        assertEquals("53%", SemanticUi.confidence(tail, top));
        assertEquals("Keyword hits have no confidence", "", SemanticUi.confidence(keyword, top));
        var negative = new MethodHit(new Location("P", "CommonModules/S/Module.bsl", 7, 8), "Far", 3, "h", false, false,
            "Function Far() Export", "S.Far; common; exported; KNN score: -0.1\n");
        assertFalse("0 hides even a negative similarity", SemanticUi.weak(negative, top, 0));
        assertTrue(SemanticUi.weak(negative, top, 80));
        assertEquals("0%", SemanticUi.confidence(negative, top));
        assertFalse("A negative best hides nothing", SemanticUi.weak(negative, -0.05, 80));
        assertEquals("", SemanticUi.confidence(negative, -0.05));
        assertFalse("A 0% threshold keeps every hit", SemanticUi.weak(tail, top, 0));
        assertTrue("A 100% threshold keeps only the best", SemanticUi.weak(near, top, 100));
        assertFalse("Keyword and hybrid hits are never weak", SemanticUi.weak(keyword, top, 80));
        var settings = SemanticSettings.from(java.util.Map.of());
        assertEquals(80, settings.minRelativeScore());
        assertEquals(50, SemanticSettings.from(java.util.Map.of("EDT_MCP_SEMANTIC_MIN_RELATIVE_SCORE", "50")).minRelativeScore());
        var invalid = SemanticSettings.from(java.util.Map.of("EDT_MCP_SEMANTIC_MIN_RELATIVE_SCORE", "150"));
        assertEquals("An invalid threshold falls back to the default", 80, invalid.minRelativeScore());
        assertTrue(invalid.problems().toString(), invalid.problems().stream().anyMatch(p -> p.contains("MIN_RELATIVE_SCORE")));
    }
    @Test public void workspaceGroupingAndFilterLabels() {
        var docs = new DocumentationHit(new Location("", "D:/docs/a.md", 1, 2), List.of("Title"), "text");
        assertEquals("", SemanticUi.workspaceTreePath(docs).get(0));
        assertNull(SemanticUi.projectLocation(""));
        assertEquals("P", SemanticUi.workspaceTreePath(method("CommonModules/M/Module.bsl", "Find")).get(0));
        assertEquals(UiMessages.text("allProjects"), UiState.projectLabel(Set.of()));
        assertEquals("P", UiState.projectLabel(Set.of("P")));
        assertEquals(UiMessages.text("projectCount", 2), UiState.projectLabel(Set.of("P", "Q")));
        var memento = org.eclipse.ui.XMLMemento.createWriteRoot("view");
        UiState.saveProjectFilter(memento, Set.of("P", "Q"));
        assertEquals(Set.of("P", "Q"), UiState.projectFilter(memento));
        assertEquals(Set.of(), UiState.projectFilter(null));
        var incomplete = new Coverage(Readiness.stopped, List.of(), "Settings changed: documentation folders not indexed yet; start indexing.", Map.of());
        assertEquals(UiMessages.text("incomplete"), UiState.state(incomplete));
        assertTrue(UiState.summary(incomplete).contains(UiMessages.text("changedDocs")));
    }

    @Test public void permanentSkipsKeepTheIndexCompleteButPendingWorkDoesNot() {
        var skipped = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.documentation, "[docs]", 10, 0, 3,
            "missing folder in one project")), "Vector generation available; dense, hybrid on request", Map.of());
        assertFalse("A missing folder or an oversize file never goes away by re-indexing", UiState.incomplete(skipped));
        var pending = new Coverage(Readiness.ready, List.of(new SourceCoverage(Source.methods, "DEFAULT", 10, 2, 0, "")),
            "Vector generation available; dense, hybrid on request", Map.of());
        assertTrue(UiState.incomplete(pending));
    }
}
