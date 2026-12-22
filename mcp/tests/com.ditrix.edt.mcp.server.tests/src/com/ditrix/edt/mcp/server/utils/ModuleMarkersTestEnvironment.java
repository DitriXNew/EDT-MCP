/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Observation;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Report;

/**
 * A scripted platform for the module marker tests: lets a test build a {@link Report} of a given shape
 * (complete, incomplete, baseline unknown) through the real {@link Observation}, without a live EDT.
 */
public class ModuleMarkersTestEnvironment implements ModuleMarkers.Environment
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
    SkippedChecks skippedChecks = SkippedChecks.NONE;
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
    public SkippedChecks skippedChecks(String projectName)
    {
        if (checksDisabledFailure != null)
        {
            throw checksDisabledFailure;
        }
        return skippedChecks;
    }

    /** The baseline of {@link #report} when the markers before the write could not be read. */
    public static final List<Entry> UNREADABLE = new ArrayList<>();

    /**
     * Builds a report through a real {@link Observation} of an existing module: the baseline read answers
     * {@code before} ({@code null}: unreadable), the closing read answers {@code after}, and the validation is
     * complete.
     *
     * @param before the markers before the write, or {@code null} when they could not be read
     * @param after the markers after the write
     * @return the report; complete with known new markers when {@code before} is not {@code null}
     */
    public static Report report(List<Entry> before, List<Entry> after)
    {
        return report(new ModuleMarkersTestEnvironment(), before, after);
    }

    /**
     * Like {@link #report(List, List)} on a given scripted platform, so the test may script it further.
     *
     * @param env the platform
     * @param before the markers before the write, or {@code null} when they could not be read
     * @param after the markers after the write
     * @return the report
     */
    public static Report report(ModuleMarkersTestEnvironment env, List<Entry> before, List<Entry> after)
    {
        env.after = after;
        env.scriptedBaseline = before == null ? UNREADABLE : before;
        try (Observation observation = Observation.open(env))
        {
            observation.takeBaseline("TestConfiguration", "CommonModules/OK/Module.bsl", true, () -> env.revision); //$NON-NLS-1$ //$NON-NLS-2$
            env.scriptedBaseline = null;
            observation.confirmBaseline();
            return observation.report(10_000L, () -> true);
        }
    }
}
