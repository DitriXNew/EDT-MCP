/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.RegexpQuery;
import org.apache.lucene.util.automaton.CharacterRunAutomaton;
import org.apache.lucene.util.automaton.Operations;
import org.apache.lucene.util.automaton.RegExp;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.search.core.text.ITextSearchIndex;
import com._1c.g5.v8.dt.search.core.text.ITextSearchQuery;
import com._1c.g5.v8.dt.search.core.text.ITextSearchResultCollector;

/**
 * Tests for {@link ModuleTextIndex}: the expression that has to find every line the search would match, and the
 * bookkeeping that keeps a module EDT has not indexed yet among the files to read.
 */
public class ModuleTextIndexTest
{
    private final Map<String, String> indexed = new HashMap<>();
    private final Map<String, IFile> files = new HashMap<>();
    private final Map<IFile, Long> stamps = new HashMap<>();
    private long lastStamp;
    private final ModuleTextIndex.Contents contents = new ModuleTextIndex.Contents();
    private final IFile alpha = module("Alpha", "needle"); //$NON-NLS-1$ //$NON-NLS-2$
    private final IFile beta = module("Beta", "text"); //$NON-NLS-1$ //$NON-NLS-2$
    private final List<IFile> modules = new ArrayList<>(List.of(alpha, beta));
    private ITextSearchIndex index;
    private boolean finished = true;
    /** The modules the search reads; {@code null} for every module of the project. */
    private List<IFile> scope;
    /** Whether the project still has {@link #index}. */
    private boolean current = true;
    /** What happens to the index once a search has begun. */
    private Runnable duringSearch = () -> {
    };

    @Before
    public void setUp() throws IOException
    {
        index = newIndex();
    }

    /**
     * An index over {@link #indexed}, which stores lines the way EDT does. Like EDT, it calls back once for every
     * match of the query's search string {@code *} inside a line, the empty ones included.
     */
    private ITextSearchIndex newIndex() throws IOException
    {
        ITextSearchIndex created = mock(ITextSearchIndex.class);
        doAnswer(invocation -> {
            duringSearch.run();
            ITextSearchQuery query = invocation.getArgument(0);
            ITextSearchResultCollector collector = invocation.getArgument(1);
            for (Map.Entry<String, String> file : Map.copyOf(indexed).entrySet())
            {
                String[] lines = file.getValue().split("\n", -1); //$NON-NLS-1$
                for (int i = 0; i < lines.length; i++)
                {
                    if (query.getQuery() instanceof BooleanQuery paths
                        ? paths.toString().contains("filePath:" + file.getKey()) : lines[i].contains("needle")) //$NON-NLS-1$ //$NON-NLS-2$
                    {
                        String stored = lines[i] + (i < lines.length - 1 ? '\n' : '\uffff');
                        Matcher matches = EVERY_MATCH.matcher(stored);
                        while (matches.find())
                        {
                            collector.collect(files.get(file.getKey()), stored, matches.start(),
                                matches.end() - matches.start(), 0, i + 1L);
                        }
                    }
                }
            }
            return null;
        }).when(created).search(any(), any(), any());
        return created;
    }

    /** The pattern EDT makes of the search string {@code *}. */
    private static final Pattern EVERY_MATCH = Pattern.compile(".*"); //$NON-NLS-1$

    /** A module with this text on disk and in the index. */
    private IFile module(String name, String text)
    {
        String path = "src/CommonModules/" + name + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
        IFile module = mock(IFile.class);
        when(module.getProjectRelativePath()).thenReturn(new Path(path));
        when(module.exists()).thenReturn(true);
        when(module.isSynchronized(anyInt())).thenReturn(true);
        when(module.getLocalTimeStamp()).thenAnswer(call -> stamps.get(module));
        when(module.getModificationStamp()).thenAnswer(call -> stamps.get(module));
        files.put(path, module);
        save(module, text);
        index(module, text);
        return module;
    }

