/* Copyright (C) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.server.dispatch;

import static org.junit.Assert.*;

import java.util.Map;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class McpProtocolDialogNoticeTest
{
    private static final String NOTICE = "EDT dialog open: \"Application update\". Call edt_dialog with action=list.";
    private static final String ITEM = "{\"type\":\"text\",\"text\":\"EDT dialog open: \\\"Application update\\\". Call edt_dialog with action=list.\"}";

    @After
    public void clear()
    {
        McpToolRegistry.getInstance().clear();
    }

    private static String call(String name, String result, String notice, boolean throwsError)
    {
        McpToolRegistry.getInstance().register(new IMcpTool()
        {
            public String getName() { return name; }
            public String getDescription() { return "Notice test"; }
            public String getInputSchema() { return "{}"; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String getOutputSchema() { return "{\"type\":\"object\"}"; }
            public String execute(Map<String, String> params)
            {
                if (throwsError) { throw new IllegalStateException("tool exploded"); }
                return result;
            }
        });
        return processed(TestFrames.call("1", name), notice);
    }

    /** @return the answer to {@code body} while {@code notice} is the pending dialog notice */
    private static String processed(String body, String notice)
    {
        return new McpProtocolHandler()
        {
            @Override String dialogNotice() { return notice; }
        }.processRequest(body);
    }

    @Test
    public void aRefusedToolCallKeepsItsExactBytesWithADialogOpen()
    {
        String withoutId = TestFrames.notification(McpConstants.METHOD_TOOLS_CALL, "{\"name\":\"notice_probe\"}");
        String wrongVersion = TestFrames.call("7", "notice_probe").replace("\"2.0\"", "\"1.0\"");
        for (String refused : new String[] { withoutId, wrongVersion })
        {
            String plain = processed(refused, null);
            assertTrue(plain, plain.contains("\"error\":{\"code\":-32600"));
            assertEquals("a refusal is not a dispatched call: the notice is not added, and nothing is lost", plain,
                processed(refused, NOTICE));
        }
        assertTrue("the refusal keeps its null id", processed(withoutId, NOTICE).contains("\"id\":null"));
    }

    @Test
    public void successWireFormIsPinnedAndStructuredPayloadStaysPure()
    {
        String success = call("notice_probe", "{\"success\":true}", NOTICE, false);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"OK - keys: success\"},"
            + ITEM + "],\"structuredContent\":{\"success\":true}}}", success);
    }

    @Test
    public void errorWireFormIsPinnedAndStructuredPayloadStaysPure()
    {
        String error = call("notice_probe", "{\"success\":false,\"error\":\"bad input\"}", NOTICE, false);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\","
            + "\"text\":\"bad input For full parameters and examples, call get_tool_guide(\\\"notice_probe\\\").\"},"
            + ITEM + "],\"structuredContent\":{\"success\":false,\"error\":\"bad input\"},\"isError\":true}}", error);
    }

    @Test
    public void noDialogLeavesExactWireUnchanged()
    {
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"OK - keys: success\"}],"
            + "\"structuredContent\":{\"success\":true}}}", call("notice_probe", "{\"success\":true}", null, false));
        String response = " arbitrary existing bytes ";
        assertSame(response, ResponseNotices.appendDialogNotice(response, null));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\","
            + "\"text\":\"bad input For full parameters and examples, call get_tool_guide(\\\"notice_probe\\\").\"}],"
            + "\"structuredContent\":{\"success\":false,\"error\":\"bad input\"},\"isError\":true}}",
            call("notice_probe", "{\"success\":false,\"error\":\"bad input\"}", null, false));
    }

    @Test
    public void thrownToolFailureAlsoCarriesNotice()
    {
        JsonObject error = JsonParser.parseString(call("notice_probe", "", NOTICE, true)).getAsJsonObject()
            .getAsJsonObject("error");
        assertEquals(EXPLODED + "\n" + NOTICE, error.get("message").getAsString());
        assertEquals(-32603, error.get("code").getAsInt());
    }

    /** What a call whose tool threw "tool exploded" is told: the one answer to a failure after dispatch. */
    private static final String EXPLODED = McpConstants.EXECUTION_FAILED + " Cause: tool exploded";

    @Test
    public void aToolThatThrowsIsToldItsOutcomeIsUnknownAsEveryFailureAfterTheOperationBegan()
    {
        // The tool began and then threw: it may have changed something, so the answer must not read as a plain error.
        JsonObject error = JsonParser.parseString(call("notice_probe", "", null, true)).getAsJsonObject()
            .getAsJsonObject("error");
        assertEquals(McpConstants.ERROR_INTERNAL, error.get("code").getAsInt());
        assertEquals(EXPLODED, error.get("message").getAsString());
        com.ditrix.edt.mcp.server.ToolAnswers.assertOutcomeUnknown(error.get("message").getAsString());
    }

    @Test
    public void serverStatusIsByteIdenticalWithDialog()
    {
        assertEquals(call("get_server_status", "{\"success\":true}", null, false),
            call("get_server_status", "{\"success\":true}", NOTICE, false));
    }

    @Test
    public void dialogListHasExactlyItsOwnContentWithNoticeSet()
    {
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\","
            + "\"text\":\"OK - dialogs: 1 - keys: success, dialogs\"}],\"structuredContent\":{\"success\":true,"
            + "\"dialogs\":[{\"title\":\"Application update\"}]}}}",
            call("edt_dialog", "{\"success\":true,\"dialogs\":[{\"title\":\"Application update\"}]}", NOTICE, false));
    }

    private static void unchangedWithOneWarning(String response)
    {
        List<IStatus> logs = new ArrayList<>();
        ILogListener listener = (status, plugin) -> {
            if (Activator.PLUGIN_ID.equals(status.getPlugin())) { logs.add(status); }
        };
        Platform.addLogListener(listener);
        try
        {
            assertSame(response, ResponseNotices.appendDialogNotice(response, NOTICE));
            assertEquals(logs.toString(), 1, logs.size());
            assertEquals(IStatus.WARNING, logs.get(0).getSeverity());
        }
        finally
        {
            Platform.removeLogListener(listener);
        }
    }

    @Test
    public void malformedEnvelopeIsUnchanged()
    {
        unchangedWithOneWarning(" {\"result\":{\"content\":{}}} ");
    }

    @Test
    public void missingResultAndErrorIsUnchanged()
    {
        unchangedWithOneWarning(" {\"jsonrpc\":\"2.0\",\"id\":1} ");
    }

    @Test
    public void missingContentIsUnchanged()
    {
        unchangedWithOneWarning(" {\"result\":{\"structuredContent\":{\"success\":true}}} ");
    }

    @Test
    public void nonObjectResponseIsUnchanged()
    {
        unchangedWithOneWarning(" [1,2] ");
    }

    @Test
    public void invalidJsonIsUnchanged()
    {
        unchangedWithOneWarning(" {broken ");
    }

    @Test
    public void missingExceptionMessageStillReportsDialog()
    {
        String response = ResponseNotices.appendDialogNotice(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32603}}", NOTICE);
        assertEquals(McpConstants.UNKNOWN_ERROR + "\n" + NOTICE, JsonParser.parseString(response).getAsJsonObject()
            .getAsJsonObject("error").get("message").getAsString());
    }
}
