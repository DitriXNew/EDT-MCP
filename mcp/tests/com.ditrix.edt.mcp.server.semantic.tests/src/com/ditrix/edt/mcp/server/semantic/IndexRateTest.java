// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class IndexRateTest
{
    @Test public void warmsUpThenUsesRecentModuleRateForRemainingModules()
    {
        var clock = new AtomicLong();
        var rate = new IndexRate(clock::get, 10);
        assertEquals("Warming up", rate.snapshot().state());
        assertNull(rate.snapshot().etaSeconds());
        clock.set(10_000);
        rate.moduleCompleted(100);
        assertNull(rate.snapshot().documentsPerSecond());
        assertNull(rate.snapshot().etaSeconds());
        clock.set(30_000);
        rate.moduleCompleted(200);
        assertEquals(10.0, rate.snapshot().documentsPerSecond(), 0.001);
        assertEquals(Long.valueOf(1200), rate.snapshot().estimatedRemainingDocuments());
        assertEquals(Long.valueOf(120), rate.snapshot().etaSeconds());
        clock.set(80_000);
        rate.moduleCompleted(60);
        // First sample has left the 60-second window; 360 passed documents are not counted in ETA.
        assertEquals(260.0 / 60, rate.snapshot().documentsPerSecond(), 0.001);
        assertEquals(Long.valueOf(840), rate.snapshot().estimatedRemainingDocuments());
        assertEquals(Long.valueOf(210), rate.snapshot().etaSeconds());
        clock.set(141_000);
        assertEquals(0.0, rate.snapshot().documentsPerSecond(), 0.001);
        assertNull(rate.snapshot().etaSeconds());
    }

    @Test public void zeroDocumentModulesStillAdvanceEta()
    {
        var clock = new AtomicLong();
        var rate = new IndexRate(clock::get, 2);
        clock.set(35_000);
        assertEquals("Warming up", rate.snapshot().state());
        rate.moduleCompleted(0);
        assertEquals("Indexing", rate.snapshot().state());
        assertEquals(Long.valueOf(35), rate.snapshot().etaSeconds());
        rate.moduleCompleted(0);
        assertEquals(Long.valueOf(0), rate.snapshot().etaSeconds());
        assertEquals(Long.valueOf(0), rate.snapshot().estimatedRemainingDocuments());
    }
    @Test public void vectorEtaUsesRemainingEmbeddingsRatherThanModuleRate()
    {
        var clock = new AtomicLong();
        var rate = new IndexRate(clock::get, 100);
        clock.set(30_000);
        rate.modulesCompleted(2, 60);
        assertEquals(Long.valueOf(1470), rate.snapshot().etaSeconds());
        var phase = rate.embeddingSnapshot(20L);
        assertEquals(2.0, phase.documentsPerSecond(), 0.001);
        assertEquals(Long.valueOf(10), phase.etaSeconds());
        assertEquals("Embedding", phase.state());
    }
}