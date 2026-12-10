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
            assertTrue(root.getChildren()[0] instanceof Link);
            assertEquals("<a>" + UiMessages.text("documentationLink") + "</a>",
                ((Link) root.getChildren()[0]).getText());
            var key = controls(root).filter(c -> c instanceof Text && (c.getStyle() & SWT.PASSWORD) != 0)
                .map(c -> (Text)c).findFirst().orElseThrow();
            Text bulk = field(root, "BULK_SESSIONS");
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
            assertEquals("The inherited value stays the hint", "1", bulk.getMessage());
        } finally {
            if (previous == null) { System.clearProperty(property); } else { System.setProperty(property, previous); }
            page.dispose(); shell.dispose(); if (own) { display.dispose(); }
        }
    }

    @Test public void aDeviceChangeAsksForARestartAndAScopeChangeDoesNot() throws Exception {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        var prompts = new java.util.ArrayList<String>();
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", k -> { }, "", java.util.Map.of());
            page.restartPrompt = prompts::add;
            var combos = controls(root).filter(c -> c instanceof Combo).map(c -> (Combo) c).toList();
            Combo device = combos.stream().filter(c -> java.util.List.of(c.getItems()).contains("gpu")).findFirst().orElseThrow();
            Combo scope = combos.stream().filter(c -> c != device).findFirst().orElseThrow();
            device.select(java.util.List.of(device.getItems()).indexOf("cpu"));
            assertTrue(page.performOk());
            assertEquals(java.util.List.of(UiMessages.text("providerRestart")), prompts);
            assertTrue(page.performOk());
            assertEquals("a second Apply with nothing changed does not ask again", 1, prompts.size());
            scope.select((scope.getSelectionIndex() + 1) % scope.getItemCount());
            assertTrue(page.performOk());
            assertEquals("the scope is read live", 1, prompts.size());
            page.performDefaults();
            assertTrue(page.performOk());
            assertEquals("Restore Defaults moves the device off the persisted cpu", 2, prompts.size());
        } finally {
            page.dispose(); shell.dispose(); if (own) { display.dispose(); }
        }
    }

    @Test public void inheritedProblemsDoNotBlockApplyAndWarningsAreVisible() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        var secureWrites = new java.util.ArrayList<String>();
        String property = "edt.mcp.semantic.apiKey";
        String previous = System.getProperty(property);
        System.setProperty(property, "must-not-leak");
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", secureWrites::add, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_IDLE_MINUTES", "0"));
            assertTrue(labels(root).contains("environment variable EDT_MCP_SEMANTIC_IDLE_MINUTES"));
            assertTrue(labels(root).contains(property + " system property refused"));
            assertFalse(labels(root).contains("must-not-leak"));
            field(root, "BULK_SESSIONS").setText("0");
            assertFalse(page.performOk()); // A preference's own validation still blocks saving.
            field(root, "BULK_SESSIONS").setText("1");
            field(root, "apiKey").setText("new-key");
            page.performApply();
            assertEquals("1", disk.get("BULK_SESSIONS"));
            assertEquals(java.util.List.of("new-key"), secureWrites);
            assertNull(page.getErrorMessage());
            assertTrue(labels(root).contains("environment variable EDT_MCP_SEMANTIC_IDLE_MINUTES"));
            assertTrue(labels(root).contains(property + " system property refused"));
        } finally {
            if (previous == null) { System.clearProperty(property); } else { System.setProperty(property, previous); }
            page.dispose(); shell.dispose(); if (own) { display.dispose(); }
        }
    }

    @Test public void inheritedValuesShowAsHintsAfterDefaultsAndApply() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        disk.put("BULK_SESSIONS", "1");
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", k -> {}, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_BULK_SESSIONS", "2", "EDT_MCP_SEMANTIC_API_KEY", "env-secret"));
            assertEquals("1", field(root, "BULK_SESSIONS").getText());
            assertEquals("The hint is what applies once the stored value is cleared", "2", field(root, "BULK_SESSIONS").getMessage());
            page.performDefaults();
            assertEquals("", field(root, "BULK_SESSIONS").getText());
            assertEquals("Defaults show the inherited value", "2", field(root, "BULK_SESSIONS").getMessage());
            field(root, "BULK_SESSIONS").setText("1");
            field(root, "apiKey").setText("secure-key");
            page.performApply();
            assertEquals("1", disk.get("BULK_SESSIONS"));
            field(root, "BULK_SESSIONS").setText("");
            field(root, "apiKey").setText("");
            page.performApply();
            assertFalse(disk.containsKey("BULK_SESSIONS"));
            assertEquals("2", field(root, "BULK_SESSIONS").getMessage());
            assertFalse(labels(root).contains("env-secret"));
            assertFalse(controls(root).anyMatch(c -> c instanceof Text t && "env-secret".equals(t.getMessage())));
        } finally { page.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void providerSwitchKeepsDormantPageValues() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        disk.put("PROVIDER", "openai");
        disk.put("MODEL", "text-embedding-3-small");
        disk.put("TRUNCATE_DIM", "512");
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", k -> {}, "", java.util.Map.of());
            selectProvider(root, "builtin");
            assertTrue(page.performOk());
            assertEquals("text-embedding-3-small", disk.get("MODEL"));
            assertEquals("512", disk.get("TRUNCATE_DIM"));
            assertFalse(SemanticPreferences.settings(SemanticUiModelsTest.preferences(disk), java.util.Map.of(), k -> null, 8)
                .environment().containsKey("EDT_MCP_SEMANTIC_MODEL"));
            selectProvider(root, "openai");
            assertTrue(page.performOk());
            assertEquals("text-embedding-3-small", field(root, "MODEL").getText());
            assertEquals("512", field(root, "TRUNCATE_DIM").getText());
            assertEquals("512", SemanticPreferences.settings(SemanticUiModelsTest.preferences(disk), java.util.Map.of(), k -> null, 8)
                .environment().get("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
        } finally { page.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void settingsAreTabbedConnectionTabOnlyForOpenAiAndFieldsCarryHints() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>()), "", k -> {}, "",
                java.util.Map.of());
            var tabs = (org.eclipse.swt.custom.CTabFolder) controls(root).filter(org.eclipse.swt.custom.CTabFolder.class::isInstance).findFirst().orElseThrow();
            java.util.function.Supplier<java.util.List<String>> titles = () ->
                java.util.Arrays.stream(tabs.getItems()).map(org.eclipse.swt.custom.CTabItem::getText).toList();
            // General holds provider, indexing and cache; a provider's own tab shows only while it is selected.
            assertEquals(java.util.List.of(UiMessages.text("generalTab"), UiMessages.text("builtinGroup")), titles.get());
            assertSame(group(root, "builtinGroup"), tabs.getItem(1).getControl());
            assertSame(tabs.getItem(0).getControl(), group(root, "indexingGroup").getParent());
            assertSame(tabs.getItem(0).getControl(), group(root, "cache").getParent());
            clickProvider(root, "openai");
            assertEquals(java.util.List.of(UiMessages.text("generalTab"), UiMessages.text("openaiGroup")), titles.get());
            assertSame(group(root, "openaiGroup"), tabs.getItem(1).getControl());
            assertFalse(group(root, "builtinGroup").isVisible());
            clickProvider(root, "none");
            assertEquals(java.util.List.of(UiMessages.text("generalTab")), titles.get());
            assertFalse(group(root, "openaiGroup").isVisible());
            // The GPU verdict sits next to the device choice.
            page.showGpu(java.util.concurrent.CompletableFuture.completedFuture("GPU found: Test, 8.0 GB; auto uses it"));
            for (int i = 0; i < 100 && !"GPU found: Test, 8.0 GB; auto uses it".equals(page.gpu.getText()); i++) {
                if (!display.readAndDispatch()) { Thread.onSpinWait(); }
            }
            assertEquals("GPU found: Test, 8.0 GB; auto uses it", page.gpu.getText());
            // Empty fields show the value in effect, so a blank field is never a mystery.
            assertEquals("http://localhost:1234/v1", field(root, "URL").getMessage());
            assertEquals("search_query: ", field(root, "QUERY_TEMPLATE").getMessage());
            assertEquals("search_document: ", field(root, "DOCUMENT_TEMPLATE").getMessage());
            assertEquals("mean+normalize", field(root, "CHAIN").getMessage());
            assertEquals("768", field(root, "OUTPUT_DIM").getMessage());
            assertEquals("256", field(root, "TRUNCATE_DIM").getMessage());
            assertEquals("74", field(root, "TIMEOUT_SECONDS").getMessage());
            assertEquals(UiMessages.text("revisionHint"), field(root, "REVISION").getMessage());
            assertEquals(UiMessages.text("apiKeyHint"), field(root, "apiKey").getMessage());
            // Model-dependent hints follow the model as typed (ProviderFactory takes them from its descriptor).
            field(root, "MODEL").setText("intfloat/multilingual-e5-small");
            assertEquals("query: ", field(root, "QUERY_TEMPLATE").getMessage());
            assertEquals("passage: ", field(root, "DOCUMENT_TEMPLATE").getMessage());
            assertEquals("384", field(root, "OUTPUT_DIM").getMessage());
            assertEquals("384", field(root, "TRUNCATE_DIM").getMessage());
            field(root, "MODEL").setText("my-endpoint-model");
            field(root, "OUTPUT_DIM").setText("1024");
            assertEquals("endpoint", field(root, "CHAIN").getMessage());
            assertEquals("1024", field(root, "TRUNCATE_DIM").getMessage());
            assertEquals(UiMessages.text("templateHint"), field(root, "QUERY_TEMPLATE").getMessage());
            field(root, "OUTPUT_DIM").setText("");
            field(root, "MODEL").setText("");
            assertEquals("search_query: ", field(root, "QUERY_TEMPLATE").getMessage());
            assertEquals("256", field(root, "TRUNCATE_DIM").getMessage());
            assertTrue("Hints are not saved as values", page.performOk());
            assertNotNull(group(root, "indexingStatus"));
        } finally { page.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void hitsShowAsATreeWithKindIconsAndFilterCounts() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var view = new SemanticSearchView();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, java.util.List.of("P"));
            var tree = controls(content).filter(Tree.class::isInstance).map(Tree.class::cast).findFirst().orElseThrow();
            var methodsFilter = controls(content).filter(c -> c instanceof Button b && b.getText().equals(UiMessages.text("methods")))
                .map(Button.class::cast).findFirst().orElseThrow();
            // Every source is searched when the view opens.
            for (String source : java.util.List.of("methods", "documentation", "tests")) {
                assertTrue(source, controls(content).anyMatch(c -> c instanceof Button b && b.getText().equals(UiMessages.text(source)) && b.getSelection()));
            }
            var best = SemanticUiModelsTest.method("CommonModules/Stock/Module.bsl", "Balance");
            var manager = SemanticUiModelsTest.method("AccumulationRegisters/R5020B/ManagerModule.bsl", "Total");
            var sibling = SemanticUiModelsTest.method("CommonModules/Stock/Module.bsl", "Reserve");
            view.showHits(java.util.List.of(best, manager, sibling));
            // Groups in the order of their best hit; members in rank order.
            assertEquals(1, tree.getItemCount());
            assertEquals("P", tree.getItem(0).getText());
            assertEquals("CommonModules", tree.getItem(0).getItem(0).getText());
            assertEquals("AccumulationRegisters", tree.getItem(0).getItem(1).getText());
            var stock = tree.getItem(0).getItem(0).getItem(0);
            assertNotNull("Methods carry an icon", stock.getItem(0).getImage());
            assertEquals("Stock", stock.getText());
            assertEquals(2, stock.getItemCount());
            assertTrue(stock.getItem(0).getText().startsWith("Balance"));
            assertTrue(stock.getItem(1).getText().startsWith("Reserve"));
            assertEquals("The best hit is selected", 0, view.selectedHit());
            tree.setSelection(stock.getItem(1));
            assertEquals(2, view.selectedHit());
            var preview = controls(content).filter(org.eclipse.swt.custom.StyledText.class::isInstance)
                .map(org.eclipse.swt.custom.StyledText.class::cast).findFirst().orElseThrow();
            preview.setText("leaf source");
            tree.setSelection(tree.getItem(0));
            assertEquals("A group is not a hit", -1, view.selectedHit());
            tree.notifyListeners(SWT.Selection, new Event());
            assertEquals("A group clears the leaf's preview", "", preview.getText());
            assertFalse("Nothing to copy for a group", view.copyInfo.isEnabled());
            tree.setSelection(stock.getItem(0));
            tree.notifyListeners(SWT.Selection, new Event());
            assertTrue(view.copyCall.isEnabled());
            assertTrue(view.copyPath.isEnabled());
            assertTrue(view.copyInfo.isEnabled());
            assertEquals(UiMessages.text("copyCallLabel"), view.copyCall.getText());
            assertEquals(UiMessages.text("copyCall"), view.copyCall.getToolTipText());
            assertNotNull("Groups carry the metadata icon when EDT's icons are installed",
                org.eclipse.core.runtime.Platform.getBundle(SemanticUi.MD_ICONS) == null ? "absent" : tree.getItem(0).getItem(0).getImage());
            assertEquals(UiMessages.text("methods") + " (3)", methodsFilter.getText());
            // One grid: options and sources over module kinds, columns aligned, room reserved for counts, every option with an icon.
            var filters = (Composite) content.getChildren()[2];
            var options = filters.getChildren();
            int columns = ((org.eclipse.swt.layout.GridLayout) filters.getLayout()).numColumns;
            assertEquals(5, columns);
            assertEquals(2 * columns, options.length);
            for (var option : options) {
                assertNotNull(((Button) option).getText(), ((Button) option).getImage());
                assertNotNull("Every filter explains itself: " + ((Button) option).getText(), ((Button) option).getToolTipText());
            }
            assertTrue(((org.eclipse.swt.layout.GridData) methodsFilter.getLayoutData()).widthHint > 0);
            filters.layout(true);
            for (int i = 0; i < columns; i++) { assertEquals("Column " + i + " is aligned", options[i].getLocation().x, options[i + columns].getLocation().x); }
            assertFalse("Nothing weak to show", view.showAll.isEnabled());
            var other = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.MethodHit(
                new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("Q", "CommonModules/Stock/Module.bsl", 1, 2),
                "Balance", 0, "h", false, false, "Procedure Balance() Export", "Stock.Balance; common; exported");
            view.showHits(java.util.List.of(best, other, sibling));
            assertEquals(2, tree.getItemCount());
            assertEquals("P", tree.getItem(0).getText());
            assertEquals("Q", tree.getItem(1).getText());
            assertNotNull(tree.getItem(1).getImage());
            tree.setSelection(tree.getItem(1).getItem(0).getItem(0).getItem(0));
            assertEquals(1, view.selectedHit());
            view.showHits(java.util.List.of(best, manager, sibling));
            stock = tree.getItem(0).getItem(0).getItem(0);

            // A pending leaf preview never lands on replaced results.
            tree.setSelection(stock.getItem(0));
            tree.notifyListeners(SWT.Selection, new Event());
            view.showHits(java.util.List.of());
            long until = System.currentTimeMillis() + 1500;
            while (System.currentTimeMillis() < until) {
                if (!tree.getDisplay().readAndDispatch()) { try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
            }
            assertEquals("", preview.getText());
            // Dense hits below the threshold share of the best score stay hidden until "Show all".
            view.cutoff = () -> 80;
            var pause = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.MethodHit(new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("P", "CommonModules/S/Module.bsl", 1, 2), "Pause", 0, "h", false, false,
                "Procedure Pause(Time) Export", "S.Pause; common; exported; KNN score: 0.5957773\nPause.");
            var close = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.MethodHit(new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("P", "CommonModules/S/Module.bsl", 3, 4), "Close", 1, "h", false, false,
                "Function Close() Export", "S.Close; common; exported; KNN score: 0.31365708\nClose.");
            view.showHits(java.util.List.of(pause, close));
            assertEquals(1, tree.getItem(0).getItem(0).getItem(0).getItemCount());
            assertEquals(2, tree.getColumnCount());
            tree.getParent().setSize(400, 200);
            tree.getParent().layout(true);
            assertTrue("The confidence column is visible", tree.getColumn(0).getWidth() + tree.getColumn(1).getWidth() <= tree.getParent().getClientArea().width);
            assertTrue(tree.getColumn(1).getWidth() > 0);
            // A hybrid search ranks by words too: no confidence column.
            view.hybrid.setSelection(true);
            view.showHits(java.util.List.of(pause, close));
            assertTrue(view.confidenceShown());
            assertTrue(view.showAll.isEnabled());
            assertEquals(UiMessages.text("hybridTip"), view.hybrid.getToolTipText());
            view.showHits(java.util.List.of(pause, close), false);
            assertFalse(view.confidenceShown());
            assertFalse(view.showAll.isEnabled());
            assertEquals(2, tree.getItem(0).getItem(0).getItem(0).getItemCount());
            view.hybrid.setSelection(false);
            view.showHits(java.util.List.of(pause, close));
            assertTrue(view.confidenceShown());
            // The toggle re-ran the (empty) query; show the dense hits again.
            view.showHits(java.util.List.of(pause, close));
            assertEquals(UiMessages.text("confidence"), tree.getColumn(1).getText());
            assertEquals("100%", tree.getItem(0).getItem(0).getItem(0).getItem(0).getText(1));
            assertEquals(UiMessages.text("methods") + " (1)", methodsFilter.getText());
            assertTrue(view.showAll.isEnabled());
            assertEquals(UiMessages.text("showAllCount", 1), view.showAll.getText());
            assertEquals(UiMessages.text("showAll", 1, 80), view.showAll.getToolTipText());
            view.showAll.setSelection(true);
            view.showAll.notifyListeners(SWT.Selection, new Event());
            assertEquals(2, tree.getItem(0).getItem(0).getItem(0).getItemCount());
            assertEquals(UiMessages.text("showAllPressed", 1, 80), view.showAll.getToolTipText());
            assertEquals("53%", tree.getItem(0).getItem(0).getItem(0).getItem(1).getText(1));
            assertEquals("The weak hit is shown greyed", SemanticUi.muted(tree.getForeground().getRGB(), tree.getBackground().getRGB()),
                tree.getItem(0).getItem(0).getItem(0).getItem(1).getForeground().getRGB());
            view.showAll.setSelection(false);
            view.cutoff = () -> 0;
            view.showHits(java.util.List.of(pause, close));
            assertEquals("A 0% threshold hides nothing", 2, tree.getItem(0).getItem(0).getItem(0).getItemCount());
            assertFalse(view.showAll.isEnabled());
            // Two files named alike in different folders stay two nodes, each naming its folder.
            var salesDoc = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.DocumentationHit(
                new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("P", "D:/w/docs/sales/README.md", 1, 5), java.util.List.of("Sales"), "Sales.");
            var stockDoc = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.DocumentationHit(
                new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("P", "D:/w/docs/stock/README.md", 1, 5), java.util.List.of("Stock"), "Stock.");
            view.showHits(java.util.List.of(salesDoc, stockDoc));
            var files = tree.getItem(0).getItem(0);
            assertEquals(2, files.getItemCount());
            assertEquals("README.md (sales)", files.getItem(0).getText());
            assertEquals("README.md (stock)", files.getItem(1).getText());
            view.showHits(java.util.List.of());
            assertEquals(UiMessages.text("methods"), methodsFilter.getText());
            assertEquals(0, tree.getItemCount());
        } finally { view.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void anEmptyFieldHintsTheValueThatAppliesWithoutItsOverride() {
        assumeDisplay();
        Display display = Display.getCurrent();
        if (display == null) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        try {
            var stored = new java.util.HashMap<String, String>(java.util.Map.of("MIN_RELATIVE_SCORE", "50", "GPU_BATCH", "8"));
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(stored), "", k -> {}, "", java.util.Map.of());
            assertEquals("50", field(root, "MIN_RELATIVE_SCORE").getText());
            assertEquals("Cleared, the default applies", "80", field(root, "MIN_RELATIVE_SCORE").getMessage());
            assertEquals("16", field(root, "GPU_BATCH").getMessage());
            assertEquals("Purpose, then the labelled default", UiMessages.text("GPU_BATCHTip") + "\n\n" + UiMessages.text("inheritedDefault", "16"),
                field(root, "GPU_BATCH").getToolTipText());
        } finally { page.dispose(); shell.dispose(); }
        shell = new Shell(display);
        page = new SemanticPreferencePage();
        try {
            // A path inherited from the environment names its variable instead of showing a bare path.
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>()), "", k -> {}, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_TEST_DIRS", "D:/fixtures/tests"));
            assertEquals(UiMessages.text("TEST_DIRSTip") + "\n\n" + UiMessages.text("inheritedFromEnv", "EDT_MCP_SEMANTIC_TEST_DIRS", "D:/fixtures/tests"),
                field(root, "TEST_DIRS").getToolTipText());
        } finally { page.dispose(); shell.dispose(); }
    }
    @Test public void eachFolderFieldHasACheckButtonAboveIt() {
        assumeDisplay();
        Display display = Display.getCurrent();
        if (display == null) { display = new Display(); }
        var shell = new Shell(display);
        var page = new SemanticPreferencePage();
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>()), "", k -> {}, "", java.util.Map.of());
            var all = controls(root).toList();
            for (String id : java.util.List.of("DOC_DIRS", "TEST_DIRS")) {
                Text text = field(root, id);
                int at = all.indexOf(text);
                // One row of caption, result and Check, then the full-width field below it.
                assertTrue(id, all.get(at - 1) instanceof Button button && button.getText().equals(UiMessages.text("checkFolders"))
                    && UiMessages.text("checkFoldersTip").equals(button.getToolTipText()));
                if (SemanticUi.service() == null) {
                    var check = (Button) all.get(at - 1);
                    var result = (Label) all.get(at - 2);
                    assertEquals(UiMessages.text(id), ((Label) all.get(at - 3)).getText());
                    check.notifyListeners(SWT.Selection, new org.eclipse.swt.widgets.Event());
                    assertEquals(UiMessages.text("checkNoService"), result.getText());
                    text.setText(text.getText() + "\n-:x");
                    assertEquals("An edit clears a shown result", "", result.getText());
                }
            }
        } finally { page.dispose(); shell.dispose(); }
    }
    @Test public void aBlankFolderFieldIsCheckedWithTheInheritedFolders() {
        assumeDisplay();
        Display display = Display.getCurrent();
        if (display == null) { display = new Display(); }
        var shell = new Shell(display);
        var page = new SemanticPreferencePage();
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>()), "", k -> {}, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_TEST_DIRS", "fixtures/tests"));
            // A relative folder: a drive letter's ':' would split on Unix, where ':' is the path separator.
            assertEquals(java.util.List.of("fixtures/tests"), page.checkLines("TEST_DIRS"));
            assertEquals(java.util.List.of(), page.checkLines("DOC_DIRS"));
            field(root, "TEST_DIRS").setText("+:features\n-:External/");
            assertEquals("The typed lines win", java.util.List.of("+:features", "-:External/"), page.checkLines("TEST_DIRS"));
        } finally { page.dispose(); shell.dispose(); }
    }
    @Test public void everyPreferenceControlExplainsItselfOnHover() {
        assumeDisplay();
        Display display = Display.getCurrent();
        if (display == null) { display = new Display(); }
        for (String provider : java.util.List.of("builtin", "openai")) {
            Shell shell = new Shell(display);
            var page = new SemanticPreferencePage();
            try {
                var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>(java.util.Map.of("PROVIDER", provider))),
                    "", k -> {}, "", java.util.Map.of());
                var missing = new java.util.ArrayList<String>();
                controls(root).forEach(c -> {
                    boolean input = c instanceof Button || c instanceof Text || c instanceof Combo || c instanceof Group || c instanceof Link;
                    // A field caption: the label right before an input in a two-column grid.
                    boolean caption = false;
                    if (c instanceof Label && c.getParent() != null) {
                        var siblings = java.util.Arrays.asList(c.getParent().getChildren());
                        int at = siblings.indexOf(c);
                        caption = at + 1 < siblings.size() && (siblings.get(at + 1) instanceof Text || siblings.get(at + 1) instanceof Combo
                            || siblings.get(at + 1) instanceof Button && (siblings.get(at + 1).getStyle() & SWT.CHECK) != 0);
                    }
                    if ((input || caption) && (c.getToolTipText() == null || c.getToolTipText().isBlank())) {
                        missing.add(c.getClass().getSimpleName() + ":" + (c instanceof Label l ? l.getText() : c instanceof Button b ? b.getText()
                            : c instanceof Group g ? g.getText() : c.toString()));
                    }
                });
                assertTrue(provider + ": " + missing, missing.isEmpty());
                var folder = controls(root).filter(org.eclipse.swt.custom.CTabFolder.class::isInstance).map(org.eclipse.swt.custom.CTabFolder.class::cast).findFirst().orElseThrow();
                for (var item : folder.getItems()) { assertNotNull(item.getText(), item.getToolTipText()); }
            } finally { page.dispose(); shell.dispose(); }
        }
    }
    @Test public void modelHintsFollowTheFactoryOverInheritedDimensions() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        try {
            // A known model's own output dimension wins over an inherited OUTPUT_DIM, as in ProviderFactory.
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>()), "", k -> {}, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_OUTPUT_DIM", "1024", "EDT_MCP_SEMANTIC_TRUNCATE_DIM", "512"));
            assertEquals("768", field(root, "OUTPUT_DIM").getMessage());
            assertEquals("Valid for USER2: the inherited value is in effect", "512", field(root, "TRUNCATE_DIM").getMessage());
            String truncateEnv = "EDT_MCP_SEMANTIC_TRUNCATE_DIM", outputEnv = "EDT_MCP_SEMANTIC_OUTPUT_DIM";
            assertTrue(field(root, "TRUNCATE_DIM").getToolTipText().contains(truncateEnv));
            assertFalse("A known model's own dimension", field(root, "OUTPUT_DIM").getToolTipText().contains(outputEnv));
            field(root, "MODEL").setText("intfloat/multilingual-e5-small");
            assertEquals("384", field(root, "OUTPUT_DIM").getMessage());
            assertEquals("512 exceeds e5's 384: Apply would drop it", "384", field(root, "TRUNCATE_DIM").getMessage());
            assertFalse("The rejected inherited value is not the source", field(root, "TRUNCATE_DIM").getToolTipText().contains(truncateEnv));
            field(root, "MODEL").setText("my-endpoint-model");
            assertEquals("1024", field(root, "OUTPUT_DIM").getMessage());
            assertEquals("512", field(root, "TRUNCATE_DIM").getMessage());
            assertTrue(field(root, "OUTPUT_DIM").getToolTipText().contains(outputEnv));
            assertTrue(field(root, "TRUNCATE_DIM").getToolTipText().contains(truncateEnv));
        } finally { page.dispose(); shell.dispose(); }
        shell = new Shell(display);
        page = new SemanticPreferencePage();
        try {
            // Inherited e5 drops TRUNCATE_DIM=512; switching the form to USER2 makes it valid again.
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>()), "", k -> {}, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_MODEL", "intfloat/multilingual-e5-small", "EDT_MCP_SEMANTIC_OUTPUT_DIM", "1024",
                    "EDT_MCP_SEMANTIC_TRUNCATE_DIM", "512"));
            assertEquals("384", field(root, "TRUNCATE_DIM").getMessage());
            assertEquals("384", field(root, "OUTPUT_DIM").getMessage());
            assertFalse(field(root, "TRUNCATE_DIM").getToolTipText().contains("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
            field(root, "MODEL").setText(ProviderDescriptor.USER2.model());
            assertEquals("512", field(root, "TRUNCATE_DIM").getMessage());
            assertEquals("768", field(root, "OUTPUT_DIM").getMessage());
            assertTrue("The value valid again comes from the environment",
                field(root, "TRUNCATE_DIM").getToolTipText().contains("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
            page.performDefaults();
            assertEquals("Defaults use the same precedence", "384", field(root, "OUTPUT_DIM").getMessage());
            assertEquals("384", field(root, "TRUNCATE_DIM").getMessage());
            assertFalse(field(root, "TRUNCATE_DIM").getToolTipText().contains("EDT_MCP_SEMANTIC_TRUNCATE_DIM"));
        } finally { page.dispose(); shell.dispose(); }
        shell = new Shell(display);
        page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        disk.put("TRUNCATE_DIM", "128");
        disk.put("CHAIN", "endpoint");
        try {
            // Clearing a stored override shows the inherited value Apply would then use.
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", k -> {}, "",
                java.util.Map.of("EDT_MCP_SEMANTIC_TRUNCATE_DIM", "512"));
            assertEquals("128", field(root, "TRUNCATE_DIM").getText());
            field(root, "TRUNCATE_DIM").setText("");
            assertEquals("512", field(root, "TRUNCATE_DIM").getMessage());
            field(root, "CHAIN").setText("");
            assertEquals("mean+normalize", field(root, "CHAIN").getMessage());
        } finally { page.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void statusPanelKeepsItsButtonsVisibleWhenTheStatisticsArrive() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        try {
            shell.setLayout(new org.eclipse.swt.layout.GridLayout());
            var panel = new IndexingStatusPanel(shell, IndexingStatusPanel.of(() -> null));
            panel.group.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.CENTER, true, false));
            // A preference dialog is sized once, before the first status arrives.
            shell.setSize(shell.computeSize(600, SWT.DEFAULT));
            var coverage = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(
                com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.indexing, java.util.List.of(
                    new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SourceCoverage(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source.methods, "DEFAULT", 8014, 3, 1, ""),
                    new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SourceCoverage(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source.documentation, "[d]", 0, 0, 0,
                        "No .md/.markdown files found in [d]; they hold 340 .feature files: the documentation and test folders settings look swapped. "
                            + "Indexed folders: [d]; matching files: 0; excluded or incomplete entries: []"),
                    new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SourceCoverage(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source.tests, "[t]", 0, 0, 0,
                        "No .feature files found in [t]; check that the test folders setting names the right folders. ")),
                "indexing", java.util.Map.of(), new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress("Embedding", 10.0, 5L, 1L),
                new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress("Embedding", 10.0, 5L, 1L));
            panel.show(java.util.List.of(new StatusWatcher.Row("workspace",
                new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(coverage, "job"), "")));
            shell.layout(true, true);
            String text = panel.state.getText();
            assertTrue(text, text.contains(UiMessages.text("documentation") + ": " + UiMessages.text("folderCounts", "0", "0") + " - " + UiMessages.text("foldersSwapped", "340", ".feature")));
            assertTrue(text, text.contains(UiMessages.text("noFolderFiles")));
            String fix = UiMessages.text("foldersSwappedFix");
            assertTrue(text, text.indexOf(fix) > 0);
            assertEquals(text, text.indexOf(fix), text.lastIndexOf(fix));
            var area = panel.group.getClientArea();
            for (var button : java.util.List.of(panel.start, panel.stop, panel.reindex)) {
                assertNotNull(button.getText() + " has an icon", button.getImage());
                var b = display.map(button.getParent(), panel.group, button.getBounds());
                assertTrue(button.getText() + " " + b + " outside " + area, b.y + b.height <= area.y + area.height);
            }
            var stateBounds = panel.state.getBounds();
            assertTrue("The summary is not clipped: " + stateBounds + " needs " + panel.state.computeSize(stateBounds.width, SWT.DEFAULT) + "|" + text, stateBounds.height >= panel.state.computeSize(stateBounds.width, SWT.DEFAULT).y);
            var group = panel.group.getBounds();
            assertTrue(group + " inside " + shell.getClientArea(), group.y + group.height <= shell.getClientArea().height);
        } finally { shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void statusPanelButtonsFollowTheSelectedProject() throws Exception {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        try {
            var started = new java.util.concurrent.LinkedBlockingQueue<String>();
            var available = new java.util.concurrent.atomic.AtomicBoolean(true);
            var panel = new IndexingStatusPanel(shell, new IndexingStatusPanel.Actions() {
                @Override public boolean available() { return available.get(); }
                @Override public void start() { started.add("start"); }
                @Override public void stop() { started.add("stop"); }
                @Override public void reindex() { started.add("reindex"); }
            });
            var coverage = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, java.util.List.of(), "ready", java.util.Map.of());
            var ready = new StatusWatcher.Row("base", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(coverage, null), "");
            var running = new StatusWatcher.Row("ext", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(coverage, "job-1"), "");
            var broken = new StatusWatcher.Row("gone", null, "Cannot determine configuration");
            panel.show(java.util.List.of(ready));
            assertEquals("The panel shows the statistics itself", UiState.detail(coverage), panel.state.getText());
            assertNull("No tooltip on the panel", panel.state.getToolTipText());
            assertTrue(panel.start.isEnabled()); assertTrue(panel.reindex.isEnabled()); assertFalse(panel.stop.isEnabled());
            panel.start.notifyListeners(SWT.Selection, new Event());
            assertEquals("start", started.poll(5, java.util.concurrent.TimeUnit.SECONDS));
            panel.show(java.util.List.of(running));
            assertFalse(panel.start.isEnabled()); assertTrue(panel.stop.isEnabled());
            panel.stop.notifyListeners(SWT.Selection, new Event());
            assertEquals("stop", started.poll(5, java.util.concurrent.TimeUnit.SECONDS));
            panel.show(java.util.List.of(broken));
            assertFalse(panel.start.isEnabled()); assertFalse(panel.stop.isEnabled()); assertFalse(panel.reindex.isEnabled());
            panel.show(java.util.List.of(ready));
            available.set(false);
            panel.show(java.util.List.of(ready));
            assertFalse("No service: nothing to run", panel.start.isEnabled());
        } finally { shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void editingTheFoldersAsksForIndexingBeforeApply() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", k -> {}, "", java.util.Map.of());
            assertNull("Nothing edited yet", page.getMessage());
            Text docs = field(root, "DOC_DIRS");
            docs.setText("D:\\docs");
            assertEquals(UiMessages.text("foldersEdited"), page.getMessage());
            assertEquals(org.eclipse.jface.dialogs.IMessageProvider.WARNING, page.getMessageType());
            docs.setText("  \n");
            assertNull("Back to the saved folders: blank lines do not count", page.getMessage());
            docs.setText("D:\\docs");
            assertTrue(page.performOk());
            assertEquals("Saved, not indexed yet", UiMessages.text("foldersApplied"), page.getMessage());
            docs.setText("D:\\docs\nD:\\more");
            assertEquals(UiMessages.text("foldersEdited"), page.getMessage());
            assertTrue(page.performOk());
            assertTrue("Saving unchanged folders says nothing", page.performOk());
            assertNull(page.getMessage());
        } finally { shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void settingsAreGroupedAndOnlyTheSelectedProviderZoneIsEditable() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var page = new SemanticPreferencePage();
        var disk = new java.util.HashMap<String, String>();
        try {
            var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(disk), "", k -> {}, "", java.util.Map.of());
            var builtinZone = group(root, "builtinGroup");
            var openaiZone = group(root, "openaiGroup");
            var indexingZone = group(root, "indexingGroup");
            for (String id : java.util.List.of("GPU_BATCH", "BULK_SESSIONS", "INTRA_THREADS", "SIDECAR_DIR", "MODEL_DIR")) {
                assertSame(id, builtinZone, field(root, id).getParent());
            }
            for (String id : java.util.List.of("URL", "apiKey", "MODEL", "TIMEOUT_SECONDS", "CHAIN", "TRUNCATE_DIM", "REVISION")) {
                assertSame(id, openaiZone, field(root, id).getParent());
            }
            for (String id : java.util.List.of("DOC_DIRS", "TEST_DIRS")) { assertSame(id, indexingZone, field(root, id).getParent()); }
            assertTrue(field(root, "BULK_SESSIONS").isEnabled());
            assertFalse(field(root, "URL").isEnabled());
            assertFalse("Managed model download: the folder stays disabled", field(root, "MODEL_DIR").isEnabled());
            clickProvider(root, "openai");
            assertFalse(field(root, "BULK_SESSIONS").isEnabled());
            assertTrue(field(root, "URL").isEnabled());
            assertTrue(field(root, "apiKey").isEnabled());
            clickProvider(root, "none");
            assertFalse(field(root, "BULK_SESSIONS").isEnabled());
            assertFalse(field(root, "URL").isEnabled());
            assertTrue("Indexing settings apply to every provider", field(root, "DOC_DIRS").isEnabled());
            field(root, "URL").setText("http://localhost:9999/v1");
            assertTrue(page.performOk());
            assertEquals("Dormant zone values are still saved", "http://localhost:9999/v1", disk.get("URL"));
        } finally { page.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    private static java.util.stream.Stream<Control> controls(Composite root) {
        return java.util.Arrays.stream(root.getChildren()).flatMap(c -> c instanceof Composite composite && !(c instanceof Combo)
            ? java.util.stream.Stream.concat(java.util.stream.Stream.of(c), controls(composite)) : java.util.stream.Stream.of(c));
    }

    private static String labels(Composite root) {
        return controls(root).filter(c -> c instanceof Label).map(c -> ((Label)c).getText())
            .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static Group group(Composite root, String id) {
        return controls(root).filter(c -> c instanceof Group g && g.getText().equals(UiMessages.text(id)))
            .map(c -> (Group)c).findFirst().orElseThrow(() -> new AssertionError("Missing group: " + id));
    }

    private static Text field(Composite root, String id) {
        var all = controls(root).toList();
        for (int i = 0; i + 1 < all.size(); i++) {
            if (all.get(i) instanceof Label label && label.getText().equals(UiMessages.text(id))) {
                // A folder field's caption shares a row with its Check result and button.
                return (Text) all.subList(i + 1, all.size()).stream().filter(Text.class::isInstance).findFirst().orElseThrow();
            }
        }
        throw new AssertionError("Missing field: " + id);
    }

    private static void clickProvider(Composite root, String id) {
        selectProvider(root, id);
        for (var child : group(root, "provider").getChildren()) {
            if (child instanceof Button button && button.getSelection()) { button.notifyListeners(SWT.Selection, new Event()); }
        }
    }

    private static void selectProvider(Composite root, String id) {
        for (var child : group(root, "provider").getChildren()) {
            if (child instanceof Button button) { button.setSelection(button.getText().equals(UiMessages.text(id))); }
        }
    }

    @Test public void caretAndActivationDoNotChangeWorkspaceFilter() {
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
            var query = (Text)children[0];
            var follow = (Button)((Composite)children[2]).getChildren()[0];
            view.chooseProject("ext", true);
            query.setText("typed query");
            view.editorSelection(bslEditor("base"), null);
            assertEquals(java.util.Set.of("ext"), view.chosenProjects());
            follow.setSelection(true);
            view.editorSelection(bslEditor("base"), null);
            assertEquals(java.util.Set.of("ext"), view.chosenProjects());
            assertEquals("typed query", query.getText());
        } finally { view.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    private static org.eclipse.xtext.ui.editor.XtextEditor bslEditor(String name) {
        var project = proxy(org.eclipse.core.resources.IProject.class, (obj, method, args) ->
            method.getName().equals("getName") ? name : null);
        var file = proxy(org.eclipse.core.resources.IFile.class, (obj, method, args) -> switch(method.getName()) {
            case "getFileExtension" -> "bsl";
            case "getProject" -> project;
            default -> null;
        });
        var input = proxy(org.eclipse.ui.IEditorInput.class, (obj, method, args) ->
            method.getName().equals("getAdapter") && args[0] == org.eclipse.core.resources.IFile.class ? file : null);
        return new org.eclipse.xtext.ui.editor.XtextEditor() {
            @Override public org.eclipse.ui.IEditorInput getEditorInput() { return input; }
            @Override public org.eclipse.jface.viewers.ISelectionProvider getSelectionProvider() { return null; }
        };
    }

    @Test public void staleQueuedViewQueryNeverEntersSearch() throws Exception {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var view = new SemanticSearchView();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, java.util.List.of("base"));
            var query = (Text)content.getChildren()[0];
            // Generation zero was captured by the queued task. Typing advances it before the worker starts.
            query.setText("new query");
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            view.submitQuery(0, calls::incrementAndGet).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("Stale task must never enter service.search", 0, calls.get());
            view.submitQuery(1, calls::incrementAndGet).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("Current task must enter service.search", 1, calls.get());
        } finally { view.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void multiProjectMenuAndSimilarMode() {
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
            var query = (Text) children[0];
            var menu = view.projectMenu();
            try {
                assertEquals(3, menu.getItemCount());
                menu.getItem(1).setSelection(true);
                menu.getItem(1).notifyListeners(SWT.Selection, new Event());
                menu.getItem(2).setSelection(true);
                menu.getItem(2).notifyListeners(SWT.Selection, new Event());
                assertEquals(java.util.Set.of("base", "ext"), view.chosenProjects());
                menu.getItem(0).notifyListeners(SWT.Selection, new Event());
                assertTrue(view.chosenProjects().isEmpty());
            } finally { menu.dispose(); }
            var location = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location("ext", "Module.bsl", 1, 1);
            view.similar(null, location);
            view.chooseProject("ext", true);
            assertEquals("", query.getText());
            assertEquals(UiMessages.text("similar"), query.getMessage());
            query.setText("new query");
            assertEquals(UiMessages.text("queryHint"), query.getMessage());
        } finally { view.dispose(); shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void statusWatcherRecoversAfterStatusThrows() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var rows = new java.util.ArrayList<StatusWatcher.Row>();
        try (var watcher = new StatusWatcher(shell, rows::addAll, () -> {
            if (attempts.incrementAndGet() == 1) { throw new IllegalStateException("workspace startup"); }
            return null;
        }, Runnable::run)) {
            watcher.refresh(); // Queue a refresh while the first worker's completion is pending.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (rows.size() < 2 && System.nanoTime() < deadline) { display.readAndDispatch(); }
            assertEquals(2, attempts.get());
            assertEquals(UiMessages.text("workspace"), rows.get(0).project());
        } finally { shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void statusWatcherRetriesWorkspaceStatusAfterFailure() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var rows = new java.util.ArrayList<java.util.List<StatusWatcher.Row>>();
        var ready = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(
            com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, java.util.List.of(), "ready", java.util.Map.of()), null);
        try (var watcher = new StatusWatcher(shell, rows::add, () -> {
            if (attempts.incrementAndGet() == 1) { throw new IllegalStateException("Cannot determine configuration"); }
            return ready;
        }, Runnable::run)) {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (rows.size() < 2 && System.nanoTime() < deadline) { if (!display.readAndDispatch()) { display.sleep(); } }
            assertEquals(2, rows.size());
            assertNull(rows.get(0).get(0).status());
            assertSame(ready, rows.get(1).get(0).status());
        } finally { shell.dispose(); if (own) { display.dispose(); } }
    }

    @Test public void workspaceIndicatorKindAndColor() {
        var coverage = (java.util.function.BiFunction<com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness, String, com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage>)
            (readiness, message) -> new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(readiness, java.util.List.of(), message, java.util.Map.of());
        var failed = new StatusWatcher.Row("broken", null, "Cannot determine configuration");
        var running = new StatusWatcher.Row("run", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(
            coverage.apply(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.indexing, "Indexing"), "job-1"), "");
        var refreshing = new StatusWatcher.Row("auto", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(
            com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, java.util.List.of(), "ready", java.util.Map.of(),
            new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress("Automatic refresh: Indexing", null, null, null), null), "job-2"), "");
        var stopped = new StatusWatcher.Row("stop", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(
            coverage.apply(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.stopped, "Stopped"), null), "");
        var ready = new StatusWatcher.Row("ok", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(
            coverage.apply(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, "Vector generation available"), null), "");
        var breaker = new StatusWatcher.Row("bad", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(
            coverage.apply(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, "Keyword-only (BM25): Sidecar breaker open: crash"), null), "");
        assertEquals(SemanticStatusContribution.Kind.ERROR, SemanticStatusContribution.kind(failed));
        assertEquals(SemanticStatusContribution.Kind.ERROR, SemanticStatusContribution.kind(breaker));
        assertEquals(SemanticStatusContribution.Kind.RUNNING, SemanticStatusContribution.kind(running));
        assertEquals(SemanticStatusContribution.Kind.REFRESHING, SemanticStatusContribution.kind(refreshing));
        assertEquals(SemanticStatusContribution.Kind.STOPPED, SemanticStatusContribution.kind(stopped));
        assertEquals(SemanticStatusContribution.Kind.READY, SemanticStatusContribution.kind(ready));
        assertEquals(SemanticStatusContribution.Kind.IDLE, SemanticStatusContribution.kind(null));
        var keyword = new StatusWatcher.Row("workspace", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(
            coverage.apply(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, "Keyword-only (BM25)"), null), "");
        assertEquals(SemanticStatusContribution.Kind.KEYWORD_ONLY, SemanticStatusContribution.kind(keyword));
        assertNotEquals(SemanticStatusContribution.color(SemanticStatusContribution.Kind.READY), SemanticStatusContribution.color(SemanticStatusContribution.kind(keyword)));
        assertEquals(SWT.COLOR_DARK_GREEN, SemanticStatusContribution.color(SemanticStatusContribution.Kind.READY));
        assertEquals(UiMessages.text("keywordOnly"), SemanticStatusContribution.line(keyword));
        // A real failure carried by the status, not history text, turns the indicator red.
        var failedRun = new StatusWatcher.Row("vec", new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, java.util.List.of(),
            "Keyword-only (BM25): EOFException", java.util.Map.of(), null, null, "EOFException: stream closed"), null), "");
        assertEquals(SemanticStatusContribution.Kind.ERROR, SemanticStatusContribution.kind(failedRun));
        String longError = "# Failure\n\n" + "x".repeat(500);
        String tip = SemanticStatusContribution.tooltip(java.util.List.of(new StatusWatcher.Row("long", null, longError)));
        assertFalse(tip, tip.contains("\n"));
        assertTrue(tip, tip.length() <= 80);
        assertTrue(tip, tip.startsWith("# Failure xxx"));
    }

    @Test public void removedProjectIsDroppedFromFilterAndStatusRefreshPreservesSearchMessage() {
        assumeDisplay();
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var view = new SemanticSearchView();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, java.util.List.of("base", "ext"));
            view.chooseProject("ext", true);
            var coverage = new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage(
                com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness.ready, java.util.List.of(), "ready", java.util.Map.of("base", "English"));
            view.projectsChanged(java.util.List.of(new StatusWatcher.Row("workspace",
                new com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus(coverage, null), "")));
            assertTrue(view.chosenProjects().isEmpty());
            // A search's own explanation survives status refreshes; an idle preview follows the status.
            var preview = controls(content).filter(org.eclipse.swt.custom.StyledText.class::isInstance)
                .map(org.eclipse.swt.custom.StyledText.class::cast).findFirst().orElseThrow();
            view.showHits(java.util.List.of());
            view.showSearchMessage("search failed: offline");
            view.projectsChanged(java.util.List.of(new StatusWatcher.Row("base", null, "not ready")));
            assertEquals("search failed: offline", preview.getText());
            view.resetSearch();
            assertEquals("not ready", preview.getText());
        } finally { view.dispose(); shell.dispose(); if (own) { display.dispose(); } }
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
            assertEquals("Query, hybrid and project filter, filters, results", 4, content.getChildren().length);
            // One row: the query takes the width (a hint, no title), the project filter on the right; the state lives in the status bar.
            assertEquals(2, ((org.eclipse.swt.layout.GridLayout) content.getLayout()).numColumns);
            assertFalse(java.util.Arrays.stream(content.getChildren()).anyMatch(c -> c instanceof Label));
            var query = (Text) content.getChildren()[0];
            assertTrue(((org.eclipse.swt.layout.GridData) query.getLayoutData()).grabExcessHorizontalSpace);
            assertEquals(UiMessages.text("queryHint"), query.getMessage());
            view.resetSearch();
            assertEquals("A reset keeps the input hint", UiMessages.text("queryHint"), query.getMessage());
            assertEquals(UiMessages.text("allProjects"), ((ToolBar) content.getChildren()[1]).getItem(1).getText());
            assertFalse(controls(content).anyMatch(c -> c instanceof Button b && (b.getStyle() & SWT.PUSH) != 0));
            var status = indicator.build(shell, false);
            assertFalse(status.isDisposed());
            assertEquals(1, ((Composite)status).getChildren().length);
            var indicatorData = (org.eclipse.swt.layout.GridData) ((Composite)status).getChildren()[0].getLayoutData();
            assertNotNull(indicatorData);
            // One text line, never the 64 px default of an empty Canvas that overflows the status trim.
            assertTrue(String.valueOf(indicatorData.heightHint), indicatorData.heightHint > 0 && indicatorData.heightHint < 64);
            assertEquals(indicatorData.heightHint, ((Composite)status).computeSize(SWT.DEFAULT, SWT.DEFAULT).y);
        } finally {
            view.dispose();
            indicator.dispose();
            shell.dispose();
            if (own) { display.dispose(); }
        }
    }
}
