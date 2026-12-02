/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ActiveToolCall;

/** The permits and their wait queue, without a transport. */
public class ToolLaneTest
{
    private final List<String> launched = new ArrayList<>();

    @Test
    public void aFreedPermitGoesToTheFirstWaitingCall()
    {
        ToolLane admission = new ToolLane(1, 5);
        assertEquals(ToolLane.Admit.RUN, admission.admit(waiting("a", "s")));
        assertEquals(ToolLane.Admit.QUEUED, admission.admit(waiting("b", "s")));
        assertEquals(ToolLane.Admit.QUEUED, admission.admit(waiting("c", "s")));
        admission.release();
        assertEquals(List.of("b"), launched);
        admission.release();
        assertEquals(List.of("b", "c"), launched);
        admission.release();
        assertEquals("no one waits: the permit is free again", 1, admission.availablePermits());
    }

    @Test
    public void aFullQueueRefuses()
    {
        ToolLane admission = new ToolLane(1, 1);
        admission.admit(waiting("a", "s"));
        assertEquals(ToolLane.Admit.QUEUED, admission.admit(waiting("b", "s")));
        assertEquals(ToolLane.Admit.FULL, admission.admit(waiting("c", "s")));
    }

    @Test
    public void aSessionsWaitingCallsLeaveTheQueueInOneStepAndNeverStart()
    {
        ToolLane admission = new ToolLane(1, 5);
        admission.admit(waiting("running", "x"));
        ToolLane.Waiting first = waiting("x-1", "x");
        admission.admit(first);
        admission.admit(waiting("y-1", "y"));
        ToolLane.Waiting second = waiting("x-2", "x");
        admission.admit(second);

        assertEquals("the session's calls, in arrival order", List.of(first.call(), second.call()),
            admission.removeQueuedOf("x"));
        assertEquals(1, admission.queued());
        admission.release();
        admission.release();
        assertEquals("only the other session's call starts", List.of("y-1"), launched);
    }

    private ToolLane.Waiting waiting(String name, String session)
    {
        return new ToolLane.Waiting(mock(ActiveToolCall.class), session, () -> launched.add(name));
    }
}
