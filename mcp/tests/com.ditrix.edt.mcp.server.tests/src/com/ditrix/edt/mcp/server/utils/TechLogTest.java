// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogEventTable;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogKnowledge;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig;
import com.google.gson.JsonObject;

public class TechLogTest
{
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    public static Path root()
    {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (; p != null; p = p.getParent())
            if (Files.isDirectory(p.resolve("tests/fixtures/tech-log"))) return p;
        throw new AssertionError("Cannot find tech-log fixture root");
    }

    private Path file(String text) throws IOException
    { Path p = temporary.newFile().toPath(); Files.writeString(p, text, StandardCharsets.UTF_8); return p; }

    private static String event(String name, String duration)
    { return "{\"ts\":\"2026-11-15T23:43:10.000000\",\"duration\":\"" + duration + "\",\"name\":\"" + name + "\"}"; }

    @Test public void realSampleBomCaseStringsAndEscapedMultiline() throws Exception
    {
        var index = TechLogReader.read(root().resolve("tests/fixtures/tech-log/real-8.5.1-createinfobase.log"), 1, 10, null, null);
        assertEquals(0, index.rejected); assertEquals(0, index.incompleteTail); assertTrue(index.events.size() > 10);
        var lic = TechLogReader.reread(index.events.get(0).pointer());
        assertTrue(lic.containsKey("TXT")); assertEquals("1", lic.get("DURATION"));
        var hasp = TechLogReader.reread(index.events.get(1).pointer()); assertTrue(hasp.get("txt").contains("\n"));
    }
    @Test public void headerUsesIbThenProcessNamesThenExplicitMissingIdentity() throws Exception
    {
        String base = event("EXCP", "1");
        var known = TechLogReader.read(file(base.replace("}", ",\"IB\":\"D:/ib|one\",\"p:processName\":\"other\"}") + "\n"), 1, 10, null, null);
        assertTrue(TechLogAnalysis.header(known), TechLogAnalysis.header(known).contains("infobases: " + MarkdownUtils.escapeMarkdown("[D:/ib|one]")));
        var server = TechLogReader.read(file(base.replace("}", ",\"p:processName\":\"ServerBase\"}") + "\n"
            + base.replace("}", ",\"P:PROCESSNAME\":\"SecondBase\"}") + "\n"
            + base.replace("}", ",\"p:processName\":\"ServerBase\"}") + "\n"), 1, 10, null, null);
        assertTrue(TechLogAnalysis.header(server), TechLogAnalysis.header(server).contains("p:processName: " + MarkdownUtils.escapeMarkdown("[SecondBase, ServerBase]")));
        var missing = TechLogReader.read(root().resolve("tests/fixtures/tech-log/real-8.5.1-createinfobase.log"), 1, 10, null, null);
        String header = TechLogAnalysis.header(missing);
        assertTrue(header, header.contains("not recorded (file infobases do not write IB)"));
        assertFalse(header, header.contains("infobases: []"));
    }
    @Test public void coverageRendersManifestInstantsLocallyWithOffsetWithoutChangingManifest() throws Exception
    {
        var index = TechLogReader.read(file(event("EXCP", "1") + "\n"), 1, 10, null, null);
        JsonObject stopped = ownManifest();
        stopped.addProperty("stopTime", "2026-11-16T01:51:03Z"); stopped.addProperty("status", "stopped");
        index = index.with(new TechLogReader.Capture(TechLogCapture.Manifest.parse(stopped, temporary.getRoot().toPath()),
            "Capture manifest: test"));
        String original = index.capture.manifest().toString();
        java.util.TimeZone previous = java.util.TimeZone.getDefault();
        try
        {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Kyiv"));
            String coverage = TechLogAnalysis.coverage(index);
            assertTrue(coverage, coverage.contains("startTime=2026-11-16 02:51:03 +02:00"));
            assertTrue(coverage, coverage.contains("stopTime=2026-11-16 03:51:03 +02:00"));
            assertTrue(TechLogAnalysis.header(index).contains("Event times are local to the machine that wrote them"));
            assertEquals(original, index.capture.manifest().toString());
        }
        finally { java.util.TimeZone.setDefault(previous); }
    }
    @Test public void aWindowWithAnOffsetIsConvertedToLocalTimeNotCutOff() throws Exception
    {
        java.util.TimeZone previous = java.util.TimeZone.getDefault();
        try
        {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Kyiv"));
            assertEquals(java.time.LocalDateTime.parse("2026-11-16T02:51:03"), TechLogReader.time("2026-11-16T00:51:03Z"));
            assertEquals(java.time.LocalDateTime.parse("2026-11-16T02:51:03"), TechLogReader.time("2026-11-16T05:51:03+05:00"));
            assertEquals(java.time.LocalDateTime.parse("2026-11-16T02:51:03"), TechLogReader.time("2026-11-16T02:51:03"));
            // The event is written at 23:43:10 local time, 21:43:10 UTC.
            Path log = file(event("CALL", "1") + "\n");
            assertEquals(1, TechLogReader.read(log, 1, 10, "2026-11-15T21:40:00Z", "2026-11-15T21:50:00Z").events.size());
            assertEquals(0, TechLogReader.read(log, 1, 10, "2026-11-15T23:40:00Z", "2026-11-15T23:50:00Z").events.size());
            assertEquals(1, TechLogReader.read(log, 1, 10, "2026-11-15T23:40:00", "2026-11-15T23:50:00").events.size());
        }
        finally { java.util.TimeZone.setDefault(previous); }
    }
    @Test public void aWindowOverTheRepeatedHourKeepsTheEventsOfBothOccurrences() throws Exception
    {
        // In London the clocks go back at 02:00 BST on 2026-10-25, so 01:00-02:00 is written twice. 00:30Z is 01:30
        // in the first occurrence and 01:30Z is 01:30 in the second; converted one by one, the window was empty.
        java.util.TimeZone previous = java.util.TimeZone.getDefault();
        try
        {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/London"));
            assertEquals(java.time.LocalDateTime.parse("2026-10-25T01:00"), TechLogReader.lowerBound("2026-10-25T00:30:00Z"));
            assertEquals(java.time.LocalDateTime.parse("2026-10-25T01:59:59.999999999"), TechLogReader.upperBound("2026-10-25T01:30:00Z"));
            // A bound in the other occurrence, or outside the repeated hour, is converted as before.
            assertEquals(java.time.LocalDateTime.parse("2026-10-25T01:30"), TechLogReader.lowerBound("2026-10-25T01:30:00Z"));
            assertEquals(java.time.LocalDateTime.parse("2026-10-25T01:30"), TechLogReader.upperBound("2026-10-25T00:30:00Z"));
            assertEquals(java.time.LocalDateTime.parse("2026-10-25T03:00"), TechLogReader.upperBound("2026-10-25T03:00:00Z"));
            assertEquals(java.time.LocalDateTime.parse("2026-10-25T01:30"), TechLogReader.lowerBound("2026-10-25T01:30"));
            // Written at 01:20 in the second occurrence, 01:20Z: inside the instant window.
            Path log = file(event("CALL", "1").replace("2026-11-15T23:43:10", "2026-10-25T01:20:00") + "\n");
            assertEquals(1, TechLogReader.read(log, 1, 10, "2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z").events.size());
            // 02:00 ends the repeated hour and is written once, as 02:00Z: after the window, so it stays out.
            Path end = file(event("EXCP", "0").replace("2026-11-15T23:43:10", "2026-10-25T02:00:00") + "\n");
            assertEquals(0, TechLogReader.read(end, 1, 10, "2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z").events.size());
            // A reversed instant window stays refused in either occurrence, although its widened bounds are in order.
            for (String[] w : new String[][] { { "2026-10-25T00:45:00Z", "2026-10-25T00:15:00Z" }, { "2026-10-25T01:45:00Z", "2026-10-25T01:15:00Z" } })
            {
                try
                {
                    TechLogReader.read(log, 1, 10, w[0], w[1]);
                    org.junit.Assert.fail("reversed window accepted: " + w[0] + " .. " + w[1]);
                }
                catch (IllegalArgumentException expected) { assertTrue(expected.getMessage(), expected.getMessage().contains("from must be <= to")); }
            }
        }
        finally { java.util.TimeZone.setDefault(previous); }
    }
    @Test public void problemsOmitSubMillisecondSlowGroupsButKeepErrorsAndFullDetails() throws Exception
    {
        var index = TechLogReader.read(file(event("CALL", "999").replace("}", ",\"Context\":\"tiny-call\"}") + "\n"
            + event("CALL", "999").replace("}", ",\"Context\":\"tiny-call\"}") + "\n"
            + event("DBV8DBENG", "1").replace("}", ",\"Sql\":\"select tiny from data\"}") + "\n"
            + event("CALL", "1000").replace("}", ",\"Context\":\"boundary-call\"}") + "\n"
            + event("EXCP", "0") + "\n" + event("QERR", "1") + "\n"
            + event("TTIMEOUT", "0") + "\n" + event("TDEADLOCK", "0") + "\n"), 1, 10, null, null);
        String summary = TechLogAnalysis.summary(index, 100, 0);
        assertTrue(summary, summary.contains("2 slow groups under 1 ms omitted"));
        assertFalse(summary, summary.contains("tiny-call") || summary.contains("select tiny"));
        for (String retained : List.of("boundary-call", "exceptions", "query-errors", "lock-timeouts", "managed-deadlocks"))
            assertTrue(summary, summary.contains(retained));
        var tiny = TechLogAnalysis.ranked(index).stream().filter(g -> g.key.equals("tiny-call")).findFirst().orElseThrow();
        assertEquals(2, TechLogAnalysis.details(index, tiny.id).size());
        assertTrue(TechLogAnalysis.summary(index, 1, 0).contains("of 5"));
    }

