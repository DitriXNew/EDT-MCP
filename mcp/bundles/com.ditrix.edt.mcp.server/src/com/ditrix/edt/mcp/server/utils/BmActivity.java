/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/**
 * A lock-free snapshot of what the BM platform is doing: the counters of its operation gate, the threads
 * that own an active transaction, and the threads parked behind the gate.
 * <p>
 * EDT's gate ({@code SynchronizedPlatformOrchestrator}) is workspace-global and has no public API; its
 * getters take the very monitor a stuck operation sits behind. So everything here is read from the
 * private fields (plain int/boolean/volatile reads and one concurrent map iteration) and from
 * {@code ThreadMXBean}: no getter that takes the gate lock, no BM transaction, no UI call. A field that
 * cannot be read becomes {@code null} ("unknown"), is logged once at INFO, and never fails the read.
 */
public final class BmActivity
{
    /** Simple name of the orchestrator class this reader understands. */
    static final String ORCHESTRATOR_CLASS = "SynchronizedPlatformOrchestrator"; //$NON-NLS-1$

    /** Simple name of the transaction service class this reader understands. */
    static final String TRANSACTION_SERVICE_CLASS = "TransactionService"; //$NON-NLS-1$

    private static final AtomicBoolean LOGGED = new AtomicBoolean();

    private BmActivity()
    {
        // Utility class
    }

    /**
     * What one thread was doing, from two thread dumps taken {@code sampleMs} apart.
     *
     * @param id the thread id
     * @param name the thread name
     * @param state the {@link Thread.State} name
     * @param frames the stack, top first, as {@code package.Class.method:line}
     * @param waitLockIdentity identity hash of the monitor/lock the thread waits on, or {@code null}
     * @param waitLockClass class name of that monitor/lock, or {@code null}
     * @param lockOwnerId id of the thread that holds it, or {@code null} when unowned or unknown
     * @param lockOwnerName name of that thread, or {@code null}
     * @param cpuMsInSample CPU time the thread used during the sample, or {@code null} when unknown
     * @param stackChangedInSample whether the stack, the thread state or the lock waited on differed between the
     *     two dumps, or {@code null} when unknown (one dump only)
     * @param job name of the Eclipse job the thread runs, or {@code null}
     */
    public record ThreadFacts(long id, String name, String state, List<String> frames, Integer waitLockIdentity,
        String waitLockClass, Long lockOwnerId, String lockOwnerName, Long cpuMsInSample,
        Boolean stackChangedInSample, String job)
    {
        public ThreadFacts
        {
            frames = frames == null ? List.of() : List.copyOf(frames);
        }
    }

    /**
     * The gate counters; a {@code null} field is "could not be read".
     *
     * @param activeTransactions "Active transactions" of the EDT log line
     * @param serviceOperationRunning whether a service operation holds the gate
     * @param waitingServiceOperations service operations parked in {@code beginServiceOperation}
     * @param uninterruptableOperations "Active uninterruptable operations"
     * @param state the orchestrator state name (RUNNING, CLOSING, ...)
     * @param runnerThreadId id of the thread running the current service operation, or {@code null}
     * @param lockIdentity identity hash of the gate monitor, to label threads waiting on it
     */
    public record GateCounters(Integer activeTransactions, Boolean serviceOperationRunning,
        Integer waitingServiceOperations, Integer uninterruptableOperations, String state, Long runnerThreadId,
        Integer lockIdentity)
    {
        /** A gate nothing could be read from. */
        public static final GateCounters UNKNOWN = new GateCounters(null, null, null, null, null, null, null);

        /** Whether the counters the verdict relies on were read. */
        public boolean known()
        {
            return activeTransactions != null && waitingServiceOperations != null;
        }

        /** Whether a service operation is waiting for the gate. */
        public boolean serviceOperationWaiting()
        {
            return waitingServiceOperations != null && waitingServiceOperations.intValue() > 0;
        }
    }

