/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The complete MODEL.md round-9 product, through the classifier used by the real capped caller. */
@RunWith(Parameterized.class)
public class ToolWaitBudgetOutcomeTest
{
    enum Ending
    {
        COMPLETED_OK, COMPLETED_ERROR, COMPLETED_FAILURE, COMPLETED_CANCELLED,
        TIMED_OUT_BEFORE_START, TIMED_OUT, INTERRUPTED, NOT_RUN;

        BoundedJob.Outcome outcome()
        {
            return name().startsWith("COMPLETED") ? BoundedJob.Outcome.COMPLETED //$NON-NLS-1$
                : BoundedJob.Outcome.valueOf(name());
        }

        Throwable failure()
        {
            return switch (this)
            {
                case COMPLETED_FAILURE -> new IllegalStateException("lookup failed"); //$NON-NLS-1$
                case COMPLETED_CANCELLED -> new OperationCanceledException("lookup cancelled"); //$NON-NLS-1$
                default -> null;
            };
        }
    }

    enum Marker { NONE, UNKNOWN, COMMITTED, BOTH }

    @Parameterized.Parameters(name = "{0}, entered={1}, admitted={2}, prior={3}, marker={4}, canonical={5}") //$NON-NLS-1$
    public static Collection<Object[]> cases()
    {
        List<Object[]> cases = new ArrayList<>();
        for (Ending ending : Ending.values())
            for (boolean entered : new boolean[] {false, true})
                for (boolean admitted : new boolean[] {false, true})
                {
                    if (admitted && !entered) continue;
                    if (ending.outcome() == BoundedJob.Outcome.COMPLETED && !entered) continue;
                    if ((ending == Ending.TIMED_OUT_BEFORE_START || ending == Ending.NOT_RUN) && entered) continue;
                    for (boolean prior : new boolean[] {false, true})
                        for (Marker marker : Marker.values())
                            for (boolean canonical : new boolean[] {false, true})
                                cases.add(new Object[] {ending, entered, admitted, prior, marker, canonical});
                }
        return cases;
    }

    private final Ending ending;
    private final boolean entered;
    private final boolean admitted;
    private final boolean prior;
    private final Marker marker;
    private final boolean canonical;

    public ToolWaitBudgetOutcomeTest(Ending ending, boolean entered, boolean admitted, boolean prior,
        Marker marker, boolean canonical)
    {
        this.ending = ending;
        this.entered = entered;
        this.admitted = admitted;
        this.prior = prior;
        this.marker = marker;
        this.canonical = canonical;
    }

    @Test
    public void outcomeTextAndStrongestMutationEvidenceFollowTheTable()
    {
        String message = "tool failure" + (canonical ? " " + McpConstants.OUTCOME_UNKNOWN : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ToolResult input = ending == Ending.COMPLETED_OK ? ToolResult.success() : ToolResult.error(message);
        input.put("detail", List.of("preserved")); //$NON-NLS-1$ //$NON-NLS-2$
        if (marker == Marker.UNKNOWN || marker == Marker.BOTH) input.put(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
        if (marker == Marker.COMMITTED || marker == Marker.BOTH) input.put(ToolResult.KEY_MUTATION_COMMITTED, true);
        String original = input.toJson();
        Throwable failure = ending.failure();
        String answer = ToolWaitBudget.classify("phase", 60_000L, //$NON-NLS-1$
            new BoundedJob.Result(ending.outcome(), 1L, failure), original, entered, admitted, prior);
        if (ending == Ending.COMPLETED_OK)
        {
            assertEquals("successful answers pass through byte for byte", original, answer); //$NON-NLS-1$
            return;
        }
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        String error = json.get(ToolResult.KEY_ERROR).getAsString();
        boolean committed = marker == Marker.COMMITTED || marker == Marker.BOTH;
        boolean unknown = !committed && (admitted || prior || marker == Marker.UNKNOWN);
        assertFalse(json.get(ToolResult.KEY_SUCCESS).getAsBoolean());
        assertEquals(committed, json.has(ToolResult.KEY_MUTATION_COMMITTED));
        assertEquals(unknown, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertEquals(JsonParser.parseString(original).getAsJsonObject().get("detail"), json.get("detail")); //$NON-NLS-1$ //$NON-NLS-2$
        int occurrences = error.split(java.util.regex.Pattern.quote(McpConstants.OUTCOME_UNKNOWN), -1).length - 1;
        assertEquals(unknown || canonical && ending == Ending.COMPLETED_ERROR ? 1 : 0, occurrences);
        if (ending.outcome() == BoundedJob.Outcome.COMPLETED)
        {
            // Ratchet: completed errors describe completion, regardless of the supplied timeout and markers.
            assertFalse(error, error.contains("did not finish within")); //$NON-NLS-1$
            assertFalse(error, error.contains(McpConstants.ENDS_THE_WAIT));
            assertFalse(error, error.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
            assertTrue(error, error.contains(failure == null ? "tool failure" : failure.getMessage())); //$NON-NLS-1$
            if (failure == null && (!admitted && !prior || committed) && marker != Marker.BOTH
                && (marker != Marker.UNKNOWN || canonical)) assertEquals(original, answer);
        }
        else
        {
            assertEquals(entered, error.contains(McpConstants.ENDS_THE_WAIT));
            assertEquals(!entered, error.contains("EDT did not start phase")); //$NON-NLS-1$
            assertEquals(!entered && !admitted && !prior && marker == Marker.NONE,
                error.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        }
        assertEquals("classification is idempotent", answer, //$NON-NLS-1$
            MutationMarkers.markErrorAfterAdmittedMutation(answer, admitted || prior));
    }
}
