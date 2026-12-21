/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link GetServerStatusTool}.
 * <p>
 * The tool takes no parameters and reads its snapshot from the registry,
 * preferences and system properties. The headless surface is the static
 * contract plus the null-safe {@code execute()}: with no {@link
 * com.ditrix.edt.mcp.server.Activator} and no running server it must still
 * return a well-formed success JSON (degrading port/flags to defaults rather
 * than throwing), and it must never leak a secret. The live values (real port,
 * EDT version, auth flag) are covered by the E2E suite.
 */
public class GetServerStatusToolTest
{
    @Test public void reportsExplicitHostKind() {
        String previous = System.getProperty("eclipse.application");
        try {
            for (String application : new String[]{"org.eclipse.ui.ide.workbench", com.ditrix.edt.mcp.server.host.HostKind.APPLICATION_ID}) {
                System.setProperty("eclipse.application", application);
                JsonObject result = JsonParser.parseString(new GetServerStatusTool().execute(java.util.Map.of())).getAsJsonObject();
                assertEquals(application.equals(com.ditrix.edt.mcp.server.host.HostKind.APPLICATION_ID) ? "HEADLESS" : "WINDOWED", result.get("hostKind").getAsString());
            }
        }
        finally {
            if (previous == null) { System.clearProperty("eclipse.application"); } else { System.setProperty("eclipse.application", previous); }
        }
    }

