/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.FROM_PREFIX;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.TARGET_PROJECT_NAME;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.TO_PREFIX;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Captured;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Item;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class CloneSetInventory
{
    private final Map<String, String> cloneHashes = new LinkedHashMap<>();
    private final JsonArray objects = new JsonArray();
    private final Set<String> exports = new LinkedHashSet<>();
    private final JsonArray resources = new JsonArray();

    String collect(IBmTransaction tx, CloneSetCopy copy, List<MdObject> clones, AtomicReference<List<String>> dirty,
        String projectName, String warning)
    {
        Setup s = copy.s();
        Captured current = copy.current();
        List<NativeMetadataClone> copiers = copy.copiers();
        PrefixRename rename = copy.rename();
        Configuration config = current.destination.configuration;
        for (int i = 0; i < current.items.size(); i++)
        {
            addMember(tx, s, current.items.get(i), clones.get(i), copiers.get(i));
        }
        exports.add(((IBmObject)config).bmGetFqn());
        dirty.set(new ArrayList<>(exports));
        CloneResources.addModelResource(resources, config, s.targetFs());
        ToolResult answer = ToolResult.success().put("action", "cloned")
            .put(McpKeys.PROJECT_NAME, projectName).put(TARGET_PROJECT_NAME, copy.targetName());
        if (rename.active())
        {
            answer.put(FROM_PREFIX, rename.from()).put(TO_PREFIX, rename.to());
        }
        JsonObject hashes = new JsonObject();
        cloneHashes.forEach(hashes::addProperty);
        return answer.put("objects", objects).put("cloneModelHashes", hashes)
            .put("configurationFile", s.targetFs().getFile(config).getProjectRelativePath().toPortableString())
            .put("resources", resources).put("persisted", false).put("warning", warning).toJson();
    }

    private void addMember(IBmTransaction tx, Setup s, Item item, MdObject clone, NativeMetadataClone copier)
    {
        exports.addAll(copier.attachedTopFqns());
        exports.add(item.newFqn);
        exports.addAll(MetadataClonePlan.collectTopFqns(MetadataClonePlan.graph(clone)));
        cloneHashes.put(item.newFqn, ContentHash.of(MetadataClonePlan.postconditionFingerprint(clone)));
        JsonObject entry = new JsonObject();
        entry.addProperty("sourceFqn", item.sourceFqn);
        entry.addProperty("fqn", item.newFqn);
        entry.addProperty("renamed", !item.newName.equals(item.source.getName()));
        objects.add(entry);
        for (JsonElement element : CloneResources.resourceManifest(item.plan, item.source, clone,
            s.sourceFs(), s.targetFs()))
        {
            JsonObject resource = element.getAsJsonObject();
            String rewritten = copier.rewrittenHashes().get(resource.get("file").getAsString());
            if (rewritten != null)
            {
                resource.addProperty("sourceHash", rewritten);
                resource.addProperty("rewritten", true);
            }
            addResource(resources, resource);
        }
        for (String attachedFqn : copier.attachedTopFqns())
        {
            CloneResources.addModelResource(resources, tx.getTopObjectByFqn(attachedFqn),
                s.targetFs());
        }
    }

    private static void addResource(JsonArray resources, JsonObject resource)
    {
        String file = resource.get("file").getAsString();
        for (JsonElement element : resources)
        {
            if (file.equals(element.getAsJsonObject().get("file").getAsString()))
            {
                return;
            }
        }
        resources.add(resource);
    }

}
