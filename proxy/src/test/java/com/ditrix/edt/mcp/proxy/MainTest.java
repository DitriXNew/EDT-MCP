/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The connection ceiling {@link Main} installs before any HTTP server exists (issue #567 review).
 *
 * <p>It is the only admission decision in the proxy that does not need a worker thread: the
 * JDK's accept loop closes a connection outright once the limit is reached, so a burst arriving
 * while every worker is blocked on a backend cannot retain sockets without bound. The handler's
 * own 50-in-flight shed sits far below it and does the ordinary work.
 */
public class MainTest
{
    private static final String PROPERTY = "jdk.httpserver.maxConnections";

    private static final String READ_DEADLINE = "sun.net.httpserver.maxReqTime";

    private String originalValue;

    private String originalDeadline;

    @Before
    public void rememberProperty()
    {
        originalValue = System.getProperty(PROPERTY);
        originalDeadline = System.getProperty(READ_DEADLINE);
    }

    @After
    public void restoreProperty()
    {
        restore(PROPERTY, originalValue);
        restore(READ_DEADLINE, originalDeadline);
    }

    private static void restore(String property, String value)
    {
        if (value == null)
        {
            System.clearProperty(property);
        }
        else
        {
            System.setProperty(property, value);
        }
    }

    @Test
    public void aClientGetsADeadlineToSendItsRequestWhenTheOperatorSetNone()
    {
        // Without one the JDK lets a client take for ever to send a request, holding a worker - and the workers kept
        // for cancellations and pings (ProxyServer.CONTROL_THREADS) are workers too.
        System.clearProperty(READ_DEADLINE);

        Main.capOpenConnections();

        assertTrue("a stalled client must not hold a worker for minutes", Main.REQUEST_READ_TIMEOUT_S <= 120L); //$NON-NLS-1$
        assertEquals("the plugin's deadline", String.valueOf(Main.REQUEST_READ_TIMEOUT_S), //$NON-NLS-1$
            System.getProperty(READ_DEADLINE));

        System.setProperty(READ_DEADLINE, "30"); //$NON-NLS-1$
        Main.capOpenConnections();
        assertEquals("an explicit -D must win", "30", System.getProperty(READ_DEADLINE)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aCeilingIsInstalledWhenTheOperatorSetNone()
    {
        System.clearProperty(PROPERTY);

        Main.capOpenConnections();

        assertEquals("the proxy must not run with the JDK default of 'no limit'",
            "1024", System.getProperty(PROPERTY));
    }

    @Test
    public void anOperatorsOwnValueWins()
    {
        // Including turning the limit OFF: -1 is the JDK's "no limit", and an operator who asked
        // for it must get it rather than have this quietly overrule them.
        for (String chosen : new String[] {"64", "-1", "100000"})
        {
            System.setProperty(PROPERTY, chosen);

            Main.capOpenConnections();

            assertEquals("an explicit -D must win", chosen, System.getProperty(PROPERTY));
        }
    }
}
