// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.TechLogTest;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture;

public class ManageTechLogToolTest
{
    @org.junit.ClassRule
    public static final AllowedRootsFixture ALLOWED_ROOTS = new AllowedRootsFixture();

    @org.junit.Rule public org.junit.rules.TemporaryFolder techLogInputs = new org.junit.rules.TemporaryFolder();
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private ManageTechLogTool tool(ConsentDecision decision, boolean readOnly, AtomicInteger asks)
    {
        return new ManageTechLogTool(new TechLogCapture(temporary.getRoot().toPath().resolve("conf/logcfg.xml"), List.of()))
        {
            @Override protected ConsentDecision requireConsent(ConsentPreview preview) { asks.incrementAndGet(); return decision; }
            @Override protected boolean isReadOnly() { return readOnly; }
        };
    }
    @Test public void contract()
    {
        var t = tool(ConsentDecision.REJECT, false, new AtomicInteger());
        assertEquals("manage_tech_log", t.getName()); assertEquals(ResponseType.MARKDOWN, t.getResponseType());
        assertFalse(com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier.classify(t.getName()).getReadOnlyHint());
        assertTrue(t.getDescription().contains("get_tool_guide('manage_tech_log')"));
    }
    @Test public void guideExplainsCurrentUserScopeAndManualServerPreview()
    {
        String guide = tool(ConsentDecision.REJECT, false, new AtomicInteger()).getGuide();
        assertTrue(guide, guide.contains("CURRENT Windows user") && guide.contains("%LOCALAPPDATA%\\1C\\1cv8\\conf\\logcfg.xml"));
        assertTrue(guide, guide.contains("THIS user on THIS machine"));
        assertTrue(guide, guide.contains("local server running as this user"));
        assertTrue(guide, guide.contains("mode=preview") && guide.contains("server's conf directory") && guide.contains("remove it afterwards"));
        String local = System.getenv("LOCALAPPDATA");
        Path expected = Path.of(local == null ? System.getProperty("user.home") + "/AppData/Local" : local).resolve("1C/1cv8/conf/logcfg.xml");
        assertEquals(expected, TechLogCapture.user().target());
    }
    @Test public void statusAndStopRenderLocalCaptureTimesWithOffsetButKeepUtcOnDisk() throws Exception
    {
        var t = tool(ConsentDecision.ALLOW, false, new AtomicInteger());
        Path location = temporary.getRoot().toPath().resolve("capture");
        t.execute(Map.of("mode", "start", "location", AllowedRootsFixture.rooted(location)));
        Path manifest = location.resolve("edt-mcp-capture.json");
        var started = com.google.gson.JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
        String start = started.get("startTime").getAsString();
        assertTrue(start, start.endsWith("Z"));
        java.util.TimeZone previous = java.util.TimeZone.getDefault();
        try
        {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Kyiv"));
            var format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx");
            String expected = java.time.Instant.parse(start).atZone(java.time.ZoneId.systemDefault()).format(format);
            String status = t.execute(Map.of("mode", "status"));
            assertTrue(status, status.contains("startTime=" + expected));
            String stopped = t.execute(Map.of("mode", "stop"));
            var saved = com.google.gson.JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
            assertEquals(start, saved.get("startTime").getAsString());
            String stop = saved.get("stopTime").getAsString(); assertTrue(stop, stop.endsWith("Z"));
            assertTrue(stopped, stopped.contains("startTime=" + expected));
            assertTrue(stopped, stopped.contains("stopTime=" + java.time.Instant.parse(stop).atZone(java.time.ZoneId.systemDefault()).format(format)));
        }
        finally { java.util.TimeZone.setDefault(previous); }
    }
    @Test public void previewIsReadOnlyAndShowsGeneratingCostAndTarget()
    {
        AtomicInteger asks = new AtomicInteger(); var t = tool(ConsentDecision.REJECT, false, asks);
        String r = t.execute(Map.of("mode", "preview", "profile", "memory", "location", capture()));
        assertTrue(r, r.contains("<mem")); assertTrue(r.contains("<leaks")); assertTrue(r.contains("Cost"));
        assertTrue(r.contains("service-account")); assertEquals(0, asks.get());
        assertFalse(Files.exists(temporary.getRoot().toPath().resolve("conf")));
    }
    @Test public void previewElementSourcesAreLinksNotRawJson()
    {
        String r = tool(ConsentDecision.REJECT, false, new AtomicInteger()).execute(Map.of("mode", "preview", "profile", "scenario", "location", capture()));
        assertTrue(r, r.contains("Sources: [doc](https://"));
        assertFalse(r, r.contains("[{\"tag\"") || r.contains("\"url\":"));
    }
    private String capture()
    {
        return AllowedRootsFixture.rooted(temporary.getRoot().toPath().resolve("capture"));
    }
    @Test public void captureLocationIsRootRelativeAndRequired()
    {
        var t = tool(ConsentDecision.ALLOW, false, new AtomicInteger());
        String missing = t.execute(Map.of("mode", "preview"));
        assertTrue(missing, missing.contains("location is required") && missing.contains(AllowedRootsFixture.TEMP));
        String absolute = t.execute(Map.of("mode", "start", "location", temporary.getRoot().toPath().resolve("capture").toString()));
        assertTrue(absolute, absolute.contains("must be '<root>/<relative path>'"));
        assertFalse(absolute, absolute.contains(temporary.getRoot().toString().replace("\\", "\\\\")));
        String escape = t.execute(Map.of("mode", "start", "location", AllowedRootsFixture.TEMP + "/../capture"));
        assertTrue(escape, escape.contains("\"success\":false"));
        assertFalse(Files.exists(temporary.getRoot().toPath().resolve("conf/logcfg.xml")));
    }
    @Test public void readOnlyRefusesEveryWriterBeforeConsentOrFilesystem()
    {
        AtomicInteger asks = new AtomicInteger(); var t = tool(ConsentDecision.ALLOW, true, asks);
        for (String mode : List.of("start", "stop", "export"))
            assertTrue(t.execute(Map.of("mode", mode)).contains("read-only preset refuses"));
        assertEquals(0, asks.get()); assertEquals(0, temporary.getRoot().list().length);
    }
    @Test public void startConsentRefusalWritesNoConfigBackupOrManifest()
    {
        AtomicInteger asks = new AtomicInteger(); var t = tool(ConsentDecision.REJECT, false, asks);
        Path location = temporary.getRoot().toPath().resolve("capture");
        String r = t.execute(Map.of("mode", "start", "location", AllowedRootsFixture.rooted(location)));
        assertTrue(r, r.contains("declined")); assertEquals(1, asks.get());
        assertFalse("Consent errors must stay a plain error message, not nested serialized envelopes",
            com.google.gson.JsonParser.parseString(r).getAsJsonObject().get("error").getAsString().contains("\"success\""));
        assertFalse(Files.exists(location)); assertFalse(Files.exists(temporary.getRoot().toPath().resolve("conf/logcfg.xml")));
    }
    @Test public void stopConsentRefusalPreservesActiveConfigThenRestore()
    {
        AtomicInteger asks = new AtomicInteger(); var allow = tool(ConsentDecision.ALLOW, false, asks);
        Path location = temporary.getRoot().toPath().resolve("capture");
        assertTrue(allow.execute(Map.of("mode", "start", "location", AllowedRootsFixture.rooted(location))).contains("Config written"));
        Path target = temporary.getRoot().toPath().resolve("conf/logcfg.xml"); byte[] before;
        try { before = Files.readAllBytes(target); } catch (Exception e) { throw new AssertionError(e); }
        String r = tool(ConsentDecision.REJECT, false, asks).execute(Map.of("mode", "stop"));
        assertTrue(r, r.contains("declined"));
        try { assertArrayEquals(before, Files.readAllBytes(target)); } catch (Exception e) { throw new AssertionError(e); }
        String stopped = allow.execute(Map.of("mode", "stop"));
        assertTrue(stopped, stopped.contains("byte-exactly") && !stopped.contains("WARNING")); assertFalse(Files.exists(target));
    }
    @Test public void exportConsentAndNonOverwriteAndBomCsv() throws Exception
    {
        AtomicInteger asks = new AtomicInteger();
        String input = TechLogTest.syntheticFixture(techLogInputs).toString();
        Path output = temporary.getRoot().toPath().resolve("events.csv");
        Map<String, String> p = Map.of("mode", "export", "path", AllowedRootsFixture.rooted(java.nio.file.Path.of(input)), "outputPath", AllowedRootsFixture.rooted(output));
        assertTrue(tool(ConsentDecision.REJECT, false, asks).execute(p).contains("declined")); assertFalse(Files.exists(output));
        var allow = tool(ConsentDecision.ALLOW, false, asks); assertTrue(allow.execute(p).contains("Rows: 15"));
        byte[] bytes = Files.readAllBytes(output); assertEquals((byte)0xef, bytes[0]); assertEquals((byte)0xbb, bytes[1]); assertEquals((byte)0xbf, bytes[2]);
        assertTrue(new String(bytes, StandardCharsets.UTF_8).contains("MemoryPeak"));
        String again = allow.execute(p); assertTrue(again, again.contains("never overwrite")); assertArrayEquals(bytes, Files.readAllBytes(output));
        Path groups = output.resolveSibling("groups.csv");
        assertTrue(allow.execute(Map.of("mode", "export", "path", AllowedRootsFixture.rooted(java.nio.file.Path.of(input)), "outputPath", AllowedRootsFixture.rooted(groups), "exportKind", "groups")).contains("CSV exported"));
        assertTrue(Files.readString(groups).contains("managed-deadlocks"));
    }
    @Test public void exportHonoursTheFromToWindow() throws Exception
    {
        String input = TechLogTest.syntheticFixture(techLogInputs).toString();
        String from = "2026-11-15T23:43:11";
        int expected = com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.read(Path.of(input), 64, 10, from, null).events.size();
        assertTrue("window must drop some of the 15 events: " + expected, expected > 0 && expected < 15);
        Path output = temporary.getRoot().toPath().resolve("window.csv");
        String result = tool(ConsentDecision.ALLOW, false, new AtomicInteger()).execute(
            Map.of("mode", "export", "path", AllowedRootsFixture.rooted(java.nio.file.Path.of(input)), "outputPath", AllowedRootsFixture.rooted(output), "from", from));
        assertTrue(result, result.contains("Rows: " + expected + "."));
    }
    @Test public void invalidModesProfileThresholdAndExportDestinationRefuse()
    {
        var t = tool(ConsentDecision.ALLOW, false, new AtomicInteger());
        for (Map<String, String> p : List.of(Map.of("mode", "wat"), Map.of("profile", "missing"), Map.of("thresholdMs", "-1"),
            Map.of("rotationMb", "0"), Map.of("extraEvents", "DB*"), Map.of("mode", "export")))
        { String r = t.execute(p); assertTrue(r, r.contains("\"success\":false")); assertTrue(r.contains("preview")); }
    }

    @Test public void exportZipWithManifestIgnoresNonLogMembers() throws Exception
    {
        Path zip = temporary.getRoot().toPath().resolve("capture.log.zip");
        try (var out = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip)))
        {
            out.putNextEntry(new java.util.zip.ZipEntry("events.log"));
            out.write(Files.readAllBytes(TechLogTest.syntheticFixture(techLogInputs)));
            out.closeEntry();
            out.putNextEntry(new java.util.zip.ZipEntry("edt-mcp-capture.json"));
            out.write("{\"profile\":\"errors\"}\n".getBytes(StandardCharsets.UTF_8)); out.closeEntry();
        }
        Path output = temporary.getRoot().toPath().resolve("export.csv");
        String result = tool(ConsentDecision.ALLOW, false, new AtomicInteger()).execute(
            Map.of("mode", "export", "path", AllowedRootsFixture.rooted(zip), "outputPath", AllowedRootsFixture.rooted(output)));
        assertTrue(result, result.contains("Rows: 15")); assertTrue(Files.exists(output));
    }
}
