/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Map;
import java.util.TreeMap;

/** Text matches by kind: those the rename changes and those it leaves as they are. */
final class RenameTextCounts
{
    private final Map<String, Integer> changed = new TreeMap<>();
    private final Map<String, Integer> left = new TreeMap<>();

    void add(String kind, boolean change)
    {
        (change ? changed : left).merge(kind, 1, Integer::sum);
    }

    int changed()
    {
        return total(changed);
    }

    int left()
    {
        return total(left);
    }

    int leftOf(String kind)
    {
        return left.getOrDefault(kind, 0);
    }

    int of(String kind)
    {
        return changed.getOrDefault(kind, 0) + leftOf(kind);
    }

    /** For example {@code 130 (text-code 9, text-qualified 121)}, or {@code 0}. */
    String describeChanged()
    {
        return describe(changed);
    }

    String describeLeft()
    {
        return describe(left);
    }

    private static int total(Map<String, Integer> counts)
    {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static String describe(Map<String, Integer> counts)
    {
        return counts.isEmpty() ? "0" : total(counts) + " (" + RenameReport.join(counts.entrySet(), entry -> { //$NON-NLS-1$ //$NON-NLS-2$
            Map.Entry<?, ?> count = (Map.Entry<?, ?>)entry;
            return count.getKey() + " " + count.getValue(); //$NON-NLS-1$
        }) + ")"; //$NON-NLS-1$
    }
}
