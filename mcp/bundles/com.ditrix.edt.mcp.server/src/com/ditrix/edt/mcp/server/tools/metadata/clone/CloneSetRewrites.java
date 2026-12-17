/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Captured;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Item;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneNames;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;

public final class CloneSetRewrites
{
    private CloneSetRewrites() { }

    /** How many prefixed names that belong to no object of the set a preview lists. */
    private static final int MAX_UNMATCHED = 50;

    public static void checkElementNames(String sourceFqn, EObject root, PrefixRename rename)
    {
        com.ditrix.edt.mcp.server.utils.MetadataCloneNames.check(sourceFqn, root, rename);
    }

    /** Counts what the prefix swap changes and lists the files and prefixed names it touches. */
    static void planRewrites(Captured captured, Item item, Setup s, Set<String> knownNames,
        PrefixRename rename)
    {
        if (!rename.active())
        {
            return;
        }
        for (EObject node : MetadataClonePlan.graph(item.source).values())
        {
            if (MetadataCloneNames.renamedName(node, rename) != null)
            {
                captured.memberNames++;
            }
            for (EAttribute attribute : node.eClass().getEAllAttributes())
            {
                scanAttribute(captured, item, node, attribute, rename, knownNames);
            }
        }
        planFileRewrites(captured, item.plan, item.filePlans, s.source(), knownNames, rename);
    }

    private static void scanAttribute(Captured captured, Item item, EObject node, EAttribute attribute,
        PrefixRename rename, Set<String> knownNames)
    {
        if (attribute.isDerived() || attribute.isTransient() || !NativeMetadataClone.renamesStrings(attribute)
            || !node.eIsSet(attribute))
        {
            return;
        }
        Object value = node.eGet(attribute);
        List<?> values = value instanceof List<?> list ? list : java.util.Collections.singletonList(value);
        for (Object text : values)
        {
            if (!(text instanceof String string)) continue;
            List<PrefixRename.Occurrence> found = rename.scan(string);
            if (!found.isEmpty())
            {
                captured.modelStrings++;
                addUnmatched(captured, found, knownNames, item.sourceFqn + " " + attribute.getName(), 0);
            }
        }
    }

    /** Reads only planned text modules; the same classification reaches the native apply copier. */
    public static void planFileRewrites(Captured captured, MetadataClonePlan plan,
        Map<String, NativeMetadataClone.FilePlan> filePlans, IProject source, Set<String> knownNames,
        PrefixRename rename)
    {
        for (Map.Entry<String, MetadataClonePlan.Resource> file : plan.files.entrySet())
        {
            String path = plan.folder + "/" + file.getKey();
            MetadataClonePlan.Resource planned = file.getValue();
            filePlans.put(path, new NativeMetadataClone.FilePlan(planned, planned.hash()));
            if (planned.content() != MetadataCloneContent.TEXT
                || !file.getKey().toLowerCase(Locale.ROOT).endsWith(".bsl"))
            {
                continue;
            }
            byte[] bytes;
            try (InputStream input = source.getFile(path).getContents(true))
            {
                bytes = input.readAllBytes();
            }
            catch (Exception e)
            {
                throw new IllegalStateException("Cannot read '" + path + "'. Save and refresh the source, then "
                    + "preview again.", e);
            }
            if (!planned.hash().equals(MetadataClonePlan.bytesHash(bytes)))
            {
                throw new IllegalStateException("Source file changed: '" + path + "'. Preview again.");
            }
            // Every module is decoded strictly, also one without a prefixed token: apply rewrites each file and
            // refuses invalid UTF-8, which would leave the earlier files of the set behind.
            byte[] rewritten = rewriteStrictly(plan.sourceFqn, path, bytes, rename);
            String outputHash = MetadataClonePlan.bytesHash(rewritten);
            filePlans.put(path, new NativeMetadataClone.FilePlan(planned, outputHash));
            List<PrefixRename.Occurrence> found = rename.scan(new String(bytes, StandardCharsets.UTF_8));
            if (!found.isEmpty())
            {
                captured.moduleFiles++;
                captured.moduleTokens += found.size();
                JsonObject entry = new JsonObject();
                entry.addProperty("file", path);
                entry.addProperty("tokens", found.size());
                captured.moduleRewrites.add(entry);
                captured.fingerprint.append("rewrite:").append(path).append('=').append(outputHash).append('\n');
                addUnmatched(captured, found, knownNames, path, 1);
            }
        }
    }

    /** The rewritten bytes of a module; invalid UTF-8 is a refusal of the preview, not a failure of the apply. */
    public static byte[] rewriteStrictly(String sourceFqn, String path, byte[] bytes, PrefixRename rename)
    {
        try
        {
            return rename.rewriteUtf8(bytes);
        }
        catch (IllegalArgumentException e)
        {
            throw new MetadataClonePlan.Refusal(sourceFqn + ": the module '" + path + "' is not valid UTF-8 and "
                + "cannot be rewritten safely. Convert it to UTF-8 and preview again.");
        }
    }

    public static void addUnmatched(Captured captured, List<PrefixRename.Occurrence> found, Set<String> knownNames,
        String where, int lineBase)
    {
        for (PrefixRename.Occurrence occurrence : found)
        {
            if (knownNames.contains(occurrence.token()))
            {
                continue;
            }
            if (captured.unmatched.size() >= MAX_UNMATCHED)
            {
                captured.unmatchedTruncated = true;
                return;
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("name", occurrence.token());
            entry.addProperty("newName", occurrence.newToken());
            entry.addProperty("file", where);
            if (lineBase > 0)
            {
                entry.addProperty("line", occurrence.line());
            }
            captured.unmatched.add(entry);
        }
    }
}
