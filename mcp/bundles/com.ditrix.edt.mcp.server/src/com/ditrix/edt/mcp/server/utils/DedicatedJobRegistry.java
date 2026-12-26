// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * A {@link BackgroundJobs} registry kept apart from {@link BackgroundJobs#shared()} for a tool whose jobs are
 * frequent: on the shared registry they would evict other tools' unread results and occupy the workers that
 * rename, git clone, export and Workmate calls need, and a full shared pool would hold them back in turn. Each one
 * has its own small pool and record cap. {@code get_job_status}, {@code cancel_job} and {@code get_server_status}
 * look jobs up in every one of {@link #ALL}; bundle activation starts them and shutdown stops them together.
 */
public final class DedicatedJobRegistry
{
    /** {@code search_in_code} (#1138): searches that scan at once; further ones wait in the queue. */
    public static final DedicatedJobRegistry SEARCH = new DedicatedJobRegistry(2, 32);

    /**
     * {@code write_module_source} (#1341): as many workers as the HTTP transport has execution slots, so writes
     * that ran concurrently on the call threads still do; a write that waits for its rule holds only one of these.
     */
    public static final DedicatedJobRegistry MODULE_WRITES = new DedicatedJobRegistry(8, 64);

    /** {@code find_references} (#1651): its walks can take minutes, so they must not hold the {@link #SEARCH} workers. */
    public static final DedicatedJobRegistry REFERENCES = new DedicatedJobRegistry(2, 32);

    /** Every dedicated registry. */
    public static final List<DedicatedJobRegistry> ALL = List.of(SEARCH, MODULE_WRITES, REFERENCES);

    private final int workerThreads;
    private final int maxStoredJobs;
    private BackgroundJobs shared;
    private boolean stopped;

    private DedicatedJobRegistry(int workerThreads, int maxStoredJobs)
    {
        this.workerThreads = workerThreads;
        this.maxStoredJobs = maxStoredJobs;
    }

    /** @return the worker count of this registry */
    public int workerThreads()
    {
        return workerThreads;
    }

    /** @return the record cap of this registry */
    public int maxStoredJobs()
    {
        return maxStoredJobs;
    }

    /**
     * @return the registry, created lazily; {@code null} once {@link #shutdown()} ran and until {@link #start()},
     *         so a late caller can never recreate a registry nobody closes
     */
    public synchronized BackgroundJobs shared()
    {
        if (stopped)
        {
            return null;
        }
        if (shared == null || shared.isClosed())
        {
            shared = new BackgroundJobs(maxStoredJobs, workerThreads);
        }
        return shared;
    }

    /** Reopens admission; only bundle activation calls it. */
    public synchronized void start()
    {
        stopped = false;
    }

    /** Stops and forgets the registry, and refuses a new one. Safe to call repeatedly. */
    public void shutdown()
    {
        BackgroundJobs toClose;
        synchronized (this)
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

    /** {@link #start()} of every dedicated registry. */
    public static void startAll()
    {
        ALL.forEach(DedicatedJobRegistry::start);
    }

    /** {@link #shutdown()} of every dedicated registry; one that fails does not keep the others open. */
    public static void shutdownAll()
    {
        RuntimeException failure = null;
        for (DedicatedJobRegistry registry : ALL)
        {
            try
            {
                registry.shutdown();
            }
            catch (RuntimeException e)
            {
                if (failure == null)
                {
                    failure = e;
                }
                else
                {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null)
        {
            throw failure;
        }
    }

    /** @return the dedicated registries that are open now, without creating one */
    public static List<BackgroundJobs> openRegistries()
    {
        List<BackgroundJobs> open = new ArrayList<>();
        for (DedicatedJobRegistry registry : ALL)
        {
            BackgroundJobs jobs;
            synchronized (registry)
            {
                jobs = registry.stopped ? null : registry.shared;
            }
            if (jobs != null && !jobs.isClosed())
            {
                open.add(jobs);
            }
        }
        return open;
    }
}
