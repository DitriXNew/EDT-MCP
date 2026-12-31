/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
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

    private ResourceTextSearch scan(Pattern pattern, String extension, String objects, String folderPrefix,
        int limit, int contextLines, boolean details, ResourceTextSearch.LineReader reader) throws CoreException
    {
        SearchScope scope = scope(objects);
        ResourceTextSearch search = reader == null
            ? new ResourceTextSearch(pattern, extension, scope, folderPrefix, limit, contextLines, details)
            : new ResourceTextSearch(pattern, extension, scope, folderPrefix,
                new ResourceTextSearch.Details(limit, contextLines, details),
                reader);
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$
        return search;
    }

    /** The loose {@code objects} scope of one entry, or no scope for {@code null}. */
    private static SearchScope scope(String objects)
    {
        return objects == null ? null
            : SearchScope.of(ObjectScopeFilter.variants(List.of(objects), false), false, java.util.Set.of());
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

    @Test
    public void testTheDcsScanSeesOnlyDcsFiles() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("only the two .dcs files - not the .bsl module and not the .dcss settings", //$NON-NLS-1$
            Arrays.asList("src/CommonTemplates/Analytics/Template.dcs", "src/Reports/Stock/Templates/Main/Template.dcs"), //$NON-NLS-1$ //$NON-NLS-2$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(3, search.getTotalMatches());
        assertTrue(search.isComplete());
    }

    @Test
    public void testTheBslScanSeesOnlyBslFiles() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".bsl", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(Arrays.asList("src/CommonModules/Alpha/Module.bsl"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(1, search.getTotalMatches());
    }

    @Test
    public void testKeysAreProjectRelativeAndTheScopeMatchesTheTemplateFqn() throws CoreException
    {
        ResourceTextSearch masked = scan(literal("needle", false), ".dcs", "report.STOCK", null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the scope is a case-insensitive substring of the template FQN", //$NON-NLS-1$
            Arrays.asList("src/Reports/Stock/Templates/Main/Template.dcs"), //$NON-NLS-1$
            List.copyOf(masked.getMatchCountByFile().keySet()));

        ResourceTextSearch byPath = scan(literal("needle", false), ".dcs", "Reports/Stock", null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the scope never sees a path", 0, byPath.getTotalMatchedFiles()); //$NON-NLS-1$
        assertTrue(byPath.scopeMatchedNoFile());
    }

    @Test
    public void testTheFolderPrefixScopesTheWalk() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, "CommonTemplates/", 100, 0, true, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null);

        assertEquals(Arrays.asList("src/CommonTemplates/Analytics/Template.dcs"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
    }

    @Test
    public void testTheFolderPrefixKeepsTheWalkOutOfOtherFamilies() throws CoreException
    {
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, "CommonTemplates/", 100, 0, true, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null);
        assertEquals("the report's template is not even met", 1, search.getFilesOfExtension()); //$NON-NLS-1$

        ResourceTextSearch scoped = scan(literal("needle", false), ".dcs", "Stock", "CommonTemplates/", 100, 0, true, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            null);
        assertEquals("a scope tells which files it rejected, so all of them are met", 2, scoped.getFilesOfExtension()); //$NON-NLS-1$
        assertFalse(scoped.scopeMatchedNoFile());
    }

    @Test
    public void testAModuleKnownNotToMatchIsNotRead() throws CoreException
    {
        fixture.file("src/CommonModules/Beta/Module.bsl", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> read = new ArrayList<>();
        ResourceTextSearch search = new ResourceTextSearch(literal("needle", false), ".bsl", null, null, //$NON-NLS-1$ //$NON-NLS-2$
            new ResourceTextSearch.Details(100, 0, true), file -> {
                synchronized (read)
                {
                    read.add(ResourceTextSearch.pathOf(file));
                }
                return BslModuleText.readFileLines(file);
            });
        search.scan(fixture.project().findMember("src"), //$NON-NLS-1$
            modules -> file -> file.getProjectRelativePath().toString().contains("Beta")); //$NON-NLS-1$

        assertEquals(List.of("src/CommonModules/Beta/Module.bsl"), read); //$NON-NLS-1$
        assertEquals(1, search.getTotalMatches());
        assertTrue(search.isComplete());
    }

    /** What picks the modules is told about those the scope keeps, not about every module of the project. */
    @Test
    public void testOnlyTheModulesInScopeAreOfferedForPicking() throws CoreException
    {
        fixture.file("src/CommonModules/Beta/Module.bsl", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> offered = new ArrayList<>();
        ResourceTextSearch search = new ResourceTextSearch(literal("needle", false), ".bsl", scope("Beta"), null, 100, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            0, true);
        search.scan(fixture.project().findMember("src"), modules -> { //$NON-NLS-1$
            modules.forEach(module -> offered.add(ResourceTextSearch.pathOf(module)));
            return file -> true;
        });

        assertEquals(List.of("src/CommonModules/Beta/Module.bsl"), offered); //$NON-NLS-1$
        assertEquals(1, search.getTotalMatches());
    }

    /** A cancel while the walk visits its last file asks nothing about the modules. */
    @Test
    public void testACancelDuringTheLastVisitAsksNothing() throws CoreException
    {
        fixture.file("src/Reports/Zeta/Templates/Notes/Template.txt", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(literal("needle", false), null, null, 100, 0, //$NON-NLS-1$
            true, path -> {
                Thread.currentThread().interrupt();
                return true;
            });
        search.scan(fixture.project().findMember("src"), modules -> { //$NON-NLS-1$
            throw new AssertionError("the modules were picked"); //$NON-NLS-1$
        });

        assertTrue(search.wasInterrupted());
    }

    /** A search cancelled while the modules were being picked reads none of them. */
    @Test
    public void testACancelWhileTheModulesArePickedReadsNothing() throws CoreException
    {
        List<String> read = new ArrayList<>();
        ResourceTextSearch search = new ResourceTextSearch(literal("needle", false), ".bsl", null, null, //$NON-NLS-1$ //$NON-NLS-2$
            new ResourceTextSearch.Details(100, 0, true), file -> {
                synchronized (read)
                {
                    read.add(ResourceTextSearch.pathOf(file));
                }
                return BslModuleText.readFileLines(file);
            });
        search.scan(fixture.project().findMember("src"), modules -> { //$NON-NLS-1$
            Thread.currentThread().interrupt();
            return file -> true;
        });

        assertEquals(List.of(), read);
        assertTrue(search.wasInterrupted());
    }

    @Test
    public void testCaseSensitivityDecidesTheMatch() throws CoreException
    {
        assertEquals(1, scan(literal("NEEDLE", true), ".dcs", null, null, 100, 0, true, null).getTotalMatches()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, scan(literal("NEEDLE", false), ".dcs", null, null, 100, 0, true, null).getTotalMatches()); //$NON-NLS-1$ //$NON-NLS-2$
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

        assertEquals(Integer.valueOf(2), search.getMatchCountByFile().get("src/CommonTemplates/Analytics/Template.dcs")); //$NON-NLS-1$
    }

    @Test
    public void testTheContextWindowIsClippedAtBothEndsOfTheFile() throws CoreException
    {
        ResourceTextSearch search = scan(literal("e", false), ".bsl", null, null, 100, 5, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        List<ResourceTextSearch.Match> matches = search.getMatchesByFile().get("src/CommonModules/Alpha/Module.bsl"); //$NON-NLS-1$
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

        ResourceTextSearch.Match match = search.getMatchesByFile().get("src/CommonModules/Gamma/Module.bsl").get(0); //$NON-NLS-1$
        assertEquals(2, match.getLineNumber());
        assertEquals("\t7: x: NEEDLE ok ", match.getLineText()); //$NON-NLS-1$
        assertEquals(Arrays.asList("1: a", "2: \t7: x: NEEDLE ok ", "3: b"), match.getContextLines()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testTheMatchedLineTextIsTheSourceLineNotTheMatchingTransform() throws CoreException
    {
        ResourceTextSearch search = new ResourceTextSearch(literal("SELECT NEEDLE", false), ".dcs", scope("Stock"), null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new ResourceTextSearch.Details(100, 0, true), BslModuleText::readFileLines,
            line -> line.replace("<query>", "")); //$NON-NLS-1$ //$NON-NLS-2$
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$

        ResourceTextSearch.Match match = search.getMatchesByFile().get("src/Reports/Stock/Templates/Main/Template.dcs").get(0); //$NON-NLS-1$
        assertEquals("<query>SELECT NEEDLE</query>", match.getLineText()); //$NON-NLS-1$
    }

    /** Module {@code M<nn>} holds one match in its method {@code Do<nn>}. */
    private void numberedModules(int count) throws CoreException
    {
        for (int i = 10; i < 10 + count; i++)
        {
            fixture.file("src/CommonModules/M" + i + "/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "Procedure Do" + i + "()\n    marker();\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testAPageOfFilesNamesItsOwnMethodsOnly() throws CoreException
    {
        numberedModules(6);
        ResourceTextSearch search = new ResourceTextSearch(literal("marker", false), ".bsl", null, null, 100, 0, false) //$NON-NLS-1$ //$NON-NLS-2$
            .namingMethods(2, 3);
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$

        assertEquals("the page is cut in path order, whatever the pool did ahead of the merge", //$NON-NLS-1$
            Map.of("src/CommonModules/M12/Module.bsl", new ResourceTextSearch.FileMethods(List.of("Do12"), true), //$NON-NLS-1$ //$NON-NLS-2$
                "src/CommonModules/M13/Module.bsl", new ResourceTextSearch.FileMethods(List.of("Do13"), true), //$NON-NLS-1$ //$NON-NLS-2$
                "src/CommonModules/M14/Module.bsl", new ResourceTextSearch.FileMethods(List.of("Do14"), true)), //$NON-NLS-1$ //$NON-NLS-2$
            search.getMethodsByFile());
        assertEquals(6, search.getTotalMatches());
    }

    @Test
    public void testDetailsNameMethodsOnlyWhenAsked() throws CoreException
    {
        numberedModules(3);
        ResourceTextSearch plain = scan(literal("marker", false), ".bsl", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(plain.getMatchesByFile().values().stream().flatMap(List::stream).allMatch(m -> m.getMethod() == null));

        ResourceTextSearch named = new ResourceTextSearch(literal("marker", false), ".bsl", null, null, 2, 0, true) //$NON-NLS-1$ //$NON-NLS-2$
            .namingMethods(0, 2);
        named.scan(fixture.project().findMember("src")); //$NON-NLS-1$
        assertEquals("the limit caps the details as before", 2, named.getShownMatches()); //$NON-NLS-1$
        assertEquals(3, named.getTotalMatches());
        named.getMatchesByFile().forEach((path, matches) -> assertEquals(
            "Procedure Do" + path.replaceAll("\\D", ""), matches.get(0).getMethod())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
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
        assertEquals(Integer.valueOf(1), search.getMatchCountByFile().get("src/Reports/Stock/Templates/Main/Template.dcs")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(2), search.getMatchCountByFile().get("src/CommonTemplates/Analytics/Template.dcs")); //$NON-NLS-1$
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
            return BslModuleText.readFileLines(file);
        };
        ResourceTextSearch search = scan(literal("needle", false), ".dcs", null, null, 100, 0, true, reader); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(1, search.getSkippedFiles());
        assertFalse(search.isComplete());
        assertFalse(search.wasInterrupted());
        Map<String, Integer> counts = search.getMatchCountByFile();
        assertEquals("the other file is still scanned", //$NON-NLS-1$
            Arrays.asList("src/Reports/Stock/Templates/Main/Template.dcs"), List.copyOf(counts.keySet())); //$NON-NLS-1$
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
    public void testACompleteScanIsComplete() throws CoreException
    {
        ResourceTextSearch search = scan(literal("absent-text", false), ".dcs", null, null, 100, 0, true, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(search.isComplete());
        assertEquals(0, search.getTotalMatches());
    }

    @Test
    public void testTheScopeIgnoresCaseIndependentlyOfTheDefaultLocale() throws CoreException
    {
        // Turkish lower-cases 'I' to a dotless i: a default-locale comparison would drop this file.
        fixture.file("src/InformationRegisters/Prices/Templates/Main/Template.dcs", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        java.util.Locale previous = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR")); //$NON-NLS-1$
        try
        {
            ResourceTextSearch search = scan(literal("needle", false), ".dcs", "informationregister.prices", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                100, 0, true, null);
            assertEquals(1, search.getTotalMatchedFiles());
        }
        finally
        {
            java.util.Locale.setDefault(previous);
        }
    }

    @Test
    public void backtrackingStopsInsideMatcherAndTheWorkerCanContinue() throws Exception
    {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        RegexBudget budget = new RegexBudget(new BoundedJob.Deadline(1, () -> clock.getAndAdd(600_000)));
        var matcher = budget.matcher(Pattern.compile("(a+)+$"), "a".repeat(4096) + "!");
        org.junit.Assert.assertThrows(RegexBudget.Stopped.class, matcher::find);
        assertTrue(new RegexBudget().matcher(Pattern.compile("ok"), "ok").find());
    }

    @Test
    public void anOrdinaryRegexCompletesWhenReadingTheFilesOutlastsTheBudget() throws CoreException
    {
        fixture.file("src/CommonModules/Beta/Module.bsl", "NEEDLE (\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/CommonModules/Gamma/Module.bsl", "none\n"); //$NON-NLS-1$ //$NON-NLS-2$
        var clock = new java.util.concurrent.atomic.AtomicLong();
        ResourceTextSearch search = new ResourceTextSearch(RegexBudget.searchPattern("needle\\s*\\(?", true, false), //$NON-NLS-1$
            ".bsl", null, null, new ResourceTextSearch.Details(100, 0, true), file -> { //$NON-NLS-1$
                // Each read takes three seconds: three files outlast a five-second budget for the scan.
                clock.addAndGet(3_000_000_000L);
                return BslModuleText.readFileLines(file);
            }).regexClock(clock::get);
        search.scan(fixture.project().findMember("src")); //$NON-NLS-1$

        assertEquals(2, search.getTotalMatches());
        assertEquals(Arrays.asList("src/CommonModules/Alpha/Module.bsl", "src/CommonModules/Beta/Module.bsl"), //$NON-NLS-1$ //$NON-NLS-2$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertTrue(search.isComplete());
    }

    @Test
    public void aCatastrophicRegexOnOneLineStillStopsAndTheNextScanRuns() throws CoreException
    {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        ResourceTextSearch search = new ResourceTextSearch(RegexBudget.searchPattern("(a+)+$", true, false), //$NON-NLS-1$
            ".bsl", null, null, new ResourceTextSearch.Details(100, 0, true), //$NON-NLS-1$
            file -> List.of("a".repeat(4096) + "!")) //$NON-NLS-1$ //$NON-NLS-2$
            .regexClock(() -> clock.getAndAdd(600_000));
        org.junit.Assert.assertThrows(RegexBudget.Stopped.class,
            () -> search.scan(fixture.project().findMember("src"))); //$NON-NLS-1$
        assertEquals(1, scan(RegexBudget.searchPattern("needle", true, false), ".bsl", null, null, 100, 0, true, //$NON-NLS-1$ //$NON-NLS-2$
            null).getTotalMatches());
    }

    @Test
    public void aCancelWhileThePoolReadsStopsTheScanIncompleteAndKeepsTheFlag() throws Exception
    {
        Thread caller = Thread.currentThread();
        ResourceTextSearch search = scan(RegexBudget.searchPattern("(a+)+$", true, false), ".bsl", null, null, 1, //$NON-NLS-1$ //$NON-NLS-2$
            0, true, file -> {
                caller.interrupt();
                return List.of("aaa!"); //$NON-NLS-1$
            });
        assertTrue(search.wasInterrupted());
        assertFalse(search.isComplete());
        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void aRegexStoppedOnAPoolThreadReachesTheCaller() throws Exception
    {
        org.junit.Assert.assertThrows(RegexBudget.Stopped.class,
            () -> scan(RegexBudget.searchPattern("(a+)+$", true, false), ".bsl", null, null, 1, 0, true, //$NON-NLS-1$ //$NON-NLS-2$
                file -> {
                    Thread.currentThread().interrupt(); // the pool thread: its budget check stops the match
                    return List.of("aaa!"); //$NON-NLS-1$
                }));
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    public void aPoolGivesTheTotalsDetailsAndOrderOfASerialScan() throws CoreException
    {
        for (int m = 0; m < 300; m++)
        {
            StringBuilder text = new StringBuilder();
            for (int line = 0; line < 12; line++)
            {
                text.append((m * 7 + line) % 5 == 0 ? "Call Needle(" + m + ");" : "x = " + line + ";").append('\n'); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            }
            fixture.file(String.format("src/CommonModules/M%03d/Module.bsl", m), text.toString()); //$NON-NLS-1$
        }
        for (Pattern pattern : List.of(literal("needle", false), RegexBudget.searchPattern("needle\\(\\d+", true, false))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            for (boolean details : new boolean[] { true, false })
            {
                ResourceTextSearch serial = new ResourceTextSearch(pattern, ".bsl", null, null, 50, 1, details).threads(1); //$NON-NLS-1$
                serial.scan(fixture.project().findMember("src")); //$NON-NLS-1$
                ResourceTextSearch pooled = new ResourceTextSearch(pattern, ".bsl", null, null, 50, 1, details).threads(4); //$NON-NLS-1$
                pooled.scan(fixture.project().findMember("src")); //$NON-NLS-1$
                assertTrue(serial.getTotalMatches() > 50);
                assertEquals(serial.getTotalMatches(), pooled.getTotalMatches());
                assertEquals(serial.getTotalMatchedFiles(), pooled.getTotalMatchedFiles());
                assertEquals(serial.getShownMatches(), pooled.getShownMatches());
                assertEquals(List.copyOf(serial.getMatchCountByFile().entrySet()),
                    List.copyOf(pooled.getMatchCountByFile().entrySet()));
                assertEquals(render(serial), render(pooled));
                assertTrue(pooled.isComplete());
            }
        }
    }

    private static List<String> render(ResourceTextSearch search)
    {
        List<String> out = new ArrayList<>();
        search.getMatchesByFile().forEach((path, matches) -> matches.forEach(
            match -> out.add(path + ":" + match.getLineNumber() + ":" + match.getLineText() + ":" + match.getContextLines()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return out;
    }

    @Test
    public void onlyRegexPatternsHaveALengthLimit()
    {
        String longQuery = "a".repeat(RegexBudget.MAX_PATTERN_LENGTH + 1);
        org.junit.Assert.assertThrows(java.util.regex.PatternSyntaxException.class,
            () -> RegexBudget.searchPattern(longQuery, true, true));
        assertTrue(RegexBudget.searchPattern(longQuery, false, true).matcher(longQuery).find());
    }
}
