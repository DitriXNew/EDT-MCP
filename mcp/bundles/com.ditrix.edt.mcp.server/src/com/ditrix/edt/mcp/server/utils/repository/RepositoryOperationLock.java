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
 * not wait. The key is {@link DesignerInfobase#lockKey()}, the canonical infobase location.
 */
public final class RepositoryOperationLock
{
    /** The lock every runner of this EDT shares. */
    static final RepositoryOperationLock SHARED = new RepositoryOperationLock();

    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    /** A held lock; closing it releases the lock. */
    public static final class Lease implements AutoCloseable
    {
        private final ReentrantLock lock;
        private boolean closed;

        private Lease(ReentrantLock lock)
        {
            this.lock = lock;
        }

        @Override
        public void close()
        {
            if (!closed)
            {
                closed = true;
                lock.unlock();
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
        ReentrantLock lock = locks.computeIfAbsent(key, ignored -> new ReentrantLock(true));
        if (!lock.tryLock(Math.max(0L, waitMs), TimeUnit.MILLISECONDS))
        {
            throw new Busy(waitMs);
        }
        return new Lease(lock);
    }
}
