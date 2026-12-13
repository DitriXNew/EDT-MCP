/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.List;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Checks for a change in the number of applications with the resolved id. */
final class ApplicationRemovalCheck
{
    private ApplicationRemovalCheck()
    {
    }

    /** Maximum re-poll attempts for the read-back that confirms the application is gone. */
    static final int READ_BACK_MAX_POLLS = 5;

    /** Delay between read-back re-poll attempts (ms). */
    static final long READ_BACK_POLL_DELAY_MS = 300;

    /**
     * What the post-deletion read-back established. Three states, not two: a read that could not be
     * performed says NOTHING about the application, and reporting it as a confirmation is how a
     * destructive tool comes to claim an outcome nobody measured.
     */
    enum ReadBack
    {
        /** The application is gone (or one of several same-id twins is). */
        CONFIRMED,
        /** The count was read every time and never dropped — it is still listed. */
        STILL_LISTED,
        /** The list could not be read (deadline or platform failure), so nothing was established. */
        UNREADABLE
    }

    /** The count of a list that could not be read — never a measured zero. */
    static final int COUNT_UNKNOWN = -1;

    /**
     * Bounded re-poll that confirms THIS standalone-server deletion took effect, by waiting until the
     * number of applications carrying {@code appId} drops below {@code beforeCount} (absorbs the
     * provision-delegate listener race). Counting (rather than presence) makes it correct even when a
     * same-named twin server shares the id: deleting one of two twins is confirmed when the count goes
     * 2 -> 1.
     *
     * <p>An unreadable count is {@link ReadBack#UNREADABLE}, never a confirmation — #622 gave the
     * read a 30 s deadline on exactly the wedge it exists for, so "could not read" is now a likely
     * outcome and answering it with "removed" would be a claim about an unasked question.
     *
     * <p>A {@code beforeCount} of {@link #COUNT_UNKNOWN} is likewise not a baseline: a twin going
     * 2 -> 1 cannot be recognised against it, so anything other than a measured zero is
     * {@link ReadBack#UNREADABLE} rather than a false "still listed".
     */
    static ReadBack confirmApplicationRemoved(IApplicationManager appManager,
            IProject project, String appId, int beforeCount)
    {
        for (int poll = 0; poll < READ_BACK_MAX_POLLS; poll++)
        {
            int now = countAppsWithId(appManager, project, appId);
            if (now == COUNT_UNKNOWN)
            {
                return ReadBack.UNREADABLE;
            }
            if (now == 0 || (beforeCount != COUNT_UNKNOWN && now < beforeCount))
            {
                return ReadBack.CONFIRMED;
            }

            if (poll < READ_BACK_MAX_POLLS - 1)
            {
                try
                {
                    Thread.sleep(READ_BACK_POLL_DELAY_MS);
                }
                catch (InterruptedException ie)
                {
                    Thread.currentThread().interrupt();
                    return ReadBack.UNREADABLE;
                }
            }
        }
        // Every poll read a count, and it never dropped. With no baseline to compare against, a
        // non-zero count is not evidence that the deletion failed either.
        return beforeCount == COUNT_UNKNOWN ? ReadBack.UNREADABLE : ReadBack.STILL_LISTED;
    }

    /**
     * Counts the project's applications whose id equals {@code appId}. Returns {@link #COUNT_UNKNOWN}
     * if the application list could not be read.
     *
     * <p>BOUNDED (#622). An expired deadline is one more way of not being able to read, so it takes
     * the same {@link #COUNT_UNKNOWN}; the caller's poll loop stops at the first one, so at most one
     * deadline is paid.
     */
    static int countAppsWithId(IApplicationManager appManager, IProject project, String appId)
    {
        ApplicationSupport.BoundedRead<List<IApplication>> read =
            ApplicationSupport.getApplicationsBounded(appManager, project,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!read.concluded())
        {
            Log.error("delete_infobase: read-back could not be completed — " //$NON-NLS-1$
                + read.deadlineFailure(), null);
            return COUNT_UNKNOWN;
        }
        try
        {
            List<IApplication> apps = read.valueOrRethrow();
            if (apps == null)
            {
                return COUNT_UNKNOWN;
            }
            int count = 0;
            for (IApplication a : apps)
            {
                if (appId.equals(a.getId()))
                {
                    count++;
                }
            }
            return count;
        }
        catch (Exception e)
        {
            return COUNT_UNKNOWN;
        }
    }
}
