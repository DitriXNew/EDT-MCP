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

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;

public final class CloneSetPlan
{
    private CloneSetPlan() { }

    /** One object of the set, valid only inside the transaction that read it. */
    static final class Item
    {
        final MdObject source;
        final String sourceFqn;
        final String newName;
        final String newFqn;
        final Map<String, NativeMetadataClone.FilePlan> filePlans = new LinkedHashMap<>();
        MetadataClonePlan plan;

        Item(MdObject source, PrefixRename rename)
        {
            this.source = source;
            this.sourceFqn = source.eClass().getName() + "." + source.getName();
            this.newName = rename.name(source.getName());
            this.newFqn = source.eClass().getName() + "." + newName;
        }
    }

    /** Transaction-local state. Only detach() may pass its preview to a later phase. */
    public static final class Captured
    {
        final List<Item> items = new ArrayList<>();
        final StringBuilder fingerprint = new StringBuilder();
        final JsonArray objects = new JsonArray();
        final JsonArray moduleRewrites = new JsonArray();
        final JsonArray unmatched = new JsonArray();
        boolean unmatchedTruncated;
        int memberNames;
        int modelStrings;
        int moduleFiles;
        int moduleTokens;
        final Set<String> warnings = new LinkedHashSet<>();
        Configuration sourceConfig;
        MetadataCloneDestination destination;

        public int moduleFiles() { return moduleFiles; }
        public JsonArray moduleRewrites() { return moduleRewrites; }
        public JsonArray unmatched() { return unmatched; }

        Preview detach(String projectName, String targetName, PrefixRename rename)
        {
            return new Preview(fingerprint.toString(), items.stream().map(item -> item.sourceFqn).toList(),
                previewResult(this, projectName, targetName, rename).toJson(),
                warningOf(this, targetName, projectName, true));
        }

        private static ToolResult previewResult(Captured preview, String projectName, String targetName,
            PrefixRename rename)
        {
            JsonObject renames = new JsonObject();
            renames.addProperty("memberNames", preview.memberNames);
            renames.addProperty("modelStrings", preview.modelStrings);
            renames.addProperty("moduleFiles", preview.moduleFiles);
            renames.addProperty("moduleTokens", preview.moduleTokens);
            ToolResult result = ToolResult.success().put("action", "preview").put(McpKeys.PROJECT_NAME, projectName)
                .put(TARGET_PROJECT_NAME, targetName);
            if (rename.active())
            {
                result.put(FROM_PREFIX, rename.from()).put(TO_PREFIX, rename.to());
            }
            result.put("contentHash", ContentHash.of(preview.fingerprint.toString())).put("objects", preview.objects)
                .put("renames", renames).put("moduleRewrites", preview.moduleRewrites)
                .put("unmatchedPrefixedNames", preview.unmatched);
            if (preview.unmatchedTruncated)
            {
                result.put("unmatchedTruncated", true);
            }
            return result.put("warning", warningOf(preview, targetName, projectName, false));
        }

        private static String warningOf(Captured preview, String targetName, String projectName, boolean applied)
        {
            StringBuilder text = new StringBuilder("The set is written into project '").append(targetName)
                .append("' only; incoming relations of the sources stay in '").append(projectName)
                .append("' (find_references lists them). Every token starting with the prefix was rewritten in module "
                    + "text, strings, comments and model strings, also those naming objects outside the set: see "
                    + "unmatchedPrefixedNames. Not rewritten: synonyms and titles, .mxlx, .dcs, .html and binary files. ");
            text.append(applied ? "Do not retry this non-idempotent operation after a timeout or partial error; inspect "
                + "the returned objects in '" + targetName + "' first." : "No name is reserved by the preview.");
            for (String warning : preview.warnings)
            {
                text.append(' ').append(warning);
            }
            return text.toString();
        }
    }

    /** No model objects, resolvers or transactions can escape the preview boundary. */
    public record Preview(String fingerprint, List<String> sourceFqns, String result, String applyWarning)
    {
    }

    /** The projects, models and file systems of one call. */
    public record Setup(IProject source, IProject target,
        IBmModel sourceModel, IBmModel model, String sourceNamespace, String targetNamespace, boolean extension,
        String baseName, String baseNamespace, String sourceBaseNamespace, IProjectFileSystemSupport sourceFs,
        IProjectFileSystemSupport targetFs, ITopObjectFqnGenerator generator)
    {
    }

    public record Request(List<String> fqns, PrefixRename rename, boolean confirm, String expectedHash)
    {
    }
}
