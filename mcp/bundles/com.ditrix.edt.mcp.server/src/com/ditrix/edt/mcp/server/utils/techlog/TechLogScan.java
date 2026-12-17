// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.CACHE_WEIGHT;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.MAX_EVENTS;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.get;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.limitReason;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.number;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.parse;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.time;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Pointer;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.RejectedLine;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Source;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.TextFormatException;

final class TechLogScan
{
    private final Index index = new Index();
    private final long budget;
    private final long deadline;
    private final LocalDateTime lower;
    private final LocalDateTime upper;

    TechLogScan(int budgetMb, int budgetSeconds, long deadline, LocalDateTime lower, LocalDateTime upper)
    {
        budget = budgetMb * 1024L * 1024;
        index.budgetSeconds = budgetSeconds;
        this.deadline = deadline;
        this.lower = lower;
        this.upper = upper;
    }

    Index read(List<Source> sources) throws IOException
    {
        index.sources = List.copyOf(sources);
        index.weight = sources.size() * 1024L;
        index.totalBytes = sources.stream().mapToLong(Source::expanded).sum();
        index.files = (int)sources.stream().map(Source::file).distinct().count();
        for (Source source : sources)
        {
            if (index.limited) break;
            if (TechLogHours.endsBefore(source, lower)) { index.skippedFiles++; }
            else
            {
                try (var zip = source.member().isEmpty() ? null : new ZipFile(source.file().toFile());
                    InputStream input = new BufferedInputStream(zip == null ? Files.newInputStream(source.file())
                        : zip.getInputStream(zip.getEntry(source.member()))))
                {
                    scan(input, source);
                }
            }
        }
        return index;
    }

    private void scan(InputStream input, Source source) throws IOException
    {
        TechLogLines lines = new TechLogLines(input);
        while (!exhausted())
        {
            long offset = lines.position;
            if (!lines.read(index, budget, deadline)) return;
            record(source, offset, lines);
        }
        index.limited = true;
        index.limitReason = limitReason(index, budget, deadline);
    }

    private boolean exhausted()
    {
        return index.bytesRead >= budget || System.nanoTime() >= deadline || index.events.size() >= MAX_EVENTS
            || index.weight >= CACHE_WEIGHT / 2 || Thread.currentThread().isInterrupted();
    }

    private void record(Source source, long offset, TechLogLines lines)
    {
        String text = lines.text();
        // A freshly created log holds only its BOM; that is an empty file, not an unfinished record.
        if (text.replace("\ufeff", "").isBlank()) return;
        try
        {
            if (lines.oversized) throw new RejectedLine("Line exceeds 4 MB; narrow capture properties");
            index(new Pointer(source, offset, lines.length()), text);
        }
        catch (TextFormatException e) { throw e; }
        catch (RuntimeException e)
        {
            if (incompleteTail(lines, e)) index.incompleteTail++;
            else reject(source, offset, e);
        }
    }

    private void reject(Source source, long offset, RuntimeException e)
    {
        index.rejected++;
        if (index.errors.size() < 3) index.errors.add(source.file()
            + (source.member().isEmpty() ? "" : "!" + source.member()) + ":" + offset + " " + TechLogRecord.reason(e));
    }

    private static boolean incompleteTail(TechLogLines lines, RuntimeException failure)
    {
        return !lines.newline && !lines.oversized && TechLogRecord.isIncomplete(failure);
    }

    private void index(Pointer pointer, String text)
    {
        Source source = pointer.source();
        Map<String, String> props = parse(text);
        index.readEvents++;
        LocalDateTime end = time(get(props, "ts"));
        // Include intersecting intervals, including long parents ending after 'to'.
        LocalDateTime start = end.minusNanos(Math.multiplyExact(number(props, "duration"), 1000));
        if (end.isBefore(lower) || start.isAfter(upper)) return;
        Event event = new Event(pointer, end, number(props, "duration"),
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
        TechLogGroups.aggregate(index, event, props);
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
        for (String name : List.of(file.getFileName().toString(), file.getParent().toString().replace('\\', '/').replaceAll("(?m)^.*/", "")))
        {
            var match = PRODUCER_PID.matcher(name);
            if (match.find()) return match.group(1);
        }
        return !get(properties, "PID").isBlank() ? get(properties, "PID") : source.file().getFileName().toString();
    }

}
