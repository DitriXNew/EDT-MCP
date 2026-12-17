/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.bm.core.BmLockWaitTimeoutException;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/**
 * A BM write whose body timed out waiting for a model lock other EDT work holds. Raised only by
 * {@link BmTransactions}' write task, so the platform has rolled the transaction back (its reactor rolls back on
 * any throwable from the task body). Stays a {@link BmLockWaitTimeoutException}, and is a {@link Refusals.Marker}:
 * EDT working as designed, logged at INFO without a stack.
 * <p>
 * No automatic retry: the write runs on the UI thread, where every lock wait freezes EDT for the platform's wait
 * limit (about 20 s), and the holder (a full check rebuild, for one) can keep the lock for minutes.
 */
public final class BmLockWaitRefusal
    extends BmLockWaitTimeoutException
    implements Refusals.Marker
{
    private static final long serialVersionUID = 1L;

    private final String platformMessage;

    private BmLockWaitRefusal(String message, String platformMessage)
    {
        super(message);
        this.platformMessage = platformMessage;
    }

    /**
     * Classifies what a write task body threw. Call only where the throw provably rolled the transaction back.
     *
     * @param thrown what the body threw
     * @return the refusal when the chain carries a lock-wait timeout, else {@code thrown} itself
     */
    static RuntimeException classify(RuntimeException thrown)
    {
        if (thrown instanceof BmLockWaitRefusal)
        {
            return thrown;
        }
        BmLockWaitTimeoutException timeout = PlatformFailures.lockWaitTimeout(thrown);
        if (timeout == null)
        {
            return thrown;
        }
        BmLockWaitRefusal refusal = new BmLockWaitRefusal(message(timeout.getMessage(), WriteScope.currentProgress()),
            timeout.getMessage());
        // The original stays reachable for a site that still logs with a stack, without becoming the cause
        // a message unwrapper would prefer over this answer.
        refusal.addSuppressed(thrown);
        return refusal;
    }

    /**
     * The answer for a rolled-back write, by what the call had changed before it.
     *
     * @param platformMessage the platform's text, naming the lock and its holders
     * @param progress what the call had changed before this write
     * @return the message
     */
    static String message(String platformMessage, WriteScope.Progress progress)
    {
        String head = "EDT timed out waiting for a model lock held by other EDT work, so this write was rolled back" //$NON-NLS-1$
            + (platformMessage == null || platformMessage.isBlank() ? "." : " (" + platformMessage.strip() + ")."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String holders = " " + McpConstants.TOOL_GET_BM_ACTIVITY + " shows which threads hold BM transactions."; //$NON-NLS-1$ //$NON-NLS-2$
        switch (progress)
        {
        case NOTHING:
            return head + " " + McpConstants.NOTHING_WRITTEN_RETRY_IS_SAFE //$NON-NLS-1$
                + " The holder is usually EDT's own derived-data work (checks, indexes) after a change in a large " //$NON-NLS-1$
                + "project. " + McpConstants.RETRY_SAME_CALL_LATER + holders; //$NON-NLS-1$
        case SOMETHING:
            return head + " An earlier write of this call had already committed, so the project may be partly " //$NON-NLS-1$
                + "changed: inspect it before repeating the call." + holders; //$NON-NLS-1$
        default:
            return head + " Whether an earlier write of this call committed is not known here: inspect the project " //$NON-NLS-1$
                + "before repeating the call." + holders; //$NON-NLS-1$
        }
    }

    @Override
    public String logDetail()
    {
        return "BM lock wait timed out, write rolled back: " + platformMessage; //$NON-NLS-1$
    }
}
