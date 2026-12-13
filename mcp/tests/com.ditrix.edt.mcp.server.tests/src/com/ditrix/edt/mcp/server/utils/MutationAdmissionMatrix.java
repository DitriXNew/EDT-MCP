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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The shared matrix of MODEL.md I3/I6 for every tool under a wait cap: where the deadline closes relative to the
 * mutation admission, times how the work ends. Each tool's test drives its own real classification with
 * {@link #body}; {@link #check} states the one expected outcome. Virtual time only: the deadline is closed by the
 * work itself advancing the clock, so no case depends on a wall-clock race.
 */
public final class MutationAdmissionMatrix
{
    /** Operation bound of every case. */
    public static final long OPERATION_MS = 10_000L;

    /** Where the deadline closes, relative to the mutation boundary. */
    public enum Stage
    {
        /** The work ends before its boundary (validation, refusal); the deadline stays live. */
        PRE,
        /** The deadline closes before the boundary is reached (lock, connection, staging, consent, pre-read). */
        EXPIRED_PRE,
        /** The boundary is reached only after the caller was answered. */
        LATE,
        /** Admitted, the work ends in time. */
        POST,
        /** Admitted, the deadline closes while the mutation runs. */
        EXPIRED_POST
    }

    /** How the work ends. */
    public enum Ending
    {
        RETURN, ERROR, THROW
    }

    /** One case and what the work observed. */
    public static final class Case
    {
        public final Stage stage;
        public final Ending ending;
        public final AtomicLong nanos = new AtomicLong();
        public final AtomicBoolean mutated = new AtomicBoolean();
        public final AtomicBoolean lateRefused = new AtomicBoolean();
        public final CountDownLatch answered = new CountDownLatch(1);
        public final CountDownLatch workDone = new CountDownLatch(1);

        Case(Stage stage, Ending ending)
        {
            this.stage = stage;
            this.ending = ending;
        }

        public LongSupplier clock()
        {
            return nanos::get;
        }

        /** A consent-operation budget on this case's clock; headless, so consent never suspends it. */
        public ConsentOperationBudget budget()
        {
            return new ConsentOperationBudget(OPERATION_MS, HostKind.HEADLESS, clock());
        }

        /** Closes the live deadline: advances past it and lets the waiting caller observe it at once. */
        public void expire()
        {
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(OPERATION_MS * 10));
            ToolWaitBudget.innerWaitMs(1L);
        }

        /** Called by the test after the tool answered: lets a {@link Stage#LATE} work reach its boundary. */
        public void answeredThenAwaitWork() throws InterruptedException
        {
            answered.countDown();
            assertTrue("the work must end", workDone.await(30, TimeUnit.SECONDS)); //$NON-NLS-1$
        }

        @Override
        public String toString()
        {
            return stage + "/" + ending; //$NON-NLS-1$
        }
    }

    private MutationAdmissionMatrix()
    {
    }

    /** Every case. */
    public static List<Case> cases()
    {
        List<Case> all = new ArrayList<>();
        for (Stage stage : Stage.values())
        {
            for (Ending ending : Ending.values())
            {
                all.add(new Case(stage, ending));
            }
        }
        return all;
    }

    /** The part before the boundary; the deadline closes here for EXPIRED_PRE and LATE. */
    public static void beforeBoundary(Case c)
    {
        if (c.stage == Stage.EXPIRED_PRE || c.stage == Stage.LATE)
        {
            c.expire();
        }
        if (c.stage == Stage.LATE)
        {
            try
            {
                c.answered.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Whether the work ends before reaching its boundary ({@link Stage#PRE}): its ending happens here. */
    public static boolean endsBeforeBoundary(Case c)
    {
        return c.stage == Stage.PRE;
    }

    /** The part after admission: the mutation itself, then the ending. */
    public static String afterAdmission(Case c)
    {
        c.mutated.set(true);
        if (c.stage == Stage.EXPIRED_POST)
        {
            c.expire();
        }
        return end(c);
    }

    /** The case's ending as an answer or an exception. */
    public static String end(Case c)
    {
        switch (c.ending)
        {
        case RETURN:
            return "{\"success\":true}"; //$NON-NLS-1$
        case ERROR:
            return "{\"success\":false,\"error\":\"the work failed\"}"; //$NON-NLS-1$
        default:
            throw new IllegalStateException("the work raised"); //$NON-NLS-1$
        }
    }

    /**
     * The whole work around {@link ToolWaitBudget#beginMutation()} - the one boundary every tool uses.
     *
     * @return the work's answer
     */
    public static String body(Case c)
    {
        try
        {
            beforeBoundary(c);
            if (endsBeforeBoundary(c))
            {
                return end(c);
            }
            try
            {
                ToolWaitBudget.beginMutation();
            }
            catch (RuntimeException refused)
            {
                c.lateRefused.set(true);
                throw refused;
            }
            return afterAdmission(c);
        }
        finally
        {
            c.workDone.countDown();
        }
    }

    /**
     * The expected outcome of every case.
     *
     * @param c the case, after the tool answered and the work ended
     * @param answer the tool's answer
     * @param unadmittedText the text an unfinished, unadmitted answer must carry ({@code null}: none required)
     */
    public static void check(Case c, String answer, String unadmittedText)
    {
        JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
        boolean success = json.get("success").getAsBoolean(); //$NON-NLS-1$
        boolean unknown = isTrue(json.get("mutationOutcomeUnknown")) || isTrue(json.get("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        boolean admitted = c.stage == Stage.POST || c.stage == Stage.EXPIRED_POST;
        assertEquals(c + ": the mutation runs only when admitted", admitted, c.mutated.get()); //$NON-NLS-1$
        if (c.stage == Stage.EXPIRED_PRE || c.stage == Stage.LATE)
        {
            assertTrue(c + ": a closed deadline refuses the boundary", c.lateRefused.get()); //$NON-NLS-1$
        }
        boolean expectSuccess = c.ending == Ending.RETURN && (c.stage == Stage.PRE || c.stage == Stage.POST);
        assertEquals(c + ": success " + answer, expectSuccess, success); //$NON-NLS-1$
        assertEquals(c + ": unknown exactly when admitted and not successful " + answer, //$NON-NLS-1$
            admitted && !success, unknown);
        if (unknown && !isTrue(json.get("mutationCommitted"))) //$NON-NLS-1$
        {
            assertFalse(c + ": an unknown outcome invites no retry " + answer, //$NON-NLS-1$
                json.get("error").getAsString().contains(McpConstants.CHANGED_NOTHING)); //$NON-NLS-1$
        }
        boolean unfinishedUnadmitted = c.stage == Stage.EXPIRED_PRE || c.stage == Stage.LATE;
        if (unfinishedUnadmitted && unadmittedText != null)
        {
            assertTrue(c + ": says it changed nothing " + answer, //$NON-NLS-1$
                json.get("error").getAsString().contains(unadmittedText)); //$NON-NLS-1$
        }
    }

    private static boolean isTrue(JsonElement element)
    {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
            && element.getAsBoolean();
    }
}
