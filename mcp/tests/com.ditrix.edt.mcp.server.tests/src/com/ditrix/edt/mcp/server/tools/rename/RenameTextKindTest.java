/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.rename;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.ltk.core.refactoring.NullChange;
import org.eclipse.text.edits.ReplaceEdit;
import org.eclipse.text.edits.TextEdit;
import org.junit.Test;

import com._1c.g5.v8.dt.lcore.refactoring.IFullTextSearchChange;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.utils.BslLiteralScanner;
import com.ditrix.edt.mcp.server.utils.BslTestModules;

/** The kinds of rename text matches, what each policy does to them, and how a preview pages over them. */
public class RenameTextKindTest
{
    private static final String QUALIFIED = "text-qualified";
    private static final String CODE = "text-code";
    private static final String WORD = "text-word";

    /** The module of issue #1632 with the matches EDT reports for Catalog.Stores. */
    private static final String MODULE = String.join("\r\n",
        "// Stores the push token a device reports.",
        "// Store - CatalogRef.Stores - the target.",
        "Procedure Load() Export",
        "    Query.Text = \"SELECT Ref FROM Document.Order",
        "    |WHERE Store = VALUE(Catalog.Stores.EmptyRef)\";",
        "    X = Row[\"Stores\"]; // a field that stores a colour",
        "EndProcedure", "");

    // ==================== classification ====================

    @Test
    public void testTopObjectIsQualifiedByItsTypeInBothLanguages()
    {
        for (String before : new String[] {"Catalog.", "Catalogs.", "CatalogRef.", "CatalogObject.", "CatalogManager.",
            "CatalogTabularSectionRow.", "catalogs.", "Metadata.Catalogs.", "\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A.", // Справочник
            "\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A\u0438.", // Справочники
            "\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A\u0421\u0441\u044B\u043B\u043A\u0430.", // СправочникСсылка
            "\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A\u041E\u0431\u044A\u0435\u043A\u0442."}) // СправочникОбъект
        {
            assertEquals(before, QUALIFIED, kind("Catalog.Stores", "// see " + before + "@Stores.Code"));
            assertEquals(before, QUALIFIED, kind("Catalog.Stores", "S = \"" + before + "@STORES\";"));
        }
        for (String before : new String[] {"", "Document.", "Form.", "MyCatalog.", "Catalog ", "."})
        {
            assertEquals(before, WORD, kind("Catalog.Stores", "// see " + before + "@Stores.Code"));
        }
    }

    @Test
    public void testTheLongestTypeNameWins()
    {
        assertEquals(WORD, kind("Document.Orders", "// DocumentJournal.@Orders"));
        assertEquals(WORD, kind("Document.Orders", "// DocumentJournalManager.@Orders"));
        assertEquals(QUALIFIED, kind("DocumentJournal.Orders", "// DocumentJournalManager.@Orders"));
        // РегистрСведенийМенеджерЗаписи, РегистрыСведений
        assertEquals(QUALIFIED, kind("InformationRegister.Prices",
            "// \u0420\u0435\u0433\u0438\u0441\u0442\u0440\u0421\u0432\u0435\u0434\u0435\u043D\u0438\u0439\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440\u0417\u0430\u043F\u0438\u0441\u0438.@Prices"));
        assertEquals(QUALIFIED, kind("InformationRegister.Prices",
            "// \u0420\u0435\u0433\u0438\u0441\u0442\u0440\u044B\u0421\u0432\u0435\u0434\u0435\u043D\u0438\u0439.@Prices"));
    }

    /** Every type and collection token of the shared catalogue qualifies an object of its type. */
    @Test
    public void testEveryCataloguedTypeTokenQualifiesItsOwnObject()
    {
        for (String type : com.ditrix.edt.mcp.server.utils.MetadataTypeUtils.getAllEnglishSingularNames())
        {
            for (String token : com.ditrix.edt.mcp.server.utils.MetadataTypeUtils.typeAliases(type))
            {
                assertEquals(token, QUALIFIED, kind(type + ".Old", "// " + token + ".@Old"));
            }
        }
    }