    /** Gives the module this text, and the new time stamp every change leaves. */
    private void save(IFile module, String text)
    {
        touch(module);
        try
        {
            when(module.getCharset()).thenReturn("UTF-8"); //$NON-NLS-1$
            when(module.getCharset(false)).thenReturn("UTF-8"); //$NON-NLS-1$
            when(module.getContents())
                .thenAnswer(call -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (CoreException e)
        {
            throw new AssertionError(e);
        }
    }

    private void touch(IFile module)
    {
        stamps.put(module, ++lastStamp);
    }

    private void index(IFile module, String text)
    {
        indexed.put(module.getProjectRelativePath().toString(), text);
    }

    private ModuleTextIndex lookUp()
    {
        return ModuleTextIndex.lookUp(index, contents, () -> finished, () -> current, () -> modules,
            scope == null ? modules : scope, "needle", false); //$NON-NLS-1$
    }

    private boolean isRead(IFile module)
    {
        ModuleTextIndex found = lookUp();
        assertNull(found.unavailable());
        return found.canHold(module);
    }

    private void assertNotUsed(String reason)
    {
        ModuleTextIndex found = lookUp();
        assertEquals(reason, found.unavailable());
        assertTrue(found.canHold(beta));
    }

    // ==================== which lines the expression finds ====================

    /** Whether the index finds {@code literal} in {@code line}, stored as EDT stores it. */
    private static boolean finds(String literal, boolean caseSensitive, String line)
    {
        CharacterRunAutomaton expression = new CharacterRunAutomaton(Operations.determinize(
            new RegExp(ModuleTextIndex.expression(literal, caseSensitive)).toAutomaton(), 100_000));
        return expression.run((caseSensitive ? line : line.toLowerCase()) + '\n');
    }

    private static void assertFinds(String literal, String... lines)
    {
        for (String line : lines)
        {
            assertTrue(literal + " in " + line, finds(literal, true, line)); //$NON-NLS-1$
            assertTrue(literal + " in upper case " + line, finds(literal, false, line.toUpperCase())); //$NON-NLS-1$
        }
    }

    @Test
    public void aTextIsFoundWhateverSurroundsIt()
    {
        assertFinds("needle", "needle", "x = needle;", "// needle", "\t|SELECT needle"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertFinds("Процедура При", "Процедура ПриОткрытии(Отказ)"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(finds("needle", false, "x = needl;")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(finds("needle", true, "x = Needle;")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void everyCharacterIsLiteral()
    {
        String all = "a?(b, c.d) * [1] + {2} | \"3\" \\ ^ $ # @ & ~ <4> - / 'e' : ; % ! `=_"; //$NON-NLS-1$
        assertFinds(all, "x" + all + "y"); //$NON-NLS-1$ //$NON-NLS-2$
        for (char c : all.toCharArray())
        {
            assertTrue("" + c, finds("a" + c, true, "xa" + c)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse("" + c, finds("a" + c, true, "xaz")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /** The index must not lose a line that the search itself would match, whatever the characters' case rules. */
    @Test
    public void everyCaseTheSearchAcceptsIsFound()
    {
        for (String literal : List.of("i", "s", "k", "\u00e5", "\u03c3", "\u00b5", "\u0451", "I", "S", "\u042f")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$
        {
            Pattern search = RegexBudget.searchPattern(literal, false, false);
            int accepted = 0;
            for (int c = 1; c < Character.MIN_SURROGATE; c++)
            {
                String line = "a" + (char)c; //$NON-NLS-1$
                if (search.matcher(line).find())
                {
                    accepted++;
                    assertTrue(literal + " in U+" + Integer.toHexString(c), finds(literal, false, line)); //$NON-NLS-1$
                }
            }
            assertTrue(literal, accepted >= 2);
        }
    }

    /** EDT cuts a long line anywhere, and repeats the last eight characters of a block in the next one. */
    @Test
    public void aTextAcrossTheBlocksOfALongLineIsFoundInOneOfThem()
    {
        String literal = "ВыполнитьПроверкуЗаполненияРеквизитов"; //$NON-NLS-1$
        for (String text : List.of(literal, literal.substring(0, 10), literal.substring(0, 9), literal.repeat(3)))
        {
            String line = "x".repeat(40) + text + "y".repeat(40); //$NON-NLS-1$ //$NON-NLS-2$
            for (int cut = 40; cut <= 40 + text.length(); cut++)
            {
                assertTrue(text + " cut at " + cut, finds(text, false, line.substring(0, cut)) //$NON-NLS-1$
                    || finds(text, false, line.substring(cut - 8)));
            }
        }
    }

    @Test
    public void aCharacterOutsideTheBasicPlaneLeavesTheRestToTheCaller()
    {
        assertTrue(finds("a\ud83d\ude00b", false, "xa\ud83d\ude00b")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(finds("\ud83d\ude00", false, "anything")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The query object is the one EDT runs, and EDT reports a line only when its own pattern matches it too. */
    @Test
    public void theQueryLeavesTheMatchingOfTheLineToTheCaller() throws IOException
    {
        assertFalse(isRead(beta));
        ArgumentCaptor<ITextSearchQuery> asked = ArgumentCaptor.forClass(ITextSearchQuery.class);
        ModuleTextIndex.lookUp(index, contents, () -> true, () -> true, List::of, List.of(), "Needle", true); //$NON-NLS-1$
        verify(index, atLeastOnce()).search(asked.capture(), any(), any());
        ITextSearchQuery exact = asked.getValue();
        assertEquals("text", ((RegexpQuery)exact.getQuery()).getField()); //$NON-NLS-1$
        assertEquals("*", exact.getSearchString()); //$NON-NLS-1$
        assertFalse(exact.isWholeWord());
        ITextSearchQuery anyCase = asked.getAllValues().get(asked.getAllValues().size() - 2);
        assertEquals("textLowerCase", ((RegexpQuery)anyCase.getQuery()).getField()); //$NON-NLS-1$
    }

    // ==================== which files are read ====================

    @Test
    public void onlyTheModulesTheIndexNamesAreRead()
    {
        assertTrue(isRead(alpha));
        assertFalse(isRead(beta));
    }

    /** The answer is the same, so nothing has to be said about the index. */
    @Test
    public void aTextOnVeryManyLinesPicksNoModules()
    {
        assertFalse(isRead(beta));
        index(alpha, "needle\n".repeat(ModuleTextIndex.COMMON)); //$NON-NLS-1$
        assertFalse(isRead(beta));
        index(alpha, "needle\n".repeat(ModuleTextIndex.COMMON + 1)); //$NON-NLS-1$
        assertTrue(isRead(beta));
    }

    /** EDT stores a long line as blocks of the same number: one line, however often it is reported. */
    @Test
    public void aLineReportedForEachOfItsBlocksCountsOnce()
    {
        assertFalse(isRead(beta));
        index(alpha, "needle\n".repeat(ModuleTextIndex.COMMON)); //$NON-NLS-1$
        String alphaPath = alpha.getProjectRelativePath().toString();
        indexed.put(alphaPath + "#", indexed.get(alphaPath)); //$NON-NLS-1$
        files.put(alphaPath + "#", alpha); //$NON-NLS-1$
        assertFalse(isRead(beta));
    }

    /** A clean takes the index from the project first, then empties it while it still answers. */
    @Test
    public void anIndexReplacedDuringTheSearchLeavesNothingOut()
    {
        assertFalse(isRead(beta));
        duringSearch = () -> {
            indexed.clear();
            current = false;
        };
        ModuleTextIndex found = lookUp();
        assertEquals("EDT replaced it during the search", found.unavailable()); //$NON-NLS-1$
        assertTrue(found.canHold(alpha));
    }

    /** A cancelled search stops between the modules it compares and reads no more of them. */
    @Test
    public void aCancelledSearchStopsBeforeTheNextModule() throws CoreException
    {
        when(beta.getContents()).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return new ByteArrayInputStream("text".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        });
        try
        {
            assertEquals("it could not be read", lookUp().unavailable()); //$NON-NLS-1$
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
        verify(alpha, never()).getContents();
    }

    @Test
    public void aSearchCancelledWhileTheLastModuleIsReadDoesNotAskTheIndex() throws CoreException
    {
        modules.remove(alpha);
        boolean[] askedWhenCancelled = {false};
        duringSearch = () -> askedWhenCancelled[0] |= Thread.currentThread().isInterrupted();
        when(beta.getContents()).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return new ByteArrayInputStream("text".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        });
        try
        {
            assertEquals("it could not be read", lookUp().unavailable()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
        assertFalse(askedWhenCancelled[0]);
    }

    @Test
    public void theIndexIsNotUsedBeforeEdtHasFinishedOnce()
    {
        finished = false;
        assertNotUsed("EDT has not finished building the project"); //$NON-NLS-1$
        finished = true;
        assertFalse(isRead(beta));
        finished = false;
        assertFalse("an index that was filled once stays usable", isRead(beta)); //$NON-NLS-1$
    }

    /** EDT can read as finished while the text index still waits for the next workspace build. */
    @Test
    public void theIndexIsNotUsedWhileItLacksMostOfTheModulesChangedLast()
    {
        indexed.clear();
        assertNotUsed("EDT has not finished building the project"); //$NON-NLS-1$
        index(alpha, "needle"); //$NON-NLS-1$
        assertTrue("the other one is still missing in the index", isRead(beta)); //$NON-NLS-1$
        index(beta, "text"); //$NON-NLS-1$
        assertFalse(isRead(beta));
    }

    /** Modules are compared from the one changed last, {@link ModuleTextIndex#COMPARED_FIRST} at a time. */
    @Test
    public void theModulesChangedBeforeAMissingOneAreComparedToo()
    {
        List<IFile> many = modules(2 * ModuleTextIndex.COMPARED_FIRST);
        IFile early = many.get(10);
        IFile late = many.get(many.size() - 10);
        index(early, "another line"); //$NON-NLS-1$
        index(late, "another line"); //$NON-NLS-1$
        modules.addAll(many);
        ModuleTextIndex found = lookUp();
        assertEquals(List.of(early, late), many.stream().filter(found::canHold).toList());
    }

    /** The text index can lag behind a finished build for a module changed long ago too. */
    @Test
    public void aStaleModuleOlderThanTheModulesComparedFirstIsRead()
    {
        IFile old = module("Old", "needle"); //$NON-NLS-1$ //$NON-NLS-2$
        index(old, "another line"); //$NON-NLS-1$
        modules.add(old);
        modules.addAll(modules(ModuleTextIndex.COMPARED_FIRST));
        assertTrue(lookUp().canHold(old));
    }

    /** A module that is never held, such as one with a line long enough for blocks, does not decide it for its scope. */
    @Test
    public void aScopeOfAModuleTheIndexLacksDoesNotMakeItUnfinished()
    {
        indexed.remove(beta.getProjectRelativePath().toString());
        scope = List.of(beta);
        ModuleTextIndex found = lookUp();
        assertNull(found.unavailable());
        assertTrue(found.canHold(beta));
    }

    /** A search that reads no module still finds out whether the index is filled. */
    @Test
    public void aSearchOfNoModulesDoesNotTakeAnEmptyIndexForAFilledOne()
    {
        indexed.clear();
        scope = List.of();
        assertNotUsed("EDT has not finished building the project"); //$NON-NLS-1$
        scope = null;
        assertNotUsed("EDT has not finished building the project"); //$NON-NLS-1$
    }

    /** In these locales a lower-case line can hold what a letter-by-letter expression cannot match. */
    @Test
    public void aSearchInAnyCaseIsNotLookedUpWhereLowerCaseDependsOnTheLettersAround()
    {
        Locale before = Locale.getDefault();
        try
        {
            for (String language : List.of("tr", "az", "lt")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                Locale.setDefault(Locale.forLanguageTag(language));
                assertNotUsed("the default locale gives letters their lower case by the letters around them"); //$NON-NLS-1$
                assertNull(language,
                    ModuleTextIndex.lookUp(index, contents, () -> true, () -> true, () -> modules, modules, "needle", true) //$NON-NLS-1$
                        .unavailable());
            }
        }
        finally
        {
            Locale.setDefault(before);
        }
    }

    @Test
    public void aProjectWithoutModulesHasAFilledIndex()
    {
        modules.clear();
        assertNull(lookUp().unavailable());
    }

    @Test
    public void aChangedModuleIsReadUntilTheIndexHoldsItsText()
    {
        assertFalse(isRead(beta));
        save(beta, "a new line\n\nlast"); //$NON-NLS-1$
        finished = false;
        assertTrue(isRead(beta));
        finished = true;
        assertTrue("EDT has finished, but its index has the old text", isRead(beta)); //$NON-NLS-1$
        index(beta, "a new line\n\nlost"); //$NON-NLS-1$
        assertTrue("one line differs", isRead(beta)); //$NON-NLS-1$
        index(beta, "a new line\n\nlast"); //$NON-NLS-1$
        assertFalse(isRead(beta));
    }

    /** The first is what a refresh sees of a file changed outside EDT, the second what a write through EDT leaves. */
    @Test
    public void eitherTimeStampShowsAChange()
    {
        assertFalse(isRead(beta));
        when(beta.getLocalTimeStamp()).thenReturn(1000L);
        assertTrue(isRead(beta));
        assertFalse(isRead(beta));
        when(beta.getModificationStamp()).thenReturn(1000L);
        assertTrue(isRead(beta));
        assertFalse(isRead(beta));
    }

    @Test
    public void aNewModuleIsReadUntilTheIndexHoldsIt()
    {
        assertFalse(isRead(beta));
        IFile created = module("Created", "text"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(isRead(created));
        assertFalse(isRead(created));
    }

    @Test
    public void whatTheIndexStoresAroundALineDoesNotCount()
    {
        assertFalse(isRead(beta));
        save(beta, "\ufefffirst\r\nsecond\r\n"); //$NON-NLS-1$
        index(beta, "\ufefffirst\r\nsecond\r\n"); //$NON-NLS-1$
        assertTrue(isRead(beta));
        assertFalse(isRead(beta));
    }

    /** The change comes after the text was compared, so the comparison says nothing about it. */
    @Test
    public void aChangeThatComesDuringTheComparisonCounts() throws CoreException
    {
        assertFalse(isRead(beta));
        touch(beta);
        assertTrue(isRead(beta));
        when(beta.getContents()).thenAnswer(call -> {
            touch(beta);
            return new ByteArrayInputStream("text".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        });
        assertTrue(isRead(beta));
        save(beta, "text"); //$NON-NLS-1$
        assertFalse(isRead(beta));
    }

    /** The first search asked the index before the change was in it; the second one finds it there. */
    @Test
    public void anotherSearchDoesNotTakeAChangeFromTheOneThatIsReading()
    {
        assertFalse(isRead(beta));
        touch(beta);
        assertTrue(isRead(beta));
        finished = false;
        ModuleTextIndex first = lookUp();
        finished = true;
        assertFalse(isRead(beta));
        assertTrue(first.canHold(beta));
    }

    @Test
    public void manyChangedModulesAreComparedInParts()
    {
        assertFalse(isRead(beta));
        List<IFile> many = modules(250);
        assertEquals(many, many.stream().filter(lookUp()::canHold).toList());
        index(many.get(120), "another line"); //$NON-NLS-1$
        ModuleTextIndex found = lookUp();
        assertEquals(List.of(many.get(120)), many.stream().filter(found::canHold).toList());
    }

    private List<IFile> modules(int count)
    {
        return IntStream.range(0, count).mapToObj(i -> module("Many" + i, "line " + i)).toList(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Someone edited the file outside EDT, and EDT has not looked at the disk since. */
    @Test
    public void aModuleChangedOnDiskOnlyIsRead()
    {
        ModuleTextIndex found = lookUp();
        assertFalse(found.canHold(beta));
        when(beta.isSynchronized(IResource.DEPTH_ZERO)).thenReturn(false);
        assertTrue(found.canHold(beta));
    }

    /** EDT reads every module as UTF-8 for its index, the search reads this one in its own encoding. */
    @Test
    public void aModuleInAnotherEncodingIsRead() throws CoreException
    {
        assertFalse(isRead(beta));
        when(beta.getCharset(false)).thenReturn("windows-1251"); //$NON-NLS-1$
        assertTrue(isRead(beta));
    }

    @Test
    public void anIndexThatCannotBeReadLeavesNothingOut() throws IOException
    {
        doThrow(new IllegalStateException("shut down")).when(index).search(any(), any(), any()); //$NON-NLS-1$
        assertNotUsed("it could not be read"); //$NON-NLS-1$
    }

    @Test
    public void aProjectInAnotherEncodingIsNotLookedUp() throws CoreException
    {
        IProject project = mock(IProject.class);
        when(project.getDefaultCharset()).thenReturn("windows-1251"); //$NON-NLS-1$
        ModuleTextIndex found = ModuleTextIndex.lookUp(project, modules, "needle", false); //$NON-NLS-1$
        assertEquals("it reads modules as UTF-8, and the project's encoding is windows-1251", found.unavailable()); //$NON-NLS-1$
        assertTrue(found.canHold(beta));
    }
}
