/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Pins the exact text {@link SearchInCodeTool} returns in every output mode on a controlled
 * resource tree backed by saved UTF-8 files, without a running workspace or EDT metadata service.
 * Project lookup and template eligibility use explicit seams; the production scanner and renderer
 * ({@code ResourceTextSearch} / {@code SearchResultFormatter}) still perform the scan and formatting.
 * The legacy BSL literals pin the pre-extraction wire output from #541.
 */
public class SearchInCodeRenderingPinTest
{
    private static final String ALPHA = "CommonModules/Alpha/Module.bsl"; //$NON-NLS-1$
    private static final String BETA = "CommonModules/Beta/Module.bsl"; //$NON-NLS-1$
    private static final String DOC = "Documents/Doc/ObjectModule.bsl"; //$NON-NLS-1$
    private static final String ALPHA_HIT = "CommonModule.Alpha Module"; //$NON-NLS-1$
    private static final String BETA_HIT = "CommonModule.Beta Module"; //$NON-NLS-1$
    private static final String DOC_HIT = "Document.Doc ObjectModule"; //$NON-NLS-1$
    private static final String REPORT_TEMPLATE = "src/Reports/Отчет/Templates/Запрос/Template.txt"; //$NON-NLS-1$
    private static final String ONLY_OWNED_TEMPLATES = "[\".Template.\"]"; //$NON-NLS-1$

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final Map<String, IFile> files = new LinkedHashMap<>();
    private final List<String> metadataChecks = new ArrayList<>();
    private ProjectContext context;
    private BiPredicate<ProjectContext, String> templateValidator;

