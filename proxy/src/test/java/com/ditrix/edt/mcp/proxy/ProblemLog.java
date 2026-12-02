/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * What a class of the proxy logs as a problem - {@link Level#WARNING} or above - while a test runs. Expected load and
 * a client's own behaviour are logged at {@code INFO} at most, so a test of either asserts {@link #assertNone}.
 */
final class ProblemLog extends Handler implements AutoCloseable
{
    private final Logger logger;
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    private ProblemLog(Logger logger)
    {
        this.logger = logger;
        logger.addHandler(this);
    }

    /**
     * Starts recording what a class logs as a problem; {@link #close()} stops it.
     *
     * @param logging the class whose logger is listened to
     * @return the recorder
     */
    static ProblemLog of(Class<?> logging)
    {
        return new ProblemLog(Logger.getLogger(logging.getName()));
    }

    /** @return the records of {@link Level#WARNING} and above so far */
    List<LogRecord> records()
    {
        return List.copyOf(records);
    }

    /**
     * Asserts that nothing was logged as a problem.
     *
     * @param why what the test does that must not be one
     */
    void assertNone(String why)
    {
        assertTrue(why + ", logged at INFO at most: " //$NON-NLS-1$
            + records.stream().map(record -> record.getLevel() + " " + record.getMessage()).toList(), //$NON-NLS-1$
            records.isEmpty());
    }

    @Override
    public void publish(LogRecord record)
    {
        if (record.getLevel().intValue() >= Level.WARNING.intValue())
        {
            records.add(record);
        }
    }

    @Override
    public void flush()
    {
        // nothing is buffered
    }

    @Override
    public void close()
    {
        logger.removeHandler(this);
    }
}