    /**
     * One active BM transaction as read from the transaction service, before thread facts are joined.
     *
     * @param thread the owner thread
     * @param handle the transaction handle (identity key of the first-seen registry)
     * @param readOnly whether it is a read-only transaction
     * @param namespaces BM namespace ids the transaction touched, or {@code null} when unreadable
     */
    public record RawTransaction(Thread thread, Object handle, boolean readOnly, List<String> namespaces)
    {
    }

    /**
     * An active transaction with its owner's facts.
     *
     * @param thread the owner
     * @param readOnly whether the transaction is read-only
     * @param namespaces BM namespace ids it touched, or {@code null} when unreadable
     * @param observedForMs time since this tool first saw the transaction, or {@code null} the first time
     * @param stackUnchangedForMs time since this tool first saw the owner's current stack, thread state and lock
     *     (across calls), or {@code null} the first time
     * @param heldThroughSample whether the same transaction was in the map both before the first thread dump and
     *     after the second, so the owner's stacks were taken while it held it
     * @param ownerIsMcpTool whether a frame of the owner's full stack belongs to this plugin, or {@code null} when
     *     the full stack could not be read
     */
    public record Transaction(ThreadFacts thread, boolean readOnly, List<String> namespaces, Long observedForMs,
        Long stackUnchangedForMs, boolean heldThroughSample, Boolean ownerIsMcpTool)
    {
    }

    /**
     * A thread parked in {@code beginServiceOperation}.
     *
     * @param thread the waiting thread
     * @param operation the gate caller's method (for example {@code createNamespaceDataStore}), or {@code null}
     * @param observedForMs time since this tool first saw it waiting, or {@code null} the first time
     */
    public record ServiceWaiter(ThreadFacts thread, String operation, Long observedForMs)
    {
    }

    /**
     * Everything the verdict needs.
     *
     * @param gate the gate counters
     * @param runner the thread running the current service operation, or {@code null}
     * @param transactions the active transactions
     * @param serviceWaiters threads parked in {@code beginServiceOperation}
     * @param blockedOnGate threads parked in {@code beginTransaction} (queued behind the gate)
     * @param ui the UI thread, or {@code null} on a headless host
     * @param jvmDeadlockedIds ids the JVM's own deadlock detector reports
     * @param startingProjects projects whose lifecycle phase is starting or restarting
     * @param lockHolders the facts of the threads that hold a lock a transaction owner waits on, by thread id
     * @param threadUnchangedForMs per thread id (lock holders and the UI thread), time since this tool first saw the
     *     thread's current stack, state and lock across calls; absent the first time
     */
    public record Snapshot(GateCounters gate, ThreadFacts runner, List<Transaction> transactions,
        List<ServiceWaiter> serviceWaiters, List<ThreadFacts> blockedOnGate, ThreadFacts ui,
        List<Long> jvmDeadlockedIds, List<String> startingProjects, Map<Long, ThreadFacts> lockHolders,
        Map<Long, Long> threadUnchangedForMs)
    {
        /** A snapshot without across-call stability of the lock holders and the UI thread. */
        public Snapshot(GateCounters gate, ThreadFacts runner, List<Transaction> transactions,
            List<ServiceWaiter> serviceWaiters, List<ThreadFacts> blockedOnGate, ThreadFacts ui,
            List<Long> jvmDeadlockedIds, List<String> startingProjects, Map<Long, ThreadFacts> lockHolders)
        {
            this(gate, runner, transactions, serviceWaiters, blockedOnGate, ui, jvmDeadlockedIds, startingProjects,
                lockHolders, Map.of());
        }

        public Snapshot
        {
            threadUnchangedForMs = threadUnchangedForMs == null ? Map.of() : Map.copyOf(threadUnchangedForMs);
            lockHolders = lockHolders == null ? Map.of() : Map.copyOf(lockHolders);
            transactions = transactions == null ? List.of() : List.copyOf(transactions);
            serviceWaiters = serviceWaiters == null ? List.of() : List.copyOf(serviceWaiters);
            blockedOnGate = blockedOnGate == null ? List.of() : List.copyOf(blockedOnGate);
            jvmDeadlockedIds = jvmDeadlockedIds == null ? List.of() : List.copyOf(jvmDeadlockedIds);
            startingProjects = startingProjects == null ? List.of() : List.copyOf(startingProjects);
        }
    }

