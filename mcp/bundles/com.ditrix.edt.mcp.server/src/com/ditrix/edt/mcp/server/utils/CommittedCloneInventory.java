// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Immutable, detached facts captured once at commit; no later response can overwrite this inventory. */
public final class CommittedCloneInventory
{
    private static final String KEY_OBJECTS = "objects"; //$NON-NLS-1$
    private static final String KEY_RESOURCES = "resources";
    private static final String KEY_WARNING = "warning";
    private static final String VERIFIED = "verified";

    private final String fqn;
    private final List<String> fqns;
    private final String objects;
    private final String resources;
    private final String warning;

    private CommittedCloneInventory(JsonObject committed)
    {
        fqn = committed.has("fqn") ? committed.get("fqn").getAsString() : null;
        fqns = fqn != null ? List.of(fqn) : setFqns(committed);
        objects = fqn == null ? GsonProvider.toJson(committed.getAsJsonArray(KEY_OBJECTS)) : null;
        resources = GsonProvider.toJson(committed.getAsJsonArray(KEY_RESOURCES));
        warning = committed.has(KEY_WARNING) ? committed.get(KEY_WARNING).getAsString() : null;
    }

    /** A set of top objects names them by model hash; a set of owned templates (no hashes) by its objects. */
    private static List<String> setFqns(JsonObject committed)
    {
        if (committed.has("cloneModelHashes"))
        {
            return List.copyOf(committed.getAsJsonObject("cloneModelHashes").keySet());
        }
        List<String> names = new ArrayList<>();
        committed.getAsJsonArray(KEY_OBJECTS).forEach(entry -> names.add(entry.getAsJsonObject().get("fqn").getAsString()));
        return List.copyOf(names);
    }

    public static CommittedCloneInventory capture(String committed)
    {
        return new CommittedCloneInventory(JsonParser.parseString(committed).getAsJsonObject());
    }

    /** The only post-commit result builder; errors always retain the original, complete expected-file manifest. */
    public String result(String answered)
    {
        JsonObject result = parseAnswered(answered);
        boolean error = !result.get(ToolResult.KEY_SUCCESS).getAsBoolean();
        result.remove("manifestPending");
        if (fqn != null)
        {
            result.addProperty("fqn", fqn);
        }
        else if (error)
        {
            JsonArray names = new JsonArray();
            fqns.forEach(names::add);
            result.add("fqns", names);
        }
        else
        {
            result.add(KEY_OBJECTS, JsonParser.parseString(objects));
        }
        JsonArray manifest = JsonParser.parseString(resources).getAsJsonArray();
        if (!error && result.has(KEY_RESOURCES) && result.get(KEY_RESOURCES).isJsonArray())
        {
            // Keep verification observations without allowing a callback to drop or replace expected files.
            markVerified(manifest, verifiedFiles(result.getAsJsonArray(KEY_RESOURCES)));
        }
        result.add(KEY_RESOURCES, manifest);
        if (error)
        {
            addCommittedError(result);
        }
        return GsonProvider.toJson(result);
    }

    /** The answered result, or an error result when it is unreadable or has no boolean status. */
    private static JsonObject parseAnswered(String answered)
    {
        JsonObject result;
        try
        {
            result = JsonParser.parseString(answered).getAsJsonObject();
            if (!result.has(ToolResult.KEY_SUCCESS) || !result.get(ToolResult.KEY_SUCCESS).isJsonPrimitive()
                || !result.getAsJsonPrimitive(ToolResult.KEY_SUCCESS).isBoolean())
            {
                throw new IllegalArgumentException("Missing result status");
            }
        }
        catch (RuntimeException e)
        {
            result = JsonParser.parseString(ToolResult.error(
                "Clone committed but its result is unreadable. Inspect the inventory before recovery.").toJson())
                .getAsJsonObject();
        }
        return result;
    }

    /** The files that the answered resources report as verified. */
    private static Set<String> verifiedFiles(JsonArray observedResources)
    {
        Set<String> verifiedFiles = new HashSet<>();
        for (JsonElement observed : observedResources)
        {
            if (!observed.isJsonObject()) continue;
            JsonObject verified = observed.getAsJsonObject();
            if (verified.has("file") && verified.get("file").isJsonPrimitive() && verified.has(VERIFIED)
                && verified.get(VERIFIED).isJsonPrimitive() && verified.getAsJsonPrimitive(VERIFIED).isBoolean()
                && verified.get(VERIFIED).getAsBoolean())
            {
                verifiedFiles.add(verified.get("file").getAsString());
            }
        }
        return verifiedFiles;
    }

    /** Marks the expected files that were verified, dropping their pre-verification facts. */
    private static void markVerified(JsonArray manifest, Set<String> verifiedFiles)
    {
        for (JsonElement expected : manifest)
        {
            JsonObject resource = expected.getAsJsonObject();
            if (verifiedFiles.contains(resource.get("file").getAsString()))
            {
                resource.addProperty(VERIFIED, true);
                resource.remove("modelHash");
                resource.remove("rlsObject");
            }
        }
    }

    /** Turns an error result into the committed-but-unverified answer. */
    private void addCommittedError(JsonObject result)
    {
        result.remove("mutationOutcomeUnknown");
        result.addProperty("mutationCommitted", true);
        result.addProperty("persisted", false);
        if (warning != null) result.addProperty(KEY_WARNING, warning);
        String reason = result.has(McpKeys.ERROR) && result.get(McpKeys.ERROR).isJsonPrimitive()
            ? result.get(McpKeys.ERROR).getAsString() : "Clone verification did not complete.";
        result.addProperty(McpKeys.ERROR, reason
            + " The created objects and expected files are listed in fqn/fqns and resources; inspect them "
            + "with get_metadata_details before recovery."
            + (reason.contains("Do not repeat confirm") ? ""
                : " Do not repeat confirm; use resync_to_disk or delete_metadata on the verified clone FQNs."));
    }
}
