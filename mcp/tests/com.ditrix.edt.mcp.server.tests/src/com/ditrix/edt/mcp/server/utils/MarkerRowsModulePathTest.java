/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.junit.Test;

import com._1c.g5.v8.dt.validation.marker.IExtraInfoMap;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerIndex;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;

/**
 * The {@code modulePaths} filter shared by {@code get_project_errors} and {@code get_problem_summary}:
 * the normalised key, where in the row builder it applies, and the single marker grouping helper.
 */
public class MarkerRowsModulePathTest
{
    private static final String MODULE_A = "CommonModules/A/Module.bsl"; //$NON-NLS-1$
    private static final String MODULE_B = "CommonModules/B/Module.bsl"; //$NON-NLS-1$

    @Test
    public void testNormalizeModulePathStripsSrcPrefixAndBackslashesButKeepsCase()
    {
        assertEquals(MODULE_A, MarkerRows.normalizeModulePath(" src\\CommonModules\\A\\Module.bsl ")); //$NON-NLS-1$
        assertEquals(MODULE_A, MarkerRows.normalizeModulePath("/CommonModules/A/Module.bsl")); //$NON-NLS-1$
        assertEquals(MODULE_A, MarkerRows.normalizeModulePath("SRC/CommonModules/A/Module.bsl")); //$NON-NLS-1$
        assertNull(MarkerRows.normalizeModulePath("  ")); //$NON-NLS-1$
        assertNull(MarkerRows.normalizeModulePath(null));
    }

