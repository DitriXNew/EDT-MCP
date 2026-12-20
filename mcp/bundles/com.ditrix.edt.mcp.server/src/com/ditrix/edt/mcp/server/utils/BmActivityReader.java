/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;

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
    private static final BmActivity.FirstSeen TRANSACTIONS = new BmActivity.FirstSeen(true);
    private static final BmActivity.FirstSeen WAITERS = new BmActivity.FirstSeen(false);

    /** Where {@link #withGateHint} finds the BM platform; replaced only by tests. */
    private static final AtomicReference<Supplier<Object>> HINT_PLATFORM =
        new AtomicReference<>(BmActivityReader::edtPlatform);

    /** The thread dumps; replaced only by tests. */
    interface Sampler
    {
        /** Two dumps {@code sampleMs} apart, see {@link BmThreadSampler#sample(int)}. */
        Sample sample(int sampleMs);

        /** Full-depth stacks, see {@link BmThreadSampler#fullStacks(long[])}. */
        Map<Long, List<String>> fullStacks(long[] ids);
    }

    private static final Sampler JVM = new Sampler()
    {
        @Override
        public Sample sample(int sampleMs)
        {
            return BmThreadSampler.sample(sampleMs);
        }

        @Override
        public Map<Long, List<String>> fullStacks(long[] ids)
        {
            return BmThreadSampler.fullStacks(ids);
        }
    };

    private final Supplier<Object> platform;
    private final Sampler sampler;
    private final BmActivity.FirstSeen transactionsSeen;
    private final BmActivity.FirstSeen waitersSeen;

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
        this(platform, JVM, TRANSACTIONS, WAITERS);
    }

    /**
     * @param platform supplies the BM platform object, or {@code null} when it is not reachable
     * @param sampler the thread dumps
     * @param transactionsSeen the first-seen registry of transaction handles
     * @param waitersSeen the first-seen registry of service-operation waiters
     */
    BmActivityReader(Supplier<Object> platform, Sampler sampler, BmActivity.FirstSeen transactionsSeen,
        BmActivity.FirstSeen waitersSeen)
    {
        this.platform = platform;
        this.sampler = sampler;
        this.transactionsSeen = transactionsSeen;
        this.waitersSeen = waitersSeen;
    }

    @Override
    public Snapshot read(int sampleMs)
    {
        // The transaction map is read before the first dump and after the second: only a transaction present in
        // both was held while the owner's stacks were taken, so only that one may join a cycle.
        Object bm = platform.get();
        List<RawTransaction> before = BmActivity.readTransactions(bm);
        Sample sample = sampler.sample(sampleMs);
        bm = platform.get();
        GateCounters gate = BmActivity.readGate(bm);
        List<RawTransaction> raw = BmActivity.readTransactions(bm);
        long now = System.currentTimeMillis();

        Set<Object> heldBefore = handles(before);
        Map<Object, ThreadFacts> owners = new IdentityHashMap<>();
        Map<Object, Integer> signatures = new IdentityHashMap<>();
        List<Long> truncated = new ArrayList<>();
        Map<Long, ThreadFacts> lockHolders = new HashMap<>();
        if (raw != null)
        {
            indexOwners(sample, raw, owners, signatures, truncated, lockHolders);
        }
        Map<Object, BmActivity.FirstSeen.Observation> observed = transactionsSeen.observe(signatures, now);
        Map<Long, List<String>> full = truncated.isEmpty() ? Map.of()
            : sampler.fullStacks(truncated.stream().mapToLong(Long::longValue).toArray());
        List<Transaction> transactions = observedTransactions(raw, owners, observed, heldBefore, full);

        List<ThreadFacts> waiterThreads = new ArrayList<>();
        List<ThreadFacts> blocked = new ArrayList<>();
        partitionParked(sample, waiterThreads, blocked);
        Map<Object, Integer> waiterKeys = new HashMap<>();
        for (ThreadFacts thread : waiterThreads)
        {
            waiterKeys.put(Long.valueOf(thread.id()), Integer.valueOf(signature(thread)));
        }
        // Lock holders and the UI thread go through the same registry: a thread parked in the sample may still
        // have moved since the previous call.
        ThreadFacts ui = sample.uiThreadId() == null ? null : sample.byId().get(sample.uiThreadId());
        Set<Long> watched = new HashSet<>(lockHolders.keySet());
        if (ui != null)
        {
            watched.add(Long.valueOf(ui.id()));
        }
        for (Long id : watched)
        {
            waiterKeys.put(id, Integer.valueOf(signature(sample.byId().get(id))));
        }
        Map<Object, BmActivity.FirstSeen.Observation> waiting = waitersSeen.observe(waiterKeys, now);
        List<ServiceWaiter> waiters = waiters(waiterThreads, waiting);

        ThreadFacts runner = gate.runnerThreadId() == null ? null : sample.byId().get(gate.runnerThreadId());
        Map<Long, Long> unchanged = unchangedSince(watched, waiting);
        return new Snapshot(gate, runner, transactions, waiters, blocked, ui, sample.deadlockedIds(),
            startingProjects(), lockHolders, unchanged);
    }

    /** Indexes each transaction's owner, its signature, a truncated owner stack and the owner's lock holder. */
    private static void indexOwners(Sample sample, List<RawTransaction> raw, Map<Object, ThreadFacts> owners,
        Map<Object, Integer> signatures, List<Long> truncated, Map<Long, ThreadFacts> lockHolders)
    {
        for (RawTransaction transaction : raw)
        {
            ThreadFacts owner = facts(sample, transaction.thread());
            owners.put(transaction.handle(), owner);
            signatures.put(transaction.handle(), Integer.valueOf(signature(owner)));
            if (owner.frames().size() >= BmThreadSampler.DEPTH && !BmActivityVerdict.isMcpTool(owner))
            {
                truncated.add(Long.valueOf(owner.id()));
            }
            ThreadFacts holder = owner.lockOwnerId() == null ? null : sample.byId().get(owner.lockOwnerId());
            if (holder != null)
            {
                lockHolders.put(owner.lockOwnerId(), holder);
            }
        }
    }

    /** Splits the sampled threads parked on a service operation from those parked on the gate. */
    private static void partitionParked(Sample sample, List<ThreadFacts> waiterThreads, List<ThreadFacts> blocked)
    {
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
    }

    /** The handles of the transactions read, by identity; empty when none could be read. */
    private static Set<Object> handles(List<RawTransaction> read)
    {
        Set<Object> handles = Collections.newSetFromMap(new IdentityHashMap<>());
        if (read != null)
        {
            for (RawTransaction transaction : read)
            {
                handles.add(transaction.handle());
            }
        }
        return handles;
    }

    /** The transactions of the second read, with their owners and how long each was seen unchanged. */
    private static List<Transaction> observedTransactions(List<RawTransaction> raw, Map<Object, ThreadFacts> owners,
        Map<Object, BmActivity.FirstSeen.Observation> observed, Set<Object> heldBefore, Map<Long, List<String>> full)
    {
        List<Transaction> transactions = new ArrayList<>();
        if (raw != null)
        {
            for (RawTransaction transaction : raw)
            {
                ThreadFacts owner = owners.get(transaction.handle());
                BmActivity.FirstSeen.Observation seen = observed.get(transaction.handle());
                transactions.add(new Transaction(owner, transaction.readOnly(), transaction.namespaces(),
                    seen == null ? null : seen.observedForMs(), seen == null ? null : seen.unchangedForMs(),
                    heldBefore.contains(transaction.handle()), ownerIsMcpTool(owner, full)));
            }
        }
        return transactions;
    }

    /** The service-operation waiters with how long each was seen. */
    private static List<ServiceWaiter> waiters(List<ThreadFacts> waiterThreads,
        Map<Object, BmActivity.FirstSeen.Observation> waiting)
    {
        List<ServiceWaiter> waiters = new ArrayList<>();
        for (ThreadFacts thread : waiterThreads)
        {
            BmActivity.FirstSeen.Observation seen = waiting.get(Long.valueOf(thread.id()));
            waiters.add(new ServiceWaiter(thread, operationOf(thread), seen == null ? null : seen.observedForMs()));
        }
        return waiters;
    }

    /** How long each watched thread was seen unchanged, for the threads the registry knows that of. */
    private static Map<Long, Long> unchangedSince(Set<Long> watched,
        Map<Object, BmActivity.FirstSeen.Observation> waiting)
    {
        Map<Long, Long> unchanged = new HashMap<>();
        for (Long id : watched)
        {
            BmActivity.FirstSeen.Observation seen = waiting.get(id);
            if (seen != null && seen.unchangedForMs() != null)
            {
                unchanged.put(id, seen.unchangedForMs());
            }
        }
        return unchanged;
    }

    /** Hash of what must stay the same across calls for an owner to count as making no progress. */
    private static int signature(ThreadFacts owner)
    {
        return Objects.hash(owner.frames(), owner.state(), owner.waitLockIdentity(), owner.lockOwnerId());
    }

    /**
     * Whether the owner runs plugin code: from the sampled frames when they show it or are complete, else from a
     * full-depth stack; {@code null} when neither tells.
     */
    private static Boolean ownerIsMcpTool(ThreadFacts owner, Map<Long, List<String>> full)
    {
        if (BmActivityVerdict.isMcpTool(owner))
        {
            return Boolean.TRUE;
        }
        if (owner.frames().isEmpty())
        {
            return null; // NOSONAR tri-state: null = the frames cannot tell
        }
        if (owner.frames().size() < BmThreadSampler.DEPTH)
        {
            return Boolean.FALSE;
        }
        List<String> frames = full.get(Long.valueOf(owner.id()));
        return frames == null ? null : Boolean.valueOf(BmActivityVerdict.isMcpTool(frames));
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
        EdtAccess.Projects activator = EdtAccess.projects();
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
            Object platform = HINT_PLATFORM.get().get();
            return platform == null ? text : BmActivity.withGateHint(text, BmActivity.readGate(platform));
        }
        catch (VirtualMachineError e)
        {
            throw e;
        }
        catch (Throwable e) // NOSONAR VirtualMachineError is rethrown above; an optional hint must never fail the answer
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
        HINT_PLATFORM.set(source == null ? BmActivityReader::edtPlatform : source);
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
