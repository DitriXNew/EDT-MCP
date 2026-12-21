// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.digest;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.decode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.google.gson.JsonObject;

/** Owns a single recoverable user-level capture; never writes a platform installation. */
public final class TechLogCapture
{
    public static final String MARKER = "EDT-MCP-TECH-LOG";
    /** A capture id as {@code start} writes it. */
    static final String ID = "[a-f0-9-]{36}";
    private final Path target;
    private final List<Path> installations;

    private final TechLogCaptureFiles files;
    private final TechLogRecovery recovery;

    public TechLogCapture(Path target, List<Path> installations)
    {
        this.target = target;
        this.installations = List.copyOf(installations);
        files = new TechLogCaptureFiles(target);
        recovery = new TechLogRecovery(target, files.state());
    }

    /** What the user's 1C settings folder becomes in an answer. */
    public static final String SETTINGS = "{1C settings}";
    /** What a 1C installation folder becomes in an answer. */
    public static final String INSTALLATION = "{1C installation}";

    public static TechLogCapture user()
    {
        String local = System.getenv("LOCALAPPDATA");
        Path config = Path.of(local == null ? System.getProperty("user.home") + "/AppData/Local" : local)
            .resolve("1C/1cv8/conf/logcfg.xml");
        return new TechLogCapture(config, List.of(Path.of("C:/Program Files/1cv8"), Path.of("C:/Program Files (x86)/1cv8")));
    }

    public Path target() { return target; }

    /** An answer without the user's 1C settings and installation folders; roots are named. */
    public String hidden(String text)
    {
        List<LocationScrubber.Root> folders = new java.util.ArrayList<>();
        if (target.getParent() != null) folders.add(LocationScrubber.Root.of(target.getParent().toString(), SETTINGS));
        for (Path installation : installations) folders.add(LocationScrubber.Root.of(installation.toString(), INSTALLATION));
        return LocationScrubber.current(folders).scrub(text, LocationScrubber.callerValues());
    }

    public record Options(String profile, Path location, int thresholdMs, List<String> extraEvents,
        String infobase, boolean plans, boolean dbmsLocks, int historyHours, int rotationMb)
    {
        public Options
        {
            TechLogKnowledge.entry("profiles", profile);
            if (location == null || !location.isAbsolute()) throw new IllegalArgumentException("location must be an absolute dedicated directory; preview again.");
            if (thresholdMs < 0 || historyHours < 1 || historyHours > 24 || rotationMb < 1 || rotationMb > 1024)
                throw new IllegalArgumentException("Use thresholdMs >= 0, historyHours 1..24, rotationMb 1..1024; preview again.");
            extraEvents = List.copyOf(extraEvents);
            for (String name : extraEvents) TechLogKnowledge.entry("events", name);
        }
        public List<String> events()
        {
            Set<String> names = new LinkedHashSet<>(TechLogKnowledge.events(profile));
            extraEvents.forEach(n -> names.add(n.toUpperCase(java.util.Locale.ROOT)));
            return List.copyOf(names);
        }
    }

    public List<String> shadowing() throws IOException
    {
        List<String> found = new ArrayList<>();
        for (Path root : installations)
        {
            if (!Files.isDirectory(root)) continue;
            try (var versions = Files.list(root))
            {
                for (Path version : versions.sorted().toList())
                {
                    Path config = version.resolve("bin/conf/logcfg.xml");
                    if (Files.isRegularFile(config)) found.add(version.getFileName() + ": " + config);
                }
            }
        }
        return found;
    }

    public String preview(Options o) throws Exception
    {
        return TechLogPreview.preview(this, o);
    }

