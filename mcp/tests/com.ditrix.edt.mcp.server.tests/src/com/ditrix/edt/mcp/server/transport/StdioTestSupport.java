package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.ipc.*;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.google.gson.*;

abstract class StdioTestSupport
{
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private int registries;
    @Before public void secureTemporaryDirectory() throws Exception
    { PrivatePaths.directory(temporary.getRoot().toPath()); }
    protected EndpointRegistry registry() throws Exception
    {
        int index = registries++;
        // Nested random JUnit names can exceed the real Unix-domain socket path limit.
        return new EndpointRegistry(PrivatePaths.directory(temporary.newFolder("r" + index).toPath()),
            temporary.newFolder("w" + index).toPath());
    }
    protected EndpointRegistry.Endpoint endpoint(EndpointRegistry registry, String generation, long pid)
    {
        return new EndpointRegistry.Endpoint(registry.workspace().toString(), generation, pid,
            ProcessHandle.current().info().startInstant().orElseThrow().toString(), "1.0.0", 1,
            registry.directory().resolve("socket").toString(), "private-secret");
    }

    protected static void awaitOutput(ByteArrayOutputStream output, String text) throws Exception
    {
        if (!com.ditrix.edt.mcp.server.Poller.sees(() -> output.toString(StandardCharsets.UTF_8).contains(text), 4000))
        { fail("Missing output: " + text + " in " + output.toString(StandardCharsets.UTF_8)); }
    }

    protected static void assertRefusal(ByteArrayOutputStream output, int id, String text) throws Exception
    {
        // A call that waits for EDT to be attached is answered when the attach ends, not when it is accepted.
        com.ditrix.edt.mcp.server.Poller.sees(() -> output.toString(StandardCharsets.UTF_8).contains("\"id\":" + id + ","), 4000);
        for (String frame : frames(output))
        {
            var response = JsonParser.parseString(frame).getAsJsonObject();
            if (!response.has("id") || response.get("id").getAsInt() != id) { continue; }
            var result = response.getAsJsonObject("result");
            assertTrue(result.get("isError").getAsBoolean());
            var payload = JsonParser.parseString(result.getAsJsonArray("content").get(0)
                .getAsJsonObject().get("text").getAsString()).getAsJsonObject();
            assertFalse(payload.get("success").getAsBoolean());
            assertEquals(text, payload.get("error").getAsString()); return;
        }
        fail("Missing response for " + id);
    }

    protected static JsonObject catalog()
    {
        return JsonParser.parseString("{\"versions\":[\"2025-11-25\"],\"initialize\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"tools\":{\"listChanged\":true}},\"serverInfo\":{\"name\":\"test\",\"version\":\"1\"}},\"tools\":{\"tools\":[{\"name\":\"read\",\"inputSchema\":{\"type\":\"object\"}}]}}").getAsJsonObject();
    }
    protected static String init(int id, boolean optOut)
    { return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"initialize\",\"params\":{\"capabilities\":{\"experimental\":{\"structuredContent\":" + !optOut + "}}}}"; }
    protected static String initialized() { return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"; }
    protected static String call(int id, String name) { return TestFrames.call(Integer.toString(id), name); }

    /** The catalog with its one tool renamed. */
    protected static JsonObject catalog(String toolName)
    {
        JsonObject catalog = catalog();
        catalog.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().addProperty("name", toolName);
        return catalog;
    }

    /** Every frame written to the output so far, in order. */
    protected static List<String> frames(ByteArrayOutputStream output)
    {
        List<String> frames = new ArrayList<>();
        var input = new ByteArrayInputStream(output.toByteArray());
        try
        {
            for (String frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) { frames.add(frame); }
        }
        catch (IOException e) { throw new UncheckedIOException(e); }
        return frames;
    }

    /** Whether a frame answers the request with this numeric id. */
    protected static boolean answers(String frame, int id)
    {
        var message = JsonParser.parseString(frame).getAsJsonObject();
        return message.has("id") && message.get("id").isJsonPrimitive() && message.get("id").getAsInt() == id;
    }

    /**
     * A tool for a test.
     *
     * @param name its name
     * @param inputSchema its input schema
     * @param type how its result is delivered
     * @param execute what it does with its arguments
     */
    protected static IMcpTool tool(String name, String inputSchema, IMcpTool.ResponseType type,
        Function<Map<String, String>, String> execute)
    {
        return new IMcpTool() {
            public String getName() { return name; }
            public String getDescription() { return "Test tool " + name; }
            public String getInputSchema() { return inputSchema; }
            public ResponseType getResponseType() { return type; }
            public String execute(Map<String, String> arguments) { return execute.apply(arguments); }
        };
    }
}
