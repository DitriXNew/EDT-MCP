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
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff.Observation;
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff.Report;

/**
 * Tests the whole-project marker diff of a rename ({@link ProjectMarkerDiff}): the multiset diff with the module
 * paths of the baseline translated, every incomplete branch and the published text. The platform is a scripted
 * {@link ModuleMarkers.Environment}.
 */
public class ProjectMarkerDiffTest
{
    private static final String PROJECT = "TestConfiguration"; //$NON-NLS-1$

    private static Entry bsl(String path, String uid, String message)
    {
        return new Entry(MarkerSeverity.MINOR, uid, uid, message, Integer.valueOf(3), new Entry.Place(path, null, null, null));
    }

    private static Entry object(String uid, String message)
    {
        return new Entry(MarkerSeverity.MAJOR, uid, uid, message, null, new Entry.Place(null, null, null, "handle")); //$NON-NLS-1$
    }

    /** A scripted platform. */
    private static final class Scripted implements ModuleMarkers.Environment
    {
        boolean autoBuilding = true;
        RuntimeException autoBuildingFailure;
        BuildUtils.Validation validation = BuildUtils.Validation.VALIDATED;
        /** When not empty: what successive probes answer (the last one repeats); overrides {@link #validation}. */
        final List<BuildUtils.Validation> validations = new ArrayList<>();
        int probeCount;
        BuildUtils.BuildWait build = BuildUtils.BuildWait.DRAINED;
        BuildUtils.DerivedDataState derived = BuildUtils.DerivedDataState.COMPUTED;
        SkippedChecks skippedChecks = SkippedChecks.NONE;
        /** What successive project reads answer; the last one repeats. A RuntimeException element is thrown. */
        final List<Object> reads = new ArrayList<>();
        int readCount;
        final List<String> calls = new ArrayList<>();
        RuntimeException describeFailure;
        RuntimeException watchFailure;
        /** What successive snapshots of the build watch answer; the last one repeats. */
        final List<BuildUtils.BuildWatch.Snapshot> snapshots = new ArrayList<>(
            Arrays.asList(new BuildUtils.BuildWatch.Snapshot(0L, false, false)));
        int snapshotCount;
        int watchesOpened;
        int watchesClosed;
        /** The deadline each bounded call was given, as "call=ms". */
        final List<String> timeouts = new ArrayList<>();
        /** How long {@link #awaitBuild} really takes. */
        long buildTakesMs;

        @Override
        public boolean autoBuilding()
        {
            calls.add("autoBuilding"); //$NON-NLS-1$
            if (autoBuildingFailure != null)
            {
                throw autoBuildingFailure;
            }
            return autoBuilding;
        }

        @Override
        public BuildUtils.Validation validation(String projectName)
        {
            calls.add("probe"); //$NON-NLS-1$
            if (!validations.isEmpty())
            {
                return validations.get(Math.min(probeCount++, validations.size() - 1));
            }
            return validation;
        }

        @Override
        public BuildUtils.BuildWatch watchBuilds()
        {
            watchesOpened++;
            if (watchFailure != null)
            {
                throw watchFailure;
            }
            return new BuildUtils.BuildWatch()
            {
                @Override
                public Snapshot snapshot()
                {
                    return snapshots.get(Math.min(snapshotCount++, snapshots.size() - 1));
                }

                @Override
                public void close()
                {
                    watchesClosed++;
                }
            };
        }

