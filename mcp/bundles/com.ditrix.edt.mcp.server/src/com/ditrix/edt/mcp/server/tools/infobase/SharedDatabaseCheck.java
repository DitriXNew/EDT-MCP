/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDirectory.applicationDbDirOrThrow;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Checks for another application using the same directory within the shared deadline. */
final class SharedDatabaseCheck
{
    private SharedDatabaseCheck()
    {
    }

    /**
     * Bound on the WHOLE shared-infobase enumeration (#622), not on one project's listing.
     *
     * <p>One bound, two different reasons it is the right shape. On a WEDGED EDT the per-project
     * reads all queue behind the same platform monitor, so a per-project deadline would multiply
     * by the workspace size for no extra information. On a healthy but large workspace they do not
     * queue — they SUM — and a single bound is then the only thing that keeps a big workspace from
     * running past it. Twice {@link ApplicationSupport#LOOKUP_TIMEOUT_MS} because it is one wait
     * covering many reads, and expiry keeps the database files rather than deleting them.
     */
    static final long SHARED_INFOBASE_CHECK_TIMEOUT_MS = 2 * ApplicationSupport.LOOKUP_TIMEOUT_MS;

    /**
     * The same on-disk database can be used by SEVERAL projects at once — as a FILE infobase OR as a
     * standalone (wst) server's served database. Returns {@link SharedDatabase#SHARED} when ANY
     * project OTHER than {@code currentProject} still has an application backed by the SAME on-disk
     * directory ({@code dbDir}) — in which case wiping the files would break those projects, so the
     * caller keeps the data.
     * <p>
     * A failure to enumerate is {@link SharedDatabase#UNKNOWN}, which keeps the files exactly as
     * SHARED does. The two are separated only so that the result never STATES co-ownership it did
     * not measure: "another project uses this database" and "we could not find out" lead a reader
     * to completely different next steps.
     * <p>
     * CLOSED projects are intentionally NOT skipped: {@code IApplicationManager.getApplications} resolves
     * a project's infobases/servers from WORKSPACE-level stores (the infobase association manager and the
     * standalone-server registry), NOT from the project's open resources (bytecode-verified on 2025.2), so
     * a closed project that still references the same database is visible here and must be honoured.
     * <p>
     * BOUNDED (#622) as ONE wait around the WHOLE enumeration, not per project. On a WEDGED EDT the
     * per-project reads queue behind the same platform monitor, so one bound covers them all; on a
     * healthy but large workspace they do not queue, they SUM, so the bound is also what stops a
     * big workspace from running past it. Either way it is re-run per CALL, so a preview and its
     * confirm can reach different answers — which is why an UNKNOWN preview says so.
     */
    static SharedDatabase isSharedWithOtherApplications(IApplicationManager appManager,
            IProject currentProject, IApplication targetApp, Path dbDir)
    {
        if (appManager == null || dbDir == null)
        {
            return SharedDatabase.NOT_SHARED;
        }
        Path target = dbDir.toAbsolutePath().normalize();
        return sharedCheckBounded(SHARED_INFOBASE_CHECK_TIMEOUT_MS,
            () -> enumerateSharedWithOtherApplications(appManager, currentProject, targetApp, target, dbDir));
    }

    /**
     * Runs one shared-infobase enumeration under a deadline and maps it onto the three states.
     *
     * <p>Split out so the mapping — and above all the UNKNOWN arm — can be driven without a
     * workspace: it is the arm that decides whether a DESTRUCTIVE tool states co-ownership it never
     * measured.
     *
     * @param timeoutMs the bound on the whole enumeration
     * @param enumeration answers what the OTHER projects establish about the same on-disk database
     * @return what the check established, never {@code null}
     */
    static SharedDatabase sharedCheckBounded(long timeoutMs,
        ApplicationSupport.IApplicationRead<SharedDatabase> enumeration)
    {
        ApplicationSupport.BoundedRead<SharedDatabase> read = ApplicationSupport.readBounded(
            "Check shared infobases", //$NON-NLS-1$
            "the shared-infobase check across the workspace's projects", //$NON-NLS-1$
            timeoutMs, enumeration);
        if (!read.concluded())
        {
            Log.error("delete_infobase: shared-infobase check did not conclude — keeping " //$NON-NLS-1$
                + "the files without establishing co-ownership: " + read.deadlineFailure(), null); //$NON-NLS-1$
            return SharedDatabase.UNKNOWN;
        }
        if (read.failure() != null)
        {
            // A raised enumeration answered nothing either: keep the files, claim no co-owner.
            Log.error("delete_infobase: shared-infobase check failed — keeping the files " //$NON-NLS-1$
                + "without establishing co-ownership", read.failure()); //$NON-NLS-1$
            return SharedDatabase.UNKNOWN;
        }
        SharedDatabase answer = read.valueOrRethrow();
        return answer != null ? answer : SharedDatabase.UNKNOWN;
    }

    /**
     * Folds per-project (or per-application) answers into one, in order and lazily: a measured
     * co-owner wins at once; otherwise any one that could not be read leaves the whole answer
     * UNKNOWN. An unreadable one must not stop the scan, since a later one may establish SHARED.
     *
     * @param perProject one answer per OTHER project or application, each computed only when reached
     * @return the combined answer, never {@code null}
     */
    static SharedDatabase combineProjectAnswers(Iterable<Supplier<SharedDatabase>> perProject)
    {
        boolean unanswered = false;
        for (Supplier<SharedDatabase> answer : perProject)
        {
            SharedDatabase one = answer.get();
            if (one == SharedDatabase.SHARED)
            {
                return SharedDatabase.SHARED;
            }
            unanswered |= one != SharedDatabase.NOT_SHARED;
        }
        return unanswered ? SharedDatabase.UNKNOWN : SharedDatabase.NOT_SHARED;
    }

