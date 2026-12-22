// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assume.assumeTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.*;
import org.junit.Test;

import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

/** Renders the documentation screenshots; runs only when EDT_MCP_DOC_SCREENSHOTS names the output folder. */
public class SemanticScreenshotsTest {
    private static final String OUT = System.getenv("EDT_MCP_DOC_SCREENSHOTS");

    @Test public void renderDocumentationScreenshots() throws Exception {
        assumeTrue("Set EDT_MCP_DOC_SCREENSHOTS to render the documentation screenshots", OUT != null && !OUT.isBlank());
        var locale = java.util.Locale.getDefault();
        var locator = SemanticUi.iconLocator;
        java.util.Locale.setDefault(java.util.Locale.ENGLISH);
        SemanticUi.iconLocator = edtIcons(locator);
        try { render(); } finally { java.util.Locale.setDefault(locale); SemanticUi.iconLocator = locator; }
    }

    /** Metadata and method icons from the EDT install in EDT_MCP_DOC_EDT; the test runtime has no EDT UI bundles. */
    private static java.util.function.Function<String, java.net.URL> edtIcons(java.util.function.Function<String, java.net.URL> fallback) throws Exception {
        String edt = System.getenv("EDT_MCP_DOC_EDT");
        if (edt == null || edt.isBlank()) { throw new AssertionError("Set EDT_MCP_DOC_EDT to an EDT install folder: the tree icons come from it"); }
        var plugins = java.nio.file.Path.of(edt, "plugins");
        java.nio.file.Path md = jar(plugins, SemanticUi.MD_ICONS), bsl = jar(plugins, SemanticUi.BSL_ICONS);
        return key -> {
            try {
                if (key.startsWith("md/")) { return new java.net.URL("jar:" + md.toUri() + "!/icons/obj16/" + key.substring(3) + ".png"); }
                if (key.startsWith("bsl/")) { return new java.net.URL("jar:" + bsl.toUri() + "!/icons/" + key.substring(4) + ".png"); }
            } catch (java.net.MalformedURLException e) { throw new IllegalStateException(e); }
            return fallback.apply(key);
        };
    }

    private static Image workbenchIcon(java.nio.file.Path jar, String path) throws Exception {
        return org.eclipse.jface.resource.ImageDescriptor.createFromURL(new java.net.URL("jar:" + jar.toUri() + "!/icons/full/" + path)).createImage();
    }

    private static java.nio.file.Path jar(java.nio.file.Path plugins, String bundle) throws Exception {
        try (var files = java.nio.file.Files.list(plugins)) {
            return files.filter(f -> f.getFileName().toString().startsWith(bundle + "_") && f.getFileName().toString().endsWith(".jar"))
                .findFirst().orElseThrow(() -> new AssertionError(bundle + " is not in " + plugins));
        }
    }

    /** Every tree row has its icon, so a documentation screenshot never shows a bare tree. */
    private static void assertIcons(TreeItem[] items) {
        for (var item : items) {
            if (item.getImage() == null) { throw new AssertionError("No icon on the tree row " + item.getText()); }
            assertIcons(item.getItems());
        }
    }

