/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpClient;

import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The ids of the proxy's own requests (the handshake, the workspace check) go out under a client's backend
 * session next to that client's calls: they must never be able to equal a client's numeric id.
 */
public class BackendInternalIdTest
{
    @Test
    public void theProxysOwnRequestIdsAreStringsWithThePerProcessPrefix()
    {
        Backend first = new Backend(1, HttpClient.newHttpClient(), 5, null);
        Backend second = new Backend(2, HttpClient.newHttpClient(), 5, null);
        JsonElement a = id(first);
        JsonElement b = id(first);
        JsonElement c = id(second);

        for (JsonElement id : new JsonElement[] { a, b, c })
        {
            assertTrue("a string, never a number a client could also send: " + id,
                id.isJsonPrimitive() && id.getAsJsonPrimitive().isString());
            assertTrue(id.getAsString(), id.getAsString().matches("edt-mcp-proxy-[0-9a-f]{8}-\\d+"));
        }
        assertNotEquals("each request has its own id", a, b);
        String prefix = a.getAsString().substring(0, a.getAsString().lastIndexOf('-'));
        assertEquals("one prefix per process", prefix, c.getAsString().substring(0, c.getAsString().lastIndexOf('-')));
    }

    private static JsonElement id(Backend backend)
    {
        JsonObject request = JsonParser.parseString(backend.buildJsonRpcRequest("ping", new JsonObject()))
            .getAsJsonObject();
        return request.get("id");
    }
}
