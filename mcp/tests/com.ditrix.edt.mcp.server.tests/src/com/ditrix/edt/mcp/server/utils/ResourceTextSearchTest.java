/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests for {@link ResourceTextSearch}, the one line scanner behind {@code search_in_code} and
 * {@code search_in_dcs}, on a real workspace project (the walk is a resource visitor) and with the
 * line-reader seam where a test needs an unreadable file.
 */
public class ResourceTextSearchTest
{
    private SearchFixtureProject fixture;

    @Before
    public void setUp() throws CoreException
    {
        fixture = SearchFixtureProject.create();
        fixture.file("src/CommonModules/Alpha/Module.bsl", "first\nNEEDLE in bsl\nthe end\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/Reports/Stock/Templates/Main/Template.dcs", //$NON-NLS-1$
            "<a>\n<query>SELECT NEEDLE</query>\n</a>\n"); //$NON-NLS-1$
        fixture.file("src/Reports/Stock/Templates/Main/Settings.dcss", "NEEDLE in dcss\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/CommonTemplates/Analytics/Template.dcs", "needle\nneedle needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @After
    public void tearDown() throws CoreException
    {
        Thread.interrupted();
        fixture.close();
    }

    private ResourceTextSearch scan(Pattern pattern, String extension, String fileMask, String folderPrefix,
        int limit, int contextLines, boolean details, ResourceTextSearch.LineReader reader) throws CoreException
    {
        ResourceTextSearch search = reader == null
            ? new ResourceTextSearch(pattern, extension, fileMask, folderPrefix, limit, contextLines, details)
            : new ResourceTextSearch(pattern, extension, fileMask, folderPrefix, limit, contextLines, details,
                reader);
        fixture.project().findMember("src").accept(search); //$NON-NLS-1$
        return search;
    }

    private static Pattern literal(String text, boolean caseSensitive)
    {
        int flags = Pattern.UNICODE_CHARACTER_CLASS;
        if (!caseSensitive)
        {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        return Pattern.compile(Pattern.quote(text), flags);
    }

    /** A module the walk can visit without a workspace file behind it. */
    private static IFile bslFile(int index)
    {
        IFile file = mock(IFile.class);
        when(file.getType()).thenReturn(IResource.FILE);
        when(file.getName()).thenReturn("Module.bsl"); //$NON-NLS-1$
        when(file.getProjectRelativePath())
            .thenReturn(new Path(String.format("src/CommonModules/M%04d/Module.bsl", index))); //$NON-NLS-1$
        return file;
    }

    /** Each detailed match as one comparable string, by display path. */
    private static Map<String, List<String>> details(ResourceTextSearch search)
    {
        Map<String, List<String>> out = new LinkedHashMap<>();
        search.getMatchesByFile().forEach((path, matches) -> out.put(path, matches.stream()
            .map(match -> match.getLineNumber() + "|" + match.getLineText() + "|" + match.getContextLines()) //$NON-NLS-1$ //$NON-NLS-2$
            .toList()));
        return out;
    }

    @Test
    public void testTheDcsScanSeesOnlyDcsFiles() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("only the two .dcs files - not the .bsl module and not the .dcss settings", //$NON-NLS-1$
            Arrays.asList("CommonTemplates/Analytics/Template.dcs", "Reports/Stock/Templates/Main/Template.dcs"), //$NON-NLS-1$ //$NON-NLS-2$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(3, search.getTotalMatches());
        assertTrue(search.isComplete());
    }

    @Test
    public void testTheBslScanSeesOnlyBslFiles() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".bsl", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(Arrays.asList("CommonModules/Alpha/Module.bsl"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(1, search.getTotalMatches());
    }

    @Test
    public void testDisplayPathsAndTheFileMaskDropTheSrcPrefix() throws CoreException
    {
        ResourceTextSearch masked = scan(literal("needle", false), ".dcs", "reports/STOCK", null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the mask is a case-insensitive substring of the path without src/", //$NON-NLS-1$
            Arrays.asList("Reports/Stock/Templates/Main/Template.dcs"), //$NON-NLS-1$
            List.copyOf(masked.getMatchCountByFile().keySet()));

        ResourceTextSearch withSrc = scan(literal("needle", false), ".dcs", "src/Reports", null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the mask never sees the src/ prefix", 0, withSrc.getTotalMatchedFiles()); //$NON-NLS-1$
    }

    @Test
    public void testTheFolderPrefixScopesTheWalk() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, "CommonTemplates/", 100, 0, true, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null);

        assertEquals(Arrays.asList("CommonTemplates/Analytics/Template.dcs"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
    }

    @Test
    public void testCaseSensitivityDecidesTheMatch() throws CoreException
    {
        assertEquals(1, scan(literal("NEEDLE", true), ".dcs", null, null, 100, 0, true, null).getTotalMatches()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, scan(literal("NEEDLE", false), ".dcs", null, null, 100, 0, true, null).getTotalMatches()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testALiteralSearchSplitsOnlyTheFilesThatContainTheLiteral() throws CoreException
    {
        fixture.file("src/CommonModules/Beta/Module.bsl", "nothing to find\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/CommonModules/Gamma/Module.bsl", "x\nNeedle\n\u0418\u0433\u043B\u0430\n"); //$NON-NLS-1$ //$NON-NLS-2$
        Object[][] probes = { { "needle", false, 2 }, { "NEEDLE", true, 1 }, //$NON-NLS-1$ //$NON-NLS-2$
            { "\u0438\u0433\u043B\u0430", false, 1 } }; //$NON-NLS-1$
        for (Object[] probe : probes)
        {
            Pattern pattern = literal((String)probe[0], (Boolean)probe[1]);
            AtomicInteger split = new AtomicInteger();
            ResourceTextSearch.TextReader reader = new ResourceTextSearch.TextReader()
            {
                @Override
                public String read(IFile file) throws Exception
                {
                    return BslModuleUtils.readFileText(file);
                }

                @Override
                public List<String> lines(String text)
                {
                    split.incrementAndGet();
                    return ResourceTextSearch.TextReader.super.lines(text);
                }
            };
            ResourceTextSearch checked = ResourceTextSearch.withTextReader(pattern, ".bsl", null, null, 100, 1, true, //$NON-NLS-1$
                reader);
            fixture.project().findMember("src").accept(checked); //$NON-NLS-1$
            ResourceTextSearch lineByLine = scan(pattern, ".bsl", null, null, 100, 1, true, //$NON-NLS-1$
                BslModuleUtils::readFileLines);

            assertEquals(lineByLine.getMatchCountByFile(), checked.getMatchCountByFile());
            assertEquals(probe[0] + ": only the files holding the literal are split", probe[2], split.get()); //$NON-NLS-1$
            assertEquals(details(lineByLine), details(checked));
            assertEquals(probe[2], checked.getTotalMatchedFiles());
            assertTrue(checked.isComplete());
        }
    }

    @Test
    public void testARegexKeepsTheLineScanWhereAWholeFileCheckWouldMissItsMatch() throws CoreException
    {
        fixture.file("src/CommonModules/Gamma/Module.bsl", "x\nNeedle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // Without MULTILINE, ^ matches only at the start of a whole text but at the start of every line.
        Pattern anchored = Pattern.compile("^Needle", Pattern.UNICODE_CHARACTER_CLASS); //$NON-NLS-1$
        ResourceTextSearch.TextReader reader = BslModuleUtils::readFileText;
        ResourceTextSearch checked = ResourceTextSearch.withTextReader(anchored, ".bsl", null, null, 100, 0, true, //$NON-NLS-1$
            reader);
        fixture.project().findMember("src").accept(checked); //$NON-NLS-1$
        ResourceTextSearch lineByLine = scan(anchored, ".bsl", null, null, 100, 0, true, //$NON-NLS-1$
            BslModuleUtils::readFileLines);

        assertEquals(Integer.valueOf(1), checked.getMatchCountByFile().get("CommonModules/Gamma/Module.bsl")); //$NON-NLS-1$
        assertEquals(lineByLine.getMatchCountByFile(), checked.getMatchCountByFile());
    }

    @Test
    public void testARegexMatchesWhatTheLiteralDoesNot() throws CoreException
    {
        Pattern regex = Pattern.compile("SELECT\\s+N\\w+", Pattern.UNICODE_CHARACTER_CLASS); //$NON-NLS-1$
        assertEquals(1, scan(regex, ".dcs", null, null, 100, 0, true, null).getTotalMatches()); //$NON-NLS-1$
        assertEquals(0, scan(literal("SELECT\\s+N\\w+", true), ".dcs", null, null, 100, 0, true, null) //$NON-NLS-1$ //$NON-NLS-2$
            .getTotalMatches());
    }

    @Test
    public void testALineWithTwoOccurrencesCountsOnce() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", true), ".dcs", "CommonTemplates", null, 100, 0, true, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null);

        assertEquals(Integer.valueOf(2), search.getMatchCountByFile().get("CommonTemplates/Analytics/Template.dcs")); //$NON-NLS-1$
    }

    @Test
    public void testTheContextWindowIsClippedAtBothEndsOfTheFile() throws CoreException
    {
        ResourceTextSearch search = scan(literal("e", false), ".bsl", null, null, 100, 5, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        List<ResourceTextSearch.Match> matches = search.getMatchesByFile().get("CommonModules/Alpha/Module.bsl"); //$NON-NLS-1$
        assertEquals("line 1 'first' has no 'e'; lines 2 and 3 do", 2, matches.size()); //$NON-NLS-1$
        List<String> window = Arrays.asList("1: first", "2: NEEDLE in bsl", "3: the end"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(2, matches.get(0).getLineNumber());
        assertEquals(window, matches.get(0).getContextLines());
        assertEquals(3, matches.get(1).getLineNumber());
        assertEquals("the window stops at the last line, it does not run past it", window, //$NON-NLS-1$
            matches.get(1).getContextLines());
    }

    @Test
    public void testMatchExposesTheMatchedLineText() throws CoreException
    {
        // A tab, a "<number>: " look-alike and a colon in the text: the line is kept as read,
        // never cut back out of the numbered context.
        fixture.file("src/CommonModules/Gamma/Module.bsl", "a\n\t7: x: NEEDLE ok \nb\n"); //$NON-NLS-1$ //$NON-NLS-2$
        ResourceTextSearch search = scan(literal("needle", false), ".bsl", "Gamma", null, 100, 1, true, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        ResourceTextSearch.Match match = search.getMatchesByFile().get("CommonModules/Gamma/Module.bsl").get(0); //$NON-NLS-1$
        assertEquals(2, match.getLineNumber());
        assertEquals("\t7: x: NEEDLE ok ", match.getLineText()); //$NON-NLS-1$
        assertEquals(Arrays.asList("1: a", "2: \t7: x: NEEDLE ok ", "3: b"), match.getContextLines()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testTheMatchedLineTextIsTheSourceLineNotTheMatchingTransform() throws CoreException
    {
        ResourceTextSearch search = new ResourceTextSearch(literal("SELECT NEEDLE", false), ".dcs", "Stock", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            100, 0, true, BslModuleUtils::readFileLines, line -> line.replace("<query>", "")); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.project().findMember("src").accept(search); //$NON-NLS-1$

        ResourceTextSearch.Match match = search.getMatchesByFile().get("Reports/Stock/Templates/Main/Template.dcs").get(0); //$NON-NLS-1$
        assertEquals("<query>SELECT NEEDLE</query>", match.getLineText()); //$NON-NLS-1$
    }

    @Test
    public void testTheLimitCapsDetailsButNeverTheCounts() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 1, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("every matched line is counted past the limit", 3, search.getTotalMatches()); //$NON-NLS-1$
        assertEquals(2, search.getTotalMatchedFiles());
        assertEquals(1, search.getShownMatches());
        int detailed = search.getMatchesByFile().values().stream().mapToInt(List::size).sum();
        assertEquals(1, detailed);
        assertEquals(Integer.valueOf(1), search.getMatchCountByFile().get("Reports/Stock/Templates/Main/Template.dcs")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(2), search.getMatchCountByFile().get("CommonTemplates/Analytics/Template.dcs")); //$NON-NLS-1$
    }

    @Test
    public void testWithoutDetailsOnlyTheCountsAreKept() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 100, 2, false, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(search.getMatchesByFile().isEmpty());
        assertEquals(0, search.getShownMatches());
        assertEquals(3, search.getTotalMatches());
        assertEquals(2, search.getMatchCountByFile().size());
    }

    @Test
    public void testAnUnreadableFileIsSkippedCountedAndMakesTheScanIncomplete() throws CoreException
    {
        ResourceTextSearch.LineReader reader = file -> {
            if (file.getProjectRelativePath().toString().startsWith("src/CommonTemplates/")) //$NON-NLS-1$
            {
                throw new IllegalStateException("unreadable for the test"); //$NON-NLS-1$
            }
            return BslModuleUtils.readFileLines(file);
        };
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 100, 0, true, reader); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(1, search.getSkippedFiles());
        assertFalse(search.isComplete());
        assertFalse(search.wasInterrupted());
        Map<String, Integer> counts = search.getMatchCountByFile();
        assertEquals("the other file is still scanned", //$NON-NLS-1$
            Arrays.asList("Reports/Stock/Templates/Main/Template.dcs"), List.copyOf(counts.keySet())); //$NON-NLS-1$
    }

    @Test
    public void testAReaderThatReturnsNoLinesPassesOverTheFileUncounted() throws CoreException
    {
        ResourceTextSearch.LineReader reader = file -> file.getProjectRelativePath().toString()
            .startsWith("src/CommonTemplates/") ? null : BslModuleUtils.readFileLines(file); //$NON-NLS-1$
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 100, 0, true, reader); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(0, search.getSkippedFiles());
        assertTrue(search.isComplete());
        assertEquals(Arrays.asList("Reports/Stock/Templates/Main/Template.dcs"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
    }

    @Test
    public void testAnInterruptedThreadStopsTheWalkAndMakesTheScanIncomplete() throws CoreException
    {
        Thread.currentThread().interrupt();
        ResourceTextSearch search;
        try
        {
            search = scan(literal("needle", false), ".dcs", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            Thread.interrupted();
        }

        assertTrue(search.wasInterrupted());
        assertFalse(search.isComplete());
        assertEquals("the walk stops before reading any file", 0, search.getTotalMatches()); //$NON-NLS-1$
        assertEquals(0, search.getSkippedFiles());
    }

    @Test
    public void testAnInterruptWhileReadingKeepsTheFilesAlreadyMerged() throws CoreException
    {
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(literal("needle", false), null, null, //$NON-NLS-1$
            1000, 0, true, path -> true);
        for (int i = 0; i < 2 * InOrderPool.BATCH; i++)
        {
            IFile file = bslFile(i);
            if (i == InOrderPool.BATCH - 1)
            {
                // The last file of the first batch is a template: it is read on the caller, after the
                // files before it were merged, and its read interrupts the caller.
                when(file.getName()).thenReturn("Template.txt"); //$NON-NLS-1$
                when(file.getProjectRelativePath()).thenReturn(new Path("src/CommonTemplates/Notes/Template.txt")); //$NON-NLS-1$
                when(file.getLocation()).thenAnswer(invocation -> {
                    Thread.currentThread().interrupt();
                    return null;
                });
            }
            else
            {
                when(file.getContents())
                    .thenAnswer(invocation -> new ByteArrayInputStream("NEEDLE\n".getBytes(StandardCharsets.UTF_8))); //$NON-NLS-1$
            }
            search.visit(file);
        }

        assertEquals("the first batch, merged before the interrupt, is kept", //$NON-NLS-1$
            InOrderPool.BATCH - 1, search.getTotalMatches());
        assertEquals(InOrderPool.BATCH - 1, search.getMatchCountByFile().size());
        assertTrue(search.wasInterrupted());
        assertFalse(search.isComplete());
    }

    @Test
    public void testFilesAreReadOnThePoolAndMergedInWalkOrder() throws CoreException
    {
        Map<String, Integer> expected = new java.util.HashMap<>();
        expected.put("CommonModules/Alpha/Module.bsl", 1); //$NON-NLS-1$
        for (int i = 0; i < 150; i++)
        {
            // A different count per file, so a result handed to the wrong file shows.
            String path = String.format("CommonModules/M%03d/Module.bsl", i); //$NON-NLS-1$
            fixture.file("src/" + path, "x\n" + "NEEDLE\n".repeat(i % 5 + 1)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            expected.put(path, i % 5 + 1);
        }
        List<String> walkOrder = new java.util.ArrayList<>();
        fixture.project().findMember("src").accept(resource -> { //$NON-NLS-1$
            if (resource.getName().endsWith(".bsl")) //$NON-NLS-1$
            {
                walkOrder.add(ResourceTextSearch.displayPath(resource));
            }
            return true;
        });
        Thread caller = Thread.currentThread();
        java.util.Set<String> readers = java.util.concurrent.ConcurrentHashMap.newKeySet();
        ResourceTextSearch.LineReader reader = file -> {
            readers.add(Thread.currentThread() == caller ? "caller" : Thread.currentThread().getName()); //$NON-NLS-1$
            return BslModuleUtils.readFileLines(file);
        };
        ResourceTextSearch search = scan(literal("needle", false), ".bsl", null, null, 5, 0, true, reader); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(walkOrder, List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(expected, search.getMatchCountByFile());
        List<String> detailed = new java.util.ArrayList<>();
        search.getMatchesByFile().forEach((path, matches) -> matches.forEach(match -> detailed.add(path)));
        List<String> firstFive = new java.util.ArrayList<>();
        for (String path : walkOrder)
        {
            for (int n = 0; n < expected.get(path) && firstFive.size() < 5; n++)
            {
                firstFive.add(path);
            }
        }
        assertEquals("details are the first matches of the walk", firstFive, detailed); //$NON-NLS-1$
        assertTrue(search.isComplete());
        assertEquals("every file is read on the pool, none on the caller", //$NON-NLS-1$
            java.util.Set.of("MCP-text-search"), readers); //$NON-NLS-1$
    }

    @Test
    public void testTheReadersStopBuildingDetailsOnceTheyAreFull() throws CoreException
    {
        // Batches past the first window are handed to the pool only after the first batch has merged.
        int late = 2 * InOrderPool.MAX_THREADS * InOrderPool.BATCH;
        int files = late + InOrderPool.BATCH;
        AtomicIntegerArray lineReads = new AtomicIntegerArray(files);
        List<String> lines = List.of("before", "NEEDLE", "after"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ResourceTextSearch.LineReader reader = file -> {
            int index = Integer.parseInt(file.getProjectRelativePath().segment(2).substring(1));
            return new AbstractList<String>()
            {
                @Override
                public String get(int i)
                {
                    lineReads.incrementAndGet(index);
                    return lines.get(i);
                }

                @Override
                public int size()
                {
                    return lines.size();
                }
            };
        };
        ResourceTextSearch search = new ResourceTextSearch(literal("needle", false), ".bsl", null, null, 1, 1, true, //$NON-NLS-1$ //$NON-NLS-2$
            reader);
        for (int i = 0; i < files; i++)
        {
            search.visit(bslFile(i));
        }

        assertEquals(files, search.getTotalMatches());
        assertEquals(1, search.getShownMatches());
        for (int i = late; i < files; i++)
        {
            assertEquals("file " + i + ": its lines are matched, no context is built", lines.size(), //$NON-NLS-1$ //$NON-NLS-2$
                lineReads.get(i));
        }
    }

    @Test
    public void testACompleteScanIsComplete() throws CoreException
    {
        ResourceTextSearch search = scan(literal("absent-text", false), ".dcs", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(search.isComplete());
        assertEquals(0, search.getTotalMatches());
    }

    @Test
    public void testFileMaskIgnoresCaseIndependentlyOfTheDefaultLocale() throws CoreException
    {
        // Turkish lower-cases 'I' to a dotless i: a default-locale comparison would drop this file.
        fixture.file("src/InformationRegisters/Prices/Templates/Main/Template.dcs", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        java.util.Locale previous = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR")); //$NON-NLS-1$
        try
        {
            ResourceTextSearch search = scan(literal("needle", false), ".dcs", "informationregisters", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                100, 0, true, null);
            assertEquals(1, search.getTotalMatchedFiles());
        }
        finally
        {
            java.util.Locale.setDefault(previous);
        }
    }
}
