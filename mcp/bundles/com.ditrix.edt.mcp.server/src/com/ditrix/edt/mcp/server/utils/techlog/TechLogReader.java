// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipFile;

/** JSON-lines reader with bounded expanded-byte/time budgets and physical occurrence pointers. */
public final class TechLogReader
{
    public static final int MAX_EVENTS = 200_000;
    /** Upper bounds of the caller-chosen read budgets. */
    public static final int MAX_BUDGET_MB = 512, MAX_BUDGET_SECONDS = 30;
    static final long CACHE_WEIGHT = 256L * 1024 * 1024;

    private TechLogReader() { }

    public record Source(Path file, String member, long size, long mtime, long expanded) { }
    public record Pointer(Source source, long offset, int length)
    {
        public String id() { return TechLogAnalysis.hash(source.file() + "!" + source.member() + ":" + offset); }
    }

    /** Only correlation metadata stays resident; SQL, plans and full payload are re-read on demand. */
    public record Event(Pointer pointer, LocalDateTime end, long durationUs, String name, String process,
        String node, String pid, String infobase, String session, String connection, String thread,
        String regions, String waits, String dbpid, String lkaid, String lkpid, String lksrc, int depth)
    {
        public LocalDateTime start() { return end.minusNanos(Math.multiplyExact(durationUs, 1000)); }
        public String id() { return pointer.id(); }
        public String scope() { return node + ":" + process + ":" + pid + ":" + infobase; }
    }

    /** What the capture manifest beside the input says, read for one answer. */
    public record Capture(TechLogCapture.Manifest manifest, String note)
    {
        static final Capture NONE = new Capture(null, "No capture manifest: enabled events, thresholds and other nodes are unknown.");
    }

    public static final class Index
    {
        public final List<Event> events;
        public final Map<String, TechLogAnalysis.Group> groups;
        public final Map<String, Integer> kinds;
        public final java.util.Set<String> infobases;
        public final java.util.Set<String> processNames;
        public final List<String> errors;
        public long bytesRead, totalBytes, weight;
        public int files, readEvents, rejected, incompleteTail;
        public boolean limited;
        public int budgetSeconds, skippedFiles;
        public String limitReason = "";
        public List<Source> sources;
        /** Not part of the cached scan: every answer reads the manifest again. */
        public final Capture capture;

        public Index()
        {
            events = new ArrayList<>(); groups = new LinkedHashMap<>(); kinds = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            infobases = new java.util.TreeSet<>(); processNames = new java.util.TreeSet<>(); errors = new ArrayList<>();
            capture = Capture.NONE;
        }

        private Index(Index scan, Capture capture)
        {
            events = java.util.Collections.unmodifiableList(scan.events);
            groups = java.util.Collections.unmodifiableMap(scan.groups);
            kinds = java.util.Collections.unmodifiableMap(scan.kinds);
            infobases = java.util.Collections.unmodifiableSet(scan.infobases);
            processNames = java.util.Collections.unmodifiableSet(scan.processNames);
            errors = java.util.Collections.unmodifiableList(scan.errors);
            bytesRead = scan.bytesRead; totalBytes = scan.totalBytes; weight = scan.weight; files = scan.files;
            readEvents = scan.readEvents; rejected = scan.rejected; incompleteTail = scan.incompleteTail;
            limited = scan.limited; budgetSeconds = scan.budgetSeconds; skippedFiles = scan.skippedFiles;
            limitReason = scan.limitReason; sources = scan.sources;
            this.capture = capture;
        }

        /** This scan with {@code capture}: read-only views of the scan's collections, not copies. */
        public Index with(Capture capture)
        {
            return new Index(this, capture);
        }
    }

    public static LocalDateTime time(String value)
    {
        // An explicit offset names an instant: convert it to the local time the log is written in, not drop it.
        try { return OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime(); }
        catch (java.time.format.DateTimeParseException e) { return LocalDateTime.parse(value); }
    }

    /** The {@code from} bound of a window in the log's clock: {@link #time}, widened over a repeated hour. */
    public static LocalDateTime lowerBound(String value)
    {
        return bound(value, true, ZoneId.systemDefault());
    }

    /** The {@code to} bound of a window in the log's clock: {@link #time}, widened over a repeated hour. */
    public static LocalDateTime upperBound(String value)
    {
        return bound(value, false, ZoneId.systemDefault());
    }