    /** Produces a snapshot; the seam the tool is tested through. */
    public interface Reader
    {
        /**
         * @param sampleMs how long to watch for CPU and stack progress
         * @return the snapshot; never {@code null}
         */
        Snapshot read(int sampleMs);
    }

    /**
     * Remembers when this tool first saw a key, and since when the key's signature (the owner's stack hash) has
     * stayed the same. BM keeps no start time of its own, so "observed for" is counted from the first observation
     * by this tool, not from the start of the transaction.
     * <p>
     * With weak identity keys (transaction handles) the registry holds no strong reference to a key: a handle that
     * BM dropped can be collected even if this tool is never called again. Thread ids are kept as plain keys; both
     * kinds are forgotten as soon as a call no longer sees them.
     */
    public static final class FirstSeen
    {
        /**
         * What the registry knows about one key.
         *
         * @param observedForMs time since the first observation, or {@code null} for a key seen for the first time
         * @param unchangedForMs time since the signature was first seen as it is now, or {@code null} the first time
         */
        public record Observation(Long observedForMs, Long unchangedForMs)
        {
        }

        private record Entry(long firstMs, int signature, long unchangedSinceMs)
        {
        }

        private final boolean weakIdentityKeys;
        private final ReferenceQueue<Object> queue = new ReferenceQueue<>();
        private final Map<Object, Entry> seen = new HashMap<>();

        /**
         * @param weakIdentityKeys {@code true} to key by identity through weak references (for live objects),
         *     {@code false} for value keys such as thread ids
         */
        public FirstSeen(boolean weakIdentityKeys)
        {
            this.weakIdentityKeys = weakIdentityKeys;
        }

        /**
         * Records the keys present now and forgets the ones that went away.
         *
         * @param current the keys seen now, each with its signature ({@code null} counts as 0)
         * @param nowMs the current time in milliseconds
         * @return per key (by identity for weak keys), what is known about it
         */
        public synchronized Map<Object, Observation> observe(Map<?, Integer> current, long nowMs)
        {
            expunge();
            Map<Object, Object> wrapped = weakIdentityKeys ? new IdentityHashMap<>() : new HashMap<>();
            for (Object key : current.keySet())
            {
                wrapped.put(key, wrap(key, false));
            }
            seen.keySet().retainAll(new HashSet<>(wrapped.values()));
            Map<Object, Observation> result = weakIdentityKeys ? new IdentityHashMap<>() : new HashMap<>();
            for (Map.Entry<?, Integer> item : current.entrySet())
            {
                Object key = item.getKey();
                int signature = item.getValue() == null ? 0 : item.getValue().intValue();
                Entry entry = seen.get(wrapped.get(key));
                if (entry == null)
                {
                    seen.put(wrap(key, true), new Entry(nowMs, signature, nowMs));
                    result.put(key, new Observation(null, null));
                    continue;
                }
                if (entry.signature() != signature)
                {
                    entry = new Entry(entry.firstMs(), signature, nowMs);
                    seen.put(wrapped.get(key), entry);
                }
                result.put(key, new Observation(Long.valueOf(nowMs - entry.firstMs()),
                    Long.valueOf(nowMs - entry.unchangedSinceMs())));
            }
            return result;
        }

        /** The number of remembered keys after dropping collected ones; for tests. */
        synchronized int size()
        {
            expunge();
            return seen.size();
        }

        private Object wrap(Object key, boolean registered)
        {
            if (!weakIdentityKeys)
            {
                return key;
            }
            return new WeakIdentityKey(key, registered ? queue : null);
        }

        private void expunge()
        {
            for (Reference<?> collected = queue.poll(); collected != null; collected = queue.poll())
            {
                seen.remove(collected);
            }
        }

        /** A weak reference equal to another one only while both refer to the same live object. */
        private static final class WeakIdentityKey extends WeakReference<Object>
        {
            private final int hash;

            WeakIdentityKey(Object referent, ReferenceQueue<Object> queue)
            {
                super(referent, queue);
                this.hash = System.identityHashCode(referent);
            }

            @Override
            public int hashCode()
            {
                return hash;
            }

