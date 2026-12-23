/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;

public final class CloneResources
{
    private static final String MODELED = "modeled";

    private CloneResources() { }

    public static JsonArray resourceManifest(MetadataClonePlan plan, MdObject source, MdObject clone,
        IProjectFileSystemSupport fs)
    {
        return resourceManifest(plan, source, clone, fs, fs);
    }

    /** @param sourceFs the source project's filesystem; {@code fs} is the clone's (the same in one project) */
    public static JsonArray resourceManifest(MetadataClonePlan plan, MdObject source, MdObject clone,
        IProjectFileSystemSupport sourceFs, IProjectFileSystemSupport fs)
    {
        Map<String, EObject> originals = MetadataClonePlan.graph(source);
        Map<String, EObject> copies = MetadataClonePlan.graph(clone);
        Map<String, IFile> from = MetadataClonePlan.ownedResources(originals, sourceFs);
        Map<String, IFile> to = MetadataClonePlan.destinationResources(copies, fs);
        Map<String, JsonObject> files = new java.util.LinkedHashMap<>();
        IFile sourceFile = sourceFs.getFile(source);
        for (Map.Entry<String, IFile> entry : from.entrySet())
        {
            addCopied(plan, clone, sourceFile, to, files, entry);
        }
        JsonArray manifest = new JsonArray();
        files.values().forEach(manifest::add);
        for (EObject object : copies.values())
        {
            if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
            {
                addModelResource(manifest, object, fs);
            }
        }
        return manifest;
    }

    private static void addCopied(MetadataClonePlan plan, MdObject clone, IFile sourceFile, Map<String, IFile> to,
        Map<String, JsonObject> files, Map.Entry<String, IFile> entry)
    {
        IFile target = to.get(entry.getKey());
        if (target == null)
        {
            throw new IllegalStateException("Native copy omitted owned resource '" + entry.getKey()
                + "'. Inspect the clone before retrying.");
        }
        String relative = entry.getValue().getProjectRelativePath().makeRelativeTo(
            sourceFile.getParent().getProjectRelativePath()).toPortableString();
        MetadataClonePlan.Resource planned = plan.files.get(relative);
        if (planned == null)
        {
            throw new IllegalStateException("Source resource inventory changed. Inspect the clone before retrying.");
        }
        String path = target.getProjectRelativePath().toPortableString();
        JsonObject resource = files.computeIfAbsent(path, key -> new JsonObject());
        resource.addProperty("file", path);
        resource.addProperty("sourceHash", planned.hash());
        planned.content().put(resource);
        resource.addProperty("copied", true);
        if (entry.getKey().startsWith(MetadataClonePlan.PICTURE_CONTENT_KEY)
            || entry.getKey().endsWith("@picture"))
        {
            // EDT copies the blob stream and the exporter writes it unchanged, so the bytes are verified like
            // any copied file; only the scan for source-name references skips them.
            resource.addProperty("pictureContent", true);
        }
        boolean modeled = entry.getKey().endsWith("@model")
            || (resource.has(MODELED) && resource.get(MODELED).getAsBoolean());
        resource.addProperty(MODELED, modeled);
        if (entry.getValue().equals(sourceFile))
        {
            resource.addProperty("expectedRoot", true);
            resource.addProperty("uuid", clone.getUuid().toString());
            resource.addProperty("name", clone.getName());
        }
    }

    public static JsonObject addModelResource(JsonArray resources, EObject object, IProjectFileSystemSupport fs)
    {
        IFile file = fs.getFile(object);
        if (file == null)
        {
            throw new IllegalStateException("Cannot identify an exported model file; inspect the clone in EDT.");
        }
        String path = file.getProjectRelativePath().toPortableString();
        JsonObject resource = null;
        for (JsonElement element : resources)
        {
            if (path.equals(element.getAsJsonObject().get("file").getAsString()))
            {
                resource = element.getAsJsonObject();
                break;
            }
        }
        if (resource == null)
        {
            resource = new JsonObject();
            resource.addProperty("file", path);
            resources.add(resource);
        }
        if (!resource.has("contentKind")) MetadataCloneContent.classify(path, null).put(resource);
        resource.addProperty(MODELED, true);
        resource.addProperty("modelFqn", ((IBmObject)object).bmGetFqn());
        resource.addProperty("modelHash", ContentHash.of(MetadataClonePlan.postconditionFingerprint(object)));
        return resource;
    }

    public static void addTransfers(JsonArray resources, Configuration config, List<JsonObject> transfer,
        IProjectFileSystemSupport fs, String created)
    {
        for (JsonObject selected : transfer)
        {
            MdObject owner = com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.resolveAddress(
                MetadataScope.ofConfiguration(config), MetadataTypeUtils.normalizeFqn(
                    selected.get("owner").getAsString()), false);
            for (EObject object : MetadataClonePlan.graph(owner).values())
            {
                if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
                {
                    JsonObject resource = addModelResource(resources, object, fs);
                    if ("roleRights".equals(selected.get("kind").getAsString())
                        && object instanceof com._1c.g5.v8.dt.rights.model.RoleDescription)
                    {
                        resource.addProperty("rlsObject", created);
                    }
                }
            }
        }
    }
}
