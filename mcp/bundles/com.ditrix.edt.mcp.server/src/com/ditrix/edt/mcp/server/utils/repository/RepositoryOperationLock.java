/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One Designer operation per repository infobase at a time, within this EDT. A second caller on the same infobase
 * waits, in arrival order, up to its own bound, and is then refused with {@link Busy}; callers on other infobases do
 * not wait. The key is {@link DesignerInfobase#lockKey()}, the canonical infobase location; a key leaves the map
 * when no caller holds or awaits it, so the map does not grow with every infobase ever used.
 */
public final class RepositoryOperationLock
{
    /** The lock every runner of this EDT shares. */
    static final RepositoryOperationLock SHARED = new RepositoryOperationLock();

    private final ConcurrentHashMap<String, Entry> locks = new ConcurrentHashMap<>();

    /** The lock of one key and how many callers hold or wait for it; the entry leaves the map at zero. */
    private static final class Entry
    {
        final ReentrantLock lock = new ReentrantLock(true);
        int users;
    }

    /** A held lock; closing it releases the lock. */
    public final class Lease implements AutoCloseable
    {
        private final String key;
        private final Entry entry;
        private boolean closed;

        private Lease(String key, Entry entry)
        {
            this.key = key;
            this.entry = entry;
        }

        @Override
        public void close()
        {
            if (!closed)
            {
                closed = true;
                entry.lock.unlock();
                release(key);
            }
        }
    }

    /** Another operation held the infobase for the whole wait. */
    public static final class Busy extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;

        Busy(long waitMs)
        {
            super("Another configuration repository operation holds this repository infobase and did not end " //$NON-NLS-1$
                + "within " + waitMs + " ms; Designer was not launched. Wait for that operation to end, then " //$NON-NLS-1$ //$NON-NLS-2$
                + "call again."); //$NON-NLS-1$
        }
    }

    /**
     * @param key the canonical infobase key
     * @param waitMs how long to wait for another operation on the same infobase
     * @return the lease
     * @throws Busy when the wait ran out
     * @throws InterruptedException when interrupted while waiting
     */
    public Lease acquire(String key, long waitMs) throws InterruptedException
    {
        // The count is taken inside compute, so an entry is never removed between lookup and tryLock.
        Entry entry = locks.compute(key, (ignored, existing) -> {
            Entry result = existing == null ? new Entry() : existing;
            result.users++;
            return result;
        });
        boolean locked = false;
        try
        {
            locked = entry.lock.tryLock(Math.max(0L, waitMs), TimeUnit.MILLISECONDS);
        }
        finally
        {
            if (!locked)
            {
                release(key);
            }
        }
        if (!locked)
        {
            throw new Busy(waitMs);
        }
        return new Lease(key, entry);
    }

    /** @return how many infobases have an entry: one per infobase that is in use or awaited */
    int size()
    {
        return locks.size();
    }

    private void release(String key)
    {
        locks.computeIfPresent(key, (ignored, entry) -> --entry.users == 0 ? null : entry);
    }
}
