/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

/** Port conflict messages for failed launches. */
public final class LaunchPortConflictMessages
{
    private LaunchPortConflictMessages() { }

    /**
     * The actionable failure message for an operation that could not proceed because EDT's
     * standalone-server port-conflict dialog was auto-cancelled. Shared by {@code update_database}
     * and the pre-launch DB update so both explain the same condition in the same words.
     *
     * <p>Without it the caller sees only what EDT reports for a cancelled server start —
     * "User has cancelled operation." — which names neither the port conflict nor anything the
     * caller could do about it.
     *
     * @param detail the busy-port summary from the dialog (may be {@code null})
     * @return the message, never {@code null}
     */
    public static String portConflictError(String detail)
    {
        return portConflictError(detail, LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY);
    }

    /**
     * Same message, told apart by WHY the conflict was refused. A refusal that happened because
     * the "Find free port" button could not be located must NOT advise re-calling with
     * {@code reassign}: that call already did, and repeating it reproduces the same refusal.
     *
     * @param detail the busy-port summary from the dialog (may be {@code null})
     * @param reason {@link LaunchUpdateDialogAutoConfirmer#PORT_REASON_POLICY} or {@link LaunchUpdateDialogAutoConfirmer#PORT_REASON_BUTTON_NOT_FOUND}
     * @return the message, never {@code null}
     */
    public static String portConflictError(String detail, String reason)
    {
        if (LaunchUpdateDialogAutoConfirmer.PORT_REASON_NOT_ATTRIBUTED.equals(reason))
        {
            return "the standalone server could not start because its network ports are already " //$NON-NLS-1$
                + "in use" //$NON-NLS-1$
                + (detail == null ? "." : ": " + detail) //$NON-NLS-1$ //$NON-NLS-2$
                + " The conflict dialog could not be attributed to this call - it named a server " //$NON-NLS-1$
                + "this call is not the one starting, or the infobase name could not be resolved - " //$NON-NLS-1$
                + "so it was cancelled rather than answered with a choice that rewrites someone " //$NON-NLS-1$
                + "else's server configuration. If it belonged to another operation running at the " //$NON-NLS-1$
                + "same time, retry; otherwise free the busy ports."; //$NON-NLS-1$
        }
        if (LaunchUpdateDialogAutoConfirmer.PORT_REASON_VETOED.equals(reason))
        {
            return "the standalone server could not start because its network ports are already " //$NON-NLS-1$
                + "in use" //$NON-NLS-1$
                + (detail == null ? "." : ": " + detail) //$NON-NLS-1$ //$NON-NLS-2$
                + " standaloneServerPortConflict=reassign was requested, but another operation " //$NON-NLS-1$
                + "running on this EDT at the same time had not asked for it, and moving the server " //$NON-NLS-1$
                + "rewrites its configuration for every user of it — so the conflict was refused " //$NON-NLS-1$
                + "rather than resolved under that operation. Retry once it has finished, or free " //$NON-NLS-1$
                + "the ports."; //$NON-NLS-1$
        }
        String tail = LaunchUpdateDialogAutoConfirmer.PORT_REASON_BUTTON_NOT_FOUND.equals(reason)
            ? " standaloneServerPortConflict=reassign was requested, but EDT's 'Find free port' " //$NON-NLS-1$
                + "button could not be located by label (an EDT build or locale this plugin does " //$NON-NLS-1$
                + "not know), so the dialog was cancelled rather than pressed blind. Repeating the " //$NON-NLS-1$
                + "call will not help: free those ports, or move the server once from the EDT UI." //$NON-NLS-1$
            : " EDT offered to move the server to free ports; this call declined, because that " //$NON-NLS-1$
                + "rewrites the server configuration and changes the address its clients connect " //$NON-NLS-1$
                + "to. Free those ports and retry — most often the holder is an ibsrv process left " //$NON-NLS-1$
                + "over from an earlier EDT session (stop it, or stop the server in EDT's Servers " //$NON-NLS-1$
                + "view). To let EDT move the server instead, re-call with " //$NON-NLS-1$
                + "standaloneServerPortConflict='reassign'."; //$NON-NLS-1$
        return "the standalone server could not start because its network ports are already " //$NON-NLS-1$
            + "in use" //$NON-NLS-1$
            + (detail == null ? "." : ": " + detail) //$NON-NLS-1$ //$NON-NLS-2$
            + tail;
    }
}
