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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Reason;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Report;

/**
 * Tests the module marker report of {@code write_module_source} (issue #1067): the multiset matching of
 * {@code newMarkers}, the {@code markersIncomplete} decision table and the published text. The platform is a
 * scripted {@link ModuleMarkers.Environment}; that EDT's validation really finishes is a live property the
 * e2e suite checks.
 */
public class ModuleMarkersTest
{
    private static final String PROJECT = "TestConfiguration"; //$NON-NLS-1$
    private static final String MODULE = "CommonModules/OK/Module.bsl"; //$NON-NLS-1$
    private static final long BUDGET_MS = 10_000L;

    private static Entry entry(String checkId, String message, int line)
    {
        return new Entry(MarkerSeverity.MINOR, checkId, message, Integer.valueOf(line));
    }

    /** A scripted platform. */
    private static final class Scripted implements ModuleMarkers.Environment
    {
        boolean autoBuilding = true;
        RuntimeException autoBuildingFailure;
        boolean validated = true;
        /** A workspace build queued by an earlier save; {@link #awaitBuild} clears it when it drains. */
        boolean buildQueued;
        BuildUtils.BuildWait build = BuildUtils.BuildWait.DRAINED;
        boolean derivedDataDone = true;
        List<Entry> after = new ArrayList<>();
        RuntimeException readFailure;
        boolean checksDisabled;
        int derivedDataWaits;
        final List<Long> derivedDataTimeouts = new ArrayList<>();
        final List<Long> readTimeouts = new ArrayList<>();
        boolean readTimesOut;

        @Override
        public boolean autoBuilding()
        {
            if (autoBuildingFailure != null)
            {
                throw autoBuildingFailure;
            }
            return autoBuilding;
        }

        @Override
        public boolean validated(String projectName)
        {
            return validated && !buildQueued;
        }

        @Override
        public BuildUtils.BuildWait awaitBuild(long timeoutMs)
        {
            if (build == BuildUtils.BuildWait.DRAINED)
            {
                buildQueued = false;
            }
            return build;
        }

        @Override
        public boolean awaitDerivedData(String projectName, long timeoutMs)
        {
            derivedDataWaits++;
            derivedDataTimeouts.add(Long.valueOf(timeoutMs));
            return derivedDataDone;
        }

        @Override
        public List<Entry> read(String projectName, String modulePath, long timeoutMs)
        {
            readTimeouts.add(Long.valueOf(timeoutMs));
            if (readTimesOut)
            {
                throw new WrittenObjectMarkers.ReadTimedOut("busy"); //$NON-NLS-1$
            }
            if (readFailure != null)
            {
                throw readFailure;
            }
            return after;
        }

        @Override
        public boolean checksDisabled()
        {
            return checksDisabled;
        }
    }

    private static Report collect(Scripted env, List<Entry> before)
    {
        return ModuleMarkers.collect(env, PROJECT, MODULE, before, BUDGET_MS);
    }

