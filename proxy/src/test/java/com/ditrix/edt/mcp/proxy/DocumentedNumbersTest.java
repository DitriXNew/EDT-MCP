/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/**
 * The numbers the proxy's documents state are its constants: each row is a phrase of a document, with the
 * constants' values in its {@code %s}, and the document must hold it (whitespace aside). A changed constant fails
 * here until its document says the new number; a number a document states and no row pins is written as the
 * constant's name instead. The EDT plugin pins the numbers it documents alike, with the same check
 * ({@link DocumentedNumbers}).
 */
public class DocumentedNumbersTest
{
    private static final String README = "README.md"; //$NON-NLS-1$
    private static final int MIB = 1024 * 1024;

    /** Each row: the document, the phrase, the values that fill its {@code %s}. */
    private static Object[][] rows() throws ReflectiveOperationException
    {
        long closeWait = TimeUnit.MILLISECONDS.toSeconds(McpProxyHandler.CLOSE_WAIT_MILLIS);
        long deleteAttempt = TimeUnit.MILLISECONDS.toSeconds(Backend.DELETE_ATTEMPT_MILLIS);
        long deleteRetry = TimeUnit.MILLISECONDS.toSeconds(Backend.TOOL_QUEUE_WAIT_MS);
        return new Object[][] {
            { README, "| `%s` | Port the proxy listens on", DocumentedNumbers.constant(ProxyConfig.class.getName(), "DEFAULT_PORT") }, //$NON-NLS-1$ //$NON-NLS-2$
            { README, "| `%s-%s` | Backend port scan range", DocumentedNumbers.constant(ProxyConfig.class.getName(), "DEFAULT_SCAN_FROM"), //$NON-NLS-1$ //$NON-NLS-2$
                DocumentedNumbers.constant(ProxyConfig.class.getName(), "DEFAULT_SCAN_TO") }, //$NON-NLS-1$
            { README, "| `%s` | Periodic registry refresh interval", DocumentedNumbers.constant(ProxyConfig.class.getName(), "DEFAULT_REFRESH_SECONDS") }, //$NON-NLS-1$ //$NON-NLS-2$
            { README, "| `%s` | Timeout per forwarded call, seconds; keep it above EDT's own %s s response deadline", //$NON-NLS-1$
                ProxyConfig.DEFAULT_BACKEND_TIMEOUT_SECONDS, ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS },
            { README, "--refresh 30 --timeout %s", ProxyConfig.DEFAULT_BACKEND_TIMEOUT_SECONDS }, //$NON-NLS-1$
            { README, "refresh=30 timeout=%s", ProxyConfig.DEFAULT_BACKEND_TIMEOUT_SECONDS }, //$NON-NLS-1$
            { README, "the proxy tracks at most %s concurrently open client sessions", //$NON-NLS-1$
                String.format(Locale.ROOT, "%,d", SessionManager.MAX_SESSIONS) }, //$NON-NLS-1$
            { README, "waits for them for at most %s s", closeWait }, //$NON-NLS-1$
            { README, "at most %s closes wait at once", McpProxyHandler.CLOSE_WAITS }, //$NON-NLS-1$
            { README, "not answer within %s s", deleteAttempt }, //$NON-NLS-1$
            { README, "is sent it again, at most every %s s, for up to %s s", deleteAttempt, deleteRetry }, //$NON-NLS-1$
            { README, "Past those %s s the DELETE is given up", deleteRetry }, //$NON-NLS-1$
            { README, "through one pool of %s threads, of which one EDT takes at most %s, with at most %s waiting per EDT", //$NON-NLS-1$
                Backend.NOTIFIER_THREADS, Backend.NOTIFIER_THREADS_PER_BACKEND, Backend.NOTIFIER_QUEUE },
            { README, "at most %s calls wait on one EDT at once", Backend.MAX_CALLS }, //$NON-NLS-1$
            { README, "%s is what each EDT's `list_projects` lane leaves", Backend.MAX_CALLS }, //$NON-NLS-1$
            // One phrase, two waits: the workspace check's and the discovery poll's.
            { README, "a workspace check or a discovery poll past its %s s", //$NON-NLS-1$
                DocumentedNumbers.constant(Backend.class.getName(), "HANDSHAKE_TIMEOUT_SECONDS") }, //$NON-NLS-1$
            { README, "a workspace check or a discovery poll past its %s s", //$NON-NLS-1$
                DocumentedNumbers.constant(BackendRegistry.class.getName(), "DISCOVERY_TIMEOUT_SECONDS") }, //$NON-NLS-1$
            { README, "at most %s requests to every EDT at once", McpProxyHandler.FAN_OUTS }, //$NON-NLS-1$
            { README, "waits up to %s s for a place", McpProxyHandler.RETRY_AFTER_SECONDS }, //$NON-NLS-1$
            { README, "at most %s requests on its own threads at once", McpProxyHandler.MAX_WORKER_WAITS }, //$NON-NLS-1$
            { README, "the worker pool is %s, so", ProxyServer.WORKER_THREADS }, //$NON-NLS-1$
            { README, "worker until the %s s request read deadline", Main.REQUEST_READ_TIMEOUT_S }, //$NON-NLS-1$
            { README, "%s MiB of requests and answers at once (%s x 2 x %s MiB: what %s waiting requests held", //$NON-NLS-1$
                McpProxyHandler.HELD_BYTES / MIB, McpProxyHandler.MAX_WORKER_WAITS, McpProxyHandler.MAX_BODY_BYTES / MIB,
                McpProxyHandler.MAX_WORKER_WAITS },
            { README, "than %s requests are in flight or queued", McpProxyHandler.MAX_IN_FLIGHT_REQUESTS }, //$NON-NLS-1$
            { README, "`503` with `Retry-After: %s`", McpProxyHandler.RETRY_AFTER_SECONDS }, //$NON-NLS-1$
            { README, "A backend keeps at most %s client sessions", Backend.MAX_CLIENT_SESSIONS }, //$NON-NLS-1$
        };
    }

    @Test
    public void everyNumberTheDocumentsStateIsTheConstants() throws Exception
    {
        DocumentedNumbers.assertStated(Path.of(""), rows()); //$NON-NLS-1$
    }
}
