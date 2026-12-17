/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Captured;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PrefixRename;

public final class CloneSetProblems
{
    private static final String CHOOSE_ANOTHER_TO_PREFIX_OR = "Choose another toPrefix, or leave this object out of fqns.";
    private static final String CANNOT_CLONE_THE_SET = "Cannot clone the set: ";

    private CloneSetProblems() { }

    /** The refusal for references the destination lacks, with the source objects that would close the gap. */
    private static final class SetMissingReferences extends MetadataClonePlan.Refusal
    {
        private static final long serialVersionUID = 1L;

        final transient List<String> references;
        final transient List<String> addToSet;

        SetMissingReferences(String message, List<String> references, List<String> addToSet)
        {
            super(message);
            this.references = List.copyOf(references);
            this.addToSet = List.copyOf(addToSet);
        }
    }


    /** A failure of one member keeps its kind (refusal or plain) and names the member. */
    static RuntimeException memberFailure(String fqn, RuntimeException e)
    {
        MetadataClonePlan.Refusal refusal = MetadataClonePlan.Refusal.in(e);
        if (refusal != null)
        {
            return new MetadataClonePlan.Refusal(fqn + ": " + setAdvice(refusal.getMessage()));
        }
        if (e instanceof IllegalArgumentException)
        {
            return new IllegalArgumentException(fqn + ": " + setAdvice(e.getMessage()), e);
        }
        return e;
    }

    /** The shared clone refusals advise a newName, which this tool does not have: say what to change here. */
    public static String setAdvice(String message)
    {
        if (message == null)
        {
            return null;
        }
        return message.replace("Choose another newName.", CHOOSE_ANOTHER_TO_PREFIX_OR)
            .replace("Pass a newName that is unused there.", CHOOSE_ANOTHER_TO_PREFIX_OR)
            .replace("Pass a newName that is not a session parameter name.",
                CHOOSE_ANOTHER_TO_PREFIX_OR);
    }

    static MetadataClonePlan.Refusal missingRefusal(Captured captured, List<String> missing,
        PrefixRename rename, String message)
    {
        Set<String> addToSet = new TreeSet<>();
        for (String reference : missing)
        {
            String top = reference.contains("#") ? reference.substring(0, reference.indexOf('#')) : reference;
            String[] parts = top.split("\\.", 3);
            if (parts.length < 2 || !MetadataClonePlan.SUPPORTED.contains(parts[0]))
            {
                continue;
            }
            MdObject object = MetadataTypeUtils.findObject(captured.sourceConfig, parts[0], parts[1]);
            boolean wanted = object != null && (!rename.active() || !rename.name(object.getName())
                .equals(object.getName()));
            if (wanted && !com.ditrix.edt.mcp.server.utils.ExtensionServices.isAdopted(object))
            {
                addToSet.add(parts[0] + "." + object.getName());
            }
        }
        String text = message == null ? "references are missing in the destination" : message;
        if (!addToSet.isEmpty())
        {
            text += " Objects of the source that belong to the set: add " + String.join(", ", addToSet)
                + " to fqns, then preview again.";
        }
        return new SetMissingReferences(text, missing, new ArrayList<>(addToSet));
    }

    /** A kind or name refusal is final; any other preview failure may be a stale source worth a resync. */
    static String previewError(RuntimeException e)
    {
        MetadataClonePlan.Refusal refusal = MetadataClonePlan.Refusal.in(e);
        if (refusal instanceof SetMissingReferences missing)
        {
            return ToolResult.error(CANNOT_CLONE_THE_SET + missing.getMessage())
                .put("missingReferences", missing.references).put("addToSet", missing.addToSet).toJson();
        }
        if (refusal != null)
        {
            return ToolResult.error(CANNOT_CLONE_THE_SET + refusal.getMessage()).toJson();
        }
        if (e instanceof IllegalArgumentException)
        {
            return ToolResult.error(CANNOT_CLONE_THE_SET + e.getMessage()).toJson();
        }
        return ToolResult.error("Cannot preview the set: "
            + CloneProblems.withoutTrailingPunctuation(unwrapCauseMessage(e))
            + ". Save/refresh the source or use resync_to_disk, then preview again.").toJson();
    }

    static String drift()
    {
        return ToolResult.error("expectedHash does not match the preview scope. Run clone_metadata_set without "
            + "confirm again with the same arguments, then use its contentHash.").toJson();
    }
}
