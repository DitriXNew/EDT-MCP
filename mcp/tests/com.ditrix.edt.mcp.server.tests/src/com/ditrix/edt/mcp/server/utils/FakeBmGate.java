/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;

/**
 * A fake BM platform with the field names of EDT's gate, for tests of the one-line gate hint. The orchestrator has
 * the simple class name {@code SynchronizedPlatformOrchestrator} that the reader checks.
 */
public final class FakeBmGate
{
    /** Same simple name and fields as com._1c.g5.v8.bm.core.internal.SynchronizedPlatformOrchestrator. */
    static class SynchronizedPlatformOrchestrator
    {
        private final Object lock = new Object();
        private int activeTransactionCount;
        private boolean serviceOperationRunning;
        private int waitingServiceOperationCount;
        private final HashSet<Object> uninterruptableOperations = new HashSet<>();
    }

    /** The platform object: the orchestrator is its private {@code orchestrator} field. */
    static class FakePlatform
    {
        private final Object orchestrator;

        FakePlatform(Object orchestrator)
        {
            this.orchestrator = orchestrator;
        }
    }

    /** Expected snapshot read directly from the fixture, independently of the reflective reader. */
    static BmActivity.GateCounters expectedCounters(Object platform)
    {
        SynchronizedPlatformOrchestrator gate = (SynchronizedPlatformOrchestrator)((FakePlatform)platform).orchestrator;
        return new BmActivity.GateCounters(gate.activeTransactionCount, gate.serviceOperationRunning,
            gate.waitingServiceOperationCount, gate.uninterruptableOperations.size(), null, null,
            System.identityHashCode(gate.lock));
    }

    private FakeBmGate()
    {
        // Utility class
    }

    /**
     * @param active active transactions
     * @param running whether a service operation holds the gate
     * @param waiting service operations parked for the gate
     * @return the fake platform
     */
    public static Object platform(int active, boolean running, int waiting)
    {
        SynchronizedPlatformOrchestrator orchestrator = new SynchronizedPlatformOrchestrator();
        orchestrator.activeTransactionCount = active;
        orchestrator.serviceOperationRunning = running;
        orchestrator.waitingServiceOperationCount = waiting;
        return new FakePlatform(orchestrator);
    }
}
