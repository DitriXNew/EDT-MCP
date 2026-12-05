/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.HostKind;

/** Separate, finite consent allowance for operations that ask inside a bounded job. */
public final class ConsentOperationBudget
{
    /** Covers the shell probe and the prompt, without consuming the operation's timeout. */
    public static final long CONSENT_WAIT_MS = 60_000L;

    public static final int MAX_PROMPT_WAIT_SECONDS =
        (int)((CONSENT_WAIT_MS - DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS) / 1000L);

    private ConsentOperationBudget()
    {
    }

    /** The headless host never prompts; previews never request consent. */
    public static long totalWaitMs(long operationMs, boolean confirm, HostKind host)
    {
        return operationMs + (confirm && host == HostKind.WINDOWED ? CONSENT_WAIT_MS : 0L);
    }

    /** Bound legacy stored prompt settings by the allowance reserved by these callers. */
    public static int promptWaitSeconds(String toolName, int configured)
    {
        return switch (toolName)
        {
            case "delete_metadata", "rename_metadata_object", "infobase_extensions" -> //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                Math.min(configured, MAX_PROMPT_WAIT_SECONDS);
            default -> configured;
        };
    }
}