    @Test public void corruptLineAndIncompleteTailAreSeparate() throws Exception
    {
        var i = TechLogReader.read(file(event("CALL", "782006") + "\nnot-json\n{\"ts\":"), 1, 10, null, null);
        assertEquals(1, i.events.size()); assertEquals(1, i.rejected); assertEquals(1, i.incompleteTail);
        assertTrue(i.errors.get(0), i.errors.get(0).endsWith(":" + (event("CALL", "782006").length() + 1)
            + " not a JSON technological-log record (IllegalArgumentException)"));
        assertEquals("782.006", TechLogAnalysis.ms(i.events.get(0).durationUs()));
    }

    /** #1182: the path may name any file, so a rejected line is reported without anything read from it. */
    @Test public void aFileThatIsNotALogLeaksNoContentThroughItsRejections() throws Exception
    {
        String[] lines = { "{\"user\":\"u-1182\"}", "API_KEY=s3cret-1182", "{\"password\":1182}",
            "{\"ts\":\"tok-1182\",\"name\":\"X\"}", "{\"ts\":\"2026-11-15T23:43:10.000000\",\"name\":\"X\",\"duration\":\"d-1182\"}" };
        for (int shift = 0; shift < 3; shift++)
        {
            // Only the first three rejections are listed: rotate so every line is listed in some round.
            List<String> round = new ArrayList<>();
            for (int k = 0; k < lines.length; k++) round.add(lines[(k + shift * 2) % lines.length]);
            var index = TechLogReader.read(file(String.join("\n", round) + "\n"), 1, 10, null, null);
            assertEquals(5, index.rejected);
            String summary = TechLogAnalysis.summary(index, 100, 0);
            for (String leak : List.of("u-1182", "API_KEY", "s3cret", "password", "tok-1182", "d-1182", "1182}"))
            {
                assertFalse(leak + " in " + index.errors, String.join(" ", index.errors).contains(leak));
                assertFalse(leak + " in the summary", summary.contains(leak));
            }
            assertTrue(summary, summary.contains("Rejected lines (showing 3 of 5)"));
            if (round.get(0).startsWith("{\"user\""))
                assertTrue(index.errors.get(0), index.errors.get(0).endsWith(" Expected JSON ts and name properties"));
        }
    }

    /** #1182: a path that names the capture manifest itself is read as the manifest too; its failure quotes nothing. */
    @Test public void anUnreadableManifestLeaksNoContentThroughCoverage() throws Exception
    {
        for (String text : List.of("\"secret1182\"\n", "{\"secret1182\":"))
        {
            Path folder = temporary.newFolder().toPath();
            Path manifest = folder.resolve("edt-mcp-capture.json");
            Files.writeString(manifest, text, StandardCharsets.UTF_8);
            var index = TechLogReader.read(manifest, 1, 10, null, null);
            String coverage = TechLogAnalysis.coverage(index) + TechLogAnalysis.summary(index, 100, 0);
            assertFalse(coverage, coverage.contains("secret1182"));
            assertTrue(coverage, coverage.contains("Unreadable capture manifest"));
        }
    }

    /** The first line of {@code text} that starts with {@code prefix}. */
    private static String line(String text, String prefix)
    {
        return text.lines().filter(l -> l.startsWith(prefix)).findFirst()
            .orElseThrow(() -> new AssertionError(prefix + " in " + text));
    }

    /** A manifest as TechLogCapture.start writes it (no original config, nothing created). */
    private static JsonObject ownManifest()
    {
        JsonObject m = new JsonObject();
        m.addProperty("id", "0f8fad5b-d9cb-469f-a165-70867728950e"); m.addProperty("profile", "errors");
        m.addProperty("startTime", "2026-11-16T00:51:03Z"); m.addProperty("targetConfigPath", "C:/1cv8/conf/logcfg.xml");
        m.addProperty("backupPath", ""); m.addProperty("location", "/var/tmp/capture"); m.addProperty("originalExisted", false);
        m.addProperty("createdDirectory", false); m.addProperty("originalHash", ""); m.addProperty("writtenHash", "ab12");
        m.addProperty("status", "config-written");
        JsonObject o = new JsonObject();
        o.addProperty("thresholdMs", 0); o.addProperty("infobase", ""); o.addProperty("plans", false);
        o.addProperty("dbmsLocks", false); o.addProperty("historyHours", 1); o.addProperty("rotationMb", 100);
        o.add("extraEvents", new com.google.gson.JsonArray()); m.add("overrides", o);
        var events = new com.google.gson.JsonArray(); TechLogKnowledge.events("errors").forEach(events::add); m.add("events", events);
        return m;
    }

    private String coverageBeside(JsonObject manifest) throws IOException
    {
        Path folder = temporary.newFolder().toPath();
        Files.writeString(folder.resolve("edt-mcp-capture.json"), manifest.toString(), StandardCharsets.UTF_8);
        Path rejected = folder.resolve("notes.log");
        Files.writeString(rejected, "not-json\n", StandardCharsets.UTF_8);
        var index = TechLogReader.read(rejected, 1, 10, null, null);
        return TechLogAnalysis.coverage(index) + TechLogAnalysis.summary(index, 100, 0);
    }

    /**
     * #1182: a manifest next to a caller's path is shown only when it is, as a whole, one manage_tech_log wrote; one
     * field of another shape hides all of it. A location in another OS's form does not count against it.
     */
    @Test public void aManifestIsShownOnlyWhenItIsOneTheWriterWrote() throws Exception
    {
        String own = coverageBeside(ownManifest());
        assertTrue(own, own.contains("Capture manifest: ") && own.contains("profile=errors") && own.contains("rotationMb=100"));
        List<java.util.function.Consumer<JsonObject>> mutations = List.of(
            m -> m.getAsJsonObject("overrides").add("extraEvents", com.google.gson.JsonParser.parseString("[\"SECRETQ7X\"]")),
            m -> m.add("events", com.google.gson.JsonParser.parseString("[\"EVQ7X\"]")),
            m -> m.add("events", com.google.gson.JsonParser.parseString("[\"CALL\",\"EXCP\"]")),
            m -> m.getAsJsonObject("overrides").add("extraEvents", com.google.gson.JsonParser.parseString("[\"MEM\"]")),
            m -> m.getAsJsonObject("overrides").addProperty("historyHours", 25),
            m -> m.getAsJsonObject("overrides").addProperty("thresholdMs", "5"),
            m -> m.getAsJsonObject("overrides").addProperty("rotationMb", 1.5),
            m -> m.getAsJsonObject("overrides").addProperty("infobase", 5),
            m -> m.addProperty("status", "statusQ7X"),
            m -> m.addProperty("profile", "profQ7X"),
            m -> m.addProperty("startTime", "timeQ7X"),
            m -> m.addProperty("stopTime", "stopQ7X"),
            m -> m.addProperty("status", "stopped"),
            m -> m.addProperty("stopTime", "2026-11-16T01:51:03Z"),
            m -> m.addProperty("id", "1-2-3-4-5"),
            m -> m.remove("overrides"));
        for (int k = 0; k < mutations.size(); k++)
        {
            JsonObject m = ownManifest();
            m.getAsJsonObject("overrides").addProperty("rotationMb", 64);
            mutations.get(k).accept(m);
            String coverage = coverageBeside(m);
            assertFalse("mutation " + k + ": " + coverage, coverage.contains("Q7X") || coverage.contains("Capture settings:"));
            assertTrue("mutation " + k + ": " + coverage, coverage.contains("is not one manage_tech_log wrote"));
        }
    }