    @Test
    public void testCommonModuleIsAlsoQualifiedByAMemberAccess()
    {
        assertEquals(QUALIFIED, kind("CommonModule.Calc", "// use @Calc.Sum() instead"));
        assertEquals(QUALIFIED, kind("CommonModule.Calc", "// CommonModules.@Calc"));
        assertEquals(QUALIFIED, kind("CommonModule.\u0420\u0430\u0441\u0447\u0435\u0442", // Расчет.Сумма()
            "// \u0441\u043C. @\u0420\u0430\u0441\u0447\u0435\u0442.\u0421\u0443\u043C\u043C\u0430()"));
        assertEquals(WORD, kind("CommonModule.Calc", "// the end of @calc. Then go on"));
        assertEquals(WORD, kind("CommonModule.Calc", "// Object.@Calc.Sum"));
        assertEquals("only a common module is called by its bare name", WORD,
            kind("Catalog.Stores", "// @Stores.Code"));
        assertEquals(CODE, kind("CommonModule.Calc", "S = \"@Calc\";"));
    }

    @Test
    public void testMembersAreQualifiedByTheirOwner()
    {
        String price = "Catalog.Goods.Attribute.Price";
        assertEquals(QUALIFIED, kind(price, "// Goods.@Price"));
        assertEquals(QUALIFIED, kind(price, "// Catalog.Goods.Attribute.@Price"));
        // Справочники.Goods.Реквизиты.Price
        assertEquals(QUALIFIED, kind(price, "// Goods.\u0420\u0435\u043A\u0432\u0438\u0437\u0438\u0442\u044B.@Price"));
        assertEquals(WORD, kind(price, "// Order.@Price"));
        assertEquals(WORD, kind(price, "// Goods.Form.@Price"));
        assertEquals(WORD, kind(price, "// the @price is net"));
        // A tabular section and its attribute, an enum value, a predefined item, a form and a form element.
        assertEquals(QUALIFIED, kind("Document.Order.TabularSection.Goods", "// DocumentTabularSectionRow.Order.@Goods"));
        assertEquals(QUALIFIED, kind("Document.Order.TabularSection.Goods.Attribute.Price", "// Order.Goods.@Price"));
        assertEquals(QUALIFIED, kind("Enum.Status.EnumValue.Open", "// Enums.Status.@Open"));
        assertEquals(QUALIFIED, kind("Catalog.Units.Predefined.Piece", "// Catalogs.Units.@Piece"));
        assertEquals(QUALIFIED, kind("Catalog.Goods.Form.ItemForm", "// Catalog.Goods.Form.@ItemForm"));
        assertEquals(QUALIFIED, kind("Catalog.Goods.Form.ItemForm.Field.Price", "// ItemForm.@Price"));
        assertEquals(WORD, kind("Catalog.Goods.Form.ItemForm.Field.Price", "// Items.@Price"));
    }

    /** Whatever can run stays in the default: only comments and NStr texts hold ordinary words. */
    @Test
    public void testABareNameInCodeOrAStringIsCode()
    {
        String price = "Catalog.Goods.Attribute.Price";
        for (String code : new String[] {"Q = \"SELECT @Price FROM Catalog.Goods\";", "Q = \"SELECT T.@Price\";",
            "Q = \"SELECT Ref\r\n    |, @price AS P\";", "S = New Structure(\"Code, @Price\");", "X = Row[\"@Price\"];",
            "X = Metadata.Catalogs.Find(\"@Price\");", "X = Unknown.@Price;", "Message(\"@Price is empty\");",
            "X = \"http://a\" + \"@Price\";", "X = Upper(\"@Price\");",
            // The second operand of a concatenation is not proven to be a text.
            "X = NStr(\"en='a \" + \"@Price'\");"})
        {
            assertEquals(code, CODE, kind(price, code));
        }
        for (String text : new String[] {"X = NStr(\"en = '@Price is empty'\");", "X = nstr (\r\n    \"en='x';\r\n    |ru='@price'\");",
            "X = \u041D\u0421\u0442\u0440(\"ru = '@Price'\");", "X = 1; // @Price", "Q = \"SELECT Ref\r\n    // @Price\r\n    |FROM T\";",
            "X = '20200101'; // @Price"})
        {
            assertEquals(text, WORD, kind(price, text));
        }
        assertEquals("a query comment is part of the query text", CODE, kind(price, "Q = \"SELECT Ref // @Price\";"));
        assertEquals(QUALIFIED, kind(price, "X = NStr(\"en = 'Goods.@Price'\");"));
    }

