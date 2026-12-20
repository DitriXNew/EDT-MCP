// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

import com.ditrix.edt.mcp.server.tools.metadata.adopt.ModelSnapshot.Child;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.ModelSnapshot.Node;

/** The differences between two {@link ModelSnapshot}s: what the current source has that the stored copy lacks. */
public final class SnapshotDiff
{
    /** One difference; {@code source} is the current source's value, {@code base} the stored copy's. */
    public record Difference(String path, String change, String source, String base)
    {
        public Map<String, String> toMap()
        {
            Map<String, String> map = new LinkedHashMap<>();
            map.put("path", path); //$NON-NLS-1$
            map.put("change", change); //$NON-NLS-1$
            if (source != null) map.put("source", shown(source)); //$NON-NLS-1$
            if (base != null) map.put("base", shown(base)); //$NON-NLS-1$
            return map;
        }
    }

    /** The most characters of one value an answer carries; values are compared whole. */
    static final int MAX_SHOWN_LENGTH = 400;

    static String shown(String value)
    {
        return value.length() <= MAX_SHOWN_LENGTH ? value
            : value.substring(0, MAX_SHOWN_LENGTH) + "...(" + value.length() + " chars)"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    public static final String ADDED = "added"; //$NON-NLS-1$
    public static final String REMOVED = "removed"; //$NON-NLS-1$
    public static final String CHANGED = "changed"; //$NON-NLS-1$
    public static final String REORDERED = "reordered"; //$NON-NLS-1$

    private SnapshotDiff()
    {
    }

    /**
     * Compares the current source with the stored copy.
     *
     * @param source the snapshot of the source object now
     * @param base the snapshot of the copy stored at adoption or at the last update
     * @return the differences, in walk order; empty when the copy matches the source
     */
    public static List<Difference> compare(Node source, Node base)
    {
        List<Difference> differences = new ArrayList<>();
        compare("", source, base, differences); //$NON-NLS-1$
        return differences;
    }

    private static void compare(String path, Node source, Node base, List<Difference> out)
    {
        if (!source.type().equals(base.type()))
        {
            out.add(new Difference(label(path), CHANGED, source.type(), base.type()));
            return;
        }
        for (String feature : new TreeSet<>(union(source.values(), base.values())))
        {
            String now = source.values().get(feature);
            String then = base.values().get(feature);
            if (!Objects.equals(now, then))
            {
                out.add(new Difference(join(path, feature), CHANGED, now, then));
            }
        }
        for (String feature : new TreeSet<>(union(source.children(), base.children())))
        {
            compareChildren(join(path, feature), source.children().getOrDefault(feature, List.of()),
                base.children().getOrDefault(feature, List.of()), out);
        }
    }

    private static void compareChildren(String path, List<Child> source, List<Child> base, List<Difference> out)
    {
        Map<String, Node> before = byKey(base);
        Map<String, Node> now = byKey(source);
        List<String> commonNow = new ArrayList<>();
        for (Child child : source)
        {
            Node previous = before.get(child.key());
            if (previous == null)
            {
                out.add(new Difference(element(path, child.key()), ADDED, child.node().type(), null));
            }
            else
            {
                commonNow.add(child.key());
                compare(element(path, child.key()), child.node(), previous, out);
            }
        }
        List<String> commonBefore = new ArrayList<>();
        for (Child child : base)
        {
            if (!now.containsKey(child.key()))
            {
                out.add(new Difference(element(path, child.key()), REMOVED, null, child.node().type()));
            }
            else
            {
                commonBefore.add(child.key());
            }
        }
        if (!commonNow.equals(commonBefore) && !commonNow.isEmpty() && !commonNow.get(0).startsWith("#")) //$NON-NLS-1$
        {
            out.add(new Difference(path, REORDERED, String.join(", ", commonNow), String.join(", ", commonBefore))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static Map<String, Node> byKey(List<Child> children)
    {
        Map<String, Node> map = new LinkedHashMap<>();
        for (Child child : children)
        {
            map.putIfAbsent(child.key(), child.node());
        }
        return map;
    }

    private static List<String> union(Map<String, ?> a, Map<String, ?> b)
    {
        List<String> keys = new ArrayList<>(a.keySet());
        keys.addAll(b.keySet());
        return keys;
    }

    private static String join(String path, String feature)
    {
        return path.isEmpty() ? feature : path + "." + feature; //$NON-NLS-1$
    }

    private static String element(String path, String key)
    {
        return key.isEmpty() ? path : path + "[" + key + "]"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String label(String path)
    {
        return path.isEmpty() ? "(root)" : path; //$NON-NLS-1$
    }
}