    /** #1182: a capture's own manifest keeps its settings in any case it was started with; its infobase is not named. */
    @Test public void aRealCaptureManifestIsShownWithCatalogNamesAndAnInfobaseOnlyAsSet() throws Exception
    {
        Path config = temporary.getRoot().toPath().resolve("conf-1182").resolve("logcfg.xml");
        Files.createDirectories(config.getParent());
        Path location = temporary.getRoot().toPath().resolve("capture-1182");
        var c = new TechLogCapture(config, List.of());
        c.start(new TechLogCapture.Options("ERRORS", location, 0, List.of("mem"), "IbNameQ7X", true, false, 1, 100), () -> null);
        Files.writeString(location.resolve("a.log"), event("EXCP", "1") + "\n", StandardCharsets.UTF_8);
        for (int round = 0; round < 2; round++)
        {
            String coverage = TechLogAnalysis.coverage(TechLogReader.read(location, 1, 10, null, null));
            assertTrue(coverage, coverage.contains("Capture manifest: ") && coverage.contains("profile=errors")
                && coverage.contains("extraEvents=\\[MEM\\]") && coverage.contains("infobase=(set)"));
            String enabled = line(coverage, "- Enabled"), off = line(coverage, "- Not enabled by profile errors");
            assertTrue(enabled, java.util.Arrays.asList(enabled.split("[:,] ")).contains("MEM"));
            assertFalse(off, java.util.Arrays.asList(off.split("[:,] ")).contains("MEM"));
            assertFalse(coverage, coverage.contains("IbNameQ7X"));
            if (round == 0)
            {
                assertTrue(c.status().contains("infobase=IbNameQ7X"));
                assertTrue(c.stop(() -> null).contains("byte-exactly"));
            }
            else assertTrue(coverage, coverage.contains("status=stopped"));
        }
    }

