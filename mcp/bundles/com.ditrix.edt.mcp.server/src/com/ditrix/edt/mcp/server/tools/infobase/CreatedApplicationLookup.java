/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationSnapshot.readBackApplications;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationSnapshot.ReadBackAttempt;
import com.ditrix.edt.mcp.server.tools.infobase.NewApplicationIdentity.ApplicationMatcher;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonArray;

/** Polls application snapshots and distinguishes a missing binding from an inconclusive read. */
final class CreatedApplicationLookup
{
    private CreatedApplicationLookup()
    {
    }

    /** Maximum re-poll attempts for the provision-delegate listener race after associate(). */
    static final int READ_BACK_MAX_POLLS = 5;

    /** Delay between read-back re-poll attempts (ms). */
    static final long READ_BACK_POLL_DELAY_MS = 300;

    /**
     * What the post-association read-back ESTABLISHED about the binding (issue #412). The tool used to
     * collapse all three into one unconditional success that claimed the infobase was "bound to
     * project" even when its own read-back had just shown it was not.
     */
    enum BindingOutcome
    {
        /** The new application was read back: the infobase IS an application of the project. */
        BOUND,
        /**
         * The poll budget was spent and the LAST read compared every application without finding
         * this one: absence is MEASURED, not assumed. (Only the last read has to be fully
         * comparable — each read is a whole snapshot, so an earlier one that could not identify
         * something is superseded, not carried forward.)
         */
        NOT_BOUND,
        /**
         * Nothing was established: the read-back failed, or was cut short before the budget was
         * spent, or it listed an application whose identity could not be compared with the new
         * infobase. None of those is evidence of a missing application. (A positive match already
         * made is not undone by any of them — it is evidence in its own right, and wins.)
         */
        UNVERIFIED
    }

    /**
     * Outcome of the bounded application read-back: the {@code applications} echo (the LAST snapshot a
     * read actually produced — {@code null} when no read produced one), the matched new application
     * ({@code null} unless {@link BindingOutcome#BOUND}), and what that read-back established.
     */
    static final class ApplicationReadBack
    {
        final JsonArray appsArray;
        final IApplication app;
        final BindingOutcome outcome;
        /** Why nothing was established; {@code null} unless {@link BindingOutcome#UNVERIFIED}. */
        final String unverifiedReason;
        /** The matched application's id AS ECHOED; {@code null} when it had none. */
        private final String appId;

        ApplicationReadBack(JsonArray appsArray, IApplication app, String appId, BindingOutcome outcome,
                String unverifiedReason)
        {
            this.appsArray = appsArray;
            this.app = app;
            this.appId = appId;
            this.outcome = outcome;
            this.unverifiedReason = unverifiedReason;
        }

        /**
         * The matched application's id, or {@code null} when nothing matched OR the platform gave the
         * application no id. A matched application with a {@code null} id is still {@link
         * BindingOutcome#BOUND}: the binding is established by the MATCH, not by the id.
         *
         * <p>It is the id that was ECHOED in {@code applications}, captured during the same guarded
         * read — never re-read afterwards, so the result cannot report "no id" beside an echo that
         * shows one (nor fail while trying).
         */
        String appId()
        {
            return appId;
        }
    }

    /**
     * Runs the bounded read-back and classifies what it established (issue #412). The loop is the
     * original one — same budget, same early exits — but its exits are now told apart: a match is
     * {@link BindingOutcome#BOUND}, a spent budget whose LAST read compared every application
     * without a match is {@link BindingOutcome#NOT_BOUND}, and a failed or interrupted read is
     * {@link BindingOutcome#UNVERIFIED} (it did not measure the full budget, so absence is not
     * established) — with the reason carried along, because a failed read and an interrupted poll
     * are different stories.
     *
     * @param matcher identifies the JUST-created application among the project's applications
     */
    static ApplicationReadBack pollForNewApplication(IApplicationManager appManager,
            IProject project, ApplicationMatcher matcher)
    {
        // Set when SOME application could not be compared with the new infobase: the reads then
        // listed applications we could not identify, so "none of them is ours" was never established.
        boolean[] undecidable = new boolean[1];
        // The echo is the LAST snapshot a read actually produced, and stays null while there is
        // none: a failed read must not be reported as an empty list of applications — that would
        // re-encode "could not look" as "looked and found nothing", the very confusion this fixes.
        JsonArray appsArray = null;
        IApplication[] newAppHolder = new IApplication[1];
        String[] newAppIdHolder = new String[1];
        boolean readCompleted = false;
        boolean cutShort = false;
        // The DEADLINE reason, when a bounded read expired: that story is not the FAILED one. An
        // abandoned listing keeps running, and this listing initialises every application it
        // reaches - which for one with no port yet means binding sockets and PERSISTING a debug
        // port. So it cannot be reported as "nothing happened".
        String[] deadlineFailure = new String[1];

        // Short bounded re-poll: the provision-delegate listener fires asynchronously after
        // associate(), so the new application may not be visible on the first read.
        for (int poll = 0; poll < READ_BACK_MAX_POLLS; poll++) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            JsonArray attempt = new JsonArray();
            newAppHolder[0] = null;
            newAppIdHolder[0] = null;

            undecidable[0] = false;
            ReadBackAttempt attemptOutcome = readBackApplications(appManager, project, matcher,
                attempt, newAppHolder, newAppIdHolder, undecidable, deadlineFailure);
            readCompleted = attemptOutcome == ReadBackAttempt.COMPLETED;
            if (attemptOutcome == ReadBackAttempt.INTERRUPTED)
            {
                // The bounded read's WAIT was cut short (#622): the budget was not spent and
                // nothing failed, so this is the same story the sleep below tells.
                cutShort = true;
            }
            if (readCompleted || newAppHolder[0] != null)
            {
                // Keep the snapshot the answer actually came from. A listing that failed AFTER
                // identifying our application still identified it - the match is positive evidence,
                // unaffected by the later failure - and its echo must be the one reported, or the
                // result would name an application that is missing from its own evidence.
                appsArray = attempt;
            }
            if (!readCompleted)
            {
                break; // Read failed (logged) — stop re-polling; absence is NOT established.
            }
            if (newAppHolder[0] != null)
            {
                break; // Found the new application — no need to re-poll.
            }
            if (poll < READ_BACK_MAX_POLLS - 1 && !sleepBetweenPolls())
            {
                cutShort = true; // Interrupted — the budget was not spent, so absence is NOT established.
                break;
            }
        }

