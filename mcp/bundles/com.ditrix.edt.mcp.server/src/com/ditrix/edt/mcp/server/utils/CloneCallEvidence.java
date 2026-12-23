// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * One clone's admission, commit and publication handshake. Admission/revocation reuse CallEvidence's CAS;
 * the immutable snapshot advances by CAS from an in-transaction plan to committed, then published.
 */
public final class CloneCallEvidence extends BoundedJob.CallEvidence
{
    private enum Phase { PLANNED, COMMITTED, PUBLISHED }

    private record Snapshot(Phase phase, boolean single, List<String> fqns, CommittedCloneInventory inventory) { }

    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();
    private final CountDownLatch publication;
    private final Function<String, CommittedCloneInventory> capture;
    private final long publicationWaitMs;

    public CloneCallEvidence()
    {
        this(CommittedCloneInventory::capture, 100, new CountDownLatch(1));
    }

    /** A controlled capture edge lets unit tests hold publication without sleeping or running EDT. */
    CloneCallEvidence(Function<String, CommittedCloneInventory> capture, long publicationWaitMs,
        CountDownLatch publication)
    {
        this.capture = capture;
        this.publicationWaitMs = publicationWaitMs;
        this.publication = publication;
    }

    /**
     * First statement of the BM transaction body, after any native scheduling/lock wait. BM rolls a deadlocked
     * body back and runs it again inside the same call; the new attempt records its own plan.
     */
    public void enterTransaction()
    {
        if (!enter() && !isEntered())
        {
            throw Refusals.state("The clone call was revoked before model entry; preview again.");
        }
        Snapshot earlier = snapshot.get();
        if (earlier != null && (earlier.phase() != Phase.PLANNED || !snapshot.compareAndSet(earlier, null)))
        {
            throw new IllegalStateException("The clone transaction has already committed; it must not run again.");
        }
    }

    /** Called inside the transaction, before copying, with the name checked by its current plan. */
    public void plan(String fqn)
    {
        plan(true, List.of(fqn));
    }

    /** Called inside the transaction, before copying, with all destination FQNs checked by its current plan. */
    public void plan(List<String> fqns)
    {
        plan(false, fqns);
    }

    private void plan(boolean single, List<String> fqns)
    {
        if (fqns.isEmpty() || !snapshot.compareAndSet(null,
            new Snapshot(Phase.PLANNED, single, List.copyOf(fqns), null)))
        {
            throw new IllegalStateException("A clone transaction must record one nonempty recovery plan.");
        }
    }

    /** The transaction's synchronous commit event: detached facts only, no model reads or parsing. */
    public void committed()
    {
        Snapshot planned = snapshot.get();
        if (planned != null && planned.phase() == Phase.PLANNED)
        {
            snapshot.compareAndSet(planned, new Snapshot(Phase.COMMITTED, planned.single(), planned.fqns(), null));
        }
    }

    /**
     * Wraps the BM call itself, inside WorkspaceModelWrite's supplier. A revoked call cannot start later;
     * a successful BM return records the commit before any parsing, workspace callback or cleanup.
     */
    public String write(Supplier<String> transaction)
    {
        if (isRevoked())
        {
            throw Refusals.state("The clone call was revoked before model entry; preview again.");
        }
        try
        {
            String result = transaction.get();
            // A successful return is also commit proof, even if the platform emitted no event for this task.
            committed();
            Snapshot committed = snapshot.get();
            CommittedCloneInventory inventory;
            try
            {
                inventory = capture.apply(result);
            }
            catch (RuntimeException e)
            {
                // The commit stands; the caller gets a named state, not a raw exception message.
                throw new IllegalStateException("The clone committed, but its result could not be recorded ("
                    + e.getClass().getSimpleName() + ")", e);
            }
            if (!snapshot.compareAndSet(committed,
                new Snapshot(Phase.PUBLISHED, committed.single(), committed.fqns(), inventory)))
            {
                throw new IllegalStateException("Clone publication evidence changed unexpectedly.");
            }
            publication.countDown();
            return result;
        }
        finally
        {
            returned();
        }
    }

    /** Finalizes every caller exit from evidence, independently of the UI wait or intermediate response. */
    public String result(String answered)
    {
        // This also closes admission when a wrapper failed before the BM call was reached.
        if (revoke()) return answered;
        Snapshot observed = snapshot.get();
        if (observed == null || observed.phase() == Phase.PLANNED) return answered;
        if (observed.phase() == Phase.COMMITTED)
        {
            awaitPublication();
            observed = snapshot.get();
        }
        return publicationResult(answered, observed);
    }

    private String publicationResult(String answered, Snapshot observed)
    {
        if (observed.phase() == Phase.PUBLISHED) return observed.inventory().result(answered);

        JsonObject result;
        try
        {
            result = JsonParser.parseString(answered).getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            result = JsonParser.parseString(ToolResult.error("Clone result is unavailable.").toJson()).getAsJsonObject();
        }
        result.addProperty("success", false);
        result.remove("mutationOutcomeUnknown");
        result.addProperty("mutationCommitted", true);
        result.addProperty("persisted", false);
        result.addProperty("manifestPending", true);
        result.remove("fqn");
        result.remove("fqns");
        result.remove("objects");
        result.remove("resources");
        if (observed.single()) result.addProperty("fqn", observed.fqns().get(0));
        else result.add("fqns", GsonProvider.get().toJsonTree(observed.fqns()));
        String reason = result.has(McpKeys.ERROR) && result.get(McpKeys.ERROR).isJsonPrimitive()
            ? result.get(McpKeys.ERROR).getAsString() : "Clone verification did not complete.";
        result.addProperty(McpKeys.ERROR, reason + " The model mutation committed; the resource manifest is pending "
            + "publication. Inspect the planned FQN(s) with get_metadata_details. Do not repeat confirm; "
            + "wait for the running clone operation before recovery.");
        return GsonProvider.toJson(result);
    }

    private void awaitPublication()
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(publicationWaitMs);
        boolean interrupted = Thread.interrupted();
        try
        {
            long remaining;
            while ((remaining = deadline - System.nanoTime()) > 0)
            {
                try
                {
                    if (publication.await(remaining, TimeUnit.NANOSECONDS))
                    {
                        break;
                    }
                    // Timed out: the deadline has passed, so the loop ends.
                }
                catch (InterruptedException e)
                {
                    // A committed clone still needs its inventory; preserve interruption after the short wait.
                    interrupted = true;
                }
            }
        }
        finally
        {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