    /** #1182: without the line, a rejection in a ZIP is located by its member, since offsets restart per member. */
    @Test public void aRejectionInAZipNamesItsMember() throws Exception
    {
        Path zip = temporary.newFile("two.log.zip").toPath();
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            for (String member : List.of("a.log", "b.log"))
            {
                out.putNextEntry(new ZipEntry(member));
                out.write("not-json\n".getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        var index = TechLogReader.read(zip, 1, 10, null, null);
        assertEquals(2, index.rejected);
        String errors = String.join(" ", index.errors);
        assertTrue(errors, errors.contains("two.log.zip!a.log:0 ") && errors.contains("two.log.zip!b.log:0 "));
    }

    /** #1182: a record rewritten under the same size and modification time is re-read without quoting it. */
    @Test public void aChangedRecordIsReReadWithoutItsContent() throws Exception
    {
        Path log = file(event("CALL", "782006") + "\n");
        var index = TechLogReader.read(log, 1, 10, null, null);
        var modified = Files.getLastModifiedTime(log);
        Files.writeString(log, event("CALL", "Q7X006") + "\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(log, modified);
        try (var reads = new TechLogReader.ReadSession(1, 10))
        {
            reads.read(index.events.get(0).pointer());
            fail("a changed record must not be read");
        }
        catch (IOException e)
        {
            assertFalse(e.getMessage(), e.getMessage().contains("Q7X"));
            assertTrue(e.getMessage(), e.getMessage().contains(log.getFileName() + ":0 (not a JSON technological-log record (NumberFormatException)). Repeat summary"));
        }
        var again = TechLogReader.read(log, 1, 10, null, null);
        assertEquals("the repeated summary reads the file again", 0, again.events.size());
        assertEquals(1, again.rejected);
    }

    /** A cached index is shared by the summaries of one path; each keeps the capture manifest it was answered with. */
    @Test public void aCachedSummaryKeepsTheManifestItWasAnsweredWith() throws Exception
    {
        Path log = file(event("EXCP", "1") + "\n");
        Path manifest = log.resolveSibling("edt-mcp-capture.json");
        Files.writeString(manifest, ownManifest().toString(), StandardCharsets.UTF_8);
        var first = TechLogReader.read(log, 1, 10, null, null);
        Files.delete(manifest);
        var second = TechLogReader.read(log, 1, 10, null, null);
        String before = TechLogAnalysis.coverage(first), after = TechLogAnalysis.coverage(second);
        assertTrue(before, before.contains("Capture settings: ") && before.contains("Not enabled by profile errors"));
        assertTrue(after, after.contains("No capture manifest") && !after.contains("Capture settings: "));
    }

    /** A link followed by {@code ..} is read where the OS resolves it, not where its text points. */
    @Test public void aLinkFollowedByParentIsReadWhereTheSystemResolvesIt() throws Exception
    {
        // Windows removes .. from the text before it follows links, so there both spellings name one file.
        org.junit.Assume.assumeFalse(System.getProperty("os.name", "").startsWith("Windows"));
        Path root = temporary.newFolder().toPath();
        Path target = Files.createDirectories(root.resolve("other").resolve("child"));
        Path base = Files.createDirectories(root.resolve("base"));
        Path link = base.resolve("link");
        try
        {
            Files.createSymbolicLink(link, target);
        }
        catch (UnsupportedOperationException | IOException | SecurityException e)
        {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        Files.writeString(root.resolve("other").resolve("x.log"), event("EXCP", "1") + "\n" + event("CALL", "1") + "\n",
            StandardCharsets.UTF_8);
        Files.writeString(base.resolve("x.log"), event("CALL", "1") + "\n", StandardCharsets.UTF_8);
        var index = TechLogReader.read(link.resolve("..").resolve("x.log"), 1, 10, null, null);
        assertEquals(2, index.events.size());
        assertEquals(root.resolve("other").resolve("x.log").toRealPath(), index.sources.get(0).file());
    }

    /** A link named like an archive is read as one, wherever its target lives and whatever the target is named. */
    @Test public void anArchiveGivenThroughALinkIsReadAsAnArchive() throws Exception
    {
        Path root = temporary.newFolder().toPath();
        Path blob = Files.createDirectories(root.resolve("objects")).resolve("blob");
        try (var out = new ZipOutputStream(Files.newOutputStream(blob)))
        {
            out.putNextEntry(new ZipEntry("a.log"));
            out.write((event("EXCP", "1") + "\n").getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Path link = root.resolve("capture.log.zip");
        try
        {
            Files.createSymbolicLink(link, blob);
        }
        catch (UnsupportedOperationException | IOException | SecurityException e)
        {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        var index = TechLogReader.read(link, 1, 10, null, null);
        assertEquals(index.errors.toString(), 1, index.events.size());
        assertEquals("a.log", index.sources.get(0).member());
    }

    /** The capture manifest is the one beside the file the caller named, not beside a link's target. */
    @Test public void aLogGivenThroughALinkUsesTheManifestBesideTheLink() throws Exception
    {
        Path root = temporary.newFolder().toPath();
        Path blob = Files.createDirectories(root.resolve("objects")).resolve("blob");
        Files.writeString(blob, event("EXCP", "1") + "\n", StandardCharsets.UTF_8);
        Path run = Files.createDirectories(root.resolve("run"));
        Path link = run.resolve("capture.log");
        try
        {
            Files.createSymbolicLink(link, blob);
        }
        catch (UnsupportedOperationException | IOException | SecurityException e)
        {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        Files.writeString(run.resolve("edt-mcp-capture.json"), ownManifest().toString(), StandardCharsets.UTF_8);
        for (int read = 0; read < 2; read++) // a miss, then a cache hit
        {
            String coverage = TechLogAnalysis.coverage(TechLogReader.read(link, 1, 10, null, null));
            assertTrue(coverage, coverage.contains("Capture settings: "));
        }
    }

    @Test public void aRelativePathIsRefused() throws Exception
    {
        Path log = file(event("EXCP", "1") + "\n");
        org.junit.Assume.assumeTrue(log.getRoot().equals(Path.of("").toAbsolutePath().getRoot()));
        Path relative = Path.of("").toAbsolutePath().relativize(log);
        try
        {
            TechLogReader.read(relative, 1, 10, null, null);
            fail(relative.toString());
        }
        catch (IOException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("must be an existing file or directory"));
        }
    }

    /** Two spellings of one file share its cached scan, so forgetting the file reaches both. */
    @Test public void aFileReadUnderAnotherSpellingSharesItsCachedScan() throws Exception
    {
        Path log = file(event("EXCP", "1") + "\n");
        Path detour = log.getParent().resolve("..").resolve(log.getParent().getFileName()).resolve(log.getFileName());
        var direct = TechLogReader.read(log, 1, 10, null, null);
        assertSame(direct.sources, TechLogReader.read(detour, 1, 10, null, null).sources);
        assertEquals(log.toRealPath(), direct.sources.get(0).file());
    }

    @Test public void completeLastLineWithoutNewlineIsAccepted() throws Exception
    { assertEquals(1, TechLogReader.read(file(event("CALL", "1")), 1, 10, null, null).events.size()); }

    @Test public void zipDiscoveryRefusesAboveMemberCapWithoutEnumeratingPastIt() throws Exception
    {
        Path zip = temporary.newFile("too-many.log.zip").toPath();
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            for (int n = 0; n < 50_002; n++)
            { out.putNextEntry(new ZipEntry(n + ".log")); out.closeEntry(); }
        }
        try { TechLogReader.sources(zip); fail("Oversized archive must be refused"); }
        catch (IOException e) { assertTrue(e.getMessage().contains("discovery budget")); }

        var consumed = new java.util.concurrent.atomic.AtomicInteger();
        var entries = new java.util.Enumeration<ZipEntry>()
        {
            @Override public boolean hasMoreElements() { return consumed.get() < 50_002; }
            @Override public ZipEntry nextElement() { return new ZipEntry(consumed.getAndIncrement() + ".log"); }
        };
        var hook = TechLogReader.class.getDeclaredMethod("zipSources", Path.class, Path.class, long.class,
            long.class, long.class, java.util.Enumeration.class, List.class);
        hook.setAccessible(true);
        try { hook.invoke(null, zip, zip, 0L, 0L, Long.MAX_VALUE, entries, new ArrayList<>()); fail(); }
        catch (java.lang.reflect.InvocationTargetException e) { assertTrue(e.getCause() instanceof IOException); }
        assertEquals("Discovery must stop before fetching another member", 50_000, consumed.get());

        consumed.set(0);
        try { hook.invoke(null, zip, zip, 0L, 0L, System.nanoTime() - 1, entries, new ArrayList<>()); fail(); }
        catch (java.lang.reflect.InvocationTargetException e) { assertTrue(e.getCause() instanceof IOException); }
        assertEquals("Expired discovery must not fetch a member", 0, consumed.get());
    }

    @Test public void zipIgnoresManifestAndOtherNonLogMembers() throws Exception
    {
        Path zip = temporary.newFile("filtered.log.zip").toPath();
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            for (String name : List.of("node/events.LOG.1", "edt-mcp-capture.json", "notes.txt"))
            {
                out.putNextEntry(new ZipEntry(name));
                out.write((name.endsWith(".1") ? event("CALL", "1") + "\n" : "{\"profile\":\"errors\"}\n")
                    .getBytes(StandardCharsets.UTF_8)); out.closeEntry();
            }
        }
        var index = TechLogReader.read(zip, 1, 10, null, null);
        assertEquals(1, index.events.size()); assertEquals(0, index.rejected);
        assertEquals(1, index.sources.size());
    }

    @Test public void zipMemberDirectoriesKeepNodesApart() throws Exception
    {
        Path zip = temporary.newFile("nodes.zip").toPath();
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            for (String name : List.of("nodeA/rphost_42/26111612.log", "nodeB/rphost_42/26111612.log"))
            {
                out.putNextEntry(new ZipEntry(name));
                out.write((event("CALL", "1000") + "\n").getBytes(StandardCharsets.UTF_8)); out.closeEntry();
            }
        }
        var events = TechLogReader.read(zip, 1, 10, null, null).events;
        assertEquals(2, events.size());
        assertEquals("42", events.get(0).pid()); assertEquals("42", events.get(1).pid());
        assertNotEquals(events.get(0).node(), events.get(1).node());
        assertNotEquals(events.get(0).scope(), events.get(1).scope());
    }

    @Test public void multilineProcessDescriptionStillMarksACrash() throws Exception
    {
        var index = TechLogReader.read(file(event("PROC", "0").replace("}",
            ",\"Func\":\"Crash\",\"Descr\":\"Abnormal termination\\nStack trace\"}") + "\n"), 1, 10, null, null);
        assertTrue(TechLogAnalysis.ranked(index).stream().anyMatch(g -> g.problem.equals("process-crashes")));
    }

    @Test public void sqlNormalizationPreservesBinaryPlusAndMinus()
    {
        assertEquals("select amount -?", TechLogAnalysis.normalizeSql("SELECT amount -1"));
        assertEquals("select amount +?", TechLogAnalysis.normalizeSql("SELECT amount +1"));
        assertNotEquals(TechLogAnalysis.normalizeSql("SELECT amount -1"), TechLogAnalysis.normalizeSql("SELECT amount +1"));
        assertEquals(TechLogAnalysis.normalizeSql("x = 1"), TechLogAnalysis.normalizeSql("x = 2"));
    }

    @Test public void coverageDoesNotClaimAbsenceWithUnfinishedTailOrRejectedRecords() throws Exception
    {
        Files.writeString(temporary.getRoot().toPath().resolve("edt-mcp-capture.json"), ownManifest().toString());
        for (String tail : List.of("{\"name\":\"EXCP\",\"ts\":", "not-json\n"))
        {
            var index = TechLogReader.read(file(event("CALL", "1") + "\n" + tail), 1, 10, null, null);
            assertEquals(1, index.events.size());
            String coverage = TechLogAnalysis.coverage(index);
            assertFalse(coverage, coverage.contains("none occurred"));
            assertTrue(coverage, coverage.contains(tail.endsWith("\n") ? "rejected records" : "unfinished tail"));
            assertTrue(coverage, coverage.contains("EXCP"));
        }
    }

    @Test public void semanticErrorOnFinalCompleteJsonIsCorruptNotIncomplete() throws Exception
    {
        var i = TechLogReader.read(file(event("CALL", "-1")), 1, 10, null, null);
        assertEquals(1, i.rejected); assertEquals(0, i.incompleteTail);
    }

    @Test public void hugeQueriesAreClippedInSummaryAndDetailsButKeptInExportSource() throws Exception
    {
        // IRP produced 50 KB statements; 15 summary rows came to 413k characters.
        String sql = "select t1._fld1 from _reference1 t1 where t1._fld2 = " + "x".repeat(50_000);
        StringBuilder log = new StringBuilder();
        for (int n = 0; n < 30; n++)
            log.append(event("SDBL", "" + (5_000_000 + n)).replace("}", ",\"Sdbl\":\"" + sql + "\",\"Context\":\"" + "c".repeat(9000) + "\"}")).append('\n');
        var i = TechLogReader.read(file(log.toString()), 8, 10, null, null);
        assertEquals(30, i.events.size());
        String summary = TechLogAnalysis.summary(i, 15, 0);
        assertTrue("summary chars " + summary.length(), summary.length() < 20_000);
        assertTrue(summary, summary.contains("chars; full text: manage_tech_log mode=export]"));
        String group = i.groups.keySet().iterator().next();
        String details = TechLogEventTable.renderEvents(TechLogAnalysis.details(i, group), 100, 0);
        assertTrue("details chars " + details.length(), details.length() < TechLogAnalysis.MAX_OUTPUT_CHARS + 20_000);
        assertTrue(details, details.contains("Output budget reached after ") && details.contains("continue with offset="));
        try (var reads = new TechLogReader.ReadSession(8, 10))
        { assertEquals(sql, TechLogReader.get(reads.read(i.events.get(0).pointer()), "Sdbl")); }
    }

    @Test public void platformRepeatedPropertiesAreKeptNotRejected() throws Exception
    {
        // Verbatim shapes from an 8.3.25 file infobase capture.
        var i = TechLogReader.read(file(
            "{\"ts\":\"2026-11-16T07:40:09.195012\",\"duration\":\"10\",\"name\":\"SDBL\",\"depth\":\"1\",\"level\":\"DEBUG\",\"process\":\"1cv8c\","
                + "\"OSThread\":\"3612\",\"Usr\":\"DefUser\",\"Trans\":\"0\",\"Func\":\"Transaction\",\"Func\":\"CommitTransaction\"}\n"
            + "{\"ts\":\"2026-11-16T07:38:11.326002\",\"duration\":\"93002\",\"name\":\"CONN\",\"depth\":\"0\",\"level\":\"INFO\",\"process\":\"1cv8c\","
                + "\"OSThread\":\"25580\",\"t:clientID\":\"3\",\"t:clientID\":\"3\",\"Calls\":\"3\"}\n"), 1, 10, null, null);
        assertEquals(0, i.rejected); assertEquals(2, i.events.size());
        try (var reads = new TechLogReader.ReadSession(1, 10))
        {
            var sdbl = i.events.stream().filter(e -> e.name().equals("SDBL")).findFirst().orElseThrow();
            var conn = i.events.stream().filter(e -> e.name().equals("CONN")).findFirst().orElseThrow();
            assertEquals("Transaction, CommitTransaction", TechLogReader.get(reads.read(sdbl.pointer()), "Func"));
            assertEquals("3", TechLogReader.get(reads.read(conn.pointer()), "t:clientID"));
        }
    }

    @Test public void numericValuesAndDuplicateCaseInsensitiveNamesAreRejected() throws Exception
    {
        var i = TechLogReader.read(file(event("CALL", "1").replace("\"duration\":\"1\"", "\"duration\":1") + "\n"
            + event("CALL", "1").replace("}", ",\"NAME\":\"EXCP\"}") + "\n"), 1, 10, null, null);
        assertEquals(2, i.rejected); assertTrue(i.events.isEmpty());
    }

    @Test public void negativeAndOverflowDurationRejectedButNegativeMemoryAllowed() throws Exception
    {
        var i = TechLogReader.read(file(event("CALL", "-1") + "\n" + event("CALL", "9999999999999999999")
            + "\n" + event("CALL", "1").replace("}", ",\"Memory\":\"-42\"}") + "\n"), 1, 10, null, null);
        assertEquals(2, i.rejected); assertEquals(1, i.events.size());
    }

    @Test public void textFormatRefusesWithJsonConfigurationFix() throws Exception
    {
        try { TechLogReader.read(file("\ufeff59:44.456200-2840,CALL,5,process=rphost\n"), 1, 10, null, null); fail(); }
        catch (TechLogReader.TextFormatException e)
        { assertTrue(e.getMessage().contains("format=\"json\"")); assertTrue(e.getMessage().contains("manage_tech_log")); }
    }

    @Test public void modernIsoTextFormatAlsoRefuses() throws Exception
    {
        try { TechLogReader.read(file("2023-08-01T15:01:45.259000-14998,SCALL,0,level=INFO\n"), 1, 10, null, null); fail(); }
        catch (TechLogReader.TextFormatException e) { assertTrue(e.getMessage().contains("format=\"json\"")); }
    }

    @Test public void zipPointerSessionReusesPrefixAndEnforcesExpandedByteAndTimeBudgets() throws Exception
    {
        Path zip = temporary.newFile("prefix.log.zip").toPath();
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            out.putNextEntry(new ZipEntry("events.log"));
            out.write(((event("EXCP", "1") + "\n").repeat(20000)).getBytes(StandardCharsets.UTF_8)); out.closeEntry();
        }
        var i = TechLogReader.read(zip, 4, 10, null, null);
        try (var reads = new TechLogReader.ReadSession(1, 10))
        {
            try { reads.read(i.events.get(i.events.size() - 1).pointer()); fail(); }
            catch (IOException e) { assertTrue(e.getMessage().contains("zip prefixes included")); assertTrue(e.getMessage().contains("readBudgetMb")); }
        }
        try (var reads = new TechLogReader.ReadSession(4, 10))
        {
            for (var event : i.events) assertEquals("EXCP", reads.read(event.pointer()).get("name"));
        }
        try (var reads = new TechLogReader.ReadSession(4, 0))
        {
            try { reads.read(i.events.get(0).pointer()); fail(); }
            catch (IOException e) { assertTrue(e.getMessage().contains("No complete result")); }
        }
    }

    @Test public void unsupportedForeignEncodingRefusesBeforeWriting() throws Exception
    {
        byte[] original = "<?xml version=\"1.0\" encoding=\"windows-1251\"?><config xmlns=\"http://v8.1c.ru/v8/tech-log\"/>"
            .getBytes(java.nio.charset.Charset.forName("windows-1251"));
        try { TechLogConfig.insert(original, TechLogConfig.xml(options(temporary.getRoot().toPath()), "test")); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("UTF-8")); }
    }

    @Test public void zipIsReadInPlaceAndPointersReadIndividualMembers() throws Exception
    {
        Path zip = temporary.newFile("archive.log.zip").toPath();
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            for (String name : List.of("one.log", "two.log"))
            { output.putNextEntry(new ZipEntry(name)); output.write(("\ufeff" + event("EXCP", "1") + "\n").getBytes(StandardCharsets.UTF_8)); output.closeEntry(); }
        }
        var i = TechLogReader.read(zip, 1, 10, null, null);
        assertEquals(2, i.events.size()); assertEquals(1, i.files);
        assertNotEquals(i.events.get(0).id(), i.events.get(1).id());
        assertEquals("EXCP", TechLogReader.reread(i.events.get(1).pointer()).get("name"));
        assertEquals(1, zip.getParent().toFile().list().length);
    }

    @Test public void readBudgetReportsExplicitPartialProgress() throws Exception
    {
        var i = TechLogReader.read(file((event("CALL", "1") + "\n").repeat(20000)), 1, 10, null, null);
        assertTrue(i.limited); assertTrue(i.bytesRead < i.totalBytes);
        String out = TechLogAnalysis.header(i); assertTrue(out.contains("INCOMPLETE")); assertTrue(out.contains("of"));
        assertTrue(out, out.contains("Read budget of 1 MB reached; raise get_tech_log readBudgetMb"));
        assertFalse(out, out.contains("index cap") || out.contains("Time budget"));
    }

    @Test public void fixedEventCapSaysRaisingTheByteBudgetDoesNotHelp()
    {
        var index = new TechLogReader.Index();
        index.events.addAll(java.util.Collections.nCopies(TechLogReader.MAX_EVENTS, null));
        String reason = TechLogReader.limitReason(index, Long.MAX_VALUE, Long.MAX_VALUE);
        assertTrue(reason, reason.contains("Fixed index cap of 200000 events") && reason.contains("does not lift it"));
        assertTrue(reason, reason.contains("from/to"));
    }

    @Test public void maxedBudgetsDoNotAskToBeRaised()
    {
        var index = new TechLogReader.Index();
        index.bytesRead = TechLogReader.MAX_BUDGET_MB * 1048576L;
        String bytes = TechLogReader.limitReason(index, index.bytesRead, Long.MAX_VALUE);
        assertTrue(bytes, bytes.startsWith("Read budget of 512 MB reached; narrow from/to"));
        index.bytesRead = 0; index.budgetSeconds = TechLogReader.MAX_BUDGET_SECONDS;
        String time = TechLogReader.limitReason(index, Long.MAX_VALUE, 0);
        assertTrue(time, time.startsWith("Time budget reached; narrow from/to"));
        assertFalse(bytes + time, (bytes + time).contains("raise"));
    }

    @Test public void hourFilesEndedBeforeFromAreSkippedWithoutSpendingBudget() throws Exception
    {
        Path directory = temporary.newFolder("window").toPath();
        Files.createDirectories(directory.resolve("rphost_1")); Files.createDirectories(directory.resolve("rphost_2"));
        String old = event("CALL", "1").replace("23:43:10", "22:40:00");
        Path hour22 = directory.resolve("rphost_1/26111522.log");
        Files.writeString(hour22, (old + "\n").repeat(3000));
        Files.writeString(directory.resolve("rphost_2/26111523.log"), event("EXCP", "1") + "\n");
        var i = TechLogReader.read(directory, 1, 10, "2026-11-15T23:43:00", null);
        assertFalse(i.limitReason, i.limited);
        assertEquals(1, i.skippedFiles); assertEquals(1, i.events.size()); assertTrue("" + i.bytesRead, i.bytesRead < 1000);
        assertEquals("EXCP", i.events.get(0).name());
        assertTrue(TechLogAnalysis.header(i).contains("1 file(s) of hours ended before from skipped unread"));
        // A 'from' inside the file's hour keeps it.
        assertEquals(0, TechLogReader.read(directory, 1, 10, "2026-11-15T22:59:00", null).skippedFiles);
        // A tail event outside the named hour means the file does not follow the layout: read it.
        String late = event("EXCP", "1").replace("23:43:10", "23:45:00");
        Files.writeString(hour22, (old + "\n").repeat(3000) + late + "\n");
        var kept = TechLogReader.read(directory, 1, 10, "2026-11-15T23:43:00", null);
        assertEquals(0, kept.skippedFiles); assertEquals(2, kept.events.size());
    }

    /** Only the platform's hourly name bounds a file's events; any other file is read in full, in any line order. */
    @Test public void filesWithoutAnHourNameAreAlwaysRead() throws Exception
    {
        Path directory = temporary.newFolder("unsorted").toPath();
        String inWindow = event("EXCP", "1").replace("23:43:10", "23:45:00");
        String old = event("CALL", "1").replace("23:43:10", "23:40:00");
        Files.writeString(directory.resolve("1cv8c_21040.log"), inWindow + "\n" + (old + "\n").repeat(3000));
        var i = TechLogReader.read(directory, 1, 10, "2026-11-15T23:43:00", null);
        assertEquals(0, i.skippedFiles);
        assertEquals(1, i.events.size()); assertEquals("EXCP", i.events.get(0).name());
        assertEquals(java.time.LocalDateTime.of(2026, 11, 15, 22, 0), TechLogReader.namedHour("26111522.log"));
        assertEquals(null, TechLogReader.namedHour("1cv8c_21040.log"));
        assertEquals(null, TechLogReader.namedHour("26111522.log.1"));
        assertEquals(null, TechLogReader.namedHour("26133099.log"));
    }

    @Test public void bomOnlyFreshLogIsEmptyNotAnIncompleteTail() throws Exception
    {
        Path directory = temporary.newFolder("fresh").toPath();
        Files.write(directory.resolve("dbgs_1.log"), new byte[] { (byte)0xef, (byte)0xbb, (byte)0xbf });
        Files.writeString(directory.resolve("rphost_2.log"), event("EXCP", "1") + "\n");
        var i = TechLogReader.read(directory, 1, 10, null, null);
        assertEquals(0, i.incompleteTail); assertEquals(0, i.rejected); assertEquals(1, i.events.size());
    }

    @Test public void linesSpanningReadChunksKeepExactPointersAndOversizedLinesAreRejected() throws Exception
    {
        String wide = event("CALL", "1").replace("\"name\"", "\"Context\":\"" + "x".repeat(70_000) + "\",\"name\"");
        String huge = "{\"pad\":\"" + "y".repeat(4 * 1024 * 1024 + 10) + "\"}";
        Path log = file(wide + "\n" + huge + "\n" + event("EXCP", "1") + "\n");
        var i = TechLogReader.read(log, 16, 10, null, null);
        assertEquals(2, i.events.size()); assertEquals(1, i.rejected); assertEquals(0, i.incompleteTail);
        assertTrue(i.errors.get(0), i.errors.get(0).contains("exceeds 4 MB"));
        assertEquals(Files.size(log), i.bytesRead);
        assertEquals("x".repeat(70_000), TechLogReader.reread(i.events.get(0).pointer()).get("Context"));
        assertEquals("EXCP", TechLogReader.reread(i.events.get(1).pointer()).get("name"));
    }

    /** Pins the tokenizer at tricky starts: tokens inside identifiers, look-behinds, quotes and temp tables. */
    @Test public void normalizationFindsTokensAtEveryPossibleStart()
    {
        assertEquals("select abc? from t", TechLogAnalysis.normalizeSql("SELECT abc12345678-1234-1234-1234-123456789012 FROM t"));
        assertEquals("select ?, ?, ?, ?, [a]]b], \"q\"\"r\"",
            TechLogAnalysis.normalizeSql("SELECT $tag$ 42 $tag$, $$x$$, @P1, &Param, [a]]b], \"q\"\"r\""));
        assertEquals("select ? ,? from #temp1 join #temp2 x", TechLogAnalysis.normalizeSql(
            "  Select\t1.5e-3 ,7 /* c */ -- tail\n FROM   #tt12 JOIN #T0123456789ABCDEF0123456789abcdef x"));
        assertEquals("? ? fld75:0123456789abcdef0123456789abcdef", TechLogAnalysis.normalizeSql(
            "deadbeef-dead-beef-dead-beefdeadbeef 75:0123456789abcdef0123456789ABCDEF fld75:0123456789abcdef0123456789abcdef"));
        assertEquals("where x? = fld? and n=?", TechLogAnalysis.normalizeSql("WHERE x0x1F = fld0X2a AND n=N'it''s'"));
        assertEquals("unterminated 'abc and \"q", TechLogAnalysis.normalizeSql("unterminated 'abc and \"q"));
        assertEquals("x", TechLogAnalysis.normalizeSql("x\nParameters: p1=1"));
    }

    @Test public void sdblReferenceLiteralsShareOneGroup()
    {
        String a = TechLogAnalysis.normalizeSql("select fld1 from inforg7 where fld7233 = 75:b87dd00b46da9dfc11f1e01048eed46d");
        String b = TechLogAnalysis.normalizeSql("select fld1 from inforg7 where fld7233 = 75:0a1b2c3d4e5f60718293a4b5c6d7e8f9");
        assertEquals("select fld1 from inforg7 where fld7233 = ?", a);
        assertEquals(a, b);
        // File-infobase temp tables are #t + 32 hex per execution.
        assertEquals("drop table #temp1", TechLogAnalysis.normalizeSql("drop table #t44dce59405d24d398f1aba4dce970708"));
        assertEquals(TechLogAnalysis.normalizeSql("select x into #te15cecbef3f1493d88a8507a80629031 from #t9722a9dadeab4053803d3ee553443a1a"),
            TechLogAnalysis.normalizeSql("select x into #tc1699baf418c4344b00fb7d5fa36feb7 from #t5c58ece0c80b4d978d1cfcb135e74250"));
    }

    @Test public void sizeRotationsAreDiscoveredAndProducerIdentitySpansFiles() throws Exception
    {
        Path directory = temporary.newFolder("rotations").toPath();
        Files.writeString(directory.resolve("rphost_42.log.1"), event("CALL", "1") + "\n");
        Path zip = directory.resolve("rphost_42.log.2.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)))
        { out.putNextEntry(new ZipEntry("rphost_42.log.2")); out.write((event("EXCP", "1") + "\n").getBytes(StandardCharsets.UTF_8)); out.closeEntry(); }
        var i = TechLogReader.read(directory, 1, 10, null, null);
        assertEquals(2, i.events.size()); assertEquals("42", i.events.get(0).pid());
        assertEquals(i.events.get(0).scope(), i.events.get(1).scope());
    }

    @Test public void elapsedTimeBudgetIsExplicitEvenBeforeFirstEvent() throws Exception
    {
        var i = TechLogReader.read(file(event("CALL", "1") + "\n"), 1, 0, null, null);
        assertTrue(i.limited); assertEquals(0, i.events.size()); assertTrue(TechLogAnalysis.header(i).contains("Read 0.000 of"));
        assertTrue(i.limitReason, i.limitReason.startsWith("Time budget reached; raise get_tech_log readBudgetSeconds"));
    }

    @Test public void directoryDiscoveryIsBudgetedAndNeverInventsTotalBytes() throws Exception
    {
        Path directory = temporary.newFolder("inventory").toPath();
        Files.writeString(directory.resolve("one.log"), event("CALL", "1") + "\n");
        try { TechLogReader.read(directory, 1, 0, null, null); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("total MB is not yet known")); assertTrue(e.getMessage().contains("file/subdirectory")); }
    }

    @Test public void timeFilterRetainsIntersectingParents() throws Exception
    {
        var i = TechLogReader.read(file(event("CALL", "5000000") + "\n"), 1, 10,
            "2026-11-15T23:43:06", "2026-11-15T23:43:07");
        assertEquals(1, i.events.size());
    }

    @Test public void cacheInvalidatesOnSizeAndMtimeAndPointersRefuseStaleFile() throws Exception
    {
        Path p = file(event("CALL", "1") + "\n"); var before = TechLogReader.read(p, 1, 10, null, null);
        assertSame(before.sources, TechLogReader.read(p, 1, 10, null, null).sources);
        Files.writeString(p, event("EXCP", "1") + "\n" + event("CALL", "1") + "\n");
        var after = TechLogReader.read(p, 1, 10, null, null); assertNotSame(before.sources, after.sources); assertEquals(2, after.events.size());
        try { TechLogReader.reread(before.events.get(0).pointer()); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("Repeat summary")); }
    }