    /**
     * What the shared-infobase check established about the on-disk database.
     *
     * <p>Three states, because {@link #SHARED} and {@link #UNKNOWN} keep the files for OPPOSITE
     * reasons: one is a measured co-owner, the other is a question that was never answered. A
     * destructive tool that reports the second as the first claims an outcome nobody measured.
     */
    enum SharedDatabase
    {
        /** Another workspace project was found using the same on-disk database. */
        SHARED,
        /** The enumeration ran and found no other project using it. */
        NOT_SHARED,
        /** The enumeration did not conclude (deadline or platform failure) — nothing established. */
        UNKNOWN;

        /** @return whether this state means the database files must be kept */
        boolean keepsFiles()
        {
            return this != NOT_SHARED;
        }
    }

    /**
     * The enumeration {@link #isSharedWithOtherApplications} runs under one deadline. The current
     * project is scanned too: only the application being deleted is left out, not its siblings.
     */
    static SharedDatabase enumerateSharedWithOtherApplications(IApplicationManager appManager,
            IProject currentProject, IApplication targetApp, Path target, Path dbDir)
    {
        try
        {
            List<Supplier<SharedDatabase>> answers = new ArrayList<>();
            for (IProject other : ProjectContext.allProjects())
            {
                if (other != null)
                {
                    IApplication excluded = other.equals(currentProject) ? targetApp : null;
                    answers.add(() -> projectShares(appManager, other, excluded, target, dbDir));
                }
            }
            return combineProjectAnswers(answers);
        }
        catch (Exception e)
        {
            // Enumeration itself failed: nothing established, so the files stay without a co-owner claim.
            Log.error("delete_infobase: shared-infobase check failed — keeping the files " //$NON-NLS-1$
                + "without establishing co-ownership", e); //$NON-NLS-1$
            return SharedDatabase.UNKNOWN;
        }
    }

    /**
     * What one project establishes: it serves {@code target}, it does not, or it cannot be read.
     * ONE application equal to the deletion target {@code excludedApp} is skipped (see
     * {@link #withoutOneEqual}). A null list is unread, not empty. A failure anywhere in judging
     * this project is ITS answer.
     */
    static SharedDatabase projectShares(IApplicationManager appManager, IProject other,
            IApplication excludedApp, Path target, Path dbDir)
    {
        try
        {
            List<IApplication> apps = appManager.getApplications(other);
            if (apps == null)
            {
                Log.error("delete_infobase: project '" + other.getName() //$NON-NLS-1$
                    + "' returned no application list — it may share '" + dbDir + "'", null); //$NON-NLS-1$ //$NON-NLS-2$
                return SharedDatabase.UNKNOWN;
            }
            return applicationsServeDir(withoutOneEqual(apps, excludedApp), target, other, dbDir);
        }
        catch (Exception e)
        {
            Log.error("delete_infobase: could not check the applications of project '" //$NON-NLS-1$
                + other.getName() + "' for a shared infobase", e); //$NON-NLS-1$
            return SharedDatabase.UNKNOWN;
        }
    }

    /**
     * {@code items} without the FIRST element equal to {@code excluded}, every later equal one kept.
     * EDT's application equality is by value - server + module, or the infobase reference without
     * the name - so a same-named twin never matches, while a second association of the same
     * infobase does and must still be judged. A target absent from the snapshot removes nothing.
     *
     * @param items the snapshot to filter
     * @param excluded the element to drop once, or {@code null} for none
     * @return a new list
     */
    static <T> List<T> withoutOneEqual(List<T> items, Object excluded)
    {
        List<T> kept = new ArrayList<>();
        boolean skipped = excluded == null;
        for (T item : items)
        {
            if (!skipped && excluded.equals(item))
            {
                skipped = true;
                continue;
            }
            kept.add(item);
        }
        return kept;
    }

    /**
     * What the applications of {@code other} establish about the on-disk database {@code target}
     * (absolute, normalized) — the per-project arm of {@link #isSharedWithOtherApplications}. Covers
     * EVERY co-owner kind: a FILE infobase OR a standalone (wst) server serving the same database.
     *
     * <p>An application whose path cannot be READ is UNKNOWN, not "serves something else": it may
     * be the very co-owner. The scan still goes on, so a later readable match wins as SHARED.
     * {@code other} / {@code dbDir} are used only for the log lines.
     */
    static SharedDatabase applicationsServeDir(List<IApplication> apps, Path target, IProject other,
            Path dbDir)
    {
        List<Supplier<SharedDatabase>> answers = new ArrayList<>();
        for (IApplication app : apps)
        {
            answers.add(() -> applicationServesDir(app, target, other, dbDir));
        }
        return combineProjectAnswers(answers);
    }

    static SharedDatabase applicationServesDir(IApplication app, Path target, IProject other,
            Path dbDir)
    {
        Path otherDir;
        try
        {
            otherDir = applicationDbDirOrThrow(app);
        }
        catch (Exception | LinkageError e)
        {
            Log.error("delete_infobase: could not read the database path of an application of " //$NON-NLS-1$
                + "project '" + other.getName() + "' — it may share '" + dbDir + "'", e); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return SharedDatabase.UNKNOWN;
        }
        if (otherDir != null && target.equals(otherDir.toAbsolutePath().normalize()))
        {
            Log.info("delete_infobase: database '" + dbDir //$NON-NLS-1$
                + "' is also used by project '" + other.getName() //$NON-NLS-1$
                + "' — keeping the files on disk"); //$NON-NLS-1$
            return SharedDatabase.SHARED;
        }
        return SharedDatabase.NOT_SHARED;
    }
}
