/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.settings.ToolPolicy;
import com.ditrix.edt.mcp.server.tools.impl.EnableToolsetTool;
import com.ditrix.edt.mcp.server.tools.impl.GetServerStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.ListToolsetsTool;
import com.ditrix.edt.mcp.server.tools.impl.WorkmateTool;
import com.ditrix.edt.mcp.server.tools.registry.WorkmateToolCatalogue;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.Specification;
import com.google.gson.JsonObject;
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
        assertEquals(List.of("workmate_Future", "workmate_Read"), registry.workmateForPreferences().names());
        assertNull(registry.getTool("workmate_Read"));
        enabled = true;
        assertEquals(List.of("workmate_Future", "workmate_Read"), registry.workmate().names());
        assertEquals(SCHEMA, registry.getTool("workmate_Read").getInputSchema());
        assertEquals(2, registry.getVisibleTools().size());
        String listed = listTools();
        assertTrue(listed, listed.contains(SCHEMA));
        assertEquals(List.of("workmate_Future"),
            WorkmateToolCatalogue.discover(gateway, Set.of("workmate_Read")).names());
        disabled = Set.of("workmate_Read");
        assertEquals(List.of("workmate_Future"), registry.getVisibleTools().stream().map(IMcpTool::getName).toList());
        assertFalse(registry.isToolEnabled("workmate_Read"));
        assertTrue(call("{}").contains("disabled by the user"));
        assertNull(received);
    }

    private static final Set<String> DENIED = Set.of("Execute", "JShell", "JShellSession", "JShellManual",
        "JShellReflection", "JShellOfALaterRelease", "Fetch", "JGit");

    @Test public void deniedFunctionsAreUnknownEvenWithFullOptIn()
    {
        enabled = true;
        for (String original : DENIED)
        {
            for (String spelling : List.of(original, original.toLowerCase(Locale.ROOT)))
            {
                publish(new WorkmateGateway()
                {
                    @Override public List<Specification> specifications()
                    {
                        return List.of(READ, new Specification(spelling, "blocked", SCHEMA));
                    }

                    @Override public String forward(String name, String arguments, long timeout)
                    {
                        throw new AssertionError("Unexpected call to " + name);
                    }
                });
                String name = WorkmateGateway.PREFIX + spelling;
                assertEquals(List.of("workmate_Read"), registry.workmate().names());
                assertEquals(List.of("workmate_Read"), ToolGroup.WORKMATE.getToolNames());
                assertEquals(List.of("workmate_Read"), registry.workmateForPreferences().names());
                String inventory = new ListToolsetsTool().execute(Map.of());
                assertTrue(inventory, inventory.contains("workmate_Read"));
                assertFalse(inventory, inventory.contains(name));
                String listed = listTools();
                assertTrue(listed, listed.contains("workmate_Read"));
                assertFalse(listed, listed.contains(name));
                String unknown = callTool("workmate_Unknown", "{}");
                assertTrue(unknown, unknown.contains("-32601"));
                assertEquals(unknown.replace("workmate_Unknown", name), callTool(name, "{}"));
            }
        }
    }

    @Test public void everyAnswerWithTheStatusDeclaresIt()
    {
        for (IMcpTool tool : List.of(new ListToolsetsTool(), new EnableToolsetTool(), new GetServerStatusTool()))
        {
            JsonObject answer = JsonParser.parseString(tool.execute(Map.of("toolsets", "[\"code\"]"))).getAsJsonObject();
            JsonObject declared = JsonParser.parseString(tool.getOutputSchema()).getAsJsonObject().getAsJsonObject("properties");
            assertTrue(tool.getName(), answer.has("workmateStatus"));
            assertTrue(tool.getName() + answer.keySet(), declared.keySet().containsAll(answer.keySet()));
        }
    }

    @Test public void aKnownFunctionIsListedShortAndKeepsItsOwnTextInTheGuide()
    {
        enabled = true;
        publish(gateway);
        IMcpTool known = registry.getTool("workmate_Read");
        assertEquals("Read a file by absolute path. Full description: get_tool_guide('workmate_Read').",
            known.getDescription());
        assertEquals("Workmate read", known.getGuide());
        IMcpTool future = registry.getTool("workmate_Future");
        assertEquals("New", future.getDescription());
        assertEquals("New", future.getGuide());
    }

    private String listTools()
    {
        return new McpProtocolHandler().processRequest(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
    }

    @Test public void absentRegistry()
    {
        assertUnavailable(WorkmateGateway.GatewayException.notInstalled("missing bundle"), "NOT_INSTALLED");
        assertUnavailable(WorkmateGateway.GatewayException.incompatible("old bundle"), "INCOMPATIBLE");
        assertUnavailable(WorkmateGateway.GatewayException.notReady("unreachable"), "not ready");
    }

    private void assertUnavailable(WorkmateGateway.GatewayException failure, String reason)
    {
        enabled = true;
        publish(new WorkmateGateway()
        {
            @Override public List<Specification> specifications() throws GatewayException
            {
                throw failure;
            }
        });
        assertTrue(JsonParser.parseString(listTools()).getAsJsonObject().getAsJsonObject("result")
            .getAsJsonArray("tools").isEmpty());
        assertTrue(ToolGroup.WORKMATE.getToolNames().isEmpty());
        assertTrue(registry.workmate().status().contains(reason));
        enabled = false;
        WorkmateTools preview = registry.workmateForPreferences();
        assertTrue(preview.names().isEmpty());
        assertTrue(preview.status().contains(reason));
    }

    private String call(String arguments)
    {
        return callTool("workmate_Read", arguments);
    }

    private String callTool(String name, String arguments)
    {
        return new McpProtocolHandler().processRequest("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}}");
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