    @Test
    public void aMarkerTheEditOnlyMovedIsNotNew()
    {
        List<Entry> added = ModuleMarkers.newEntries(Arrays.asList(entry("doc-comment-type", "m", 3)), //$NON-NLS-1$ //$NON-NLS-2$
            Arrays.asList(entry("doc-comment-type", "m", 13))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(added.isEmpty());
    }

    @Test
    public void aFixedMarkerIsInNeitherListAndAnAddedOneIsNew()
    {
        Entry fixed = entry("a", "fixed", 1); //$NON-NLS-1$ //$NON-NLS-2$
        Entry kept = entry("b", "kept", 2); //$NON-NLS-1$ //$NON-NLS-2$
        Entry fresh = entry("c", "fresh", 5); //$NON-NLS-1$ //$NON-NLS-2$
        List<Entry> added = ModuleMarkers.newEntries(Arrays.asList(fixed, kept), Arrays.asList(kept, fresh));
        assertEquals(1, added.size());
        assertEquals("c", added.get(0).checkId); //$NON-NLS-1$
    }

    @Test
    public void repeatedMessagesCountByMultiplicity()
    {
        Entry one = entry("a", "same", 1); //$NON-NLS-1$ //$NON-NLS-2$
        List<Entry> added = ModuleMarkers.newEntries(Arrays.asList(one),
            Arrays.asList(entry("a", "same", 4), entry("a", "same", 9), entry("a", "same", 12))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertEquals(2, added.size());
        assertEquals(Integer.valueOf(9), added.get(0).line);
    }

    @Test
    public void sameMessageUnderAnotherCheckIsNew()
    {
        List<Entry> added = ModuleMarkers.newEntries(Arrays.asList(entry("a", "m", 1)), //$NON-NLS-1$ //$NON-NLS-2$
            Arrays.asList(entry("b", "m", 1))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, added.size());
    }

    @Test
    public void aCompleteReportCarriesMarkersAndNewMarkers()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("old", "debt", 12), entry("doc-comment-type", "bad", 3)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Report report = collect(env, Arrays.asList(entry("old", "debt", 2))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(report.incomplete());
        assertEquals(2, report.markerCount());
        assertEquals(1, report.newMarkerCount());
        assertEquals(1, env.derivedDataWaits);
        assertEquals("EDT validation of the written module finished: 2 markers (1 new).", //$NON-NLS-1$
            ModuleMarkers.sentence(report));
    }

    @Test
    public void aFixingWriteHasNoNewMarkersAndFewerMarkers()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("keep", "k", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = collect(env, Arrays.asList(entry("keep", "k", 4), entry("fixed", "f", 6))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(0, report.newMarkerCount());
        assertEquals(1, report.markerCount());
    }

    @Test
    public void theBarrierIsAlwaysTheProjectsDerivedDataWhichCoversTheUriKeyedBslChecks()
    {
        Scripted env = new Scripted();
        Report report = collect(env, Collections.<Entry> emptyList());
        assertFalse(report.incomplete());
        assertEquals(1, env.derivedDataWaits);
    }

    @Test
    public void aValidationThatDoesNotFinishIsIncompleteNotEmpty()
    {
        Scripted env = new Scripted();
        env.derivedDataDone = false;
        Report report = collect(env, Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertTrue(ModuleMarkers.sentence(report).contains("do not treat it as clean")); //$NON-NLS-1$
        assertTrue(ModuleMarkers.sentence(report).contains("modulePaths=[\"" + MODULE + "\"]")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aDerivedDataTimeoutIsPending()
    {
        Scripted env = new Scripted();
        env.derivedDataDone = false;
        assertEquals(Reason.VALIDATION_PENDING, collect(env, Collections.<Entry> emptyList()).reason());
    }

    @Test
    public void aBuildThatDoesNotDrainIsPendingAndSkipsTheDerivedDataWait()
    {
        Scripted env = new Scripted();
        env.build = BuildUtils.BuildWait.TIMED_OUT;
        Report report = collect(env, Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void aFailedBuildIsUnobservable()
    {
        Scripted env = new Scripted();
        env.build = BuildUtils.BuildWait.FAILED;
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, collect(env, null).reason());
    }

    @Test
    public void automaticBuildOffIsIncompleteWithoutWaiting()
    {
        Scripted env = new Scripted();
        env.autoBuilding = false;
        Report report = collect(env, Collections.<Entry> emptyList());
        assertEquals(Reason.AUTO_BUILD_DISABLED, report.reason());
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void disabledChecksAreIncompleteButAnyWaitReasonOutranksIt()
    {
        Scripted env = new Scripted();
        env.checksDisabled = true;
        assertEquals(Reason.CHECKS_DISABLED, collect(env, Collections.<Entry> emptyList()).reason());
        env.derivedDataDone = false;
        assertEquals(Reason.VALIDATION_PENDING, collect(env, Collections.<Entry> emptyList()).reason());
    }

    @Test
    public void aReadFailureAfterTheWriteIsIncompleteAndOffersNoNewMarkers()
    {
        Scripted env = new Scripted();
        env.readFailure = new IllegalStateException("boom"); //$NON-NLS-1$
        Report report = collect(env, Collections.<Entry> emptyList());
        assertEquals(Reason.READ_FAILED, report.reason());
        assertEquals(-1, report.newMarkerCount());
    }

    @Test
    public void anUnavailableBaselineOmitsNewMarkersAndSaysWhy()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "m", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = collect(env, null);
        assertEquals(-1, report.newMarkerCount());
        assertEquals(1, report.markerCount());
        assertTrue(ModuleMarkers.sentence(report).contains("new ones unknown")); //$NON-NLS-1$
        FrontMatter fm = FrontMatter.create();
        ModuleMarkers.putFrontMatter(fm, report);
        assertFalse(fm.build().contains("newMarkerCount")); //$NON-NLS-1$
    }

    @Test
    public void baselineOfAMissingModuleIsEmptyAndAFailedReadIsNull()
    {
        Scripted env = new Scripted();
        assertTrue(ModuleMarkers.baseline(env, PROJECT, MODULE, false).isEmpty());
        env.readFailure = new IllegalStateException("boom"); //$NON-NLS-1$
        assertNull(ModuleMarkers.baseline(env, PROJECT, MODULE, true));
    }

    @Test
    public void aBaselineTakenWhileEdtIsStillValidatingIsUnknown()
    {
        Scripted env = new Scripted();
        env.validated = false;
        env.after = Arrays.asList(entry("a", "m", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(ModuleMarkers.baseline(env, PROJECT, MODULE, true));
        assertTrue(env.readTimeouts.isEmpty());
        // A module that does not exist yet has no markers to be unvalidated.
        assertTrue(ModuleMarkers.baseline(env, PROJECT, MODULE, false).isEmpty());
    }

    @Test
    public void aBuildQueuedBeforeTheWriteIsAwaitedSoTheBaselineIsKnownAndNewMarkersCount()
    {
        Scripted env = new Scripted();
        env.buildQueued = true;
        Entry old = entry("a", "old", 1); //$NON-NLS-1$ //$NON-NLS-2$
        env.after = Arrays.asList(old);
        ModuleMarkers.settleBeforeWrite(env, PROJECT, true);
        List<Entry> before = ModuleMarkers.baseline(env, PROJECT, MODULE, true);
        assertEquals(Arrays.asList(old), before);
        assertEquals(1, env.derivedDataWaits);
        env.after = Arrays.asList(old, entry("b", "fresh", 2)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = collect(env, before);
        assertEquals(1, report.newMarkerCount());
    }

    @Test
    public void aBuildThatDoesNotFinishBeforeTheWriteLeavesTheBaselineUnknown()
    {
        Scripted env = new Scripted();
        env.buildQueued = true;
        env.build = BuildUtils.BuildWait.TIMED_OUT;
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        ModuleMarkers.settleBeforeWrite(env, PROJECT, true);
        assertNull(ModuleMarkers.baseline(env, PROJECT, MODULE, true));
        assertEquals(0, env.derivedDataWaits);
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void nothingIsAwaitedBeforeAWriteWhenEdtIsAlreadyValidatedOrTheModuleIsNew()
    {
        Scripted env = new Scripted();
        ModuleMarkers.settleBeforeWrite(env, PROJECT, true);
        env.validated = false;
        ModuleMarkers.settleBeforeWrite(env, PROJECT, false);
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void anUnreadableAutoBuildSettingFailsClosed()
    {
        Scripted env = new Scripted();
        env.autoBuildingFailure = new IllegalStateException("no workspace"); //$NON-NLS-1$
        Report report = collect(env, Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void anAdoptedModuleStepThatMayHaveHiddenAFailedBuildIsIncomplete()
    {
        Scripted env = new Scripted();
        Report report = ModuleMarkers.collect(env, PROJECT, MODULE, Collections.<Entry> emptyList(), BUDGET_MS, true,
            () -> true);
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
    }

    @Test
    public void aModuleSavedAgainAfterTheWriteIsIncompleteAndNamesNoNewMarkers()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "m", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = ModuleMarkers.collect(env, PROJECT, MODULE, Collections.<Entry> emptyList(), BUDGET_MS,
            false, () -> false);
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals(-1, report.newMarkerCount());
        assertEquals(1, report.markerCount());
    }

    @Test
    public void markersAreMatchedByTheShortUidWhenTheSymbolicIdDiffers()
    {
        Entry before = new Entry(MarkerSeverity.MINOR, "SU23", "SU23", "m", Integer.valueOf(3)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Entry after = new Entry(MarkerSeverity.MINOR, "doc-comment-type", "SU23", "m", Integer.valueOf(3)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(ModuleMarkers.newEntries(Arrays.asList(before), Arrays.asList(after)).isEmpty());
    }

    @Test
    public void theFrontMatterAndTablesHaveTheDocumentedShape()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("doc-comment-type", "a | b", 3)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = collect(env, Collections.<Entry> emptyList());
        FrontMatter fm = FrontMatter.create();
        ModuleMarkers.putFrontMatter(fm, report);
        String front = fm.build();
        assertTrue(front.contains("markersIncomplete: false\n")); //$NON-NLS-1$
        assertTrue(front.contains("markerCount: 1\n")); //$NON-NLS-1$
        assertTrue(front.contains("newMarkerCount: 1\n")); //$NON-NLS-1$
        assertFalse(front.contains("markersIncompleteReason")); //$NON-NLS-1$
        String md = ModuleMarkers.markdown(report);
        assertTrue(md.contains("**New markers (1)**")); //$NON-NLS-1$
        assertTrue(md.contains("**Markers (1)**")); //$NON-NLS-1$
        assertTrue(md.contains("| MINOR | doc-comment-type | 3 | a \\| b |")); //$NON-NLS-1$
    }

    @Test
    public void rowsAreCappedAndMostSevereFirst()
    {
        Scripted env = new Scripted();
        List<Entry> many = new ArrayList<>();
        for (int i = 0; i < ModuleMarkers.MAX_ROWS + 5; i++)
        {
            many.add(entry("c", "m" + i, i + 1)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        many.add(new Entry(MarkerSeverity.ERRORS, "Diagnostic.Syntax", "syntax", Integer.valueOf(99))); //$NON-NLS-1$ //$NON-NLS-2$
        env.after = many;
        Report report = collect(env, Collections.<Entry> emptyList());
        String md = ModuleMarkers.markdown(report);
        assertTrue(md.contains("showing " + ModuleMarkers.MAX_ROWS)); //$NON-NLS-1$
        assertTrue(md.indexOf("Diagnostic.Syntax") < md.indexOf("| m0 |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(md.contains("| m" + (ModuleMarkers.MAX_ROWS + 4) + " |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theBaselineIsOneBoundedReadWithinTwoSeconds()
    {
        Scripted env = new Scripted();
        assertTrue(ModuleMarkers.baseline(env, PROJECT, MODULE, true).isEmpty());
        assertEquals(Arrays.asList(Long.valueOf(2_000L)), env.readTimeouts);
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void aSpentBudgetStillReadsAndIsPendingWithoutAnyWait()
    {
        Scripted env = new Scripted();
        Report report = ModuleMarkers.collect(env, PROJECT, MODULE, Collections.<Entry> emptyList(), 0L);
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertEquals(0, env.derivedDataWaits);
        assertEquals(1, env.readTimeouts.size());
        assertEquals(2_000L, env.readTimeouts.get(0).longValue());
    }

    @Test
    public void theClosingReadNeverGetsLessThanTwoSecondsAndNeverMoreThanTheBudget()
    {
        Scripted env = new Scripted();
        collect(env, Collections.<Entry> emptyList());
        long read = env.readTimeouts.get(0).longValue();
        assertTrue(read >= 2_000L && read <= BUDGET_MS);
    }

    @Test
    public void aReadThatTimesOutIsPendingAndOffersNoNewMarkers()
    {
        Scripted env = new Scripted();
        env.readTimesOut = true;
        Report report = collect(env, Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertEquals(-1, report.newMarkerCount());
    }

    @Test
    public void theDerivedDataWaitGetsWhatIsLeftOfTheBudget()
    {
        Scripted env = new Scripted();
        collect(env, Collections.<Entry> emptyList());
        long wait = env.derivedDataTimeouts.get(0).longValue();
        assertTrue(wait > 0L && wait <= BUDGET_MS);
    }

    @Test
    public void anSwtThreadReportReadsNothingAndSaysSo()
    {
        Report report = Report.uiThread(MODULE);
        assertTrue(report.incomplete());
        assertEquals(Reason.UI_THREAD, report.reason());
        FrontMatter fm = FrontMatter.create();
        ModuleMarkers.putFrontMatter(fm, report);
        String front = fm.build();
        assertTrue(front.contains("markersIncomplete: true\nmarkersIncompleteReason: uiThread\n")); //$NON-NLS-1$
        assertFalse(front.contains("markerCount")); //$NON-NLS-1$
        assertTrue(ModuleMarkers.markdown(report).contains("UI thread")); //$NON-NLS-1$
    }

    @Test
    public void aSkippedReportWaitsForAndReadsNothingAndSaysSo()
    {
        Report report = Report.skipped(MODULE);
        assertTrue(report.isSkipped());
        FrontMatter fm = FrontMatter.create();
        ModuleMarkers.putFrontMatter(fm, report);
        String front = fm.build();
        assertTrue(front.contains("markersSkipped: true\n")); //$NON-NLS-1$
        assertFalse(front.contains("markerCount")); //$NON-NLS-1$
        assertFalse(front.contains("markersIncomplete")); //$NON-NLS-1$
        String md = ModuleMarkers.markdown(report);
        assertTrue(md.contains("awaitMarkers=false")); //$NON-NLS-1$
        assertTrue(md.contains("modulePaths=[\"" + MODULE + "\"]")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aMarkerRemovedAndOneAddedWithTheSameCheckAndMessageCancelOut()
    {
        List<Entry> added = ModuleMarkers.newEntries(Arrays.asList(entry("a", "same", 3)), //$NON-NLS-1$ //$NON-NLS-2$
            Arrays.asList(entry("a", "same", 40))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(added.isEmpty());
    }

    @Test
    public void theRowCapIsTheOneOfTheMetadataWrites()
    {
        assertEquals(WrittenObjectMarkers.MAX_ROWS, ModuleMarkers.MAX_ROWS);
        assertEquals(20, ModuleMarkers.MAX_ROWS);
    }
}