    /** Only the built-in function: another method of a similar name may read its text as a name. */
    @Test
    public void testOnlyTheBuiltInNStrHoldsAText()
    {
        String price = "Catalog.Goods.Attribute.Price";
        for (String name : new String[] {"NStr", "\u041D\u0421\u0442\u0440"}) // НСтр
        {
            for (String call : new String[] {"_" + name, name + "_", "My" + name, name + "2", "Helpers." + name,
                "Helpers . " + name, "Helpers.\r\n    " + name, "Helpers\r\n    ." + name,
                "Helpers. // the texts\r\n    " + name, "Get()." + name})
            {
                assertEquals(call, CODE, kind(price, "X = " + call + "(\"@Price\");"));
            }
            for (String call : new String[] {name, "1 + " + name, "Upper(" + name, "// Helpers.\r\n" + name,
                name + " // the text\r\n    "})
            {
                assertEquals(call, WORD, kind(price, "X = " + call + "(\"@Price\");"));
            }
        }
    }

    @Test
    public void testAnUnprovenPlaceIsNeverLeftAlone()
    {
        assertEquals("the literal is not closed, so what follows is not proven to be a comment", CODE,
            kind("Catalog.Stores", "S = \"abc\r\nX = 1; // @Stores"));
        RenameTextTarget target = new RenameTextTarget("Catalog.Stores");
        assertEquals("the text moved under the match", CODE,
            RenameTextOccurrences.classify("// Shops", BslLiteralScanner.regions("// Shops"), target, 3));
        assertEquals(CODE, RenameTextOccurrences.classify("", BslLiteralScanner.regions(""), target, 7));
    }

    // ==================== policies ====================

    @Test
    public void testDefaultLeavesTheOrdinaryWordsAndReplacesTheRest() throws Exception
    {
        assertEquals(RenameTextPolicy.QUALIFIED, new MetadataRenameService().textPolicy);
        List<Change> leaves = leaves(MODULE);
        String preview = preview(new MetadataRenameService(), leaves, 0, 0);

        assertEquals(List.of(WORD, QUALIFIED, QUALIFIED, CODE, WORD), column(preview, 10));
        assertEquals(List.of(false, true, true, true, false), leaves.stream().map(Change::isEnabled).toList());
        assertEquals("`// Stores the push token a device reports.`", column(preview, 11).get(0));
        assertEquals("`\\|WHERE Store = VALUE(Catalog.Stores.EmptyRef)\";`", cells(preview).get(2)[11]);
        for (String line : new String[] {"textOccurrences: qualified", "textChanges: 5", "textQualified: 2", "textCode: 1",
            "textWord: 2", "textLeftAlone: 2"})
        {
            assertTrue(line + "\n" + preview, preview.contains(line + "\n"));
        }
        assertTrue(preview, preview.contains("are change points #1, #2, #3; pass them in disableIndices"));
        assertTrue(preview, preview.contains("> Left alone: 2 text match(es)"));
        assertTrue(preview, preview.contains("change points #0, #4; textOccurrences=include on both calls"));
    }

    @Test
    public void testIncludeAndExcludeKeepTheirMeaning() throws Exception
    {
        List<Change> included = leaves(MODULE);
        String include = preview(new MetadataRenameService(RenameTextPolicy.INCLUDE), included, 0, 0);
        assertTrue(included.stream().allMatch(Change::isEnabled));
        assertTrue(include, include.contains("are change points #0, #1, #2, #3, #4; pass them in disableIndices"));
        assertFalse(include, include.contains("> Left alone"));
        assertTrue(include, include.contains("textLeftAlone: 0\n"));

        List<Change> excluded = leaves(MODULE);
        String exclude = preview(new MetadataRenameService(RenameTextPolicy.EXCLUDE), excluded, 0, 0);
        assertTrue(excluded.stream().noneMatch(Change::isEnabled));
        assertTrue(exclude, exclude.contains("#0, #1, #2, #3, #4; textOccurrences=exclude has already"));
        assertTrue(exclude, exclude.contains("textLeftAlone: 5\n"));
    }

    @Test
    public void testAPreviewHashFitsOnlyAConfirmWithTheSamePolicy() throws Exception
    {
        for (RenameTextPolicy previewed : RenameTextPolicy.values())
        {
            // No text leaf at all: the policy itself has to tell the plans apart.
            for (String module : new String[] {MODULE, "X = 1;"})
            {
                String hash = value(preview(new MetadataRenameService(previewed), leaves(module), 0, 0), "contentHash");
                for (RenameTextPolicy confirmed : RenameTextPolicy.values())
                {
                    MetadataRenameService service = new MetadataRenameService(confirmed);
                    List<IRefactoring> tree = tree(leaves(module));
                    service.texts.applyPolicy("Catalog.Stores", tree);
                    String error = service.signature.expectedHashError(tree, DisableRequest.parse("99"), hash);
                    assertEquals(previewed + " -> " + confirmed, previewed == confirmed, error == null);
                }
            }
        }
    }

