// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

/**
 * The consent a person gave once for a whole {@code apply_metadata_changes} batch, handed to ONE step of it (#582).
 * <p>
 * The step's own tool still asks its destructive-consent gate, and that gate is satisfied - not bypassed - when a
 * grant for exactly that tool is bound to the thread that asks. The grant is bound only for the duration of one
 * step's write scope ({@code WriteScope.runWithScope}) and carries the batch hash and run id it was given for, so the
 * gate's audit line says what covered the call. A step of another tool, a thread with no grant and a call outside a
 * step all fall through to the normal gate and prompt.
 *
 * @param batchId the id of this batch run
 * @param hash the content hash the person confirmed
 * @param toolName the delegated tool this grant covers, e.g. {@code delete_metadata}
 */
public record BatchConsentGrant(String batchId, String hash, String toolName)
{
    private static final ThreadLocal<BatchConsentGrant> BOUND = new ThreadLocal<>();

    /**
     * Runs {@code work} with {@code grant} bound to this thread (when not {@code null}) and gives the previous
     * binding back afterwards.
     *
     * @param grant the grant, or {@code null} for none
     * @param work the work
     */
    public static void runWith(BatchConsentGrant grant, Runnable work)
    {
        if (grant == null)
        {
            work.run();
            return;
        }
        BatchConsentGrant previous = BOUND.get();
        BOUND.set(grant);
        try
        {
            work.run();
        }
        finally
        {
            if (previous == null)
            {
                BOUND.remove();
            }
            else
            {
                BOUND.set(previous);
            }
        }
    }

    /**
     * The grant covering {@code toolName} on this thread.
     *
     * @param toolName the tool asking for consent
     * @return the grant, or {@code null} when none is bound or it is for another tool
     */
    public static BatchConsentGrant coveringOrNull(String toolName)
    {
        BatchConsentGrant grant = BOUND.get();
        return grant != null && grant.toolName().equals(toolName) ? grant : null;
    }
}
