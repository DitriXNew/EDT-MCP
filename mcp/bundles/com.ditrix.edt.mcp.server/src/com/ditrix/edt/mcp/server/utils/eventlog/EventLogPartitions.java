/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.eventlog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import com.ditrix.edt.mcp.server.utils.eventlog.EventLogReader.EventLogException;

final class EventLogPartitions
{
    private EventLogPartitions() { }

    /**
     * Finds the newest partition (the file the log is appended to) among the listed ones.
     *
     * @param all every {@code *.lgp} path, sorted by file name
     * @return the newest partition carrying a timestamped name, or {@code null} when there is none
     */
    static Path newestPartition(List<Path> all)
    {
        for (int i = all.size() - 1; i >= 0; i--)
        {
            if (parsePartitionStart(all.get(i).getFileName().toString()) != null)
            {
                return all.get(i);
            }
        }
        return null;
    }

    /**
     * Lists every {@code *.lgp} of the directory, sorted by file name (oldest first).
     *
     * @param logDir the log directory
     * @return the partition paths
     * @throws EventLogException if the directory cannot be listed
     */
    static List<Path> listAllPartitions(Path logDir) throws EventLogException
    {
        List<Path> all = new ArrayList<>();
        try (Stream<Path> stream = Files.list(logDir))
        {
            stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lgp"))
                .forEach(all::add);
        }
        catch (IOException e)
        {
            throw new EventLogException("Failed to list log directory " + EventLogReader.shown(logDir) + ": " + e.getMessage(), e);
        }
        for (Path partition : all)
        {
            if (Files.isSymbolicLink(partition))
            {
                throw new EventLogException("Linked log partitions are not supported. Use a directory with regular files.");
            }
        }
        all.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return all;
    }

    /**
     * Picks the partitions overlapping the window out of the sorted listing; see
     * {@link EventLogReader#listPartitionsInRange(Path, long, long, boolean)}.
     *
     * @param all every {@code *.lgp} path, sorted by file name
     * @param fromRaw inclusive window start ({@code YYYYMMDDhhmmss})
     * @param toRaw inclusive window end ({@code YYYYMMDDhhmmss})
     * @param descending {@code true} to return the list newest-first
     * @return the selected partition paths
     */
    static List<Path> selectPartitions(List<Path> all, long fromRaw, long toRaw, boolean descending)
    {
        long fromDay = (fromRaw / 1000000L) * 1000000L;
        long toDay = (toRaw / 1000000L + 1) * 1000000L;
        List<Path> filtered = new ArrayList<>();
        int carryIdx = selectWindow(all, fromDay, toDay, filtered);
        if (carryIdx >= 0)
        {
            Path carry = all.get(carryIdx);
            if (filtered.isEmpty() || !filtered.get(0).equals(carry))
            {
                filtered.add(0, carry);
            }
        }
        if (descending)
        {
            Collections.reverse(filtered);
        }
        return filtered;
    }

    /**
     * Walks the name-sorted partitions, adding to {@code filtered} those whose start day
     * falls inside {@code [fromDay, toDay)} and tracking the last partition starting
     * on/before the window's first day (the carry-over candidate). Stops at the first
     * partition starting on/after {@code toDay}; a file without a leading 14-digit
     * timestamp is ignored.
     *
     * @param all every {@code *.lgp} path, sorted by file name
     * @param fromDay the window's first day, packed ({@code YYYYMMDD000000})
     * @param toDay the first day after the window, packed
     * @param filtered the output collector for the in-window partitions
     * @return the carry-over candidate index into {@code all}, or {@code -1} when there is none
     */
    private static int selectWindow(List<Path> all, long fromDay, long toDay, List<Path> filtered)
    {
        int carryIdx = -1;
        for (int i = 0; i < all.size(); i++)
        {
            Long startRaw = parsePartitionStart(all.get(i).getFileName().toString());
            if (startRaw != null)
            {
                if (startRaw.longValue() <= fromDay)
                {
                    carryIdx = i;
                }
                if (startRaw.longValue() >= toDay)
                {
                    break;
                }
                if (startRaw.longValue() >= fromDay)
                {
                    filtered.add(all.get(i));
                }
            }
        }
        return carryIdx;
    }

    /**
     * Parses the leading 14-digit {@code YYYYMMDDhhmmss} timestamp of a partition file name.
     *
     * @param name the {@code *.lgp} file name
     * @return the packed start timestamp, or {@code null} when the name does not carry one
     */
    private static Long parsePartitionStart(String name)
    {
        try
        {
            return Long.valueOf(name.substring(0, 14));
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