    // ==================== paging ====================

    @Test
    public void testPagesCoverEveryRowOnceUnderOneHash() throws Exception
    {
        String module = "// Stores one\r\n".repeat(45);
        List<String> seen = new ArrayList<>();
        String hash = value(preview(new MetadataRenameService(), leaves(module), 0, 0), "contentHash");
        String next = "0";
        for (int page = 0; next != null; page++)
        {
            String preview = preview(new MetadataRenameService(), leaves(module), Integer.parseInt(next), 20);
            assertEquals(hash, value(preview, "contentHash"));
            assertTrue(preview, preview.contains("totalChanges: 45\n"));
            seen.addAll(column(preview, 1));
            next = value(preview, "nextOffset");
            assertEquals(List.of("20", "40", "end").get(page), next == null ? "end" : next);
            assertEquals(next != null, preview.contains("; next page: offset="));
            assertEquals(next != null, preview.contains("repeat this call with `offset=" + next + "`"));
        }
        assertEquals(java.util.stream.IntStream.range(0, 45).mapToObj(String::valueOf).toList(), seen);
        String past = preview(new MetadataRenameService(), leaves(module), 500, 20);
        assertEquals(List.of(), column(past, 1));
        assertNull(value(past, "nextOffset"));
        assertEquals(hash, value(past, "contentHash"));
    }

    @Test
    public void testAnUnlimitedPageEndsWhereTheAnswerWouldBeCut() throws Exception
    {
        String module = ("X = Catalog.Stores.EmptyRef(); // " + "long text ".repeat(20) + "\r\n").repeat(200);
        int offset = 0;
        int rows = 0;
        int pages = 0;
        for (String next = "0"; next != null; pages++)
        {
            String preview = preview(new MetadataRenameService(), leaves(module), Integer.parseInt(next), 0);
            assertTrue("" + preview.length(), preview.length() < OutputSizeGuard.MAX_CONTENT_CHARS);
            rows += column(preview, 1).size();
            next = value(preview, "nextOffset");
            assertTrue(next == null || Integer.parseInt(next) > offset);
            offset = next == null ? offset : Integer.parseInt(next);
        }
        assertEquals(200, rows);
        assertTrue("the fixture must need several pages", pages > 1);
    }

    @Test
    public void testALongLineIsCutAroundTheMatch()
    {
        String line = "\t" + "a".repeat(300) + " Stores " + "b".repeat(300) + "\r";
        String shown = RenameBslSource.sourceLine("x\n" + line + "\ny", 2 + line.indexOf("Stores"), 6);
        assertTrue(shown, shown.startsWith("\u2026a") && shown.endsWith("b\u2026") && shown.contains(" Stores "));
        assertEquals(RenameBslSource.SOURCE_LINE_CHARS + 2, shown.length());
        String end = "a".repeat(300) + " Stores";
        shown = RenameBslSource.sourceLine(end, 301, 6);
        assertTrue(shown, shown.startsWith("\u2026a") && shown.endsWith(" Stores"));
        assertEquals("Stores", RenameBslSource.sourceLine("\t Stores \r\n", 2, 6));
        assertNull(RenameBslSource.sourceLine("x", 9, 1));
    }

    /** EDT counts a leading BOM as a character, so its offsets are one ahead of the decoded text. */
    @Test
    public void testAModuleWithABomHasTheSameRowsAsOneWithout() throws Exception
    {
        List<Change> plain = leaves(MODULE);
        List<Change> marked = leaves("\uFEFF" + MODULE);
        assertEquals(RenameEdits.getChangeEdit(plain.get(0)).getOffset() + 1,
            RenameEdits.getChangeEdit(marked.get(0)).getOffset());
        String preview = preview(new MetadataRenameService(), marked, 0, 0);
        assertEquals(List.of(WORD, QUALIFIED, QUALIFIED, CODE, WORD), column(preview, 10));
        assertEquals("4", column(preview, 5).get(0));
        assertEquals(cells(preview(new MetadataRenameService(), plain, 0, 0)).stream().map(List::of).toList(),
            cells(preview).stream().map(List::of).toList());
    }