        @Override
        public BuildUtils.BuildWait awaitBuild(long timeoutMs)
        {
            calls.add("awaitBuild"); //$NON-NLS-1$
            timeouts.add("awaitBuild=" + timeoutMs); //$NON-NLS-1$
            if (buildTakesMs > 0)
            {
                try
                {
                    Thread.sleep(buildTakesMs);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
            return build;
        }

        @Override
        public BuildUtils.DerivedDataState awaitDerivedData(String projectName, long timeoutMs)
        {
            calls.add("derivedData"); //$NON-NLS-1$
            timeouts.add("derivedData=" + timeoutMs); //$NON-NLS-1$
            return derived;
        }

        @Override
        public List<Entry> read(String projectName, String modulePath, long timeoutMs)
        {
            throw new AssertionError("project scope reads the whole project"); //$NON-NLS-1$
        }

        @Override
        public SkippedChecks skippedChecks(String projectName)
        {
            return skippedChecks;
        }

        @SuppressWarnings("unchecked")
        @Override
        public List<Entry> readProject(String projectName, boolean keepHandles, long timeoutMs)
        {
            calls.add("readProject"); //$NON-NLS-1$
            timeouts.add("readProject=" + timeoutMs); //$NON-NLS-1$
            Object next = reads.get(Math.min(readCount++, reads.size() - 1));
            if (next instanceof RuntimeException)
            {
                throw (RuntimeException) next;
            }
            return (List<Entry>) next;
        }

        @Override
        public List<Entry> describe(String projectName, List<Entry> entries, long timeoutMs)
        {
            calls.add("describe"); //$NON-NLS-1$
            timeouts.add("describe=" + timeoutMs); //$NON-NLS-1$
            if (describeFailure != null)
            {
                throw describeFailure;
            }
            List<Entry> described = new ArrayList<>();
            for (Entry entry : entries)
            {
                described.add(entry.withLocation("Catalog.X.Form.F.Form")); //$NON-NLS-1$
            }
            return described;
        }
    }

    private static Report run(Scripted env, List<Entry> before, List<Entry> after)
    {
        env.reads.add(before);
        env.reads.add(after);
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, path -> path.replace("Error/", "ErrorMoved/")); //$NON-NLS-1$ //$NON-NLS-2$
        return observation.report(10_000L);
    }