    @Test public void sqlNormalizesParametersLiteralsCommentsAndTempNumbersWithoutMergingTableRoles()
    {
        assertEquals(TechLogAnalysis.normalizeSql("SELECT * FROM #tt123 a JOIN #tt456 b ON a.x=b.x WHERE x=1 AND y='one' AND z=@P1"),
            TechLogAnalysis.normalizeSql("select * from #tt9 a join #tt10 b on a.x=b.x where x=2 and y='two' and z=@P2"));
        assertNotEquals(TechLogAnalysis.normalizeSql("select * from #tt1 a join #tt1 b on a.x=b.x"),
            TechLogAnalysis.normalizeSql("select * from #tt1 a join #tt2 b on a.x=b.x"));
        assertEquals("select ?", TechLogAnalysis.normalizeSql("SELECT 'can''t' -- comment\n/* test */\nParameters: @P1=42"));
        assertEquals("select ?", TechLogAnalysis.normalizeSql("SELECT $tag$literal 42$tag$"));
        assertNotEquals(TechLogAnalysis.normalizeSql("select \"MixedCase\""), TechLogAnalysis.normalizeSql("select \"mixedcase\""));
    }

    @Test public void groupsRankingStableIdsAndNormalProcessIsNotACrash() throws Exception
    {
        var i = TechLogReader.read(root().resolve("tests/fixtures/tech-log/synthetic.log"), 1, 10, null, null);
        assertEquals(15, i.events.size()); assertEquals(0, i.rejected);
        var ranked = TechLogAnalysis.ranked(i); assertEquals("process-crashes", ranked.get(0).problem);
        assertEquals(1, ranked.get(0).occurrences.size());
        var sql = ranked.stream().filter(g -> g.problem.equals("slow-db") && g.key.startsWith("DBV8DBENG")).findFirst().orElseThrow();
        assertEquals(2, sql.occurrences.size()); assertEquals(3000000, sql.totalUs, 0); assertEquals(2000000, sql.maxUs);
        assertEquals(2, ranked.stream().filter(g -> g.problem.equals("exceptions")).findFirst().orElseThrow().occurrences.size());
        assertTrue("Documented Sdbl property must contribute platform-query groups", ranked.stream()
            .anyMatch(g -> g.problem.equals("slow-db") && g.key.startsWith("SDBL: select")));
        assertEquals(sql.id, TechLogAnalysis.hash(sql.problem + ":" + sql.key));
        assertTrue(TechLogAnalysis.summary(i, 1, 0).contains("showing 1-1 of"));
    }

