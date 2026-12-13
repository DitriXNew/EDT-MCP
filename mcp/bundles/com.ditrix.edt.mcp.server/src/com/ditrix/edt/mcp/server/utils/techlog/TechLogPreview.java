// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.decode;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.insert;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.xml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.Options;
import com.google.gson.JsonObject;

final class TechLogPreview
{
    private TechLogPreview() { }

    static String preview(TechLogCapture capture, Options o) throws Exception
    {
        Path target = capture.target();
        byte[] original = Files.exists(target) ? Files.readAllBytes(target) : null;
        byte[] generated = insert(original, xml(o, "PREVIEW"));
        String body = decode(generated);
        String fence = MarkdownUtils.codeBlockFence(body);
        StringBuilder out = new StringBuilder("# Capture preview\n\nTarget: " + MarkdownUtils.inlineCode(target.toString())
            + "; existing: " + (original == null ? "absent; stop deletes the file again (and the conf directory if start created it)"
                : original.length + " bytes; start backs it up and stop restores it byte-exactly")
            + ".\n\nDedicated location: " + MarkdownUtils.inlineCode(o.location().toString()) + ".\n\n"
            + "Platform 8.3.25+ required. The platform re-reads logcfg.xml every 60 s. A service-account cluster does not read this user's LOCALAPPDATA; configure that account separately. "
            + "An infobase filter can exclude client/file events lacking p:processName. Scenario: reproduce once briefly, then stop; no automatic stop timer.\n\n");
        List<String> shadowing = capture.shadowing();
        if (!shadowing.isEmpty()) out.append("WARNING: earlier bin/conf/logcfg.xml shadows this target for: ")
            .append(MarkdownUtils.escapeMarkdown(shadowing.toString())).append("\n\n");
        out.append(fence).append("xml\n").append(body).append("\n").append(fence).append("\n\n")
            .append(MarkdownUtils.tableHeader("Element", "Effect / reason", "Cost"));
        appendElements(out, o);
        out.append("\nProfile reference and source links:\n\n").append(TechLogKnowledge.describe("profiles", o.profile()));
        return out.toString();
    }

    private static void appendElements(StringBuilder out, Options o)
    {
        out.append(element("log")).append(element("event")).append(element("property"));
        for (String event : o.events())
        {
            JsonObject knowledge = TechLogKnowledge.entry("events", event);
            out.append(MarkdownUtils.tableRow("event " + event, knowledge.get("meaning").getAsString(), knowledge.get("cost").getAsString()));
        }
        if (o.thresholdMs() > 0) out.append(element("durationus"));
        if (!o.infobase().isBlank()) out.append(element("infobase"));
        if (o.plans()) out.append(element("plansql"));
        if (o.dbmsLocks()) out.append(element("dbmslocks"));
        if (o.events().contains("MEM")) out.append(element("mem"));
        if (o.events().contains("LEAKS")) out.append(element("leaks"));
        if (o.events().contains("SCRIPTCIRCREFS")) out.append(element("scriptcircrefs"));
    }

    private static String element(String id)
    {
        JsonObject entry = TechLogKnowledge.entry("elements", id);
        return MarkdownUtils.tableRow(id, entry.get("meaning").getAsString() + " " + entry.get("reason").getAsString(),
            entry.get("cost").getAsString() + " Sources: " + TechLogKnowledge.inlineSources(entry));
    }
}
