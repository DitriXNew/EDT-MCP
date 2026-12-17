/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

/**
 * The registry of {@code search_in_code} background jobs (#1138): {@link DedicatedJobRegistry#SEARCH}, kept apart
 * from {@link BackgroundJobs#shared()} because a search is a read that can run many times a minute.
 */
public final class SearchInCodeJobs
{
    /** The owning tool name recorded on the jobs. */
    public static final String TOOL = "search_in_code"; //$NON-NLS-1$

    private SearchInCodeJobs()
    {
        // static holder
    }

    /** @return the search registry; {@code null} while it is shut down (see {@link DedicatedJobRegistry#shared()}) */
    public static BackgroundJobs shared()
    {
        return DedicatedJobRegistry.SEARCH.shared();
    }

    /** Reopens admission; only bundle activation and tests call it. */
    public static void startShared()
    {
        DedicatedJobRegistry.SEARCH.start();
    }

    /** Stops and forgets the search registry, and refuses a new one. Safe to call repeatedly. */
    public static void shutdownShared()
    {
        DedicatedJobRegistry.SEARCH.shutdown();
    }
}