        return classify(appsArray, newAppHolder[0], newAppIdHolder[0], cutShort, readCompleted,
            deadlineFailure[0], undecidable[0]);
    }

    static ApplicationReadBack classify(JsonArray appsArray, IApplication application, String id,
        boolean cutShort, boolean readCompleted, String deadlineFailure, boolean undecidable)
    {
        if (application != null)
        {
            return new ApplicationReadBack(appsArray, application, id,
                BindingOutcome.BOUND, null);
        }
        if (cutShort)
        {
            // Interrupted: the reads that DID run saw no application, but the budget that absorbs the
            // listener race was not spent — and nothing failed, so there is no log entry to point at.
            // Checked BEFORE the read-failure branch: an interrupted read is also an incomplete one,
            // and pointing at a log entry nobody wrote would be the wrong story.
            return new ApplicationReadBack(appsArray, null, null, BindingOutcome.UNVERIFIED,
                "the read-back was interrupted before its budget was spent"); //$NON-NLS-1$
        }
        if (!readCompleted)
        {
            if (deadlineFailure != null)
            {
                return new ApplicationReadBack(appsArray, null, null, BindingOutcome.UNVERIFIED,
                    readBackDeadlineReason(deadlineFailure));
            }
            return new ApplicationReadBack(appsArray, null, null, BindingOutcome.UNVERIFIED,
                "the application read-back could not be completed - the failure is in the EDT " //$NON-NLS-1$
                    + "error log"); //$NON-NLS-1$
        }
        if (undecidable)
        {
            // The last read listed an application that could not be compared with the new infobase,
            // so it was never established that none of them is ours.
            return new ApplicationReadBack(appsArray, null, null, BindingOutcome.UNVERIFIED,
                "one of the project's applications could not be compared with the new infobase " //$NON-NLS-1$
                    + "(an identity could not be read)"); //$NON-NLS-1$
        }
        return new ApplicationReadBack(appsArray, null, null, BindingOutcome.NOT_BOUND, null);
    }

    /**
     * The UNVERIFIED reason for a read-back whose bounded listing expired.
     *
     * <p>Kept apart from the plain read-failure sentence for one reason: this listing is not a
     * passive read. {@code getApplications} initialises every application it reaches, and one with
     * no debug port yet gets a port ASSIGNED and PERSISTED — so an abandoned poll can still change
     * this project's applications after {@code create_infobase} has answered. Saying only "could
     * not be completed" would let the caller believe nothing happened.
     *
     * @param deadlineFailure the bounded read's own diagnosis
     * @return the reason sentence, never {@code null}
     */
    static String readBackDeadlineReason(String deadlineFailure)
    {
        return deadlineFailure + " - the listing may still be running, and EDT assigns a debug " //$NON-NLS-1$
            + "port while it lists, so the project's applications MAY STILL BE CHANGED after this " //$NON-NLS-1$
            + "answer; re-read them with get_applications"; //$NON-NLS-1$
    }

    /**
     * Sleeps {@link #READ_BACK_POLL_DELAY_MS} between read-back polls. Returns {@code false} (with
     * the thread's interrupt flag restored) if interrupted, so the caller stops re-polling — mirrors
     * the original inline {@code Thread.sleep} / interrupt handling.
     */
    static boolean sleepBetweenPolls()
    {
        try
        {
            Thread.sleep(READ_BACK_POLL_DELAY_MS);
            return true;
        }
        catch (InterruptedException ie)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
