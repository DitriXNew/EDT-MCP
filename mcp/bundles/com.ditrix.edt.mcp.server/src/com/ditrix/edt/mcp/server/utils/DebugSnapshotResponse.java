/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.emf.common.util.URI;

import com._1c.g5.v8.dt.debug.core.model.IBslStackFrame;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * The suspended-thread snapshot shared by every debug tool that hands out a stop point
 * ({@code wait_for_break}, {@code step}, {@code debug_pause}): thread id and name, the stack
 * frames with stable {@code frameRef}s, and {@code topFrameRef}.
 */
public final class DebugSnapshotResponse
{
    private static final String KEY_AUTO_RESOLVED = "autoResolved"; //$NON-NLS-1$

    private static final String KEY_SERVER_TARGET = "serverTarget"; //$NON-NLS-1$

    private DebugSnapshotResponse()
    {
        // utility class
    }

    /**
     * Adds the snapshot of a suspended thread to {@code result}. Every stack frame is registered
     * under {@code applicationId}, the key the snapshot lives under, so follow-up tools
     * (get_variables, evaluate_expression, step) can address it by {@code frameRef} and forgetting
     * the session drops it. {@code autoResolved} and {@code serverTarget} are emitted only when true.
     *
     * @param result the result to extend (its own outcome keys are left untouched)
     * @param snapshot the suspend snapshot to render
     * @param registry the registry that issues the frame references
     * @param applicationId the canonical id of the debug session
     * @param autoResolved whether the session was auto-resolved from a blank id
     * @param serverTarget whether the session was resolved via the 1C debug-server bridge
     * @return {@code result}, for chaining
     * @throws DebugException if the thread's stack cannot be read
     */
    public static ToolResult appendSnapshot(ToolResult result, DebugSessionRegistry.SuspendSnapshot snapshot,
        DebugSessionRegistry registry, String applicationId, boolean autoResolved, boolean serverTarget)
        throws DebugException
    {
        IThread thread = snapshot.thread;
        List<Map<String, Object>> frames = new ArrayList<>();
        IStackFrame[] stackFrames = thread.getStackFrames();
        for (int i = 0; i < stackFrames.length; i++)
        {
            IStackFrame f = stackFrames[i];
            long frameRef = registry.registerFrame(f, applicationId);
            Map<String, Object> dto = new LinkedHashMap<>();
            dto.put("frameIndex", i); //$NON-NLS-1$
            dto.put("frameRef", frameRef); //$NON-NLS-1$
            dto.put("name", f.getName()); //$NON-NLS-1$
            try
            {
                dto.put("line", f.getLineNumber()); //$NON-NLS-1$
            }
            catch (Exception ex)
            {
                // ignore
            }
            putSourceLocation(dto, f);
            frames.add(dto);
        }
        result.put("threadId", snapshot.threadId) //$NON-NLS-1$
            .put("threadName", thread.getName()) //$NON-NLS-1$
            .put(McpKeys.APPLICATION_ID, applicationId)
            .put("frames", frames); //$NON-NLS-1$
        if (autoResolved)
        {
            result.put(KEY_AUTO_RESOLVED, true);
        }
        if (serverTarget)
        {
            result.put(KEY_SERVER_TARGET, true);
        }
        if (!frames.isEmpty())
        {
            result.put("topFrameRef", frames.get(0).get("frameRef")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return result;
    }

    /**
     * Best-effort: names a BSL frame's module as the {@code fqn} + {@code moduleType} pair and its {@code project},
     * so the caller can chain straight into {@code set_breakpoint} / {@code read_module_source}. The pair is read
     * from the source's spelling alone: the application is suspended, so no model is opened per frame. A non-BSL
     * frame or one with no source gets neither field; the {@code line}/{@code name} fields still describe it.
     */
    private static void putSourceLocation(Map<String, Object> dto, IStackFrame f)
    {
        if (!(f instanceof IBslStackFrame))
        {
            return;
        }
        URI source;
        try
        {
            source = ((IBslStackFrame) f).getSource();
        }
        catch (Exception ex)
        {
            return;
        }
        dto.putAll(sourceLocation(source));
    }

    /**
     * The frame fields of a module source URI: {@code project} with the module pair, or with the project-relative
     * {@code file} and {@code outsideMetadata} for a resource that is not a module of the metadata tree (a base-form
     * module, a file outside {@code src}). A source outside the workspace is only flagged {@code outsideMetadata}:
     * its location is never printed.
     *
     * @param source the frame's source, may be {@code null}
     * @return the fields, empty without a source
     */
    static Map<String, Object> sourceLocation(URI source)
    {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (source == null)
        {
            return fields;
        }
        // toPlatformString(true) decodes the segments, so Cyrillic Names are not left percent-encoded.
        String platformPath = source.isPlatformResource() ? source.toPlatformString(true) : null;
        int projectEnd = platformPath == null ? -1 : platformPath.indexOf('/', 1);
        if (projectEnd < 0 || projectEnd == platformPath.length() - 1)
        {
            fields.put(McpKeys.OUTSIDE_METADATA, Boolean.TRUE);
            return fields;
        }
        fields.put("project", platformPath.substring(1, projectEnd)); //$NON-NLS-1$
        fields.putAll(ModuleAddressAnswer.ofPath(platformPath.substring(projectEnd + 1)).toMap());
        return fields;
    }
}