    @Test public void guidsAreOneLiteralInGroupingKeys()
    {
        assertEquals(TechLogAnalysis.normalizeSql("9db1fa37-b455-4f3f-b8dd-7de0ea7d6da3: file not found"),
            TechLogAnalysis.normalizeSql("12345678-ba49-4321-ac67-fcd6f2180121: file not found"));
        assertEquals("?: file not found", TechLogAnalysis.normalizeSql("9db1fa37-b455-4f3f-b8dd-7de0ea7d6da3: file not found"));
    }

    @Test public void coverageExplainsAbsentWithAndWithoutManifest() throws Exception
    {
        var i = TechLogReader.read(file(event("EXCP", "1") + "\n"), 1, 10, null, null);
        assertTrue(TechLogAnalysis.coverage(i).contains("capture enablement unknown"));
        i = i.with(new TechLogReader.Capture(TechLogCapture.Manifest.parse(ownManifest(), temporary.getRoot().toPath()),
            "Capture manifest: test"));
        String result = TechLogAnalysis.coverage(i);
        assertTrue(result.contains("Not enabled by profile errors")); assertTrue(result.contains("Enabled, none occurred"));
        assertTrue(result, result.contains("- Present: EXCP 1")); assertTrue(result.contains("Absent ≠ no problem"));
        i.limited = true; assertTrue(TechLogAnalysis.coverage(i).contains("before the scan stopped"));
    }