    /** Every pass of a preview takes the text and the methods of a module from one read and one load. */
    @Test
    public void testAModuleIsReadAndLoadedOnceHoweverManyMatchesItHolds() throws Exception
    {
        List<String> lines = new ArrayList<>(List.of("Procedure LoadAll() Export"));
        lines.addAll(java.util.Collections.nCopies(30, "    // Stores"));
        lines.addAll(List.of("EndProcedure", "", "Function FillTotals(A)"));
        lines.addAll(java.util.Collections.nCopies(30, "    // Catalog.Stores"));
        lines.add("EndFunction");
        List<Change> leaves = leaves(String.join("\r\n", lines));
        IFile file = (IFile)leaves.get(0).getAffectedObjects()[0];
        MetadataRenameService service = new MetadataRenameService();
        List<IFile> loads = new ArrayList<>();
        service.modules.loader = loaded -> {
            loads.add(loaded);
            return BslTestModules.parse(lines);
        };

        FileMatch match = new FileMatch(file, 36, 0);
        java.lang.reflect.Method read = RenameMatchReader.class.getDeclaredMethod("createFileExactMatchInfo", Object.class);
        read.setAccessible(true);
        for (int i = 0; i < 3; i++)
        {
            assertEquals("Function FillTotals(A)", ((MetadataRenameService.ExactMatchInfo)read.invoke(service.matches, match)).methodName);
        }
        String preview = preview(service, leaves, 0, 0);
        assertEquals(60, column(preview, 1).size());
        assertEquals(30, preview.lines().filter(line -> line.contains(" \u2014 `Procedure LoadAll() Export` \u00B7 ")).count());
        assertEquals(30, preview.lines().filter(line -> line.contains(" \u2014 `Function FillTotals(A)` \u00B7 ")).count());

        assertEquals(List.of(file), loads);
        org.mockito.Mockito.verify(file, org.mockito.Mockito.times(1)).getContents();
    }

    /** The accessors of EDT's text-search match the reader calls. */
    public static final class FileMatch
    {
        private final IFile file;
        private final int line;
        private final int offset;

        FileMatch(IFile file, int line, int offset)
        {
            this.file = file;
            this.line = line;
            this.offset = offset;
        }

        public IFile getFile()
        {
            return file;
        }

        public int getLineNumber()
        {
            return line;
        }

        public int getFileOffset()
        {
            return offset;
        }

        public int getTextLength()
        {
            return 6;
        }
    }

    // ==================== confirm ====================

    @Test
    public void testTheConfirmReportCountsReplacedAndLeftAloneByKind() throws Exception
    {
        MetadataRenameService service = new MetadataRenameService();
        List<IRefactoring> tree = tree(leaves(MODULE));
        MetadataRenameService.DisableOutcome outcome =
            new MetadataRenameService.DisableOutcome(DisableRequest.parse("3"));
        outcome.textOccurrencesSkipped = service.texts.applyPolicy("Catalog.Stores", tree);
        RenameSelection.applyDisableIndices(tree, java.util.Set.of(3), outcome);
        outcome.texts = service.texts.count(tree);

        String report = report(outcome, List.of());
        for (String line : new String[] {"disabledCount: 1", "textOccurrencesSkipped: 2", "textReplaced: 2", "textLeftAlone: 3"})
        {
            assertTrue(line + "\n" + report, report.contains(line + "\n"));
        }
        assertTrue(report, report.contains("replaced 2 (text-qualified 2); left alone 3 (text-code 1, text-word 2)."));
        assertTrue(report, report.contains("`textOccurrences=include`"));

        String failed = report(outcome, List.of("failed"));
        assertTrue(failed, failed.contains("textSelected: 2\ntextLeftAlone: 3\n"));
        assertTrue(failed, failed.contains("selected for replacement (see Errors for what failed) 2 (text-qualified 2)"));
        assertFalse(failed, failed.contains("textReplaced"));
        assertFalse(failed, failed.contains(" replaced 2"));
    }

    @Test
    public void testTheConfirmReportStaysShortWithoutTextMatches() throws Exception
    {
        MetadataRenameService service = new MetadataRenameService();
        MetadataRenameService.DisableOutcome outcome =
            new MetadataRenameService.DisableOutcome(DisableRequest.parse(null));
        outcome.texts = service.texts.count(tree(List.of(new NullChange("reference"))));
        String report = report(outcome, List.of());
        assertTrue(report, report.contains("textReplaced: 0\ntextLeftAlone: 0\n"));
        assertFalse(report, report.contains("Text matches of the old name"));
    }

