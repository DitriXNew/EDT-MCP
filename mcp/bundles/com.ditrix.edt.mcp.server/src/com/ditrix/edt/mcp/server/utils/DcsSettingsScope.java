/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.AppearanceCatalogue;

/** Per-invocation scratch space and project lookups shared by nested settings and schema operations. */
final class DcsSettingsScope
{
    private DcsSettingsScope()
    {
        // Utility class
    }

    /**
     * One planner invocation's project lookup. Planning is synchronous and every public entry is
     * synchronized; a per-thread slot keeps nested schema/dynamic-list planner calls supplied without
     * turning the already-wide recursive settings API into another parallel parameter chain. Slots
     * are bound only by a {@link ThreadLocalScope}, so nothing outlives the planner call on a
     * pooled thread.
     */
    private static final ThreadLocalScope.Slot<StyleValueBuilder.NamedColorResolver> NAMED_COLOR_RESOLVER =
        new ThreadLocalScope.Slot<>();
    private static final ThreadLocalScope.Slot<AppearanceCatalogue> APPEARANCE_CATALOGUE =
        new ThreadLocalScope.Slot<>();
    /** Recursive helpers keep their reset/read order, with errors confined to the calling thread. */
    private static final ThreadLocalScope.Slot<ParseScratch> PARSE_SCRATCH =
        new ThreadLocalScope.Slot<>();

    static <T> T withNamedColors(StyleValueBuilder.NamedColorResolver resolver,
        Supplier<T> operation)
    {
        try (var scope = ThreadLocalScope.open(NAMED_COLOR_RESOLVER, resolver))
        {
            return operation.get();
        }
    }

    static <T> T withAppearanceCatalogue(AppearanceCatalogue catalogue,
        Supplier<T> operation)
    {
        try (var scope = ThreadLocalScope.open(APPEARANCE_CATALOGUE, catalogue))
        {
            return operation.get();
        }
    }

    static ThreadLocalScope<ParseScratch> openParseScope()
    {
        return ThreadLocalScope.openIfAbsent(PARSE_SCRATCH, ParseScratch::new);
    }

    static StyleValueBuilder.NamedColorResolver namedColors()
    {
        return NAMED_COLOR_RESOLVER.get();
    }

    static ParseScratch parseScratch()
    {
        return PARSE_SCRATCH.get();
    }

    static final class ParseScratch
    {
        String objectError;
        String arrayError;
        String arrayObjectError;
        String selectedKindError;
        String userFieldKindError;
        String filterKindError;
        String orderKindError;
        String stringError;
        String booleanError;
        String indexError;
        String primitiveStringError;
    }

    static AppearanceCatalogue currentCatalogue()
    {
        return APPEARANCE_CATALOGUE.get();
    }
}
