/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.List;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.infobase.NewApplicationIdentity.ApplicationMatcher;
import com.ditrix.edt.mcp.server.tools.infobase.NewApplicationIdentity.MatchResult;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Reads and renders individual applications during the bounded lookup. */
final class CreatedApplicationSnapshot
{
    private CreatedApplicationSnapshot()
    {
    }

    /** Output key: the application update state. */
    static final String KEY_UPDATE_STATE = "updateState"; //$NON-NLS-1$

    /**
     * Builds the {@code applications} echo entry for a single application: id, name, optional type and
     * update state — the same shape as {@code get_applications}. Read-only.
     */
    static JsonObject toApplicationJson(IApplicationManager appManager, IApplication app)
    {
        JsonObject appObj = new JsonObject();
        appObj.addProperty("id", app.getId()); //$NON-NLS-1$
        appObj.addProperty("name", app.getName()); //$NON-NLS-1$
        String typeId = app.getType() != null ? app.getType().getId() : null;
        if (typeId != null)
        {
            appObj.addProperty("type", typeId); //$NON-NLS-1$
        }
        addUpdateState(appObj, appManager, app);
        return appObj;
    }

    /**
     * Adds the application's update state to {@code appObj} under {@link #KEY_UPDATE_STATE}.
     * On {@link ApplicationException} (state could not be read) the value is recorded as
     * {@code "UNKNOWN"}; a {@code null} state is omitted.
     */
    static void addUpdateState(JsonObject appObj, IApplicationManager appManager,
            IApplication app)
    {
        try
        {
            ApplicationUpdateState updateState = appManager.getUpdateState(app);
            if (updateState != null)
            {
                appObj.addProperty(KEY_UPDATE_STATE, updateState.name());
            }
        }
        catch (ApplicationException e)
        {
            appObj.addProperty(KEY_UPDATE_STATE, "UNKNOWN"); //$NON-NLS-1$
        }
    }

