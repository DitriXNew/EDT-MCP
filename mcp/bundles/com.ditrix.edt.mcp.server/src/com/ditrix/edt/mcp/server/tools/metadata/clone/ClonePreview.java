/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems.withoutTrailingPunctuation;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;

public final class ClonePreview
{
    private ClonePreview() { }

    public static ToolResult answer(MetadataClonePlan preview, String newName)
    {
        return ToolResult.success().put("sourceFqn", preview.sourceFqn)
            .put("supported", true)
            .put("namePolicy", newName == null ? "edtAutomatic" : "callerSupplied")
            .put("incomingRelations", preview.incoming).put("notCopied", preview.incoming)
            .put("referenceScanComplete", preview.referenceScanComplete).put("modelObjects", preview.modelObjects)
            .put("codeReferencePolicy", "preserveText").put("incomingReferencePolicy", "explicitSelection")
            .put("roleMembershipPolicy", "platformDefaultsExceptSelectedRows")
            .put("subsystemMembershipPolicy", "selectedOnly");
    }

    /** A kind refusal is final; any other preview failure may be a stale source worth a resync. */
    public static String previewError(String fqn, RuntimeException e)
    {
        MetadataClonePlan.Refusal refusal = MetadataClonePlan.Refusal.in(e);
        if (refusal instanceof MetadataCloneDestination.MissingReferences)
        {
            return ToolResult.error("Cannot clone '" + fqn + "': " + refusal.getMessage())
                .put("missingReferences", ((MetadataCloneDestination.MissingReferences)refusal).references).toJson();
        }
        if (refusal != null)
        {
            return ToolResult.error("Cannot clone '" + fqn + "': " + refusal.getMessage()).toJson();
        }
        return ToolResult.error("Cannot preview '" + fqn + "': " + withoutTrailingPunctuation(unwrapCauseMessage(e))
            + ". Save/refresh the source or use resync_to_disk, then preview again.").toJson();
    }

    public static String withKindWarnings(String warning, MetadataClonePlan preview)
    {
        return preview.kindWarnings.isEmpty() ? warning
            : warning + " " + String.join(" ", preview.kindWarnings);
    }

    public static JsonArray sourceResources(MetadataClonePlan preview)
    {
        JsonArray result = new JsonArray();
        preview.files.forEach((path, planned) -> {
            JsonObject file = new JsonObject();
            file.addProperty("file", preview.folder + "/" + path);
            file.addProperty("sourceHash", planned.hash());
            planned.content().put(file);
            result.add(file);
        });
        return result;
    }

    public static JsonArray sourceTextReferences(IProject project, MetadataClonePlan preview) throws Exception
    {
        JsonArray result = new JsonArray();
        for (Map.Entry<String, MetadataClonePlan.Resource> entry : preview.files.entrySet())
        {
            String path = preview.folder + "/" + entry.getKey();
            if (path.equals(preview.sourceFile) || entry.getValue().content() != MetadataCloneContent.TEXT)
            {
                continue;
            }
            try (InputStream input = project.getFile(path).getContents(true))
            {
                byte[] bytes = input.readAllBytes();
                if (!entry.getValue().hash().equals(MetadataClonePlan.bytesHash(bytes)))
                {
                    throw new IllegalStateException("Source file changed: '" + path + "'. Preview again.");
                }
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.indexOf('\0') < 0 && text.indexOf('\ufffd') < 0)
                {
                    result.addAll(MetadataClonePlan.textReferences(path, text, preview.sourceFqn));
                }
            }
        }
        return result;
    }

    public static JsonArray notCopied(JsonArray incoming, List<JsonObject> transfer)
    {
        JsonArray result = new JsonArray();
        for (JsonElement element : incoming)
        {
            JsonObject relation = element.getAsJsonObject();
            boolean selected = transfer.stream().anyMatch(item ->
                item.get("kind").getAsString().equals(relation.get("kind").getAsString())
                    && MetadataTypeUtils.normalizeFqn(item.get("owner").getAsString())
                        .equalsIgnoreCase(relation.get("owner").getAsString()));
            if (!selected)
            {
                result.add(element);
            }
        }
        return result;
    }

    public static String drift()
    {
        return ToolResult.error("expectedHash does not match the preview scope. Run clone_metadata_object without "
            + "confirm again, with the intended newName and transfer selection, then use its contentHash.").toJson();
    }
}