    @Before
    public void setUp() throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        var constructor = ProjectContext.class.getDeclaredConstructor(String.class, IProject.class);
        constructor.setAccessible(true);
        context = constructor.newInstance("RenderingPins", project); //$NON-NLS-1$
        IFolder src = mock(IFolder.class);
        when(project.findMember("src")).thenReturn(src); //$NON-NLS-1$
        doAnswer(invocation -> {
            IResourceVisitor visitor = invocation.getArgument(0);
            for (IFile file : files.values())
            {
                visitor.visit(file);
            }
            return null;
        }).when(src).accept(any(IResourceVisitor.class));
        templateValidator = (resolved, path) -> {
            assertSame(context, resolved);
            metadataChecks.add(path);
            return true;
        };
        file("src/" + ALPHA, //$NON-NLS-1$
            "// header\nProcedure Foo() Export\n    Message(\"Needle one\");\nEndProcedure\n"); //$NON-NLS-1$
        file("src/" + BETA, "Needle\nneedle\nx\n"); //$NON-NLS-1$ //$NON-NLS-2$
        file("src/" + DOC, "Needle here\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // Not BSL: search_in_code must not read these.
        file("src/Reports/R/Templates/T/Template.dcs", "<needle/>\n"); //$NON-NLS-1$ //$NON-NLS-2$
        file("src/Configuration/Configuration.mdo", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        file("src/Reports/Отчет/Templates/Запрос/Template.txt", "select needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        file("src/CommonTemplates/Query/Template.txt", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void file(String path, String content) throws Exception
    {
        var disk = temporary.newFile().toPath();
        Files.writeString(disk, content, StandardCharsets.UTF_8);
        IFile file = mock(IFile.class);
        when(file.getName()).thenReturn(path.substring(path.lastIndexOf('/') + 1));
        when(file.getType()).thenReturn(IResource.FILE);
        when(file.getProjectRelativePath()).thenReturn(new Path(path));
        when(file.getLocation()).thenReturn(Path.fromOSString(disk.toString()));
        when(file.getCharset()).thenReturn(StandardCharsets.UTF_8.name());
        when(file.getContents()).thenAnswer(invocation -> Files.newInputStream(disk));
        files.put(path, file);
    }

    private String search(String query, String... more)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", context.name()); //$NON-NLS-1$
        params.put("query", query); //$NON-NLS-1$
        params.put("contextLines", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fullScan", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < more.length; i += 2)
        {
            params.put(more[i], more[i + 1]);
        }
        return new SearchInCodeTool().execute(params, name -> {
            assertEquals(context.name(), name);
            return context;
        }, templateValidator);
    }

    private static final String ALPHA_SECTION = "### " + ALPHA_HIT + "\n\n" //$NON-NLS-1$
        + "**Line 3 [Procedure Foo]:**\n```bsl\n2: Procedure Foo() Export\n3:     Message(\"Needle one\");\n4: EndProcedure\n```\n\n"; //$NON-NLS-1$

    private static final String BETA_LINE_1 = "**Line 1 [module body]:**\n```bsl\n1: Needle\n2: needle\n```\n\n"; //$NON-NLS-1$

    @Test
    public void oversizedContextShowsTheFirstMatchBeforeAdvancing() throws Exception
    {
        file("src/CommonModules/Wide/Module.bsl", "// " + "x".repeat(110_000)
            + "\n// PageMarker first\n// gap\n// PageMarker second\n");
        String page = search("PageMarker", "outputMode", "full");
        assertTrue(page.contains("**Total:** 2 matching lines in 1 files (showing 1-1 of 2; next page: offset=1)"));
        assertTrue(page.contains("Context omitted to fit the matching line."));
        assertTrue(page.contains("CommonModule.Wide Module:2 [module body]: // PageMarker first\n"));
        assertFalse(page.contains("PageMarker second"));
        assertFalse(page.contains("[OUTPUT TRUNCATED]"));
        String tail = search("PageMarker", "outputMode", "full", "offset", "1");
        assertTrue(tail, tail.contains("(showing 2-2 of 2)"));
        assertTrue(tail, tail.contains("4: // PageMarker second\n"));
        assertFalse(tail, tail.contains("PageMarker first"));
        assertFalse(tail, tail.contains("next page"));
    }

    @Test
    public void oversizedMatchingLineDoesNotConsumeAnOffset() throws Exception
    {
        file("src/CommonModules/Wide/Module.bsl", "// PageMarker first\n// PageMarker " + "x".repeat(110_000)
            + "\n// PageMarker last\n");
        for (String mode : List.of("lines", "full"))
        {
            String page = search("PageMarker", "outputMode", mode, "offset", "1");
            assertTrue(page.contains("Matching line at CommonModule.Wide Module:2 exceeds the output budget."));
            assertTrue(page.contains("No match was shown at offset=1."));
            assertFalse(page.contains("showing "));
            assertFalse(page.contains("next page"));
            assertFalse(page.contains("[OUTPUT TRUNCATED]"));
        }
    }

    @Test
    public void pageNoticeCountsOnlyTheRowsThatFit() throws Exception
    {
        file("src/CommonModules/Large/Module.bsl", ("wide " + "x".repeat(55_000) + "\n").repeat(2));
        String first = search("wide", "outputMode", "lines");
        assertTrue(first.contains("(showing 1-1 of 2; next page: offset=1)"));
        assertTrue(first.contains("CommonModule.Large Module:1 "));
        assertFalse(first.contains("CommonModule.Large Module:2 "));
        assertTrue(search("wide", "outputMode", "lines", "offset", "1").contains("CommonModule.Large Module:2 "));
    }

    @Test
    public void pagesPastFiveHundredInPathOrder() throws Exception
    {
        file("src/CommonModules/A/Module.bsl", "Скидка\n".repeat(501));
        file("src/CommonModules/AA/Module.bsl", "Скидка\n");
        String page = search("скидка", "outputMode", "lines", "offset", "500", "limit", "1");
        assertTrue(page, page.contains("showing 501-501 of 502; next page: offset=501"));
        assertTrue(page, page.contains("CommonModule.A Module:501 [module body]: Скидка"));
        assertFalse(page, page.contains("Module:1 "));
        String past = search("needle", "offset", "2147483647");
        assertTrue(past, past.contains("No lines on this page (offset=2147483647). Use a smaller offset."));
        assertFalse(past, past.contains("No matches found"));
    }

    @Test
    public void allOfTestsEveryPatternAcrossLinesWithTheQueryFlags()
    {
        assertEquals(search("needle"), search("needle", "allOf", "[]"));
        String extras = "[\"^procedure\",\"endproce.ure$\"]";
        String result = search("needle", "allOf", extras, "isRegex", "true");
        assertTrue(result, result.endsWith(ALPHA_SECTION));
        assertTrue(result, result.contains("**Total:** 1 matching lines in 1 files"));
        assertFalse(result, result.contains(BETA_HIT));
        assertTrue(search("Needle", "allOf", extras, "isRegex", "true", "caseSensitive", "true")
            .contains("**Total:** 0 matching lines"));
        assertTrue(search("needle", "allOf", "[\"header\",\"needle here\"]").contains("**Total:** 0 matching lines"));
        assertTrue(search("needle", "allOf", "[\"(\"]", "isRegex", "true").contains("Invalid allOf regex"));
        assertTrue(search("needle", "allOf", "[1]").contains("must be a JSON array of strings"));
        assertTrue(search("needle", "allOf", "[\" \"]").contains("nonblank patterns"));
        assertTrue(search("needle", "allOf", "[" + "\"x\",".repeat(16) + "\"x\"]").contains("at most 16"));
        String template = search("needle", "includeTextTemplates", "true", "allOf", "[\"select\"]");
        assertTrue(template, template.contains("**Total:** 1 matching lines in 1 files"));
        assertTrue(template, template.contains("Report.Отчет.Template.Запрос"));
    }

    @Test
    public void testFullModeText()
    {
        assertEquals("## Search Results for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 4 matching lines in 3 files\n\n" //$NON-NLS-1$
            + ALPHA_SECTION
            + "### " + BETA_HIT + "\n\n" //$NON-NLS-1$
            + BETA_LINE_1
            + "**Line 2 [module body]:**\n```bsl\n1: Needle\n2: needle\n3: x\n```\n\n" //$NON-NLS-1$
            + "### " + DOC_HIT + "\n\n" //$NON-NLS-1$
            + "**Line 1 [module body]:**\n```bsl\n1: Needle here\n```\n\n", //$NON-NLS-1$
            search("needle")); //$NON-NLS-1$
    }

    @Test
    public void testFullModeTextWhenTheLimitTruncates()
    {
        assertEquals("## Search Results for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 4 matching lines in 3 files (showing 3-4 of 4)\n\n"
            + "### " + BETA_HIT + "\n\n"
            + "**Line 2 [module body]:**\n```bsl\n1: Needle\n2: needle\n3: x\n```\n\n" //$NON-NLS-1$
            + "### " + DOC_HIT + "\n\n" //$NON-NLS-1$
            + "**Line 1 [module body]:**\n```bsl\n1: Needle here\n```\n\n", //$NON-NLS-1$
            search("needle", "limit", "2", "offset", "2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    @Test
    public void testLinesModeText()
    {
        // One fence, <fqn moduleType>:line [method]: <the matched line verbatim>; the contextLines=1 the helper sends
        // is ignored, so no neighbouring line and no "**Line" block appears.
        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 4 matching lines in 3 files\n\n" //$NON-NLS-1$
            + "```text\n" //$NON-NLS-1$
            + ALPHA_HIT + ":3 [Procedure Foo]:     Message(\"Needle one\");\n" //$NON-NLS-1$
            + BETA_HIT + ":1 [module body]: Needle\n" //$NON-NLS-1$
            + BETA_HIT + ":2 [module body]: needle\n" //$NON-NLS-1$
            + DOC_HIT + ":1 [module body]: Needle here\n" //$NON-NLS-1$
            + "```\n", //$NON-NLS-1$
            search("needle", "outputMode", "lines")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testLinesModeTextWhenTheLimitTruncates()
    {
        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 4 matching lines in 3 files (showing 1-2 of 4; next page: offset=2)\n\n" //$NON-NLS-1$
            + "```text\n" //$NON-NLS-1$
            + ALPHA_HIT + ":3 [Procedure Foo]:     Message(\"Needle one\");\n" //$NON-NLS-1$
            + BETA_HIT + ":1 [module body]: Needle\n" //$NON-NLS-1$
            + "```\n", //$NON-NLS-1$
            search("needle", "outputMode", "LINES", "limit", "2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    @Test
    public void testUpperCaseModesResolveUnderATurkishDefaultLocale()
    {
        // A default-locale case fold turns "LINES"/"FILES" into dotless-i spellings under tr,
        // so the mode would be refused; the fold must be locale-independent.
        Locale saved = Locale.getDefault();
        try
        {
            Locale.setDefault(Locale.forLanguageTag("tr-TR")); //$NON-NLS-1$
            assertEquals(search("needle", "outputMode", "lines", "limit", "2"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                search("needle", "outputMode", "LINES", "limit", "2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            assertEquals(search("needle", "outputMode", "files"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                search("needle", "outputMode", "FILES")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        finally
        {
            Locale.setDefault(saved);
        }
    }

    @Test
    public void testLinesModeNoMatchText()
    {
        assertEquals("## Search Lines for \"absent\"\n\n**Total:** 0 matching lines in 0 files\n\nNo matches found.\n", //$NON-NLS-1$
            search("absent", "outputMode", "lines")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testCountModeText()
    {
        assertEquals("## Search Count for \"needle\"\n\n**Total matching lines:** 4 in **3** files\n", //$NON-NLS-1$
            search("needle", "outputMode", "count", "limit", "1", "offset", "2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
    }

    @Test
    public void testFilesModeText()
    {
        assertEquals("## Search Files for \"needle\"\n\n**Total matching lines:** 4 in **3** files\n\n" //$NON-NLS-1$
            + MarkdownUtils.tableHeader("fqn", "moduleType", "Matching lines", "Methods") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + MarkdownUtils.tableRow("CommonModule.Alpha", "Module", "1", "Foo") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + MarkdownUtils.tableRow("CommonModule.Beta", "Module", "2", "module body") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + MarkdownUtils.tableRow("Document.Doc", "ObjectModule", "1", "module body"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            search("needle", "outputMode", "files")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testFilesModeNamesTheDistinctMethodsOfAnExtensionFormAndObjectModule() throws Exception
    {
        file("src/Documents/Doc/Forms/Main/Module.bsl", //$NON-NLS-1$
            "&AtClient\n&Before(\"marker\")\nProcedure Ext_OnOpen(Cancel)\n    Marker();\n    Marker();\nEndProcedure\n\n" //$NON-NLS-1$
                + "&НаСервере\nФункция Цена(А,\n    Б = \"marker\") Экспорт\nКонецФункции\n// Marker\n"); //$NON-NLS-1$
        file("src/Documents/Doc/ManagerModule.bsl", //$NON-NLS-1$
            "Procedure Good()\n    Marker();\nEndProcedure\nProcedure Broken()\n    Marker();\n"); //$NON-NLS-1$

        String text = search("marker", "outputMode", "files"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(text, text.contains(MarkdownUtils.tableRow("Document.Doc.Form.Main", "Module", "5", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Ext_OnOpen, Цена, module body"))); //$NON-NLS-1$
        assertTrue(text, text.contains(MarkdownUtils.tableRow("Document.Doc", "ManagerModule", "2", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Good, not determined"))); //$NON-NLS-1$
        String lines = search("marker", "outputMode", "lines"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(lines, lines.contains("Document.Doc.Form.Main Module:2 [Procedure Ext_OnOpen]: &Before(\"marker\")\n")); //$NON-NLS-1$
        assertTrue(lines, lines.contains("Document.Doc.Form.Main Module:10 [Function Цена]:     Б = \"marker\") Экспорт\n")); //$NON-NLS-1$
        assertTrue(lines, lines.contains("Document.Doc ManagerModule:2 [Procedure Good]:     Marker();\n")); //$NON-NLS-1$
        assertTrue("the method is left out, not guessed: " + lines, //$NON-NLS-1$
            lines.contains("Document.Doc ManagerModule:5:     Marker();\n")); //$NON-NLS-1$
    }

    @Test
    public void testFilesModeCapsTheMethodsOfARow() throws Exception
    {
        StringBuilder source = new StringBuilder();
        for (int i = 1; i <= 13; i++)
        {
            source.append("Procedure M").append(i).append("()\n    Marker();\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        file("src/CommonModules/Many/Module.bsl", source.toString()); //$NON-NLS-1$

        String text = search("marker", "outputMode", "files"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(text, text.contains(MarkdownUtils.tableRow("CommonModule.Many", "Module", "13", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "M1, M2, M3, M4, M5, M6, M7, M8, M9, M10 and 3 more"))); //$NON-NLS-1$
    }

    @Test
    public void testFilesModeUsesAliasAndLimitTakesPrecedence()
    {
        String alias = search("needle", "outputMode", "files", "maxResults", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(alias, alias.contains("**Total matching lines:** 4 in **3** files (showing 1-1 of 3; next page: offset=1)")); //$NON-NLS-1$
        assertTrue(alias, alias.contains(MarkdownUtils.tableRow("CommonModule.Alpha", "Module", "1", "Foo"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(alias, alias.contains("CommonModule.Beta")); //$NON-NLS-1$
        String limit = search("needle", "outputMode", "files", "maxResults", "1", "limit", "2", "offset", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        assertTrue(limit, limit.contains("**Total matching lines:** 4 in **3** files (showing 2-3 of 3)")); //$NON-NLS-1$
        assertTrue(limit, limit.contains(MarkdownUtils.tableRow("CommonModule.Beta", "Module", "2", "module body"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(limit, limit.contains(MarkdownUtils.tableRow("Document.Doc", "ObjectModule", "1", "module body"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(limit, limit.contains("CommonModule.Alpha")); //$NON-NLS-1$
        assertFalse(limit, limit.contains("next page")); //$NON-NLS-1$
    }

    @Test
    public void testFilesModeClampsNegativeOffsetAndLimitAndHandlesOutOfRangeOffset()
    {
        String first = search("needle", "outputMode", "files", "limit", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals(first, search("needle", "outputMode", "files", "limit", "0", "offset", "-1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        String pastEnd = search("needle", "outputMode", "files", "offset", "2147483647"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(pastEnd, pastEnd.contains("**Total matching lines:** 4 in **3** files")); //$NON-NLS-1$
        assertTrue(pastEnd, pastEnd.contains("No files on this page (offset=2147483647)")); //$NON-NLS-1$
        assertFalse(pastEnd, pastEnd.contains("No matches found.")); //$NON-NLS-1$
        assertFalse(pastEnd, pastEnd.contains("next page")); //$NON-NLS-1$
    }

    @Test
    public void testNoMatchText()
    {
        assertEquals("## Search Results for \"absent\"\n\n**Total:** 0 matching lines in 0 files\n\nNo matches found.\n", //$NON-NLS-1$
            search("absent")); //$NON-NLS-1$
        assertEquals("## Search Files for \"absent\"\n\n**Total matching lines:** 0 in **0** files\n\nNo matches found.\n", //$NON-NLS-1$
            search("absent", "outputMode", "files")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testMetadataTypeScopesToItsFolder()
    {
        assertEquals("## Search Count for \"needle\"\n\n**Total matching lines:** 1 in **1** files\n", //$NON-NLS-1$
            search("needle", "outputMode", "count", "metadataType", "documents")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    @Test
    public void testEveryModuleOwningKindIsAMetadataTypeInAnySpelling() throws Exception
    {
        file("src/AccountingRegisters/Ledger/RecordSetModule.bsl", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String type : List.of("accountingRegisters", "AccountingRegister", //$NON-NLS-1$ //$NON-NLS-2$
            "\u0420\u0435\u0433\u0438\u0441\u0442\u0440\u044B\u0411\u0443\u0445\u0433\u0430\u043B\u0442\u0435\u0440\u0438\u0438")) // РегистрыБухгалтерии //$NON-NLS-1$
        {
            assertEquals(type, "## Search Count for \"needle\"\n\n**Total matching lines:** 1 in **1** files\n", //$NON-NLS-1$
                search("needle", "outputMode", "count", "metadataType", type)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        assertEquals("## Search Count for \"needle\"\n\n**Total matching lines:** 1 in **1** files\n", //$NON-NLS-1$
            search("needle", "outputMode", "count", "metadataType", "Document")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    @Test
    public void testUnknownOrModulelessMetadataTypeIsRefusedWithTheList()
    {
        for (String type : List.of("nope", "roles")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String text = search("needle", "metadataType", type); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(text, text.contains("Unknown metadataType '" + type + "'. Supported: catalogs, documents, " //$NON-NLS-1$ //$NON-NLS-2$
                + "commonModules, ")); //$NON-NLS-1$
            assertTrue(text, text.contains("chartsOfCalculationTypes, accountingRegisters, calculationRegisters, " //$NON-NLS-1$
                + "documentJournals, sequences, filterCriteria, settingsStorages, externalDataSources, " //$NON-NLS-1$
                + "commonTemplates, integrationServices, bots, webSocketClients.")); //$NON-NLS-1$
            assertTrue(text, text.contains("\"success\":false")); //$NON-NLS-1$
        }
    }

    @Test
    public void textTemplateColumnsSurvivePagingAcrossModules()
    {
        String middle = search("needle", "includeTextTemplates", "true", "outputMode", "lines",
            "limit", "1", "offset", "3");
        assertTrue(middle, middle.contains("(showing 4-4 of 6; next page: offset=4)"));
        assertTrue(middle, middle.contains("CommonTemplate.Query:1:1 [text template]: needle\n"));
        assertFalse(middle, middle.contains(DOC_HIT));
        String last = search("needle", "includeTextTemplates", "true", "outputMode", "full",
            "limit", "1", "offset", "5");
        assertTrue(last, last.contains("(showing 6-6 of 6)"));
        assertTrue(last, last.contains("### Report.Отчет.Template.Запрос\n\n**Text template; Line 1, Column 8:**"));
        assertTrue(last, last.contains("\nselect needle\n"));
        assertFalse(last, last.contains("next page"));
        assertFalse(last, last.contains("CommonTemplate.Query"));
    }

    @Test
    public void testOptInSearchesTemplatesAndMetadataAndScopeFilters()
    {
        String text = search("needle", "includeTextTemplates", "true", "metadataType", "reports", //$NON-NLS-1$
            "objects", ONLY_OWNED_TEMPLATES, "outputMode", "lines"); //$NON-NLS-1$
        assertTrue(text, text.contains("**Total:** 1 matching lines in 1 files")); //$NON-NLS-1$
        assertTrue(text,
            text.contains("Report.Отчет.Template.Запрос" //$NON-NLS-1$
                + ":1:8 [text template]: select needle")); //$NON-NLS-1$
        assertFalse(text, text.contains("INCOMPLETE")); //$NON-NLS-1$
        assertFalse(text, text.contains("Template.txt")); //$NON-NLS-1$
        assertEquals(List.of(REPORT_TEMPLATE), metadataChecks);
        String files = search("needle", "includeTextTemplates", "true", "metadataType", "reports", //$NON-NLS-1$
            "outputMode", "files"); //$NON-NLS-1$
        assertTrue(files, files.contains(MarkdownUtils.tableRow("Report.Отчет.Template.Запрос", "", "1", "text template", ""))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        metadataChecks.clear();
        metadataChecks.add(REPORT_TEMPLATE);
        String common = search("needle", "includeTextTemplates", "true", //$NON-NLS-1$
            "metadataType", "commonTemplates", //$NON-NLS-1$
            "outputMode", "count"); //$NON-NLS-1$
        assertTrue(common, common.contains("**Total matching lines:** 1 in **1** files")); //$NON-NLS-1$
        assertFalse(common, common.contains("INCOMPLETE")); //$NON-NLS-1$
        assertEquals(List.of(REPORT_TEMPLATE, "src/CommonTemplates/Query/Template.txt"), metadataChecks); //$NON-NLS-1$
    }

    @Test
    public void testUnavailableTemplateMetadataIsIncompleteInEveryMode()
    {
        templateValidator = (resolved, path) -> {
            assertSame(context, resolved);
            throw new IllegalStateException("Template metadata root is unavailable"); //$NON-NLS-1$
        };
        for (String mode : List.of("full", "lines", //$NON-NLS-1$ //$NON-NLS-2$
            "files", "count")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String text = search("needle", "includeTextTemplates", "true", "metadataType", "reports", //$NON-NLS-1$
                "objects", ONLY_OWNED_TEMPLATES, "outputMode", mode); //$NON-NLS-1$
            assertTrue(text, text.contains("INCOMPLETE")); //$NON-NLS-1$
            assertTrue(text, text.contains("1 file(s) could not be read or metadata-checked")); //$NON-NLS-1$
            assertFalse(text, text.contains("No matches found.")); //$NON-NLS-1$
            assertFalse(text, text.contains("[text template]:")); //$NON-NLS-1$
        }
    }

    @Test
    public void testNonTextMetadataIsExcludedWithoutIncompleteWarning()
    {
        templateValidator = (resolved, path) -> false;
        String text = search("needle", "includeTextTemplates", "true", "metadataType", "reports", //$NON-NLS-1$
            "objects", ONLY_OWNED_TEMPLATES, "outputMode", "lines"); //$NON-NLS-1$
        assertTrue(text, text.contains("**Total:** 0 matching lines in 0 files")); //$NON-NLS-1$
        assertTrue(text, text.contains("No matches found.")); //$NON-NLS-1$
        assertFalse(text, text.contains("INCOMPLETE")); //$NON-NLS-1$
    }

    @Test
    public void testDefaultSearchNeverChecksTemplateMetadata()
    {
        templateValidator = (resolved, path) -> {
            throw new AssertionError("BSL-only search must not check template metadata"); //$NON-NLS-1$
        };
        assertEquals("## Search Count for \"needle\"\n\n**Total matching lines:** 4 in **3** files\n", //$NON-NLS-1$
            search("needle", "outputMode", "count")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testUnreadableFileWarningsInEveryMode() throws CoreException
    {
        IFile unreadable = files.get("src/" + BETA); //$NON-NLS-1$
        when(unreadable.getContents()).thenThrow(new CoreException(Status.error("Unreadable test file"))); //$NON-NLS-1$
        when(unreadable.getLocation()).thenReturn(null);

        assertEquals("## Search Count for \"needle\"\n\n**Total matching lines:** 2 in **2** files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read\n", //$NON-NLS-1$
            search("needle", "outputMode", "count", "limit", "1", "offset", "2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals("## Search Files for \"absent\"\n\n**Total matching lines:** 0 in **0** files\n\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read\n\nNo matches found.\n", //$NON-NLS-1$
            search("absent", "outputMode", "files")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("## Search Results for \"absent\"\n\n**Total:** 0 matching lines in 0 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n\nNo matches found.\n", //$NON-NLS-1$
            search("absent")); //$NON-NLS-1$
    }
}
