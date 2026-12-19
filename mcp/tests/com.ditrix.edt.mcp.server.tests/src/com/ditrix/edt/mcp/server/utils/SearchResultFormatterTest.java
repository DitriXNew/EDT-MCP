/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/**
 * Tests for {@link SearchResultFormatter}: what a per-file address and the fail-closed empty result
 * add to the shared rendering, and that {@link SearchResultFormatter#forCode()} adds neither. The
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
    private static final UnaryOperator<String> ADDRESS = path -> ALPHA.equals(path) ? "Addr.Alpha" : null; //$NON-NLS-1$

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
        ResourceTextSearch search = new ResourceTextSearch(pattern, ".bsl", null, null, 100, 1, details, reader); //$NON-NLS-1$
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
    public void testTheAddressIsPrintedUnderItsFileHeadingAndTheFenceIsTheGivenLanguage() throws CoreException
    {
        String text = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_FULL, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Results for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 2 matching lines in 2 files\n\n" //$NON-NLS-1$
            + "### CommonModules/Alpha/Module.bsl\n\n" //$NON-NLS-1$
            + "**Template:** `Addr.Alpha`\n\n" //$NON-NLS-1$
            + "**Line 2:**\n```xml\n1: x\n2: Needle one\n3: y\n```\n\n" //$NON-NLS-1$
            + "### CommonModules/Beta/Module.bsl\n\n" //$NON-NLS-1$
            + "**Line 1:**\n```xml\n1: needle\n```\n\n", text); //$NON-NLS-1$
    }

    @Test
    public void testTheFilesTableGainsAnAddressColumnWithADashForAFileWithoutOne() throws CoreException
    {
        String text = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_FILES, "needle", scan("needle", false), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Files for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total matching lines:** 2 in **2** files\n\n" //$NON-NLS-1$
            + MarkdownUtils.tableHeader("File", "Template", "Matching lines") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + MarkdownUtils.tableRow(ALPHA, "Addr.Alpha", "1") //$NON-NLS-1$ //$NON-NLS-2$
            + MarkdownUtils.tableRow(BETA, "-", "1"), text); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFilePageFitsWholeRowsBeforeAdvancingTheOffset() throws CoreException
    {
        String longAddress = "address".repeat(8_000); //$NON-NLS-1$
        SearchResultFormatter formatter = SearchResultFormatter.withAddress("xml", "Template", path -> longAddress); //$NON-NLS-1$ //$NON-NLS-2$
        // Visit in reverse path order so this checks a stable page independent of resource walk order.
        ResourceTextSearch search = new ResourceTextSearch(Pattern.compile("needle", Pattern.CASE_INSENSITIVE), //$NON-NLS-1$
            ".bsl", null, null, 2, 0, false); //$NON-NLS-1$
        search.visit(fixture.project().findMember("src/" + BETA)); //$NON-NLS-1$
        search.visit(fixture.project().findMember("src/" + ALPHA)); //$NON-NLS-1$
        search.finish();
        String first = formatter.format(SearchResultFormatter.MODE_FILES, "needle", search, 2, 0); //$NON-NLS-1$
        String tail = formatter.format(SearchResultFormatter.MODE_FILES, "needle", search, 2, 1); //$NON-NLS-1$
        assertTrue(first.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue(tail.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue(first.substring(0, 160), first.contains("(showing 1-1 of 2; next page: offset=1)")); //$NON-NLS-1$
        assertTrue(tail.substring(0, 160), tail.contains("(showing 2-2 of 2)")); //$NON-NLS-1$
        assertTrue(first.endsWith(MarkdownUtils.tableRow(ALPHA, longAddress, "1"))); //$NON-NLS-1$
        assertTrue(tail.endsWith(MarkdownUtils.tableRow(BETA, longAddress, "1"))); //$NON-NLS-1$
        assertFalse(tail.contains("next page")); //$NON-NLS-1$
    }

    @Test
    public void testLargeDetailsGiveSearchSpecificTruncationAdvice() throws CoreException
    {
        String line = "needle".repeat(OutputSizeGuard.MAX_CONTENT_CHARS / 5); //$NON-NLS-1$
        ResourceTextSearch search = scan("needle", true, file -> java.util.List.of(line)); //$NON-NLS-1$
        String code = SearchResultFormatter.forCode().format(SearchResultFormatter.MODE_LINES, "needle", search, 100, 0); //$NON-NLS-1$
        String dcs = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_FULL, "needle", search, 100, 0); //$NON-NLS-1$
        for (String page : java.util.List.of(code, dcs))
        {
            assertEquals(OutputSizeGuard.MAX_CONTENT_CHARS, page.length());
            assertTrue(page.contains("[OUTPUT TRUNCATED]")); //$NON-NLS-1$
            assertTrue(page.contains("'outputMode=count'")); //$NON-NLS-1$
            assertTrue(page.contains("'fileMask'")); //$NON-NLS-1$
            assertFalse(page.contains("'offset'")); //$NON-NLS-1$
        }
        assertTrue(code.contains("'metadataType'")); //$NON-NLS-1$
        assertFalse(dcs.contains("'metadataType'")); //$NON-NLS-1$
    }

    @Test
    public void testTheCountModeIsTheSameWithOrWithoutAnAddress() throws CoreException
    {
        ResourceTextSearch search = scanWithBetaUnreadable("needle", false); //$NON-NLS-1$

        assertEquals(SearchResultFormatter.forCode().format(SearchResultFormatter.MODE_COUNT, "needle", search, 100, 0), //$NON-NLS-1$
            SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
                .format(SearchResultFormatter.MODE_COUNT, "needle", search, 100, 0)); //$NON-NLS-1$
    }

    @Test
    public void testAnIncompleteEmptyScanNeverClaimsNoMatchesWhenFailingClosed() throws CoreException
    {
        ResourceTextSearch search = scanWithBetaUnreadable("absent", true); //$NON-NLS-1$
        SearchResultFormatter dcs = SearchResultFormatter.withAddress("xml", "Template", ADDRESS); //$NON-NLS-1$ //$NON-NLS-2$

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

        String full = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_FULL, "needle", search, 100, 0); //$NON-NLS-1$
        assertTrue(full, full.contains("**Warning:** Search was interrupted, results may be incomplete\n")); //$NON-NLS-1$
        assertTrue(full, full.contains("the scan is INCOMPLETE (the search was interrupted)")); //$NON-NLS-1$
        assertFalse(full, full.contains(SearchResultFormatter.NO_MATCHES));
    }

    @Test
    public void testACompleteEmptyScanPrintsTheSentinel() throws CoreException
    {
        String full = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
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
            + ALPHA + ":2: Needle one\n" //$NON-NLS-1$
            + BETA + ":1: needle\n" //$NON-NLS-1$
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
            + "**Total:** 2 matching lines in 2 files (showing 1 of 2)\n\n" //$NON-NLS-1$
            + "```text\n" + ALPHA + ":2: Needle one\n```\n", capped); //$NON-NLS-1$ //$NON-NLS-2$

        String warned = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "needle", scanWithBetaUnreadable("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 1 matching lines in 1 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n\n" //$NON-NLS-1$
            + "```text\n" + ALPHA + ":2: Needle one\n```\n", warned); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testLinesModeEmptyResultUsesTheSentinelAndFailsClosedWithAnAddressFormatter() throws CoreException
    {
        String code = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "absent", scan("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"absent\"\n\n**Total:** 0 matching lines in 0 files\n\n" //$NON-NLS-1$
            + SearchResultFormatter.NO_MATCHES, code);

        String codeIncomplete = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "absent", scanWithBetaUnreadable("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(codeIncomplete, codeIncomplete.endsWith("\n\n" + SearchResultFormatter.NO_MATCHES)); //$NON-NLS-1$

        String dcs = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_LINES, "absent", scanWithBetaUnreadable("absent", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"absent\"\n\n" //$NON-NLS-1$
            + "**Total:** 0 matching lines in 0 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n\n" //$NON-NLS-1$
            + "No matches in the files that were read, but the scan is INCOMPLETE (1 file(s) could not be read), " //$NON-NLS-1$
            + "so this is not proof that the text is absent - retry the search.\n", dcs); //$NON-NLS-1$
    }

    @Test
    public void testLinesModeWithAddressPrintsItAfterThePath() throws CoreException
    {
        String text = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_LINES, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("## Search Lines for \"needle\"\n\n" //$NON-NLS-1$
            + "**Total:** 2 matching lines in 2 files\n\n" //$NON-NLS-1$
            + "```text\n" //$NON-NLS-1$
            + ALPHA + " [Template: Addr.Alpha]:2: Needle one\n" //$NON-NLS-1$
            + BETA + ":1: needle\n" //$NON-NLS-1$
            + "```\n", text); //$NON-NLS-1$
    }

    @Test
    public void testLinesModeLengthensTheFenceWhenALineCarriesBackticks() throws CoreException
    {
        fixture.file("src/CommonModules/Gamma/Module.bsl", "x = \"````needle\";\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String text = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_LINES, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(text, text.contains("\n\n`````text\n")); //$NON-NLS-1$
        assertTrue(text, text.contains("CommonModules/Gamma/Module.bsl:1: x = \"````needle\";\n")); //$NON-NLS-1$
        assertTrue(text, text.endsWith("\n`````\n")); //$NON-NLS-1$
    }

    @Test
    public void testFullModeIsUnchangedByALinesCapableFormatter() throws CoreException
    {
        // The byte-exact full rendering, with backticks in a line: full mode keeps its plain fence.
        fixture.file("src/CommonModules/Gamma/Module.bsl", "```needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String text = SearchResultFormatter.forCode()
            .format(SearchResultFormatter.MODE_FULL, "needle", scan("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains("### CommonModules/Gamma/Module.bsl\n\n**Line 1:**\n```bsl\n1: ```needle\n```\n\n")); //$NON-NLS-1$
    }

    @Test
    public void testAnIncompleteScanWithMatchesShowsTheMatchesAndTheWarning() throws CoreException
    {
        String full = SearchResultFormatter.withAddress("xml", "Template", ADDRESS) //$NON-NLS-1$ //$NON-NLS-2$
            .format(SearchResultFormatter.MODE_FULL, "needle", scanWithBetaUnreadable("needle", true), 100, 0); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(full, full.contains("**Total:** 1 matching lines in 1 files\n" //$NON-NLS-1$
            + "**Warning:** 1 file(s) could not be read (check EDT Error Log)\n")); //$NON-NLS-1$
        assertTrue(full, full.contains("### CommonModules/Alpha/Module.bsl")); //$NON-NLS-1$
        assertFalse(full, full.contains("INCOMPLETE")); //$NON-NLS-1$
    }
}
