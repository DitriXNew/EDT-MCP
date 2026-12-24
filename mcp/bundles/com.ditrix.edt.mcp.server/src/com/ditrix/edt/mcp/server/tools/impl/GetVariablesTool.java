/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;

import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IVariable;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.DebugFrameResolver;
import com.ditrix.edt.mcp.server.utils.DebugSessionRegistry;
import com.ditrix.edt.mcp.server.utils.FrameVariables;
import com.ditrix.edt.mcp.server.utils.VariableSerializer;

/**
 * Returns variables visible in a stack frame of a suspended thread. Frames can
 * be referenced either by {@code frameRef} (preferred — returned from
 * {@code wait_for_break}) or by {@code threadId + frameIndex} (re-resolved
 * against the live IThread).
 *
 * <p>If {@code expandPath} is supplied, walks the dot-separated path from frame
 * variables and returns its children instead — used to drill into Структуры,
 * Соответствия, Массивы, etc., without exploding the response on the first call.
 */
public class GetVariablesTool implements IMcpTool
{
    private static final String VARIABLES = "variables"; //$NON-NLS-1$
    private static final String COUNT = "count"; //$NON-NLS-1$

    public static final String NAME = "get_variables"; //$NON-NLS-1$
    /** Covers the locals and every level of a path: each of them is one round trip to the debugger. */
    static final long EVALUATION_WAIT_MS = 5_000L;
    static final String FRAME_OF_THE_OTHER_SIDE = "EDT cannot read variables in this frame: the call stack " //$NON-NLS-1$
        + "crosses a client/server call, and only the frames of the stopped side are readable. Use a " //$NON-NLS-1$
        + "frame nearer to the top of the stack, or stop on the other side with set_breakpoint."; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect runtime variables in a paused debug frame. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_variables')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .integerProperty("frameRef", "Stable frame reference returned from wait_for_break") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("threadId", "Thread id (alternative to frameRef)") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("frameIndex", "0-based frame index when using threadId") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("expandPath", "Dot-separated path to expand a nested variable") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty(VARIABLES, "Variables in the frame or expanded node, with name/value/type") //$NON-NLS-1$
            .integerProperty(COUNT, "Number of variables returned") //$NON-NLS-1$
            .booleanProperty("pending", "True while EDT is still evaluating frame variables") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("message", "Retry guidance while evaluation is pending") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public boolean returnsInfobaseData()
    {
        // Frame variables are read straight from the running 1C infobase and may
        // hold personal data (ФИО / СНИЛС / passport / ...): flag for PII redaction.
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        long frameRef = JsonNumbers.extractLongArgument(params, "frameRef", -1L); //$NON-NLS-1$
        long threadId = JsonNumbers.extractLongArgument(params, "threadId", -1L); //$NON-NLS-1$
        int frameIndex = JsonUtils.extractIntArgument(params, "frameIndex", 0); //$NON-NLS-1$
        String expandPath = JsonUtils.extractStringArgument(params, "expandPath"); //$NON-NLS-1$

        DebugSessionRegistry registry = DebugSessionRegistry.get();

        try
        {
            DebugFrameResolver.Resolution fr = DebugFrameResolver.resolve(registry, frameRef, threadId, frameIndex);
            if (fr.error != null)
            {
                return fr.error;
            }
            if (!FrameVariables.isReadable(fr.frame))
            {
                return ToolResult.error(FRAME_OF_THE_OTHER_SIDE).toJson();
            }
            return serializeVariables(registry, fr.frame, expandPath);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ToolResult.error("interrupted").toJson(); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Log.error("Error in get_variables", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Serializes either the children of the variable at {@code expandPath} (when
     * non-empty) or the whole frame, returning the success JSON — or the exact
     * "expandPath not found" error the inline branch produced.
     */
    static String serializeVariables(DebugSessionRegistry registry, IStackFrame frame, String expandPath)
        throws Exception
    {
        return serializeVariables(registry, frame, expandPath, EVALUATION_WAIT_MS);
    }

    static String serializeVariables(DebugSessionRegistry registry, IStackFrame frame, String expandPath,
        long waitMs) throws Exception
    {
        IVariable[] variables;
        try
        {
            BoundedJob.Deadline deadline = new BoundedJob.Deadline(waitMs);
            variables = FrameVariables.locals(frame, deadline);
            if (expandPath != null && !expandPath.isEmpty())
            {
                IVariable resolved = FrameVariables.resolve(variables, expandPath, deadline);
                if (resolved == null)
                {
                    return ToolResult.error("expandPath not found: " + expandPath).toJson(); //$NON-NLS-1$
                }
                variables = FrameVariables.members(resolved, deadline);
            }
        }
        catch (FrameVariables.StillEvaluatingException e)
        {
            return ToolResult.success().put(VARIABLES, List.of()).put(COUNT, 0)
                .put("pending", true).put("message", //$NON-NLS-1$ //$NON-NLS-2$
                    e.getMessage() + ". Retry get_variables with the same " //$NON-NLS-1$
                        + "frameRef or threadId while the thread remains suspended.").toJson(); //$NON-NLS-1$
        }
        List<Map<String, Object>> vars = VariableSerializer.serializeVariables(variables, registry);
        return ToolResult.success()
            .put(VARIABLES, vars)
            .put(COUNT, vars.size())
            .toJson();
    }
}