    @Test public void chainHasParentNestedSqlAndObservedDbmsSourceAndExplicitLimits() throws Exception
    {
        var i = TechLogReader.read(root().resolve("tests/fixtures/tech-log/synthetic.log"), 1, 10, null, null);
        var victim = i.events.stream().filter(e -> !e.lkpid().isBlank()).findFirst().orElseThrow();
        var chain = TechLogAnalysis.chain(i, victim.id());
        assertTrue(chain.events().stream().anyMatch(e -> e.name().equals("CALL")));
        assertTrue(chain.events().stream().anyMatch(e -> e.name().equals("SDBL")));
        assertTrue(chain.events().stream().anyMatch(e -> e.dbpid().equals("23")));
        assertTrue(chain.completeness().contains("Observed DBMS source"));
        assertTrue(chain.completeness().contains("other node not collected"));
        assertTrue(chain.completeness().contains("duration filtering"));
        assertTrue(TechLogEventTable.renderEvents(chain.events(), 1, 1).contains("next page: offset=2"));
    }

    @Test public void chainWithoutParentAndWithoutIdentityDoesNotJoinUnrelatedEvents() throws Exception
    {
        var i = TechLogReader.read(file(event("EXCP", "1") + "\n" + event("CALL", "5000000") + "\n"), 1, 10, null, null);
        var chain = TechLogAnalysis.chain(i, i.events.get(0).id());
        assertTrue(chain.completeness().contains("missing parent"));
        assertTrue(chain.events().isEmpty() || chain.events().size() == 1);
    }

    @Test public void everyKnowledgeEntryHasSourceAndProfilesAndProblemsResolve()
    {
        for (String category : List.of("events", "properties", "profiles", "problems", "gotchas", "elements"))
            for (var item : TechLogKnowledge.entries(category).entrySet())
            {
                var entry = item.getValue().getAsJsonObject();
                assertTrue(category + ":" + item.getKey(), entry.getAsJsonArray("sources").size() > 0);
                entry.getAsJsonArray("sources").forEach(source -> {
                    String url = source.getAsJsonObject().get("url").getAsString();
                    assertTrue(url.startsWith("https://") || url.startsWith("http://"));
                    assertTrue(source.getAsJsonObject().get("tag").getAsString().startsWith("["));
                });
            }
        for (String profile : TechLogKnowledge.entries("profiles").keySet())
            for (String event : TechLogKnowledge.events(profile)) assertNotNull(TechLogKnowledge.entry("events", event));
        for (String profile : List.of("errors", "slow-calls", "db", "locks"))
            assertTrue("Scenario must include the complete " + profile + " event set",
                TechLogKnowledge.events("scenario").containsAll(TechLogKnowledge.events(profile)));
        for (String problem : TechLogAnalysis.PROBLEMS) assertNotNull(TechLogKnowledge.entry("problems", problem));
        for (String event : List.of("MEM", "LEAKS", "SCRIPTCIRCREFS"))
            assertFalse(TechLogKnowledge.entry("events", event).getAsJsonArray("generatingElements").isEmpty());
        assertTrue(TechLogKnowledge.describe("events", "mem").contains("mem"));
        try { TechLogKnowledge.entry("events", "TDEADLOK"); fail(); }
        catch (IllegalArgumentException e) { assertTrue(e.getMessage().contains("TDEADLOCK")); }
    }

    private static final Map<String, List<String>> REQUIRED_KNOWLEDGE_FIELDS = Map.of(
        "events", List.of("meaning", "read", "badSigns", "traps", "fixes", "cost", "sources"),
        "properties", List.of("meaning", "read", "appearsIn", "sources"),
        "problems", List.of("meaning", "evidence", "investigate", "fixes", "traps", "profile", "sources"),
        "profiles", List.of("meaning", "read", "traps", "cost", "events", "thresholdMs", "historyHours", "sources"),
        "elements", List.of("meaning", "reason", "cost", "sources"),
        "gotchas", List.of("note", "sources"));

    private static List<String> knowledgeViolations(String category, JsonObject entries)
    {
        List<String> violations = new ArrayList<>();
        Map<String, Set<String>> owners = new HashMap<>();
        for (var item : entries.entrySet())
        {
            var entry = item.getValue().getAsJsonObject();
            String label = category + ":" + item.getKey();
            for (String field : REQUIRED_KNOWLEDGE_FIELDS.get(category))
            {
                var value = entry.get(field);
                if (value == null || value.isJsonNull()
                    || (value.isJsonPrimitive() && value.getAsString().isBlank())
                    || (value.isJsonArray() && value.getAsJsonArray().isEmpty()))
                    violations.add(label + " missing " + field);
            }
            for (var field : entry.entrySet())
                if (field.getValue().isJsonPrimitive() && field.getValue().getAsJsonPrimitive().isString())
                    owners.computeIfAbsent(field.getValue().getAsString(), key -> new HashSet<>()).add(item.getKey());
            for (String field : List.of("evidence", "read", "keyProperties"))
                if (entry.has(field) && entry.get(field).equals(entry.get("meaning")))
                    violations.add(label + " repeats meaning in " + field);
            if (entry.has("sources") && !entry.get("sources").isJsonArray())
                violations.add(label + " invalid sources");
            if (entry.has("sources") && entry.get("sources").isJsonArray())
                for (var source : entry.getAsJsonArray("sources"))
                {
                    try
                    {
                        var ref = source.getAsJsonObject();
                        URI url = URI.create(ref.get("url").getAsString());
                        if (!("http".equals(url.getScheme()) || "https".equals(url.getScheme()))
                            || url.getHost() == null || ref.get("tag").getAsString().isBlank())
                            violations.add(label + " invalid source");
                    }
                    catch (RuntimeException e) { violations.add(label + " invalid source"); }
                }
        }
        owners.forEach((value, ids) -> {
            if (ids.size() > 3) violations.add(category + " shared by " + ids.size() + ": " + value);
        });
        return violations;
    }

    @Test public void bundledKnowledgeHasSpecificSourcedRequiredFields()
    {
        List<String> violations = new ArrayList<>();
        for (String category : REQUIRED_KNOWLEDGE_FIELDS.keySet())
            violations.addAll(knowledgeViolations(category, TechLogKnowledge.entries(category)));
        assertTrue(String.join("\n", violations), violations.isEmpty());
    }

    @Test public void knowledgeRatchetRejectsBoilerplateCopiesMissingFieldsAndInvalidSources()
    {
        var entries = TechLogKnowledge.entries("events");
        for (String id : List.of("CALL", "SCALL", "SDBL", "TLOCK"))
            entries.getAsJsonObject(id).addProperty("read", "Repeated filler");
        var call = entries.getAsJsonObject("CALL");
        call.addProperty("evidence", call.get("meaning").getAsString());
        call.addProperty("keyProperties", call.get("meaning").getAsString());
        call.remove("fixes");
        call.getAsJsonArray("sources").get(0).getAsJsonObject().addProperty("url", "file:///local");
        entries.getAsJsonObject("SCALL").remove("sources");
        var violations = knowledgeViolations("events", entries);
        for (String expected : List.of("shared by 4", "repeats meaning in evidence", "repeats meaning in keyProperties",
            "missing fixes", "invalid source", "missing sources"))
            assertTrue(expected + ": " + violations, violations.stream().anyMatch(v -> v.contains(expected)));
        call.addProperty("read", call.get("meaning").getAsString());
        assertTrue(knowledgeViolations("events", entries).stream().anyMatch(v -> v.contains("repeats meaning in read")));
        call.add("sources", new com.google.gson.JsonArray());
        assertTrue(knowledgeViolations("events", entries).stream().anyMatch(v -> v.contains("CALL missing sources")));
    }

    @Test public void knowledgeDescriptionUsesOrderedParagraphsAndMarkdownSourceLinks()
    {
        String text = TechLogKnowledge.describe("events", "CALL");
        assertTrue(text.startsWith("## CALL\n\n"));
        assertTrue(text.contains("**Meaning:** "));
        assertTrue(text.indexOf("**Read:**") > text.indexOf("**Meaning:**"));
        assertTrue(text.indexOf("**Traps:**") > text.indexOf("**Fixes:**"));
        assertTrue(text.contains("- [doc](https://its.1c.ru/"));
        assertFalse(text.contains("[{\"tag\""));
        assertFalse(text.contains("| Field |"));
        assertFalse(text.contains("**Appears in:**"));
        assertTrue(TechLogKnowledge.describe("events", "MEM").contains("\\<mem/\\>"));
        assertTrue(TechLogKnowledge.describe("profiles", "db").contains("DBPOSTGRS"));
        assertTrue(TechLogKnowledge.describe("events", null).contains("JSON/placement"));
    }

