/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.skills.SkillCatalogue;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.SavedToolsAndHistory;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.ToolAnswers;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.execution.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolCallResult;
import com.ditrix.edt.mcp.server.preferences.ToolSettingsService;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link McpProtocolHandler}.
 * Verifies JSON-RPC protocol handling for initialize, tools/list, and error cases.
 * <p>
 * Note: tools/call with successful execution cannot be fully tested without
 * OSGi runtime (Activator.getDefault() returns null), but error paths are testable.
 * </p>
 */
public class McpProtocolHandlerTest
{
    private McpProtocolHandler handler;
    private McpToolRegistry registry;

    /** Puts back the tools this test clears and registers its own in place of. */
    @Rule
    public final SavedToolsAndHistory savedToolsAndHistory = new SavedToolsAndHistory();

    @Before
    public void setUp()
    {
        registry = McpToolRegistry.getInstance();
        registry.clear();
        registry.setPolicy(ToolSettingsService.getInstance());
        handler = new McpProtocolHandler();
    }

    @Test
    public void testJsonUserSignalMessageIsTruncatedToTheBound()
    {
        String message = "x".repeat(McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS + 100); //$NON-NLS-1$

        JsonObject augmented = JsonParser.parseString(ResponseNotices.addUserSignalToJson("{\"value\":1}", //$NON-NLS-1$
            new UserSignal(SignalType.CUSTOM, message))).getAsJsonObject();
        String retained = augmented.getAsJsonObject("userSignal").get("message").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS, retained.length());
        assertTrue(retained, retained.endsWith("\u2026")); //$NON-NLS-1$
        assertEquals(message.substring(0, McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS - 1)
            + "\u2026", retained); //$NON-NLS-1$
    }

    @Test
    public void testMarkdownUserSignalIsBoundedByTheReservedAugmentation()
    {
        String markdown = "page"; //$NON-NLS-1$
        String augmented = ResponseNotices.addUserSignalToMarkdown(markdown,
            new UserSignal(SignalType.CUSTOM,
                "x".repeat(McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS + 100))); //$NON-NLS-1$

        assertEquals(markdown.length()
            + McpConstants.MAX_MARKDOWN_USER_SIGNAL_AUGMENTATION_CHARS,
            augmented.length());
        assertTrue(augmented, augmented.endsWith("\u2026")); //$NON-NLS-1$
    }

    @Test
    public void testJsonUserSignalTruncationNeverSplitsSurrogatePair()
    {
        String message = "x".repeat(McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS - 2) //$NON-NLS-1$
            + "\uD83D\uDE00tail"; //$NON-NLS-1$

        JsonObject augmented = JsonParser.parseString(ResponseNotices.addUserSignalToJson("{\"value\":1}", //$NON-NLS-1$
            new UserSignal(SignalType.CUSTOM, message))).getAsJsonObject();
        String retained = augmented.getAsJsonObject("userSignal").get("message").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("x".repeat(McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS - 2) //$NON-NLS-1$
            + "\u2026", retained); //$NON-NLS-1$
        assertFalse(Character.isHighSurrogate(retained.charAt(retained.length() - 2)));
        assertFalse(Character.isLowSurrogate(retained.charAt(retained.length() - 2)));
    }

    @Test
    public void testJsonUserSignalPreservesRawHtmlSensitiveCharacters()
    {
        String original = "{\"xml\":\"<root>A&B</root>\",\"comparison\":\"x > y\"}"; //$NON-NLS-1$

        String augmented = ResponseNotices.addUserSignalToJson(original,
            new UserSignal(SignalType.CUSTOM, "continue")); //$NON-NLS-1$

        assertTrue(augmented, augmented.contains("<root>A&B</root>")); //$NON-NLS-1$
        assertTrue(augmented, augmented.contains("x > y")); //$NON-NLS-1$
        assertFalse(augmented, augmented.contains("\\u003c")); //$NON-NLS-1$
        assertFalse(augmented, augmented.contains("\\u003e")); //$NON-NLS-1$
        assertFalse(augmented, augmented.contains("\\u0026")); //$NON-NLS-1$
    }

    @Test
    public void testJsonUserSignalChangesNoExistingParsedMembers()
    {
        String original = "{\"success\":true,\"xml\":\"<root>A&B</root>\"," //$NON-NLS-1$
            + "\"nested\":{\"items\":[1,2,3]}}"; //$NON-NLS-1$
        JsonObject expected = JsonParser.parseString(original).getAsJsonObject();

        JsonObject augmented = JsonParser.parseString(ResponseNotices.addUserSignalToJson(original,
            new UserSignal(SignalType.BACKGROUND, "still running"))).getAsJsonObject(); //$NON-NLS-1$
        JsonObject signal = augmented.remove("userSignal").getAsJsonObject(); //$NON-NLS-1$

        assertEquals(expected, augmented);
        assertEquals("BACKGROUND", signal.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("still running", signal.get("message").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // === History timing ===

    @Test
    public void testTheOneArgumentOverloadTimesItsOwnParse()
    {
        DurationCapturingHandler timed = new DurationCapturingHandler();

        timed.processRequest(TestFrames.request("1", "initialize")); //$NON-NLS-1$

        // Lower bound only: load can only make this larger, never smaller.
        assertTrue("the parse belongs inside the recorded duration, got " + timed.recordedDurationMs //$NON-NLS-1$
            + "ms for a parse that alone takes " + DurationCapturingHandler.PARSE_MILLIS + "ms", //$NON-NLS-1$ //$NON-NLS-2$
            timed.recordedDurationMs >= DurationCapturingHandler.PARSE_MILLIS);
    }

    @Test
    public void testTheParsedOverloadTimesFromTheCallersClock()
    {
        // The transport parses first to decide the route, so it - not this method - knows when
        // the exchange began. If the duration were taken here instead, everything the caller did
        // before handing the request down would vanish from the history.
        DurationCapturingHandler timed = new DurationCapturingHandler();
        String request = TestFrames.request("1", "initialize"); //$NON-NLS-1$
        JsonRpcRequest parsed = timed.parse(request);
        long startedFiveSecondsAgo = System.nanoTime() - TimeUnit.SECONDS.toNanos(5);

        timed.processRequest(request, parsed, startedFiveSecondsAgo);

        assertTrue("the caller's start must be what is measured, got " + timed.recordedDurationMs //$NON-NLS-1$
            + "ms for an exchange that began 5000ms ago", timed.recordedDurationMs >= 5000L); //$NON-NLS-1$
    }

    // === Initialize ===

    @Test
    public void testInitialize()
    {
        String request = TestFrames.request("1", "initialize");
        String response = handler.processRequest(request);

        assertNotNull(response);
        JsonObject json = parseResponse(response);
        assertEquals("2.0", json.get("jsonrpc").getAsString());
        assertNotNull(json.get("result"));

        JsonObject result = json.getAsJsonObject("result");
        assertNotNull("Should have protocolVersion", result.get("protocolVersion"));
        assertNotNull("Should have capabilities", result.get("capabilities"));
        assertNotNull("Should have serverInfo", result.get("serverInfo"));

        JsonObject serverInfo = result.getAsJsonObject("serverInfo");
        assertNotNull(serverInfo.get("name"));
        assertNotNull(serverInfo.get("version"));
        assertEquals(McpConstants.SERVER_INSTRUCTIONS, result.get("instructions").getAsString());
    }

    @Test
    public void testInitializeEchosClientProtocolVersion()
    {
        // Per MCP spec: server must echo back client's requested protocol version
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"lmstudio\",\"version\":\"1.0.0\"}}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        String echoed = json.getAsJsonObject("result").get("protocolVersion").getAsString();
        assertEquals("Server must echo back client's protocol version", "2025-06-18", echoed);
    }

    @Test
    public void testInitializeUsesOwnVersionWhenClientVersionMissing()
    {
        // When no protocolVersion in params, fall back to server's latest
        String request = TestFrames.request("1", "initialize");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        String version = json.getAsJsonObject("result").get("protocolVersion").getAsString();
        assertEquals(McpConstants.PROTOCOL_VERSION, version);
    }

    @Test
    public void testInitializeEchosSupportedOlderVersion()
    {
        // An older but still-supported version (per SUPPORTED_VERSIONS) is echoed back.
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        String echoed = json.getAsJsonObject("result").get("protocolVersion").getAsString();
        assertEquals("A supported version must be echoed back", "2024-11-05", echoed);
        assertTrue("2024-11-05 must be in SUPPORTED_VERSIONS",
            McpConstants.SUPPORTED_VERSIONS.contains("2024-11-05"));
    }

    @Test
    public void testInitializeNegotiatesUnsupportedFutureVersionToLatest()
    {
        // A well-formed but unsupported (future) version must NOT be echoed; the
        // server negotiates down to its latest supported version (PROTOCOL_VERSION).
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2030-01-01\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        String version = json.getAsJsonObject("result").get("protocolVersion").getAsString();
        assertEquals("Unsupported future version must negotiate to latest supported",
            McpConstants.PROTOCOL_VERSION, version);
        assertFalse("2030-01-01 must not be a supported version",
            McpConstants.SUPPORTED_VERSIONS.contains("2030-01-01"));
    }

    @Test
    public void testInitializeNegotiatesUnknownNonDateVersionToLatest()
    {
        // A malformed / non-date version is also unsupported and negotiates to latest.
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"not-a-version\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        String version = json.getAsJsonObject("result").get("protocolVersion").getAsString();
        assertEquals(McpConstants.PROTOCOL_VERSION, version);
    }

    @Test
    public void testSupportedVersionsContainsCurrentAsFirstEntry()
    {
        // The latest supported version is the current PROTOCOL_VERSION and is first.
        assertTrue("current PROTOCOL_VERSION must be supported",
            McpConstants.SUPPORTED_VERSIONS.contains(McpConstants.PROTOCOL_VERSION));
        String first = McpConstants.SUPPORTED_VERSIONS.iterator().next();
        assertEquals("latest supported version must be listed first",
            McpConstants.PROTOCOL_VERSION, first);
        assertTrue("the echo-test version 2025-06-18 must stay supported",
            McpConstants.SUPPORTED_VERSIONS.contains("2025-06-18"));
    }

    @Test
    public void testInitializePreservesRequestId()
    {
        String request = TestFrames.request("42", "initialize");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertEquals(42, json.get("id").getAsInt());
    }

    @Test
    public void testInitializeWithIdZeroPreservesIntegerType()
    {
        // LM Studio sends "id":0 - must not become "id":0.0 in response
        String request = TestFrames.request("0", "initialize");
        String response = handler.processRequest(request);

        assertNotNull(response);
        assertFalse("Response must not contain 0.0 as id", response.contains("\"id\":0.0"));
        JsonObject json = parseResponse(response);
        assertEquals(0, json.get("id").getAsInt());
    }

    @Test
    public void testInitializeStringId()
    {
        String request = TestFrames.request(TestFrames.quoted("abc-123"), McpConstants.METHOD_INITIALIZE);
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertEquals("abc-123", json.get("id").getAsString());
    }

    // === Client capabilities (parse / store / gate) ===

    @Test
    public void testInitializeParsesAndStoresClientCapabilities()
    {
        // (a) Capabilities sent in an initialize request are parsed and retrievable.
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"roots\":{\"listChanged\":true},\"sampling\":{}},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);

        ClientCapabilities caps = handler.getClientCapabilities();
        assertNotNull("capabilities holder must never be null", caps);
        assertTrue("a supplied capabilities object must be present", caps.isPresent());
        assertTrue("declared roots capability must be retrievable", caps.has("roots"));
        assertTrue("declared sampling capability must be retrievable", caps.has("sampling"));
        assertFalse("an undeclared capability must read absent", caps.has("elicitation"));
    }

    @Test
    public void testAnOversizedCapabilitiesObjectIsNotRetained()
    {
        // Every open SESSION keeps the capabilities its client declared, so the size of that
        // object is memory a caller can pin on its own word, multiplied by the session cap. A
        // real capabilities object is a few hundred characters; one past the ceiling is treated
        // exactly like a malformed one - the permissive default - rather than stored.
        StringBuilder padding = new StringBuilder();
        while (padding.length() < McpRequestRouter.MAX_RETAINED_CAPABILITIES_CHARS)
        {
            padding.append('x');
        }
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"roots\":{\"listChanged\":true},\"pad\":\"" + padding + "\"},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);

        ClientCapabilities caps = handler.getClientCapabilities();
        assertFalse("an oversized capabilities object must not be retained", caps.isPresent());
        assertFalse("and none of it may be readable afterwards", caps.has("roots"));
        assertTrue("the refusal keeps the permissive default, it is not a failure",
            caps.allowsStructuredContent());
    }

    @Test
    public void testACapabilitiesObjectAtTheCeilingIsStillRetained()
    {
        // The other edge: the ceiling must admit anything a real client sends, so a capabilities
        // object just under it is stored in full. Without this, a tightened limit could silently
        // start discarding legitimate declarations and nothing would notice.
        StringBuilder padding = new StringBuilder();
        while (padding.length() < McpRequestRouter.MAX_RETAINED_CAPABILITIES_CHARS - 200)
        {
            padding.append('x');
        }
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"roots\":{\"listChanged\":true},\"pad\":\"" + padding + "\"},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);

        ClientCapabilities caps = handler.getClientCapabilities();
        assertTrue("a capabilities object under the ceiling must still be stored", caps.isPresent());
        assertTrue("and remain readable", caps.has("roots"));
    }

    @Test
    public void testAnOversizedCapabilitiesObjectStillHonoursAnExplicitOptOut()
    {
        // The ceiling bounds what the server RETAINS. It must not also decide what the client
        // MEANT: dropping the whole object would turn an explicit
        // experimental.structuredContent=false into the permissive default, so the one client
        // that refused structuredContent would be the one client that receives it.
        StringBuilder padding = new StringBuilder();
        while (padding.length() < McpRequestRouter.MAX_RETAINED_CAPABILITIES_CHARS)
        {
            padding.append('x');
        }
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"experimental\":{\"structuredContent\":false},"
            + "\"roots\":{\"listChanged\":true},\"pad\":\"" + padding + "\"},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);

        ClientCapabilities caps = handler.getClientCapabilities();
        assertFalse("an explicit opt-out must survive the size ceiling",
            caps.allowsStructuredContent());
        assertFalse("but the oversized declaration itself is still not retained",
            caps.has("pad"));
        assertFalse("nor anything else it declared alongside it", caps.has("roots"));
    }

    @Test
    public void testWhatSurvivesAnOversizedDeclarationIsConstantSize()
    {
        // The other edge of the same change: honouring the opt-out must not become a way to
        // retain the payload it arrived with. Whatever the client sent, what is kept is the
        // flag - so the per-session memory cost stays constant no matter how large the
        // declaration was.
        StringBuilder padding = new StringBuilder();
        while (padding.length() < McpRequestRouter.MAX_RETAINED_CAPABILITIES_CHARS * 20)
        {
            padding.append('x');
        }
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"experimental\":{\"structuredContent\":false,"
            + "\"pad\":\"" + padding + "\"}},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);

        ClientCapabilities caps = handler.getClientCapabilities();
        assertFalse("the opt-out is still honoured", caps.allowsStructuredContent());
        assertNotNull("a distilled holder still exposes what it kept", caps.getRaw());
        int retained = caps.getRaw().toString().length();
        assertTrue("what is retained must not scale with the declaration: " + retained
            + " characters", retained < 100);
    }

    @Test
    public void testGetClientCapabilitiesDefaultsToAbsentBeforeInitialize()
    {
        // (c) The stored capabilities are exposed for gating and have a safe,
        // permissive default before any initialize has been processed.
        ClientCapabilities caps = handler.getClientCapabilities();
        assertNotNull("default capabilities must never be null", caps);
        assertFalse("no initialize yet => not present", caps.isPresent());
        assertTrue("default must allow structuredContent", caps.allowsStructuredContent());
    }

    @Test
    public void testInitializeWithoutCapabilitiesKeepsPermissiveDefault()
    {
        // An initialize that omits capabilities entirely leaves the permissive
        // default in place (structuredContent allowed).
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);

        ClientCapabilities caps = handler.getClientCapabilities();
        assertFalse("an absent capabilities object must read not-present", caps.isPresent());
        assertTrue("absent capabilities must still allow structuredContent",
            caps.allowsStructuredContent());
    }

    @Test
    public void testToolCallEmitsStructuredContentAfterInitializeWithoutCapabilities()
    {
        // (b) NO-REGRESSION: a tools/call after an initialize WITHOUT capabilities
        // must STILL emit structuredContent on a JSON-responseType tool result.
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));

        String initialize = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(initialize);

        String response = handler.processRequest(TestFrames.call("2", "ok_tool"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertNotNull("structuredContent must be present by default",
            result.get("structuredContent"));
        assertEquals("structuredContent must carry the payload", 7,
            result.getAsJsonObject("structuredContent").get("value").getAsInt());
    }

    @Test
    public void testToolCallEmitsStructuredContentWithEmptyCapabilities()
    {
        // NO-REGRESSION: an explicit but EMPTY capabilities object must not change
        // the default — structuredContent stays present.
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));

        String initialize = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(initialize);

        String response = handler.processRequest(TestFrames.call("2", "ok_tool"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertNotNull("empty capabilities must still emit structuredContent",
            result.get("structuredContent"));
    }

    @Test
    public void testToolCallEmitsStructuredContentWithNoInitializeAtAll()
    {
        // NO-REGRESSION: even with no initialize handshake, a JSON tool result still
        // carries structuredContent (the default holder is permissive).
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));

        String response = handler.processRequest(TestFrames.call("1", "ok_tool"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertNotNull("structuredContent must be present without any initialize",
            result.get("structuredContent"));
    }

    @Test
    public void testToolCallSuppressesStructuredContentWhenClientExplicitlyOptsOut()
    {
        // The gating substrate: a client that EXPLICITLY opts out via
        // experimental.structuredContent=false suppresses structuredContent; the
        // JSON payload is then delivered as text so the data is still returned.
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));

        String initialize = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"experimental\":{\"structuredContent\":false}},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(initialize);
        assertFalse("an explicit opt-out must disable structuredContent",
            handler.getClientCapabilities().allowsStructuredContent());

        String response = handler.processRequest(TestFrames.call("2", "ok_tool"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertNull("structuredContent must be suppressed for an opted-out client",
            result.get("structuredContent"));
        // The data is still returned as the text content payload.
        String text = ToolAnswers.textOf(result);
        assertTrue("the JSON payload must still be returned as text", text.contains("value"));
    }

    @Test
    public void testExplicitStructuredContentTrueStillAllows()
    {
        // experimental.structuredContent=true is the same as the default: allowed.
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"experimental\":{\"structuredContent\":true}},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(request);
        assertTrue("explicit true must allow structuredContent",
            handler.getClientCapabilities().allowsStructuredContent());
    }

    @Test
    public void testMalformedCapabilitiesFallsBackToPermissiveDefault()
    {
        // A malformed (non-object) capabilities value must not break initialize and
        // must leave the permissive default in place.
        String request = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":\"not-an-object\","
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        String response = handler.processRequest(request);

        // initialize must still succeed.
        JsonObject json = parseResponse(response);
        assertNotNull("initialize must still return a result", json.get("result"));

        ClientCapabilities caps = handler.getClientCapabilities();
        assertFalse("a non-object capabilities value must read not-present", caps.isPresent());
        assertTrue("malformed capabilities must keep the permissive default",
            caps.allowsStructuredContent());
    }

    // === Initialized notification ===

    @Test
    public void testInitializedNotification()
    {
        String response = handler.processRequest(TestFrames.initialized());
        assertNull("notifications/initialized should return null (202 Accepted)", response);
        assertEquals("with an id it is not the notification: a request for a method this server does not have",
            TestFrames.methodNotFound("1"),
            handler.processRequest(TestFrames.request("1", "notifications/initialized")));
        assertEquals("the same answer as any method this server does not have",
            TestFrames.methodNotFound("1"),
            handler.processRequest(TestFrames.request("1", "unknown/method")));
    }

    @Test
    public void testUnknownNotificationIsNotAnswered()
    {
        String response = handler.processRequest(TestFrames.notification("notifications/unknown"));
        assertNull("a notification is never answered, not even with Method not found", response);
    }

    @Test
    public void testUnknownMethodWithExplicitNullIdIsStillAnswered()
    {
        String response = handler.processRequest("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"unknown/method\"}");
        assertNotNull("a method outside notifications/* is no notification, so it is answered", response);
        // Refused for having no id before any method lookup: a transport that does not know the methods answers alike.
        assertTrue(response, response.contains(String.valueOf(McpConstants.ERROR_INVALID_REQUEST)));
    }

    // === Tools/List ===

    @Test
    public void testToolsListEmpty()
    {
        String request = TestFrames.request("1", "tools/list");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        JsonObject result = json.getAsJsonObject("result");
        assertNotNull(result.get("tools"));
        assertEquals(0, result.getAsJsonArray("tools").size());
    }

    @Test
    public void testPingReturnsEmptyResult()
    {
        // MCP basic-utilities ping: no params, MUST respond promptly with an empty result {}.
        String request = TestFrames.request("1", "ping");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNull("ping must not be a JSON-RPC error", json.get("error"));
        JsonObject result = json.getAsJsonObject("result");
        assertNotNull("ping must return a result", result);
        assertEquals("ping result must be an empty object", 0, result.entrySet().size());
    }

    @Test
    public void testToolsListWithTools()
    {
        registry.register(new StubTool("tool_alpha", "Alpha tool", "{\"type\":\"object\"}"));
        registry.register(new StubTool("tool_beta", "Beta tool",
            "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}"));

        String request = TestFrames.request("1", "tools/list");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        JsonObject result = json.getAsJsonObject("result");
        assertEquals(2, result.getAsJsonArray("tools").size());

        // Verify tool entries have required fields
        for (JsonElement toolEl : result.getAsJsonArray("tools"))
        {
            JsonObject tool = toolEl.getAsJsonObject();
            assertNotNull("Tool should have name", tool.get("name"));
            assertNotNull("Tool should have description", tool.get("description"));
            assertNotNull("Tool should have inputSchema", tool.get("inputSchema"));
        }
    }

    @Test
    public void testToolsListAdvertisesOutputSchemaWhenTheCallWillCarryStructuredContent()
    {
        // NO-REGRESSION and the positive half of the #574 invariant: by default the schema is
        // advertised AND the call that follows carries the structured payload it describes.
        registry.register(new StubSchemaJsonTool("schema_tool", "{\"value\":7}"));

        JsonObject listed = firstListedTool(handler.processRequest(
            TestFrames.request("1", "tools/list")));
        assertNotNull("the default surface must advertise outputSchema", listed.get("outputSchema"));

        JsonObject called = parseResponse(handler.processRequest(
            TestFrames.call("2", "schema_tool"))).getAsJsonObject("result");
        assertNotNull("a declared outputSchema obliges structuredContent",
            called.get("structuredContent"));
    }

    @Test
    public void testToolsListWithholdsOutputSchemaWhenStructuredContentIsSuppressed()
    {
        // #574: a client that opted out of structuredContent gets its payload as text - so the
        // schema describing that payload must NOT be advertised either. A client that enforces
        // the MCP rule ("declared an output schema but returned no structured content") rejects
        // the whole call with -32600 when the two disagree, which silently killed eight tools.
        registry.register(new StubSchemaJsonTool("schema_tool", "{\"value\":7}"));

        String initialize = TestFrames.request("1", McpConstants.METHOD_INITIALIZE,
            "{\"protocolVersion\":\"2025-06-18\","
            + "\"capabilities\":{\"experimental\":{\"structuredContent\":false}},"
            + "\"clientInfo\":{\"name\":\"client\",\"version\":\"1.0.0\"}}");
        handler.processRequest(initialize);

        JsonObject listed = firstListedTool(handler.processRequest(
            TestFrames.request("2", "tools/list")));
        assertNull("outputSchema must not be advertised when the call will not honour it",
            listed.get("outputSchema"));

        // The other half of the same invariant, asserted on the same session: the call really
        // does withhold the structured payload, so withholding the schema was right.
        JsonObject called = parseResponse(handler.processRequest(
            TestFrames.call("3", "schema_tool"))).getAsJsonObject("result");
        assertNull("the opt-out must still suppress structuredContent",
            called.get("structuredContent"));
        // ... and the data is still delivered, in the text channel.
        assertTrue("the payload must still be returned as text",
            ToolAnswers.textOf(called)
                .contains("value"));
    }

    @Test
    public void testAdvertisedSchemaAndDeliveredStructuredContentAgreeOnEveryInput()
    {
        // THE invariant of #574, pinned mechanically rather than case by case: for every
        // combination of the two inputs, tools/list advertises the outputSchema exactly when
        // tools/call will produce structuredContent. Pinned on the pure functions because the
        // plain-text half reads a preference store no unit test has (Activator is absent here),
        // so only the capability half is reachable through processRequest.
        ClientCapabilities optedOut = ClientCapabilities.from(JsonParser.parseString(
            "{\"experimental\":{\"structuredContent\":false}}"));

        for (ClientCapabilities caps : new ClientCapabilities[] {ClientCapabilities.ABSENT, optedOut})
        {
            for (boolean plainText : new boolean[] {false, true})
            {
                boolean delivers =
                    ToolResponses.jsonDeliveryFor(plainText, caps) != ToolResponses.JsonDelivery.TEXT_ONLY;
                assertEquals("schema/content disagree for plainText=" + plainText,
                    ToolResponses.advertisesOutputSchema(caps), delivers);
            }
        }
    }

    @Test
    public void testPlainTextModeMovesThePayloadIntoTextWithoutTakingItOutOfStructured()
    {
        // The fix for the race the invariant above would otherwise still have: plain-text mode is
        // a MUTABLE global preference, so if it decided the schema, a flip between a client's
        // tools/list and its next call would break the promise, and no notification can reach a
        // client that holds no SSE stream. It therefore does not decide it - it only moves the
        // payload into the text channel, which is all issue #39 ever asked for.
        assertEquals(ToolResponses.JsonDelivery.TEXT_PAYLOAD_AND_STRUCTURED,
            ToolResponses.jsonDeliveryFor(true, ClientCapabilities.ABSENT));
        assertEquals(ToolResponses.JsonDelivery.STRUCTURED,
            ToolResponses.jsonDeliveryFor(false, ClientCapabilities.ABSENT));

        // ... and the opt-out still wins over it, in both directions.
        ClientCapabilities optedOut = ClientCapabilities.from(JsonParser.parseString(
            "{\"experimental\":{\"structuredContent\":false}}"));
        assertEquals(ToolResponses.JsonDelivery.TEXT_ONLY,
            ToolResponses.jsonDeliveryFor(true, optedOut));
        assertEquals(ToolResponses.JsonDelivery.TEXT_ONLY,
            ToolResponses.jsonDeliveryFor(false, optedOut));
    }

    @Test
    public void testPlainTextDeliveryCarriesTheWholePayloadInBothChannels()
    {
        // What TEXT_PAYLOAD_AND_STRUCTURED actually produces, asserted on the result builder the
        // handler uses: the text channel gets the payload itself (not the "OK - keys: ..." digest
        // that made #39's clients show nothing), and structuredContent carries it too.
        JsonObject payload = JsonParser.parseString("{\"success\":true,\"value\":7}").getAsJsonObject();
        ToolCallResult r = ToolCallResult.textWithStructured(payload, false);

        String text = r.getContent().get(0).getText();
        assertTrue("the text channel must carry the payload, not a digest", text.contains("\"value\""));
        assertTrue("the text channel must carry the payload, not a digest", text.contains("7"));
        assertNotNull("structuredContent must still be there", r.getStructuredContent());
        assertNull("a success must not be flagged as an error", r.getIsError());

        // A failed payload keeps isError, so moving it into the text channel cannot make a
        // failure read as a success.
        JsonObject failed = JsonParser.parseString(
            "{\"success\":false,\"error\":\"bad param\"}").getAsJsonObject();
        assertEquals(Boolean.TRUE, ToolCallResult.textWithStructured(failed, true).getIsError());
    }

    @Test
    public void testARefusalIsFlaggedAsAnErrorAndCarriesNoStructuredContent()
    {
        // The shape the disabled-tool branch answers with. It matters to the #574 invariant
        // because enablement is the one input to the outputSchema promise that can change UNDER
        // a client: a JSON tool can be listed with its schema and switched off before the next
        // call, and only an error result is exempt from the obligation the schema created.
        ToolCallResult r = ToolCallResult.refusal("Tool 'x' is disabled by the user.");

        assertEquals("a refusal must be flagged as an error", Boolean.TRUE, r.getIsError());
        assertNull("a refusal carries no structured payload - nothing ran", r.getStructuredContent());
        assertTrue("the reason must reach the text channel",
            r.getContent().get(0).getText().contains("disabled by the user"));
    }

    @Test
    public void testADisabledToolIsRefusedOnTheWireAndNeverRuns()
    {
        // The shape above, asserted where a client actually sees it: the serialized tools/call
        // response. "git" ships DISABLED (DEFAULT_DISABLED_TOOLS) and the store-less fallback keeps
        // it that way, so the handler's disabled branch is reachable without an Eclipse runtime.
        RecordingTool tool = new RecordingTool("git");
        registry.register(tool);
        assertFalse("git must ship disabled, or this asserts nothing",
            registry.isToolEnabled("git"));

        JsonObject result = parseResponse(handler.processRequest(
            TestFrames.call("1", "git", "{\"projectName\":\"X\"}"))).getAsJsonObject("result");

        assertNull("a refused tool must not have run", tool.params);
        assertTrue("a refusal must be machine-distinguishable from a result",
            result.has("isError") && result.get("isError").getAsBoolean());
        assertFalse("no structuredContent on a refusal: a tool switched off between tools/list and "
            + "this call would otherwise answer against its advertised outputSchema",
            result.has("structuredContent"));
        // The text channel is the ONLY channel a refusal has, so both the reason and the fix live
        // there - the machine half of the contract is carried by isError, not by a payload.
        String text = ToolAnswers.textOf(result);
        assertTrue(text, text.contains("Tool 'git' is disabled by the user"));
        assertTrue("the refusal must name where to switch it back on: " + text,
            text.contains("Tools tab"));
    }

    /**
     * The single tool entry of a tools/list response, so a test can assert what was advertised
     * for it without restating the envelope.
     */
    private JsonObject firstListedTool(String response)
    {
        JsonArray tools = parseResponse(response).getAsJsonObject("result").getAsJsonArray("tools");
        assertEquals("expected exactly one listed tool", 1, tools.size());
        return tools.get(0).getAsJsonObject();
    }

    // === Invalid Requests ===

    @Test
    public void testInvalidJsonRpcVersion()
    {
        String request = "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"initialize\"}";
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
        assertEquals(McpConstants.ERROR_INVALID_REQUEST,
            json.getAsJsonObject("error").get("code").getAsInt());
    }

    @Test
    public void testMissingJsonRpcVersion()
    {
        String request = "{\"id\":1,\"method\":\"initialize\"}";
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
    }

    @Test
    public void aMessageWithoutAMethodIsAnInvalidRequest()
    {
        // The same answer the IPC connection and the stdio bridge give it.
        String response = handler.processRequest("{\"jsonrpc\":\"2.0\",\"id\":1}");

        JsonObject error = parseResponse(response).getAsJsonObject("error");
        assertEquals(McpConstants.ERROR_INVALID_REQUEST, error.get("code").getAsInt());
        assertEquals(McpConstants.REFUSAL_INVALID_REQUEST, error.get("message").getAsString());
    }

    @Test
    public void testMethodNotFound()
    {
        String request = TestFrames.request("1", "unknown/method");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
        assertEquals(McpConstants.ERROR_METHOD_NOT_FOUND,
            json.getAsJsonObject("error").get("code").getAsInt());
    }

    @Test
    public void testInvalidVersionDoesNotFabricateIdOne()
    {
        // Per JSON-RPC 2.0: a version-mismatch / invalid-request error whose id
        // cannot be determined must carry id:null (present, not a fabricated value
        // that could be mis-correlated to a pending request, and not omitted).
        String request = "{\"jsonrpc\":\"1.0\",\"method\":\"initialize\"}";
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
        assertTrue("id field must be present per spec", json.has("id"));
        assertTrue("undeterminable id must serialize as JSON null", json.get("id").isJsonNull());
    }

    @Test
    public void testValidRequestIdStillEchoedOnError()
    {
        // A request that carries a real id but an unknown method must echo that id.
        String request = TestFrames.request("7", "unknown/method");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
        assertEquals("Real request id must be echoed back", 7, json.get("id").getAsInt());
    }

    @Test
    public void testInvalidJson()
    {
        String response = handler.processRequest("not valid json {{{");
        // Should return an error response (either parse error or invalid request)
        assertNotNull(response);
        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
        // Parse error => id cannot be determined => id:null present per JSON-RPC 2.0
        assertTrue("parse-error response must carry id:null",
            json.has("id") && json.get("id").isJsonNull());
    }

    @Test
    public void testEmptyBody()
    {
        String response = handler.processRequest("");
        assertNotNull(response);
        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
    }

    @Test
    public void testNullBody()
    {
        String response = handler.processRequest(null);
        assertEquals("no text is no JSON: a parse error",
            TestFrames.error("null", -32700, "Invalid JSON"), response);
    }

    // === Resources (capability + resources/list + resources/read) ===

    @Test
    public void testInitializeAdvertisesResourcesCapability()
    {
        // The server must advertise a resources capability so a client knows it can
        // call resources/list + resources/read for the per-tool guide:// documents.
        String request = TestFrames.request("1", "initialize");
        String response = handler.processRequest(request);

        JsonObject capabilities = parseResponse(response)
            .getAsJsonObject("result").getAsJsonObject("capabilities");
        assertNotNull("initialize must advertise a resources capability",
            capabilities.get("resources"));
        assertTrue("resources capability must be an object", capabilities.get("resources").isJsonObject());
        // A static guide set never changes within a session => listChanged is false.
        assertFalse("static guide set must not advertise listChanged",
            capabilities.getAsJsonObject("resources").get("listChanged").getAsBoolean());
        // The pre-existing tools capability must remain advertised.
        assertNotNull("tools capability must still be advertised", capabilities.get("tools"));
    }

    @Test
    public void testResourcesListReturnsGuideEntryForEachTool()
    {
        registry.register(new StubTool("tool_alpha", "Alpha tool", "{\"type\":\"object\"}"));
        registry.register(new StubTool("tool_beta", "Beta tool", "{\"type\":\"object\"}"));

        String request = TestFrames.request("1", "resources/list", "{}");
        String response = handler.processRequest(request);

        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertNotNull("resources/list must return a resources array", result.get("resources"));
        // The bundled skill:// files follow the guides (SkillResourcesTest covers them).
        assertEquals("one guide resource per enabled tool, then the skills",
            2 + SkillCatalogue.NAMES.size(), result.getAsJsonArray("resources").size());

        boolean foundAlpha = false;
        for (JsonElement el : result.getAsJsonArray("resources"))
        {
            JsonObject res = el.getAsJsonObject();
            if (res.get("uri").getAsString().startsWith(SkillCatalogue.SCHEME))
            {
                continue;
            }
            assertTrue("each other resource uri must use the guide:// scheme",
                res.get("uri").getAsString().startsWith("guide://"));
            assertEquals("each guide resource must be text/markdown",
                "text/markdown", res.get("mimeType").getAsString());
            assertNotNull("each resource must carry a name", res.get("name"));
            assertNotNull("each resource must carry a description", res.get("description"));
            if ("guide://tool_alpha".equals(res.get("uri").getAsString()))
            {
                foundAlpha = true;
            }
        }
        assertTrue("resources/list must include a guide:// entry for a known tool", foundAlpha);
    }

    @Test
    public void testResourcesReadReturnsMarkdownGuideForKnownTool()
    {
        registry.register(new StubTool("tool_alpha", "Alpha tool",
            "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}}}"));

        String request = TestFrames.request("1", "resources/read",
            "{\"uri\":\"guide://tool_alpha\"}");
        String response = handler.processRequest(request);

        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertNotNull("resources/read must return a contents array", result.get("contents"));
        assertEquals(1, result.getAsJsonArray("contents").size());

        JsonObject content = result.getAsJsonArray("contents").get(0).getAsJsonObject();
        assertEquals("content must echo the requested uri",
            "guide://tool_alpha", content.get("uri").getAsString());
        assertEquals("guide content must be text/markdown",
            "text/markdown", content.get("mimeType").getAsString());
        String text = content.get("text").getAsString();
        // The rendered guide carries the tool title and the parsed parameter table.
        assertTrue("guide text must name the documented tool", text.contains("tool_alpha"));
        assertTrue("guide text must contain a Parameters section", text.contains("Parameters"));
    }

    @Test
    public void testResourcesReadUnknownToolReturnsError()
    {
        // A guide:// uri whose tool is not registered must be a JSON-RPC error.
        String request = TestFrames.request("1", "resources/read",
            "{\"uri\":\"guide://no_such_tool\"}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull("unknown guide must return a JSON-RPC error", json.get("error"));
        String message = json.getAsJsonObject("error").get("message").getAsString();
        assertTrue("error must name the unknown uri", message.contains("guide://no_such_tool"));
    }

    @Test
    public void testResourcesReadBadSchemeReturnsError()
    {
        // A uri that is not the guide:// scheme is unsupported and must error.
        String request = TestFrames.request("1", "resources/read",
            "{\"uri\":\"file:///etc/passwd\"}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull("a non-guide:// uri must return a JSON-RPC error", json.get("error"));
        assertEquals("bad uri is an invalid-params error", McpConstants.ERROR_INVALID_PARAMS,
            json.getAsJsonObject("error").get("code").getAsInt());
    }

    @Test
    public void testResourcesReadMissingUriReturnsError()
    {
        // resources/read without a uri is an invalid-params error, not a crash.
        String request = TestFrames.request("1", "resources/read", "{}");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull("missing uri must return a JSON-RPC error", json.get("error"));
        assertEquals(McpConstants.ERROR_INVALID_PARAMS,
            json.getAsJsonObject("error").get("code").getAsInt());
    }

    // === Error-path guide hint (appended to the human-readable error TEXT) ===

    @Test
    public void testToolCallErrorTextCarriesGuideHint()
    {
        // A failing tool's error TEXT channel must point the caller to get_tool_guide
        // so they can find the full parameter list and examples. The structured
        // error and isError flag stay unchanged (machine-readable semantics intact).
        registry.register(new StubJsonTool("failing_tool",
            "{\"success\":false,\"error\":\"bad param\"}"));

        String response = handler.processRequest(TestFrames.call("1", "failing_tool"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");

        assertTrue("error payload must still set isError:true",
            result.get("isError").getAsBoolean());
        // structuredContent must be unchanged: still the original failure payload.
        assertFalse("structuredContent must carry the unchanged failure",
            result.getAsJsonObject("structuredContent").get("success").getAsBoolean());
        assertEquals("structuredContent error must be unchanged", "bad param",
            result.getAsJsonObject("structuredContent").get("error").getAsString());

        String text = ToolAnswers.textOf(result);
        assertTrue("error text must point the caller to get_tool_guide",
            text.contains("get_tool_guide"));
        assertTrue("error text hint must name the failing tool", text.contains("failing_tool"));
    }

    @Test
    public void testGetToolGuideFailureDoesNotSuggestItself()
    {
        // The hint must be skipped when the FAILING tool is get_tool_guide itself,
        // to avoid a circular suggestion.
        registry.register(new StubJsonTool("get_tool_guide",
            "{\"success\":false,\"error\":\"Unknown tool: zzz\"}"));

        String response = handler.processRequest(TestFrames.call("1", "get_tool_guide"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");

        assertTrue("the get_tool_guide failure is still an error",
            result.get("isError").getAsBoolean());
        String text = ToolAnswers.textOf(result);
        assertFalse("a get_tool_guide failure must NOT suggest itself",
            text.contains("get_tool_guide("));
    }

    @Test
    public void testSuccessfulJsonToolTextHasNoGuideHint()
    {
        // The hint is error-only: a successful JSON tool result must not carry it.
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));

        String response = handler.processRequest(TestFrames.call("1", "ok_tool"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        String text = ToolAnswers.textOf(result);
        assertFalse("a success result must not carry the guide hint",
            text.contains("get_tool_guide"));
    }

    @Test
    public void testGuideHintNamesToolAndPointsToGetToolGuide()
    {
        // Pure helper: the hint text references get_tool_guide and the tool name.
        String hint = ToolContent.guideHint("write_module_source");
        assertTrue("hint must reference get_tool_guide", hint.contains("get_tool_guide"));
        assertTrue("hint must name the tool", hint.contains("write_module_source"));
    }

    @Test
    public void testErrorTextOfACoveredToolNamesItsSkillsAfterTheGuideHint()
    {
        registry.register(new StubJsonTool("get_module_structure", "{\"success\":false,\"error\":\"bad param\"}"));
        JsonObject result = parseResponse(handler.processRequest(TestFrames.call("1", "get_module_structure")))
            .getAsJsonObject("result");
        assertEquals("bad param For full parameters and examples, call get_tool_guide(\"get_module_structure\")."
            + " Skills: skill://edt-bsl-code/SKILL.md, skill://edt-module-address/SKILL.md.",
            ToolAnswers.textOf(result));
        assertEquals("the structured error carries no pointer", "bad param",
            result.getAsJsonObject("structuredContent").get("error").getAsString());
        assertEquals("an uncovered tool's hint names no skill",
            " For full parameters and examples, call get_tool_guide(\"get_edt_version\").",
            ToolContent.guideHint("get_edt_version"));
    }

    // === Tools/Call Error Cases ===

    @Test
    public void testToolCallToolNotFound()
    {
        String request = TestFrames.call("1", "nonexistent_tool");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNotNull(json.get("error"));
        String message = json.getAsJsonObject("error").get("message").getAsString();
        assertTrue("Error should mention tool name", message.contains("nonexistent_tool"));
    }

    @Test
    public void testToolCallNullToolName()
    {
        assertInvalidToolName("{\"arguments\":{}}");
    }

    @Test
    public void testToolCallExplicitNullToolName()
    {
        assertInvalidToolName("{\"name\":null,\"arguments\":{}}");
    }

    @Test
    public void testToolCallEmptyToolName()
    {
        assertInvalidToolName("{\"name\":\"\",\"arguments\":{}}");
    }

    @Test
    public void testToolCallBlankToolName()
    {
        assertInvalidToolName("{\"name\":\" \\t\\n\",\"arguments\":{}}");
    }

    @Test
    public void testToolCallMissingParams()
    {
        assertInvalidToolName(null);
    }

    private void assertInvalidToolName(String paramsJson)
    {
        List<String> answer = new ArrayList<>();
        List<IStatus> logged = loggedWhile(
            () -> answer.add(handler.processRequest(TestFrames.request("1", "tools/call", paramsJson))));
        JsonObject json = parseResponse(answer.get(0));
        assertTrue("Invalid params must not log an exception: " + logged,
            logged.stream().noneMatch(status -> status.getException() != null));
        assertTrue("Invalid params must not be logged as server errors: " + logged,
            logged.stream().noneMatch(status -> status.getSeverity() == IStatus.ERROR));
        assertEquals(1, json.get("id").getAsInt());
        assertFalse(json.has("result"));
        JsonObject error = json.getAsJsonObject("error");
        assertEquals(McpConstants.ERROR_INVALID_PARAMS, error.get("code").getAsInt());
        String message = error.get("message").getAsString();
        assertTrue(message, message.contains("params.name"));
        assertTrue(message, message.contains("tools/list"));
    }

    @Test
    public void anUnreadableMessageIsRefusedWithoutAnErrorOrItsBodyInTheLog()
    {
        // A client's mistake the server answers with a refusal: not a server error, and the body is client data.
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"params\":[\"" + "secret".repeat(1000) + "\"]}";
        List<IStatus> logged = loggedWhile(() -> assertNull(handler.parse(body)));
        assertTrue("not logged as a server error: " + logged,
            logged.stream().noneMatch(status -> status.getSeverity() == IStatus.ERROR));
        assertTrue("nor with a stack trace: " + logged, logged.stream().noneMatch(status -> status.getException() != null));
        assertTrue("nor with the message itself: " + logged,
            logged.stream().noneMatch(status -> status.getMessage().contains("secret")));
    }

    /** @return what the server's bundle logged while {@code action} ran */
    private static List<IStatus> loggedWhile(Runnable action)
    {
        Bundle bundle = FrameworkUtil.getBundle(McpProtocolHandler.class);
        assertNotNull("Observe the real server bundle log", bundle);
        ILog log = Platform.getLog(bundle);
        List<IStatus> logged = new CopyOnWriteArrayList<>();
        ILogListener listener = (status, plugin) -> {
            if (bundle.getSymbolicName().equals(status.getPlugin()))
            {
                logged.add(status);
            }
        };
        log.addLogListener(listener);
        try
        {
            action.run();
        }
        finally
        {
            log.removeLogListener(listener);
        }
        return logged;
    }

    /**
     * An argument sent as JSON {@code null} does not reach the tool as an empty value - it does not
     * reach it as a key at all.
     * <p>
     * Nothing asserted this until here, and a tool stands on it: {@code compare_configurations}
     * decides between "release a comparison" and "start one" from whether
     * {@code releaseComparisonId} is a KEY in the map this handler builds, so the map's treatment of
     * an explicit null is what answers {@code releaseComparisonId: null}. It reads as an omission
     * and starts a comparison, which is the intended reading of a null optional argument - but only
     * for as long as this stays true, and it is not the tool's own code that keeps it true.
     */
    @Test
    public void testAnArgumentSentAsJsonNullReachesTheToolAsNoKeyAtAll()
    {
        RecordingTool tool = new RecordingTool("recording_tool");
        registry.register(tool);

        handler.processRequest(TestFrames.call("1", "recording_tool",
            "{\"kept\":\"x\",\"dropped\":null}"));

        assertNotNull("the tool must have been called", tool.params);
        assertTrue("a key sent with a value reaches the tool", tool.params.containsKey("kept"));
        assertFalse("a key sent as JSON null must not reach the tool at all",
            tool.params.containsKey("dropped"));
    }

    @Test
    public void testToolCallErrorPayloadFlagsIsError()
    {
        // A JSON tool returning a ToolResult.error payload (success:false) must be
        // surfaced with isError:true so clients can detect a tool-level failure.
        registry.register(new StubJsonTool("failing_tool",
            "{\"success\":false,\"error\":\"boom\"}"));

        String request = TestFrames.call("1", "failing_tool");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNull("tool-level failure is not a JSON-RPC error", json.get("error"));
        JsonObject result = json.getAsJsonObject("result");
        assertTrue("error payload must set isError:true",
            result.get("isError").getAsBoolean());
        assertFalse("structuredContent must carry the failure",
            result.getAsJsonObject("structuredContent").get("success").getAsBoolean());
    }

    @Test
    public void testToolCallSuccessPayloadOmitsIsError()
    {
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));

        String request = TestFrames.call("1", "ok_tool");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        JsonObject result = json.getAsJsonObject("result");
        assertFalse("success result must not carry isError", result.has("isError"));
        assertEquals(7, result.getAsJsonObject("structuredContent").get("value").getAsInt());

        // The content fallback must carry a bounded, non-empty digest derived
        // from the structuredContent (NOT the opaque "Done"), so a spec-compliant
        // client that reads content[0].text still sees something meaningful.
        String contentText = ToolAnswers.textOf(result);
        assertFalse("content fallback must not be empty", contentText.isEmpty());
        assertNotEquals("content fallback must not be the opaque \"Done\"", "Done", contentText);
        assertTrue("digest must be bounded", contentText.length() <= 500);
        assertTrue("digest should reference the structured key", contentText.contains("value"));
    }

    @Test
    public void testToolCallSuccessPayloadWithErrorFieldOmitsIsError()
    {
        // Regression for the isJsonErrorPayload tightening: a SUCCESSFUL JSON result
        // (success:true) that ALSO carries a populated "error" field must NOT be
        // flagged isError. Detection is by success==false only, never by the mere
        // presence of an "error" key, so future field names stay decoupled from the
        // error-detection contract.
        registry.register(new StubJsonTool("ok_with_error_field",
            "{\"success\":true,\"error\":\"this is data, not a failure\",\"value\":7}"));

        String request = TestFrames.call("1", "ok_with_error_field");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNull("tool-level success is not a JSON-RPC error", json.get("error"));
        JsonObject result = json.getAsJsonObject("result");
        assertFalse("a success payload carrying an 'error' field must not set isError",
            result.has("isError"));
        assertEquals("the structured content must round-trip intact", 7,
            result.getAsJsonObject("structuredContent").get("value").getAsInt());
    }

    @Test
    public void testToolResultErrorPayloadFlagsIsError()
    {
        // The actual ToolResult.error(...) output ({"success":false,"error":...})
        // must still be classified as an error: the tightened predicate keys on the
        // canonical success==false produced by the shared error builder.
        String errorPayload = ToolResult.error("module not found").toJson();
        registry.register(new StubJsonTool("toolresult_error", errorPayload));

        String request = TestFrames.call("1", "toolresult_error");
        String response = handler.processRequest(request);

        JsonObject json = parseResponse(response);
        assertNull("tool-level failure is not a JSON-RPC error", json.get("error"));
        JsonObject result = json.getAsJsonObject("result");
        assertTrue("ToolResult.error payload must set isError:true",
            result.get("isError").getAsBoolean());
        assertFalse("structuredContent must carry the failure",
            result.getAsJsonObject("structuredContent").get("success").getAsBoolean());
    }

    @Test
    public void testMarkdownErrorPayloadDeliveredAsJsonError()
    {
        // A MARKDOWN tool that returns a ToolResult.error JSON payload is delivered
        // as a structured JSON error (isError:true), not wrapped as a markdown
        // resource — failures are machine-detectable regardless of response type.
        registry.register(new StubTypedTool("md_fail",
            "{\"success\":false,\"error\":\"boom\"}", IMcpTool.ResponseType.MARKDOWN));

        String response = handler.processRequest(TestFrames.call("1", "md_fail"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertTrue("markdown error payload must set isError:true",
            result.has("isError") && result.get("isError").getAsBoolean());
        assertNotNull("error must carry structuredContent, not a resource",
            result.get("structuredContent"));
    }

    @Test
    public void testMarkdownNormalDeliveredAsResource()
    {
        // Normal markdown output is unaffected: embedded resource, no isError.
        registry.register(new StubTypedTool("md_ok", "# Title", IMcpTool.ResponseType.MARKDOWN));

        String response = handler.processRequest(TestFrames.call("1", "md_ok"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertFalse("normal markdown must not carry isError", result.has("isError"));
        assertEquals("resource",
            result.getAsJsonArray("content").get(0).getAsJsonObject().get("type").getAsString());
    }

    @Test
    public void testYamlDeliveredAsResourceWithYamlMimeType()
    {
        // A YAML-responseType tool is delivered as an embedded resource whose
        // mimeType agrees with the YAML body (text/yaml), not text/markdown.
        registry.register(new StubTypedTool("yaml_ok", "key: value\n", IMcpTool.ResponseType.YAML)); //$NON-NLS-1$ //$NON-NLS-2$

        String response = handler.processRequest(TestFrames.call("1", "yaml_ok")); //$NON-NLS-1$
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertFalse("normal yaml must not carry isError", result.has("isError")); //$NON-NLS-1$
        assertEquals("resource",
            result.getAsJsonArray("content").get(0).getAsJsonObject().get("type").getAsString());
        assertTrue("yaml resource must advertise text/yaml", response.contains("text/yaml")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("yaml resource must not be text/markdown", response.contains("text/markdown")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTextErrorPayloadDeliveredAsJsonError()
    {
        registry.register(new StubTypedTool("txt_fail",
            "{\"success\":false,\"error\":\"boom\"}", IMcpTool.ResponseType.TEXT));

        String response = handler.processRequest(TestFrames.call("1", "txt_fail"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        assertTrue("text error payload must set isError:true",
            result.has("isError") && result.get("isError").getAsBoolean());
    }

    // === Absolute output-size guard (content-text cap) ===

    @Test
    public void testSubBudgetMarkdownContentIsByteIdentical()
    {
        // A normal markdown result is far below the cap, so the embedded resource
        // body must be byte-for-byte identical to what the tool produced — the
        // guard is a pure no-op below its budget.
        String body = "# Title\n\n| Name | Value |\n| --- | --- |\n| Code | 9 |\n";
        registry.register(new StubTypedTool("md_small", body, IMcpTool.ResponseType.MARKDOWN));

        String response = handler.processRequest(TestFrames.call("1", "md_small"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        String text = result.getAsJsonArray("content").get(0)
            .getAsJsonObject().getAsJsonObject("resource").get("text").getAsString();
        assertEquals("sub-budget content must pass through unchanged", body, text);
        assertFalse("sub-budget content must NOT carry a truncation notice",
            text.contains("[OUTPUT TRUNCATED]"));
    }

    @Test
    public void testOverBudgetTextContentIsTruncatedWithNotice()
    {
        // A TEXT tool that returns more than the budget must have its content text
        // capped and carry the actionable, size-keyed truncation notice.
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < OutputSizeGuard.MAX_CONTENT_CHARS + 20_000; i++)
        {
            huge.append('x');
        }
        registry.register(new StubTypedTool("txt_huge", huge.toString(), IMcpTool.ResponseType.TEXT));

        String response = handler.processRequest(TestFrames.call("1", "txt_huge"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        String text = ToolAnswers.textOf(result);
        assertTrue("over-budget content must be capped to the budget",
            text.length() <= OutputSizeGuard.MAX_CONTENT_CHARS);
        assertTrue("over-budget content must carry the truncation notice",
            text.contains("[OUTPUT TRUNCATED]"));
        assertTrue("notice must name a narrowing param", text.contains("limit"));
    }

    @Test
    public void testJsonStructuredContentIsNotCappedByTheGuard()
    {
        // A JSON tool with a payload far larger than the budget must keep its
        // structuredContent intact (the guard caps only content text, never the
        // structured JSON object that must round-trip). The bounded content[0].text
        // is just the digest, not the full payload.
        StringBuilder bigValue = new StringBuilder();
        for (int i = 0; i < OutputSizeGuard.MAX_CONTENT_CHARS + 50_000; i++)
        {
            bigValue.append('a');
        }
        String payload = "{\"success\":true,\"blob\":\"" + bigValue + "\",\"value\":7}";
        registry.register(new StubJsonTool("json_huge", payload));

        String response = handler.processRequest(TestFrames.call("1", "json_huge"));
        JsonObject result = parseResponse(response).getAsJsonObject("result");
        JsonObject structured = result.getAsJsonObject("structuredContent");
        // structuredContent must be intact and round-trip the full data.
        assertEquals("structuredContent must round-trip the scalar intact", 7,
            structured.get("value").getAsInt());
        assertEquals("structuredContent blob must NOT be truncated",
            bigValue.length(), structured.get("blob").getAsString().length());
        assertFalse("structuredContent must NOT carry a truncation notice",
            structured.get("blob").getAsString().contains("[OUTPUT TRUNCATED]"));
    }

    // === Per-call completion log line (pure helpers) ===

    @Test
    public void testCompletionLineCarriesNameDurationAndOkOutcome()
    {
        String line = ToolCallLog.formatCompletionLine("list_projects", 12, false);
        assertTrue("must reference the tool name", line.contains("list_projects"));
        assertTrue("must carry the duration in ms", line.contains("12ms"));
        assertTrue("a non-error outcome must read ok", line.contains("outcome=ok"));
        assertFalse("a non-error outcome must not read error", line.contains("outcome=error"));
    }

    @Test
    public void testCompletionLineReflectsErrorOutcome()
    {
        String line = ToolCallLog.formatCompletionLine("write_module_source", 3, true);
        assertTrue("must reference the tool name", line.contains("write_module_source"));
        assertTrue("must carry the duration in ms", line.contains("3ms"));
        assertTrue("an error outcome must read error", line.contains("outcome=error"));
    }

    @Test
    public void testCompletionLineToleratesNullToolName()
    {
        // Defensive: a null tool name must not throw while formatting the line.
        String line = ToolCallLog.formatCompletionLine(null, 0, false);
        assertNotNull(line);
        assertTrue("zero duration is still rendered", line.contains("0ms"));
    }

    @Test
    public void testWarnWorthyOnError()
    {
        // An error outcome is warn-worthy even when the call was fast.
        assertTrue("a fast error must still warn", ToolCallLog.isWarnWorthy(1, true));
    }

    @Test
    public void testWarnWorthyOnSlowSuccess()
    {
        // A success at/over the slow threshold is warn-worthy.
        assertTrue("at the threshold must warn",
            ToolCallLog.isWarnWorthy(ToolCallLog.SLOW_TOOL_CALL_MS, false));
        assertTrue("over the threshold must warn",
            ToolCallLog.isWarnWorthy(ToolCallLog.SLOW_TOOL_CALL_MS + 1, false));
    }

    @Test
    public void testNotWarnWorthyOnFastSuccess()
    {
        // A fast success is logged at INFO, not WARNING.
        assertFalse("a fast success must not warn",
            ToolCallLog.isWarnWorthy(ToolCallLog.SLOW_TOOL_CALL_MS - 1, false));
    }

    // === Per-call error log line (pure helpers) ===

    @Test
    public void testErrorLogLineCarriesNameAndMessage()
    {
        String line = ToolCallLog.formatErrorLogLine("write_module_source", "module not found");
        assertTrue("must reference the tool name", line.contains("write_module_source"));
        assertTrue("must carry the error message", line.contains("module not found"));
    }

    @Test
    public void testErrorLogLineToleratesNullMessage()
    {
        // A thrown exception can leave no payload (null message); the line must still
        // render with the tool name and a placeholder instead of throwing.
        String line = ToolCallLog.formatErrorLogLine("list_projects", null);
        assertNotNull(line);
        assertTrue("must reference the tool name", line.contains("list_projects"));
        assertTrue("a missing message renders a placeholder", line.contains("(no message)"));
    }

    @Test
    public void testErrorLogLineToleratesEmptyMessage()
    {
        // An empty error string is treated like a missing message.
        String line = ToolCallLog.formatErrorLogLine("list_projects", "");
        assertNotNull(line);
        assertTrue("an empty message renders a placeholder", line.contains("(no message)"));
    }

    @Test
    public void testExtractErrorMessageFromErrorPayload()
    {
        // A ToolResult.error payload carries the human-readable cause in "error".
        String msg = ToolCallLog.extractErrorMessage(
            "{\"success\":false,\"error\":\"module not found\"}");
        assertEquals("module not found", msg);
    }

    @Test
    public void testExtractErrorMessageFromObjectError()
    {
        // A structured (object) error is preserved as its JSON text, not dropped.
        String msg = ToolCallLog.extractErrorMessage(
            "{\"success\":false,\"error\":{\"code\":42,\"detail\":\"boom\"}}");
        assertNotNull(msg);
        assertTrue("structured error must retain its detail", msg.contains("boom"));
        assertTrue("structured error must retain its code", msg.contains("42"));
    }

    @Test
    public void testExtractErrorMessageNullForSuccessPayload()
    {
        // A success payload has no error field => no message to extract.
        assertNull("a success payload yields no error message",
            ToolCallLog.extractErrorMessage("{\"value\":7}"));
    }

    @Test
    public void testExtractErrorMessageNullForNullAndEmpty()
    {
        // A thrown execute can leave no payload at all; tolerate null/empty.
        assertNull("null payload yields no message",
            ToolCallLog.extractErrorMessage(null));
        assertNull("empty payload yields no message",
            ToolCallLog.extractErrorMessage(""));
    }

    @Test
    public void testExtractErrorMessageNullForNonJson()
    {
        // A non-JSON / non-object result (e.g. markdown) is not an error payload.
        assertNull("markdown text yields no error message",
            ToolCallLog.extractErrorMessage("# Title"));
        assertNull("a JSON array is not an error object",
            ToolCallLog.extractErrorMessage("[1,2,3]"));
    }

    @Test
    public void testExtractErrorMessageNullForNullErrorValue()
    {
        // An explicit null error value yields no message.
        assertNull("a null error value yields no message",
            ToolCallLog.extractErrorMessage("{\"success\":false,\"error\":null}"));
    }

    // === Private locations in forwarded exception text (#1374) ===

    private static final String HOME = System.getProperty("user.home"); //$NON-NLS-1$

    @Test
    public void testAnErrorAnswerDoesNotShowTheHomeAndTheHistoryRecordsWhatWasSent()
    {
        String target = HOME + java.io.File.separator + "chosen-by-caller"; //$NON-NLS-1$
        registry.register(new FailingTool("err_tool", ToolResult.error("Cannot read " + HOME //$NON-NLS-1$ //$NON-NLS-2$
            + java.io.File.separator + "secret.txt; target " + target + java.io.File.separator + "a.xml").toJson(), //$NON-NLS-1$ //$NON-NLS-2$
            null));
        RecordingSpyHandler spy = new RecordingSpyHandler();

        String response = spy.processRequest(callWithTarget("err_tool", target)); //$NON-NLS-1$

        String error = allText(parseResponse(response).get("result")); //$NON-NLS-1$
        assertFalse(error, error.contains(HOME + java.io.File.separator + "secret.txt")); //$NON-NLS-1$
        assertFalse("nor its JSON-escaped spelling: " + error, //$NON-NLS-1$
            error.contains((HOME + java.io.File.separator).replace("\\", "\\\\") + "secret.txt")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains(com.ditrix.edt.mcp.server.utils.LocationScrubber.HOME));
        assertTrue("the caller's own path is kept: " + error, //$NON-NLS-1$
            error.contains(target + java.io.File.separator + "a.xml")); //$NON-NLS-1$
        assertEquals("the history records the answer as it was sent", response, spy.responses.get(0)); //$NON-NLS-1$
    }

    @Test
    public void testASuccessfulAnswerIsTheToolsDataAndIsKept()
    {
        String payload = new com.google.gson.Gson().toJson(Map.of("success", true, "folder", HOME)); //$NON-NLS-1$ //$NON-NLS-2$
        registry.register(new FailingTool("ok_path_tool", payload, null)); //$NON-NLS-1$

        String response = handler.processRequest(TestFrames.call("1", "ok_path_tool")); //$NON-NLS-1$ //$NON-NLS-2$

        String text = allText(parseResponse(response).get("result")); //$NON-NLS-1$
        assertTrue(text, text.contains(HOME));
        assertFalse(text, text.contains(com.ditrix.edt.mcp.server.utils.LocationScrubber.HOME));
    }

    @Test
    public void testAnExecutionFailureDoesNotShowTheHome()
    {
        registry.register(new FailingTool("throwing_tool", null, //$NON-NLS-1$
            new IllegalStateException("Broken file " + HOME + java.io.File.separator + "x.bin"))); //$NON-NLS-1$ //$NON-NLS-2$

        String response = handler.processRequest(TestFrames.call("1", "throwing_tool")); //$NON-NLS-1$ //$NON-NLS-2$

        String message = parseResponse(response).getAsJsonObject("error").get("message").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(message, message.contains("Broken file")); //$NON-NLS-1$
        assertFalse(message, message.contains(HOME + java.io.File.separator + "x.bin")); //$NON-NLS-1$
    }

    @Test
    public void testAnOperandQuotedAloneFromACallersCommandIsKept()
    {
        String operand = HOME + "/outside"; //$NON-NLS-1$
        // As the git tool does: the operand it parsed out of the one command argument is kept whole.
        registry.register(new FailingTool("operand_tool", ToolResult.error("'" + operand //$NON-NLS-1$ //$NON-NLS-2$
            + "' points outside the repository; " + HOME + "/other is not the caller's.").toJson(), null, //$NON-NLS-1$ //$NON-NLS-2$
            List.of("diff", operand))); //$NON-NLS-1$

        String response = handler.processRequest(callWithTarget("operand_tool", "diff " + operand)); //$NON-NLS-1$ //$NON-NLS-2$

        String error = allText(parseResponse(response).get("result")); //$NON-NLS-1$
        assertTrue("an operand of the caller's own command is kept: " + error, error.contains("'" + operand + "'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(error, error.contains(HOME + "/other")); //$NON-NLS-1$
    }

    @Test
    public void testOnlyTheErrorMessageOfAnErrorAnswerIsScrubbed()
    {
        String payload = ToolResult.error("Failed in " + HOME + "/a.txt") //$NON-NLS-1$ //$NON-NLS-2$
            .put("output", "+ line naming " + HOME + "/a.txt").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        registry.register(new FailingTool("data_error_tool", payload, null)); //$NON-NLS-1$

        String response = handler.processRequest(TestFrames.call("1", "data_error_tool")); //$NON-NLS-1$ //$NON-NLS-2$

        String text = allText(parseResponse(response).get("result")); //$NON-NLS-1$
        assertTrue("the tool's own data stays as it is: " + text, text.contains("+ line naming " + HOME + "/a.txt")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains("Failed in " + com.ditrix.edt.mcp.server.utils.LocationScrubber.HOME + "/a.txt")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAnErrorMessageIsScrubbedAsDecodedJson()
    {
        // A serializer with HTML escaping writes the apostrophe of this folder as \u0027.
        String folder = "C:\\Users\\O'Brien"; //$NON-NLS-1$
        var scrubber = new com.ditrix.edt.mcp.server.utils.LocationScrubber(List.of(
            com.ditrix.edt.mcp.server.utils.LocationScrubber.Root.of(folder, "{user home}"))); //$NON-NLS-1$
        String payload = new com.google.gson.Gson().toJson(Map.of("success", false, //$NON-NLS-1$
            "error", "Cannot open " + folder + "\\ws\\x.cf")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(payload, payload.contains("\\u0027")); //$NON-NLS-1$

        String scrubbed = ToolInvocation.withoutPrivateLocations(payload, scrubber::scrub);

        String error = JsonParser.parseString(scrubbed).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertEquals("Cannot open {user home}\\ws\\x.cf", error); //$NON-NLS-1$
    }

    @Test
    public void testAJobFailureKeepsTheValuesOfTheCallThatStartedIt()
    {
        String target = HOME + java.io.File.separator + "chosen"; //$NON-NLS-1$
        registry.register(new JobTool());

        String response = handler.processRequest(callWithTarget("job_tool", target)); //$NON-NLS-1$

        String text = allText(parseResponse(response).get("result")); //$NON-NLS-1$
        assertTrue("the caller's own location stays: " + text, text.contains("bad " + target + ";")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(text, text.contains(HOME + java.io.File.separator + "other")); //$NON-NLS-1$
    }

    /** Starts a job that fails naming its target and another folder, and reports the failure as data. */
    private static final class JobTool implements IMcpTool
    {
        @Override
        public String getName() { return "job_tool"; } //$NON-NLS-1$

        @Override
        public String getDescription() { return "stub job tool"; } //$NON-NLS-1$

        @Override
        public String getInputSchema()
        {
            return JsonSchemaBuilder.object().stringProperty("target", "A folder.").build(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public ResponseType getResponseType() { return ResponseType.JSON; }

        @Override
        public String execute(Map<String, String> params)
        {
            var jobs = com.ditrix.edt.mcp.server.utils.BackgroundJobs.shared();
            String id = jobs.start("job_tool", 10_000, "start", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                throw new IllegalStateException("bad " + params.get("target") + "; and " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + HOME + java.io.File.separator + "other"); //$NON-NLS-1$
            }).getId();
            var done = com.ditrix.edt.mcp.server.utils.BackgroundJobPolling.await(jobs, id, 10);
            // A success answer: the dispatch scrub leaves it alone, so only the job's own scrub acts.
            return ToolResult.success().put("failure", String.valueOf(done.getErrorMessage())).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** Every string of a JSON answer, decoded, one per line. */
    private static String allText(JsonElement element)
    {
        StringBuilder out = new StringBuilder();
        if (element == null || element.isJsonNull())
        {
            return ""; //$NON-NLS-1$
        }
        if (element.isJsonPrimitive())
        {
            return element.getAsString() + "\n"; //$NON-NLS-1$
        }
        if (element.isJsonArray())
        {
            element.getAsJsonArray().forEach(e -> out.append(allText(e)));
        }
        else
        {
            element.getAsJsonObject().entrySet().forEach(e -> out.append(allText(e.getValue())));
        }
        return out.toString();
    }

    private static String callWithTarget(String tool, String target)
    {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("target", target); //$NON-NLS-1$
        JsonObject params = new JsonObject();
        params.addProperty("name", tool); //$NON-NLS-1$
        params.add("arguments", arguments); //$NON-NLS-1$
        return TestFrames.request("1", "tools/call", params.toString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Answers with a fixed payload, or throws. */
    private static final class FailingTool implements IMcpTool
    {
        private final String name;
        private final String payload;
        private final RuntimeException failure;
        private final List<String> operands;

        FailingTool(String name, String payload, RuntimeException failure)
        {
            this(name, payload, failure, List.of());
        }

        FailingTool(String name, String payload, RuntimeException failure, List<String> operands)
        {
            this.name = name;
            this.payload = payload;
            this.failure = failure;
            this.operands = operands;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return "stub tool"; } //$NON-NLS-1$

        @Override
        public String getInputSchema()
        {
            return JsonSchemaBuilder.object().stringProperty("target", "A folder.").build(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        public ResponseType getResponseType() { return ResponseType.JSON; }

        @Override
        public String execute(Map<String, String> params)
        {
            com.ditrix.edt.mcp.server.utils.LocationScrubber.keepAsCaller(operands);
            if (failure != null)
            {
                throw failure;
            }
            return payload;
        }
    }

    // === Request/response history recorder at the choke point (#254) ===

    @Test
    public void testRecordingProducesByteIdenticalOutput()
    {
        // NO-REGRESSION: recording ON must produce byte-for-byte the same wire output
        // as with the recorder disabled. The recorder runs in a finally and only
        // reads, so a capturing handler and a no-op handler must agree on every kind.
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));
        RecordingSpyHandler recording = new RecordingSpyHandler();
        SilentHandler silent = new SilentHandler();

        String[] requests = {
            TestFrames.request("1", "initialize"),
            TestFrames.request("2", "tools/list"),
            TestFrames.call("3", "ok_tool"),
            TestFrames.initialized(),
            TestFrames.request("5", "ping"),
            TestFrames.request("6", "unknown/method"),
            "not valid json {{{"
        };
        for (String req : requests)
        {
            assertEquals("recording on must not change the wire output",
                silent.processRequest(req), recording.processRequest(req));
        }
    }

    @Test
    public void testEachMessageKindRecordedExactlyOnce()
    {
        // Every MCP message kind flowing through the single choke point must be
        // recorded exactly once, carrying its method (and tool name for tools/call).
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));
        RecordingSpyHandler spy = new RecordingSpyHandler();

        spy.processRequest(TestFrames.request("1", "initialize"));
        assertEquals("initialize must record exactly once", 1, spy.recordCount());
        assertEquals("initialize", spy.methods.get(0));
        assertNull("a non-tools/call has no tool name", spy.toolNames.get(0));

        spy.processRequest(TestFrames.request("2", "tools/list"));
        assertEquals(2, spy.recordCount());
        assertEquals("tools/list", spy.methods.get(1));

        String toolResponse = spy.processRequest(TestFrames.call("3", "ok_tool"));
        assertEquals(3, spy.recordCount());
        assertEquals("tools/call", spy.methods.get(2));
        assertEquals("a tools/call must record its tool name", "ok_tool", spy.toolNames.get(2));
        assertEquals("the recorded response must be dispatch's exact string",
            toolResponse, spy.responses.get(2));

        spy.processRequest(TestFrames.initialized());
        assertEquals("a notification must record exactly once", 4, spy.recordCount());
        assertEquals("notifications/initialized", spy.methods.get(3));

        spy.processRequest(TestFrames.request("5", "ping"));
        assertEquals(5, spy.recordCount());
        assertEquals("ping", spy.methods.get(4));

        spy.processRequest(TestFrames.request("6", "unknown/method"));
        assertEquals("an error response must still record exactly once", 6, spy.recordCount());
        assertEquals("unknown/method", spy.methods.get(5));

        spy.processRequest("not valid json {{{");
        assertEquals("an unparseable request must record exactly once", 7, spy.recordCount());
        assertNull("an unparseable request records a null method", spy.methods.get(6));
        assertNull("an unparseable request records a null tool name", spy.toolNames.get(6));
    }

    @Test
    public void testNullNotificationRecordedAsOk()
    {
        // A notification (notifications/initialized) is answered with 202 and no body,
        // so dispatch returns null. It must still be recorded exactly once, with a
        // null response body — a normal successful exchange, neither skipped nor an
        // error — so the recorder classifies it as ok.
        RecordingSpyHandler spy = new RecordingSpyHandler();

        String response = spy.processRequest(TestFrames.initialized());

        assertNull("a notification must still return null (202 Accepted)", response);
        assertEquals("the notification must be recorded exactly once", 1, spy.recordCount());
        assertNull("a notification records a null response body", spy.responses.get(0));
        assertEquals("notifications/initialized", spy.methods.get(0));
        assertNull("a notification has no tool name", spy.toolNames.get(0));
    }

    @Test
    public void testRecorderFailureDoesNotBreakCall()
    {
        // A recorder that throws must NEVER break the wire path: the call still
        // returns dispatch's exact response and the exception is swallowed at the
        // choke point.
        registry.register(new StubJsonTool("ok_tool", "{\"value\":7}"));
        RecordingSpyHandler spy = new RecordingSpyHandler();
        spy.throwOnRecord = true;

        String initResponse = spy.processRequest(TestFrames.request("1", "initialize"));
        assertNotNull("a throwing recorder must not suppress the response", initResponse);
        assertNotNull("initialize must still succeed", parseResponse(initResponse).get("result"));

        String toolResponse = spy.processRequest(TestFrames.call("2", "ok_tool"));
        JsonObject result = parseResponse(toolResponse).getAsJsonObject("result");
        assertEquals("the tool result must be intact despite a throwing recorder", 7,
            result.getAsJsonObject("structuredContent").get("value").getAsInt());

        // The throwing recorder was actually exercised for each call (guard swallowed it).
        assertEquals("the recorder must have been invoked for each call", 2, spy.recordCount());
    }

    // === Helpers ===

    private JsonObject parseResponse(String response)
    {
        return JsonParser.parseString(response).getAsJsonObject();
    }

    /**
     * Minimal IMcpTool stub for testing.
     */
    private static class StubTool implements IMcpTool
    {
        private final String name;
        private final String description;
        private final String inputSchema;

        StubTool(String name, String description, String inputSchema)
        {
            this.name = name;
            this.description = description;
            this.inputSchema = inputSchema;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return description; }

        @Override
        public String getInputSchema() { return inputSchema; }

        @Override
        public String execute(Map<String, String> params) { return "{}"; }
    }

    /** IMcpTool stub that keeps the parameter map it was handed, so the map itself can be asserted. */
    private static class RecordingTool implements IMcpTool
    {
        private final String name;
        private Map<String, String> params;

        RecordingTool(String name)
        {
            this.name = name;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return "records the params it receives"; }

        @Override
        public String getInputSchema() { return "{\"type\":\"object\"}"; }

        @Override
        public String execute(Map<String, String> params)
        {
            this.params = params;
            return "{}";
        }
    }

    /**
     * IMcpTool stub with a JSON response type returning a fixed payload, used to
     * exercise the isError flagging on the tools/call JSON path.
     */
    private static class StubJsonTool implements IMcpTool
    {
        private final String name;
        private final String payload;

        StubJsonTool(String name, String payload)
        {
            this.name = name;
            this.payload = payload;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return "stub json tool"; }

        @Override
        public String getInputSchema() { return "{\"type\":\"object\"}"; }

        @Override
        public ResponseType getResponseType() { return ResponseType.JSON; }

        @Override
        public String execute(Map<String, String> params) { return payload; }
    }

    /**
     * A JSON stub that also DECLARES an {@code outputSchema}, like every real JSON tool does
     * (enforced by {@code BuiltInToolOutputSchemaTest}). Needed to assert the tools/list
     * &lt;-&gt; tools/call agreement of #574: the schema may be advertised only when the call
     * that follows will actually carry {@code structuredContent}.
     */
    private static class StubSchemaJsonTool implements IMcpTool
    {
        private final String name;
        private final String payload;

        StubSchemaJsonTool(String name, String payload)
        {
            this.name = name;
            this.payload = payload;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return "stub json tool with an output schema"; }

        @Override
        public String getInputSchema() { return "{\"type\":\"object\"}"; }

        @Override
        public String getOutputSchema()
        {
            return "{\"type\":\"object\",\"properties\":{\"value\":{\"type\":\"integer\"}}}";
        }

        @Override
        public ResponseType getResponseType() { return ResponseType.JSON; }

        @Override
        public String execute(Map<String, String> params) { return payload; }
    }

    /**
     * IMcpTool stub with a configurable response type returning a fixed payload,
     * used to exercise the isJsonErrorPayload diversion on the MARKDOWN/TEXT paths.
     */
    private static class StubTypedTool implements IMcpTool
    {
        private final String name;
        private final String payload;
        private final ResponseType responseType;

        StubTypedTool(String name, String payload, ResponseType responseType)
        {
            this.name = name;
            this.payload = payload;
            this.responseType = responseType;
        }

        @Override
        public String getName() { return name; }

        @Override
        public String getDescription() { return "stub typed tool"; }

        @Override
        public String getInputSchema() { return "{\"type\":\"object\"}"; }

        @Override
        public ResponseType getResponseType() { return responseType; }

        @Override
        public String execute(Map<String, String> params) { return payload; }
    }

    /**
     * A {@link McpProtocolHandler} that captures every {@code recordToHistory} call
     * (instead of delegating to the live history singleton), so the recorder hook at
     * the choke point can be asserted without a running EDT/OSGi runtime. Optionally
     * throws from the seam to prove the guard in {@code processRequest} swallows a
     * recorder failure without altering the returned response.
     */
    private static class RecordingSpyHandler extends McpProtocolHandler
    {
        final List<String> methods = new ArrayList<>();
        final List<String> toolNames = new ArrayList<>();
        final List<String> requests = new ArrayList<>();
        final List<String> responses = new ArrayList<>();
        final List<Long> durations = new ArrayList<>();
        boolean throwOnRecord;

        @Override
        void recordToHistory(String method, String toolName, String requestJson, String responseJson,
            long durationMs)
        {
            methods.add(method);
            toolNames.add(toolName);
            requests.add(requestJson);
            responses.add(responseJson);
            durations.add(durationMs);
            if (throwOnRecord)
            {
                throw new IllegalStateException("recorder failure (test)");
            }
        }

        int recordCount()
        {
            return methods.size();
        }
    }

    /**
     * A handler that reports what the recorder was told, and whose parse is deliberately slow:
     * the parse of a multi-megabyte tool call is real work, and the point of these two tests is
     * that it lands INSIDE the duration the history reports, whichever overload was called.
     */
    private static class DurationCapturingHandler extends McpProtocolHandler
    {
        static final long PARSE_MILLIS = 60L;

        long recordedDurationMs = -1L;

        @Override
        public JsonRpcRequest parse(String requestBody)
        {
            try
            {
                Thread.sleep(PARSE_MILLIS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return super.parse(requestBody);
        }

        @Override
        void recordToHistory(String method, String toolName, String requestJson, String responseJson,
            long durationMs)
        {
            recordedDurationMs = durationMs;
        }
    }

    /**
     * A {@link McpProtocolHandler} whose recorder seam is a no-op, used as the
     * recording-disabled baseline to prove recording does not change the wire output.
     */
    private static class SilentHandler extends McpProtocolHandler
    {
        @Override
        void recordToHistory(String method, String toolName, String requestJson, String responseJson,
            long durationMs)
        {
            // Intentionally no-op: the recording-off baseline for the byte-identical
            // output comparison.
        }
    }

    @Test
    public void unknownArgumentsAreRefusedForAToolThatIsNotReadOnly()
    {
        // #1137: an argument the schema does not declare used to reach the tool and be dropped by its reader.
        var received = new java.util.concurrent.atomic.AtomicReference<Map<String, String>>();
        registry.register(probe("argument_probe", received));
        String response = handler.processRequest(TestFrames.call("1", "argument_probe",
            "{\"autoSortTopObjects\":false,\"unknownFutureArgument\":1}"));
        assertNull(response, received.get());
        assertTrue(response, response.contains("Unknown arguments 'autoSortTopObjects', 'unknownFutureArgument'"));
        assertTrue(response, parseResponse(response).getAsJsonObject("result").get("isError").getAsBoolean());
    }

    @Test
    public void unknownArgumentsOfAReadOnlyToolAreNamedInItsAnswer()
    {
        var received = new java.util.concurrent.atomic.AtomicReference<Map<String, String>>();
        registry.register(probe("get_argument_probe", received));
        String response = handler.processRequest(TestFrames.call("1", "get_argument_probe",
            "{\"unknownFutureArgument\":1}"));
        assertNotNull(response, received.get());
        assertTrue(response, response.contains("accepted"));
        assertTrue(response, response.contains("Ignored argument 'unknownFutureArgument'"));
        assertFalse(response, parseResponse(response).has("error"));
    }

    private static IMcpTool probe(String name, java.util.concurrent.atomic.AtomicReference<Map<String, String>> received)
    {
        return new IMcpTool() {
            @Override public String getName() { return name; }
            @Override public String getDescription() { return "Argument compatibility probe"; }
            @Override public String getInputSchema() { return JsonSchemaBuilder.object().build(); }
            @Override public String execute(Map<String, String> params) {
                received.set(params); return "accepted";
            }
        };
    }
    @Test public void requestedWaitIsNotSlowness()
    {
        assertFalse(ToolCallLog.isWarnWorthy(45001, false, java.util.Map.of("waitSeconds", "45")));
        assertFalse(ToolCallLog.isWarnWorthy(45001, false, java.util.Map.of("waitSeconds", "45.0")));
        assertTrue(ToolCallLog.isWarnWorthy(50000, false, java.util.Map.of("waitSeconds", "45")));
        assertTrue(ToolCallLog.isWarnWorthy(45001, false, java.util.Map.of("waitSeconds", "45.5")));
        assertTrue(ToolCallLog.isWarnWorthy(45001, false, java.util.Map.of("waitSeconds", "5")));
        assertTrue(ToolCallLog.isWarnWorthy(45001, true, java.util.Map.of("waitSeconds", "45")));
        assertTrue(ToolCallLog.isWarnWorthy(45001, false, java.util.Map.of("waitSeconds", "-45")));
        assertTrue(ToolCallLog.isWarnWorthy(45001, false, java.util.Map.of("waitSeconds", "NaN")));
    }
}
