/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.fail;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

/** Both sides of each publication boundary must contend on the same monitor. */
public abstract class PublicationLockAssertions
{
    protected static Object monitor(Object owner) throws Exception
    {
        Field field = owner.getClass().getDeclaredField("monitor");
        field.setAccessible(true);
        return field.get(owner);
    }

    protected static Method method(Class<?> owner, String name, Class<?>... parameters) throws Exception
    {
        Method method = owner.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    protected static Thread thread(CheckedRunnable work, AtomicReference<Throwable> failure)
    {
        Thread result = new Thread(() -> {
            try
            {
                work.run();
            }
            catch (Throwable e)
            {
                failure.compareAndSet(null, e);
            }
        });
        result.setDaemon(true);
        return result;
    }

    protected static void assertBlockedOn(Thread thread, Object monitor) throws Exception
    {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (thread.isAlive() && System.nanoTime() < deadline)
        {
            ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
            if (info != null && info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(monitor))
            {
                return;
            }
            Thread.sleep(1);
        }
        fail("both participants must block on the owner's same monitor; state=" + thread.getState());
    }

    @FunctionalInterface
    protected interface CheckedRunnable
    {
        void run() throws Exception;
    }
}
