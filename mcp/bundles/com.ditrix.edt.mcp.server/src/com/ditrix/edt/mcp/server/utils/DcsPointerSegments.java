/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.DcsAddress.SegmentKind;

/** Decides when a decoded DCS pointer segment denotes an index or a natural key. */
public final class DcsPointerSegments
{
    private static final String ITEMS = "items"; //$NON-NLS-1$

    private final List<String> segments;
    private final List<SegmentKind> segmentKinds;

    DcsPointerSegments(List<String> segments, List<SegmentKind> segmentKinds)
    {
        this.segments = segments;
        this.segmentKinds = Collections.unmodifiableList(new ArrayList<>(segmentKinds));
    }

    /**
     * Tests whether the segment at {@code position} addresses a named node by its natural key. A
     * numeric data-set or field name is still a natural key because classification uses its collection
     * context, not only the segment's characters.
     *
     * @param position zero-based position in {@link DcsAddress#segments()}
     * @return whether the segment is a natural key; {@code false} for an invalid position
     */
    public boolean isNaturalKeySegment(int position)
    {
        return kindAt(position) == SegmentKind.NATURAL_KEY;
    }

    /**
     * Tests whether the segment at {@code position} is a zero-based index into an ordered collection.
     *
     * @param position zero-based position in {@link DcsAddress#segments()}
     * @return whether the segment is an index; {@code false} for an invalid position
     */
    public boolean isIndexSegment(int position)
    {
        return kindAt(position) == SegmentKind.INDEX;
    }

    /**
     * Returns an index segment's integer value.
     *
     * @param position zero-based position in {@link DcsAddress#segments()}
     * @return the index, or empty when the segment is not index-addressed
     */
    public OptionalInt indexAt(int position)
    {
        return isIndexSegment(position) ? parseIndex(segments.get(position)) : OptionalInt.empty();
    }

    /** @return whether any node in this address is selected by a positional index */
    public boolean isIndexAddressed()
    {
        return segmentKinds.contains(SegmentKind.INDEX);
    }
    private SegmentKind kindAt(int position)
    {
        return position >= 0 && position < segmentKinds.size()
            ? segmentKinds.get(position) : SegmentKind.STRUCTURAL;
    }

    static String escape(String decoded)
    {
        return decoded == null ? "" : decoded.replace("~", "~0").replace("/", "~1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    private static final Set<String> NATURAL_KEY_COLLECTIONS = naturalKeyCollections();

    private static final Set<String> STRICT_INDEX_CONTEXTS = strictIndexContexts();

    private static final Set<String> NATURAL_ITEM_CONTEXTS = Set.of(
        "groupFields", "dataParameters", "outputParameters", "userFields"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    static OptionalInt parseIndex(String segment)
    {
        if (segment == null || segment.isEmpty())
        {
            return OptionalInt.empty();
        }
        for (int i = 0; i < segment.length(); i++)
        {
            if (!Character.isDigit(segment.charAt(i)))
            {
                return OptionalInt.empty();
            }
        }
        try
        {
            return OptionalInt.of(Integer.parseInt(segment));
        }
        catch (NumberFormatException e)
        {
            return OptionalInt.empty();
        }
    }

    static boolean isNaturalKeyPosition(List<String> segments, int position)
    {
        if (position <= 0)
        {
            return false;
        }
        String collection = segments.get(position - 1);
        return NATURAL_KEY_COLLECTIONS.contains(collection)
            || ITEMS.equals(collection) && !isStrictIndexPosition(segments, position);
    }

    static boolean isFlexibleIndexPosition(List<String> segments, int position)
    {
        return position > 0 && ITEMS.equals(segments.get(position - 1))
            && !isStrictIndexPosition(segments, position);
    }

    static boolean isStrictIndexPosition(List<String> segments, int position)
    {
        if (position <= 0)
        {
            return false;
        }
        String collection = segments.get(position - 1);
        if ("dataSetLinks".equals(collection) || "rows".equals(collection) //$NON-NLS-1$ //$NON-NLS-2$
            || "columns".equals(collection)) //$NON-NLS-1$
        {
            return true;
        }
        if (!ITEMS.equals(collection))
        {
            return false;
        }
        return strictAncestor(segments, position);
    }

    private static boolean strictAncestor(List<String> segments, int position)
    {
        for (int i = position - 2; i >= 0; i--)
        {
            String ancestor = segments.get(i);
            if (STRICT_INDEX_CONTEXTS.contains(ancestor))
            {
                return true;
            }
            if (NATURAL_ITEM_CONTEXTS.contains(ancestor))
            {
                return false;
            }
        }
        return false;
    }

    private static Set<String> naturalKeyCollections()
    {
        Set<String> result = new HashSet<>();
        Collections.addAll(result, "dataSources", "dataSets", "fields", "parameters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "calculatedFields", "totalFields", "variants"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return Collections.unmodifiableSet(result);
    }

    private static Set<String> strictIndexContexts()
    {
        Set<String> result = new HashSet<>();
        Collections.addAll(result, "selection", "filter", "order", "conditionalAppearance", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "settings", "defaultSettings", "listSettings"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return Collections.unmodifiableSet(result);
    }
}
