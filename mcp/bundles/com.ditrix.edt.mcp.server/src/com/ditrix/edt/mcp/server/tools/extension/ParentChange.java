// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Collection;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BoundedJob;

final class ParentChange
{
    private ParentChange() { }

    /** Budget of the {@code setParent} call itself (it returns once the manifest is saved). */
    static final long SET_PARENT_TIMEOUT_MS = 60_000L;

    /** How one {@code setParent} call ended, by its evidence ({@link SetParentCall}). */
    enum CallEnd
    {
        /** The manager was not called and never will be: nothing was changed. */
        NOT_ENTERED,
        /** The manager was called and has not returned: the change may still apply. */
        RUNNING,
        /** The manager raised: the base is unchanged only if a read-back proves it. */
        FAILED,
        /** The manager returned: the base was changed. */
        DONE
    }

    /**
     * Runs one {@code setParent} under one more hold of the gate and reads how far it got from {@code call}.
     *
     * <p>The job gives the hold back when it can change nothing any more. A call that was revoked before the
     * manager was entered never can, so its hold is given back here whatever the platform did. A job that ends
     * after this call has stopped waiting for it has, by then, asked EDT for a restart that nobody is waiting
     * for: its hold goes to {@link Platform#releaseAfterRestart} instead of being given back at once.
     */
    static CallEnd callSetParent(Platform platform, String extension, String base, Collection<String> bases,
        UpdateGate gate, SetParentCall call)
    {
        Runnable release = gate.retain();
        AtomicBoolean detached = new AtomicBoolean();
        Runnable ended = () -> {
            if (detached.get())
            {
                handOver(platform, extension, bases, release);
            }
            else
            {
                release.run();
            }
        };
        boolean waited = false;
        try
        {
            platform.setParent(extension, base, SET_PARENT_TIMEOUT_MS, call, ended);
            waited = true;
        }
        finally
        {
            // Whatever was raised, an Error included (BoundedJob rethrows the Error of a job on this thread): the
            // hold of a job that never can enter the manager is given back, and one whose manager call is still
            // running goes to the restart wait when that job ends.
            if (!waited)
            {
                if (call.revoke())
                {
                    release.run();
                }
                else
                {
                    detached.set(!call.hasReturned());
                }
            }
        }
        if (call.revoke())
        {
            release.run();
            return CallEnd.NOT_ENTERED;
        }
        if (!call.hasReturned())
        {
            // The job keeps its hold until it ends, so nothing publishes under a late change. The flag is set
            // BEFORE the manager call is looked at once more: the job gives its hold back only after the manager
            // has returned, so a job that has not returned here will find the flag set when it does.
            detached.set(true);
            if (!call.hasReturned())
            {
                return CallEnd.RUNNING;
            }
        }
        return call.failed() ? CallEnd.FAILED : CallEnd.DONE;
    }

    /**
     * Hands a hold on the reservation to the wait for a restart nobody else waits for. A hold that cannot be
     * handed over is given back at once: it must not be lost, which would keep the projects until EDT restarts.
     */
    static void handOver(Platform platform, String extension, Collection<String> bases, Runnable release)
    {
        boolean handed = false;
        try
        {
            platform.releaseAfterRestart(extension, bases, release);
            handed = true;
        }
        catch (RuntimeException e)
        {
            Log.warning(NAME + ": could not wait for the restart of '" + extension + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            // also for an Error, which goes on to the caller: the hold comes back first
            if (!handed)
            {
                release.run();
            }
        }
    }

    /** Why the manager was never called, for a message. */
    static String whyNotEntered(SetParentCall call)
    {
        if (call.failure() != null)
        {
            return call.failure();
        }
        BoundedJob.Outcome wait = call.waitOutcome();
        if (wait == BoundedJob.Outcome.TIMED_OUT || wait == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            return "it did not start within " + SET_PARENT_TIMEOUT_MS / 1000 + " seconds (EDT is busy)"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (wait == BoundedJob.Outcome.INTERRUPTED)
        {
            return "the call was interrupted before it started"; //$NON-NLS-1$
        }
        return "EDT's job manager did not run it (it is suspended, or the job was cancelled)"; //$NON-NLS-1$
    }
}
