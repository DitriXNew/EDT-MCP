/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

/**
 * A Designer launch that could not be prepared, started or awaited. Its message is scrubbed of credentials, and the
 * original failure is not kept as the cause - its message may hold them - only its stack trace.
 */
public final class DesignerRunException extends Exception
{
    private static final long serialVersionUID = 1L;

    /**
     * @param scrubbedMessage the message, already scrubbed
     * @param failure the original failure, whose stack trace alone is kept
     */
    DesignerRunException(String scrubbedMessage, Throwable failure)
    {
        super(scrubbedMessage);
        setStackTrace(failure.getStackTrace());
    }
}