    @Test public void reportsEachTransportAndNeverExposesIpcCredentials()
    {
        for (boolean http : new boolean[]{false, true})
        {
            for (boolean ipc : new boolean[]{false, true})
            {
                com.ditrix.edt.mcp.server.McpServer server = new com.ditrix.edt.mcp.server.McpServer() {
                    @Override public boolean isRunning() { return http; }
                    @Override public int getPort() { return 3210; }
                };
                String json = new GetServerStatusTool(() -> server, () -> ipc).execute(java.util.Map.of());
                JsonObject snapshot = JsonParser.parseString(json).getAsJsonObject();
                assertEquals(http || ipc, snapshot.get("running").getAsBoolean());
                assertEquals(http, snapshot.getAsJsonObject("transports").get("http").getAsBoolean());
                assertEquals(ipc, snapshot.getAsJsonObject("transports").get("ipc").getAsBoolean());
                assertEquals(3210, snapshot.get("port").getAsInt());
                assertEquals(java.util.Set.of("http", "ipc"), snapshot.getAsJsonObject("transports").keySet());
                assertFalse(json.contains("secret")); assertFalse(json.contains("socket"));
            }
        }
    }
    @Test
    public void testName()
    {
        assertEquals("get_server_status", new GetServerStatusTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetServerStatusTool.NAME, new GetServerStatusTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new GetServerStatusTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetServerStatusTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaIsEmptyObject()
    {
        String schema = new GetServerStatusTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("object")); //$NON-NLS-1$
        // No parameters: the tool reads nothing from params.
        assertFalse(schema.contains("\"properties\":{\"")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteHeadlessReturnsSuccessJson()
    {
        // Activator is null in the unit runtime: execute() must degrade
        // gracefully (defaults, no NPE) and still emit a success payload.
        String json = new GetServerStatusTool().execute(java.util.Collections.emptyMap());
        assertNotNull(json);
        assertTrue(json.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(json.contains("protocolVersion")); //$NON-NLS-1$
        assertTrue(json.contains("pluginVersion")); //$NON-NLS-1$
        assertTrue(json.contains("totalTools")); //$NON-NLS-1$
        assertTrue(json.contains("enabledTools")); //$NON-NLS-1$
        assertTrue(json.contains("plainTextMode")); //$NON-NLS-1$
        assertTrue(json.contains("checksFolderConfigured")); //$NON-NLS-1$
        assertTrue(json.contains("authEnabled")); //$NON-NLS-1$
        assertTrue(json.contains("formRenderFlags")); //$NON-NLS-1$
    }

    @Test
    public void testExecuteNeverLeaksChecksFolderPathOrToken()
    {
        // Only booleans are exposed for the secret/path-bearing prefs: the
        // raw preference KEYS (which would be present if the path/token were
        // serialized under their own keys) must not appear.
        String json = new GetServerStatusTool().execute(java.util.Collections.emptyMap());
        assertNotNull(json);
        assertFalse(json.contains("authToken")); //$NON-NLS-1$
        assertFalse(json.contains("checksFolder\"")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionNamesKeyDiagnostics()
    {
        // The description is the tool's self-advertised diagnostic vocabulary; pin the
        // form-render flags and the never-leaks contract it promises.
        assertTrue(new GetServerStatusTool().getGuide().contains("nativeFormBufferedLayoutRender")); //$NON-NLS-1$
        assertTrue(new GetServerStatusTool().getGuide().contains("nativeFormLayoutRender")); //$NON-NLS-1$
        assertTrue(new GetServerStatusTool().getGuide().toLowerCase().contains("plaintextmode")); //$NON-NLS-1$
    }

    @Test
    public void testOutputSchemaDeclaresAllFields()
    {
        String schema = new GetServerStatusTool().getOutputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"success\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"port\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"running\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"protocolVersion\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"pluginVersion\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"edtVersion\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"enabledTools\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"totalTools\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"plainTextMode\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"checksFolderConfigured\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"authEnabled\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"formRenderFlags\"")); //$NON-NLS-1$
    }

    @Test
    public void testOutputSchemaKeepsTransportsOptionalWithBothFlagsRequired()
    {
        JsonObject schema = JsonParser.parseString(new GetServerStatusTool().getOutputSchema()).getAsJsonObject();
        assertEquals(JsonParser.parseString("[\"success\"]"), schema.getAsJsonArray("required"));
        JsonObject transports = schema.getAsJsonObject("properties").getAsJsonObject("transports");
        assertEquals("object", transports.get("type").getAsString());
        assertEquals(JsonParser.parseString("[\"http\",\"ipc\"]"), transports.getAsJsonArray("required"));
    }

    @Test
    public void testExecuteIsWellFormedJsonObject()
    {
        // The snapshot is delivered as a JSON object; parse it to prove it is not a
        // truncated/plain string and that the documented numeric/object fields are present.
        String json = new GetServerStatusTool().execute(java.util.Collections.emptyMap());
        JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
        assertTrue("success must be true", obj.get("success").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("port must be a number", obj.get("port").getAsJsonPrimitive().isNumber()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("formRenderFlags must be an object", //$NON-NLS-1$
            obj.get("formRenderFlags").isJsonObject()); //$NON-NLS-1$
    }

    @Test
    public void testHeadlessPortAndRunningDegradeToDefaults()
    {
        // With no live McpServer the status still serialises: a numeric port field
        // and running=false (the server is not up in the headless test runtime).
        String json = new GetServerStatusTool().execute(java.util.Collections.emptyMap());
        JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
        assertTrue("port must be a non-negative int", obj.get("port").getAsInt() >= 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("no live server => running must be false", obj.get("running").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRunningJobsListSearchInCodeJobs() throws Exception
    {
        java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
        var searches = com.ditrix.edt.mcp.server.utils.SearchInCodeJobs.shared();
        var job = searches.start(com.ditrix.edt.mcp.server.utils.SearchInCodeJobs.TOOL, 60_000L, "scan", //$NON-NLS-1$
            progress -> {
                hold.await();
                return "x"; //$NON-NLS-1$
            });
        try
        {
            String json = new GetServerStatusTool().execute(java.util.Collections.emptyMap());
            assertTrue(json, json.contains(job.getId()));
            assertTrue(json, json.contains("search_in_code")); //$NON-NLS-1$
        }
        finally
        {
            hold.countDown();
            searches.await(job.getId(), 10_000L);
            searches.discard(job.getId());
        }
    }

    @Test
    public void testFormRenderFlagsContainEffectiveModesWithoutRequestedProperties()
    {
        String bufferedKey = "nativeFormBufferedLayoutRender"; //$NON-NLS-1$
        String nativeKey = "nativeFormLayoutRender"; //$NON-NLS-1$
        String savedBuffered = System.getProperty(bufferedKey);
        String savedNative = System.getProperty(nativeKey);
        try
        {
            System.clearProperty(bufferedKey);
            System.clearProperty(nativeKey);

            JsonObject flags = JsonParser
                .parseString(new GetServerStatusTool().execute(java.util.Collections.emptyMap()))
                .getAsJsonObject().getAsJsonObject("formRenderFlags"); //$NON-NLS-1$
            assertEffectiveState(flags, nativeKey);

            assertFalse("native requested must be absent when unset", //$NON-NLS-1$
                flags.getAsJsonObject(nativeKey).has("requested")); //$NON-NLS-1$
            if (NativeRenderModeProbe.hasRenderingPreferences())
            {
                assertFalse(flags.has(bufferedKey));
                assertFalse(flags.getAsJsonObject(nativeKey).get("overridden").getAsBoolean());
            }
            else
            {
                assertEffectiveState(flags, bufferedKey);
                assertFalse("buffered requested must be absent when unset", //$NON-NLS-1$
                    flags.getAsJsonObject(bufferedKey).has("requested"));
            }
        }
        finally
        {
            restoreProperty(bufferedKey, savedBuffered);
            restoreProperty(nativeKey, savedNative);
        }
    }

    @Test
    public void testFormRenderFlagsKeepRequestedPropertiesAsStrings()
    {
        String bufferedKey = "nativeFormBufferedLayoutRender"; //$NON-NLS-1$
        String nativeKey = "nativeFormLayoutRender"; //$NON-NLS-1$
        String savedBuffered = System.getProperty(bufferedKey);
        String savedNative = System.getProperty(nativeKey);
        try
        {
            System.setProperty(bufferedKey, "true"); //$NON-NLS-1$
            System.setProperty(nativeKey, "false"); //$NON-NLS-1$

            JsonObject flags = JsonParser
                .parseString(new GetServerStatusTool().execute(java.util.Collections.emptyMap()))
                .getAsJsonObject().getAsJsonObject("formRenderFlags"); //$NON-NLS-1$
            assertRequestedString(flags, nativeKey, "false"); //$NON-NLS-1$
            if (NativeRenderModeProbe.hasRenderingPreferences())
            {
                assertFalse(flags.has(bufferedKey));
                assertTrue(flags.getAsJsonObject(nativeKey).get("overridden").getAsBoolean());
                assertEquals("off", flags.getAsJsonObject(nativeKey).get("current").getAsString());
            }
            else
                assertRequestedString(flags, bufferedKey, "true"); //$NON-NLS-1$
        }
        finally
        {
            restoreProperty(bufferedKey, savedBuffered);
            restoreProperty(nativeKey, savedNative);
        }
    }

    @Test
    public void testFormRenderFlagsOmitRuntimeMutationMarker()
    {
        NativeRenderModeProbe.captureStartupModes();
        if (!NativeRenderModeProbe.hasRenderingPreferences())
            assertEquals(NativeRenderModeProbe.getStartupNativeRenderMode(),
                NativeRenderModeProbe.getNativeRenderMode());
        assertEquals(NativeRenderModeProbe.getStartupBufferedRenderMode(),
            NativeRenderModeProbe.getBufferedRenderMode());

        JsonObject flags = JsonParser
            .parseString(new GetServerStatusTool().execute(java.util.Collections.emptyMap()))
            .getAsJsonObject().getAsJsonObject("formRenderFlags"); //$NON-NLS-1$

        assertFalse("native mode has no runtime mutation marker", //$NON-NLS-1$
            flags.getAsJsonObject("nativeFormLayoutRender").has("forcedAtRuntime")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String key : flags.keySet())
            assertFalse(flags.getAsJsonObject(key).has("forcedAtRuntime"));
    }

    private static void assertEffectiveState(JsonObject flags, String key)
    {
        assertTrue(key + " must be present", flags.has(key)); //$NON-NLS-1$
        assertTrue(key + " must be an object", flags.get(key).isJsonObject()); //$NON-NLS-1$
        JsonObject state = flags.getAsJsonObject(key);
        assertTrue(key + " must contain atStartup", state.has("atStartup")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(key + " effective must be a string", //$NON-NLS-1$
            state.get("atStartup").getAsJsonPrimitive().isString()); //$NON-NLS-1$
        String effective = state.get("atStartup").getAsString(); //$NON-NLS-1$
        boolean valid = "on".equals(effective) || "off".equals(effective) //$NON-NLS-1$ //$NON-NLS-2$
            || "unknown".equals(effective); //$NON-NLS-1$
        assertTrue(key + " effective must be on, off, or unknown", valid); //$NON-NLS-1$
    }

    private static void assertRequestedString(JsonObject flags, String key, String expected)
    {
        JsonObject state = flags.getAsJsonObject(key);
        assertTrue(key + " must contain requested", state.has("requested")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(key + " requested must be a string", //$NON-NLS-1$
            state.get("requested").getAsJsonPrimitive().isString()); //$NON-NLS-1$
        assertEquals(expected, state.get("requested").getAsString()); //$NON-NLS-1$
    }

    private static void restoreProperty(String key, String saved)
    {
        if (saved == null)
        {
            System.clearProperty(key);
        }
        else
        {
            System.setProperty(key, saved);
        }
    }
}
