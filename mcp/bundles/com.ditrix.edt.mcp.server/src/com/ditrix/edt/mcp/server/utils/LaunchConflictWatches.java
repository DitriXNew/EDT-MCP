/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer.ConflictWatch;

/** Attribution of conflicts to overlapping launches. */
public final class LaunchConflictWatches
{
    private LaunchConflictWatches() { }

    /**
     * Records an auto-answered "Find free port" into every open window, so the caller can report
     * that its operation succeeded ONLY because EDT re-addressed the server. Distinct from
     * {@link #notePortConflict}: nothing failed here, but the stand changed.
     */
    static void notePortReassign(String detail)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            for (ConflictWatch watch : portConflictTargets(detail))
            {
                watch.recordPortOutcome(detail, null, true);
            }
        }
    }

    /**
     * Whether NO open window could resolve a server name at all — the older-EDT / everything-failed
     * case, where the infobase matcher is the only evidence anyone has and refusing it would blind
     * every window at once.
     *
     * @return {@code true} when no window carries a server name
     */
    private static boolean noWindowNamedAServer()
    {
        for (ConflictWatch watch : LaunchUpdateDialogAutoConfirmer.CONFLICT_WATCHES)
        {
            if (watch.serverName != null)
            {
                return false;
            }
        }
        return true;
    }

    private static List<ConflictWatch> portConflictTargets(String detail)
    {
        // Each window is judged by the BEST evidence it has, and only a window that demonstrably
        // names a DIFFERENT server is excluded. Judging them together — "did anyone match by
        // server?" — silenced two windows that had every right to hear the event: one covering the
        // same server whose own lookup happened to fail, and one that could name nothing at all.
        List<ConflictWatch> targets = new ArrayList<>();
        for (ConflictWatch watch : LaunchUpdateDialogAutoConfirmer.CONFLICT_WATCHES)
        {
            if (matchesWindow(watch, detail))
            {
                targets.add(watch);
            }
        }
        return fallbackPortTargets(detail, targets);
    }

    private static boolean matchesWindow(ConflictWatch watch, String detail)
    {
        if (watch.serverName != null)
        {
            return LaunchPortIdentity.namesThisServerExactly(detail, watch.serverName);
        }
        if (watch.infobaseName == null)
        {
            return true;
        }
        // No server name resolved, so the infobase is all it has - and by itself that is
        // the very test this change removed: "…for My Base" ends with " Base" too.
        //
        // It is therefore trusted ONLY when nobody could name a server at all (an older
        // EDT, or a lookup that fails for everyone): then this matcher is the only
        // evidence in the room, and refusing it would blind every window at once. When
        // some other window DID resolve a name, this one stays silent — it cannot prove
        // the dialog is its own, and recording a foreign conflict would make a call that
        // succeeded report someone else's failure. Losing detail is the lesser harm: the
        // launch that really failed still fails, just with less explanation.
        return noWindowNamedAServer() && detail != null && LaunchPortIdentity.namesThisServer(detail, watch.infobaseName);
    }

    private static List<ConflictWatch> fallbackPortTargets(String detail, List<ConflictWatch> targets)
    {
        if (!targets.isEmpty())
        {
            return targets;
        }
        // Every window named itself and none matched: only an unreadable dialog (or one quoting no
        // server at all) is still unattributable, and then everyone hears it rather than nobody.
        String dialogText = detail == null ? "" : detail; //$NON-NLS-1$
        return LaunchPortIdentity.quotedSegments(dialogText).isEmpty()
            ? new ArrayList<>(LaunchUpdateDialogAutoConfirmer.CONFLICT_WATCHES) : new ArrayList<>();
    }

    /**
     * Records an auto-cancelled port conflict into the windows it belongs to, with WHY it was
     * cancelled — the caller turns that into advice, and "retry with reassign" is wrong advice for
     * a call that already asked for reassign and hit an unreadable button bar.
     */
    static void notePortConflict(String detail, String reason)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            for (ConflictWatch watch : portConflictTargets(detail))
            {
                watch.recordPortOutcome(detail, reason, false);
            }
        }
    }

    /**
     * Opens a window that records the conflict modals CANCELLED while a single update runs.
     * Pair it with {@link ConflictWatch#close()} (try-with-resources) around the update AND the
     * check that consumes it.
     *
     * <p>{@code infobaseName} is the infobase the caller is updating: a cancelled dialog
     * attributed to that infobase lands in this window. A caller that could not resolve a name
     * passes {@code null} and receives the cancels that could not be attributed either.
     *
     * <p>Windows are keyed by INFOBASE, not by call: two updates of the SAME infobase running at
     * once both see the cancel. That is the honest reading - the divergence neither of them
     * resolved affects both - but it does mean the window is not a per-call token.
     *
     * @param infobaseName the infobase being updated (may be {@code null})
     * @return the open window, never {@code null}
     */
    public static ConflictWatch beginConflictWatch(String infobaseName)
    {
        return beginConflictWatch(infobaseName, null);
    }

    /**
     * Opens a window that also knows the standalone server it covers.
     *
     * <p>The server name is what routes a port-conflict event correctly: EDT titles the server
     * after the infobase, so recognising the dialog by the infobase alone records a CONCURRENT
     * launch of a same-suffixed server into this window - and the operation then reports a
     * failure that belongs to someone else (#437).
     *
     * @param infobaseName the infobase being worked on (may be {@code null})
     * @param serverName the WST server name this call may start (may be {@code null})
     * @return the open window, never {@code null}
     */
    public static ConflictWatch beginConflictWatch(String infobaseName, String serverName)
    {
        return beginConflictWatch(infobaseName, serverName, false);
    }

    /**
     * Opens a window that also knows whether the caller's attribution lookup CONCLUDED.
     *
     * <p>A {@code null} {@code infobaseName} has two very different causes, and the window is the
     * only place that can still tell them apart: the application genuinely names no infobase, or
     * the bounded lookup for that name expired (#622). Both degrade the arm to {@code cancel};
     * only the second is worth retrying, so a window told the lookup was inconclusive reports
     * {@link LaunchUpdateDialogAutoConfirmer#CANCEL_REASON_ATTRIBUTION_UNAVAILABLE} in place of
     * {@link LaunchUpdateDialogAutoConfirmer#CANCEL_REASON_NOT_ATTRIBUTED}.
     *
     * @param infobaseName the infobase being worked on (may be {@code null})
     * @param serverName the WST server name this call may start (may be {@code null})
     * @param attributionInconclusive {@code true} when the names above are {@code null} because
     *     the read did not conclude, rather than because there are none
     * @return the open window, never {@code null}
     */
    public static ConflictWatch beginConflictWatch(String infobaseName, String serverName,
        boolean attributionInconclusive)
    {
        ConflictWatch watch = new ConflictWatch(LaunchConflictPolicy.trimToNull(infobaseName), LaunchConflictPolicy.trimToNull(serverName),
            attributionInconclusive);
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            LaunchUpdateDialogAutoConfirmer.CONFLICT_WATCHES.add(watch);
        }
        return watch;
    }

    /**
     * Records a cancelled conflict dialog into the open windows it belongs to: the ones naming
     * {@code attributedName}, or — when the cancel itself could not be attributed — the ones that
     * could not name an infobase either.
     */
    static void noteCancel(String attributedName, String reason)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            for (ConflictWatch watch : LaunchUpdateDialogAutoConfirmer.CONFLICT_WATCHES)
            {
                // A cancel lands in a window only when it is demonstrably about that window's
                // infobase, or when NEITHER could be named (then the two are as related as anything
                // here can be). It is deliberately NOT handed to "the only open window": callers
                // treat a cancel in their window as a failure, so guessing an owner would fail a
                // call whose own update actually applied.
                boolean mine = attributedName == null
                    ? watch.infobaseName == null
                    : attributedName.equals(watch.infobaseName);
                if (mine)
                {
                    watch.record(reason);
                }
            }
        }
    }
}
