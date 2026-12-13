/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.util.TreeSet;

import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.ToolLane;
import com.ditrix.edt.mcp.server.execution.InFlightToolCalls;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/** Explains a refusal using the occupancy of the lane the caller actually needed. */
final class BusyToolReply
{
    private final ServerRuntime server;

    BusyToolReply(ServerRuntime server)
    {
        this.server = server;
    }

    /**
     * What the agent reads when its call was not started: that nothing ran, why, what EDT is busy with, and
     * what to do.
     *
     * @param toolName the tool as the client named it; quoted back shortened, so the answer stays small whatever
     *            the client sent
     * @param why why the call did not start
     * @param admission the execution slots the call did not get; only what holds them is named
     */
    String notStartedText(String toolName, String why, ToolLane admission)
    {
        StringBuilder busy = new StringBuilder();
        appendActivity(busy, admission);
        String tool = toolName.length() <= MAX_QUOTED_TOOL_NAME ? toolName
            : toolName.substring(0, MAX_QUOTED_TOOL_NAME) + "..."; //$NON-NLS-1$
        // The call history is not offered to a call refused by the very slots it waits for itself.
        String whatToDo = server.laneFor(McpConstants.TOOL_GET_MCP_HISTORY) == admission
            ? String.format("The %s are taken by other calls of the same tools. %s", admission.slots(), //$NON-NLS-1$
                McpConstants.RETRY_SAME_CALL_LATER)
            : String.format("%s To see whether an earlier call of yours is still running, check %s.", //$NON-NLS-1$
                McpConstants.RETRY_SAME_CALL_LATER, McpConstants.TOOL_GET_MCP_HISTORY);
        return String.format(McpConstants.EDT_DID_NOT_START + " %s%n%nEDT is busy with:%s%n%n%s%s", //$NON-NLS-1$
            tool, why, McpConstants.NOTHING_RAN_RETRY_IS_SAFE, busy.length() > 0 ? busy : "\n- (the running operations are not listed)", //$NON-NLS-1$
            whatToDo, isExecutionLane(admission) ? wayOut() : ""); //$NON-NLS-1$
    }

    private void appendActivity(StringBuilder busy, ToolLane admission)
    {
        try
        {
            InFlightToolCalls.Report report = InFlightToolCalls.report(null);
            appendRunning(busy, admission, report);
            // A call past the registry's cap is not listed, so its tool is unknown: it is counted where a call of
            // an unknown tool is admitted.
            if (report.untracked() > 0 && isExecutionLane(admission))
            {
                busy.append("\n- and ").append(report.untracked()).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            // A slot is held until the tool has returned, its result is written and every job it scheduled has
            // ended; an operation past its tool is not in the list above, but it is why a slot is not free.
            int finishing = admission.finishing();
            if (finishing > 0)
            {
                busy.append(String.format("\n- and %d earlier operation%s whose tool has returned and that %s " //$NON-NLS-1$
                    + "still finishing: writing the result, or running a background job", //$NON-NLS-1$
                    finishing, finishing == 1 ? "" : "s", finishing == 1 ? "is" : "are")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            }
        }
        catch (RuntimeException e)
        {
            // the list is a courtesy; the answer must still go out
        }
    }

    private static void appendRunning(StringBuilder busy, ToolLane admission, InFlightToolCalls.Report report)
    {
        for (InFlightToolCalls.Snapshot running : report.calls())
        {
            if (running.admission() != admission)
            {
                // It holds none of these slots - another lane's, or a call of a transport that takes none: it is
                // not why the call did not start.
                continue;
            }
            busy.append("\n- ").append(running.tool()); //$NON-NLS-1$
            if (running.projectName() != null)
            {
                busy.append(" on ").append(running.projectName()); //$NON-NLS-1$
            }
            busy.append(String.format(" (running %d s)", running.elapsedMs() / 1000)); //$NON-NLS-1$
        }
    }

    /** @return whether these are the execution slots: those of every tool that has no lane of its own */
    private boolean isExecutionLane(ToolLane admission)
    {
        return server.laneFor(null) == admission;
    }

    /**
     * What a call refused by the execution slots is told about the tools that inspect or end the work holding
     * them: they are admitted apart and still answer.
     */
    private String wayOut()
    {
        return String.format(" These tools have slots of their own and still answer: %s.", //$NON-NLS-1$
            String.join(", ", new TreeSet<>(server.controlTools()))); //$NON-NLS-1$
    }

    /** How much of a tool name a "not started" answer quotes back. */
    private static final int MAX_QUOTED_TOOL_NAME = 100;
}