            @Override
            public boolean equals(Object other)
            {
                if (this == other)
                {
                    return true;
                }
                if (!(other instanceof WeakIdentityKey key))
                {
                    return false;
                }
                Object referent = get();
                return referent != null && referent == key.get();
            }
        }
    }

    /**
     * Reads the gate counters of {@code platform} (an {@code IBmModelManager.getBmPlatform()} object) from
     * its fields. Never calls a getter and never takes a lock.
     *
     * @param platform the BM platform, or {@code null}
     * @return the counters; {@link GateCounters#UNKNOWN} when the platform does not look as expected
     */
    public static GateCounters readGate(Object platform)
    {
        Object orchestrator = field(platform, "orchestrator"); //$NON-NLS-1$
        if (orchestrator == null || !ORCHESTRATOR_CLASS.equals(orchestrator.getClass().getSimpleName()))
        {
            logOnce("the BM gate is " + (orchestrator == null ? "not reachable" //$NON-NLS-1$ //$NON-NLS-2$
                : "a " + orchestrator.getClass().getName()) + "; the gate counters are reported as unknown"); //$NON-NLS-1$ //$NON-NLS-2$
            return GateCounters.UNKNOWN;
        }
        Object lock = field(orchestrator, "lock"); //$NON-NLS-1$
        Object runner = field(orchestrator, "exclusiveOperationRunner"); //$NON-NLS-1$
        Object state = field(orchestrator, "state"); //$NON-NLS-1$
        return new GateCounters(intOrNull(field(orchestrator, "activeTransactionCount")), //$NON-NLS-1$
            field(orchestrator, "serviceOperationRunning") instanceof Boolean running ? running : null, //$NON-NLS-1$
            intOrNull(field(orchestrator, "waitingServiceOperationCount")), //$NON-NLS-1$
            field(orchestrator, "uninterruptableOperations") instanceof Collection<?> operations //$NON-NLS-1$
                ? Integer.valueOf(operations.size()) : null,
            state instanceof Enum<?> constant ? constant.name() : null,
            runner instanceof Thread thread ? Long.valueOf(thread.getId()) : null,
            lock == null ? null : Integer.valueOf(System.identityHashCode(lock)));
    }

    /**
     * Reads the owners of the active transactions from {@code TransactionService.allLocalTransactions}, a
     * concurrent map: iterating it takes no lock.
     *
     * @param platform the BM platform, or {@code null}
     * @return the transactions, or {@code null} when the map cannot be read
     */
    public static List<RawTransaction> readTransactions(Object platform)
    {
        Object service = field(platform, "transactionService"); //$NON-NLS-1$
        if (service == null || !TRANSACTION_SERVICE_CLASS.equals(service.getClass().getSimpleName()))
        {
            logOnce("the BM transaction service is " + (service == null ? "not reachable" //$NON-NLS-1$ //$NON-NLS-2$
                : "a " + service.getClass().getName()) + "; the transaction owners are not listed"); //$NON-NLS-1$ //$NON-NLS-2$
            return null; // NOSONAR null = transaction map unreadable, distinct from no transactions
        }
        if (!(field(service, "allLocalTransactions") instanceof Map<?, ?> map)) //$NON-NLS-1$
        {
            return null; // NOSONAR null = transaction map unreadable, distinct from no transactions
        }
        List<RawTransaction> result = new ArrayList<>();
        try
        {
            for (Map.Entry<?, ?> entry : map.entrySet())
            {
                if (entry.getKey() instanceof Thread owner && entry.getValue() != null)
                {
                    Object handle = entry.getValue();
                    result.add(new RawTransaction(owner, handle,
                        Boolean.TRUE.equals(field(handle, "readOnly")), namespacesOf(handle))); //$NON-NLS-1$
                }
            }
        }
        catch (RuntimeException e)
        {
            logOnce("the BM transaction map could not be iterated: " + e); //$NON-NLS-1$
            return null; // NOSONAR null = transaction map unreadable, distinct from no transactions
        }
        return result;
    }