    /**
     * Reads the project's applications once, populating {@code appsArray} with one JSON object per
     * application THAT COULD BE READ (same shape as {@code get_applications}; an application that
     * cannot be rendered is left out of the echo and makes the read undecidable) and storing the first
     * application the {@code matcher} accepts in {@code newAppHolder[0]}, with its echoed id in
     * {@code newAppIdHolder[0]} (both left {@code null} when not yet visible). Read-only.
     *
     * @return {@link ReadBackAttempt#COMPLETED} if the read produced a snapshot to inspect (whether
     *         or not the new application was in it); {@link ReadBackAttempt#FAILED} if reading the
     *         applications failed or produced no snapshot at all (already logged);
     *         {@link ReadBackAttempt#INTERRUPTED} if the WAIT was interrupted, which failed nothing.
     *         The caller stops re-polling on anything but COMPLETED and reports UNVERIFIED.
     */
    static ReadBackAttempt readBackApplications(IApplicationManager appManager, IProject project, // NOSONAR parameter list is the existing out-holder shape; a parameter object would rename it, not shorten it
            ApplicationMatcher matcher, JsonArray appsArray, IApplication[] newAppHolder,
            String[] newAppIdHolder, boolean[] undecidable, String[] deadlineFailure)
    {
        // Bounded (#622). An expired deadline is one more read that established nothing, so it takes
        // the existing "read failed" path — logged, then reported as UNVERIFIED, never as a MEASURED
        // absence. The re-poll stops on anything but COMPLETED, so at most one deadline is paid.
        // The reason is carried out because THIS listing is the one that mutates: it initialises
        // every application it reaches, and an application with no port yet gets one assigned by a
        // scan that binds sockets and then flushes the preference store. An abandoned poll can do
        // all of that after create_infobase has already answered UNVERIFIED.
        ApplicationSupport.BoundedRead<List<IApplication>> read =
            ApplicationSupport.getApplicationsBounded(appManager, project,
                ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (!read.concluded())
        {
            if (read.interrupted())
            {
                // The caller's own wait was cut short; nothing failed, so nothing is logged.
                return ReadBackAttempt.INTERRUPTED;
            }
            Log.error("create_infobase: application read-back did not conclude — " //$NON-NLS-1$
                + read.deadlineFailure(), null);
            deadlineFailure[0] = read.deadlineFailure();
            return ReadBackAttempt.FAILED;
        }
        try
        {
            List<IApplication> applications = read.valueOrRethrow();
            if (applications == null)
            {
                // No snapshot at all is not the same as an empty one: it establishes nothing, so it
                // must not be counted as a read that MEASURED the application to be absent.
                Log.error("create_infobase: application read-back returned no list", null); //$NON-NLS-1$
                return ReadBackAttempt.FAILED;
            }
            for (IApplication app : applications)
            {
                if (!readOneApplication(appManager, app, matcher, appsArray, newAppHolder,
                    newAppIdHolder))
                {
                    undecidable[0] = true;
                }
            }
            return ReadBackAttempt.COMPLETED;
        }
        catch (Exception e)
        {
            // Failing to obtain the snapshot AT ALL (the manager's own ApplicationException, or any
            // other failure of the listing itself) means this read established nothing. Logged, then
            // reported as UNVERIFIED rather than escaping as an internal tool failure or passing for
            // a completed read. A single unreadable application does NOT come through here - it is
            // confined by readOneApplication, which keeps the rest of the snapshot.
            Log.error("create_infobase: error reading back applications", e); //$NON-NLS-1$
            return ReadBackAttempt.FAILED;
        }
    }

    /**
     * How ONE application read-back attempt ended. {@link #FAILED} and {@link #INTERRUPTED} both
     * stop the re-poll, but only FAILED has an EDT log entry behind it — an interrupted WAIT is
     * the caller's own doing and failed nothing, so the two must not share a message.
     */
    enum ReadBackAttempt
    {
        /** The read produced a snapshot to inspect. */
        COMPLETED,
        /** The read failed or produced no snapshot at all; already logged. */
        FAILED,
        /** The caller's wait was interrupted before the read concluded; nothing failed. */
        INTERRUPTED
    }

    /**
     * Reads EVERYTHING about ONE application — its echo entry and its identity — in a single guarded
     * place, so that an application which cannot be read costs exactly that application: it is
     * reported as undecidable and the read moves on to the rest of the snapshot. This is the whole
     * mechanism behind the rule on {@link MatchResult#NO_MATCH}: there is no second place where a
     * failed read of an application could be mistaken for a decided one, and no path on which such a
     * failure escapes as an internal tool error. The failure is logged, so a real defect stays
     * visible instead of being swallowed.
     *
     * @return {@code false} when this application could not be read or could not be compared, so the
     *         caller marks the read undecidable — which decides the outcome only when no match was
     *         established
     */
    static boolean readOneApplication(IApplicationManager appManager, IApplication app,
            ApplicationMatcher matcher, JsonArray appsArray, IApplication[] newAppHolder,
            String[] newAppIdHolder)
    {
        try
        {
            JsonObject rendered = toApplicationJson(appManager, app);
            appsArray.add(rendered);
            if (newAppHolder[0] != null)
            {
                return true; // Already found; the rest is echo only, and decides nothing.
            }
            // Identify the newly created application (by infobase reference for a file infobase,
            // by type + name for a standalone server).
            MatchResult match = matcher.match(app);
            if (match == MatchResult.MATCH)
            {
                newAppHolder[0] = app;
                newAppIdHolder[0] = renderedId(rendered);
            }
            return match != MatchResult.UNDECIDABLE;
        }
        catch (Exception e)
        {
            Log.error("create_infobase: could not read one of the project's applications " //$NON-NLS-1$
                + "while looking for the new infobase", e); //$NON-NLS-1$
            return false;
        }
    }

    /**
     * The id from an application's ALREADY-RENDERED echo entry ({@code null} when it has none), so the
     * reported {@code applicationId} and the {@code applications} echo can never disagree.
     */
    static String renderedId(JsonObject rendered)
    {
        return rendered.has("id") && !rendered.get("id").isJsonNull() //$NON-NLS-1$ //$NON-NLS-2$
            ? rendered.get("id").getAsString() //$NON-NLS-1$
            : null;
    }
}
