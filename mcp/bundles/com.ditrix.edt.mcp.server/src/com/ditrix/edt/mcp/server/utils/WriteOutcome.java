// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What a finished metadata-write answer says about the state of the model (#582). One reading of the mutation
 * evidence shared by the delete batch's failure normaliser and {@code apply_metadata_changes}, so no caller decides
 * "nothing was applied" from a weaker reading than the other.
 */
public final class WriteOutcome
{
    /** What the answer proves. */
    public enum Kind
    {
        /** The step succeeded and its changes are on disk. */
        APPLIED,
        /** The model changed but the disk did not follow ({@code persisted:false}). */
        APPLIED_NOT_PERSISTED,
        /** A failure with mutation evidence: it may or may not have changed the model. */
        OUTCOME_UNKNOWN,
        /** A failure with no mutation evidence: nothing was written. */
        NOT_APPLIED
    }

    private WriteOutcome()
    {
    }

    /**
     * Classifies a finished answer. When unsure, the answer is treated as unknown: a non-JSON or non-object answer
     * is {@link Kind#OUTCOME_UNKNOWN}.
     *
     * @param answerJson the answer a write tool returned
     * @return the kind
     */
    public static Kind classify(String answerJson)
    {
        JsonObject result = parse(answerJson);
        if (result == null)
        {
            return Kind.OUTCOME_UNKNOWN;
        }
        if (isTrue(result.get("success"))) //$NON-NLS-1$
        {
            return result.has("persisted") && isFalse(result.get("persisted")) //$NON-NLS-1$ //$NON-NLS-2$
                ? Kind.APPLIED_NOT_PERSISTED : Kind.APPLIED;
        }
        return committed(result) || unknown(result) ? Kind.OUTCOME_UNKNOWN : Kind.NOT_APPLIED;
    }

    /** The answer as an object, or {@code null} when it is not one. */
    public static JsonObject parse(String answerJson)
    {
        try
        {
            JsonElement element = JsonParser.parseString(answerJson);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /** Evidence that a mutation was committed: the marker, {@code committed:true} or a non-empty {@code applied}. */
    public static boolean committed(JsonObject result)
    {
        return isTrue(result.get(ToolResult.KEY_MUTATION_COMMITTED)) || isTrue(result.get("committed")) //$NON-NLS-1$
            || nonEmptyArray(result.get("applied")); //$NON-NLS-1$
    }

    /** Evidence that the outcome is not known: the marker or a non-empty {@code possibleApplied}. */
    public static boolean unknown(JsonObject result)
    {
        return isTrue(result.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN))
            || nonEmptyArray(result.get("possibleApplied")); //$NON-NLS-1$
    }

    private static boolean isTrue(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
            && value.getAsBoolean();
    }

    private static boolean isFalse(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
            && !value.getAsBoolean();
    }

    private static boolean nonEmptyArray(JsonElement value)
    {
        return value != null && value.isJsonArray() && !value.getAsJsonArray().isEmpty();
    }
}