    /**
     * Refuses a {@code from} after {@code to}. Two bounds with offsets are compared as instants: in a repeated
     * hour their local times can cross either way, and the widened bounds no longer show a reversed window.
     */
    public static void requireOrdered(String from, String to)
    {
        if (from == null || from.isBlank() || to == null || to.isBlank()) return;
        boolean reversed;
        try { reversed = OffsetDateTime.parse(from).isAfter(OffsetDateTime.parse(to)); }
        catch (java.time.format.DateTimeParseException e) { reversed = time(from).isAfter(time(to)); }
        if (reversed) throw new IllegalArgumentException("from must be <= to; use ISO date-times.");
    }

    /**
     * A window bound converted to the local time the log is written in. When the clocks go back, the log writes
     * the repeated hour twice without an offset, so an instant in it cannot be told from the other occurrence:
     * a {@code from} in the first occurrence moves down to the start of the repeated hour, and a {@code to} in
     * the second moves up to just before its end, which is written once and stays outside. The window then holds
     * every event of the instant window, and at most some of the other occurrence; converted one by one, the two
     * bounds could meet or cross.
     */
    static LocalDateTime bound(String value, boolean lower, ZoneId zone)
    {
        OffsetDateTime instant;
        try { instant = OffsetDateTime.parse(value); }
        catch (java.time.format.DateTimeParseException e) { return LocalDateTime.parse(value); }
        ZonedDateTime local = instant.atZoneSameInstant(zone);
        ZoneOffsetTransition transition = zone.getRules().getTransition(local.toLocalDateTime());
        if (transition != null && transition.isOverlap())
        {
            boolean firstOccurrence = local.getOffset().equals(transition.getOffsetBefore());
            if (lower && firstOccurrence) return transition.getDateTimeAfter();
            if (!lower && !firstOccurrence) return transition.getDateTimeBefore().minusNanos(1);
        }
        return local.toLocalDateTime();
    }

    public static Map<String, String> parse(String line)
    {
        return TechLogRecord.parse(line);
    }

    public static String get(Map<String, String> values, String name) { return values.getOrDefault(name, ""); }
    public static long number(Map<String, String> values, String name)
    {
        String value = get(values, name);
        return value.isBlank() ? 0 : Long.parseLong(value);
    }

    /** A rejection by this reader whose message quotes nothing from the line. */
    public static class RejectedLine extends IllegalArgumentException
    {
        private static final long serialVersionUID = 1L;
        RejectedLine(String message) { super(message); }
    }

    public static final class TextFormatException extends RejectedLine
    {
        private static final long serialVersionUID = 1L;
        TextFormatException()
        {
            super("Text-format technological log is unsupported. Capture again using <log format=\"json\" "
                + "placement=\"plain\" location=\"...\" history=\"1\"> in logcfg.xml; use manage_tech_log mode=preview.");
        }
    }

    public static List<Source> sources(Path path) throws IOException
    { return TechLogSources.sources(path, path, Long.MAX_VALUE); }

    static void zipSources(Path path, Path file, long size, long mtime, long deadline,
        java.util.Enumeration<? extends java.util.zip.ZipEntry> entries, List<Source> result) throws IOException
    {
        int members = 0;
        while (entries.hasMoreElements())
        {
            // Bound enumeration itself, including directories and non-log members, before fetching another entry.
            TechLogSources.checkDiscovery(path, deadline, Math.max(members, result.size()));
            var entry = entries.nextElement();
            members++;
            if (!entry.isDirectory() && TechLogSources.isLog(entry.getName()))
                result.add(new Source(file, entry.getName(), size, mtime, entry.getSize()));
        }
    }

    public static Index read(Path named, int budgetMb, int budgetSeconds, String from, String to) throws IOException
    {
        return TechLogIndexCache.read(named, budgetMb, budgetSeconds, from, to);
    }

    /** The hour a platform log file is named after, or null for any other name. */
    public static LocalDateTime namedHour(String fileName)
    {
        return TechLogHours.namedHour(fileName);
    }

