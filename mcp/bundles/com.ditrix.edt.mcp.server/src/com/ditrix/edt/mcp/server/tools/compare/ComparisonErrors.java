/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonReadFailures;
import com.ditrix.edt.mcp.server.utils.compare.PlatformAnswer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/** Extracts a readable reason from platform and tool failures. */
final class ComparisonErrors
{
    private ComparisonErrors()
    {
    }

    /**
     * Why a comparison tree could not be read, or {@code null} when it can be.
     *
     * <h2>Three answers, not two</h2>
     * The view used to be resolved with {@code orElse(null)}, which folded "EDT's comparison
     * service could not be asked" into "EDT says it no longer knows this handle" - and the refusal
     * then told the caller their comparison had been ended outside this server. That is a claim
     * about the comparison built out of a fact about this server's reach, and the two send the
     * caller to opposite places: one starts a new comparison, the other waits a moment and reads
     * the same one again. The comparison is still registered, still holds EDT's slot and still
     * resolves its nodeIds.
     * <p>
     * A pure function of the answer, and separate so it can be pinned for every input - the same
     * reason the launch's refusal decision is one.
     *
     * Generic in what the platform answered with, because that payload is not what it decides on:
     * the three cases are "could not ask", "asked and got nothing" and "asked and got something",
     * and only the last one is a readable tree whatever type carries it.
     *
     * @param <T> what the platform answers with
     * @param answer what the facade said when asked for the view
     * @param comparisonId the comparison the caller quoted
     * @return the refusal message, or {@code null} when {@code answer} carries a usable view
     */
    static <T> String unreadableTreeMessage(PlatformAnswer<T> answer, String comparisonId)
    {
        // The fork itself belongs to the shared vocabulary, not to this tool: get_comparison_node
        // reads a tree too and reached the same three answers, and the one place the decision was
        // written twice is the one place it was made wrongly once.
        ToolResult refusal = ComparisonReadFailures.unreadableTree(answer, comparisonId);
        return refusal == null ? null : messageOf(refusal);
    }

    /**
     * @param comparisonId the comparison that took the slot first
     * @return the refusal text used from the job thread
     */
    static String refusalText(String comparisonId)
    {
        // The SAME sentence the synchronous refusal returns, unwrapped: the situation a caller
        // has to act on is identical, and a second wording of it would drift from the first.
        return messageOf(ComparisonFailures.alreadyRunning(comparisonId));
    }

    /**
     * Reads the message out of one of the shared error results.
     * <p>
     * A background job's failure is free text while the shared refusals are error JSON, so
     * unwrapping is what keeps the job's error the SAME sentence the synchronous path would
     * have returned rather than a second wording of it.
     *
     * @param result one of the shared refusals
     * @return its message
     */
    static String messageOf(ToolResult result)
    {
        return messageOf(result.toJson());
    }

    /**
     * @param errorJson an error result as JSON
     * @return its message, or the JSON itself when it does not carry one
     */
    static String messageOf(String errorJson)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(errorJson);
            if (parsed.isJsonObject())
            {
                JsonElement error = parsed.getAsJsonObject().get("error"); //$NON-NLS-1$
                if (error != null && error.isJsonPrimitive())
                {
                    return error.getAsString();
                }
            }
        }
        catch (RuntimeException e) // NOSONAR a malformed payload falls back to itself
        {
            // The raw payload is still more useful to a reader than a swallowed failure.
        }
        return errorJson;
    }
}
