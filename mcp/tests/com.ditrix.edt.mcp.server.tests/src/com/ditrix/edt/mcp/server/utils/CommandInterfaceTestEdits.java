/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Applied;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.EditResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Exporter;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.StateStep;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Runs the real edit flow of {@link CommandInterfaceSupport} over model-free seams and records what happened
 * in which order, also for tests outside this package, which cannot reach the seams.
 */
public final class CommandInterfaceTestEdits
{
    /** The owner of {@link CommandInterfaceTestSections#salesSection()}. */
    public static final String OWNER = "Subsystem.Sales"; //$NON-NLS-1$

    /** The top object of that section's own file. */
    public static final String SECTION_FQN = OWNER + ".CommandInterface"; //$NON-NLS-1$

    /** The event of the write transaction applying the plan. */
    public static final String APPLY = "apply"; //$NON-NLS-1$

    /** The event of the write transaction returning, which is its commit. */
    public static final String COMMIT = "commit"; //$NON-NLS-1$

    /** The event of the section being read back. */
    public static final String READ_BACK = "readBack"; //$NON-NLS-1$

    private CommandInterfaceTestEdits()
    {
        // fixture
    }

    /**
     * @param topObjectFqn the top object
     * @return the event of its export being submitted
     */
    public static String export(String topObjectFqn)
    {
        return "export " + topObjectFqn; //$NON-NLS-1$
    }

    /** One run of the edit. */
    public static final class Run
    {
        /** What the edit returned, or {@code null} when it threw. */
        public EditResult result;
        /** What the edit threw, or {@code null}. */
        public RuntimeException thrown;
        /** {@link #APPLY}, {@link #COMMIT}, {@link #export}, {@link #READ_BACK}, in the order they happened. */
        public final List<String> events = new ArrayList<>();
        /** The model the edit ran against, a mock. */
        public IBmModel model;
    }

    /**
     * Hides {@code CommonCommand.Print} in the sales section through the real edit flow.
     *
     * @param switchedOwner the owner whose state the write switches, or {@code null} for a section of the
     *     project's own
     * @param exporter what EDT answers to the export of one top object; may throw
     * @param applyFailure thrown by the write transaction after it applied the plan, or {@code null}
     * @param readBackFailure thrown by the read-back, or {@code null} for one that works
     * @return the run
     */
    public static Run hidePrint(String switchedOwner, Exporter exporter, RuntimeException applyFailure,
        RuntimeException readBackFailure)
    {
        Run run = new Run();
        IBmTransaction readTx = mock(IBmTransaction.class);
        IBmTransaction writeTx = mock(IBmTransaction.class);
        run.model = mock(IBmModel.class);
        when(run.model.executeReadonlyTask(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            return task.execute(readTx, null);
        });
        when(run.model.execute(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            Object result = task.execute(writeTx, null);
            run.events.add(COMMIT);
            return result;
        });
        List<JsonObject> entries = new ArrayList<>();
        entries.add(JsonParser.parseString("{command:'CommonCommand.Print', visible:false}").getAsJsonObject()); //$NON-NLS-1$
        CommandInterfaceSection section = CommandInterfaceTestSections.salesSection();
        Exporter recording = exporter == null ? null : fqn -> {
            run.events.add(export(fqn));
            return exporter.submit(fqn);
        };
        try
        {
            run.result = CommandInterfaceSupport.edit(run.model, entries, (tx, e) -> section.plan(e, ref -> null),
                (tx, plan) -> null, (tx, pm, plan) -> {
                    assertSame("applied inside the write transaction", writeTx, tx); //$NON-NLS-1$
                    run.events.add(APPLY);
                    if (applyFailure != null)
                    {
                        throw applyFailure;
                    }
                    return new Applied(SECTION_FQN, switchedOwner == null ? null : new StateStep(true, switchedOwner));
                }, (tx, fqn, plan) -> {
                    assertSame("read back in a read transaction of its own", readTx, tx); //$NON-NLS-1$
                    run.events.add(READ_BACK);
                    if (readBackFailure != null)
                    {
                        throw readBackFailure;
                    }
                    JsonObject stored = new JsonObject();
                    stored.addProperty("readBackOf", fqn); //$NON-NLS-1$
                    return stored;
                }, recording, OWNER);
        }
        catch (RuntimeException e)
        {
            run.thrown = e;
        }
        return run;
    }
}
