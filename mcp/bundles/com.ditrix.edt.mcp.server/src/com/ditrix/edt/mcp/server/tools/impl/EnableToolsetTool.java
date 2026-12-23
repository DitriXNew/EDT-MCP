/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.execution.SseStreamRegistry;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.ToolsetState;
import com.ditrix.edt.mcp.server.tools.Toolsets.Toolset;
import com.ditrix.edt.mcp.server.tools.Toolsets;
import com.ditrix.edt.mcp.server.utils.CurrentSession;

/**
 * Reveals (or hides) tool groups of the calling client for progressive tool disclosure. When its
 * visible set changes the server pushes {@code notifications/tools/list_changed} to that client's open
 * streams (capability {@code tools.listChanged}); a client without an open stream
 * re-requests {@code tools/list} to see the newly revealed tools.
 * <p>
 * Pass {@code toolsets} (one or more toolset ids from {@code list_toolsets}); set
 * {@code disable=true} to hide them instead. The {@code core} toolset is always
 * visible and cannot be toggled. When progressive disclosure is off the full tool
 * list is already exposed, so the change is recorded but has no effect until the
 * preference is turned on.
 */
public class EnableToolsetTool implements IMcpTool
{
    public static final String NAME = "enable_toolset"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Make additional MCP tool groups visible or hide them. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('enable_toolset')."; //$NON-NLS-1$
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringArrayProperty("toolsets", //$NON-NLS-1$
                "Toolset ids to reveal (or hide with disable=true), e.g. [\"code\",\"debug\"]. " //$NON-NLS-1$
                    + "Call list_toolsets for the valid ids.", true) //$NON-NLS-1$
            .booleanProperty("disable", //$NON-NLS-1$
                "Hide the listed toolsets instead of revealing them (default false).") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("workmateStatus", "Whether Workmate tools are available, or why not") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("action", "'enabled' or 'disabled'") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("applied", "Toolset ids the change was applied to") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("invalid", "Requested ids that are not valid toolsets") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("ignored", "Requested ids that cannot be toggled (core)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("visibleToolsets", "Toolset ids visible in tools/list after the change") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("progressiveDisclosure", "Whether progressive disclosure is currently on") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("note", "Human-readable next step") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        try
        {
            List<String> requested = JsonArrayArguments.extractArrayArgument(params, "toolsets"); //$NON-NLS-1$
            if (requested == null || requested.isEmpty())
            {
                return ToolResult.error(
                    "toolsets is required: one or more toolset ids to reveal, e.g. [\"code\",\"debug\"]. " //$NON-NLS-1$
                        + "Call list_toolsets to see the valid ids.").toJson(); //$NON-NLS-1$
            }

            boolean disable = JsonUtils.extractBooleanArgument(params, "disable", false); //$NON-NLS-1$
            ToolsetState state = ToolsetState.current();

            List<String> applied = new ArrayList<>();
            List<String> invalid = new ArrayList<>();
            List<String> ignored = new ArrayList<>();
            categorizeToolsets(requested, disable, state, applied, invalid, ignored);

            // All requested ids were invalid (none applied, none ignored-as-core) -> a clear error
            // that names the bad values and points at the discovery tool.
            if (applied.isEmpty() && ignored.isEmpty())
            {
                return ToolResult.error(
                    "No valid toolsets in " + invalid //$NON-NLS-1$
                        + ". Call list_toolsets to see the valid ids.").toJson(); //$NON-NLS-1$
            }

            boolean pd = Toolsets.isProgressiveDisclosureEnabled();
            ToolResult result = ToolResult.success();
            var workmate = McpToolRegistry.getInstance().workmate();
            result.put("workmateStatus", workmate.status());
            result.put("action", disable ? "disabled" : "enabled"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            result.put("applied", applied); //$NON-NLS-1$
            if (!invalid.isEmpty())
            {
                result.put("invalid", invalid); //$NON-NLS-1$
            }
            if (!ignored.isEmpty())
            {
                result.put("ignored", ignored); //$NON-NLS-1$
            }
            result.put("progressiveDisclosure", pd); //$NON-NLS-1$

            result.put("visibleToolsets", collectVisibleToolsets(pd, state, !workmate.tools().isEmpty())); //$NON-NLS-1$

            result.put("note", pd //$NON-NLS-1$
                ? "Re-request tools/list to see the updated tool set." //$NON-NLS-1$
                : "Progressive disclosure is OFF, so tools/list already exposes every tool; this change " //$NON-NLS-1$
                    + "takes effect only if the user turns it on: Window → Preferences → MCP Server → Tools " //$NON-NLS-1$
                    + "→ Progressive disclosure."); //$NON-NLS-1$

            // The visible tool set of this client changed under progressive disclosure -> push
            // notifications/tools/list_changed to its streams. A client without an open
            // stream relies on the pull path (the note tells it to re-list).
            if (pd && !applied.isEmpty())
            {
                SseStreamRegistry.getInstance().notifyToolsListChanged(CurrentSession.get());
            }

            return result.toJson();
        }
        catch (Exception e)
        {
            Log.error("Error in enable_toolset", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    /**
     * Classifies each requested id and applies the toggle: blank ids are skipped, unknown ids go to
     * {@code invalid}, the always-visible {@code core} toolset goes to {@code ignored}, and every other
     * valid id is enabled / disabled on {@code state} and recorded in {@code applied}. Populates the
     * three supplied lists in place (no list is reassigned); preserves the original per-id ordering and
     * the early-skip semantics exactly.
     */
    private static void categorizeToolsets(List<String> requested, boolean disable, ToolsetState state,
        List<String> applied, List<String> invalid, List<String> ignored)
    {
        for (String raw : requested) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            String id = raw == null ? null : raw.trim();
            if (id == null || id.isEmpty())
            {
                continue;
            }
            if (!Toolsets.exists(id))
            {
                invalid.add(id);
                continue;
            }
            if (Toolsets.CORE.equals(id))
            {
                // Core is always visible; toggling it is meaningless, not an error.
                ignored.add(id);
                continue;
            }
            if (disable)
            {
                state.disable(id);
            }
            else
            {
                state.enable(id);
            }
            applied.add(id);
        }
    }

    /**
     * The toolset ids visible in {@code tools/list} after the change: every toolset when progressive
     * disclosure is off, otherwise only the ones {@code state} reports visible. Read-only.
     */
    private static List<String> collectVisibleToolsets(boolean pd, ToolsetState state, boolean workmateAvailable)
    {
        List<String> visible = new ArrayList<>();
        for (Toolset ts : Toolsets.all())
        {
            if (!workmateAvailable && Toolsets.WORKMATE.equals(ts.getId())) { continue; }
            if (!pd || state.isVisible(ts.getId()))
            {
                visible.add(ts.getId());
            }
        }
        return visible;
    }
}
