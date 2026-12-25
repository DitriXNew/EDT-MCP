// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static com.ditrix.edt.mcp.server.utils.DebugFrameFixture.variable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IVariable;
import org.junit.Test;

import com._1c.g5.v8.dt.debug.core.model.IBslVariable;
import com._1c.g5.v8.dt.debug.core.model.values.IBslValue;

/** Reading locals and members that EDT loads in the background (#1585). */
public class FrameVariablesTest
{
    /** Never reached: an answer ends the wait, however late the evaluation job is scheduled. */
    private static final long WAIT_MS = 60_000L;

    /** The row EDT shows until the evaluation answers: no value path. */
    private static IBslVariable placeholder()
    {
        IBslValue value = mock(IBslValue.class);
        IBslVariable variable = mock(IBslVariable.class);
        when(variable.getName()).thenReturn("(evaluating)"); //$NON-NLS-1$
        when(variable.getValue()).thenReturn(value);
        when(variable.isEvaluated()).thenReturn(false);
        return variable;
    }

    private static BoundedJob.Deadline deadline(long ms)
    {
        return new BoundedJob.Deadline(ms);
    }

    /** An object nobody expanded says isEvaluated()=false for good; its value is known all the same. */
    @Test
    public void anUnexpandedObjectIsAReadyLocal() throws Exception
    {
        IBslVariable order = variable("Order"); //$NON-NLS-1$
        IBslVariable total = variable("Total"); //$NON-NLS-1$
        DebugFrameFixture stopped = new DebugFrameFixture(total, order);

        assertArrayEquals("sorted by name, as in EDT", new IVariable[] {order, total}, //$NON-NLS-1$
            FrameVariables.locals(stopped.frame, deadline(WAIT_MS)));
    }

    /** After a step the frame's own getVariables() still answers with the previous stop. */
    @Test
    public void everyCallAsksTheDebuggerAndNeverTheFrameCache() throws Exception
    {
        IBslVariable before = variable("Total"); //$NON-NLS-1$
        IBslVariable after = variable("Total"); //$NON-NLS-1$
        DebugFrameFixture stopped = new DebugFrameFixture(before);
        when(stopped.frame.getVariables()).thenReturn(new IBslVariable[] {before});
        assertSame(before, FrameVariables.locals(stopped.frame, deadline(WAIT_MS))[0]);

        stopped.answerWith(after);
        assertSame(after, FrameVariables.locals(stopped.frame, deadline(WAIT_MS))[0]);
        verify(stopped.frame, never()).getVariables();
    }

    @Test
    public void aDebuggerThatDoesNotAnswerIsReportedAndAskedAgain() throws Exception
    {
        DebugFrameFixture stopped = new DebugFrameFixture((IBslVariable[])null);
        Exception e = assertThrows(FrameVariables.StillEvaluatingException.class,
            () -> FrameVariables.locals(stopped.frame, deadline(30L)));
        assertEquals("EDT is still evaluating local variables", e.getMessage()); //$NON-NLS-1$
        stopped.awaitAsked();

        stopped.answerWith(variable("Order")); //$NON-NLS-1$
        assertEquals(1, FrameVariables.locals(stopped.frame, deadline(WAIT_MS)).length);
    }

    @Test
    public void aFrameWithoutVariablesIsEmpty() throws Exception
    {
        assertEquals(0, FrameVariables.locals(new DebugFrameFixture().frame, deadline(WAIT_MS)).length);
        assertEquals("a frame of another debugger", 0, //$NON-NLS-1$
            FrameVariables.locals(mock(IStackFrame.class), deadline(1L)).length);
    }

    @Test
    public void onlyAFrameOfTheStoppedSideIsReadable() throws Exception
    {
        DebugFrameFixture stopped = new DebugFrameFixture();
        assertTrue(FrameVariables.isReadable(stopped.frame));
        when(stopped.frame.isEnabled()).thenReturn(false);
        assertFalse(FrameVariables.isReadable(stopped.frame));
        assertTrue(FrameVariables.isReadable(mock(IStackFrame.class)));
    }

    @Test
    public void membersAreWaitedForInsteadOfAnEmptyAnswer() throws Exception
    {
        IBslVariable order = variable("Order"); //$NON-NLS-1$
        IBslValue value = order.getValue();
        IBslVariable[] members = {variable("Number")}; //$NON-NLS-1$
        when(value.hasVariables()).thenReturn(true);
        // The first read starts the load and has nothing yet; the value is pending until it ends.
        when(value.getVariables()).thenReturn(new IBslVariable[0], new IBslVariable[0], members);
        when(value.isPending()).thenReturn(true, true, false);

        assertArrayEquals(members, FrameVariables.members(order, deadline(WAIT_MS)));
    }

    @Test
    public void membersThatLandBetweenTheTwoReadsAreNotLost() throws Exception
    {
        IBslVariable order = variable("Order"); //$NON-NLS-1$
        IBslValue value = order.getValue();
        IBslVariable[] members = {variable("Number")}; //$NON-NLS-1$
        when(value.hasVariables()).thenReturn(true);
        when(value.getVariables()).thenReturn(new IBslVariable[0], members);
        when(value.isPending()).thenReturn(false);

        assertArrayEquals(members, FrameVariables.members(order, deadline(1L)));
    }

    @Test
    public void aCollectionThatDoesNotKnowItsSizeYetIsNotEmpty() throws Exception
    {
        IBslVariable rows = variable("Rows"); //$NON-NLS-1$
        IBslValue value = rows.getValue();
        IBslVariable[] unread = {placeholder()};
        IBslVariable[] read = {variable("[0]")}; //$NON-NLS-1$
        when(value.hasVariables()).thenReturn(false, true);
        when(value.isPending()).thenReturn(true, false);
        when(value.getVariables()).thenReturn(unread, read);

        assertArrayEquals(read, FrameVariables.members(rows, deadline(WAIT_MS)));
    }

    @Test
    public void aPathIsWalkedThroughLoadedMembers() throws Exception
    {
        IBslVariable order = variable("Order"); //$NON-NLS-1$
        IBslVariable number = variable("Number"); //$NON-NLS-1$
        when(order.getValue().hasVariables()).thenReturn(true);
        when(order.getValue().getVariables()).thenReturn(new IBslVariable[] {number});
        IVariable[] locals = {order};

        assertSame(order, FrameVariables.resolve(locals, "order", deadline(1L))); //$NON-NLS-1$
        assertSame(number, FrameVariables.resolve(locals, "Order.number", deadline(1L))); //$NON-NLS-1$
        assertNull(FrameVariables.resolve(locals, "Order.Missing", deadline(1L))); //$NON-NLS-1$
        assertNull(FrameVariables.resolve(locals, "Missing.Number", deadline(1L))); //$NON-NLS-1$

        when(order.getValue().isPending()).thenReturn(true);
        Exception e = assertThrows(FrameVariables.StillEvaluatingException.class,
            () -> FrameVariables.resolve(locals, "Order.Number", deadline(30L))); //$NON-NLS-1$
        assertEquals("EDT is still evaluating the members of 'Order'", e.getMessage()); //$NON-NLS-1$
    }
}