    private TechLogCapture.Options options(Path location)
    { return new TechLogCapture.Options("db", location, 1234, List.of(), "A&B", true, true, 1, 100); }

    @Test public void configGenerationHasCorrectUnitsAndSiblingGeneratingElements() throws Exception
    {
        String xml = TechLogConfig.xml(options(temporary.getRoot().toPath().resolve("capture")), "test");
        assertTrue(xml.contains("property=\"durationus\" value=\"1234000\"")); assertFalse(xml.contains("property=\"duration\""));
        assertTrue(xml.contains("format=\"json\" placement=\"plain\"")); assertTrue(xml.contains("rotation=\"size\""));
        assertTrue(xml.contains("value=\"A&amp;B\"")); assertTrue(xml.indexOf("</log>") < xml.indexOf("<plansql"));
        assertTrue(xml.contains("<dbmslocks")); assertTrue(xml.contains(TechLogCapture.MARKER));
    }

    @Test public void foreignConfigInsertionAndRoundTripRestoreAreByteExactAcrossRestart() throws Exception
    {
        Path config = temporary.newFile("logcfg.xml").toPath();
        byte[] bytes = ("\ufeff<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n<config xmlns=\"http://v8.1c.ru/v8/tech-log\">\r\n"
            + "<!-- foreign --> <log location=\"D:/foreign\" history=\"2\"><event><eq property=\"name\" value=\"EXCP\"/></event></log>\r\n</config>\r\n").getBytes(StandardCharsets.UTF_8);
        Files.write(config, bytes);
        Path location = temporary.getRoot().toPath().resolve("capture");
        var c = new TechLogCapture(config, List.of()); String result = c.start(options(location), () -> null);
        assertTrue(result.contains("Config written"));
        String changed = Files.readString(config); assertTrue(changed.contains("foreign")); assertTrue(changed.contains(TechLogCapture.MARKER));
        assertTrue(c.status().contains("Waiting for pickup")); assertTrue(c.warning().contains("mode=stop"));
        var restarted = new TechLogCapture(config, List.of()); assertTrue(restarted.stop(() -> null).contains("byte-exactly"));
        assertArrayEquals(bytes, Files.readAllBytes(config));
        assertTrue(Files.readString(location.resolve("edt-mcp-capture.json")).contains("stopTime"));
        assertEquals("", restarted.warning());
    }

    @Test public void originalAbsenceIsRestoredAndForeignEditsRefuseStop() throws Exception
    {
        Path config = temporary.getRoot().toPath().resolve("logcfg.xml"); var c = new TechLogCapture(config, List.of());
        c.start(options(temporary.getRoot().toPath().resolve("capture")), () -> null);
        byte[] ours = Files.readAllBytes(config); Files.writeString(config, "foreign edit");
        try { c.stop(() -> null); fail(); } catch (IOException e) { assertTrue(e.getMessage().contains("foreign edits")); }
        assertEquals("foreign edit", Files.readString(config)); Files.write(config, ours);
        c.stop(() -> null); assertFalse(Files.exists(config));
    }

    @Test public void stopRemovesTheConfigDirectoryOnlyWhenStartCreatedIt() throws Exception
    {
        Path created = temporary.getRoot().toPath().resolve("new-conf");
        var c = new TechLogCapture(created.resolve("logcfg.xml"), List.of());
        c.start(options(temporary.getRoot().toPath().resolve("capture-new")), () -> null);
        c.stop(() -> null); assertFalse(Files.exists(created));
        Path existing = Files.createDirectories(temporary.getRoot().toPath().resolve("old-conf"));
        var d = new TechLogCapture(existing.resolve("logcfg.xml"), List.of());
        d.start(options(temporary.getRoot().toPath().resolve("capture-old")), () -> null);
        d.stop(() -> null); assertTrue(Files.isDirectory(existing));
    }

    @Test public void deniedStartLeavesNoConfigDirectory() throws Exception
    {
        Path conf = temporary.getRoot().toPath().resolve("conf");
        var capture = new TechLogCapture(conf.resolve("logcfg.xml"), List.of());
        assertEquals("denied", capture.start(options(temporary.getRoot().toPath().resolve("capture")), () -> "denied"));
        assertFalse(Files.exists(conf));
    }

    @Test public void deniedThenAllowedStartAndStopRemovesConfigDirectory() throws Exception
    {
        Path conf = temporary.getRoot().toPath().resolve("conf");
        var capture = new TechLogCapture(conf.resolve("logcfg.xml"), List.of());
        var o = options(temporary.getRoot().toPath().resolve("capture"));
        capture.start(o, () -> "denied"); capture.start(o, () -> null); capture.stop(() -> null);
        assertFalse(Files.exists(conf));
    }

    @Test public void failedStartAfterCreatingConfigDirectoryRemovesItWhenEmpty() throws Exception
    {
        Path conf = temporary.getRoot().toPath().resolve("conf");
        Path location = temporary.getRoot().toPath().resolve("capture");
        var capture = new TechLogCapture(conf.resolve("logcfg.xml"), List.of());
        try
        {
            capture.start(options(location), () -> {
                try { Files.writeString(location, "Blocks capture directory creation after consent"); }
                catch (IOException e) { throw new AssertionError(e); }
                return null;
            });
            fail("Capture directory creation must fail");
        }
        catch (IOException expected) { assertTrue(Files.isRegularFile(location)); }
        assertFalse(Files.exists(conf));
    }

    @Test public void missingActiveRecordRecoversFromOwnManifestAfterCrash() throws Exception
    {
        Path config = temporary.newFile("logcfg.xml").toPath();
        byte[] original = "<config xmlns=\"http://v8.1c.ru/v8/tech-log\"/>\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(config, original); var c = new TechLogCapture(config, List.of());
        c.start(options(temporary.getRoot().toPath().resolve("capture")), () -> null);
        Files.delete(config.resolveSibling("edt-mcp-active-capture.json"));
        assertTrue(c.warning().contains("mode=stop")); assertTrue(c.stop(() -> null).contains("byte-exactly"));
        assertArrayEquals(original, Files.readAllBytes(config));
    }

    @Test public void utf16ForeignConfigIsRestoredByteExactly() throws Exception
    {
        Path config = temporary.newFile("logcfg.xml").toPath();
        byte[] original = ("\ufeff<?xml version=\"1.0\" encoding=\"UTF-16\"?>\r\n<config xmlns=\"http://v8.1c.ru/v8/tech-log\"/>")
            .getBytes(StandardCharsets.UTF_16LE);
        Files.write(config, original); var c = new TechLogCapture(config, List.of());
        c.start(options(temporary.getRoot().toPath().resolve("capture")), () -> null); c.stop(() -> null);
        assertArrayEquals(original, Files.readAllBytes(config));
    }

    @Test public void generatingElementsAreNotDuplicatedInForeignConfig() throws Exception
    {
        byte[] original = "<config xmlns=\"http://v8.1c.ru/v8/tech-log\"><plansql/></config>".getBytes(StandardCharsets.UTF_8);
        try { TechLogConfig.insert(original, TechLogConfig.xml(options(temporary.getRoot().toPath()), "test")); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("plansql")); }
    }

    @Test public void shadowingDetectionNamesOnlyVersionsWithBinConf() throws Exception
    {
        Path root = temporary.newFolder("platforms").toPath();
        Files.createDirectories(root.resolve("8.5.1/bin/conf")); Files.writeString(root.resolve("8.5.1/bin/conf/logcfg.xml"), "test");
        Files.createDirectories(root.resolve("8.3.27/bin/conf"));
        var c = new TechLogCapture(temporary.getRoot().toPath().resolve("logcfg.xml"), List.of(root));
        assertEquals(1, c.shadowing().size()); assertTrue(c.shadowing().get(0).contains("8.5.1"));
    }

    @Test public void competingCaptureIsExcludedAndWindowsLockFileDisappears() throws Exception
    {
        Path target = temporary.getRoot().toPath().resolve("logcfg.xml");
        var c = new TechLogCapture(target, List.of());
        String result = c.start(options(temporary.getRoot().toPath().resolve("capture")), () -> {
            try
            {
                new TechLogCapture(target, List.of()).start(options(temporary.getRoot().toPath().resolve("other")), () -> null);
                fail("A second writer acquired the active config mutex");
            }
            catch (java.nio.channels.OverlappingFileLockException | IOException expected) { }
            catch (Exception e) { throw new AssertionError(e); }
            return "declined";
        });
        assertEquals("declined", result); assertFalse(Files.exists(target));
        if (System.getProperty("os.name", "").startsWith("Windows"))
            assertFalse(Files.exists(Path.of(System.getProperty("java.io.tmpdir"))
                .resolve("edt-mcp-tech-log-" + TechLogAnalysis.hash(target.toString()) + ".lock")));
    }

    /** Copy into the disposable workspace's allowed test tree before passing the path to a tool. */
    public static Path syntheticFixture(TemporaryFolder inputs) throws IOException
    {
        return Files.copy(root().resolve("tests/fixtures/tech-log/synthetic.log"),
            inputs.getRoot().toPath().resolve("synthetic.log"));
    }
}