    /**
     * Best-effort namespace ids of a transaction: the keys of two plain {@code HashMap}s that another thread
     * mutates, copied under try/catch. {@code null} when neither can be read.
     */
    static List<String> namespacesOf(Object handle)
    {
        TreeSet<String> names = new TreeSet<>();
        boolean read = false;
        for (String name : new String[] { "eventBuilders", "legacyTransactions" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (field(handle, name) instanceof Map<?, ?> map)
            {
                try
                {
                    for (Object key : new ArrayList<>(map.keySet()))
                    {
                        names.add(namespaceName(key));
                    }
                    read = true;
                }
                catch (RuntimeException e)
                {
                    // A concurrent change of a foreign HashMap: leave that map out.
                }
            }
        }
        return read ? new ArrayList<>(names) : null;
    }

    private static String namespaceName(Object namespace)
    {
        if (namespace == null)
        {
            return "null"; //$NON-NLS-1$
        }
        if (namespace instanceof String text)
        {
            return text;
        }
        try
        {
            Method getName = namespace.getClass().getMethod("getName"); //$NON-NLS-1$
            if (getName.getParameterCount() == 0 && getName.invoke(namespace) instanceof String text)
            {
                return text;
            }
        }
        catch (ReflectiveOperationException | RuntimeException e)
        {
            // Fall back to the string form.
        }
        return String.valueOf(namespace);
    }

    private static Integer intOrNull(Object value)
    {
        return value instanceof Integer number ? number : null;
    }

    /**
     * Reads one private instance field, looking through the superclasses.
     *
     * @return the value (primitives boxed), or {@code null} when the target or field is missing or unreadable
     */
    static Object field(Object target, String name)
    {
        if (target == null)
        {
            return null;
        }
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass())
        {
            try
            {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            }
            catch (NoSuchFieldException e)
            {
                continue;
            }
            catch (VirtualMachineError e)
            {
                throw e;
            }
            catch (Throwable e)
            {
                logOnce("the field " + type.getSimpleName() + "." + name + " cannot be read: " + e); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                return null;
            }
        }
        logOnce("the field " + name + " is missing in " + target.getClass().getName()); //$NON-NLS-1$ //$NON-NLS-2$
        return null;
    }

    /**
     * The one-line hint for a refusal or a timeout report: the gate counters, only while a service operation waits
     * for the gate or holds it, which is when a busy EDT may be a jammed one.
     *
     * @param gate the counters read lock-free
     * @return the line, or {@code null} when the gate is quiet or its service-operation counters are unknown
     */
    public static String gateHint(GateCounters gate)
    {
        if (gate == null)
        {
            return null;
        }
        int waiting = gate.waitingServiceOperations() == null ? 0 : gate.waitingServiceOperations().intValue();
        boolean running = Boolean.TRUE.equals(gate.serviceOperationRunning());
        if (waiting <= 0 && !running)
        {
            return null;
        }
        return describeGate(gate, waiting, running);
    }

    private static String describeGate(GateCounters gate, int waiting, boolean running)
    {
        List<String> parts = new ArrayList<>();
        Integer active = gate.activeTransactions();
        if (active != null)
        {
            parts.add(active + (active.intValue() == 1 ? " active transaction" : " active transactions")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (waiting > 0)
        {
            parts.add(waiting + (waiting == 1 ? " service operation waiting" : " service operations waiting")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (running)
        {
            parts.add("a service operation running"); //$NON-NLS-1$
        }
        return "BM platform: " + String.join(", ", parts) + " - call " + McpConstants.TOOL_GET_BM_ACTIVITY //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (waiting > 0 ? " to see the owner." : " to see the runner."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** {@code text} followed by the {@link #gateHint(GateCounters) hint}, or {@code text} itself without one. */
    public static String withGateHint(String text, GateCounters gate)
    {
        String hint = gateHint(gate);
        return hint == null ? text : text + " " + hint; //$NON-NLS-1$
    }

    /** Logs the first reflection problem of the session at INFO; later ones stay silent. */
    private static void logOnce(String message)
    {
        if (LOGGED.compareAndSet(false, true))
        {
            Log.info("BM activity diagnostics degrade to 'unknown': " + message); //$NON-NLS-1$
        }
    }
}
