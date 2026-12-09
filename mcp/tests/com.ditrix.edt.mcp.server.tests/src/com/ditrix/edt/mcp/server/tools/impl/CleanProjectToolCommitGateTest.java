/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanJobHooks;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartScope;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.FamilyStand;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The commit point of a clean job: asked once, right before the first CLEAN_BUILD of the call and after the restart
 * drain and the family re-check; a call that ends before it is retry-safe whatever ended it.
 */
public class CleanProjectToolCommitGateTest
{
    private static RestartSupport idle(boolean drained)
    {
        return new RestartSupport(null, null)
        {
            @Override Boolean scopePending(RestartScope scope) { return drained ? Boolean.FALSE : Boolean.TRUE; }
            @Override ProjectRestartWaiter prepare(IDtProject project) { return mock(ProjectRestartWaiter.class); }
            @Override RestartJobFailureSignal watchFailures(RestartScope scope)
            {
                return mock(RestartJobFailureSignal.class);
            }
            @Override boolean awaitRestarts(RestartScope scope, long timeoutMs) { return drained; }
        };
    }

    private static CleanCollection collection(FamilyStand stand, String... names)
    {
        CleanCollection collection = new CleanCollection();
        for (String name : names)
        {
            collection.projectsToClean.add(new ProjectCleanInfo(stand.node(name).project,
                stand.node(name).dtProject, name));
            collection.projectNamesList.add(name);
        }
        return collection;
    }

    /** Records every step of the lifecycle that the gate orders. */
    private static final class Trace
    {
        final List<String> events = new CopyOnWriteArrayList<>();
        final List<String> progress = new CopyOnWriteArrayList<>();
        final AtomicInteger commits = new AtomicInteger();
        final AtomicInteger cleans = new AtomicInteger();
        final AtomicInteger retained = new AtomicInteger();
        final AtomicInteger released = new AtomicInteger();
        volatile boolean commitAnswer = true;

        CleanJobHooks hooks()
        {
            return new CleanJobHooks(() -> {
                commits.incrementAndGet();
                events.add("commit"); //$NON-NLS-1$
                return commitAnswer;
            }, () -> {
                retained.incrementAndGet();
                return released::incrementAndGet;
            }, progress::add, System.nanoTime() + TimeUnit.SECONDS.toNanos(120));
        }
    }

