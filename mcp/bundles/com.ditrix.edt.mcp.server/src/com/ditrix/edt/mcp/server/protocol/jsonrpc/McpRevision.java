package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonObject;

/** Only an admitted HTTP request can opt into stateless processing. */
public final class McpRevision
{
    private McpRevision() {}

    public static final String VERSION = "2026-07-28";
    public static final String DISCOVER = "server/discover";
    public static final String NS = "io.modelcontextprotocol/";
    public static final String PROTOCOL = NS + "protocolVersion";
    public static final String CAPABILITIES = NS + "clientCapabilities";
    public static final String META = "_meta";

    public static List<String> supported()
    {
        List<String> versions = new ArrayList<>();
        versions.add(VERSION);
        versions.addAll(McpConstants.SUPPORTED_VERSIONS);
        return versions;
    }

    public static InitializeResult.ServerInfo identity()
    {
        return new InitializeResult.ServerInfo(McpConstants.SERVER_NAME, McpConstants.PLUGIN_VERSION, McpConstants.AUTHOR);
    }

    public static void complete(JsonObject result, String method)
    {
        result.addProperty("resultType", "complete");
        JsonObject meta = result.has(META) ? result.getAsJsonObject(META) : new JsonObject();
        meta.add(NS + "serverInfo", GsonProvider.get().toJsonTree(identity()));
        result.add(META, meta);
        if (DISCOVER.equals(method) || method.endsWith("/list") || McpConstants.METHOD_RESOURCES_READ.equals(method)
            || "skills/get".equals(method))
        {
            result.addProperty("ttlMs", 0);
            result.addProperty("cacheScope", "private");
        }
    }
}
