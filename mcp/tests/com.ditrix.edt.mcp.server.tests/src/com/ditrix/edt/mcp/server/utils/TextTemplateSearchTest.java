/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Bounded real disk reads and production resource scanning/rendering without a live workspace. */
public class TextTemplateSearchTest
{
    private static final String REPORT = "Reports/Отчет/Templates/Запрос/Template.txt"; //$NON-NLS-1$
    private static final String COMMON = "CommonTemplates/Query/Template.txt"; //$NON-NLS-1$

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private IFile file(String displayPath, String text) throws Exception
    {
        Path disk = temporary.newFile().toPath();
        Files.writeString(disk, text, StandardCharsets.UTF_8);
        return (IFile)Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[] { IFile.class },
            (proxy, method, args) -> {
                switch (method.getName())
                {
                    case "getName": //$NON-NLS-1$
                        return displayPath.substring(displayPath.lastIndexOf('/') + 1);
                    case "getType": //$NON-NLS-1$
                        return IResource.FILE;
                    case "getLocation": //$NON-NLS-1$
                        return org.eclipse.core.runtime.Path.fromOSString(disk.toString());
                    case "getProjectRelativePath": //$NON-NLS-1$
                        return new org.eclipse.core.runtime.Path("src/" + displayPath); //$NON-NLS-1$
                    case "getCharset": //$NON-NLS-1$
                        return "UTF-8"; //$NON-NLS-1$
                    case "getContents": //$NON-NLS-1$
                        return new ByteArrayInputStream(Files.readAllBytes(disk));
                    default:
                        throw new UnsupportedOperationException(method.getName());
                }
            });
    }

    private ResourceTextSearch scan(String query, boolean sensitive, String mask, String prefix,
        int limit, boolean details, IFile... files) throws Exception
    {
        Pattern pattern = Pattern.compile(Pattern.quote(query), sensitive ? 0
            : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(pattern, mask, prefix, limit, 5, details);
        for (IFile file : files)
        {
            search.visit(file);
        }
        return search;
    }

    private String render(String mode, ResourceTextSearch search)
    {
        return SearchResultFormatter.forCode().format(mode, "needle", search, 1, 0); //$NON-NLS-1$
    }

    @Test
    public void testOnlyTemplatePathsQualify()
    {
        assertTrue(TextTemplateSearch.isTemplate(REPORT));
        assertTrue(TextTemplateSearch.isTemplate(COMMON));
        assertFalse(TextTemplateSearch.isTemplate("Notes/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Templates/T/notes.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Templates/T/Other/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("CommonTemplates/T/Other/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Templates/T/Template.dcs")); //$NON-NLS-1$
    }

    @Test
    public void testDefaultScanStillReadsOnlyBslAndDoesNotConsumeTemplateBudget() throws Exception
    {
        ResourceTextSearch search = new ResourceTextSearch(Pattern.compile("needle"), //$NON-NLS-1$
            ".bsl", //$NON-NLS-1$
            null, null, 10, 0, true);
        search.visit(file(REPORT, "needle")); //$NON-NLS-1$
        search.visit(file("CommonModules/A/Module.bsl", "needle\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, search.getTotalMatches());
        assertEquals(List.of("CommonModules/A/Module.bsl"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertNull(search.getTextTemplates());
        assertEquals(0, search.getMatchesByFile().values().iterator().next().get(0).getColumn());
        assertEquals("## Search Results for \"needle\"\n\n**Total:** 1 matches in 1 files\n\n" //$NON-NLS-1$
            + "### CommonModules/A/Module.bsl\n\n**Line 1:**\n```bsl\n1: needle\n```\n\n", //$NON-NLS-1$
            render("full", search)); //$NON-NLS-1$
        assertEquals("## Search Lines for \"needle\"\n\n**Total:** 1 matches in 1 files\n\n" //$NON-NLS-1$
            + "```text\nCommonModules/A/Module.bsl:1: needle\n```\n", render("lines", search)); //$NON-NLS-1$
        assertEquals("## Search Count for \"needle\"\n\n**Total matches:** 1 in **1** files\n", //$NON-NLS-1$
            render("count", search)); //$NON-NLS-1$
        assertEquals("## Search Files for \"needle\"\n\n**Total matches:** 1 in **1** files\n\n" //$NON-NLS-1$
            + MarkdownUtils.tableHeader("File", "Matches") //$NON-NLS-1$
            + MarkdownUtils.tableRow("CommonModules/A/Module.bsl", "1"), render("files", search)); //$NON-NLS-1$
    }

    @Test
    public void testLiteralBilingualCaseAndOriginalCoordinates() throws Exception
    {
        IFile file = file(REPORT, "\ufeffSELECT\r\n  ВЫБРАТЬ ВТ.Поле\r\nSELECT ВТ.Поле\n"); //$NON-NLS-1$
        ResourceTextSearch search = scan("вт.поле", false, null, null, 10, true, file); //$NON-NLS-1$
        assertEquals(2, search.getTotalMatches());
        assertEquals(2, search.getMatchesByFile().get(REPORT).get(0).getLineNumber());
        assertEquals(11, search.getMatchesByFile().get(REPORT).get(0).getColumn());
        assertEquals(8, search.getMatchesByFile().get(REPORT).get(1).getColumn());
        assertEquals(0, scan("вт.поле", true, null, null, 10, true, file).getTotalMatches()); //$NON-NLS-1$
        assertEquals(1, scan("SELECT", true, null, null, 10, true, //$NON-NLS-1$
            file(COMMON, "SELECT\nВЫБРАТЬ\n")).getTotalMatches()); //$NON-NLS-1$
        assertEquals(0, scan("ВТ.*", false, null, null, 10, true, file).getTotalMatches()); //$NON-NLS-1$
    }

    @Test
    public void testLongHtmlTailIsFoundAndEveryDetailedModeIsBounded() throws Exception
    {
        String source = "<html>" + "x".repeat(200_000) + "needle</html>"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ResourceTextSearch search = scan("needle", true, null, null, 10, true, file(REPORT, source)); //$NON-NLS-1$
        ResourceTextSearch.Match match = search.getMatchesByFile().get(REPORT).get(0);
        assertEquals(200_007, match.getColumn());
        assertEquals(300, match.getLineText().length());
        assertTrue(match.getLineText().endsWith("needle</html>")); //$NON-NLS-1$
        assertEquals(List.of(match.getLineText()), match.getContextLines());
        assertTrue(render("full", search).contains("Text template; Line 1, Column 200007")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(render("lines", search) //$NON-NLS-1$
            .contains(REPORT + ":1:200007 [text template]: ")); //$NON-NLS-1$
        assertTrue(render("files", search).contains("| 1 | text template |")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String mode : List.of("full", "lines", "files", "count")) //$NON-NLS-1$
        {
            assertTrue(mode, render(mode, search).length() < 1000);
        }
    }

    @Test
    public void testContextNeverIncludesLongNeighbouringLinesAndFencesCannotCloseEarly() throws Exception
    {
        ResourceTextSearch search = scan("needle", true, null, null, 10, true, //$NON-NLS-1$
            file(REPORT, "a".repeat(1000) + "\n```needle\n" + "b".repeat(1000))); //$NON-NLS-1$
        String text = render("full", search); //$NON-NLS-1$
        assertTrue(text, text.contains("````text\n```needle\n````")); //$NON-NLS-1$
        assertFalse(text.contains("aaaa")); //$NON-NLS-1$
        assertFalse(text.contains("bbbb")); //$NON-NLS-1$
    }

    @Test
    public void testFileAndMetadataFiltersRunBeforeReadingAndBudgetAccounting() throws Exception
    {
        IFile report = file(REPORT, "needle"); //$NON-NLS-1$
        IFile common = file(COMMON, "needle"); //$NON-NLS-1$
        IFile huge = file("DataProcessors/P/Templates/T/Template.txt", "x".repeat(300_000)); //$NON-NLS-1$
        ResourceTextSearch search = scan("needle", true, "**/Template.txt", "Reports/", 10, true, //$NON-NLS-1$
            report, common, huge);
        assertEquals(List.of(REPORT), List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(6, search.getTextTemplates().getBytesRead());
        assertTrue(search.isComplete());
        assertEquals(1, scan("needle", true, "*запрос*", //$NON-NLS-1$
            null, 10, true, report, common).getTotalMatches());
        assertEquals(1, scan("needle", true, "Templates", null, 10, true, report).getTotalMatches()); //$NON-NLS-1$
        ResourceTextSearch rejected = scan("needle", true, "*.bsl", null, 10, true, report); //$NON-NLS-1$
        assertTrue(rejected.fileMaskMatchedNoFile());
        assertEquals(0, rejected.getTextTemplates().getBytesRead());
        assertEquals(1, scan("needle", true, null, "CommonTemplates/", //$NON-NLS-1$
            10, true, report, common).getTotalMatches());
    }

    @Test
    public void testLimitCapsDetailsButTotalsAndBudgetContinueAndLinesCountOnce() throws Exception
    {
        ResourceTextSearch search = scan("needle", true, null, null, 1, true, //$NON-NLS-1$
            file(REPORT, "needle needle\nneedle\n"), file(COMMON, "needle")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, search.getTotalMatches());
        assertEquals(2, search.getTotalMatchedFiles());
        assertEquals(1, search.getShownMatches());
        assertEquals(Integer.valueOf(2), search.getMatchCountByFile().get(REPORT));
        assertEquals(27, search.getTextTemplates().getBytesRead());
        assertEquals(0, scan("needle", true, null, null, 10, false, //$NON-NLS-1$
            file(COMMON, "needle")).getShownMatches()); //$NON-NLS-1$
    }

    @Test
    public void testFileLimitIsInclusiveAndMeasuredInBytes() throws Exception
    {
        TextTemplateSearch reader = new TextTemplateSearch();
        assertEquals(1, reader.read(file(REPORT, //$NON-NLS-1$
            "я".repeat(TextTemplateSearch.MAX_FILE_BYTES / 2))).size()); //$NON-NLS-1$
        assertEquals(TextTemplateSearch.MAX_FILE_BYTES, reader.getBytesRead());
        assertNull(reader.read(file(REPORT, "я".repeat(TextTemplateSearch.MAX_FILE_BYTES / 2) + "x"))); //$NON-NLS-1$
        assertEquals(1, reader.getOversizedFiles());
        assertEquals(TextTemplateSearch.MAX_FILE_BYTES, reader.getBytesRead());
    }

    @Test
    public void testTotalLimitIsInclusiveAndLaterSmallFilesCanUseRemainingBudget() throws Exception
    {
        TextTemplateSearch reader = new TextTemplateSearch();
        IFile full = file(REPORT, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES)); //$NON-NLS-1$
        for (int i = 0; i < 15; i++)
        {
            assertEquals(1, reader.read(full).size());
        }
        reader.read(file(COMMON, "x")); //$NON-NLS-1$
        assertNull(reader.read(full));
        assertEquals(1, reader.getBudgetSkippedFiles());
        assertEquals(1, reader.read(file(COMMON, //$NON-NLS-1$
            "x".repeat(TextTemplateSearch.MAX_FILE_BYTES - 1))).size()); //$NON-NLS-1$
        assertEquals(TextTemplateSearch.MAX_TOTAL_BYTES, reader.getBytesRead());
        assertNull(reader.read(file(COMMON, "x"))); //$NON-NLS-1$
        assertEquals(2, reader.getBudgetSkippedFiles());
    }

    @Test
    public void testBothLimitWarningsAndIncompleteAbsenceInEveryMode() throws Exception
    {
        ResourceTextSearch search = scan("absent", true, null, null, 1, true); //$NON-NLS-1$
        search.visit(file(REPORT, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES + 1))); //$NON-NLS-1$
        IFile full = file(COMMON, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES)); //$NON-NLS-1$
        for (int i = 0; i < 16; i++)
        {
            search.visit(full);
        }
        search.visit(file("CommonTemplates/Last/Template.txt", "absent")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(search.isComplete());
        assertEquals(1, search.getTextTemplates().getOversizedFiles());
        assertEquals(1, search.getTextTemplates().getBudgetSkippedFiles());
        assertEquals(0, search.getTotalMatches());
        for (String mode : List.of("full", "lines", "files", "count")) //$NON-NLS-1$
        {
            String text = render(mode, search);
            assertTrue(text, text.contains("INCOMPLETE")); //$NON-NLS-1$
            assertTrue(text, text.contains("1 template(s) skipped by the 256 KiB/file limit")); //$NON-NLS-1$
            assertTrue(text, text.contains("1 template(s) skipped by the 4 MiB total read limit")); //$NON-NLS-1$
            assertFalse(text, text.contains("No matches found.")); //$NON-NLS-1$
        }
        // The template budget must not stop the BSL walk.
        search.visit(file("CommonModules/Last/Module.bsl", "absent")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, search.getTotalMatches());
    }

    @Test
    public void testLimitWarningsSurviveHugeQueryEchoesInEveryMode() throws Exception
    {
        ResourceTextSearch search = scan("absent", true, null, null, 1, true, //$NON-NLS-1$
            file(REPORT, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES + 1))); //$NON-NLS-1$
        for (String mode : List.of("full", "lines", "files", "count")) //$NON-NLS-1$
        {
            String text = SearchResultFormatter.forCode().format(mode, "q".repeat(30_000), search, 1, 0); //$NON-NLS-1$
            assertTrue(text.length() < OutputSizeGuard.MAX_CONTENT_CHARS);
            assertTrue(text, text.contains("Text template search is INCOMPLETE")); //$NON-NLS-1$
            assertFalse(text, text.contains("No matches found.")); //$NON-NLS-1$
        }
    }

    @Test
    public void testSnippetsDoNotSplitSurrogatePairs()
    {
        String line = "😀".repeat(400) + "needle"; //$NON-NLS-1$ //$NON-NLS-2$
        String snippet = TextTemplateSearch.snippet(line, 800);
        assertTrue(snippet.length() <= 300);
        assertFalse(Character.isLowSurrogate(snippet.charAt(0)));
        assertTrue(snippet.endsWith("needle")); //$NON-NLS-1$
        String middle = TextTemplateSearch.snippet("x" + "😀".repeat(400), 200); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(Character.isHighSurrogate(middle.charAt(middle.length() - 1)));
    }
}
