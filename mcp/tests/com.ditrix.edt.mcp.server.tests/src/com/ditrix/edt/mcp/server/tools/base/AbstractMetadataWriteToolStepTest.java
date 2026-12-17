// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BatchConsentGrant;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The step pipeline of a batch (#582): the write scope carries the step's consent grant, the hand-off gate refuses. */
public class AbstractMetadataWriteToolStepTest
{
    private static final BatchConsentGrant GRANT = new BatchConsentGrant("b1", "h", "delete_metadata",
        List.of("Catalog.Old"));

    private static AbstractMetadataWriteTool.WriteRun run(boolean handOff, BatchConsentGrant grant)
    {
        return new AbstractMetadataWriteTool.WriteRun(0L, () -> handOff, () -> false, () -> null, grant);
    }

    @Test
    public void theStepScopeBindsItsGrantWhileItRunsAndRemovesItAfter()
    {
        BatchConsentGrant[] seen = new BatchConsentGrant[1];
        WriteScope.runWithScope(AbstractMetadataWriteTool.scopeFor(run(true, GRANT)),
            () -> seen[0] = BatchConsentGrant.coveringOrNull("delete_metadata"));
        assertSame("the gate inside the step sees the batch grant", GRANT, seen[0]);
        assertNull("the grant is gone once the step scope ends", BatchConsentGrant.coveringOrNull("delete_metadata"));
    }

    @Test
    public void aDirectCallScopeHasNoGrant()
    {
        BatchConsentGrant[] seen = new BatchConsentGrant[1];
        WriteScope.runWithScope(AbstractMetadataWriteTool.scopeFor(AbstractMetadataWriteTool.WriteRun.DIRECT),
            () -> seen[0] = BatchConsentGrant.coveringOrNull("delete_metadata"));
        assertNull(seen[0]);
    }

    @Test
    public void aNestedUngrantedScopeOnTheSameThreadDoesNotInheritTheGrant()
    {
        BatchConsentGrant[] seen = new BatchConsentGrant[2];
        WriteScope.runWithScope(AbstractMetadataWriteTool.scopeFor(run(true, GRANT)), () -> {
            WriteScope.runWithScope(AbstractMetadataWriteTool.scopeFor(AbstractMetadataWriteTool.WriteRun.DIRECT),
                () -> seen[0] = BatchConsentGrant.coveringOrNull("delete_metadata"));
            seen[1] = BatchConsentGrant.coveringOrNull("delete_metadata");
        });
        assertNull("a direct write nested on the UI thread must prompt on its own", seen[0]);
        assertNotNull("the step's own grant comes back after the nested scope", seen[1]);
    }

    @Test
    public void aRefusedHandOffIsARefusalThatSaysNothingRan()
    {
        String refusal = AbstractMetadataWriteTool.handOffRefusalOrNull("delete_metadata", run(false, null));
        assertNotNull(refusal);
        JsonObject json = JsonParser.parseString(refusal).getAsJsonObject();
        assertFalse(json.get("success").getAsBoolean());
        assertTrue(refusal, json.get("error").getAsString().contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(json.has("mutationCommitted"));
        assertFalse(json.has("mutationOutcomeUnknown"));
    }

    @Test
    public void aStepAfterACommittedStepIsNotACallThatChangedNothing()
    {
        WriteScope.Progress[] seen = new WriteScope.Progress[2];
        WriteScope.runWithScope(AbstractMetadataWriteTool.scopeFor(new AbstractMetadataWriteTool.WriteRun(0L,
            () -> true, () -> false, () -> null, GRANT, true)), () -> seen[0] = WriteScope.currentProgress());
        WriteScope.runWithScope(AbstractMetadataWriteTool.scopeFor(run(true, GRANT)),
            () -> seen[1] = WriteScope.currentProgress());
        assertEquals(WriteScope.Progress.SOMETHING, seen[0]);
        assertEquals(WriteScope.Progress.NOTHING, seen[1]);
    }

    @Test
    public void anAllowedHandOffGoesOn()
    {
        assertNull(AbstractMetadataWriteTool.handOffRefusalOrNull("delete_metadata", run(true, GRANT)));
        assertNull(AbstractMetadataWriteTool.handOffRefusalOrNull("delete_metadata",
            AbstractMetadataWriteTool.WriteRun.DIRECT));
        assertEquals(GRANT, run(true, GRANT).consentGrant());
    }
}
