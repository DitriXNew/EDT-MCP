/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

/**
 * The registry of {@code search_in_code} background jobs (#1138), kept apart from
 * {@link BackgroundJobs#shared()} on purpose: a search is a read that can run many times a minute, so
 * on the shared registry it would evict other tools' unread results and occupy the workers that
 * rename, git clone, export and Workmate calls need. Its own small pool and record cap bound that.
 * {@code get_job_status} and {@code cancel_job} look jobs up here as well.
 */
public final class SearchInCodeJobs
{
    /** The owning tool name recorded on the jobs. */
    public static final String TOOL = "search_in_code"; //$NON-NLS-1$

    /** Searches that scan at once; further ones wait in the queue within their own budget. */
    static final int WORKER_THREADS = 2;

    /** Running plus unread finished searches kept; a search answered inline leaves no record. */
    static final int MAX_STORED_JOBS = 32;

    private static final Object LOCK = new Object();
    private static BackgroundJobs shared;
    private static boolean stopped;

    private SearchInCodeJobs()
    {
        // static holder
    }

    /**
     * @return the search registry, created lazily; {@code null} once {@link #shutdownShared()} ran and
     *         until {@link #startShared()}, so a late caller can never recreate a registry nobody closes
     */
    public static BackgroundJobs shared()
    {
        synchronized (LOCK)
        {
            if (stopped)
            {
                return null;
            }
            if (shared == null || shared.isClosed())
            {
                shared = new BackgroundJobs(MAX_STORED_JOBS, WORKER_THREADS);
            }
            return shared;
        }
    }

    /** Reopens admission; only bundle activation calls it. */
    public static void startShared()
    {
        synchronized (LOCK)
        {
            stopped = false;
        }
    }

    /** Stops and forgets the search registry, and refuses a new one. Safe to call repeatedly. */
    public static void shutdownShared()
    {
        BackgroundJobs toClose;
        synchronized (LOCK)
        {
            stopped = true;
            toClose = shared;
            shared = null;
        }
        if (toClose != null)
        {
            toClose.close();
        }
    }
}
