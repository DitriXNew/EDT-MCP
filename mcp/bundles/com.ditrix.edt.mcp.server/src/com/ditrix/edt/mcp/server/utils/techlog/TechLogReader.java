// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipFile;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;

/** JSON-lines reader with bounded expanded-byte/time budgets and physical occurrence pointers. */
public final class TechLogReader
{
    public static final int MAX_EVENTS = 200_000;
    /** Upper bounds of the caller-chosen read budgets. */
    public static final int MAX_BUDGET_MB = 512, MAX_BUDGET_SECONDS = 30;
    private static final int MAX_LINE = 4 * 1024 * 1024;
    private static final long CACHE_WEIGHT = 256L * 1024 * 1024;
    private static final java.util.Set<String> IDENTITY_KEYS = java.util.Set.of("ts", "duration", "name", "depth", "level", "process");
    private static final Map<String, Index> CACHE = new LinkedHashMap<>(8, .75f, true);
    /** Bumped by {@link #forget} under the cache lock; a scan caches its index only if it did not move. */
    private static long forgotten;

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
        try { return OffsetDateTime.parse(value).toLocalDateTime(); }
        catch (java.time.format.DateTimeParseException e) { return LocalDateTime.parse(value); }
    }

    public static Map<String, String> parse(String line)
    {
        if (line.startsWith("\ufeff")) line = line.substring(1);
        // Both text-format shapes start with a digit; a JSON line never does.
        if (!line.isEmpty() && line.charAt(0) >= '0' && line.charAt(0) <= '9'
            && (line.matches("\\d{2}:\\d{2}\\..*") || line.matches("\\d{4}-\\d{2}-\\d{2}T[^,]+,.*")))
            throw new TextFormatException();
        Map<String, String> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (JsonReader reader = new JsonReader(new StringReader(line)))
        {
            reader.setLenient(false);
            reader.beginObject();
            while (reader.hasNext())
            {
                String key = reader.nextName();
                if (reader.peek() != JsonToken.STRING)
                    throw new IllegalArgumentException("Expected string value for " + key);
                String value = reader.nextString();
                // The platform repeats some keys (SDBL "Func":"Transaction","Func":"CommitTransaction"; CONN t:clientID).
                // Identity keys stay strict: a second ts/duration/name would make the event ambiguous.
                String previous = values.get(key);
                if (previous != null && IDENTITY_KEYS.contains(key.toLowerCase(java.util.Locale.ROOT)))
                    throw new IllegalArgumentException("Duplicate property " + key);
                if (previous == null) values.put(key, value);
                else if (!previous.equals(value)) values.put(key, previous + ", " + value);
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new RejectedLine("Trailing JSON data");
        }
        catch (IOException e) { throw new IllegalArgumentException("Invalid JSON: " + e.getMessage(), e); }
        if (!values.containsKey("ts") || get(values, "name").isBlank())
            throw new RejectedLine("Expected JSON ts and name properties");
        time(get(values, "ts"));
        long duration = number(values, "duration");
        if (duration < 0 || duration > Long.MAX_VALUE / 1000)
            throw new RejectedLine("Invalid duration in microseconds");
        // Validate aggregation fields before publishing the event or any group mutations.
        if (get(values, "name").equalsIgnoreCase("CALL")) number(values, "MemoryPeak");
        number(values, "depth");
        return values;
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
    { return sources(path, path, Long.MAX_VALUE); }

    /** {@code named}: the file as the caller gave it, whose name says its format when {@code path} is its real path. */
    private static List<Source> sources(Path path, Path named, long deadline) throws IOException
    {
        if (!path.isAbsolute() || !Files.exists(path))
            throw new IOException("Path '" + path + "' must be an existing absolute file or directory; pass path again.");
        List<Path> files;
        if (Files.isDirectory(path))
        {
            try (var walk = Files.walk(path))
            {
                List<Path> found = new ArrayList<>();
                var iterator = walk.iterator();
                while (iterator.hasNext())
                {
                    checkDiscovery(path, deadline, found.size());
                    Path entry = iterator.next();
                    if (Files.isSymbolicLink(entry) && isLog(entry))
                        throw new IOException("Linked log entries are not supported. Pass a regular file or directory.");
                    if (Files.isRegularFile(entry, java.nio.file.LinkOption.NOFOLLOW_LINKS) && isLog(entry))
                        found.add(entry);
                }
                found.sort(Comparator.naturalOrder()); files = found;
            }
        }
        else files = List.of(path);
        List<Source> result = new ArrayList<>();
        for (Path file : files)
        {
            if (Files.isDirectory(path)) checkDiscovery(path, deadline, result.size());
            long size = Files.size(file), mtime = Files.getLastModifiedTime(file).toMillis();
            if ((Files.isDirectory(path) ? file : named).toString().endsWith(".zip"))
            {
                try (ZipFile zip = new ZipFile(file.toFile()))
                {
                    zipSources(path, file, size, mtime, deadline, zip.entries(), result);
                }
            }
            else result.add(new Source(file, "", size, mtime, size));
        }
        result.sort(Comparator.comparing(s -> s.file() + "!" + s.member()));
        return result;
    }

    private static void zipSources(Path path, Path file, long size, long mtime, long deadline,
        java.util.Enumeration<? extends java.util.zip.ZipEntry> entries, List<Source> result) throws IOException
    {
        int members = 0;
        while (entries.hasMoreElements())
        {
            // Bound enumeration itself, including directories and non-log members, before fetching another entry.
            checkDiscovery(path, deadline, Math.max(members, result.size()));
            var entry = entries.nextElement();
            members++;
            if (!entry.isDirectory() && isLog(entry.getName()))
                result.add(new Source(file, entry.getName(), size, mtime, entry.getSize()));
        }
    }

    private static void checkDiscovery(Path path, long deadline, int found) throws IOException
    {
        if (System.nanoTime() >= deadline || found >= 50_000 || Thread.currentThread().isInterrupted())
            throw new IOException("File discovery budget reached at '" + path + "' after " + found
                + " log files/members; total MB is not yet known and no complete index was produced. "
                + "Use a file/subdirectory or a larger readBudgetSeconds (up to 30).");
    }

    private static boolean isLog(Path path)
    { return isLog(path.getFileName().toString()); }

    private static boolean isLog(String fileName)
    {
        String name = fileName.toLowerCase(java.util.Locale.ROOT);
        return name.matches(".*\\.log(?:\\.\\d+)?(?:\\.zip)?");
    }

    /**
     * Drops the cached indexes that read {@code file} (as {@link Source#file()} records it) and keeps a scan
     * already running from caching its index: the file's size and time no longer tell that it changed.
     */
    static void forget(Path file)
    {
        synchronized (CACHE)
        {
            forgotten++;
            CACHE.values().removeIf(index -> index.sources.stream().anyMatch(s -> s.file().equals(file)));
        }
    }

    public static Index read(Path named, int budgetMb, int budgetSeconds, String from, String to) throws IOException
    {
        // The real path is read and keys the cache; the caller's name says the format and where the manifest lies.
        Path path = named;
        if (named.isAbsolute() && Files.exists(named))
        {
            try
            {
                path = named.toRealPath();
            }
            catch (java.nio.file.NoSuchFileException e) // NOSONAR gone meanwhile: sources() refuses it as on master
            {
                path = named;
            }
        }
        long deadline = System.nanoTime() + budgetSeconds * 1_000_000_000L;
        List<Source> sources = sources(path, named, deadline);
        LocalDateTime lower = from == null || from.isBlank() ? LocalDateTime.MIN : time(from);
        LocalDateTime upper = to == null || to.isBlank() ? LocalDateTime.MAX : time(to);
        if (lower.isAfter(upper)) throw new IllegalArgumentException("from must be <= to; use ISO date-times.");
        String signature = path + sources.toString() + budgetMb + ":" + budgetSeconds + ":" + from + ":" + to;
        Index cached;
        long generation;
        synchronized (CACHE)
        {
            cached = CACHE.get(signature);
            generation = forgotten;
        }
        if (cached != null) return cached.with(capture(named));
        Index index = new Index(); index.sources = List.copyOf(sources); index.budgetSeconds = budgetSeconds;
        index.weight = sources.size() * 1024L;
        index.totalBytes = sources.stream().mapToLong(Source::expanded).sum();
        index.files = (int)sources.stream().map(Source::file).distinct().count();
        long budget = budgetMb * 1024L * 1024;
        for (Source source : sources)
        {
            if (index.limited) break;
            if (endsBefore(source, lower)) { index.skippedFiles++; continue; }
            try (var zip = source.member().isEmpty() ? null : new ZipFile(source.file().toFile());
                InputStream input = new BufferedInputStream(zip == null ? Files.newInputStream(source.file())
                    : zip.getInputStream(zip.getEntry(source.member()))))
            {
                scan(input, source, index, budget, deadline, lower, upper);
            }
        }
        if (!index.limited && !sources.equals(sources(path, named, deadline)))
        {
            index.limited = true;
            index.limitReason = "Log files changed during the scan; repeat summary after stopping capture";
        }
        synchronized (CACHE)
        {
            // Partial scans are not cached: a subsequent call can use its full time budget.
            if (!index.limited && generation == forgotten) CACHE.put(signature, index);
            long weight = CACHE.values().stream().mapToLong(i -> i.weight).sum();
            while (CACHE.size() > 4 || weight > CACHE_WEIGHT)
            {
                var first = CACHE.entrySet().iterator();
                weight -= first.next().getValue().weight; first.remove();
            }
        }
        return index.with(capture(named));
    }

    private static final java.util.regex.Pattern TS = java.util.regex.Pattern.compile("\"ts\"\\s*:\\s*\"([^\"]+)\"");

    /** The platform's hourly file name, yyMMddHH.log, in the producer's local clock. */
    private static final java.util.regex.Pattern HOUR_FILE = java.util.regex.Pattern.compile(
        "(\\d{2})(\\d{2})(\\d{2})(\\d{2})\\.log", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * A plain file of an hour that ended by 'from' holds no event of the window, so its bytes cost no budget.
     * The platform files each event under the hour it ends in (the text format stores only minutes and
     * seconds, so the name is the event's own hour), in the same clock as 'ts'. Any line order is covered.
     * A file whose tail holds an event outside its named hour does not follow that layout and is read.
     */
    static boolean endsBefore(Source source, LocalDateTime lower)
    {
        if (LocalDateTime.MIN.equals(lower) || !source.member().isEmpty()) return false;
        LocalDateTime hour = namedHour(source.file().getFileName().toString());
        if (hour == null || hour.plusHours(1).isAfter(lower)) return false;
        try (RandomAccessFile file = new RandomAccessFile(source.file().toFile(), "r"))
        {
            long start = Math.max(0, file.length() - 65536);
            byte[] tail = new byte[(int)(file.length() - start)];
            file.seek(start); file.readFully(tail);
            String[] lines = new String(tail, StandardCharsets.UTF_8).split("\n");
            boolean seen = false;
            // The first line of a mid-file tail is partial.
            for (int i = start == 0 ? 0 : 1; i < lines.length; i++)
            {
                var match = TS.matcher(lines[i]);
                if (!match.find()) continue;
                try
                {
                    LocalDateTime end = time(match.group(1));
                    if (end.isBefore(hour) || !end.isBefore(hour.plusHours(1))) return false;
                    seen = true;
                }
                catch (RuntimeException e) { return false; }
            }
            return seen;
        }
        catch (IOException e) { return false; }
    }

    /** The hour a platform log file is named after, or null for any other name. */
    public static LocalDateTime namedHour(String fileName)
    {
        var match = HOUR_FILE.matcher(fileName);
        if (!match.matches()) return null;
        try
        {
            return LocalDateTime.of(2000 + Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)),
                Integer.parseInt(match.group(3)), Integer.parseInt(match.group(4)), 0);
        }
        catch (java.time.DateTimeException e) { return null; }
    }

    private static Capture capture(Path path)
    {
        Path manifest = (Files.isDirectory(path) ? path : path.getParent()).resolve("edt-mcp-capture.json");
        if (!Files.isRegularFile(manifest, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Capture.NONE;
        String unreadable = "Unreadable capture manifest " + manifest;
        try
        {
            if (Files.size(manifest) > 1024 * 1024) return new Capture(null, unreadable + " (exceeds 1 MB); coverage unknown.");
            var parsed = com.google.gson.JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
            var own = TechLogCapture.Manifest.parse(parsed, manifest.getParent());
            return new Capture(own, own != null ? "Capture manifest: " + manifest : "Capture manifest " + manifest
                + " is not one manage_tech_log wrote, or its events disagree with its settings; coverage unknown.");
        }
        catch (Exception e)
        {
            // The parser quotes the file (a key path, a token).
            return new Capture(null, unreadable + " (" + e.getClass().getSimpleName() + "); coverage unknown.");
        }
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

    private static void scan(InputStream input, Source source, Index index, long budget, long deadline,
        LocalDateTime lower, LocalDateTime upper) throws IOException
    {
        long position = 0;
        // Chunked reads with one reused line buffer: a per-byte read and a fresh buffer per line dominated the scan.
        byte[] buffer = new byte[65536];
        int pos = 0, limit = 0;
        ByteArrayOutputStream line = new ByteArrayOutputStream(4096);
        while (true)
        {
            if (index.bytesRead >= budget || System.nanoTime() >= deadline || index.events.size() >= MAX_EVENTS
                || index.weight >= CACHE_WEIGHT / 2 || Thread.currentThread().isInterrupted())
            {
                index.limited = true;
                index.limitReason = limitReason(index, budget, deadline);
                return;
            }
            long offset = position;
            line.reset();
            boolean newline = false, oversized = false;
            while (true)
            {
                if (pos == limit)
                {
                    limit = Math.max(0, input.read(buffer, 0, buffer.length));
                    pos = 0;
                    if (limit == 0) break;
                }
                int end = pos;
                while (end < limit && buffer[end] != '\n') end++;
                int keep = Math.min(end - pos, MAX_LINE - line.size());
                line.write(buffer, pos, keep);
                if (keep < end - pos) oversized = true;
                position += end - pos; index.bytesRead += end - pos;
                if (end < limit) { position++; index.bytesRead++; pos = end + 1; newline = true; break; }
                pos = limit;
                if (index.bytesRead >= budget || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
                { index.limited = true; index.limitReason = limitReason(index, budget, deadline); return; }
            }
            if (position == offset) break;
            String text = line.toString(StandardCharsets.UTF_8);
            // A freshly created log holds only its BOM; that is an empty file, not an unfinished record.
            if (text.replace("\ufeff", "").isBlank()) continue;
            try
            {
                if (oversized) throw new RejectedLine("Line exceeds 4 MB; narrow capture properties");
                Map<String, String> props = parse(text);
                index.readEvents++;
                LocalDateTime end = time(get(props, "ts"));
                // Include intersecting intervals, including long parents ending after 'to'.
                LocalDateTime start = end.minusNanos(Math.multiplyExact(number(props, "duration"), 1000));
                if (end.isBefore(lower) || start.isAfter(upper)) continue;
                Event event = new Event(new Pointer(source, offset, line.size()), end, number(props, "duration"),
                    get(props, "name").toUpperCase(java.util.Locale.ROOT), get(props, "process"),
                    nodeScope(source), processId(source, props),
                    get(props, "p:processName"), get(props, "SessionID"), get(props, "t:connectID"),
                    get(props, "OSThread"), get(props, "Regions"), get(props, "WaitConnections"), get(props, "dbpid"),
                    get(props, "lkaid"), get(props, "lkpid"), get(props, "lksrc"), (int)number(props, "depth"));
                index.events.add(event);
                String ib = get(props, "IB"), processName = get(props, "p:processName");
                if (!ib.isBlank() && index.infobases.add(ib)) index.weight += 64L + ib.length() * 2L;
                if (!processName.isBlank() && index.processNames.add(processName)) index.weight += 64L + processName.length() * 2L;
                index.kinds.merge(event.name(), 1, Integer::sum);
                index.weight += 512L + text.length() / 8;
                TechLogAnalysis.aggregate(index, event, props);
            }
            catch (TextFormatException e) { throw e; }
            catch (RuntimeException e)
            {
                if (!newline && !oversized && isIncomplete(e)) index.incompleteTail++;
                else
                {
                    index.rejected++;
                    if (index.errors.size() < 3) index.errors.add(source.file()
                        + (source.member().isEmpty() ? "" : "!" + source.member()) + ":" + offset + " " + reason(e));
                }
            }
        }
    }

    /**
     * Why a line was rejected, without anything read from it: the path may name any file, and parser messages quote
     * its keys and values (a JSON path, {@code For input string}, {@code Text '...' could not be parsed}).
     */
    static String reason(RuntimeException e)
    {
        return e instanceof RejectedLine ? e.getMessage()
            : "not a JSON technological-log record (" + e.getClass().getSimpleName() + ")";
    }

    private static boolean isIncomplete(Throwable failure)
    {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof java.io.EOFException || cause.getMessage() != null
                && (cause.getMessage().contains("Unterminated") || cause.getMessage().contains("End of input"))) return true;
        return false;
    }

    /** A member under directories is its own log (a zipped capture); a root member is a rotation in the zip's directory. */
    private static Path logical(Source source)
    {
        String member = source.member().replace('\\', '/');
        if (!member.contains("/")) return source.file();
        Path path = source.file().resolveSibling(source.file().getFileName() + "!");
        for (String part : member.split("/")) if (!part.isEmpty()) path = path.resolve(part);
        return path;
    }

    private static String nodeScope(Source source)
    {
        Path parent = logical(source).getParent();
        if (parent.getFileName() != null && parent.getFileName().toString().matches("[A-Za-z0-9]+_\\d+") && parent.getParent() != null)
            parent = parent.getParent();
        return parent.toString();
    }

    private static final java.util.regex.Pattern PRODUCER_PID = java.util.regex.Pattern.compile("^[A-Za-z0-9]+_(\\d+)(?:_|\\.log|$)");

    private static String processId(Source source, Map<String, String> properties)
    {
        // Plain files and size rotations encode producer PID; folders do so in the parent name.
        Path file = logical(source);
        for (String name : List.of(file.getFileName().toString(), file.getParent().toString().replace('\\', '/').replaceAll(".*/", "")))
        {
            var match = PRODUCER_PID.matcher(name);
            if (match.find()) return match.group(1);
        }
        return !get(properties, "PID").isBlank() ? get(properties, "PID") : source.file().getFileName().toString();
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
            if (Files.size(next.file()) != next.size() || Files.getLastModifiedTime(next.file()).toMillis() != next.mtime())
                throw new IOException("Log changed: " + next.file() + ". Repeat summary and use its current occurrence ids.");
            if (!next.equals(source) || !next.member().isEmpty() && pointer.offset() < position)
            {
                close(); source = next; position = 0;
                if (source.member().isEmpty()) plain = new RandomAccessFile(source.file().toFile(), "r");
                else { zip = new ZipFile(source.file().toFile()); input = new BufferedInputStream(zip.getInputStream(zip.getEntry(source.member()))); }
            }
            byte[] buffer = new byte[pointer.length()];
            if (plain != null)
            { check(buffer.length); plain.seek(pointer.offset()); plain.readFully(buffer); bytes += buffer.length; }
            else
            {
                byte[] discard = new byte[8192];
                while (position < pointer.offset())
                {
                    int want = (int)Math.min(discard.length, pointer.offset() - position); check(want);
                    int read = input.read(discard, 0, want);
                    if (read < 0) throw new IOException("Truncated zip member; repeat summary: " + source.file());
                    position += read; bytes += read;
                }
                for (int at = 0; at < buffer.length;)
                {
                    int want = Math.min(8192, buffer.length - at); check(want);
                    int read = input.read(buffer, at, want);
                    if (read < 0) throw new IOException("Truncated pointed line; repeat summary: " + source.file());
                    at += read; position += read; bytes += read;
                }
            }
            try { return parse(new String(buffer, StandardCharsets.UTF_8)); }
            catch (RuntimeException e)
            {
                forget(source.file());
                throw new IOException("Log record changed at " + source.file()
                    + (source.member().isEmpty() ? "" : "!" + source.member()) + ":" + pointer.offset() + " ("
                    + reason(e) + "). Repeat summary and use its current occurrence ids.");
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