    @Test
    public void testAnUncheckedItemReplacesNothing() throws Exception
    {
        MetadataRenameService service = new MetadataRenameService(RenameTextPolicy.INCLUDE);
        List<IRefactoring> tree = tree(leaves(MODULE));
        INativeChangeRefactoringItem item = (INativeChangeRefactoringItem)tree.get(0).getItems().iterator().next();
        when(item.isChecked()).thenReturn(false);
        service.texts.applyPolicy("Catalog.Stores", tree);
        assertEquals(0, service.texts.count(tree).changed());
        assertEquals(5, service.texts.count(tree).left());
        assertNotEquals(0, service.texts.count(tree).leftOf(WORD));
    }

    // ==================== fixture ====================

    /** The kind of the match after the {@code @} mark. */
    private static String kind(String fqn, String marked)
    {
        int offset = marked.indexOf('@');
        String text = marked.replace("@", "");
        return RenameTextOccurrences.classify(text, BslLiteralScanner.regions(text), new RenameTextTarget(fqn), offset);
    }

    private static String report(MetadataRenameService.DisableOutcome outcome, List<String> errors)
    {
        return RenameReport.renderExecutedReport("Catalog.Stores", "Shops", outcome, List.of("Rename"), errors);
    }

    /** One full-text leaf per whole-word match, as EDT builds them. */
    private static List<Change> leaves(String text) throws Exception
    {
        IFile file = mock(IFile.class);
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Demo");
        when(file.getProject()).thenReturn(project);
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getFullPath()).thenReturn(IPath.fromPortableString("/Demo/src/CommonModules/User/Module.bsl"));
        when(file.getProjectRelativePath()).thenReturn(IPath.fromPortableString("src/CommonModules/User/Module.bsl"));
        when(file.getContents()).thenAnswer(call -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        List<Change> leaves = new ArrayList<>();
        java.util.regex.Matcher match = java.util.regex.Pattern.compile("(?i)\\bstores\\b").matcher(text);
        while (match.find())
        {
            leaves.add(new ModuleTextLeaf(file, new ReplaceEdit(match.start(), 6, "Shops")));
        }
        return leaves;
    }

    /** The shape of EDT's full-text source change: a file element, one edit and the marker. */
    public static final class ModuleTextLeaf extends NullChange implements IFullTextSearchChange
    {
        private final IFile file;
        private final TextEdit edit;

        ModuleTextLeaf(IFile file, TextEdit edit)
        {
            super("Update reference");
            this.file = file;
            this.edit = edit;
        }

        @Override
        public Object[] getAffectedObjects()
        {
            return new Object[] {file};
        }

        @Override
        public Object getModifiedElement()
        {
            return file.getFullPath();
        }

        public TextEdit getEdit()
        {
            return edit;
        }
    }

    private static List<IRefactoring> tree(List<Change> leaves)
    {
        INativeChangeRefactoringItem item = mock(INativeChangeRefactoringItem.class);
        when(item.getNativeChange()).thenReturn(new CompositeChange("native", leaves.toArray(Change[]::new)));
        when(item.isChecked()).thenReturn(true);
        when(item.isOptional()).thenReturn(true);
        IRefactoring refactoring = mock(IRefactoring.class);
        when(refactoring.getTitle()).thenReturn("Rename");
        when(refactoring.getItems()).thenReturn(List.of(item));
        return List.of(refactoring);
    }

    private static String preview(MetadataRenameService service, List<Change> leaves, int offset, int maxResults)
    {
        return service.preview.renderPreview("Catalog.Stores", "Shops", tree(leaves),
            new RenamePreviewPage(offset, maxResults), Map.of(), List.of());
    }

    private static List<String[]> cells(String preview)
    {
        return preview.lines().filter(line -> line.matches("\\| \\d+ \\| .*"))
            .map(line -> Stream.of(line.split("(?<!\\\\)\\|", -1)).map(String::trim).toArray(String[]::new)).toList();
    }

    private static List<String> column(String preview, int column)
    {
        return cells(preview).stream().map(row -> row[column]).toList();
    }

    private static String value(String markdown, String key)
    {
        return markdown.lines().filter(line -> line.startsWith(key + ": ")).findFirst()
            .map(line -> line.substring(key.length() + 2)).orElse(null);
    }
}