    @Test
    public void testModulePathKeysCompareCaseInsensitivelyAndDropBlanks()
    {
        Set<String> keys = MarkerRows.modulePathKeys(Arrays.asList("src/commonmodules/a/MODULE.BSL", " ", null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, keys.size());
        assertTrue(MarkerRows.modulePathMatches(MODULE_A, keys));
        assertFalse(MarkerRows.modulePathMatches(MODULE_B, keys));
        assertFalse("a marker without a module never matches an active filter", //$NON-NLS-1$
            MarkerRows.modulePathMatches(null, keys));
        assertTrue("no filter keeps everything, metadata-only markers included", //$NON-NLS-1$
            MarkerRows.modulePathMatches(null, Collections.<String> emptySet()));
    }

    @Test
    public void testRowBuilderDropsAMarkerOfAnotherModuleBeforeResolvingItsPresentation()
    {
        Marker other = marker(MODULE_B);
        int[] shown = {0};
        int[] filteredOut = {0};
        MarkerRows.Row row = MarkerRows.buildIfMatches(other, null, null, Collections.<String> emptySet(),
            MarkerRows.modulePathKeys(Collections.singletonList(MODULE_A)), null, null, shown, filteredOut,
            false, MarkerRows.Row::new);
        assertNull(row);
        verify(other, never()).getObjectPresentation();
        assertEquals("an excluded marker is not counted as shown", 0, shown[0]); //$NON-NLS-1$
    }

    @Test
    public void testRowBuilderExcludesAMetadataOnlyMarkerWhenModulePathsIsGiven()
    {
        Marker metadataOnly = marker(null);
        assertNull(MarkerRows.buildIfMatches(metadataOnly, null, null, Collections.<String> emptySet(),
            MarkerRows.modulePathKeys(Collections.singletonList(MODULE_A)), null, null, new int[1], new int[1],
            false, MarkerRows.Row::new));
    }

    @Test
    public void testRowBuilderKeepsTheMarkerOfARequestedModule()
    {
        Marker mine = marker(MODULE_A);
        MarkerRows.Row row = MarkerRows.buildIfMatches(mine, null, null, Collections.<String> emptySet(),
            MarkerRows.modulePathKeys(Collections.singletonList("src\\commonmodules\\a\\module.bsl")), null, null, //$NON-NLS-1$
            new int[1], new int[1], false, MarkerRows.Row::new);
        assertNotNull(row);
        assertEquals(MODULE_A, row.modulePath);
    }

    @Test
    public void testRowBuilderWithoutPresentationNeverReadsItAndCountsNothing()
    {
        Marker mine = marker(MODULE_A);
        int[] shown = {0};
        int[] filteredOut = {0};
        MarkerRows.Row row = MarkerRows.buildIfMatches(mine, null, null, Collections.<String> emptySet(),
            Collections.<String> emptySet(), null, null, shown, filteredOut, false, false, MarkerRows.Row::new);
        assertNotNull(row);
        assertNull(row.objectPresentation);
        assertEquals(MODULE_A, row.modulePath);
        assertEquals(0, shown[0]);
        assertEquals(0, filteredOut[0]);
        verify(mine, never()).getObjectPresentation();
    }

    @Test
    public void testRowBuilderDefaultOverloadStillReadsThePresentation()
    {
        // get_project_errors' overloads keep reading the presentation exactly as before.
        Marker mine = marker(MODULE_A);
        MarkerRows.Row row = MarkerRows.buildIfMatches(mine, null, null, Collections.<String> emptySet(),
            Collections.<String> emptySet(), null, null, new int[1], new int[1], false, MarkerRows.Row::new);
        assertEquals("CommonModule.A.Module", row.objectPresentation); //$NON-NLS-1$
        verify(mine).getObjectPresentation();
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRowBuilderRefusesAnObjectsFilterWithoutThePresentation()
    {
        MarkerRows.buildIfMatches(marker(MODULE_A), null, null, Collections.singleton("catalog.x"), //$NON-NLS-1$
            Collections.<String> emptySet(), null, null, new int[1], new int[1], false, false, MarkerRows.Row::new);
    }

    @Test
    public void testUnusableModulePathsAreNamedAndBlanksAreNot()
    {
        String error = MarkerRows.unusableModulePathsError(Arrays.asList("src/", " ", MODULE_A, "/", "\\", "src\\")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertNotNull(error);
        assertTrue(error, error.contains("'src/', '/', '\\', 'src\\'")); //$NON-NLS-1$
        assertFalse("a usable entry is not named: " + error, error.contains("'" + MODULE_A + "'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains("CommonModules/X/Module.bsl")); //$NON-NLS-1$
        assertNull(MarkerRows.unusableModulePathsError(Arrays.asList("", "  ", MODULE_A))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(MarkerRows.unusableModulePathsError(Collections.<String> emptyList()));
        assertNull(MarkerRows.unusableModulePathsError(null));
    }

    @Test
    public void testGroupMarkersByProjectHonoursTheNameFilterAndSkipsDeletedProjects()
    {
        IProject alive = project("Alive", true); //$NON-NLS-1$
        IProject other = project("Other", true); //$NON-NLS-1$
        IProject deleted = project("Deleted", false); //$NON-NLS-1$
        Marker a1 = markerIn(alive);
        Marker a2 = markerIn(alive);
        Marker o1 = markerIn(other);
        Marker d1 = markerIn(deleted);
        Marker orphan = markerIn(null);
        IMarkerManager manager = new MarkerIndexFixture(a1, o1, d1, orphan, a2).manager();

        Map<IProject, List<Marker>> all = MarkerRows.groupMarkersByProject(manager, null);
        assertEquals(Arrays.asList(alive, other), Arrays.asList(all.keySet().toArray()));
        assertEquals(Arrays.asList(a1, a2), all.get(alive));

        Map<IProject, List<Marker>> one = MarkerRows.groupMarkersByProject(manager, "Other", other, null); //$NON-NLS-1$
        assertEquals(Collections.singleton(other), one.keySet());
    }

    @Test
    public void testExistsIsAskedOncePerProjectNotPerMarker()
    {
        IProject alive = project("Alive", true); //$NON-NLS-1$
        IProject deleted = project("Deleted", false); //$NON-NLS-1$
        Marker a1 = markerIn(alive);
        Marker a2 = markerIn(alive);
        Marker a3 = markerIn(alive);
        Marker d1 = markerIn(deleted);
        Marker d2 = markerIn(deleted);
        IMarkerManager manager = mock(IMarkerManager.class);
        when(manager.markers()).thenAnswer(inv -> Stream.of(a1, d1, a2, d2, a3));

        Map<IProject, List<Marker>> all = MarkerRows.groupMarkersByProject(manager, null);

        assertEquals(Collections.singletonMap(alive, Arrays.asList(a1, a2, a3)), all);
        verify(alive, times(1)).exists();
        verify(deleted, times(1)).exists();
    }

    @Test
    public void testTheIndexNarrowsTheWalkToTheProjectAndTheSeverity()
    {
        IProject alive = project("Alive", true); //$NON-NLS-1$
        IProject other = project("Other", true); //$NON-NLS-1$
        Marker major = markerIn(alive, MarkerSeverity.MAJOR);
        Marker minor = markerIn(alive, MarkerSeverity.MINOR);
        Marker otherMajor = markerIn(other, MarkerSeverity.MAJOR);
        Marker major2 = markerIn(alive, MarkerSeverity.MAJOR);
        MarkerIndexFixture index = new MarkerIndexFixture(major, otherMajor, minor, major2);

        Map<IProject, List<Marker>> grouped =
            MarkerRows.groupMarkersByProject(index.manager(), "Alive", alive, MarkerSeverity.MAJOR); //$NON-NLS-1$

        assertEquals(Collections.singletonMap(alive, Arrays.asList(major, major2)), grouped);
        assertEquals("one index read", 1, index.calls().size()); //$NON-NLS-1$
        assertEquals(Arrays.asList(Collections.singleton(MarkerIndex.PROJECT), Collections.singleton(MarkerIndex.SEVERITY)),
            index.indexesOf(0));
    }

    @Test
    public void testWithoutProjectOrSeverityTheWalkIsUnfiltered()
    {
        IProject alive = project("Alive", true); //$NON-NLS-1$
        MarkerIndexFixture index = new MarkerIndexFixture(markerIn(alive, MarkerSeverity.MAJOR));

        MarkerRows.groupMarkersByProject(index.manager(), null, null, null);
        MarkerRows.indexedMarkers(index.manager(), null, MarkerSeverity.MINOR).count();

        assertEquals(2, index.calls().size());
        assertTrue("no filter reads every open project", index.calls().get(0).isEmpty()); //$NON-NLS-1$
        assertEquals(Arrays.asList(Collections.singleton(MarkerIndex.SEVERITY)), index.indexesOf(1));
    }

    @Test
    public void testAProjectThatIsNotOpenGivesNoMarkersWithoutReadingTheIndex()
    {
        IProject closed = project("Closed", true); //$NON-NLS-1$
        when(closed.isOpen()).thenReturn(false);
        IMarkerManager manager = mock(IMarkerManager.class);

        assertTrue(MarkerRows.groupMarkersByProject(manager, "Closed", closed, null).isEmpty()); //$NON-NLS-1$
        assertEquals(0, MarkerRows.indexedMarkers(manager, closed, MarkerSeverity.MAJOR).count());
        verifyZeroInteractions(manager);
    }

    @Test
    public void testTheIndexedGroupingKeepsTheMarkersOfTheFullWalk()
    {
        IProject p = project("P", true); //$NON-NLS-1$
        IProject q = project("Q", true); //$NON-NLS-1$
        IProject gone = project("Gone", false); //$NON-NLS-1$
        List<Marker> markers = Arrays.asList(markerIn(q, MarkerSeverity.MINOR), markerIn(p, MarkerSeverity.MAJOR),
            markerIn(gone, MarkerSeverity.MAJOR), markerIn(p, MarkerSeverity.MINOR), markerIn(null, MarkerSeverity.MAJOR),
            markerIn(q, MarkerSeverity.MAJOR), markerIn(p, MarkerSeverity.TRIVIAL), markerIn(p, MarkerSeverity.MAJOR));
        IMarkerManager manager = new MarkerIndexFixture(markers.toArray(new Marker[0])).manager();
        List<MarkerSeverity> severities = new ArrayList<>(Arrays.asList(MarkerSeverity.values()));
        severities.add(null);

        for (IProject project : Arrays.asList(p, q, null))
        {
            String name = project != null ? project.getName() : null;
            for (MarkerSeverity severity : severities)
            {
                // The full walk as before: every marker, then the name check and the exact severity check.
                Map<IProject, List<Marker>> expected = new LinkedHashMap<>();
                MarkerRows.groupMarkersByProject(manager, name, null, null).forEach((owner, owned) -> {
                    for (Marker marker : owned)
                    {
                        if (severity == null || marker.getSeverity() == severity)
                        {
                            expected.computeIfAbsent(owner, k -> new ArrayList<>()).add(marker);
                        }
                    }
                });
                assertEquals(name + "/" + severity, expected, //$NON-NLS-1$
                    MarkerRows.groupMarkersByProject(manager, name, project, severity));
                assertEquals("the other severities are the full walk: " + name + "/" + severity, //$NON-NLS-1$ //$NON-NLS-2$
                    MarkerRows.groupMarkersByProject(manager, name, null, null),
                    MarkerRows.otherSeveritiesScope(manager, name, project, severity,
                        MarkerRows.groupMarkersByProject(manager, name, project, severity)));
            }
        }
    }

    @Test
    public void testTheModuleIndexReadsOnlyTheRequestedModuleAndKeepsEveryRowOfTheFullWalk() throws Exception
    {
        IProject p = projectWithModules("P", MODULE_A, MODULE_B); //$NON-NLS-1$
        Marker a1 = moduleMarker(p, MODULE_A, MarkerSeverity.MAJOR);
        Marker b1 = moduleMarker(p, MODULE_B, MarkerSeverity.MAJOR);
        Marker metadata = markerIn(p, MarkerSeverity.MAJOR);
        when(metadata.getMarkerObjectId()).thenReturn(Long.valueOf(7));
        Marker a2 = moduleMarker(p, MODULE_A, MarkerSeverity.MINOR);
        MarkerIndexFixture index = new MarkerIndexFixture(a1, b1, metadata, a2);
        List<String> paths = Arrays.asList(MODULE_A);

        Set<String> ids = MarkerRows.moduleObjectIds(p, paths);
        Map<IProject, List<Marker>> narrowed = MarkerRows.groupMarkersByProject(index.manager(), "P", p, null, ids); //$NON-NLS-1$

        assertEquals(Collections.singleton("/P/src/" + MODULE_A), ids); //$NON-NLS-1$
        assertEquals("EDT reads the asked module's markers only", //$NON-NLS-1$
            Collections.singletonMap(p, Arrays.asList(a1, a2)), narrowed);
        assertEquals(Arrays.asList(Collections.singleton(MarkerIndex.PROJECT),
            Collections.singleton(MarkerIndex.OBJECT_ID)), index.indexesOf(0));
        assertEquals(kept(MarkerRows.groupMarkersByProject(index.manager(), "P", p, null), null, paths), //$NON-NLS-1$
            kept(narrowed, null, paths));
        assertEquals("the other-severities scope keeps the module narrowing", //$NON-NLS-1$
            Collections.singletonMap(p, Arrays.asList(a1, a2)),
            MarkerRows.otherSeveritiesScope(index.manager(), "P", p, MarkerSeverity.BLOCKER, //$NON-NLS-1$
                MarkerRows.groupMarkersByProject(index.manager(), "P", p, MarkerSeverity.BLOCKER, ids), ids)); //$NON-NLS-1$
    }

    @Test
    public void testAModulePathWithNoModuleFileLeavesTheWalkUnnarrowedAndLosesNoStaleMarker() throws Exception
    {
        String gone = "CommonModules/Gone/Module.bsl"; //$NON-NLS-1$
        IProject p = projectWithModules("P", MODULE_A); //$NON-NLS-1$
        Marker a1 = moduleMarker(p, MODULE_A, MarkerSeverity.MAJOR);
        Marker stale = moduleMarker(p, gone, MarkerSeverity.MAJOR);
        Marker b1 = moduleMarker(p, MODULE_B, MarkerSeverity.MAJOR);
        MarkerIndexFixture index = new MarkerIndexFixture(a1, stale, b1);
        List<String> paths = Arrays.asList(MODULE_A, gone);

        Set<String> ids = MarkerRows.moduleObjectIds(p, paths);
        Map<IProject, List<Marker>> grouped = MarkerRows.groupMarkersByProject(index.manager(), "P", p, null, ids); //$NON-NLS-1$

        assertTrue("one path the index cannot express means no module narrowing", ids.isEmpty()); //$NON-NLS-1$
        assertEquals(Arrays.asList(Collections.singleton(MarkerIndex.PROJECT)), index.indexesOf(0));
        assertEquals(Arrays.asList(a1, stale), kept(grouped, null, paths));
        assertEquals(kept(MarkerRows.groupMarkersByProject(index.manager(), "P", p, null), null, paths), //$NON-NLS-1$
            kept(grouped, null, paths));
    }

    @Test
    public void testTheRawUriTestRefusesAModuleThatIsNotAsked()
    {
        Set<String> keysA = MarkerRows.modulePathKeys(Arrays.asList(MODULE_A));
        assertFalse(MarkerRows.rawUriMayHoldModule("platform:/resource/P/src/" + MODULE_B + "#/0", keysA)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(MarkerRows.rawUriMayHoldModule("platform:/resource/P/src/" + MODULE_A + "#/0", keysA)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("any case", MarkerRows.rawUriMayHoldModule( //$NON-NLS-1$
            "platform:/resource/P/src/COMMONMODULES/a/module.BSL#/0", keysA)); //$NON-NLS-1$
        Set<String> cyrillic = MarkerRows.modulePathKeys(Arrays.asList("CommonModules/\u0410/Module.bsl")); //$NON-NLS-1$
        assertTrue("an escaped name is compared decoded", MarkerRows.rawUriMayHoldModule( //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/%D0%90/Module.bsl#/0", cyrillic)); //$NON-NLS-1$
        assertFalse(MarkerRows.rawUriMayHoldModule("platform:/resource/P/src/CommonModules/%D0%91/Module.bsl#/0", //$NON-NLS-1$
            cyrillic));
        assertFalse("no URI holds no module", MarkerRows.rawUriMayHoldModule(null, keysA)); //$NON-NLS-1$
        assertTrue("no keys refuse nothing", MarkerRows.rawUriMayHoldModule(null, Collections.<String> emptySet())); //$NON-NLS-1$
    }

    @Test
    public void testManyModuleKeysSkipTheRawUriTestAndTheParsedPathStillDecides()
    {
        List<String> paths = new ArrayList<>();
        paths.add(MODULE_A);
        for (int i = 0; paths.size() <= MarkerRows.RAW_URI_PRETEST_MAX_KEYS; i++)
        {
            paths.add("CommonModules/Other" + i + "/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Set<String> keys = MarkerRows.modulePathKeys(paths);
        String uriB = "platform:/resource/P/src/" + MODULE_B + "#/0"; //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("no substring scan per key above the cap", MarkerRows.rawUriMayHoldModule(uriB, keys)); //$NON-NLS-1$
        assertFalse(MarkerRows.moduleLocationMatches(markerWithUri(uriB), keys));
        assertTrue(MarkerRows.moduleLocationMatches(
            markerWithUri("platform:/resource/P/src/" + MODULE_A + "#/0"), keys)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTheRawUriTestNeverRefusesWhatTheParsedPathKeeps()
    {
        List<String> uris = Arrays.asList(null, "", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/A/Module.bsl#/0", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/B/Module.bsl", //$NON-NLS-1$
            "platform:/resource/P/src/commonmodules/a/MODULE.BSL#/0", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/%D0%90/Module.bsl#/0", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/%D0%B0/Module.bsl", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/A%20B/Module.bsl#/0", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/A%5CB/Module.bsl#/0", //$NON-NLS-1$
            "platform:/resource/P/src//CommonModules/A/Module.bsl#/0", //$NON-NLS-1$
            "platform:/resource/P/src/src/CommonModules/A/Module.bsl#/0", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/A/Module.bsl?x=1#/0", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/A%zz/Module.bsl", //$NON-NLS-1$
            "platform:/resource/P/src/CommonModules/A/Module.mdo#/0", //$NON-NLS-1$
            "platform:/resource/P/CommonModules/A/Module.bsl#/0", //$NON-NLS-1$
            "file:/P/src/CommonModules/A/Module.bsl", //$NON-NLS-1$
            "C:\\P\\src\\CommonModules\\A\\Module.bsl"); //$NON-NLS-1$
        List<Set<String>> keySets = Arrays.asList(MarkerRows.modulePathKeys(Arrays.asList(MODULE_A)),
            MarkerRows.modulePathKeys(Arrays.asList(MODULE_B, MODULE_A)),
            MarkerRows.modulePathKeys(Arrays.asList("CommonModules/\u0410/Module.bsl")), //$NON-NLS-1$
            MarkerRows.modulePathKeys(Arrays.asList("commonmodules/\u0430/module.bsl")), //$NON-NLS-1$
            MarkerRows.modulePathKeys(Arrays.asList("CommonModules/A B/Module.bsl")), //$NON-NLS-1$
            MarkerRows.modulePathKeys(Arrays.asList("CommonModules/A/B/Module.bsl")), //$NON-NLS-1$
            MarkerRows.modulePathKeys(Arrays.asList("CommonModules/A%zz/Module.bsl"))); //$NON-NLS-1$

        int kept = 0;
        for (String uri : uris)
        {
            for (Set<String> keys : keySets)
            {
                boolean parsed = MarkerRows.modulePathMatches(MarkerRows.resolveBslModulePath(uri), keys);
                assertEquals(uri + " " + keys, parsed, MarkerRows.moduleLocationMatches(markerWithUri(uri), keys)); //$NON-NLS-1$
                if (parsed)
                {
                    kept++;
                    assertTrue(uri + " " + keys, MarkerRows.rawUriMayHoldModule(uri, keys)); //$NON-NLS-1$
                }
            }
        }
        assertTrue("the corpus holds matches: " + kept, kept >= 6); //$NON-NLS-1$
    }

    @Test
    public void testModulePathsNotFoundWarningNamesTheProjectThePathsAndTheRecovery()
    {
        StringBuilder md = new StringBuilder();
        MarkerRows.appendModulePathsNotFoundWarning(md, "P", Arrays.asList("CommonModules/Nope/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        String text = md.toString();
        assertTrue(text, text.contains("modulePaths not found in P: CommonModules/Nope/Module.bsl")); //$NON-NLS-1$
        assertTrue(text, text.contains("list_modules")); //$NON-NLS-1$

        StringBuilder empty = new StringBuilder();
        MarkerRows.appendModulePathsNotFoundWarning(empty, "P", Collections.<String> emptyList()); //$NON-NLS-1$
        assertEquals("", empty.toString()); //$NON-NLS-1$
    }

    private static Marker marker(String modulePath)
    {
        IProject project = project("P", true); //$NON-NLS-1$
        Marker marker = mock(Marker.class);
        when(marker.getSeverity()).thenReturn(MarkerSeverity.MAJOR);
        when(marker.getCheckId()).thenReturn("SU1"); //$NON-NLS-1$
        when(marker.getMessage()).thenReturn("msg"); //$NON-NLS-1$
        when(marker.getProject()).thenReturn(project);
        when(marker.getObjectPresentation()).thenReturn("CommonModule.A.Module"); //$NON-NLS-1$
        ExtraInfo info = new ExtraInfo();
        if (modulePath != null)
        {
            info.put("uriToProblem", "platform:/resource/P/src/" + modulePath + "#/0"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            info.put("line", "3"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        when(marker.getExtraInfo()).thenReturn(info);
        return marker;
    }

    private static Marker markerWithUri(String uriToProblem)
    {
        Marker marker = mock(Marker.class);
        ExtraInfo info = new ExtraInfo();
        if (uriToProblem != null)
        {
            info.put("uriToProblem", uriToProblem); //$NON-NLS-1$
        }
        when(marker.getExtraInfo()).thenReturn(info);
        return marker;
    }

    private static Marker markerIn(IProject project)
    {
        Marker marker = mock(Marker.class);
        when(marker.getProject()).thenReturn(project);
        return marker;
    }

    private static Marker markerIn(IProject project, MarkerSeverity severity)
    {
        Marker marker = markerIn(project);
        when(marker.getSeverity()).thenReturn(severity);
        return marker;
    }

    /** The markers of a grouping the per-marker check keeps for {@code modulePaths}, in walk order. */
    private static List<Marker> kept(Map<IProject, List<Marker>> grouped, MarkerSeverity severity,
        List<String> modulePaths)
    {
        Set<String> keys = MarkerRows.modulePathKeys(modulePaths);
        List<Marker> kept = new ArrayList<>();
        grouped.values().forEach(markers -> markers.stream()
            .filter(marker -> MarkerRows.matches(marker, severity, null, Collections.<String> emptySet(), keys, null,
                new int[1], false))
            .forEach(kept::add));
        return kept;
    }

    /** A BSL module problem as EDT stores it: keyed by the module file, its problem URI inside that file. */
    private static Marker moduleMarker(IProject project, String modulePath, MarkerSeverity severity)
    {
        Marker marker = markerIn(project, severity);
        String file = "/" + project.getName() + "/src/" + modulePath; //$NON-NLS-1$ //$NON-NLS-2$
        when(marker.getMarkerObjectId()).thenReturn(file);
        ExtraInfo info = new ExtraInfo();
        info.put("uriToProblem", "platform:/resource" + file + "#/0"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        when(marker.getExtraInfo()).thenReturn(info);
        return marker;
    }

    /** An open project whose source folder holds exactly the given module files. */
    private static IProject projectWithModules(String name, String... modulePaths) throws Exception
    {
        IProject project = project(name, true);
        IFile missing = mock(IFile.class);
        when(project.getFile(any(IPath.class))).thenReturn(missing);
        when(project.members()).thenReturn(new IResource[0]);
        for (String modulePath : modulePaths)
        {
            IFile file = MockLocations.stub(mock(IFile.class));
            when(file.exists()).thenReturn(true);
            when(file.getProjectRelativePath()).thenReturn(new Path("src/" + modulePath)); //$NON-NLS-1$
            when(file.getFullPath()).thenReturn(new Path("/" + name + "/src/" + modulePath)); //$NON-NLS-1$ //$NON-NLS-2$
            when(project.getFile(new Path("src/" + modulePath))).thenReturn(file); //$NON-NLS-1$
        }
        return project;
    }

    private static IProject project(String name, boolean exists)
    {
        IProject project = MockLocations.stub(mock(IProject.class), "/" + name); //$NON-NLS-1$
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(exists);
        when(project.isOpen()).thenReturn(exists);
        return project;
    }

    /** Minimal {@link IExtraInfoMap} over a {@link HashMap}, as in {@code MarkerRowsRangeTest}. */
    private static final class ExtraInfo extends HashMap<String, String> implements IExtraInfoMap
    {
        private static final long serialVersionUID = 1L;
    }
}
