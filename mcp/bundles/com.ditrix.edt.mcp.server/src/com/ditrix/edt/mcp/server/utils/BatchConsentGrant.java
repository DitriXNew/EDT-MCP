// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

/**
 * The consent a person gave once for a whole {@code apply_metadata_changes} batch, handed to ONE step of it (#582).
 * <p>
 * The step's own tool still asks its destructive-consent gate, and that gate is satisfied - not bypassed - when a
 * grant for exactly that tool is bound to the thread that asks. A grant is built for one step from that step's own
 * (tool, target) pairs and is bound only for the duration of that step's write scope
 * ({@code WriteScope.runWithScope}); it carries the batch hash and run id it was given for, so the gate's audit line
 * says what covered the call. The gate cannot see which target a tool's consent preview is about (previews carry no
 * address), so the target half of the (tool, fqn) match is enforced by the binding: only the step whose targets the
 * person consented to runs with it. A step of another tool, a thread with no grant, a call outside a step and a
 * nested scope bound without a grant all fall through to the normal gate and prompt.
 *
 * @param batchId the id of this batch run
 * @param hash the content hash the person confirmed
 * @param toolName the delegated tool this grant covers, e.g. {@code delete_metadata}
 * @param targets the canonical FQNs of the step this grant was built for
 */
public record BatchConsentGrant(String batchId, String hash, String toolName, java.util.List<String> targets)
{
    private static final ThreadLocal<BatchConsentGrant> BOUND = new ThreadLocal<>();

    /** Copies the target list. */
    public BatchConsentGrant
    {
        targets = targets == null ? java.util.List.of() : java.util.List.copyOf(targets);
    }

    /**
     * Runs {@code work} with exactly {@code grant} bound to this thread - {@code null} binds NONE, so a nested scope
     * without a grant never inherits an outer one - and gives the previous binding back afterwards.
     *
     * @param grant the grant, or {@code null} for none
     * @param work the work
     */
    public static void runWith(BatchConsentGrant grant, Runnable work)
    {
        BatchConsentGrant previous = BOUND.get();
        if (grant == null)
        {
            BOUND.remove();
        }
        else
        {
            BOUND.set(grant);
        }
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
