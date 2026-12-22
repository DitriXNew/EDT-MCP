/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.ACTION_UPDATE;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.KEY_QUERY;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.TYPE_DATA_SET;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Expands exact fragment edits against one hash-checked query into an ordinary data set update. */
public final class DcsQueryEdits
{
    private static final String EDITS = "queryEdits";
    private static final String OLD = "oldText";
    private static final String NEW = "newText";

    private DcsQueryEdits() {}

    public static boolean requested(JsonObject body)
    {
        return body != null && body.has(EDITS);
    }

    public static String shapeRefusal(String action, String type, DcsAddress address, JsonObject body)
    {
        if (!requested(body)) return null;
        if (!ACTION_UPDATE.equals(action) || !TYPE_DATA_SET.equals(type)
            || !DcsSchemaPaths.isDataSetPath(address.segments()))
        {
            return "Use body.queryEdits only with action='update', type='dataSet' at an existing query "
                + "data set. Copy its '#/dataSets/<name>' or union member address from dcs action='get'.";
        }
        return body.has(KEY_QUERY) ? "Pass only one of body.queryEdits and body.query. Omit 'query' "
            + "to edit fragments or omit 'queryEdits' to replace the full query." : null;
    }

    /** Detached result of the read. No model object is needed while matching the edits. */
    public record Source(String text, String error)
    {
        public static Source refused(String error)
        {
            return new Source(null, error);
        }

        public String expand(DcsAddress address, JsonObject body)
        {
            return error != null ? error : DcsQueryEdits.expand(text, address, body);
        }
    }

    /** Resolve exactly the target the data set writer will update, inside the hash check's transaction. */
    public static Source read(DataCompositionSchema schema, DcsAddress address)
    {
        if (schema == null)
        {
            return Source.refused("body.queryEdits needs an existing query data set. Create it with 'query', "
                + "then run dcs action='get' and pass its hash as expectedHash.");
        }
        var target = DcsSchemaTargets.resolveDataSetTarget(schema, address.segments(), false);
        if (target.error != null) return Source.refused("Cannot apply body.queryEdits. " + target.error);
        if (!(target.dataSet instanceof DataCompositionSchemaDataSetQuery query))
        {
            return Source.refused("Cannot apply body.queryEdits to " + DcsSchemaLookup.dataSetKind(target.dataSet)
                + " data set '" + address + "'. Use dcs action='get' to select a query data set.");
        }
        // The writer keys the leaf by name. An index fallback must never turn into a new natural key.
        List<String> path = address.segments();
        if (!path.get(path.size() - 1).equals(query.getName()))
        {
            return Source.refused("For body.queryEdits use the data set name from dcs action='get' "
                + "in place of the index.");
        }
        String text = query.getQuery();
        return new Source(text == null ? "" : text, null);
    }

    private record Edit(String label, int start, int end, String replacement) {}

    private static String expand(String text, DcsAddress address, JsonObject body)
    {
        List<JsonObject> entries = DcsSchemaJson.objectArray(body, EDITS);
        if (entries == null || entries.isEmpty() || entries.size() > BslBlockEdits.MAX_EDITS)
        {
            return "Pass body.queryEdits as an array of 1 to " + BslBlockEdits.MAX_EDITS
                + " objects with oldText and newText.";
        }
        String original = lf(text);
        List<Edit> edits = new ArrayList<>();
        for (JsonObject entry : entries)
        {
            String error = locate(original, address, entry, edits);
            if (error != null) return error;
        }
        edits.sort(Comparator.comparingInt(Edit::start));
        for (int i = 1; i < edits.size(); i++)
        {
            Edit previous = edits.get(i - 1);
            Edit next = edits.get(i);
            if (previous.end() > next.start())
            {
                return previous.label() + " and " + next.label() + " overlap in the query as read. "
                    + "Merge them into one edit or use disjoint fragments.";
            }
        }
        body.addProperty(KEY_QUERY, splice(text, edits));
        body.remove(EDITS);
        return null;
    }

    private static String locate(String original, DcsAddress address, JsonObject entry, List<Edit> edits)
    {
        String label = "body.queryEdits[" + edits.size() + "]";
        String unknown = JsonUtils.unknownMemberError(entry, label, OLD, NEW);
        if (unknown != null) return unknown;
        String oldText = DcsSchemaJson.nonEmptyString(entry, OLD);
        String newText = DcsSchemaJson.stringMember(entry, NEW);
        if (oldText == null || newText == null)
        {
            return label + " needs a non-empty oldText string and a newText string (empty to delete).";
        }
        String needle = lf(oldText);
        if (needle.length() > BslBlockEdits.MAX_OLD_SOURCE_LENGTH)
        {
            return label + ".oldText is too long. Use at most " + BslBlockEdits.MAX_OLD_SOURCE_LENGTH
                + " characters after converting CRLF to LF.";
        }
        int start = original.indexOf(needle);
        int count = 0;
        // Advance by one so even overlapping occurrences of the same fragment count.
        for (int at = start; at >= 0; at = original.indexOf(needle, at + 1)) count++;
        if (count != 1)
        {
            return label + ".oldText matched " + count + " times. Run dcs action='get' type='dataSet' fqn='"
                + address + "/query' and copy a fragment that occurs exactly once.";
        }
        edits.add(new Edit(label, start, start + needle.length(), lf(newText)));
        return null;
    }

    private static String lf(String text)
    {
        return text.replace("\r\n", "\n");
    }

    /** Match in LF coordinates, copy untouched spans from the original, even for mixed line endings. */
    private static String splice(String text, List<Edit> edits)
    {
        int firstLf = text.indexOf('\n');
        String separator = firstLf > 0 && text.charAt(firstLf - 1) == '\r' ? "\r\n" : "\n";
        StringBuilder result = new StringBuilder(text.length());
        int raw = 0;
        int normalized = 0;
        for (Edit edit : edits)
        {
            int start = advance(text, raw, edit.start() - normalized);
            result.append(text, raw, start).append(edit.replacement().replace("\n", separator));
            raw = advance(text, start, edit.end() - edit.start());
            normalized = edit.end();
        }
        return result.append(text, raw, text.length()).toString();
    }

    private static int advance(String text, int offset, int characters)
    {
        for (int i = 0; i < characters; i++)
        {
            offset += text.startsWith("\r\n", offset) ? 2 : 1;
        }
        return offset;
    }
}
