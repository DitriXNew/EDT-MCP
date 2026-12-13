/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** JSON replies from the HTTP server and health endpoints. */
public final class ServerResponses
{
    private ServerResponses()
    {
    }

    /** JSON key for the EDT version field. */
    private static final String KEY_EDT_VERSION = "edt_version"; //$NON-NLS-1$

    /** JSON key for the status field. */
    private static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /**
     * Whether a serialized JSON-RPC response reports failure.
     * <p>
     * JSON-RPC carries its errors in the body, so the transport cannot tell a completed call
     * from a refused one by status alone - it has to look. An unparseable or non-object body
     * is not a JSON-RPC response at all and answers {@code false}.
     *
     * @param response the serialized response (may be {@code null})
     * @return {@code true} when the response carries an {@code error} member
     */
    public static boolean isErrorResponse(String response)
    {
        if (response == null || response.isBlank())
        {
            return false;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(response);
            return parsed.isJsonObject() && parsed.getAsJsonObject().has("error"); //$NON-NLS-1$
        }
        catch (RuntimeException notJson)
        {
            return false;
        }
    }

    /**
     * Builds a simple JSON error response (non-JSON-RPC).
     *
     * @param message the error message
     * @return JSON error response string
     */
    public static String buildSimpleError(String message)
    {
        JsonObject response = new JsonObject();
        response.addProperty(McpKeys.ERROR, message != null ? message : McpConstants.UNKNOWN_ERROR);
        return GsonProvider.toJson(response);
    }

    /**
     * Builds a server info JSON response.
     *
     * @param name server name
     * @param version plugin version
     * @param edtVersion EDT version
     * @param protocolVersion MCP protocol version
     * @return JSON response string
     */
    public static String buildServerInfo(String name, String version, String edtVersion, String protocolVersion)
    {
        JsonObject response = new JsonObject();
        response.addProperty("name", name); //$NON-NLS-1$
        response.addProperty("version", version); //$NON-NLS-1$
        response.addProperty(KEY_EDT_VERSION, edtVersion);
        response.addProperty("protocol_version", protocolVersion); //$NON-NLS-1$
        response.addProperty(KEY_STATUS, "running"); //$NON-NLS-1$
        return GsonProvider.toJson(response);
    }

    /** Readiness {@code status}: server running and all core services present. */
    public static final String HEALTH_STATUS_OK = "ok"; //$NON-NLS-1$

    /** Readiness {@code status}: MCP server not yet running (startup race). */
    public static final String HEALTH_STATUS_STARTING = "starting"; //$NON-NLS-1$

    /** Readiness {@code status}: server running but a core service is missing. */
    public static final String HEALTH_STATUS_DEGRADED = "degraded"; //$NON-NLS-1$

    /**
     * Builds a legacy health check JSON response (no readiness probing).
     * Retained for back-compatibility; prefer the readiness-aware overload
     * {@link #buildHealthResponse(String, boolean, Map)}.
     *
     * @param edtVersion EDT version
     * @return JSON response string
     */
    public static String buildHealthResponse(String edtVersion)
    {
        JsonObject response = new JsonObject();
        response.addProperty(KEY_STATUS, HEALTH_STATUS_OK);
        response.addProperty("live", true); //$NON-NLS-1$
        response.addProperty(KEY_EDT_VERSION, edtVersion);
        return GsonProvider.toJson(response);
    }

    /**
     * Builds a readiness-aware health check JSON response.
     * <p>
     * The response is ADDITIVE and back-compatible: the top-level {@code status}
     * stays a string and {@code edt_version} is preserved, so monitors that check
     * for HTTP 200 + a {@code status} field keep working. New fields:
     * <ul>
     * <li>{@code live} — a cheap always-true liveness ping (the process answered),
     * present regardless of readiness so a simple liveness check still works;</li>
     * <li>{@code ready} — boolean readiness flag;</li>
     * <li>{@code missingServices} — the names of the unavailable core services
     * (empty when ready).</li>
     * </ul>
     * The {@code status} is {@link #HEALTH_STATUS_OK} only when {@code running}
     * is true AND every reference in {@code coreServices} is non-null; it is
     * {@link #HEALTH_STATUS_STARTING} when the server is not yet running, and
     * {@link #HEALTH_STATUS_DEGRADED} when the server runs but a core service
     * reference is null.
     * <p>
     * IMPORTANT: readiness is decided purely from the supplied {@code running}
     * flag and the non-null-ness of the {@code coreServices} references. This
     * method never reads/queries the EDT model and opens no transaction — a
     * health probe must stay cheap.
     *
     * @param edtVersion the EDT version string (may be null)
     * @param running whether the MCP server reports itself running
     * @param coreServices ordered map of core service name to its reference
     *            (a null value means the service is not yet available); may be null
     * @return JSON response string
     */
    public static String buildHealthResponse(String edtVersion, boolean running,
        Map<String, Object> coreServices)
    {
        List<String> missing = computeMissingServices(coreServices);
        boolean ready = running && missing.isEmpty();

        String status;
        if (ready)
        {
            status = HEALTH_STATUS_OK;
        }
        else if (!running)
        {
            status = HEALTH_STATUS_STARTING;
        }
        else
        {
            status = HEALTH_STATUS_DEGRADED;
        }

        JsonObject response = new JsonObject();
        response.addProperty(KEY_STATUS, status);
        // Always-true liveness ping: the process is up and answered this request.
        response.addProperty("live", true); //$NON-NLS-1$
        response.addProperty("ready", ready); //$NON-NLS-1$
        response.addProperty("running", running); //$NON-NLS-1$
        response.addProperty(KEY_EDT_VERSION, edtVersion);

        JsonArray missingArray = new JsonArray();
        for (String name : missing)
        {
            missingArray.add(name);
        }
        response.add("missingServices", missingArray); //$NON-NLS-1$

        return GsonProvider.toJson(response);
    }

    /**
     * Pure, side-effect-free readiness helper: returns the names of the core
     * services whose reference is {@code null} (i.e. not yet available), in the
     * iteration order of {@code coreServices}. An empty result means every core
     * service reference is present.
     * <p>
     * This is the testable core of the readiness decision (see
     * {@link #buildHealthResponse(String, boolean, Map)}); it only inspects
     * non-null-ness of the supplied references and never touches the EDT model.
     *
     * @param coreServices map of core service name to its reference (null value
     *            means missing); may be null or empty
     * @return the ordered list of missing service names (never null; empty when
     *         all present)
     */
    public static List<String> computeMissingServices(Map<String, Object> coreServices)
    {
        List<String> missing = new ArrayList<>();
        if (coreServices == null)
        {
            return missing;
        }
        for (Map.Entry<String, Object> entry : coreServices.entrySet())
        {
            if (entry.getValue() == null)
            {
                missing.add(entry.getKey());
            }
        }
        return missing;
    }
}