    private static JsonObject run(CleanCollection collection, FamilyStand stand, RestartSupport support, Trace trace,
        CleanProjectTool.ICleanAction action)
    {
        return JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 5_000, 60_000, action, support,
            targets -> {
                trace.events.add("family"); //$NON-NLS-1$
                return CleanProjectTool.familyAdmission(targets, stand);
            }, trace.hooks())).getAsJsonObject();
    }

    private static CleanProjectTool.ICleanAction recording(Trace trace)
    {
        return (info, monitor) -> {
            trace.events.add("clean " + info.name); //$NON-NLS-1$
            trace.cleans.incrementAndGet();
        };
    }

    private static void assertNoRun(JsonObject result)
    {
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertTrue(result.toString(), result.get("error").getAsString().contains("Nothing ran."));
        assertFalse("a call that never committed is never an unknown mutation", result.has("mutationOutcomeUnknown"));
    }

    @Test public void commitImmediatelyPrecedesTheFirstCleanBuild()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        run(collection(stand, "Base", "A", "B"), stand, idle(true), trace, recording(trace));
        assertEquals(List.of("family", "commit", "clean Base"), trace.events.subList(0, 3));
        assertEquals("one commit for the whole clean-all", 1, trace.commits.get());
    }

    @Test public void familyRefusalNeverCommits()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building();
        Trace trace = new Trace();
        JsonObject result = run(collection(stand, "A"), stand, idle(true), trace, recording(trace));
        assertEquals(0, trace.commits.get());
        assertEquals(0, trace.cleans.get());
        assertFalse(result.get("success").getAsBoolean());
    }

    @Test public void undrainedRestartBeforeTheFirstTargetNeverCommits()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        JsonObject result = run(collection(stand, "A"), stand, idle(false), trace, recording(trace));
        assertEquals(0, trace.commits.get());
        assertEquals(0, trace.cleans.get());
        assertNoRun(result);
    }

    @Test public void refusedCommitIssuesNoCleanBuild()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        trace.commitAnswer = false;
        JsonObject result = run(collection(stand, "A"), stand, idle(true), trace, recording(trace));
        assertEquals(1, trace.commits.get());
        assertEquals("a refused commit hands nothing to EDT", 0, trace.cleans.get());
        assertNoRun(result);
        assertTrue(result.get("error").getAsString().contains("before the first CLEAN_BUILD"));
    }

    @Test public void exceptionBeforeTheFirstCleanBuildIsRetrySafe()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        CleanJobHooks hooks = new CleanJobHooks(() -> { throw new IllegalStateException("gate failed"); },
            () -> () -> { }, line -> { }, System.nanoTime() + TimeUnit.SECONDS.toNanos(120));
        JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection(stand, "A"), 5_000,
            60_000, recording(trace), idle(true), targets -> null, hooks)).getAsJsonObject();
        assertEquals(0, trace.cleans.get());
        assertNoRun(result);
    }

    @Test public void interruptBeforeTheFirstCleanBuildIsRetrySafe()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        CleanJobHooks hooks = new CleanJobHooks(() -> true, () -> () -> { },
            line -> Thread.currentThread().interrupt(), System.nanoTime() + TimeUnit.SECONDS.toNanos(120));
        try
        {
            JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection(stand, "A"),
                5_000, 60_000, recording(trace), idle(true), targets -> null, hooks)).getAsJsonObject();
            assertEquals(0, trace.cleans.get());
            assertNoRun(result);
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test public void timedOutCleanBuildRetainsTheSlotUntilItEnds() throws Exception
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        CleanJobHooks hooks = new CleanJobHooks(() -> true, () -> {
            trace.retained.incrementAndGet();
            return ended::countDown;
        }, line -> { }, System.nanoTime() + TimeUnit.SECONDS.toNanos(120));
        try
        {
            JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection(stand, "A"), 300,
                60_000, (info, monitor) -> {
                    try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }, idle(true), targets -> null, hooks)).getAsJsonObject();
            assertFalse(result.toString(), result.get("success").getAsBoolean());
            assertTrue(result.toString(), result.has("mutationOutcomeUnknown"));
            assertEquals(1, trace.retained.get());
            assertEquals("the owner returned, the build did not end: the slot is still held", 1, ended.getCount());
        }
        finally
        {
            release.countDown();
        }
        assertTrue("the slot is released when the platform job really ends", ended.await(10, TimeUnit.SECONDS));
    }

    @Test public void progressNamesEachPhase()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        Trace trace = new Trace();
        run(collection(stand, "A"), stand, idle(true), trace, recording(trace));
        List<String> lines = new ArrayList<>(trace.progress);
        assertTrue(lines.toString(), lines.stream().anyMatch(l -> l.startsWith("Waiting for a pending restart of")));
        assertTrue(lines.toString(), lines.stream().anyMatch(l -> l.startsWith("Committed: the CLEAN_BUILD of 'A'")));
        assertTrue(lines.toString(), lines.contains("CLEAN_BUILD of 'A' returned"));
        assertTrue(lines.toString(), lines.stream().anyMatch(l -> l.startsWith("Waiting for the restart of")));
        int committed = indexOf(lines, "Committed:");
        assertTrue("the commit line comes before the build returned", committed < lines.indexOf("CLEAN_BUILD of 'A' returned"));
    }

    private static int indexOf(List<String> lines, String prefix)
    {
        for (int i = 0; i < lines.size(); i++)
        {
            if (lines.get(i).startsWith(prefix))
            {
                return i;
            }
        }
        return -1;
    }
}
