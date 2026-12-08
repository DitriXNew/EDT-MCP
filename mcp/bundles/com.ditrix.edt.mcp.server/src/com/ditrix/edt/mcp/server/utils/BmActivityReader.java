/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.BmActivity.GateCounters;
import com.ditrix.edt.mcp.server.utils.BmActivity.RawTransaction;
import com.ditrix.edt.mcp.server.utils.BmActivity.ServiceWaiter;
import com.ditrix.edt.mcp.server.utils.BmActivity.Snapshot;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;
import com.ditrix.edt.mcp.server.utils.BmActivity.Transaction;
import com.ditrix.edt.mcp.server.utils.BmThreadSampler.Sample;

/**
 * Builds a {@link Snapshot} of the live EDT: the BM platform fields, a thread sample, the UI thread and the
 * projects that are starting. Runs on the caller's thread and neither opens a BM transaction nor touches the UI.
 */
public final class BmActivityReader implements BmActivity.Reader
{
    private static final BmActivity.FirstSeen TRANSACTIONS = new BmActivity.FirstSeen();
    private static final BmActivity.FirstSeen WAITERS = new BmActivity.FirstSeen();

    /** Where {@link #withGateHint} finds the BM platform; replaced only by tests. */
    private static volatile Supplier<Object> hintPlatform = BmActivityReader::edtPlatform;

    private final Supplier<Object> platform;

    /** The production reader over {@code IBmModelManager.getBmPlatform()}. */
    public BmActivityReader()
    {
        this(BmActivityReader::edtPlatform);
    }

    /**
     * @param platform supplies the BM platform object, or {@code null} when it is not reachable
     */
    BmActivityReader(Supplier<Object> platform)
    {
        this.platform = platform;
    }

    @Override
    public Snapshot read(int sampleMs)
    {
        Sample sample = BmThreadSampler.sample(sampleMs);
        Object bm = platform.get();
        GateCounters gate = BmActivity.readGate(bm);
        List<RawTransaction> raw = BmActivity.readTransactions(bm);
        long now = System.currentTimeMillis();

        List<Object> handles = new ArrayList<>();
        if (raw != null)
        {
            for (RawTransaction transaction : raw)
            {
                handles.add(transaction.handle());
            }
        }
        Map<Object, Long> observed = TRANSACTIONS.observe(handles, now);
        List<Transaction> transactions = new ArrayList<>();
        if (raw != null)
        {
            for (RawTransaction transaction : raw)
            {
                transactions.add(new Transaction(facts(sample, transaction.thread()), transaction.readOnly(),
                    transaction.namespaces(), observed.get(transaction.handle())));
            }
        }

        List<ThreadFacts> waiterThreads = new ArrayList<>();
        List<ThreadFacts> blocked = new ArrayList<>();
        for (ThreadFacts thread : sample.byId().values())
        {
            if (BmActivityVerdict.isParkedOnServiceOperation(thread))
            {
                waiterThreads.add(thread);
            }
            else if (BmActivityVerdict.isParkedOnGate(thread))
            {
                blocked.add(thread);
            }
        }
        Map<Object, Long> waiting = WAITERS.observe(waiterThreads.stream().map(ThreadFacts::id).toList(), now);
        List<ServiceWaiter> waiters = new ArrayList<>();
        for (ThreadFacts thread : waiterThreads)
        {
            waiters.add(new ServiceWaiter(thread, operationOf(thread), waiting.get(Long.valueOf(thread.id()))));
        }

        ThreadFacts runner = gate.runnerThreadId() == null ? null : sample.byId().get(gate.runnerThreadId());
        ThreadFacts ui = sample.uiThreadId() == null ? null : sample.byId().get(sample.uiThreadId());
        return new Snapshot(gate, runner, transactions, waiters, blocked, ui, sample.deadlockedIds(),
            startingProjects());
    }

    /** The owner's facts; a thread that ended since the dump gets a bare record. */
    private static ThreadFacts facts(Sample sample, Thread thread)
    {
        ThreadFacts known = sample.byId().get(Long.valueOf(thread.getId()));
        return known != null ? known : new ThreadFacts(thread.getId(), thread.getName(), thread.getState().name(),
            List.of(), null, null, null, null, null, null, null);
    }

    /** The method that called {@code beginServiceOperation}, for example {@code createNamespaceDataStore}. */
    static String operationOf(ThreadFacts thread)
    {
        List<String> frames = thread.frames();
        for (int i = 0; i < frames.size() - 1; i++)
        {
            if (frames.get(i).contains(BmActivityVerdict.GATE_BEGIN_SERVICE))
            {
                String caller = frames.get(i + 1);
                int line = caller.indexOf(':');
                String name = line < 0 ? caller : caller.substring(0, line);
                return name.substring(name.lastIndexOf('.') + 1);
            }
        }
        return null;
    }

    private static Object edtPlatform()
    {
        Activator activator = Activator.getDefault();
        if (activator == null || activator.getBmModelManager() == null)
        {
            return null;
        }
        return activator.getBmModelManager().getBmPlatform();
    }

    /**
     * {@code text} followed by the BM gate hint while a service operation waits or runs; {@code text} itself when
     * the gate is quiet or cannot be read. Counters only (field reads, no thread dump, no lock).
     */
    public static String withGateHint(String text)
    {
        try
        {
            Object platform = hintPlatform.get();
            return platform == null ? text : BmActivity.withGateHint(text, BmActivity.readGate(platform));
        }
        catch (VirtualMachineError e)
        {
            throw e;
        }
        catch (Throwable e)
        {
            return text;
        }
    }

    /**
     * Test seam: the platform {@link #withGateHint} reads instead of EDT's.
     *
     * @param source the fake platform, or {@code null} to restore EDT's
     */
    public static void overrideHintPlatformForTests(Supplier<Object> source)
    {
        hintPlatform = source == null ? BmActivityReader::edtPlatform : source;
    }

    private static List<String> startingProjects()
    {
        try
        {
            return startingProjects(ResourcesPlugin.getWorkspace().getRoot().getProjects(),
                ProjectLifecycle.PLATFORM);
        }
        catch (VirtualMachineError e)
        {
            throw e;
        }
        catch (Throwable e)
        {
            return List.of();
        }
    }

    /**
     * The projects whose context is starting or restarting, from the UI-thread-safe lifecycle read only:
     * registration, the context state and the project's own restart request are map lookups that never wait for
     * the BM gate. The full {@link ProjectLifecycle#read(IProject, ProjectLifecycle.Platform)} also reads the BM
     * model manager and the base, which may block while the gate is jammed - the very case this tool is for.
     */
    static List<String> startingProjects(IProject[] projects, ProjectLifecycle.Platform platform)
    {
        List<String> result = new ArrayList<>();
        for (IProject project : projects)
        {
            ProjectLifecycle.Phase phase = ProjectLifecycle.readOnUiThread(project, platform).phase();
            if (phase == ProjectLifecycle.Phase.STARTING || phase == ProjectLifecycle.Phase.RESTARTING)
            {
                result.add(project.getName());
            }
        }
        return result;
    }
}