    /** Names the limit that stopped the scan and the remedy that can lift it; the fixed caps cannot be raised.
     *  Files are not scanned in time order, so the indexed span is no resume point. */
    public static String limitReason(Index index, long budget, long deadline)
    {
        String narrow = "narrow from/to to a shorter window or point path at one file";
        if (Thread.currentThread().isInterrupted()) return "Request interrupted; repeat the call";
        if (index.events.size() >= MAX_EVENTS)
            return "Fixed index cap of " + MAX_EVENTS + " events reached (raising readBudgetMb does not lift it); " + narrow;
        if (index.weight >= CACHE_WEIGHT / 2)
            return "Fixed index memory cap of " + CACHE_WEIGHT / 2 / (1024 * 1024) + " MB reached; " + narrow;
        if (index.bytesRead >= budget)
            return "Read budget of " + budget / (1024 * 1024) + " MB reached; " + (budget < MAX_BUDGET_MB * 1024L * 1024
                ? "raise get_tech_log readBudgetMb (up to " + MAX_BUDGET_MB + ") or " : "") + narrow;
        if (System.nanoTime() >= deadline)
            return "Time budget reached; " + (index.budgetSeconds < MAX_BUDGET_SECONDS
                ? "raise get_tech_log readBudgetSeconds (up to " + MAX_BUDGET_SECONDS + ") or " : "") + narrow;
        return "Read stopped early; " + narrow;
    }

    public static Map<String, String> reread(Pointer pointer) throws IOException
    {
        try (ReadSession session = new ReadSession(512, 30)) { return session.read(pointer); }
    }

    /** Keeps one zip member open while walking pointers; decompressed prefixes count against the budget. */
    public static final class ReadSession implements AutoCloseable
    {
        private final long maximum, deadline;
        private long bytes;
        private Source source;
        private RandomAccessFile plain;
        private ZipFile zip;
        private InputStream input;
        private long position;
        public ReadSession(int mb, int seconds)
        { maximum = mb * 1048576L; deadline = System.nanoTime() + seconds * 1_000_000_000L; }

        public Map<String, String> read(Pointer pointer) throws IOException
        {
            check(0);
            Source next = pointer.source();
            open(next, pointer.offset());
            byte[] buffer = new byte[pointer.length()];
            if (plain != null)
            { check(buffer.length); plain.seek(pointer.offset()); plain.readFully(buffer); bytes += buffer.length; }
            else readMember(pointer, buffer);
            try { return parse(new String(buffer, StandardCharsets.UTF_8)); }
            catch (RuntimeException e)
            {
                TechLogIndexCache.forget(source.file());
                throw new IOException("Log record changed at " + source.file()
                    + (source.member().isEmpty() ? "" : "!" + source.member()) + ":" + pointer.offset() + " ("
                    + TechLogRecord.reason(e) + "). Repeat summary and use its current occurrence ids.");
            }
        }

        private void open(Source next, long offset) throws IOException
        {
            if (Files.size(next.file()) != next.size() || Files.getLastModifiedTime(next.file()).toMillis() != next.mtime())
                throw new IOException("Log changed: " + next.file() + ". Repeat summary and use its current occurrence ids.");
            if (!next.equals(source) || !next.member().isEmpty() && offset < position)
            {
                close(); source = next; position = 0;
                if (source.member().isEmpty()) plain = new RandomAccessFile(source.file().toFile(), "r");
                else { zip = new ZipFile(source.file().toFile()); input = new BufferedInputStream(zip.getInputStream(zip.getEntry(source.member()))); }
            }
        }

        private void readMember(Pointer pointer, byte[] buffer) throws IOException
        {
            byte[] discard = new byte[8192];
            while (position < pointer.offset())
            {
                int want = (int)Math.min(discard.length, pointer.offset() - position); check(want);
                int read = input.read(discard, 0, want);
                if (read < 0) throw new IOException("Truncated zip member; repeat summary: " + source.file());
                position += read; bytes += read;
            }
            int at = 0;
            while (at < buffer.length)
            {
                int want = Math.min(8192, buffer.length - at); check(want);
                int read = input.read(buffer, at, want);
                if (read < 0) throw new IOException("Truncated pointed line; repeat summary: " + source.file());
                at += read; position += read; bytes += read;
            }
        }

        private void check(int next) throws IOException
        {
            if (bytes + next > maximum || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
                throw new IOException(String.format(java.util.Locale.ROOT,
                    "Detail/filter read budget reached: read %.3f of %.3f MB budget (zip prefixes included). "
                    + "No complete result. Narrow from/to, a subdirectory or page limit/offset, or increase readBudgetMb/readBudgetSeconds",
                    bytes / 1048576.0, maximum / 1048576.0));
        }

        @Override public void close() throws IOException
        {
            try
            {
                if (plain != null) { plain.close(); }
                if (input != null) { input.close(); }
            }
            finally
            {
                if (zip != null) { zip.close(); }
                plain = null;
                input = null;
                zip = null;
                source = null;
            }
        }
    }
}
