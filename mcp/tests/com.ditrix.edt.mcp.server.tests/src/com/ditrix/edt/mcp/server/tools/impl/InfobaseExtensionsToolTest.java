/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.ReadResult;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class InfobaseExtensionsToolTest
{
    @Test public void consentDoesNotConsumeTheOperationDeadline()
    {
        var windowed = com.ditrix.edt.mcp.server.host.HostKind.WINDOWED;
        var headless = com.ditrix.edt.mcp.server.host.HostKind.HEADLESS;
        var budget = InfobaseExtensionsTool.operationBudget(InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS, true, windowed);
        assertNotNull(budget);
        assertNotNull(InfobaseExtensionsTool.operationBudget(InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS, true,
            headless));
        assertNull(InfobaseExtensionsTool.operationBudget(InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS, false, windowed));
        assertTrue(2 * com.ditrix.edt.mcp.server.utils.ApplicationSupport.LOOKUP_TIMEOUT_MS
            + com.ditrix.edt.mcp.server.utils.ConsentOperationBudget.maximumWaitAfterPreflightMs(
                InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS * 1000L, true, windowed)
            <= com.ditrix.edt.mcp.server.McpServer.MAX_TOOL_WAIT_SECONDS * 1000L);
    }
    private final InfobaseExtensionsTool tool = new InfobaseExtensionsTool();

    @Test public void declaresInfobaseDataAndDestructiveConsent()
    {
        assertEquals("infobase_extensions", tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.connectsToInfobase());
        assertTrue(tool.returnsInfobaseData());
        assertTrue(tool.getDescription().contains("get_tool_guide('infobase_extensions')"));
        assertTrue(tool.getDescription().contains("WITHOUT confirm"));
        assertTrue(tool.getDescription().contains("expectedHash"));
        assertTrue(tool.getDescription().contains("contentHash"));
        assertTrue(ToolAnnotationClassifier.classify(tool.getName()).getDestructiveHint());
        assertTrue(DestructiveConsentGate.GATED_TOOLS.contains(tool.getName()));
    }

    @Test public void requiresExplicitApplicationAndProject()
    {
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        assertEquals(2, schema.getAsJsonArray("required").size());
        for (String key : List.of("projectName", "applicationId", "action", "extensionName", "cfePath",
            "safeMode", "protectionFromDangerousActions", "expectedVersion", "confirm", "expectedHash", "timeoutSeconds"))
        {
            assertTrue(key, schema.getAsJsonObject("properties").has(key));
        }
        assertError(Map.of(), "projectName");
        assertError(Map.of("projectName", "P"), "applicationId");
    }

    @Test public void declaresActualStateAndVerificationOutputs()
    {
        var properties = JsonParser.parseString(tool.getOutputSchema()).getAsJsonObject().getAsJsonObject("properties");
        for (String key : List.of("extensions", "actualState", "extensionInstalled", "verification", "mutationOutcomeUnknown", "contentHash"))
        {
            assertTrue(key, properties.has(key));
        }
        assertFalse(properties.has("expectedHash"));
    }

    @Test public void rejectsInvalidActionsAndMissingNamesBeforeApplicationResolution()
    {
        assertError(params("action", "replace"), "Allowed values: list, install, update, uninstall");
        assertError(params("action", "uninstall"), "extensionName is required");
        var parameters = params("action", "update");
        parameters.put("extensionName", "Runtime");
        assertError(parameters, "cfePath is required");
    }

    @Test public void listRejectsWriteParameters()
    {
        assertError(params("confirm", "true"), "remove write parameters");
        assertError(params("safeMode", "false"), "remove write parameters");
        assertError(params("cfePath", "anything.cfe"), "remove write parameters");
        assertError(params("expectedHash", "stale"), "remove write parameters");
    }

    @Test public void installWithoutCfeExplainsTheEmptyExtensionRouteBeforeApplicationAccess()
    {
        for (String confirm : List.of("false", "true")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var parameters = params("action", "install"); //$NON-NLS-1$ //$NON-NLS-2$
            parameters.put("extensionName", "tests"); //$NON-NLS-1$ //$NON-NLS-2$
            parameters.put("confirm", confirm); //$NON-NLS-1$
            JsonObject result = JsonParser.parseString(tool.execute(parameters)).getAsJsonObject();
            assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
            String error = result.get("error").getAsString(); //$NON-NLS-1$
            for (String expected : List.of("cfePath is required for install", "create_project", //$NON-NLS-1$ //$NON-NLS-2$
                "projectKind='extension'", "name and baseProjectName", "preview update_database", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "base project's application", "get_applications", "confirm=true only when authorized", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "base configuration and its dependent extensions", "get_tool_guide('create_project')")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                assertTrue(error, error.contains(expected));
            }
            assertFalse(result.toString(), result.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        }
        var update = params("action", "update"); //$NON-NLS-1$ //$NON-NLS-2$
        update.put("extensionName", "tests"); //$NON-NLS-1$ //$NON-NLS-2$
        String error = tool.execute(update);
        assertTrue(error, error.contains("cfePath is required for update")); //$NON-NLS-1$
        assertFalse(error, error.contains("create_project")); //$NON-NLS-1$
    }

    @Test public void confirmationRequiresExpectedHashBeforeApplicationResolution()
    {
        var parameters = params("action", "uninstall");
        parameters.put("extensionName", "Runtime");
        parameters.put("confirm", "true");
        assertError(parameters, "expectedHash is required");
        parameters.put("confirm", "false");
        parameters.put("expectedHash", "stale");
        assertError(parameters, "expectedHash is accepted only with confirm=true");
    }

    @Test public void rejectsUnsafeBooleanAndTimeoutCoercion()
    {
        assertError(params("safeMode", "maybe"), "safeMode must be a JSON boolean");
        assertError(params("confirm", "yes"), "confirm must be a JSON boolean");
        assertError(params("timeoutSeconds", "NaN"), "timeoutSeconds must be an integer");
        assertError(params("timeoutSeconds", "0"), "10 to " + InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertError(params("timeoutSeconds", String.valueOf(InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS + 1)), //$NON-NLS-1$
            "10 to " + InfobaseExtensionsTool.MAX_TIMEOUT_SECONDS); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertError(params("timeoutSeconds", "300.5"), "timeoutSeconds must be an integer");
    }

    @Test public void acceptsTheWireFormOfAJsonIntegerTimeout()
    {
        // A JSON 300 reaches execute() as "300.0" after the protocol layer stringifies the Gson number.
        for (String value : List.of("300", "300.0", "120.0"))
        {
            String output = tool.execute(params("timeoutSeconds", value));
            assertFalse(value + " -> " + output, output.contains("timeoutSeconds"));
        }
    }

    @Test public void standaloneSessionAdmissionPreservesUnreachableAndBusyReasons()
    {
        assertNull(InfobaseExtensionsTool.sessionRefusal(ReadResult.readable(List.of())));
        assertTrue(InfobaseExtensionsTool.sessionRefusal(ReadResult.unreachable("ibcmd authentication refused"))
            .contains("ibcmd authentication refused"));
        SessionInfo designer = new SessionInfo("1", 1L, "Designer", "agent", "host", null, null, true);
        assertNull(InfobaseExtensionsTool.sessionRefusal(ReadResult.readable(List.of(designer))));
        SessionInfo client = new SessionInfo("2", 2L, "1CV8C", "user", "host", null, null, false);
        String refusal = InfobaseExtensionsTool.sessionRefusal(ReadResult.readable(List.of(designer, client)));
        assertTrue(refusal, refusal.contains("active non-Designer sessions"));
        assertTrue(refusal, refusal.contains("infobase_sessions"));
        assertTrue(refusal, refusal.contains("separate consent"));
        assertFalse(refusal, refusal.contains("user"));
    }

    private static Map<String, String> params(String key, String value)
    {
        var params = new HashMap<>(Map.of("projectName", "P", "applicationId", "explicit-target"));
        params.put(key, value);
        return params;
    }

    private void assertError(Map<String, String> params, String text)
    {
        String result = tool.execute(params);
        assertTrue(result, ToolResult.isErrorPayload(result));
        assertTrue(result, result.contains(text));
    }
}
