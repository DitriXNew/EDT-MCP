// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.preferences.ToolPreset;
import com.ditrix.edt.mcp.server.preferences.ToolSettingsService;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.ServerResponses;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogKnowledge;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader;

/** Consent-gated local capture/configuration and non-overwriting CSV export. */
public class ManageTechLogTool implements IMcpTool
{
    private static final String PREVIEW = "preview";
    private static final String START = "start";
    private static final String EXPORT = "export";
    private static final String THRESHOLD_MS = "thresholdMs";
    private static final String OUTPUT_PATH = "outputPath";
    private static final String EVENTS = "events";

    public static final String NAME = "manage_tech_log";
    private final TechLogCapture capture;
    public ManageTechLogTool() { this(TechLogCapture.user()); }
    public ManageTechLogTool(TechLogCapture capture) { this.capture = capture; }
    @Override public String getName() { return NAME; }
    @Override public String getDescription()
    {
        return "Preview and manage 1C JSON technological-log capture, or export CSV. Preview before start; start, stop and export require consent and refuse read-only mode. "
            + "Stop after a short reproduction to restore logcfg.xml. Full parameters and examples: call get_tool_guide('manage_tech_log').";
    }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .enumProperty("mode", "Default preview; start/stop/export write and ask consent.", PREVIEW, START, "status", "stop", EXPORT)
            .enumProperty("profile", "Capture question, default errors.", "errors", "slow-calls", "db", "locks", "memory", "scenario")
            .stringProperty(McpKeys.LOCATION, AllowedRoots.describe("Dedicated empty capture directory; required for preview and start."))
            .integerProperty(THRESHOLD_MS, "Duration threshold in milliseconds; defaults by profile; errors and locks are unfiltered.")
            .stringProperty("extraEvents", "Comma-separated additional known event names.")
            .stringProperty("infobase", "Optional exact p:processName filter; may exclude client/file events.")
            .booleanProperty("plans", "Enable plansql; default false, expensive test/development diagnostics.")
            .booleanProperty("dbmsLocks", "Enable dbmslocks polling and lock annotations; default false.")
            .integerProperty("historyHours", "Retention hours, default 1, range 1..24; not capture duration.")
            .integerProperty("rotationMb", "Per-file size rotation MB, default 100, range 1..1024; not total disk cap.")
            .stringProperty("path", AllowedRoots.describe("Input log file or directory; required for export."))
            .stringProperty(OUTPUT_PATH, AllowedRoots.describe("New CSV file; required for export, never overwritten."))
            .enumProperty("exportKind", "CSV rows, default events.", EVENTS, "groups")
            .stringProperty("from", "Export window ISO lower bound, as in get_tech_log.")
            .stringProperty("to", "Export window ISO upper bound, as in get_tech_log.").build();
    }
    @Override public ResponseType getResponseType() { return ResponseType.MARKDOWN; }

    @Override public String execute(Map<String, String> params)
    {
        // Answers name a location by its Allowed root; the 1C and temp folders stay unnamed.
        return capture.hidden(manage(params));
    }

    private String manage(Map<String, String> params)
    {
        String warning = "";
        try
        {
            String mode = str(JsonUtils.extractStringArgument(params, "mode"), PREVIEW);
            String profile = str(JsonUtils.extractStringArgument(params, "profile"), "errors");
            String location = JsonUtils.extractStringArgument(params, McpKeys.LOCATION);
            String threshold = JsonUtils.extractStringArgument(params, THRESHOLD_MS);
            String extra = str(JsonUtils.extractStringArgument(params, "extraEvents"), "");
            String infobase = str(JsonUtils.extractStringArgument(params, "infobase"), "");
            boolean plans = JsonUtils.extractBooleanArgument(params, "plans", false);
            boolean dbmsLocks = JsonUtils.extractBooleanArgument(params, "dbmsLocks", false);
            int history = JsonNumbers.extractStrictInt(params, "historyHours", 1, 1, 24);
            int rotation = JsonNumbers.extractStrictInt(params, "rotationMb", 100, 1, 1024);
            String path = JsonUtils.extractStringArgument(params, "path");
            String output = JsonUtils.extractStringArgument(params, OUTPUT_PATH);
            String exportKind = str(JsonUtils.extractStringArgument(params, "exportKind"), EVENTS);
            String from = JsonUtils.extractStringArgument(params, "from");
            String to = JsonUtils.extractStringArgument(params, "to");
            if (List.of(START, "stop", EXPORT).contains(mode) && isReadOnly())
                return ToolResult.error(warning + "A read-only preset refuses manage_tech_log mode=" + mode
                    + ". Use preview/status or get_tech_log; select a writable Tools preset in EDT preferences for capture/export.").toJson();
            String result;
            switch (mode)
            {
                case "status" -> result = capture.status();
                case "stop" -> result = capture.stop(() -> consent("Restore original logcfg.xml", capture.target().toString()));
                case EXPORT -> result = export(path, output, exportKind, from, to);
                case PREVIEW, START -> {
                    int ms = threshold == null ? TechLogKnowledge.entry("profiles", profile).get(THRESHOLD_MS).getAsInt()
                        : JsonNumbers.extractStrictInt(params, THRESHOLD_MS, 0, 0, Integer.MAX_VALUE);
                    if (location == null || location.isBlank())
                        throw new IllegalArgumentException("location is required for " + mode + "; pass the '<root>/<path>' of a new "
                            + "or empty capture directory. " + AllowedRoots.advice());
                    Path destination = AllowedRoots.resolve(location, McpKeys.LOCATION).path();
                    var options = new TechLogCapture.Options(profile, destination, ms,
                        extra.isBlank() ? List.of() : Arrays.stream(extra.split(",")).map(String::trim).toList(),
                        infobase, plans, dbmsLocks, history, rotation);
                    result = mode.equals(PREVIEW) ? capture.preview(options)
                        : capture.start(options, () -> consent("Start technological-log capture", capture.target() + " → " + options.location()));
                }
                default -> throw new IllegalArgumentException("Unknown mode '" + mode + "'; use preview, start, status, stop or export");
            }
            // start/status/stop report the capture state themselves; a pre-operation warning would be stale.
            if (List.of(PREVIEW, EXPORT).contains(mode)) warning = capture.warning();
            if (ServerResponses.isErrorResponse(result))
            {
                var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                error.addProperty("error", warning + error.get("error").getAsString());
                return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(error);
            }
            return warning + result;
        }
        catch (Exception e) { return ToolResult.error(capture.warning() + "manage_tech_log: " + e.getMessage()
            + ". Inspect mode=status; use mode=preview or get_tool_guide('manage_tech_log') before retrying writes.").toJson(); }
    }

    protected boolean isReadOnly()
    {
        ToolSettingsService settings = ToolSettingsService.getInstance();
        ToolPreset session = settings.getSessionPreset();
        return (session == null ? ToolPreset.fromId(settings.getStoredPresetId()) : session).isReadOnly();
    }

    protected ConsentDecision requireConsent(ConsentPreview preview)
    { return DestructiveConsentGate.getInstance().requireConsent(NAME, preview); }

    private String consent(String title, String target)
    {
        ConsentDecision decision = requireConsent(ConsentPreview.withUnloggableNames(title, "Local file write", 1, List.of(target)));
        return decision == ConsentDecision.ALLOW ? null
            : ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
    }

    private String export(String path, String outputPath, String kind, String from, String to) throws IOException
    {
        if (path == null || outputPath == null) throw new IllegalArgumentException("export requires path and outputPath; pass outputPath as the '<root>/<path>' of a new CSV file. " + AllowedRoots.advice());
        Path output = AllowedRoots.resolve(outputPath, OUTPUT_PATH).path();
        if (Files.exists(output))
            throw new IllegalArgumentException("outputPath '" + outputPath + "' already exists; pass a new file, as export never overwrites existing files");
        if (!List.of(EVENTS, "groups").contains(kind)) throw new IllegalArgumentException("exportKind '" + kind + "' must be events or groups");
        // A consented one-off write reads with the largest budgets; a capped window is exported in parts.
        var index = TechLogReader.read(AllowedRoots.resolve(path, "path").path(), TechLogReader.MAX_BUDGET_MB, TechLogReader.MAX_BUDGET_SECONDS, from, to);
        if (index.limited || index.rejected > 0 || index.incompleteTail > 0)
            throw new IllegalArgumentException("Export input incomplete/rejected: " + TechLogAnalysis.header(index)
                + incompleteExportAdvice(index));
        String denied = consent("Export technological log CSV", outputPath); if (denied != null) return denied;
        boolean created = false;
        try
        {
            // CREATE_NEW remains the final race-safe no-overwrite barrier after consent.
            try (BufferedWriter writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
                var reads = new TechLogReader.ReadSession(TechLogReader.MAX_BUDGET_MB, TechLogReader.MAX_BUDGET_SECONDS))
            {
                created = true; writer.write('\ufeff');
                writeCsv(writer, reads, kind, index);
            }
        }
        catch (Exception e)
        {
            if (created) { Files.deleteIfExists(output); }
            throw e;
        }
        return "CSV exported with UTF-8 BOM to " + output + ". Rows: " + (kind.equals(EVENTS) ? index.events.size() : index.groups.size()) + ".";
    }

    /** Writes the header and the rows of the chosen export kind. */
    private static void writeCsv(BufferedWriter writer, TechLogReader.ReadSession reads, String kind,
        TechLogReader.Index index) throws IOException
    {
        if (kind.equals(EVENTS))
        {
            writer.write("occurrenceId,ts,event,durationMs,properties\r\n");
            for (var event : index.events)
            {
                row(writer, event.id(), event.end().toString(), event.name(),
                    TechLogAnalysis.ms(event.durationUs()),
                    com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(reads.read(event.pointer())));
            }
        }
        else
        {
            writer.write("groupId,problemId,pattern,count,totalMs,avgMs,maxMs,memoryPeakBytes\r\n");
            for (var group : TechLogAnalysis.ranked(index))
            {
                row(writer, group.id, group.problem, group.key,
                    "" + group.occurrences.size(), TechLogAnalysis.ms(group.totalUs),
                    TechLogAnalysis.ms(group.totalUs / group.occurrences.size()), TechLogAnalysis.ms(group.maxUs),
                    "" + group.memoryPeak);
            }
        }
    }

    /** What to do about an export input that was capped, ends mid-record or has rejected records. */
    private static String incompleteExportAdvice(TechLogReader.Index index)
    {
        if (index.limited)
        {
            return "Export the log in from/to windows"; //$NON-NLS-1$
        }
        return index.incompleteTail > 0 ? "A file ends mid-record; stop the capture and let the writer finish before exporting" //$NON-NLS-1$
            : "Rejected records cannot be exported; point path at files without the rejected lines named above"; //$NON-NLS-1$
    }

    private static void row(BufferedWriter writer, String... cells) throws java.io.IOException
    {
        for (int i = 0; i < cells.length; i++)
        {
            if (i > 0) { writer.write(','); }
            writer.write('"'); writer.write(cells[i].replace("\"", "\"\"")); writer.write('"');
        }
        writer.write("\r\n");
    }
    private static String str(String value, String fallback)
    { return value == null ? fallback : value; }
}
