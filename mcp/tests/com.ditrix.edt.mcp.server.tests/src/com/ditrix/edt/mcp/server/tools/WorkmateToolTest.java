/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Set;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.settings.ToolPolicy;
import com.ditrix.edt.mcp.server.tools.impl.WorkmateTool;
import com.ditrix.edt.mcp.server.tools.registry.WorkmateToolCatalogue;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.Specification;
import com.google.gson.JsonParser;

import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.preferences.ToolGroup;

public class WorkmateToolTest
{
    public interface Session
    {
        String getSessionId();
    }

    public static Session hiddenSession()
    {
        return () -> "generated";
    }

    private static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"file_path\":"
        + "{\"type\":\"string\",\"description\":\"foreign path\"}}}";
    private static final Specification READ = new Specification("Read", "Workmate read", SCHEMA);
    private final McpToolRegistry registry = McpToolRegistry.getInstance();
    private final ToolPolicy previous = registry.policy();
    private boolean enabled;
    private Set<String> disabled = Set.of();
    private String received;

    private final WorkmateGateway gateway = new WorkmateGateway()
    {
        @Override public List<Specification> specifications()
        {
            return List.of(READ, READ, new Specification("bad name", "", SCHEMA),
                new Specification("Future", "New", SCHEMA));
        }

        @Override public String forward(String name, String arguments, long timeout) throws GatewayException
        {
            assertEquals("Read", name);
            received = arguments;
            if (arguments.equals("{}")) { throw GatewayException.failedAfterDispatch("foreign failure"); }
            return "{\"success\":false,\"error\":\"file contents\"}";
        }
    };

    private void publish(WorkmateGateway source)
    {
        registry.setPolicy(new ToolPolicy()
        {
            public Set<String> getDisabledTools() { return disabled; }
            public boolean storedProgressiveDisclosure() { return false; }
            public boolean workmateEnabled() { return enabled; }
        });
        registry.replaceAll(List.of(), reserved -> WorkmateToolCatalogue.discover(source, reserved));
    }

    @After public void restore()
    {
        registry.clear();
        registry.setPolicy(previous);
    }

    @Test public void discoveryAndIndividualOptOut()
    {
        publish(gateway);
        assertTrue(registry.getVisibleTools().isEmpty());
        assertNull(registry.getTool("workmate_Read"));
        enabled = true;
        assertEquals(List.of("workmate_Future", "workmate_Read"), registry.workmate().names());
        assertEquals(SCHEMA, registry.getTool("workmate_Read").getInputSchema());
        assertEquals(2, registry.getVisibleTools().size());
        String listed = new McpProtocolHandler().processRequest(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        assertTrue(listed, listed.contains(SCHEMA));
        assertEquals(List.of("workmate_Future"),
            WorkmateToolCatalogue.discover(gateway, Set.of("workmate_Read")).names());
        disabled = Set.of("workmate_Read");
        assertEquals(List.of("workmate_Future"), registry.getVisibleTools().stream().map(IMcpTool::getName).toList());
        assertFalse(registry.isToolEnabled("workmate_Read"));
        assertTrue(call("{}").contains("disabled by the user"));
        assertNull(received);
    }

    @Test public void absentRegistry()
    {
        enabled = true;
        publish(new WorkmateGateway()
        {
            @Override public List<Specification> specifications() throws GatewayException
            {
                throw GatewayException.notInstalled("missing bundle");
            }
        });
        assertTrue(registry.getVisibleTools().isEmpty());
        assertTrue(registry.workmate().status().contains("NOT_INSTALLED"));
    }

    private String call(String arguments)
    {
        return new McpProtocolHandler().processRequest("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"workmate_Read\",\"arguments\":" + arguments + "}}");
    }

    @Test public void wireKeepsTypesAndOpaqueTextAndRefusesBeforeCalling()
    {
        enabled = true;
        publish(gateway);
        registry.register(new WorkmateTool(READ, gateway, (name, preview) -> ConsentDecision.REJECT));
        assertTrue(call("{}").contains("\"isError\":true"));
        assertNull(received);
        registry.register(new WorkmateTool(READ, gateway, (name, preview) -> ConsentDecision.ALLOW));
        String arguments = "{\"file_path\":\"a\",\"extra\":[null,true,9007199254740993,{\"x\":1}]}";
        String answer = call(arguments);
        assertEquals(answer, arguments, received);
        var result = JsonParser.parseString(answer).getAsJsonObject().getAsJsonObject("result");
        assertEquals("{\"success\":false,\"error\":\"file contents\"}",
            result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
        String failed = call("{}");
        assertTrue(failed, failed.contains("\"isError\":true") && failed.contains("foreign failure"));
    }

    @Test
    public void registryNamesBelongToAnIndependentGroup()
    {
        assertEquals("workmate", Toolsets.toolsetOf("workmate_EditMetadata"));
        assertEquals("workmate", ToolGroup.getGroupForTool("workmate_Read").getId());
    }

    @Test
    public void historySuppressesEvenFutureWorkmateTools()
    {
        assertTrue(McpCallHistory.sensitive("workmate_Future"));
    }
}
