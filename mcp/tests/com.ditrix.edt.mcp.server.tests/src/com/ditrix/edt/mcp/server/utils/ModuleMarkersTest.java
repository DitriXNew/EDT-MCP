/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.Test;

import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Observation;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Reason;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Report;

/**
 * Tests the module marker report of {@code write_module_source} (issue #1067): the multiset matching of
 * {@code newMarkers}, the one {@link Observation} of a write - what a build event means in each interval of the
 * call - the {@code markersIncomplete} decision table and the published text. The platform is a scripted
 * {@link ModuleMarkers.Environment}; that EDT's validation really finishes is a live property the e2e suite
 * checks.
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

    /** The baseline of {@link #written} when the markers before the write could not be read. */
    private static final List<Entry> UNREADABLE = new ArrayList<>();

    /** A scripted platform. */
    private static final class Scripted implements ModuleMarkers.Environment
    {
        boolean autoBuilding = true;
        RuntimeException autoBuildingFailure;
        boolean validated = true;
        /** How many of the next {@link #validation} probes throw. */
        int validatedFailures;
        /** How many of the next {@link #validation} probes answer that the state could not be asked. */
        int unknownProbes;
        /**
         * A workspace build queued by a save; {@link #awaitBuild} clears it when the build ends, drained or
         * failed: a failed job has left the queue too.
         */
        boolean buildQueued;
        /** What the one build watch has counted: every state change of a build job since it was opened. */
        long events;
        /** Whether the watch has a build on record that ended canceled or failed and was not run again. */
        boolean buildFailed;
        /** Whether the watch saw a build moving whose end has not been notified yet. */
        boolean buildUnfinished;
        /** How many snapshots the watch was asked for; {@code snapshot#n} scripts a notification delivered right before the n-th. */
        int snapshots;
        RuntimeException snapshotFailure;
        int watchesOpened;
        int watchesClosed;
        /**
         * The platform calls in order: {@code watch}, {@code probe}, {@code awaitBuild}, {@code derivedData},
         * {@code read}. The snapshots of the watch are counted apart ({@link #snapshots}).
         */
        final List<String> calls = new ArrayList<>();
        /** What the workspace does around the n-th call of a step, keyed {@code step#n}. */
        private final Map<String, Runnable> during = new HashMap<>();
        /** One-shot: what the next read answers, outside the script below - the baseline of {@link #written}. */
        List<Entry> scriptedBaseline;
        /** The module file's revision; negative when it is out of sync with the disk. */
        long revision = 7L;
        /** Set while the write holds its modify rule: every wait, join or marker read is then a defect. */
        boolean underModifyRule;
        final List<String> blockedUnderRule = new ArrayList<>();
        BuildUtils.BuildWait build = BuildUtils.BuildWait.DRAINED;
        boolean derivedDataDone = true;
        /** When set, what the derived-data wait answers instead of {@link #derivedDataDone}. */
        BuildUtils.DerivedDataState derivedData;
        /** The derived-data wait answers nothing at all. */
        boolean derivedDataSilent;
        RuntimeException derivedDataFailure;
        RuntimeException checksDisabledFailure;
        List<Entry> after = new ArrayList<>();
        RuntimeException readFailure;
        boolean checksDisabled;
        int derivedDataWaits;
        final List<Long> derivedDataTimeouts = new ArrayList<>();
        final List<Long> readTimeouts = new ArrayList<>();
        boolean readTimesOut;

        /**
         * Scripts what the workspace does around the n-th call of a step: for a {@code probe} right after it has
         * answered, for every other step while it runs.
         */
        void during(String step, int nth, Runnable event)
        {
            during.put(step + '#' + nth, event);
        }

        /** @return how many times the step was called since the calls were last forgotten */
        int count(String step)
        {
            return Collections.frequency(calls, step);
        }

        private void step(String name)
        {
            calls.add(name);
            Runnable event = during.get(name + '#' + count(name));
            if (event != null)
            {
                event.run();
            }
        }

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
        public BuildUtils.Validation validation(String projectName)
        {
            BuildUtils.Validation answer =
                validated && !buildQueued ? BuildUtils.Validation.VALIDATED : BuildUtils.Validation.PENDING;
            boolean fails = validatedFailures > 0;
            boolean unknown = !fails && unknownProbes > 0;
            if (fails)
            {
                validatedFailures--;
            }
            if (unknown)
            {
                unknownProbes--;
            }
            step("probe"); //$NON-NLS-1$
            if (fails)
            {
                throw new IllegalStateException("probe failed"); //$NON-NLS-1$
            }
            return unknown ? BuildUtils.Validation.UNKNOWN : answer;
        }

        @Override
        public BuildUtils.BuildWatch watchBuilds()
        {
            watchesOpened++;
            step("watch"); //$NON-NLS-1$
            return new BuildUtils.BuildWatch()
            {
                @Override
                public BuildUtils.BuildWatch.Snapshot snapshot()
                {
                    snapshots++;
                    // A notification the job manager delivers exactly while the watch is asked: the watch is a
                    // monitor, so it is wholly applied before the answer is taken.
                    Runnable notified = during.get("snapshot#" + snapshots); //$NON-NLS-1$
                    if (notified != null)
                    {
                        notified.run();
                    }
                    if (snapshotFailure != null)
                    {
                        throw snapshotFailure;
                    }
                    return new BuildUtils.BuildWatch.Snapshot(events, buildUnfinished, buildFailed);
                }

                @Override
                public void close()
                {
                    watchesClosed++;
                }
            };
        }

        private void blocking(String what)
        {
            if (underModifyRule)
            {
                blockedUnderRule.add(what);
            }
        }

        @Override
        public BuildUtils.BuildWait awaitBuild(long timeoutMs)
        {
            blocking("awaitBuild"); //$NON-NLS-1$
            step("awaitBuild"); //$NON-NLS-1$
            if (build == BuildUtils.BuildWait.DRAINED || build == BuildUtils.BuildWait.FAILED)
            {
                buildQueued = false;
            }
            return build;
        }

        @Override
        public BuildUtils.DerivedDataState awaitDerivedData(String projectName, long timeoutMs)
        {
            blocking("awaitDerivedData"); //$NON-NLS-1$
            step("derivedData"); //$NON-NLS-1$
            derivedDataWaits++;
            derivedDataTimeouts.add(Long.valueOf(timeoutMs));
            if (derivedDataFailure != null)
            {
                throw derivedDataFailure;
            }
            if (derivedDataSilent)
            {
                return null;
            }
            if (derivedData != null)
            {
                return derivedData;
            }
            return derivedDataDone ? BuildUtils.DerivedDataState.COMPUTED : BuildUtils.DerivedDataState.PENDING;
        }

        @Override
        public List<Entry> read(String projectName, String modulePath, long timeoutMs)
        {
            if (scriptedBaseline != null)
            {
                List<Entry> scripted = scriptedBaseline;
                scriptedBaseline = null;
                if (scripted == UNREADABLE)
                {
                    throw new IllegalStateException("the baseline is unreadable"); //$NON-NLS-1$
                }
                return scripted;
            }
            blocking("read"); //$NON-NLS-1$
            step("read"); //$NON-NLS-1$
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
            if (checksDisabledFailure != null)
            {
                throw checksDisabledFailure;
            }
            return checksDisabled;
        }
    }

    /**
     * The notifications a build watch applies, each as ONE step - the way the real watch applies them under its
     * lock: a build that starts moving (scheduled, awake, sleeping, aboutToRun, running), one that ends well and
     * one that ends canceled.
     */
    private static Map<String, Consumer<Scripted>> notifications()
    {
        Map<String, Consumer<Scripted>> all = new LinkedHashMap<>();
        all.put("a build started moving", env -> { //$NON-NLS-1$
            env.events++;
            env.buildUnfinished = true;
        });
        all.put("a build ended well", env -> { //$NON-NLS-1$
            env.events++;
            env.buildUnfinished = false;
        });
        all.put("a build ended canceled", env -> { //$NON-NLS-1$
            env.events++;
            env.buildUnfinished = false;
            env.buildFailed = true;
        });
        return all;
    }

    /**
     * The part of a write before its modify rule: the build watch, opened first of all, then - once the call's
     * refusals have passed - the settle and the marker read.
     */
    private static Observation open(Scripted env, boolean moduleExists)
    {
        Observation observation = Observation.open(env);
        observation.takeBaseline(PROJECT, MODULE, moduleExists, () -> env.revision);
        return observation;
    }

    /** A whole write of an existing module up to the file write: {@link #open}, then the step under the rule. */
    private static List<Entry> baseline(Scripted env)
    {
        try (Observation observation = open(env, true))
        {
            confirmUnderModifyRule(env, observation);
            return observation.baseline();
        }
    }

    private static void confirmUnderModifyRule(Scripted env, Observation observation)
    {
        env.underModifyRule = true;
        try
        {
            observation.confirmBaseline();
        }
        finally
        {
            env.underModifyRule = false;
        }
    }

    /**
     * An existing module right after its file was written: the baseline read answered {@code before}
     * ({@code null}: it could not be read) and was confirmed under the rule. The calls so far are forgotten, so a
     * test scripts the steps of the report from 1.
     */
    private static Observation written(Scripted env, List<Entry> before)
    {
        env.scriptedBaseline = before == null ? UNREADABLE : before;
        Observation observation = open(env, true);
        env.scriptedBaseline = null;
        confirmUnderModifyRule(env, observation);
        env.calls.clear();
        return observation;
    }

    private static Report collect(Scripted env, List<Entry> before)
    {
        return written(env, before).report(BUDGET_MS, () -> true);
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
        try (Observation created = open(env, false))
        {
            assertTrue(created.baseline().isEmpty());
        }
        env.readFailure = new IllegalStateException("boom"); //$NON-NLS-1$
        assertNull(baseline(env));
        env.readFailure = null;
        env.readTimesOut = true;
        assertNull(baseline(env));
    }

    @Test
    public void aBaselineTakenWhileEdtIsStillValidatingIsUnknown()
    {
        Scripted env = new Scripted();
        env.validated = false;
        env.after = Arrays.asList(entry("a", "m", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(env));
        assertTrue(env.readTimeouts.isEmpty());
        // A module that does not exist yet has no markers to be unvalidated.
        try (Observation created = open(env, false))
        {
            assertTrue(created.baseline().isEmpty());
        }
    }

    @Test
    public void aBuildQueuedBeforeTheWriteIsAwaitedSoTheBaselineIsKnownAndNewMarkersCount()
    {
        Scripted env = new Scripted();
        env.buildQueued = true;
        Entry old = entry("a", "old", 1); //$NON-NLS-1$ //$NON-NLS-2$
        env.after = Arrays.asList(old);
        List<Entry> before = baseline(env);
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
        assertNull(baseline(env));
        assertEquals(0, env.derivedDataWaits);
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void aBuildThatFailsBeforeTheWriteLeavesTheBaselineUnknownThoughTheQueueIsEmptyAgain()
    {
        // The failed job has left the queue and the derived data it never fed still reads idle: a second probe
        // would say "validated" and the stale markers would be read.
        Scripted env = new Scripted();
        env.buildQueued = true;
        env.build = BuildUtils.BuildWait.FAILED;
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(env));
        assertEquals("the failed settle is final: the queue is not probed again", 1, env.count("probe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the queue is empty again, so only the settle's own outcome can tell", //$NON-NLS-1$
            BuildUtils.Validation.VALIDATED, env.validation(PROJECT));
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void aSettleWhoseDerivedDataDoesNotCompleteLeavesTheBaselineUnknown()
    {
        Scripted env = new Scripted();
        env.buildQueued = true;
        env.derivedDataDone = false;
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(env));
        assertEquals(1, env.derivedDataWaits);
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void aValidationProbeThatThrowsLeavesTheBaselineUnknownEvenIfALaterOneWouldPass()
    {
        Scripted env = new Scripted();
        env.validatedFailures = 1;
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(env));
        assertEquals(1, env.count("probe")); //$NON-NLS-1$
        assertEquals(0, env.count("awaitBuild")); //$NON-NLS-1$
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void aBuildQueuedRightAfterTheSettleLeavesTheBaselineUnknown()
    {
        // The settle ends well, but the probe taken after it finds EDT not validated again.
        Scripted env = new Scripted();
        env.validated = false;
        assertNull(baseline(env));
        assertEquals(1, env.derivedDataWaits);
        assertTrue(env.readTimeouts.isEmpty());
        assertEquals(env.watchesOpened, env.watchesClosed);
    }

    @Test
    public void nothingIsAwaitedBeforeAWriteWhenEdtIsAlreadyValidatedOrTheModuleIsNew()
    {
        Scripted env = new Scripted();
        assertNotNull(baseline(env));
        env.validated = false;
        open(env, false).close();
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void theBaselineIsReadBeforeTheModifyRuleAndConfirmingItNeitherWaitsNorReads()
    {
        Scripted env = new Scripted();
        Entry old = entry("a", "old", 1); //$NON-NLS-1$ //$NON-NLS-2$
        env.after = Arrays.asList(old);
        Observation observation = open(env, true);
        assertEquals("the one bounded read happens before the rule", 1, env.readTimeouts.size()); //$NON-NLS-1$
        confirmUnderModifyRule(env, observation);
        assertEquals(Collections.<String> emptyList(), env.blockedUnderRule);
        assertEquals(1, env.readTimeouts.size());
        assertEquals(Arrays.asList(old), observation.baseline());
        observation.close();
    }

    @Test
    public void aBaselineThatWasNotConfirmedUnderTheRuleIsUnknown()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = open(env, true);
        assertNull(observation.baseline());
        observation.close();
        assertNull(observation.baseline());
    }

    @Test
    public void aModuleSavedBetweenTheBaselineReadAndTheWriteLeavesTheBaselineUnknown()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = open(env, true);
        env.revision++;
        confirmUnderModifyRule(env, observation);
        assertNull(observation.baseline());
        assertEquals(Collections.<String> emptyList(), env.blockedUnderRule);
        observation.close();
    }

    @Test
    public void aBuildSeenBetweenTheBaselineReadAndTheWriteLeavesTheBaselineUnknown()
    {
        // A build scheduled and finished while the read ran or the rule was waited for: the queue is empty and
        // the derived data idle again under the rule, only the watch has counted it.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = open(env, true);
        env.events++;
        confirmUnderModifyRule(env, observation);
        assertNull(observation.baseline());
        observation.close();
    }

    @Test
    public void aSaveStillBeingValidatedAtTheWriteLeavesTheBaselineUnknown()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = open(env, true);
        env.buildQueued = true;
        confirmUnderModifyRule(env, observation);
        assertNull(observation.baseline());
        assertEquals(Collections.<String> emptyList(), env.blockedUnderRule);
        observation.close();
    }

    @Test
    public void aProbeThatThrowsOrCannotBeAskedUnderTheRuleLeavesTheBaselineUnknown()
    {
        Scripted env = new Scripted();
        Observation thrown = open(env, true);
        env.validatedFailures = 1;
        confirmUnderModifyRule(env, thrown);
        assertNull(thrown.baseline());
        assertEquals("the watch stays open for the report", 0, env.watchesClosed); //$NON-NLS-1$
        thrown.close();
        Observation unasked = open(env, true);
        env.unknownProbes = 1;
        confirmUnderModifyRule(env, unasked);
        assertNull(unasked.baseline());
        unasked.close();
        assertEquals(env.watchesOpened, env.watchesClosed);
    }

    @Test
    public void aModuleOutOfSyncWithTheDiskHasAnUnknownBaselineAndIsNotRead()
    {
        // EDT validated a text other than the one on disk the write starts from.
        Scripted env = new Scripted();
        env.revision = -1L;
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(env));
        assertTrue(env.readTimeouts.isEmpty());
        assertEquals(env.watchesOpened, env.watchesClosed);
    }

    @Test
    public void automaticBuildOffOrUnreadableLeavesTheBaselineUnknownWithoutWaitingOrReading()
    {
        // With automatic build off an earlier save was never handed to a build: the ready markers are not the
        // ones of the text on disk, however idle EDT looks.
        Scripted env = new Scripted();
        env.autoBuilding = false;
        env.buildQueued = true;
        assertNull(baseline(env));
        env.autoBuilding = true;
        env.autoBuildingFailure = new IllegalStateException("no workspace"); //$NON-NLS-1$
        assertNull(baseline(env));
        assertEquals(0, env.derivedDataWaits);
        assertTrue(env.readTimeouts.isEmpty());
        assertEquals(0, env.count("probe")); //$NON-NLS-1$
        assertEquals(env.watchesOpened, env.watchesClosed);
    }

    @Test
    public void theOneBuildWatchIsOpenedBeforeTheFirstProbeAndClosedOnlyAfterTheFinalRead()
    {
        Scripted env = new Scripted();
        Observation observation = open(env, true);
        assertEquals("the watch precedes the first probe and the read", //$NON-NLS-1$
            Arrays.asList("watch", "probe", "read"), env.calls); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        confirmUnderModifyRule(env, observation);
        assertEquals("confirming the baseline keeps the watch open", 0, env.watchesClosed); //$NON-NLS-1$
        env.during("read", 2, () -> assertEquals("still open at the final read", 0, env.watchesClosed)); //$NON-NLS-1$ //$NON-NLS-2$
        observation.report(BUDGET_MS, () -> true);
        assertEquals(2, env.count("read")); //$NON-NLS-1$
        assertEquals("one watch for the whole call", 1, env.watchesOpened); //$NON-NLS-1$
        assertEquals(1, env.watchesClosed);
        // A write refused under the rule, or failed, never reports: closing alone stops the watch.
        Observation refused = open(env, true);
        refused.close();
        refused.close();
        assertEquals(2, env.watchesOpened);
        assertEquals(2, env.watchesClosed);
        // A new module is watched too - its report needs the watch - and an opted-out report watches nothing.
        Observation created = open(env, false);
        created.confirmBaseline();
        created.close();
        assertEquals(3, env.watchesOpened);
        assertEquals(3, env.watchesClosed);
        Observation.unobserved().confirmBaseline();
        assertNull(Observation.unobserved().baseline());
        Observation.unobserved().close();
        assertEquals(3, env.watchesOpened);
    }

    @Test
    public void aBuildThatCameAndWentRightAfterTheFirstQuietProbeLeavesTheBaselineUnknown()
    {
        // Codex 4748076558: the first probe finds the project validated, then a save's build is scheduled and ends
        // canceled. The queue is empty and the derived data idle again, so every later probe passes and no settle
        // runs; only a watch that was already open at that probe has counted the build.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        env.during("probe", 1, () -> env.events += 2); //$NON-NLS-1$
        assertNull(baseline(env));
        assertEquals(0, env.count("awaitBuild")); //$NON-NLS-1$
        assertEquals("the probe passed: only the count told", 1, env.count("probe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("and the markers, which may predate that build, were not read", env.readTimeouts.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aBuildThatFailedBetweenTheOpeningAndTheBaselineMarkLeavesTheBaselineUnknown()
    {
        // The mark is taken after it, so the count does not tell; the watch has the failed build on its record.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        env.during("watch", 1, () -> { //$NON-NLS-1$
            env.events += 2;
            env.buildFailed = true;
        });
        assertNull(baseline(env));
        assertTrue(env.readTimeouts.isEmpty());
        // A build that ended well there has validated what it was given: the baseline stands.
        Scripted well = new Scripted();
        well.during("watch", 1, () -> well.events += 2); //$NON-NLS-1$
        assertNotNull(baseline(well));
    }

    @Test
    public void aBuildThatFailedDuringTheSettleLeavesTheBaselineUnknownThoughTheSettleEndedWell()
    {
        // It ran while the settle was waiting for the derived data, so the build wait never joined it.
        Scripted env = new Scripted();
        env.buildQueued = true;
        env.during("derivedData", 1, () -> { //$NON-NLS-1$
            env.events += 2;
            env.buildFailed = true;
        });
        assertNull(baseline(env));
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void aBuildWhoseEndIsNotNotifiedYetLeavesTheBaselineUnknownThoughTheQueueIsEmpty()
    {
        // The job has left the queue, so the probe passes, but its outcome is not on the watch's record yet.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        env.buildUnfinished = true;
        assertNull(baseline(env));
        assertTrue(env.readTimeouts.isEmpty());
        // The same when the build was seen starting only after the markers were read.
        Scripted late = new Scripted();
        Observation observation = open(late, true);
        late.buildUnfinished = true;
        confirmUnderModifyRule(late, observation);
        assertNull(observation.baseline());
        observation.close();
    }

    @Test
    public void aNotificationDeliveredWhileTheWatchIsAskedBeforeTheBaselineReadLeavesTheBaselineUnknown()
    {
        // Codex 4748943045 and 4749840526: the watch used to be asked for its count, its unfinished builds and its
        // failed builds one by one, and a notification delivered between two of the questions was seen by neither.
        // It is asked ONCE now, and a notification delivered exactly then is wholly in the answer - whichever it is.
        for (Map.Entry<String, Consumer<Scripted>> notification : notifications().entrySet())
        {
            Scripted env = new Scripted();
            env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
            // Snapshot 1 is the mark; snapshot 2 closes the probe, right before the markers would be read.
            env.during("snapshot", 2, () -> notification.getValue().accept(env)); //$NON-NLS-1$
            assertNull(notification.getKey(), baseline(env));
            assertTrue(notification.getKey(), env.readTimeouts.isEmpty());
            assertEquals(notification.getKey(), 2, env.snapshots);
        }
    }

    @Test
    public void aNotificationDeliveredWhileTheWatchIsAskedUnderTheRuleLeavesTheBaselineUnknown()
    {
        for (Map.Entry<String, Consumer<Scripted>> notification : notifications().entrySet())
        {
            Scripted env = new Scripted();
            env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
            // Snapshots 1 and 2 belong to the baseline read; snapshot 3 is the one under the modify rule.
            env.during("snapshot", 3, () -> notification.getValue().accept(env)); //$NON-NLS-1$
            assertNull(notification.getKey(), baseline(env));
            assertEquals("the markers were read: only the confirmation told", 1, env.readTimeouts.size()); //$NON-NLS-1$
            assertEquals(notification.getKey(), 3, env.snapshots);
            assertTrue(notification.getKey(), env.blockedUnderRule.isEmpty());
        }
    }

    @Test
    public void aNotificationDeliveredWhileTheWatchIsAskedAfterTheFinalReadMakesThePassRepeat()
    {
        // Of each pass the first snapshot is its mark and the second closes its read. A build that starts moving
        // exactly then is waited for by the next pass.
        Scripted started = new Scripted();
        Observation first = written(started, Collections.<Entry> emptyList());
        started.during("snapshot", started.snapshots + 2, () -> { //$NON-NLS-1$
            started.events++;
            started.buildUnfinished = true;
            started.buildQueued = true;
        });
        started.during("awaitBuild", 2, () -> { //$NON-NLS-1$
            started.events += 2;
            started.buildUnfinished = false;
        });
        assertFalse(first.report(BUDGET_MS, () -> true).incomplete());
        assertEquals(2, started.count("read")); //$NON-NLS-1$
        // One that ends well exactly then has validated what it was given, but the list just read may predate it.
        Scripted ended = new Scripted();
        Observation second = written(ended, Collections.<Entry> emptyList());
        ended.buildUnfinished = true;
        ended.during("snapshot", ended.snapshots + 2, () -> { //$NON-NLS-1$
            ended.events++;
            ended.buildUnfinished = false;
        });
        assertFalse(second.report(BUDGET_MS, () -> true).incomplete());
        assertEquals(2, ended.count("read")); //$NON-NLS-1$
        // One that ends canceled exactly then is on record with its outcome: never complete, and not "pending".
        Scripted canceled = new Scripted();
        Observation third = written(canceled, Collections.<Entry> emptyList());
        canceled.buildUnfinished = true;
        canceled.during("snapshot", canceled.snapshots + 2, () -> { //$NON-NLS-1$
            canceled.events++;
            canceled.buildUnfinished = false;
            canceled.buildFailed = true;
        });
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, third.report(BUDGET_MS, () -> true).reason());
        assertEquals("the pass after it found the failure standing", 2, canceled.count("read")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theWatchIsOpenedFirstOfAllAndABuildThatFailedWhileTheWriteWasPlannedCostsTheBaseline()
    {
        // Codex 4749840539: the watch used to be opened together with the baseline, after the first plan. A save
        // made after the call began whose build ended canceled while the plan ran had left the queue by then, so
        // the stale markers passed as the baseline and that save's markers were counted as this write's.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = Observation.open(env);
        assertEquals("opening only starts to listen: nothing is probed, waited for or read", //$NON-NLS-1$
            Arrays.asList("watch"), env.calls); //$NON-NLS-1$
        assertEquals(0, env.snapshots);
        assertNull("there is no baseline before it is taken", observation.baseline()); //$NON-NLS-1$
        // The request is checked and the write planned; meanwhile the save is built and its build ends canceled.
        env.events += 2;
        env.buildFailed = true;
        observation.takeBaseline(PROJECT, MODULE, true, () -> env.revision);
        confirmUnderModifyRule(env, observation);
        assertNull(observation.baseline());
        assertTrue("the stale markers were not even read", env.readTimeouts.isEmpty()); //$NON-NLS-1$
        assertEquals("the queue is empty again: only the watch that was already listening told", //$NON-NLS-1$
            BuildUtils.Validation.VALIDATED, env.validation(PROJECT));
        // The build this write requests runs the same job again and ends well: the list is complete, and nothing
        // says which of its markers are new.
        env.calls.clear();
        env.buildQueued = true;
        env.during("awaitBuild", 1, () -> { //$NON-NLS-1$
            env.events += 3;
            env.buildFailed = false;
        });
        Report report = observation.report(BUDGET_MS, () -> true);
        assertFalse(report.incomplete());
        assertEquals(1, report.markerCount());
        assertEquals(-1, report.newMarkerCount());
        assertEquals(1, env.watchesClosed);
        // A call refused before its baseline waits for nothing and reads nothing; closing it stops the watch.
        Scripted refused = new Scripted();
        Observation.open(refused).close();
        assertEquals(Arrays.asList("watch"), refused.calls); //$NON-NLS-1$
        assertEquals(1, refused.watchesClosed);
    }

    @Test
    public void aDerivedDataWaitThatCouldNotBeMadeIsUnobservableAndOnlyADeadlineIsPending()
    {
        // Codex 4749840532: the wait answered a boolean, so a project that disappeared, a missing derived-data
        // manager and a platform call that threw all read as "not finished in time" - which the e2e suite skips.
        Scripted gone = new Scripted();
        gone.derivedData = BuildUtils.DerivedDataState.UNOBSERVABLE;
        Report report = collect(gone, Collections.<Entry> emptyList());
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals("waiting longer is not what was missing: no second pass", 1, gone.derivedDataWaits); //$NON-NLS-1$
        assertTrue(ModuleMarkers.sentence(report).contains("could not be observed")); //$NON-NLS-1$
        Scripted thrown = new Scripted();
        thrown.derivedDataFailure = new IllegalStateException("disposed"); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, collect(thrown, Collections.<Entry> emptyList()).reason());
        Scripted silent = new Scripted();
        silent.derivedDataSilent = true;
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, collect(silent, Collections.<Entry> emptyList()).reason());
        Scripted late = new Scripted();
        late.derivedData = BuildUtils.DerivedDataState.PENDING;
        assertEquals(Reason.VALIDATION_PENDING, collect(late, Collections.<Entry> emptyList()).reason());
        // Before the write either leaves the baseline unknown, and neither is probed past.
        for (BuildUtils.DerivedDataState state : Arrays.asList(BuildUtils.DerivedDataState.UNOBSERVABLE,
            BuildUtils.DerivedDataState.PENDING))
        {
            Scripted settle = new Scripted();
            settle.buildQueued = true;
            settle.derivedData = state;
            settle.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(state.name(), baseline(settle));
            assertEquals(state.name(), 1, settle.count("probe")); //$NON-NLS-1$
            assertTrue(state.name(), settle.readTimeouts.isEmpty());
        }
    }

    @Test
    public void theBoundedDerivedDataWaitMapsOnlyADeadlineToPending()
    {
        BuildUtils.DerivedDataState computed = BuildUtils.DerivedDataState.COMPUTED;
        BuildUtils.DerivedDataState pending = BuildUtils.DerivedDataState.PENDING;
        BuildUtils.DerivedDataState unobservable = BuildUtils.DerivedDataState.UNOBSERVABLE;
        // The job returned: the wait's own answer stands - and no answer is not "computed".
        assertEquals(computed, ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.COMPLETED, null), computed));
        assertEquals(pending, ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.COMPLETED, null), pending));
        assertEquals(unobservable,
            ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.COMPLETED, null), unobservable));
        assertEquals(unobservable, ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.COMPLETED, null), null));
        // The job threw, was interrupted or never ran: nothing was asked, whatever the holder says.
        assertEquals(unobservable, ModuleMarkers.derivedDataState(
            ended(BoundedJob.Outcome.COMPLETED, new IllegalStateException("boom")), computed)); //$NON-NLS-1$
        assertEquals(unobservable, ModuleMarkers.derivedDataState(
            ended(BoundedJob.Outcome.INTERRUPTED, new InterruptedException()), null));
        assertEquals(unobservable, ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.NOT_RUN, null), null));
        // Only the deadline is "not yet".
        assertEquals(pending, ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.TIMED_OUT, null), null));
        assertEquals(pending,
            ModuleMarkers.derivedDataState(ended(BoundedJob.Outcome.TIMED_OUT_BEFORE_START, null), null));
    }

    private static BoundedJob.Result ended(BoundedJob.Outcome outcome, Throwable failure)
    {
        return new BoundedJob.Result(outcome, 1L, failure);
    }

    @Test
    public void aBuildWaitThatWasCutShortIsUnobservableAndOnlyADeadlineIsPending()
    {
        for (BuildUtils.BuildWait cut : Arrays.asList(BuildUtils.BuildWait.FAILED, BuildUtils.BuildWait.SUSPENDED,
            BuildUtils.BuildWait.INTERRUPTED))
        {
            Scripted env = new Scripted();
            Observation observation = written(env, Collections.<Entry> emptyList());
            env.build = cut;
            Report report = observation.report(BUDGET_MS, () -> true);
            assertEquals(cut.name(), Reason.VALIDATION_UNOBSERVABLE, report.reason());
            assertEquals(cut.name(), 0, env.count("derivedData")); //$NON-NLS-1$
            assertEquals("the markers seen so far are still read", 1, env.count("read")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Scripted late = new Scripted();
        late.build = BuildUtils.BuildWait.TIMED_OUT;
        assertEquals(Reason.VALIDATION_PENDING, collect(late, Collections.<Entry> emptyList()).reason());
    }

    @Test
    public void aChecksSwitchOrAWatchThatCannotBeReadIsUnobservableNeverComplete()
    {
        Scripted env = new Scripted();
        env.checksDisabledFailure = new IllegalStateException("no property"); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, collect(env, Collections.<Entry> emptyList()).reason());
        Scripted blind = new Scripted();
        Observation observation = written(blind, Collections.<Entry> emptyList());
        blind.snapshotFailure = new IllegalStateException("disposed"); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, observation.report(BUDGET_MS, () -> true).reason());
        assertEquals("what is seen so far is still read", 1, blind.count("read")); //$NON-NLS-1$ //$NON-NLS-2$
        Scripted before = new Scripted();
        before.snapshotFailure = new IllegalStateException("disposed"); //$NON-NLS-1$
        before.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(before));
        assertTrue(before.readTimeouts.isEmpty());
    }

    @Test
    public void aFailedBuildThatStandsWhenThePassesRunOutIsUnobservableNotPending()
    {
        // Other builds keep coming and going around every read, so no pass finds the watch quiet. One build ended
        // canceled and nothing is on its way to run it again: more time would not have made the list complete.
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.during("read", 1, () -> { //$NON-NLS-1$
            env.events += 2;
            env.buildFailed = true;
        });
        for (int pass = 2; pass <= Observation.MAX_CLOSING_PASSES; pass++)
        {
            env.during("read", pass, () -> env.events += 2); //$NON-NLS-1$
        }
        Report report = observation.report(BUDGET_MS, () -> true);
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals(Observation.MAX_CLOSING_PASSES, env.count("read")); //$NON-NLS-1$
        // An interrupted build that has rescheduled itself is on its way: that one is "not yet".
        Scripted again = new Scripted();
        Observation second = written(again, Collections.<Entry> emptyList());
        again.during("read", 1, () -> { //$NON-NLS-1$
            again.events += 2;
            again.buildFailed = true;
        });
        for (int pass = 2; pass < Observation.MAX_CLOSING_PASSES; pass++)
        {
            again.during("read", pass, () -> again.events += 2); //$NON-NLS-1$
        }
        again.during("read", Observation.MAX_CLOSING_PASSES, () -> { //$NON-NLS-1$
            again.events++;
            again.buildUnfinished = true;
        });
        assertEquals(Reason.VALIDATION_PENDING, second.report(BUDGET_MS, () -> true).reason());
    }

    @Test
    public void aProbeThatCouldNotBeAskedIsFinalAndIsNeverWaitedOnAndAskedAgain()
    {
        // Codex 4748076580: a probe that failed used to read as "not validated yet", so the settle ran and the
        // probe after it could pass. UNKNOWN is an answer of its own: nothing waits and nothing is asked again.
        Scripted env = new Scripted();
        env.unknownProbes = 1;
        env.after = Arrays.asList(entry("a", "old", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(baseline(env));
        assertEquals(1, env.count("probe")); //$NON-NLS-1$
        assertEquals(0, env.count("awaitBuild")); //$NON-NLS-1$
        assertEquals(0, env.derivedDataWaits);
        assertTrue(env.readTimeouts.isEmpty());
        assertEquals("a later probe would have passed", BuildUtils.Validation.VALIDATED, env.validation(PROJECT)); //$NON-NLS-1$
    }

    @Test
    public void aProbeThatCouldNotBeAskedAfterTheSettleLeavesTheBaselineUnknown()
    {
        Scripted env = new Scripted();
        env.buildQueued = true;
        env.during("probe", 1, () -> env.unknownProbes = 1); //$NON-NLS-1$
        assertNull(baseline(env));
        assertEquals(2, env.count("probe")); //$NON-NLS-1$
        assertTrue(env.readTimeouts.isEmpty());
    }

    @Test
    public void buildEventsAreExpectedDuringTheSettleAndAfterTheWriteAndCostTheBaselineInBetween()
    {
        // From the opening to the baseline mark (the settle of an earlier save) and from the write to the closing
        // mark (the build of this write) events are expected: the report is exact.
        Scripted env = new Scripted();
        Entry old = entry("a", "old", 1); //$NON-NLS-1$ //$NON-NLS-2$
        env.after = Arrays.asList(old);
        env.buildQueued = true;
        env.during("awaitBuild", 1, () -> env.events += 3); //$NON-NLS-1$
        Observation observation = open(env, true);
        confirmUnderModifyRule(env, observation);
        assertEquals("the events of the settle do not cost the baseline", Arrays.asList(old), observation.baseline()); //$NON-NLS-1$
        env.events++;
        env.buildQueued = true;
        env.during("awaitBuild", 2, () -> env.events += 3); //$NON-NLS-1$
        env.after = Arrays.asList(old, entry("b", "fresh", 2)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = observation.report(BUDGET_MS, () -> true);
        assertFalse(report.incomplete());
        assertEquals(1, report.newMarkerCount());
        assertEquals("the baseline read and one closing read", 2, env.count("read")); //$NON-NLS-1$ //$NON-NLS-2$
        // From the baseline mark to the write one event costs the baseline, wherever it falls: right after the
        // probe, or while the markers are read.
        for (String step : Arrays.asList("probe", "read")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Scripted moved = new Scripted();
            moved.during(step, 1, () -> moved.events++);
            assertNull(step, baseline(moved));
        }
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
    public void aBuildThatFailedBetweenTheWriteAndTheReportIsUnobservableThoughTheQueueIsEmptyAgain()
    {
        // The adopted-module step runs between the write and the report: a build that was scheduled, ran and ended
        // canceled meanwhile has left the queue. The watch was open all along and has it on its record.
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.events += 4;
        env.buildFailed = true;
        Report report = observation.report(BUDGET_MS, () -> true);
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals("nothing is moving that could make up for it: no second pass", 1, env.count("read")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aBuildThatEndedWellBetweenTheWriteAndTheReportLeavesItComplete()
    {
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.events += 4;
        Report report = observation.report(BUDGET_MS, () -> true);
        assertFalse(report.incomplete());
        assertEquals(0, report.newMarkerCount());
    }

    @Test
    public void aCanceledBuildThatRunsAgainAndEndsWellLeavesTheReportComplete()
    {
        // An auto-build interrupted by another workspace operation ends canceled and reschedules itself.
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.events += 4;
        env.buildFailed = true;
        env.buildQueued = true;
        env.during("awaitBuild", 1, () -> { //$NON-NLS-1$
            env.events += 3;
            env.buildFailed = false;
        });
        assertFalse(observation.report(BUDGET_MS, () -> true).incomplete());
        assertEquals(1, env.count("read")); //$NON-NLS-1$
    }

    @Test
    public void aBuildWhoseEndIsNotNotifiedYetMakesThePassRepeatUntilItsOutcomeIsOnRecord()
    {
        // The job has left the queue, so the build wait and both probes pass; its outcome arrives a moment later.
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.buildUnfinished = true;
        env.during("awaitBuild", 2, () -> { //$NON-NLS-1$
            env.events++;
            env.buildUnfinished = false;
        });
        assertFalse(observation.report(BUDGET_MS, () -> true).incomplete());
        assertEquals(2, env.count("read")); //$NON-NLS-1$
        // An outcome that turns out canceled is unobservable, as any failed build is.
        Scripted failed = new Scripted();
        Observation second = written(failed, Collections.<Entry> emptyList());
        failed.buildUnfinished = true;
        failed.during("awaitBuild", 2, () -> { //$NON-NLS-1$
            failed.events++;
            failed.buildUnfinished = false;
            failed.buildFailed = true;
        });
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, second.report(BUDGET_MS, () -> true).reason());
    }

    @Test
    public void aBuildQueuedAfterTheBuildWaitIsWaitedForBeforeTheReportIsComplete()
    {
        // Codex 4748076571: the build wait has drained, then the save of another module queues a sleeping build.
        // The derived data stays idle until that build runs, so its wait returns at once and the markers read are
        // the ones from before that build.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "stale", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.during("derivedData", 1, () -> { //$NON-NLS-1$
            env.events++;
            env.buildQueued = true;
        });
        env.during("awaitBuild", 2, () -> { //$NON-NLS-1$
            env.events += 3;
            env.after = Arrays.asList(entry("b", "fresh", 2)); //$NON-NLS-1$ //$NON-NLS-2$
        });
        Report report = observation.report(BUDGET_MS, () -> true);
        assertFalse(report.incomplete());
        assertEquals("the second build was waited for", 2, env.count("awaitBuild")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, report.markerCount());
        assertEquals("fresh", report.markers.get(0).message); //$NON-NLS-1$
    }

    @Test
    public void aBuildThatCameAndWentDuringTheFinalReadMakesThePassRepeat()
    {
        // The queue is empty and the derived data idle before the read and after it: only the count tells.
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "stale", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.during("read", 1, () -> { //$NON-NLS-1$
            env.events += 4;
            env.after = Arrays.asList(entry("b", "fresh", 2)); //$NON-NLS-1$ //$NON-NLS-2$
        });
        Report report = observation.report(BUDGET_MS, () -> true);
        assertFalse(report.incomplete());
        assertEquals(2, env.count("read")); //$NON-NLS-1$
        assertEquals("fresh", report.markers.get(0).message); //$NON-NLS-1$
    }

    @Test
    public void edtBusyAgainRightAfterTheFinalReadMakesThePassRepeat()
    {
        // A change of the model reaches the derived data without a build: only the probe after the read sees it.
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.during("read", 1, () -> env.validated = false); //$NON-NLS-1$
        env.during("derivedData", 2, () -> env.validated = true); //$NON-NLS-1$
        assertFalse(observation.report(BUDGET_MS, () -> true).incomplete());
        assertEquals(2, env.count("read")); //$NON-NLS-1$
    }

    @Test
    public void buildsThatKeepArrivingLeaveTheReportPendingAfterTheLastPass()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "m", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Observation observation = written(env, Collections.<Entry> emptyList());
        for (int pass = 1; pass <= Observation.MAX_CLOSING_PASSES + 1; pass++)
        {
            env.during("read", pass, () -> env.events++); //$NON-NLS-1$
        }
        Report report = observation.report(BUDGET_MS, () -> true);
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertEquals(Observation.MAX_CLOSING_PASSES, env.count("read")); //$NON-NLS-1$
        assertEquals(Observation.MAX_CLOSING_PASSES, env.count("awaitBuild")); //$NON-NLS-1$
        assertEquals("what was seen so far is still reported", 1, report.markerCount()); //$NON-NLS-1$
    }

    @Test
    public void aBudgetTooShortForAnotherUsefulWaitIsNotSpentOnAnotherPass()
    {
        // 1.2 s lets the first pass wait; 0.3 s later less than one useful wait (1 s) is left for a second pass.
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.during("derivedData", 1, () -> { //$NON-NLS-1$
            try
            {
                Thread.sleep(300L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        });
        env.during("read", 1, () -> env.events++); //$NON-NLS-1$
        Report report = observation.report(1_200L, () -> true);
        assertEquals(Reason.VALIDATION_PENDING, report.reason());
        assertEquals(1, env.count("read")); //$NON-NLS-1$
    }

    @Test
    public void aProbeThatCouldNotBeAskedAfterTheWriteIsUnobservableAndIsNotRepeated()
    {
        Scripted env = new Scripted();
        Observation observation = written(env, Collections.<Entry> emptyList());
        env.unknownProbes = 1;
        Report report = observation.report(BUDGET_MS, () -> true);
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals(1, env.count("awaitBuild")); //$NON-NLS-1$
        assertEquals(1, env.count("read")); //$NON-NLS-1$
        // The same for the probe after the read.
        Scripted late = new Scripted();
        Observation second = written(late, Collections.<Entry> emptyList());
        late.during("read", 1, () -> late.unknownProbes = 1); //$NON-NLS-1$
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, second.report(BUDGET_MS, () -> true).reason());
        assertEquals(1, late.count("read")); //$NON-NLS-1$
    }

    @Test
    public void aWatchThatCouldNotBeOpenedLeavesTheBaselineUnknownAndTheReportUnobservable()
    {
        Scripted env = new Scripted();
        env.during("watch", 1, () -> { //$NON-NLS-1$
            throw new IllegalStateException("no job manager"); //$NON-NLS-1$
        });
        Observation observation = open(env, true);
        confirmUnderModifyRule(env, observation);
        assertNull(observation.baseline());
        Report report = observation.report(BUDGET_MS, () -> true);
        assertEquals(Reason.VALIDATION_UNOBSERVABLE, report.reason());
        assertEquals(-1, report.newMarkerCount());
    }

    @Test
    public void aModuleSavedAgainAfterTheWriteIsIncompleteAndNamesNoNewMarkers()
    {
        Scripted env = new Scripted();
        env.after = Arrays.asList(entry("a", "m", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        Report report = written(env, Collections.<Entry> emptyList()).report(BUDGET_MS, () -> false);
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
        assertTrue(baseline(env).isEmpty());
        assertEquals(Arrays.asList(Long.valueOf(2_000L)), env.readTimeouts);
        assertEquals(0, env.derivedDataWaits);
    }

    @Test
    public void aSpentBudgetStillReadsAndIsPendingWithoutAnyWait()
    {
        Scripted env = new Scripted();
        Report report = written(env, Collections.<Entry> emptyList()).report(0L, () -> true);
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
