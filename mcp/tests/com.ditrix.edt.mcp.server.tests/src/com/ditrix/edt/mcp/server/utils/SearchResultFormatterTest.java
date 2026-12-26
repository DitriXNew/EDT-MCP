/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/**
 * Tests for {@link SearchResultFormatter}: every file named by its {@link SearchHit} in every mode,
 * the one-column template rendering and its fail-closed empty result, and that
 * {@link SearchResultFormatter#forCode()} keeps the plain sentinel. The
 * byte-for-byte {@code search_in_code} contract itself is pinned through the tool, in
 * {@code SearchInCodeRenderingPinTest}.
 */
public class SearchResultFormatterTest
{
    @Test
    public void outsideProjectEntriesAreNamedUpToTheCapThenCounted()
    {
        assertEquals("`CommonModules/A`, `CommonModules/B`", //$NON-NLS-1$
            SearchResultFormatter.namedWithRest(java.util.List.of("CommonModules/A", "CommonModules/B"), 2)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("`CommonModules/A` and 6 more", //$NON-NLS-1$
            SearchResultFormatter.namedWithRest(java.util.List.of("CommonModules/A"), 7)); //$NON-NLS-1$
    }

    private static final String ALPHA = "CommonModules/Alpha/Module.bsl"; //$NON-NLS-1$
    private static final String BETA = "CommonModules/Beta/Module.bsl"; //$NON-NLS-1$
    private static final String ALPHA_HIT = "CommonModule.Alpha Module"; //$NON-NLS-1$
    private static final String BETA_HIT = "CommonModule.Beta Module"; //$NON-NLS-1$

    private static SearchResultFormatter templates()
    {
        return SearchResultFormatter.forTemplates("xml"); //$NON-NLS-1$
    }

    private SearchFixtureProject fixture;

    @Before
    public void setUp() throws CoreException
    {
        fixture = SearchFixtureProject.create();
        fixture.file("src/" + ALPHA, "x\nNeedle one\ny\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/" + BETA, "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @After
    public void tearDown() throws CoreException
    {
        Thread.interrupted();
        fixture.close();
    }

    private ResourceTextSearch scan(String query, boolean details, ResourceTextSearch.LineReader reader)
        throws CoreException
    {
        Pattern pattern = Pattern.compile(Pattern.quote(query),
            Pattern.UNICODE_CHARACTER_CLASS | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        ResourceTextSearch search = new ResourceTextSearch(pattern, ".bsl", null, null, //$NON-NLS-1$
            new ResourceTextSearch.Details(100, 1, details), reader);
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$
        return search;
    }

    private ResourceTextSearch scan(String query, boolean details) throws CoreException
    {
        return scan(query, details, BslModuleText::readFileLines);
    }

    /** Beta cannot be read. */
    private ResourceTextSearch scanWithBetaUnreadable(String query, boolean details) throws CoreException
    {
        return scan(query, details, file -> {
            if (file.getProjectRelativePath().toString().endsWith(BETA))
            {
                throw new IllegalStateException("unreadable for the test"); //$NON-NLS-1$
            }
            return BslModuleText.readFileLines(file);
        });
    }

    @Test
    public void testEveryFileIsNamedByItsHitAndTheFenceIsTheGivenLanguage() throws CoreException
    {
        String text = templates()
            .format(SearchResultFormatter.MODE_FULL, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Results for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 2 matching lines in 2 files\n\n" //$NON-NLS-1$
            + "### " + ALPHA_HIT + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "**Line 2:**\n```xml\n1: x\n2: Needle one\n3: y\n```\n\n" //$NON-NLS-1$
            + "### " + BETA_HIT + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "**Line 1:**\n```xml\n1: needle\n```\n\n", text); //$NON-NLS-1$
    }

    @Test
    public void testTheFilesTableNamesEachFileInOneColumnForTemplatesAndByThePairForCode() throws CoreException
    {
        String text = templates()
            .format(SearchResultFormatter.MODE_FILES, "needle", scan("needle", false), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Files for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total matching lines:** 2 in **2** files\n\n" //$NON-NLS-1$
            + MarkdownUtils.tableHeader("fqn", "Matching lines") //$NON-NLS-1$ //$NON-NLS-2$
            + MarkdownUtils.tableRow(ALPHA_HIT, "1") //$NON-NLS-1$
            + MarkdownUtils.tableRow(BETA_HIT, "1"), text); //$NON-NLS-1$

        String code = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_FILES, "needle", scan("needle", false), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(code, code.endsWith(MarkdownUtils.tableHeader("fqn", "moduleType", "Matching lines") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + MarkdownUtils.tableRow("CommonModule.Alpha", "Module", "1") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + MarkdownUtils.tableRow("CommonModule.Beta", "Module", "1"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** A module file the walk meets but the disk does not hold, so its Name can exceed any path limit. */
    private static IFile module(String name)
    {
        IFile file = Mockito.mock(IFile.class);
        Mockito.when(file.getType()).thenReturn(IResource.FILE);
        Mockito.when(file.getName()).thenReturn("Module.bsl"); //$NON-NLS-1$
        Mockito.when(file.getProjectRelativePath())
            .thenReturn(new org.eclipse.core.runtime.Path("src/CommonModules/" + name + "/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        return file;
    }

    @Test
    public void testFilePageFitsWholeRowsBeforeAdvancingTheOffset() throws CoreException
    {
        String alpha = "A" + "x".repeat(60_000); //$NON-NLS-1$ //$NON-NLS-2$
        String beta = "B" + "x".repeat(60_000); //$NON-NLS-1$ //$NON-NLS-2$
        SearchResultFormatter formatter = templates();
        // Visit in reverse path order so this checks a stable page independent of resource walk order.
        ResourceTextSearch search = new ResourceTextSearch(Pattern.compile("needle", Pattern.CASE_INSENSITIVE), //$NON-NLS-1$
            ".bsl", null, null, new ResourceTextSearch.Details(2, 0, false), //$NON-NLS-1$
            file -> java.util.List.of("needle")); //$NON-NLS-1$
        search.visit(module(beta));
        search.visit(module(alpha));
        search.finish();
        String first = formatter.format(SearchResultFormatter.MODE_FILES, "needle", search, 2, 0); //$NON-NLS-1$
        String tail = formatter.format(SearchResultFormatter.MODE_FILES, "needle", search, 2, 1); //$NON-NLS-1$
        assertTrue(first.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue(tail.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue(first.substring(0, 160), first.contains("(showing 1-1 of 2; next page: offset=1)")); //$NON-NLS-1$
        assertTrue(tail.substring(0, 160), tail.contains("(showing 2-2 of 2)")); //$NON-NLS-1$
        assertTrue(first.endsWith(MarkdownUtils.tableRow("CommonModule." + alpha + " Module", "1"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(tail.endsWith(MarkdownUtils.tableRow("CommonModule." + beta + " Module", "1"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(tail.contains("next page")); //$NON-NLS-1$
    }

    @Test
    public void testLargeDetailsGiveSearchSpecificTruncationAdvice() throws CoreException
    {
        String line = "needle".repeat(OutputSizeGuard.MAX_CONTENT_CHARS / 5); //$NON-NLS-1$
        ResourceTextSearch search = scan("needle", true, file -> java.util.List.of(line)); //$NON-NLS-1$
        String code = SearchResultFormatter.forCode().format(SearchResultFormatter.MODE_LINES, "needle", search, 100, 0); //$NON-NLS-1$
        String dcs = templates()
            .format(SearchResultFormatter.MODE_FULL, "needle", search, 100, 0); //$NON-NLS-1$
        assertEquals(OutputSizeGuard.MAX_CONTENT_CHARS, dcs.length());
        assertTrue(dcs.contains("[OUTPUT TRUNCATED]"));
        assertTrue(dcs.contains("'outputMode=count'"));
        assertTrue(dcs.contains("'objects' or 'objectFqns'"));
        assertFalse(dcs.contains("'offset'"));
        assertTrue(code, code.contains("exceeds the output budget. No match was shown at offset=0."));
        assertTrue(code.contains("'outputMode=count'"));
        assertTrue(code.contains("'objects', 'objectFqns', 'moduleTypes' or 'metadataType'"));
        assertFalse(code.contains("[OUTPUT TRUNCATED]"));
        assertFalse(code.contains("showing "));
        assertFalse(code.contains("next page"));
        assertFalse(dcs.contains("'metadataType'")); //$NON-NLS-1$
    }

    @Test
    public void testTheCountModeIsTheSameForCodeAndTemplates() throws CoreException
    {
        ResourceTextSearch search = scanWithBetaUnreadable("needle", false); //$NON-NLS-1$

        assertEquals(SearchResultFormatter.forCode().format(SearchResultFormatter.MODE_COUNT, "needle", search, 100, 0), //$NON-NLS-1$
            templates()
                .format(SearchResultFormatter.MODE_COUNT, "needle", search, 100, 0)); //$NON-NLS-1$
    }

    @Test
    public void testAnIncompleteEmptyScanNeverClaimsNoMatchesWhenFailingClosed() throws CoreException
    {
        ResourceTextSearch search = scanWithBetaUnreadable("absent", true); //$NON-NLS-1$
        SearchResultFormatter dcs = templates();

        String full = dcs.format(SearchResultFormatter.MODE_FULL, "absent", search, 100, 0); //$NON-NLS-1$
        assertEquals("## Search Results for \"absent\"\n\n" //$NON-NLS-1$
            + "**Total:** 0 matching lines in 0 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n\n" //$NON-NLS-1$
            + "No matches in the files that were read, but the scan is INCOMPLETE (1 file(s) could not be read), " //$NON-NLS-1$
            + "so this is not proof that the text is absent - retry the search.\n", full); //$NON-NLS-1$

        String files = dcs.format(SearchResultFormatter.MODE_FILES, "absent", scanWithBetaUnreadable("absent", false), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(files, files.contains("the scan is INCOMPLETE (1 file(s) could not be read)")); //$NON-NLS-1$
        assertFalse(files, files.contains(SearchResultFormatter.NO_MATCHES));
    }

    @Test
    public void testAnInterruptedEmptyScanNamesTheInterruptionWhenFailingClosed() throws CoreException
    {
        Thread.currentThread().interrupt();
        ResourceTextSearch search;
        try
        {
            search = scan("needle", true); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }

        String full = templates()
            .format(SearchResultFormatter.MODE_FULL, "needle", search, 100, 0); //$NON-NLS-1$
        assertTrue(full, full.contains("**Warning:** Search was interrupted, results may be incomplete\n")); //$NON-NLS-1$
        assertTrue(full, full.contains("the scan is INCOMPLETE (the search was interrupted)")); //$NON-NLS-1$
        assertFalse(full, full.contains(SearchResultFormatter.NO_MATCHES));
    }

    @Test
    public void testACompleteEmptyScanPrintsTheSentinel() throws CoreException
    {
        String full = templates()
            .format(SearchResultFormatter.MODE_FULL, "absent", scan("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Results for \"absent\"\n\n**Total:** 0 matching lines in 0 files\n\n" //$NON-NLS-1$
            + SearchResultFormatter.NO_MATCHES, full);
    }

    @Test
    public void testTheCodeRenderingKeepsTheSentinelOnAnIncompleteScan() throws CoreException
    {
        // search_in_code's wire text is unchanged by the shared formatter: it never fails closed.
        String full = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_FULL, "absent", scanWithBetaUnreadable("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(full, full.endsWith("\n\n" + SearchResultFormatter.NO_MATCHES)); //$NON-NLS-1$
        assertFalse(full, full.contains("INCOMPLETE")); //$NON-NLS-1$
    }

    // ==================== lines mode ====================

    private ResourceTextSearch scanLines(String query, int limit, int contextLines) throws CoreException
    {
        Pattern pattern = Pattern.compile(Pattern.quote(query),
            Pattern.UNICODE_CHARACTER_CLASS | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        ResourceTextSearch search = new ResourceTextSearch(pattern, ".bsl", null, null, limit, contextLines, true); //$NON-NLS-1$
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$
        return search;
    }

    @Test
    public void testLinesModePrintsPathLineAndMatchedLineInOneFence() throws CoreException
    {
        String text = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 2 matching lines in 2 files\n\n" //$NON-NLS-1$
            + "```text\n" //$NON-NLS-1$
            + ALPHA_HIT + ":2: Needle one\n" //$NON-NLS-1$
            + BETA_HIT + ":1: needle\n" //$NON-NLS-1$
            + "```\n", text); //$NON-NLS-1$
    }

    @Test
    public void testLinesModeIgnoresTheContextWindow() throws CoreException
    {
        SearchResultFormatter code = SearchResultFormatter.forCode();
        String wide = code.format(SearchResultFormatter.MODE_LINES, "needle", scanLines("needle", 100, 5), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        String none = code.format(SearchResultFormatter.MODE_LINES, "needle", scanLines("needle", 100, 0), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(none, wide);
        assertFalse("no neighbouring line of the context window: " + wide, wide.contains(":1: x")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(wide, wide.contains("y\n")); //$NON-NLS-1$
        assertFalse(wide, wide.contains("**Line")); //$NON-NLS-1$
    }

    @Test
    public void testLinesModeKeepsTruncationNoticeAndWarnings() throws CoreException
    {
        String capped = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "needle", scanLines("needle", 1, 2), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 2 matching lines in 2 files (showing 1-1 of 2; next page: offset=1)\n\n" //$NON-NLS-1$
            + "```text\n" + ALPHA_HIT + ":2: Needle one\n```\n", capped); //$NON-NLS-1$ //$NON-NLS-2$

        String warned = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "needle", scanWithBetaUnreadable("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 1 matching lines in 1 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n\n" //$NON-NLS-1$
            + "```text\n" + ALPHA_HIT + ":2: Needle one\n```\n", warned); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testLinesModeEmptyResultUsesTheSentinelAndFailsClosedForTemplates() throws CoreException
    {
        String code = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "absent", scan("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"absent\"\n\n**Total:** 0 matching lines in 0 files\n\n" //$NON-NLS-1$
            + SearchResultFormatter.NO_MATCHES, code);

        String codeIncomplete = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "absent", scanWithBetaUnreadable("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(codeIncomplete, codeIncomplete.endsWith("\n\n" + SearchResultFormatter.NO_MATCHES)); //$NON-NLS-1$

        String dcs = templates()
            .format(SearchResultFormatter.MODE_LINES, "absent", scanWithBetaUnreadable("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"absent\"\n\n" //$NON-NLS-1$
            + "**Total:** 0 matching lines in 0 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n\n" //$NON-NLS-1$
            + "No matches in the files that were read, but the scan is INCOMPLETE (1 file(s) could not be read), " //$NON-NLS-1$
            + "so this is not proof that the text is absent - retry the search.\n", dcs); //$NON-NLS-1$
    }

    @Test
    public void testATemplateBodyIsNamedByItsFqn() throws CoreException
    {
        fixture.file("src/Reports/Stock/Templates/Main/Template.dcs", "<needle/>\n"); //$NON-NLS-1$ //$NON-NLS-2$
        Pattern pattern = Pattern.compile("needle"); //$NON-NLS-1$
        ResourceTextSearch search = new ResourceTextSearch(pattern, ".dcs", null, null, 100, 0, true); //$NON-NLS-1$
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$
        String text = templates().format(SearchResultFormatter.MODE_LINES, "needle", search, 100, 0); //$NON-NLS-1$
        assertTrue(text, text.contains("```text\nReport.Stock.Template.Main:1: <needle/>\n```\n")); //$NON-NLS-1$
    }

    @Test
    public void testLinesModeLengthensTheFenceWhenALineCarriesBackticks() throws CoreException
    {
        fixture.file("src/CommonModules/Gamma/Module.bsl", "x = \"````needle\";\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String text = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(text, text.contains("\n\n`````text\n")); //$NON-NLS-1$
        assertTrue(text, text.contains("CommonModule.Gamma Module:1: x = \"````needle\";\n")); //$NON-NLS-1$
        assertTrue(text, text.endsWith("\n`````\n")); //$NON-NLS-1$
    }

    @Test
    public void testFullModeIsUnchangedByALinesCapableFormatter() throws CoreException
    {
        // The byte-exact full rendering, with backticks in a line: full mode keeps its plain fence.
        fixture.file("src/CommonModules/Gamma/Module.bsl", "```needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String text = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_FULL, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains("### CommonModule.Gamma Module\n\n**Line 1:**\n```bsl\n1: ```needle\n```\n\n")); //$NON-NLS-1$
    }

    @Test
    public void testAnIncompleteScanWithMatchesShowsTheMatchesAndTheWarning() throws CoreException
    {
        String full = templates()
            .format(SearchResultFormatter.MODE_FULL, "needle", scanWithBetaUnreadable("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(full, full.contains("**Total:** 1 matching lines in 1 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n")); //$NON-NLS-1$
        assertTrue(full, full.contains("### " + ALPHA_HIT)); //$NON-NLS-1$
        assertFalse(full, full.contains("INCOMPLETE")); //$NON-NLS-1$
    }
}
