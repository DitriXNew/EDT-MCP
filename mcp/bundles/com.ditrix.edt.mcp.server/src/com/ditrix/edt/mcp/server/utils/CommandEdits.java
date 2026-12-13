/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;


import java.util.List;
import java.util.Objects;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Applier;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.EditResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Exporter;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Planner;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.ReadBack;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.SectionChangedException;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Verifier;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.google.gson.JsonObject;

/** Sequences validation, transactional mutation, export and post-commit readback. */
final class CommandEdits
{
    private CommandEdits() { }

    /**
     * The edit over its seams. A refused batch never opens a write; an accepted one is planned again inside
     * the write, verified against the stored section, and that plan is the one applied. Once the write has
     * committed, the exports are submitted ({@link #submitExports}) and only then is the section read back;
     * neither step throws.
     * <p>
     * Every outcome that is not a refusal says what it knows about an adopted owner's state: a plan that is
     * applied through what the transaction did ({@link EditResult#record}), a plan that needs no write - found
     * so in the read, which then opens none, or by the write's own planning - through the plan itself
     * ({@link EditResult#recordUnchanged}).
     */
    static EditResult edit(IBmModel model, List<JsonObject> entries, Planner planner, Verifier verifier, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        Applier applier, ReadBack readBack, Exporter exporter, String ownerFqn)
    {
        // Asked before anything is written: a write that could not submit its exports must not start.
        Objects.requireNonNull(exporter, "exporter"); //$NON-NLS-1$
        EditResult result = new EditResult();
        String[] staleNoOp = new String[1];
        PlanResult planned = BmTransactions.read(model, "Plan command interface edit", (tx, pm) -> { //$NON-NLS-1$
            PlanResult p = planner.plan(tx, entries);
            // A no-op never reaches the write, so it is checked against the stored section here.
            if (p.error == null && p.plan.isEmpty())
            {
                staleNoOp[0] = verifier.staleReason(tx, p.plan);
            }
            return p;
        });
        if (planned.error != null)
        {
            result.error = planned.error;
            return result;
        }
        if (staleNoOp[0] != null)
        {
            result.error = sectionChangedError(ownerFqn, staleNoOp[0]);
            return result;
        }
        result.plan = planned.plan;
        if (!planned.needsWrite())
        {
            // No write is opened, so what the answer says about an adopted owner's state comes from the plan.
            result.recordUnchanged(planned);
            return result;
        }
        EditResult written;
        try
        {
            // The earlier read may be stale by now, and a deadlock retry re-runs this body afresh.
            written = BmTransactions.write(model, "Edit command interface", (tx, pm) -> { //$NON-NLS-1$
                PlanResult fresh = planner.plan(tx, entries);
                if (fresh.error != null)
                {
                    throw new SectionChangedException(fresh.error);
                }
                String stale = verifier.staleReason(tx, fresh.plan);
                if (stale != null)
                {
                    throw new SectionChangedException(stale);
                }
                EditResult applied = new EditResult();
                applied.plan = fresh.plan;
                if (fresh.needsWrite())
                {
                    applied.record(applier.apply(tx, pm, fresh.plan));
                }
                else
                {
                    // Everything the batch asks for, the owner's state too, was done since the read: nothing
                    // is applied, and the answer is the one of the no-op that never opens the write.
                    applied.recordUnchanged(fresh);
                }
                return applied;
            });
        }
        catch (SectionChangedException e)
        {
            result.plan = null;
            result.error = sectionChangedError(ownerFqn, e.getMessage());
            return result;
        }
        // The write committed. Its exports go first: nothing below may run ahead of them or skip them.
        submitExports(written, exporter);
        readBack(model, written, readBack);
        return written;
    }

    /**
     * Submits the export of every top object a committed write changed: the section's own file and the owner
     * whose state the write switched. Each is attempted on its own - a refused export of the section, or one
     * that throws, must not leave a switched owner's {@code .mdo} unqueued. A write that only switched the
     * owner's state has no section file to export; one that changed nothing submits nothing. Never throws.
     * Package-visible for tests.
     *
     * @param written the committed write; gets {@link EditResult#exports} and {@link EditResult#persisted}
     * @param exporter queues one top object's export
     */
    static void submitExports(EditResult written, Exporter exporter)
    {
        for (String fqn : new String[] { written.writtenFqn, written.ownerFqn })
        {
            if (fqn != null && !written.exports.containsKey(fqn))
            {
                written.exports.put(fqn, Boolean.valueOf(submitted(exporter, fqn)));
            }
        }
        written.persisted = !written.exports.isEmpty() && !written.exports.containsValue(Boolean.FALSE);
    }

    private static boolean submitted(Exporter exporter, String fqn)
    {
        try
        {
            return exporter.submit(fqn);
        }
        catch (RuntimeException e) // NOSONAR one export that fails must not skip the next one, nor the answer
        {
            Log.error("Cannot submit the export of " + fqn + " after its write committed", e); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
    }

    /**
     * Reads back what the written section stores, after its exports were submitted. A write that left the
     * section's own file alone has nothing to read back. Never throws: the write is committed, so a read that
     * fails is recorded in {@link EditResult#readBackError} for the answer to say so.
     */
    private static void readBack(IBmModel model, EditResult written, ReadBack readBack)
    {
        String writtenFqn = written.writtenFqn;
        if (writtenFqn == null)
        {
            return;
        }
        Plan plan = written.plan;
        try
        {
            written.stored = BmTransactions.read(model, "Read back command interface", //$NON-NLS-1$
                (tx, pm) -> readBack.read(tx, writtenFqn, plan));
        }
        catch (RuntimeException e) // NOSONAR the change is committed and exported: reported, never thrown
        {
            Log.error("Cannot read back " + writtenFqn + " after its write committed", e); //$NON-NLS-1$ //$NON-NLS-2$
            written.readBackError = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage()
                : e.getClass().getSimpleName();
        }
    }

    /** The refusal when the section changed between validation and the write. */
    static String sectionChangedError(String ownerFqn, String why)
    {
        return "The command interface of " + ownerFqn + " changed while this call was writing it, and the " //$NON-NLS-1$ //$NON-NLS-2$
            + "batch no longer applies: " + why + " Nothing was changed; read it again with " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details and retry."; //$NON-NLS-1$
    }
}