    @Test
    public void testDiffByModulePathUidAndMessage()
    {
        Entry kept = bsl("CommonModules/A/Module.bsl", "u1", "m"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Entry moved = bsl("CommonModules/B/Module.bsl", "u1", "m"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Report report = run(new Scripted(), Arrays.asList(kept),
            Arrays.asList(kept, moved, bsl("CommonModules/A/Module.bsl", "u1", "m"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(report.incomplete());
        // the same marker in ANOTHER module and a second one in the same module (multiplicity) are new
        assertEquals(2, report.newMarkerCount());
    }

    @Test
    public void testObjectMarkerBeforeAndAfterIsNotNew()
    {
        Report report = run(new Scripted(), Arrays.asList(object("u", "m")), //$NON-NLS-1$ //$NON-NLS-2$
            Arrays.asList(object("u", "m"), object("u2", "n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(1, report.newMarkerCount());
        assertEquals("Catalog.X.Form.F.Form", report.newMarkers.get(0).location); //$NON-NLS-1$
    }

    private static Entry objectWithId(String objectId, String uid, String message)
    {
        return new Entry(MarkerSeverity.MAJOR, uid, uid, message, null, new Entry.Place(null, objectId, null, "handle")); //$NON-NLS-1$
    }

    @Test
    public void testObjectMarkerMovedToAnotherObjectIsNew()
    {
        Report report = run(new Scripted(), Arrays.asList(objectWithId("1", "u", "m")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Arrays.asList(objectWithId("2", "u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, report.newMarkerCount());
    }

    @Test
    public void testMarkersOfTheRenamedObjectItselfAreNotNew()
    {
        // The renamed object keeps its id (its markers: one on the object, one in its module whose folder moved).
        Report report = run(new Scripted(),
            Arrays.asList(objectWithId("1", "u", "m"), bsl("CommonModules/Error/Module.bsl", "u2", "n")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            Arrays.asList(objectWithId("1", "u", "m"), bsl("CommonModules/ErrorMoved/Module.bsl", "u2", "n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertFalse(report.incomplete());
        assertEquals(0, report.newMarkerCount());
    }

    @Test
    public void testBaselinePathsAreTranslated()
    {
        Report report = run(new Scripted(), Arrays.asList(bsl("CommonModules/Error/Module.bsl", "u", "m")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Arrays.asList(bsl("CommonModules/ErrorMoved/Module.bsl", "u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(report.incomplete());
        assertEquals(0, report.newMarkerCount());
    }

    private static final String OLD_MODULE = "CommonModules/Error/Module.bsl"; //$NON-NLS-1$
    private static final String NEW_MODULE = "CommonModules/ErrorMoved/Module.bsl"; //$NON-NLS-1$

    @Test
    public void testMarkerStillOnTheOldPathAfterTheRenameIsNotNew()
    {
        // EDT keeps a renamed module's existing markers on the OLD module path until it revalidates the module.
        Report report = run(new Scripted(), Arrays.asList(bsl(OLD_MODULE, "u", "m"), bsl(OLD_MODULE, "u2", "n")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            Arrays.asList(bsl(OLD_MODULE, "u", "m"), bsl(OLD_MODULE, "u2", "n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse(report.incomplete());
        assertEquals(0, report.newMarkerCount());
    }

    @Test
    public void testNewMarkerOnTheOldOrTheNewPathIsNewAndShownOnTheNewPath()
    {
        List<Entry> before = Arrays.asList(bsl(OLD_MODULE, "u", "m")); //$NON-NLS-1$ //$NON-NLS-2$
        Report onOld = run(new Scripted(), before,
            Arrays.asList(bsl(OLD_MODULE, "u", "m"), bsl(OLD_MODULE, "u3", "fresh"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(1, onOld.newMarkerCount());
        assertEquals("fresh", onOld.newMarkers.get(0).message); //$NON-NLS-1$
        assertEquals(NEW_MODULE, onOld.newMarkers.get(0).modulePath);
        // The row names the module by its pair after the rename, never the old one, never a path.
        assertTrue(ProjectMarkerDiff.markdown(onOld).contains("| CommonModule.ErrorMoved Module |")); //$NON-NLS-1$
        assertFalse(ProjectMarkerDiff.markdown(onOld).contains("CommonModule.Error Module")); //$NON-NLS-1$
        assertFalse(ProjectMarkerDiff.markdown(onOld).contains(NEW_MODULE));

        Report onNew = run(new Scripted(), before,
            Arrays.asList(bsl(OLD_MODULE, "u", "m"), bsl(NEW_MODULE, "u3", "fresh"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(1, onNew.newMarkerCount());
        assertEquals("fresh", onNew.newMarkers.get(0).message); //$NON-NLS-1$
        assertEquals(NEW_MODULE, onNew.newMarkers.get(0).modulePath);
    }

    @Test
    public void testOldAndNewPathsMixedInTheClosingSnapshotCancelByMultiplicity()
    {
        // Two equal markers before; after, one already moved to the new path and one still on the old: neither is
        // new. A third equal one is (multiplicity), and so is the same marker in a module the rename did not move.
        List<Entry> before = Arrays.asList(bsl(OLD_MODULE, "u", "m"), bsl(OLD_MODULE, "u", "m"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            bsl("CommonModules/Other/Module.bsl", "u", "m"), object("u9", "o")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        Report same = run(new Scripted(), before, Arrays.asList(bsl(NEW_MODULE, "u", "m"), bsl(OLD_MODULE, "u", "m"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            bsl("CommonModules/Other/Module.bsl", "u", "m"), object("u9", "o"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertFalse(same.incomplete());
        assertEquals(0, same.newMarkerCount());

        Report more = run(new Scripted(), before, Arrays.asList(bsl(NEW_MODULE, "u", "m"), bsl(OLD_MODULE, "u", "m"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            bsl(OLD_MODULE, "u", "m"), bsl("CommonModules/Other/Module.bsl", "u", "m"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            bsl("CommonModules/Other/Module.bsl", "u", "m"), object("u9", "o"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals(2, more.newMarkerCount());
    }

    @Test
    public void testRealRenameMapCancelsMarkersLeftOnTheOldModulePath()
    {
        Scripted env = new Scripted();
        env.reads.add(Arrays.asList(bsl("Catalogs/Catalog/Forms/Old/Module.bsl", "u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        env.reads.add(Arrays.asList(bsl("Catalogs/Catalog/Forms/Old/Module.bsl", "u", "m"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            bsl("Catalogs/Catalog/Forms/Renamed/Module.bsl", "u2", "n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, RenamedModulePaths.forRename("Catalog.Catalog.Form.Old", "Renamed")); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = observation.report(10_000L);
        assertEquals(1, report.newMarkerCount());
        assertEquals("n", report.newMarkers.get(0).message); //$NON-NLS-1$
    }

    @Test
    public void testPathKeyIgnoresCase()
    {
        Report report = run(new Scripted(), Arrays.asList(bsl("commonmodules/a/module.bsl", "u", "m")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Arrays.asList(bsl("CommonModules/A/Module.bsl", "u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(0, report.newMarkerCount());
    }

    @Test
    public void testBaselineReadFailureIsIncomplete()
    {
        Scripted env = new Scripted();
        env.reads.add(new IllegalStateException("boom")); //$NON-NLS-1$
        env.reads.add(Collections.<Entry> emptyList());
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, p -> p);
        Report report = observation.report(10_000L);
        assertTrue(report.incomplete());
        assertEquals(Reason.READ_FAILED, report.reason());
        assertNull(report.newMarkers);
        assertEquals(-1, report.newMarkerCount());
    }

    @Test
    public void testBaselineTimeoutIsPending()
    {
        Scripted env = new Scripted();
        env.reads.add(new WrittenObjectMarkers.ReadTimedOut("slow")); //$NON-NLS-1$
        env.reads.add(Collections.<Entry> emptyList());
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, p -> p);
        assertEquals(Reason.VALIDATION_PENDING, observation.report(10_000L).reason());
    }

    @Test
    public void testNoBaselineTakenIsIncomplete()
    {
        Scripted env = new Scripted();
        env.reads.add(Collections.<Entry> emptyList());
        Report report = Observation.of(env).report(1_000L);
        assertEquals(Reason.READ_FAILED, report.reason());
    }

    @Test
    public void testAfterReadFailures()
    {
        Scripted failing = new Scripted();
        failing.reads.add(Collections.<Entry> emptyList());
        failing.reads.add(new IllegalStateException("boom")); //$NON-NLS-1$
        Observation observation = Observation.of(failing);
        observation.takeBaseline(PROJECT, p -> p);
        Report failed = observation.report(10_000L);
        assertEquals(Reason.READ_FAILED, failed.reason());
        assertNull(failed.newMarkers);

        Scripted slow = new Scripted();
        slow.reads.add(Collections.<Entry> emptyList());
        slow.reads.add(new WrittenObjectMarkers.ReadTimedOut("slow")); //$NON-NLS-1$
        observation = Observation.of(slow);
        observation.takeBaseline(PROJECT, p -> p);
        assertEquals(Reason.VALIDATION_PENDING, observation.report(10_000L).reason());
    }

    @Test
    public void testIncompleteBranches()
    {
        Scripted off = new Scripted();
        off.autoBuilding = false;
        assertEquals(Reason.AUTO_BUILD_DISABLED, run(off, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());
        assertFalse(off.calls.contains("awaitBuild")); //$NON-NLS-1$

        Scripted unreadable = new Scripted();
        unreadable.autoBuildingFailure = new IllegalStateException("x"); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(unreadable, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted timedOut = new Scripted();
        timedOut.build = BuildUtils.BuildWait.TIMED_OUT;
        assertEquals(Reason.VALIDATION_PENDING,
            run(timedOut, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted failedBuild = new Scripted();
        failedBuild.build = BuildUtils.BuildWait.FAILED;
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(failedBuild, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted derivedPending = new Scripted();
        derivedPending.derived = BuildUtils.DerivedDataState.PENDING;
        assertEquals(Reason.VALIDATION_PENDING,
            run(derivedPending, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted unknownProbe = new Scripted();
        unknownProbe.validation = BuildUtils.Validation.UNKNOWN;
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(unknownProbe, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted stillPending = new Scripted();
        stillPending.validation = BuildUtils.Validation.PENDING;
        assertEquals(Reason.VALIDATION_PENDING,
            run(stillPending, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted disabled = new Scripted();
        disabled.skippedChecks = new SkippedChecks(true, List.of());
        assertEquals(Reason.CHECKS_DISABLED,
            run(disabled, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());
    }

    @Test
    public void testSkippedChecksLeaveNewErrorsUnknownInsteadOfZero()
    {
        for (SkippedChecks skipped : List.of(new SkippedChecks(false, List.of(PROJECT)),
            new SkippedChecks(true, List.of())))
        {
            Scripted env = new Scripted();
            env.skippedChecks = skipped;
            Report report = run(env, Collections.<Entry> emptyList(), Collections.<Entry> emptyList());

            assertEquals(Reason.CHECKS_DISABLED, report.reason());
            assertEquals(-1, report.newMarkerCount());
            String text = ProjectMarkerDiff.markdown(report);
            assertTrue(text, text.startsWith("EDT does not check what the rename changed: " + skipped.cause() //$NON-NLS-1$
                + ". New errors are unknown")); //$NON-NLS-1$
            assertTrue(text, text.contains("Seen so far: new markers unknown.")); //$NON-NLS-1$
            assertFalse(ProjectMarkerDiff.frontMatterLines(report).contains("newMarkerCount")); //$NON-NLS-1$
        }
    }

    @Test
    public void testBuildThatMovesDuringTheReadGivesAnotherPass()
    {
        Scripted env = new Scripted();
        // pass 1: mark at 0 events, after the read 1 event (a build ran); pass 2: quiet at 1
        env.snapshots.clear();
        env.snapshots.add(new BuildUtils.BuildWatch.Snapshot(0L, false, false));
        env.snapshots.add(new BuildUtils.BuildWatch.Snapshot(1L, false, false));
        env.snapshots.add(new BuildUtils.BuildWatch.Snapshot(1L, false, false));
        env.reads.add(Collections.<Entry> emptyList());
        env.reads.add(Collections.<Entry> emptyList());
        env.reads.add(Arrays.asList(object("u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, p -> p);
        Report report = observation.report(10_000L);
        assertFalse(report.incomplete());
        assertEquals(3, env.readCount);
        assertEquals(1, report.newMarkerCount());
    }

    @Test
    public void testValidationUnfinishedAtTheReadIsNotCompleteEvenWhenItFinishesBeforeTheClosingProbe()
    {
        Scripted env = new Scripted();
        // The build ended between the wait and the mark, derived validation is still running at the read and ends
        // before the closing probe: the watch is quiet, so only the probe BEFORE the read can tell the read is stale.
        env.validations.add(BuildUtils.Validation.PENDING);
        env.validations.add(BuildUtils.Validation.VALIDATED);
        env.reads.add(Collections.<Entry> emptyList());
        env.reads.add(Arrays.asList(object("stale", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        env.reads.add(Collections.<Entry> emptyList());
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, p -> p);
        Report report = observation.report(10_000L);
        // The stale read is not the answer: another pass read the validated list.
        assertEquals(3, env.readCount);
        assertEquals(0, report.newMarkerCount());

        Scripted never = new Scripted();
        never.validations.add(BuildUtils.Validation.PENDING);
        never.validations.add(BuildUtils.Validation.VALIDATED);
        never.validations.add(BuildUtils.Validation.PENDING);
        never.validations.add(BuildUtils.Validation.VALIDATED);
        never.validations.add(BuildUtils.Validation.PENDING);
        never.validations.add(BuildUtils.Validation.VALIDATED);
        Report stale = run(never, Collections.<Entry> emptyList(), Arrays.asList(object("stale", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(stale.incomplete());
        assertEquals(Reason.VALIDATION_PENDING, stale.reason());
    }

    @Test
    public void testFailedBuildWithTimeoutIsUnobservableNotPending()
    {
        Scripted derived = new Scripted();
        derived.derived = BuildUtils.DerivedDataState.PENDING;
        derived.snapshots.clear();
        derived.snapshots.add(new BuildUtils.BuildWatch.Snapshot(2L, false, true));
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(derived, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted build = new Scripted();
        build.build = BuildUtils.BuildWait.TIMED_OUT;
        build.snapshots.clear();
        build.snapshots.add(new BuildUtils.BuildWatch.Snapshot(2L, false, true));
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(build, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted noWatch = new Scripted();
        noWatch.derived = BuildUtils.DerivedDataState.PENDING;
        noWatch.watchFailure = new IllegalStateException("no watch"); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(noWatch, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());
    }

    @Test
    public void testBuildThatNeverSettlesIsPending()
    {
        Scripted env = new Scripted();
        env.snapshots.clear();
        env.snapshots.add(new BuildUtils.BuildWatch.Snapshot(1L, true, false));
        Report report = run(env, Collections.<Entry> emptyList(), Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
    }

    @Test
    public void testBuildThatFailedSinceTheRenameBeganIsUnobservable()
    {
        Scripted env = new Scripted();
        env.snapshots.clear();
        env.snapshots.add(new BuildUtils.BuildWatch.Snapshot(2L, false, true));
        Report report = run(env, Collections.<Entry> emptyList(), Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
    }

    @Test
    public void testNoBuildWatchIsUnobservableAndTheWatchIsClosed()
    {
        Scripted env = new Scripted();
        env.watchFailure = new IllegalStateException("no watch"); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE,
            run(env, Collections.<Entry> emptyList(), Collections.<Entry> emptyList()).reason());

        Scripted ok = new Scripted();
        run(ok, Collections.<Entry> emptyList(), Collections.<Entry> emptyList());
        assertEquals(1, ok.watchesOpened);
        assertEquals(1, ok.watchesClosed);
    }

    @Test
    public void testDescribeFailureDoesNotMakeReportIncomplete()
    {
        Scripted env = new Scripted();
        env.describeFailure = new IllegalStateException("no model"); //$NON-NLS-1$
        Report report = run(env, Collections.<Entry> emptyList(), Arrays.asList(object("u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(report.incomplete());
        assertEquals(1, report.newMarkerCount());
        assertEquals("", report.newMarkers.get(0).location); //$NON-NLS-1$
    }

    private static long timeoutOf(Scripted env, String call, int occurrence)
    {
        int seen = 0;
        for (String timeout : env.timeouts)
        {
            if (timeout.startsWith(call + '=') && seen++ == occurrence)
            {
                return Long.parseLong(timeout.substring(call.length() + 1));
            }
        }
        throw new AssertionError(call + " #" + occurrence + " not in " + env.timeouts); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testEveryStepOfTheReportGetsOnlyWhatIsLeftOfTheDeadline()
    {
        Scripted env = new Scripted();
        env.reads.add(Collections.<Entry> emptyList());
        env.reads.add(Arrays.asList(object("u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, path -> path);
        // The caller's budget is 10 s, 4 s of it are left for this report.
        Report report = observation.report(4_000L, 10_000L);
        assertFalse(report.incomplete());
        assertEquals(1, report.newMarkerCount());
        // The baseline read (before the change) keeps its own bound; everything after shares the remainder.
        assertEquals(ModuleMarkers.PROJECT_READ_MS, timeoutOf(env, "readProject", 0)); //$NON-NLS-1$
        for (String call : Arrays.asList("awaitBuild", "derivedData", "describe")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            long given = timeoutOf(env, call, 0);
            assertTrue(env.timeouts.toString(), given > 0 && given <= 4_000L);
        }
        long closingRead = timeoutOf(env, "readProject", 1); //$NON-NLS-1$
        assertTrue(env.timeouts.toString(), closingRead > 0 && closingRead <= 4_000L);
        // The sentence names the whole budget, not the remainder.
        assertEquals(10_000L, report.budgetMs);
    }

    @Test
    public void testReadAfterASpentWaitGetsTheReadFloorNotAFreshBudget()
    {
        Scripted env = new Scripted();
        env.reads.add(Collections.<Entry> emptyList());
        env.reads.add(Arrays.asList(object("u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        env.build = BuildUtils.BuildWait.TIMED_OUT;
        env.buildTakesMs = 1_100L;
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, path -> path);
        // 1 s left: the build wait takes all of it, so the closing read and the naming get only the floor.
        Report report = observation.report(1_000L, 10_000L);
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertEquals(1, report.newMarkerCount());
        // The remainder is measured against one deadline taken before the call, so a scheduling delay may trim it.
        long buildWait = timeoutOf(env, "awaitBuild", 0); //$NON-NLS-1$
        assertTrue(env.timeouts.toString(), buildWait > 0 && buildWait <= 1_000L);
        assertEquals(WrittenObjectMarkers.MIN_READ_MS, timeoutOf(env, "readProject", 1)); //$NON-NLS-1$
        assertEquals(WrittenObjectMarkers.MIN_READ_MS, timeoutOf(env, "describe", 0)); //$NON-NLS-1$
        assertTrue(ProjectMarkerDiff.sentence(report).contains("had not finished within 10s")); //$NON-NLS-1$
    }

    @Test
    public void testReportWithNothingLeftStartsNothingAndIsPending()
    {
        for (long left : new long[] { 0L, -5L, 999L })
        {
            Scripted env = new Scripted();
            env.reads.add(Collections.<Entry> emptyList());
            Observation observation = Observation.of(env);
            observation.takeBaseline(PROJECT, path -> path);
            env.calls.clear();
            Report report = observation.report(left, 10_000L);
            assertTrue(env.calls.toString(), env.calls.isEmpty());
            assertEquals(Reason.VALIDATION_PENDING, report.reason());
            assertEquals(-1, report.newMarkerCount());
            assertEquals(1, env.watchesClosed);
            String sentence = ProjectMarkerDiff.sentence(report);
            assertTrue(sentence, sentence.contains("was not waited for")); //$NON-NLS-1$
            assertTrue(sentence, sentence.contains("get_project_errors projectName=" + PROJECT)); //$NON-NLS-1$
            String front = ProjectMarkerDiff.frontMatterLines(report);
            assertEquals("markersIncomplete: true\nmarkersIncompleteReason: validationPending\n", front); //$NON-NLS-1$
        }
    }

    @Test
    public void testSkippedAndUiThreadReports()
    {
        Report skipped = Report.skipped(PROJECT);
        assertEquals("markersSkipped: true\n", ProjectMarkerDiff.frontMatterLines(skipped)); //$NON-NLS-1$
        assertTrue(ProjectMarkerDiff.sentence(skipped).contains("awaitMarkers=false")); //$NON-NLS-1$
        Report ui = Report.uiThread(PROJECT);
        assertEquals("markersIncomplete: true\nmarkersIncompleteReason: uiThread\n", //$NON-NLS-1$
            ProjectMarkerDiff.frontMatterLines(ui));
        assertTrue(ProjectMarkerDiff.sentence(ui).contains("UI thread")); //$NON-NLS-1$
        assertFalse(ProjectMarkerDiff.markdown(ui).contains("New markers (")); //$NON-NLS-1$
    }

    @Test
    public void testFrontMatterOfCompleteReport()
    {
        Report report = run(new Scripted(), Collections.<Entry> emptyList(), Arrays.asList(object("u", "m"))); //$NON-NLS-1$ //$NON-NLS-2$
        String lines = ProjectMarkerDiff.frontMatterLines(report);
        assertEquals("markersIncomplete: false\nnewMarkerCount: 1\n", lines); //$NON-NLS-1$
        assertFalse(lines.contains("markerCount: ")); //$NON-NLS-1$
    }

    @Test
    public void testFrontMatterOfUnknownBaselineHasNoCount()
    {
        Scripted env = new Scripted();
        env.reads.add(new IllegalStateException("x")); //$NON-NLS-1$
        env.reads.add(Collections.<Entry> emptyList());
        Observation observation = Observation.of(env);
        observation.takeBaseline(PROJECT, p -> p);
        String lines = ProjectMarkerDiff.frontMatterLines(observation.report(10_000L));
        assertFalse(lines.contains("newMarkerCount")); //$NON-NLS-1$
        assertTrue(lines.contains("markersIncompleteReason: readFailed")); //$NON-NLS-1$
    }

    @Test
    public void testMarkdownEscapesCellsAndCapsRows()
    {
        List<Entry> after = new ArrayList<>();
        after.add(bsl("CommonModules/A/Module.bsl", "u0", "a|b\nc")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (int i = 1; i < 25; i++)
        {
            after.add(bsl("CommonModules/A/Module.bsl", "u" + i, "m" + i)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        Report report = run(new Scripted(), Collections.<Entry> emptyList(), after);
        String md = ProjectMarkerDiff.markdown(report);
        assertTrue(md.contains("**New markers (25)** - showing 20")); //$NON-NLS-1$
        assertTrue(md.contains("| Severity | Check | Location | Line | Message |")); //$NON-NLS-1$
        // A module is named by its pair, never by its path.
        assertTrue(md, md.contains("| CommonModule.A Module |")); //$NON-NLS-1$
        assertFalse(md, md.contains("CommonModules/A")); //$NON-NLS-1$
        assertTrue(md.contains("a\\|b")); //$NON-NLS-1$
        assertFalse(md.contains("a|b\n")); //$NON-NLS-1$
        assertTrue(md.contains("parallel edits")); //$NON-NLS-1$
    }
}
