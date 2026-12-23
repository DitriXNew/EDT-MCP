package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpVersions;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Shared stateless admission and result fields. Also packaged in the standalone runtime. */
public final class McpRevision
{
    private McpRevision() {}

    public static final String VERSION = McpVersions.MODERN;
    public static final String DISCOVER = "server/discover";
    public static final String NS = McpVersions.NS;
    public static final String PROTOCOL = McpVersions.PROTOCOL;
    public static final String CAPABILITIES = McpVersions.CAPABILITIES;
    public static final String META = "_meta";

    public static List<String> supported()
    {
        List<String> versions = new ArrayList<>();
        versions.add(VERSION);
        versions.addAll(McpVersions.LEGACY);
        return versions;
    }

    /** The request's {@code params._meta}, keyed by name; empty when there is none. */
    public static Map<String, Object> metadata(JsonRpcRequest request)
    {
        if (request.getParams() == null || !(request.getParams().get(META) instanceof Map<?, ?> fields))
        {
            return Map.of();
        }
        Map<String, Object> named = new LinkedHashMap<>();
        fields.forEach((key, value) -> named.put(String.valueOf(key), value));
        return named;
    }

    /** Returns the refusal, or admits this message after any transport-specific mirror check. */
    public static String admit(JsonRpcRequest request, java.util.function.Predicate<String> matches, String mismatch)
    {
        var meta = metadata(request);
        Object id = request.idToken();
        if (!(meta.get(PROTOCOL) instanceof String version) || !(meta.get(CAPABILITIES) instanceof Map<?, ?>))
        {
            return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_PARAMS,
                "Set io.modelcontextprotocol/protocolVersion and io.modelcontextprotocol/clientCapabilities (object) in params._meta.");
        }
        if (!matches.test(version))
        {
            return JsonRpcResponse.errorEnvelope(id, -32020, mismatch);
        }
        if (!VERSION.equals(version))
        {
            JsonObject data = new JsonObject();
            data.add("supported", GsonProvider.get().toJsonTree(supported()));
            data.addProperty("requested", version);
            return JsonRpcResponse.errorEnvelope(id, -32022,
                "Unsupported protocol version. Retry with a supported version.", data);
        }
        if (request.hasIdMember() && (request.getId() == null
            || request.getId() instanceof Number number && !number.toString().matches("-?\\d+")))
        {
            return JsonRpcErrors.invalidRequest(id);
        }
        request.admitStateless();
        return null;
    }

    public static void completeStdio(JsonObject result, String method, JsonElement identity)
    {
        if (DISCOVER.equals(method))
        {
            result.getAsJsonObject("capabilities").getAsJsonObject("tools").addProperty("listChanged", false);
        }
        complete(result, method, identity);
    }

    public static void complete(JsonObject result, String method, JsonElement identity)
    {
        result.addProperty("resultType", "complete");
        JsonObject meta = result.has(META) ? result.getAsJsonObject(META) : new JsonObject();
        meta.add(NS + "serverInfo", identity);
        result.add(META, meta);
        if (DISCOVER.equals(method) || method.endsWith("/list") || McpConstants.METHOD_RESOURCES_READ.equals(method)
            || "skills/get".equals(method))
        {
            result.addProperty("ttlMs", 0);
            result.addProperty("cacheScope", "private");
        }
    }
}
