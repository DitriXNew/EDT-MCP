/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ToolPreferences;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.EditorNavigation.Opened;
import com.ditrix.edt.mcp.server.utils.EditorNavigation.Request;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class OpenEditorToolTest
{
    private static Map<String, String> module()
    {
        return new HashMap<>(Map.of("projectName", "Project", "fqn", "CommonModule.OK", "moduleType", "Module"));
    }

    private static void errorContains(String result, String... fragments)
    {
        JsonObject error = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, error.get("success").getAsBoolean());
        for (String fragment : fragments)
        {
            assertTrue(result, result.contains(fragment));
        }
    }

    private static Opened openedModule(Request request)
    {
        return new Opened("CommonModule.OK", "Module");
    }

    private static OpenEditorTool accepting()
    {
        return new OpenEditorTool(() -> true, OpenEditorToolTest::openedModule);
    }

    @Test
    public void contract()
    {
        OpenEditorTool tool = new OpenEditorTool();
        assertEquals("open_editor", tool.getName());
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType());
        assertNull(tool.getOutputSchema());
        assertTrue(tool.getDescription().contains("get_tool_guide('open_editor')"));
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals(5, properties.size());
        assertTrue(properties.has("fqn"));
        assertTrue(properties.has("moduleType"));
        assertFalse(properties.has("modulePath"));
        assertEquals("[\"projectName\",\"fqn\"]", schema.getAsJsonArray("required").toString());
        assertFalse(ToolPreferences.DEFAULT_ALLOW_UI_NAVIGATION);
        assertEquals(Boolean.FALSE, tool.getAnnotations().getDestructiveHint());
    }

    @Test
    public void disabledNeverCallsUi()
    {
        OpenEditorTool tool = new OpenEditorTool(() -> false, request -> { fail("Must not dispatch"); return null; });
        errorContains(tool.execute(module()), "disabled", "Allow UI navigation", "Preferences");
    }

    @Test
    public void productionConstructorIsOffByDefault()
    {
        errorContains(new OpenEditorTool().execute(module()), "disabled", "Allow UI navigation");
    }

    @Test
    public void missingProject()
    {
        errorContains(accepting().execute(Map.of("fqn", "Catalog.Products")), "projectName");
    }

    @Test
    public void missingFqn()
    {
        errorContains(accepting().execute(Map.of("projectName", "P")), "fqn is required", "CommonModule.Calc");
        errorContains(accepting().execute(Map.of("projectName", "P", "line", "2")), "fqn is required");
    }

    @Test
    public void retiredModulePathIsRefusedWithTheAddressAdvice()
    {
        errorContains(accepting().execute(Map.of("projectName", "P", "modulePath", "CommonModules/OK/Module.bsl")),
            "modulePath", "fqn", "moduleType");
    }

    @Test
    public void lineOrMethodAsksForTheModuleEditor()
    {
        AtomicReference<Request> received = new AtomicReference<>();
        OpenEditorTool tool = new OpenEditorTool(() -> true, request -> {
            received.set(request);
            return openedModule(request);
        });
        tool.execute(Map.of("projectName", "P", "fqn", "Catalog.Products", "line", "2"));
        assertTrue(received.get().moduleEditor());
        tool.execute(Map.of("projectName", "P", "fqn", "Catalog.Products", "methodName", "M"));
        assertTrue(received.get().moduleEditor());
        tool.execute(Map.of("projectName", "P", "fqn", "Catalog.Products"));
        assertFalse(received.get().moduleEditor());
    }

    @Test
    public void lineAndMethodAreExclusive()
    {
        Map<String, String> params = module();
        params.put("line", "2");
        params.put("methodName", "M");
        errorContains(accepting().execute(params), "mutually exclusive", "line", "methodName");
    }

    @Test
    public void invalidLines()
    {
        for (String value : new String[] {"0", "-1", "1.5", "wrong", "99999999999999"})
        {
            Map<String, String> params = module();
            params.put("line", value);
            errorContains(accepting().execute(params), value, "positive", "line");
        }
    }

    @Test
    public void blankMethodAndModuleType()
    {
        Map<String, String> params = module();
        params.put("methodName", " ");
        errorContains(accepting().execute(params), "methodName", "get_module_structure");
        params.remove("methodName");
        params.put("moduleType", " ");
        errorContains(accepting().execute(params), "moduleType is blank");
    }

    @Test
    public void moduleAndLineReachNavigatorAndAnswerTheAddress()
    {
        AtomicReference<Request> received = new AtomicReference<>();
        OpenEditorTool tool = new OpenEditorTool(() -> true, request -> {
            received.set(request);
            return new Opened("CommonModule.OK", "Module");
        });
        Map<String, String> params = module();
        params.put("fqn", "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.OK");
        params.put("line", "17");
        String result = tool.execute(params);
        assertTrue(result, result.contains("status: opened"));
        assertTrue(result, result.contains("fqn: CommonModule.OK\nmoduleType: Module\n"));
        assertFalse(result, result.contains(".bsl"));
        assertEquals(new Request("Project", "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.OK",
            "Module", 17, null), received.get());
    }

    @Test
    public void methodAndMetadataReachNavigator()
    {
        AtomicReference<Request> received = new AtomicReference<>();
        OpenEditorTool tool = new OpenEditorTool(() -> true, request -> {
            received.set(request);
            return request.moduleEditor() ? openedModule(request) : new Opened(request.fqn(), null);
        });
        Map<String, String> params = module();
        params.put("methodName", "Calculate");
        assertTrue(tool.execute(params).contains("status: opened"));
        assertEquals("Calculate", received.get().methodName());
        String metadata = tool.execute(Map.of("projectName", "P", "fqn", "Catalog.Products.Attribute.Price"));
        assertTrue(metadata, metadata.contains("status: opened"));
        assertTrue(metadata, metadata.contains("fqn: Catalog.Products.Attribute.Price"));
        assertFalse(metadata, metadata.contains("moduleType"));
        assertEquals("Catalog.Products.Attribute.Price", received.get().fqn());
        assertNull(received.get().moduleType());
    }

    @Test
    public void headlessAndTimeoutAreErrors()
    {
        OpenEditorTool headless = new OpenEditorTool(() -> true, request -> {
            throw new IllegalStateException("EDT UI is unavailable (headless). Start EDT with a workbench.");
        });
        errorContains(headless.execute(module()), "headless", "Start EDT");
        OpenEditorTool timeout = new OpenEditorTool(() -> true, request -> {
            throw new TimeoutException("UI timeout. Check EDT before retrying.");
        });
        errorContains(timeout.execute(module()), "timeout", "Check EDT");
    }

    @Test
    public void interruptionPreservesFlag()
    {
        try
        {
            OpenEditorTool tool = new OpenEditorTool(() -> true, request -> { throw new InterruptedException(); });
            errorContains(tool.execute(module()), "interrupted", "Check EDT");
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }
}
