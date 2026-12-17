// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class TechLogKnowledgeMarkdown
{
    private static final String SOURCES = "sources";

    private TechLogKnowledgeMarkdown() { }

    static String link(JsonObject ref)
    {
        String tag = ref.get("tag").getAsString();
        if (tag.startsWith("[") && tag.endsWith("]")) tag = tag.substring(1, tag.length() - 1);
        String url = ref.get("url").getAsString().replace("(", "%28").replace(")", "%29");
        return "[" + MarkdownUtils.escapeMarkdown(tag) + "](" + url + ")";
    }

    static String render(String title, JsonObject object)
    {
        StringBuilder out = new StringBuilder("## " + MarkdownUtils.escapeMarkdown(title) + "\n\n");
        appendFields(out, object);
        appendSources(out, object);
        if (object.has("example"))
        {
            out.append("**Example:**\n\n");
            if (object.has("exampleNote")) out.append(MarkdownUtils.escapeMarkdown(
                object.get("exampleNote").getAsString())).append("\n\n");
            code(out, "json", object.get("example").getAsString());
        }
        appendThresholds(out, object);
        bullets(out, object, "causes", "Causes");
        if (object.has("fixExample"))
        {
            out.append("**Fix example:**\n\n");
            code(out, "bsl", object.get("fixExample").getAsString());
        }
        bullets(out, object, "nextSteps", "Next steps");
        if (object.has("related"))
        {
            out.append("**Related:**\n\n");
            for (JsonElement related : object.getAsJsonArray("related"))
            {
                String[] reference = related.getAsString().split(":", 2);
                out.append("- `get_tech_log mode=describe ").append(reference[0]).append('=')
                    .append(reference[1]).append("`\n");
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static void appendFields(StringBuilder out, JsonObject object)
    {
        String[][] fields = {
            {"meaning", "Meaning"}, {"read", "Read"}, {"appearsIn", "Appears in"},
            {"evidence", "Evidence"}, {"badSigns", "Bad signs"}, {"investigate", "Investigate"},
            {"fixes", "Fixes"}, {"traps", "Traps"}, {"profile", "Profile"}, {"cost", "Cost"},
            {"generatingElements", "Generating elements"}, {"events", "Events"},
            {"thresholdMs", "Minimum duration (ms)"}, {"historyHours", "Retention (hours)"},
            {"reason", "Reason"}, {"note", "Note"}
        };
        for (String[] field : fields)
        {
            JsonElement value = object.get(field[0]);
            if (value == null || value.isJsonNull()) continue;
            List<String> parts = new ArrayList<>();
            if (value.isJsonArray()) value.getAsJsonArray().forEach(item -> parts.add(item.getAsString()));
            else parts.add(value.getAsString());
            String text = String.join(", ", parts);
            if (!text.isBlank()) out.append("**").append(field[1]).append(":** ")
                .append(MarkdownUtils.escapeMarkdown(text)).append("\n\n");
        }
    }

    private static void appendSources(StringBuilder out, JsonObject object)
    {
        if (object.has(SOURCES) && !object.getAsJsonArray(SOURCES).isEmpty())
        {
            out.append("**Sources:**\n\n");
            for (JsonElement source : object.getAsJsonArray(SOURCES))
                out.append("- ").append(link(source.getAsJsonObject())).append('\n');
            out.append('\n');
        }
    }

    private static void appendThresholds(StringBuilder out, JsonObject object)
    {
        if (object.has("thresholds"))
        {
            out.append("**Thresholds:**\n\n");
            for (JsonElement threshold : object.getAsJsonArray("thresholds"))
            {
                JsonObject value = threshold.getAsJsonObject();
                out.append("- ").append(MarkdownUtils.escapeMarkdown(value.get("text").getAsString()))
                    .append(" ([source](").append(value.get("source").getAsString()
                        .replace("(", "%28").replace(")", "%29")).append("))\n");
            }
            out.append('\n');
        }
    }

    private static void bullets(StringBuilder out, JsonObject object, String field, String label)
    {
        if (!object.has(field)) return;
        out.append("**").append(label).append(":**\n\n");
        for (JsonElement value : object.getAsJsonArray(field))
            out.append("- ").append(MarkdownUtils.escapeMarkdown(value.getAsString())).append('\n');
        out.append('\n');
    }

    private static void code(StringBuilder out, String language, String text)
    {
        StringBuilder fence = new StringBuilder("```");
        while (text.contains(fence)) fence.append('`');
        out.append(fence).append(language).append('\n').append(text).append('\n').append(fence).append("\n\n");
    }
}
