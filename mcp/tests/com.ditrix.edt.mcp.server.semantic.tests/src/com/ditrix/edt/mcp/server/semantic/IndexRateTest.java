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

    @Test public void partialPriorEstimatesUnknownWorkAfterKnownModules() {
        var rate = new IndexRate(() -> 0L, 5, java.util.Map.of("docs:a", 2L, "docs:b", 4L));
        assertEquals(Long.valueOf(15), rate.estimatedTotalDocuments());
        rate.resume("docs:a", 2);
        rate.moduleCompleted("docs:b", 4);
        assertEquals(Long.valueOf(9), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("fileDocs:new1", 3);
        assertEquals(Long.valueOf(6), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("fileDocs:new2", 3);
        assertEquals(Long.valueOf(3), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("fileDocs:new3", 3);
        assertEquals(Long.valueOf(0), rate.snapshot().estimatedRemainingDocuments());
    }

    @Test public void partialPriorPreservesFractionalDensityAndAvoidsFalseCheckpointing() {
        var rate = new IndexRate(() -> 0L, 6, java.util.Map.of("a", 0L, "b", 1L, "c", 0L));
        rate.moduleCompleted("a", 0);
        rate.moduleCompleted("b", 1);
        rate.moduleCompleted("c", 0);
        assertEquals(Long.valueOf(1), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("unknown1", 0);
        rate.moduleCompleted("unknown2", 0);
        assertEquals(Long.valueOf(1), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("unknown3", 0);
        assertEquals(Long.valueOf(0), rate.snapshot().estimatedRemainingDocuments());
    }

    @Test public void priorDensityAndResumedFilesKeepAConsistentTotal() {
        var clock = new AtomicLong();
        var rate = new IndexRate(clock::get, 6, java.util.Map.of(
            "docs:a", 1L, "docs:b", 1L, "docs:c", 50L, "docs:d", 50L, "fileDocs:a", 1L, "fileDocs:b", 1L));
        assertEquals(Long.valueOf(104), rate.estimatedTotalDocuments());
        rate.resume("docs:a", 1);
        long remaining = 103;
        for (var key : java.util.List.of("docs:b", "docs:c", "docs:d", "fileDocs:a", "fileDocs:b")) {
            long count = key.equals("docs:c") || key.equals("docs:d") ? 50 : 1;
            clock.addAndGet(10_000);
            rate.moduleCompleted(key, count);
            remaining -= count;
            assertEquals(Long.valueOf(remaining), rate.snapshot().estimatedRemainingDocuments());
            assertEquals(Long.valueOf(104), rate.estimatedTotalDocuments());
            assertEquals(104, rate.documents() + remaining);
        }
    }

    @Test public void skewedFirstModuleBlendsRemainingPriorDensity() {
        var prior = new java.util.HashMap<String, Long>();
        for (int i = 0; i < 100; i++) { prior.put("known" + i, 4L); }
        var rate = new IndexRate(() -> 0L, 200, prior);
        assertEquals(Long.valueOf(800), rate.estimatedTotalDocuments());
        rate.moduleCompleted("known0", 400);
        // 400 observed + 396 prior; extrapolate 7.96 across 100 unknowns.
        assertEquals(Long.valueOf(1592), rate.estimatedTotalDocuments());
        assertEquals(Long.valueOf(1192), rate.snapshot().estimatedRemainingDocuments());
    }

    @Test public void folderFilesExtrapolateChunksPerByteSoAHugeFileIsCountedUpFront() {
        // Nine small files and one a thousand times larger, at one chunk per 1000 bytes.
        var sizes = new java.util.HashMap<String, Long>();
        for (int i = 0; i < 9; i++) { sizes.put("fileDocs:small" + i, 1_000L); }
        sizes.put("fileDocs:huge", 1_000_000L);
        var rate = new IndexRate(() -> 0L, 10, null, sizes);
        assertNull("Nothing observed yet", rate.estimatedTotalDocuments());
        rate.moduleCompleted("fileDocs:small0", 1);
        assertEquals("Per byte, not per file: the huge file is in the estimate at once",
            Long.valueOf(1_008), rate.snapshot().estimatedRemainingDocuments());
        long previous = Long.MAX_VALUE;
        for (int i = 1; i < 9; i++) {
            rate.moduleCompleted("fileDocs:small" + i, 1);
            long remaining = rate.snapshot().estimatedRemainingDocuments();
            assertTrue("The estimate does not grow while the work matches it", remaining <= previous);
            previous = remaining;
        }
        assertEquals(Long.valueOf(1_000), rate.snapshot().estimatedRemainingDocuments());
        assertEquals(Long.valueOf(1_009), rate.estimatedTotalDocuments());
        rate.moduleCompleted("fileDocs:huge", 1_000);
        assertEquals(Long.valueOf(0), rate.snapshot().estimatedRemainingDocuments());
    }

    @Test public void modulesKeepPerModuleDensityBesideSizedFiles() {
        var sizes = java.util.Map.of("fileDocs:a", 2_000L, "fileDocs:b", 6_000L);
        // Four modules and two files.
        var rate = new IndexRate(() -> 0L, 6, null, sizes);
        rate.moduleCompleted("docs:m1", 10);
        rate.moduleCompleted("docs:m2", 30);
        // Modules: 20 per module for two more; files: no file observed yet, so the per-unit density (20) each.
        assertEquals(Long.valueOf(80), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("fileDocs:a", 4);
        // Files: 4 chunks per 2000 bytes -> 12 for the 6000-byte file; modules unchanged.
        assertEquals(Long.valueOf(52), rate.snapshot().estimatedRemainingDocuments());
        rate.moduleCompleted("docs:m3", 20);
        rate.moduleCompleted("docs:m4", 20);
        assertEquals(Long.valueOf(12), rate.snapshot().estimatedRemainingDocuments());
    }

    @Test public void sizedPriorCountsStayExactAndUnknownFilesUseTheirBytes() {
        var sizes = java.util.Map.of("fileDocs:known", 1_000L, "fileDocs:new", 5_000L);
        var rate = new IndexRate(() -> 0L, 2, java.util.Map.of("fileDocs:known", 3L), sizes);
        // Prior density 3 per 1000 bytes -> 15 for the new 5000-byte file, plus the known 3.
        assertEquals(Long.valueOf(18), rate.estimatedTotalDocuments());
        rate.moduleCompleted("fileDocs:known", 3);
        assertEquals(Long.valueOf(15), rate.snapshot().estimatedRemainingDocuments());
    }

}