    public String warning()
    {
        try
        {
            if (Files.exists(target) && decode(Files.readAllBytes(target)).contains(MARKER))
                return "WARNING: capture marker remains in " + MarkdownUtils.inlineCode(target.toString())
                    + "; capture may still be active (including after an EDT restart). Clean it with manage_tech_log mode=stop.\n\n";
            if (Files.exists(files.state())) return "WARNING: pending capture recovery state in " + files.state()
                + "; call manage_tech_log mode=status then mode=stop.\n\n";
        }
        catch (IOException e) { return "WARNING: cannot inspect " + target + ": " + e.getMessage() + "\n\n"; }
        return "";
    }

    /** Gate runs inside the cross-process mutex after the exact affected bytes have been computed. */
    public synchronized String start(Options o, Supplier<String> refusal) throws Exception
    {
        try (FileChannel channel = files.lockChannel();
            var held = channel.tryLock())
        {
            if (held == null) throw new IOException("Another capture operation owns " + files.lock() + "; retry status.");
            return TechLogCaptureStart.start(this, o, refusal, files.state());
        }
    }

    public String status() throws Exception
    {
        if (!Files.exists(files.state())) return "No active capture recovery record. Config exists: " + Files.exists(target)
            + ". " + (warning().isEmpty() ? "Use preview then start." : "Marker without recovery state: use stop for actionable recovery instructions.");
        JsonObject m = recovery.readState();
        Path location = Path.of(m.get("location").getAsString());
        boolean config = Files.exists(target) && digest(Files.readAllBytes(target)).equals(m.get("writtenHash").getAsString());
        var index = TechLogReader.read(location, 8, 2, null, null);
        String last = index.events.stream().map(TechLogReader.Event::end).max(java.util.Comparator.naturalOrder())
            .map(Object::toString).orElse("unknown");
        return "Capture " + m.get("id").getAsString() + "; profile " + m.get("profile").getAsString()
            + ".\n\nCapture settings (local machine time with offset): " + MarkdownUtils.escapeMarkdown(TechLogAnalysis.captureSettings(Manifest.parse(m, location), true))
            + ".\n\nConfig written (observed exact contents): " + config + "; target " + target
            + ".\n\nLog files appeared: " + (index.files > 0) + "; files=" + index.files
            + "; last event time observed in bounded scan=" + last + ".\n\n"
            + (index.files == 0 ? "Waiting for pickup (≤60 s). If this persists, check shadowing, account and enabled activity." : "Files observed; this alone does not prove all processes picked up this profile.")
            + "\n\n" + TechLogAnalysis.header(index);
    }

    public synchronized String stop(Supplier<String> refusal) throws Exception // NOSONAR passes on IOException, ParserConfigurationException and SAXException
    {
        JsonObject orphan = null;
        if (!Files.exists(files.state()))
        {
            if (Files.exists(target) && decode(Files.readAllBytes(target)).contains(MARKER))
                orphan = recovery.recoverOrphan();
            else return "No active capture. Log files are preserved; use get_tech_log with path to analyze them.";
        }
        try (FileChannel channel = files.lockChannel();
            var held = channel.tryLock())
        {
            if (held == null) throw new IOException("Another capture operation owns " + files.lock() + "; retry status.");
            JsonObject m = Files.exists(files.state()) ? recovery.readState() : orphan;
            return new TechLogCaptureStop(target, files.state()).restore(m, refusal);
        }
    }

    /** A capture manifest as {@link #start} and {@link #stop} write it, parsed once: its options, status and times. */
    public record Manifest(Options options, String status, Instant startTime, Instant stopTime)
    {
        /**
         * The manifest {@code m} when it is one this writer wrote, field by field and as a whole: the same
         * {@link Options} check, and {@code events} exactly what those options enable. {@code null} otherwise, so
         * nothing of it is shown: a manifest sits next to any path a caller names.
         *
         * @param m the parsed manifest
         * @param location the folder it belongs to, standing in for its own {@code location}
         * @return the manifest, or {@code null}
         */
        public static Manifest parse(JsonObject m, Path location)
        {
            return TechLogManifestParser.parse(m, location);
        }
    }
}
