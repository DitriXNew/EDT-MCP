/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Annotates serialized tool failures with the strongest available evidence of mutation. */
public final class MutationMarkers
{
    private MutationMarkers()
    {
    }

    /**
     * Adds the post-mutation marker to an already-built error result.
     *
     * <p>This is the return-path counterpart of {@link ToolResult#errorAfterMutation(String)}. A writer may
     * build or catch an ordinary error deep below the line that knows whether its transaction has
     * committed. Rebuilding the message there is both lossy and easy to forget; the request's write
     * scope instead calls this once, at the result choke point. Only an explicit
     * {@code success:false} JSON object is changed. Successes, Markdown payloads and malformed
     * strings pass through byte-for-byte.</p>
     *
     * @param result the tool result about to be returned
     * @return {@code result}, or the same error object carrying {@code mutationCommitted:true}
     */
    public static String markErrorAfterMutation(String result)
    {
        return markError(result, ToolResult.KEY_MUTATION_COMMITTED);
    }

    /** Adds {@code mutationOutcomeUnknown:true} to an already-built explicit error result. */
    public static String markErrorWithUnknownMutationOutcome(String result)
    {
        return markError(result, ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
    }

    /**
     * An error answered after the operation was admitted to change something: marked
     * {@code mutationOutcomeUnknown:true} and told so in its text ({@link McpConstants#OUTCOME_UNKNOWN}), unless it
     * carries a recorded commit, which outranks uncertainty. Existing unknown markers receive the canonical text
     * too, without duplicating it. Success and non-JSON pass unchanged.
     */
    public static String markErrorAfterAdmittedMutation(String result)
    {
        return markErrorAfterAdmittedMutation(result, true);
    }

    /**
     * Normalizes existing mutation evidence, adding unknown only when {@code admitted} is true. A previously
     * recorded unknown is evidence in its own right, even if this phase admitted no mutation.
     */
    public static String markErrorAfterAdmittedMutation(String result, boolean admitted)
    {
        JsonObject object = ToolResult.explicitError(result);
        if (object == null)
        {
            return result;
        }
        try
        {
            if (isTrue(object.get(ToolResult.KEY_MUTATION_COMMITTED)))
            {
                object.remove(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
                return GsonProvider.toJson(object);
            }
            if (!admitted && !isTrue(object.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN))) return result;
            JsonElement error = object.get(ToolResult.KEY_ERROR);
            String message = error != null && error.isJsonPrimitive() ? error.getAsString()
                : McpConstants.UNKNOWN_ERROR;
            if (!message.contains(McpConstants.OUTCOME_UNKNOWN))
            {
                object.addProperty(ToolResult.KEY_ERROR, message + " " + McpConstants.OUTCOME_UNKNOWN); //$NON-NLS-1$
            }
            object.addProperty(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
            return GsonProvider.toJson(object);
        }
        catch (RuntimeException e)
        {
            return result;
        }
    }

    /**
     * The marker an error answer carries, for a job failure that keeps it.
     *
     * @param errorJson the error answer
     * @return the marker's key, or {@code null} when the answer is not an error or carries none
     */
    public static String markerOf(String errorJson)
    {
        JsonObject object = ToolResult.explicitError(errorJson);
        if (object == null)
        {
            return null;
        }
        if (isTrue(object.get(ToolResult.KEY_MUTATION_COMMITTED)))
        {
            return ToolResult.KEY_MUTATION_COMMITTED;
        }
        return isTrue(object.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN)) ? ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN
            : null;
    }

    private static boolean isTrue(JsonElement element)
    {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
            && element.getAsBoolean();
    }

    private static String markError(String result, String marker)
    {
        JsonObject object = ToolResult.explicitError(result);
        if (object == null)
        {
            return result;
        }
        try
        {
            // The markers are a strongest-known-state classification, not independent flags.
            // A known commit outranks uncertainty (for example: project 1 cleaned, project 2 then
            // failed opaquely), and a later uncertainty stamp must never weaken an existing fact.
            if (ToolResult.KEY_MUTATION_COMMITTED.equals(marker))
            {
                object.remove(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
            }
            else
            {
                JsonElement committed = object.get(ToolResult.KEY_MUTATION_COMMITTED);
                if (isTrue(committed))
                {
                    return GsonProvider.toJson(object);
                }
            }
            object.addProperty(marker, true);
            return GsonProvider.toJson(object);
        }
        catch (RuntimeException e)
        {
            return result;
        }
    }
}