    private static void render() throws Exception {
        Display display = Display.getCurrent();
        if (display == null) { display = new Display(); }
        var coverage = new Coverage(Readiness.ready, List.of(
            new SourceCoverage(Source.methods, "workspace", 8014, 0, 0, ""),
            new SourceCoverage(Source.documentation, "docs", 312, 0, 0, "Indexed folders: [docs]; matching files: 48; excluded or incomplete entries: []; ignored by -: lines: 0;"),
            new SourceCoverage(Source.tests, "features", 57, 0, 0, "Indexed folders: [features]; matching files: 19; excluded or incomplete entries: []; ignored by -: lines: 4;")),
            "ready", Map.of("Base", "English", "Extension", "English"), null, null, null,
            new Freshness(FreshnessState.upToDate, java.time.LocalDateTime.of(2026, 12, 9, 18, 40).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                null, false, null, List.of()));
        var row = new StatusWatcher.Row("workspace", new IndexStatus(coverage, null), "");
        for (String provider : List.of("builtin", "openai")) {
            Shell shell = shell(display, 720, 1000);
            var page = new SemanticPreferencePage();
            try {
                var root = (Composite) page.build(shell, SemanticUiModelsTest.preferences(new java.util.HashMap<>(Map.of("PROVIDER", provider))),
                    "", k -> {}, "", Map.of());
                page.status.show(List.of(row));
                // As with a running index service; the test has none.
                page.status.start.setEnabled(true);
                page.status.reindex.setEnabled(true);
                var cache = SemanticPreferencePage.class.getDeclaredField("cache");
                cache.setAccessible(true);
                ((Label) cache.get(page)).setText(UiMessages.text("cacheSize", 48234496L / 1048576.0, 2));
                // Example folder lines and what Check reports for them.
                var fields = SemanticPreferencePage.class.getDeclaredField("fields");
                fields.setAccessible(true);
                @SuppressWarnings("unchecked") var texts = (Map<String, Text>) fields.get(page);
                texts.get("DOC_DIRS").setText("docs");
                texts.get("TEST_DIRS").setText("+:D:\\Projects\\Trade\\features\n-:External/\n-:**/Import*.feature");
                var results = new java.util.ArrayList<Label>();
                collectCheckResults(root, results);
                results.get(1).setText(UiMessages.text("checkFound", 19, 1) + "; " + UiMessages.text("briefIgnored", 4));
                var folder = find(root, org.eclipse.swt.custom.CTabFolder.class);
                if (provider.equals("builtin")) {
                    save(display, shell, root, "semantic-preferences-general.png");
                }
                folder.setSelection(1);
                save(display, shell, root, "semantic-preferences-" + provider + ".png");
            } finally { page.dispose(); shell.dispose(); }
        }
        Shell shell = shell(display, 1060, 800);
        var view = new SemanticSearchView();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, List.of("Base", "Extension"));
            // The workbench's shared images, which the real view takes from the running workbench.
            var ui = jar(java.nio.file.Path.of(System.getenv("EDT_MCP_DOC_EDT"), "plugins"), "org.eclipse.ui");
            view.copyPath.setImage(workbenchIcon(ui, "obj16/file_obj.png"));
            view.copyInfo.setImage(workbenchIcon(ui, "etool16/copy_edit.png"));
            view.showAll.setImage(workbenchIcon(ui, "elcl16/forward_nav.png"));
            find(content, Text.class).setText("reserve goods in stock");
            view.showHits(List.of(
                method("Base", "CommonModules/InventoryReservation/Module.bsl", "InventoryReservation.ReserveGoods",
                    "Function ReserveGoods(Order, Goods) Export", "0.86", "Reserves goods for a sales order."),
                method("Extension", "CommonModules/ext_InventoryReservation/Module.bsl", "ext_InventoryReservation.ext_ReserveGoods",
                    "Function ext_ReserveGoods(Order, Goods) Export", "0.83", "Reserves goods, the extension's override."),
                method("Base", "Documents/SalesOrder/ObjectModule.bsl", "FillReservation",
                    "Procedure FillReservation(Goods) Export", "0.79", "Fills the order's reservation rows."),
                method("Base", "AccumulationRegisters/GoodsInStock/ManagerModule.bsl", "AccumulationRegisters.GoodsInStock.FreeBalance",
                    "Function FreeBalance(Goods) Export", "0.74", "Returns the free balance of goods in stock."),
                method("Base", "CommonModules/StockNotifications/Module.bsl", "StockNotifications.NotifyLowStock",
                    "Procedure NotifyLowStock(Goods) Export", "0.58", "Notifies the warehouse of goods below the minimum stock."),
                method("Base", "Catalogs/Products/ManagerModule.bsl", "Catalogs.Products.UnitOfMeasure",
                    "Function UnitOfMeasure(Product) Export", "0.52", "Returns the product's base unit of measure."),
                new DocumentationHit(new Location("Base", "D:/Projects/Trade/docs/reservation.md", 12, 30), List.of("Reservation", "Free balance"),
                    "Goods are reserved against the free balance of the warehouse.", 0.81f),
                new TestHit(new Location("Base", "D:/Projects/Trade/features/Reservation.feature", 5, 18), TestKind.scenario,
                    "Goods reservation", "Reserve goods for a sales order", List.of("@reservation"),
                    "Scenario: Reserve goods for a sales order\n# Checks that the free balance covers every row.", 0, List.of(), 0.78f, null)));
            var preview = SemanticSearchView.class.getDeclaredField("preview");
            preview.setAccessible(true);
            var text = (org.eclipse.swt.custom.StyledText) preview.get(view);
            text.setText(SOURCE);
            var styles = SemanticSearchView.class.getDeclaredMethod("styles", String.class);
            styles.setAccessible(true);
            text.setStyleRanges((org.eclipse.swt.custom.StyleRange[]) styles.invoke(view, SOURCE));
            assertIcons(find(content, Tree.class).getItems());
            save(display, shell, content, "semantic-search-view.png");
        } finally { view.dispose(); shell.dispose(); }
    }

    private static final String SOURCE = String.join("\n",
        "// Reserves goods for a sales order in the free stock balance.",
        "//",
        "// Parameters:",
        "//  Order - DocumentRef.SalesOrder - the order to reserve for.",
        "//  Goods - ValueTable - the rows to reserve.",
        "// Returns:",
        "//  Boolean - True when every row is reserved.",
        "Function ReserveGoods(Order, Goods) Export",
        "\tBalance = AccumulationRegisters.GoodsInStock.FreeBalance(Goods);",
        "\tFor Each Row In Goods Do",
        "\t\tIf Balance.Get(Row.Item) < Row.Quantity Then",
        "\t\t\tReturn False;",
        "\t\tEndIf;",
        "\tEndDo;",
        "\tOrder.GetObject().FillReservation(Goods);",
        "\tReturn True;",
        "EndFunction");

    private static MethodHit method(String project, String path, String call, String declaration, String score, String summary) {
        String name = call.substring(call.lastIndexOf('.') + 1);
        return new MethodHit(new Location(project, path, 12, 40), name, 0, "hash", false, false, declaration,
            call + "; exported; KNN score: " + score + "\n" + summary);
    }

    private static Shell shell(Display display, int width, int height) {
        // On top, so the screen capture below sees only this shell.
        Shell shell = new Shell(display, SWT.SHELL_TRIM | SWT.ON_TOP);
        shell.setLayout(new FillLayout());
        shell.setLocation(0, 0);
        shell.setSize(width, height);
        return shell;
    }

    private static <T extends Control> T find(Composite root, Class<T> type) {
        for (var child : root.getChildren()) {
            if (type.isInstance(child)) { return type.cast(child); }
            if (child instanceof Composite c) { var found = findOrNull(c, type); if (found != null) { return found; } }
        }
        throw new IllegalStateException(type.getSimpleName());
    }

    /** The result label beside each Check button, in page order. */
    private static void collectCheckResults(Composite root, List<Label> out) {
        var children = root.getChildren();
        for (int i = 0; i < children.length; i++) {
            if (children[i] instanceof Button b && b.getText().equals(UiMessages.text("checkFolders")) && i > 0 && children[i - 1] instanceof Label l) {
                out.add(l);
            }
            if (children[i] instanceof Composite c) { collectCheckResults(c, out); }
        }
    }

    private static <T extends Control> T findOrNull(Composite root, Class<T> type) {
        try { return find(root, type); } catch (IllegalStateException e) { return null; }
    }

    private static void save(Display display, Shell shell, Control control, String name) throws Exception {
        // Fit the height to the content so the image has no empty tail.
        var size = control.computeSize(shell.getClientArea().width, SWT.DEFAULT);
        if (control instanceof Composite c && c.getLayout() != null && size.y < 2000) {
            shell.setSize(shell.getSize().x, Math.max(size.y + shell.getSize().y - shell.getClientArea().height, 300));
        }
        shell.layout(true, true);
        shell.open();
        shell.forceActive();
        long until = System.currentTimeMillis() + 900;
        while (System.currentTimeMillis() < until) { if (!display.readAndDispatch()) { Thread.sleep(20); } }
        var bounds = control.getBounds();
        Image image = new Image(display, bounds.width, bounds.height);
        // Copy the screen: Control.print drops glyphs of ClearType text, monospace most of all.
        var origin = control.toDisplay(0, 0);
        GC gc = new GC(display);
        try { gc.copyArea(image, origin.x, origin.y); } finally { gc.dispose(); }
        try {
            // At the monitor's own zoom: the 100% copy is scaled down and loses one-pixel strokes (hyphens, stems).
            ImageData data = image.getImageData(control.getMonitor().getZoom());
            var loader = new ImageLoader();
            loader.data = new ImageData[] { data };
            var file = java.nio.file.Path.of(OUT, name);
            java.nio.file.Files.createDirectories(file.getParent());
            loader.save(file.toString(), SWT.IMAGE_PNG);
        } finally { image.dispose(); }
    }
}
