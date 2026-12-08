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
            "Given stock", 0, List.of());
        assertEquals("Given stock", SemanticUi.preview(test));
        assertTrue(SemanticUi.hitLabel(test).contains("Feature > Scenario"));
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
        assertTrue(rendered.contains("English"));
        assertTrue(rendered.contains("ETA unavailable"));
        String confirm = UiState.clearMessage(new CacheStatus(1024, 3));
        assertTrue(confirm.contains("1,024")); assertTrue(confirm.contains("3"));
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
        var element = new SemanticQuickAccess.Element("base", "typed query", 7, hit);
        assertEquals("0007", element.getSortLabel());
        assertEquals("base/path::Find#2", element.getId());
        assertTrue(element.getMatchLabel().contains("typed query"));
        assertTrue(element.getLabel().contains("Module.Find"));
        assertTrue(element.getLabel().contains("First comment"));
        assertFalse(element.getLabel().contains("Second comment"));
        assertTrue(element.getLabel().contains("deprecated"));
        assertTrue(element.getLabel().contains("non-exported"));
        assertEquals(element.getId(), new SemanticQuickAccess.Element("base", "different", 0, hit).getId());
        assertTrue(new SemanticQuickAccess.Element("base", "typed query", 0, null).getMatchLabel().contains("typed query"));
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
        SemanticStatusContribution.confirmClear("Project-X", message -> {
            assertTrue(message.contains("Project-X")); calls.add("declined"); return false;
        }, () -> fail("Declined operation must not be dispatched"));
        SemanticStatusContribution.confirmClear("Project-X", message -> {
            assertTrue(message.contains("Project-X")); calls.add("confirmed"); return true;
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
}
