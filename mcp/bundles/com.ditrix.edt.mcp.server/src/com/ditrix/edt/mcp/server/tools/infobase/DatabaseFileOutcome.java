/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_DELETE_FAILED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_NOT_REQUESTED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_NO_DIRECTORY;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_SHARED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEPT_UNKNOWN;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DATABASE_FILES_DELETED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_DATABASE_FILES_KEPT;

import java.nio.file.Path;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.utils.AllowedRoots;

/** Describes the disposition of database files independently of the registration. */
final class DatabaseFileOutcome
{
    private static final String THE_DATABASE_FILES = " The database files"; //$NON-NLS-1$

    private DatabaseFileOutcome()
    {
    }

    /** {@code " at '<root>/<path>'"} for a directory inside an Allowed root; nothing for any other host folder. */
    static String at(Path dbDir)
    {
        String shown = AllowedRoots.display(dbDir);
        return shown == null ? "" : " at '" + shown + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The on-disk database-files outcome cluster shared by the success result-builders and
     * {@link #databaseResultNote}: whether deletion was requested, the resolved directory (may be
     * {@code null}), whether it was actually deleted and whether it was kept because shared. A
     * parameter-object that keeps the builders below the 7-parameter bar; carries no behaviour.
     */
    static final class DbFileOutcome
    {
        final boolean deleteDatabaseFiles;
        final Path dbDir;
        final boolean dbFilesDeleted;
        final SharedDatabase dbShared;

        DbFileOutcome(boolean deleteDatabaseFiles, Path dbDir, boolean dbFilesDeleted,
                SharedDatabase dbShared)
        {
            this.deleteDatabaseFiles = deleteDatabaseFiles;
            this.dbDir = dbDir;
            this.dbFilesDeleted = dbFilesDeleted;
            this.dbShared = dbShared;
        }
    }

    /**
     * The reason the database files are kept that is already known BEFORE any deletion is
     * attempted — the only reasons a preview can report.
     *
     * <p>Ordered exactly like {@link #databasePreviewNote}, so the declared value and the prose
     * cannot drift apart. {@link SharedDatabase#SHARED} and {@link SharedDatabase#UNKNOWN} keep the
     * files for OPPOSITE reasons and get their own values.
     *
     * @param deleteDatabaseFiles whether the caller asked for the files to be deleted
     * @param dbDir the resolved on-disk database directory, or {@code null}
     * @param shared what the shared-infobase check established
     * @return the keep reason, or {@code null} when the files are (or would be) deleted
     */
    static String prospectiveDatabaseFilesKept(boolean deleteDatabaseFiles, Path dbDir,
            SharedDatabase shared)
    {
        if (!deleteDatabaseFiles)
        {
            return KEPT_NOT_REQUESTED;
        }
        if (dbDir == null)
        {
            return KEPT_NO_DIRECTORY;
        }
        if (shared == SharedDatabase.SHARED)
        {
            return KEPT_SHARED;
        }
        if (shared == SharedDatabase.UNKNOWN)
        {
            return KEPT_UNKNOWN;
        }
        return null;
    }

    /**
     * The reason the database files were kept after the deletion step ran.
     *
     * @param db the on-disk outcome cluster
     * @return the keep reason, or {@code null} exactly when the files were deleted
     */
    static String databaseFilesKept(DbFileOutcome db)
    {
        if (db.dbFilesDeleted)
        {
            return null;
        }
        String prospective =
            prospectiveDatabaseFilesKept(db.deleteDatabaseFiles, db.dbDir, db.dbShared);
        return prospective != null ? prospective : KEPT_DELETE_FAILED;
    }

    /**
     * Writes the on-disk outcome into a result: whether the files went, and — whenever they did
     * not — the DECLARED reason. Both keys are written HERE, so a payload cannot report
     * {@code databaseFilesDeleted=false} without naming why.
     *
     * @param result the payload being built
     * @param db the on-disk outcome cluster
     * @return the same {@code result}, for chaining
     */
    static ToolResult applyDatabaseFilesOutcome(ToolResult result, DbFileOutcome db)
    {
        result.put(KEY_DATABASE_FILES_DELETED, db.dbFilesDeleted);
        String kept = databaseFilesKept(db);
        if (kept != null)
        {
            result.put(KEY_DATABASE_FILES_KEPT, kept);
        }
        return result;
    }

    /**
     * Writes a preview's prospective keep reason. A preview makes no change, so it carries the
     * reason WITHOUT {@code databaseFilesDeleted}; an absent key means the files would go.
     *
     * @param result the payload being built
     * @param deleteDatabaseFiles whether the caller asked for the files to be deleted
     * @param dbDir the resolved on-disk database directory, or {@code null}
     * @param shared what the shared-infobase check established
     * @return the same {@code result}, for chaining
     */
    static ToolResult applyProspectiveDatabaseFilesKept(ToolResult result,
            boolean deleteDatabaseFiles, Path dbDir, SharedDatabase shared)
    {
        String kept = prospectiveDatabaseFilesKept(deleteDatabaseFiles, dbDir, shared);
        if (kept != null)
        {
            result.put(KEY_DATABASE_FILES_KEPT, kept);
        }
        return result;
    }

    /**
     * Preview-message fragment describing what deleteDatabaseFiles will (or will not) do to disk.
     * Its branches are ordered exactly like
     * {@link #prospectiveDatabaseFilesKept(boolean, Path, SharedDatabase)}, which declares the same
     * answer as a machine-readable value — keep the two in step.
     */
    static String databasePreviewNote(boolean deleteDatabaseFiles, Path dbDir,
            SharedDatabase shared)
    {
        if (!deleteDatabaseFiles)
        {
            return " (the database files on disk are KEPT)"; //$NON-NLS-1$
        }
        if (dbDir == null)
        {
            return " (deleteDatabaseFiles was requested but no database directory could be resolved)"; //$NON-NLS-1$
        }
        if (shared == SharedDatabase.SHARED)
        {
            return " (the database files would be KEPT — this infobase is still used by other projects)"; //$NON-NLS-1$
        }
        if (shared == SharedDatabase.UNKNOWN)
        {
            // Two facts the caller needs and one guess it must not be given: the files would be
            // kept, WHY they would be kept is unproven, and the confirm call runs this check AGAIN
            // — so a preview built on an unconcluded check does not bind the deletion.
            return " (the database files would be KEPT, but NOT because co-ownership was " //$NON-NLS-1$
                + "established: the shared-infobase check did not complete, so whether another " //$NON-NLS-1$
                + "project uses this database is UNKNOWN. confirm=true re-runs that check, and if " //$NON-NLS-1$
                + "it concludes then, the files may be DELETED after all — see the EDT log)"; //$NON-NLS-1$
        }
        return " AND DELETE its database files" + at(dbDir) + " from disk (IRREVERSIBLE)"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Result-message fragment describing the actual outcome of the database-files deletion. */
    static String databaseResultNote(DbFileOutcome db)
    {
        if (!db.deleteDatabaseFiles)
        {
            return " The database files on disk were kept (pass deleteDatabaseFiles=true to remove them)."; //$NON-NLS-1$
        }
        if (db.dbDir == null)
        {
            return " No database directory could be resolved, so nothing was deleted from disk."; //$NON-NLS-1$
        }
        if (db.dbShared == SharedDatabase.SHARED)
        {
            return " The database files were KEPT: this infobase is still used by other project(s) in " //$NON-NLS-1$
                + "the workspace; deleting them would break those projects."; //$NON-NLS-1$
        }
        if (db.dbShared == SharedDatabase.UNKNOWN)
        {
            // The claim this branch exists to avoid making: co-ownership as a MEASURED fact. The
            // files are kept for the same conservative reason either way, but the reader acts very
            // differently on "another project uses it" than on "we could not find out".
            return THE_DATABASE_FILES + at(db.dbDir)
                + " were KEPT because the shared-infobase check could not be completed (see the " //$NON-NLS-1$
                + "EDT log) — NOT because another project was found using them. Whether this " //$NON-NLS-1$
                + "database is shared is UNKNOWN; re-run delete_infobase once EDT is responsive, " //$NON-NLS-1$
                + "or remove the directory manually after checking it yourself."; //$NON-NLS-1$
        }
        return db.dbFilesDeleted
            ? THE_DATABASE_FILES + at(db.dbDir) + " were deleted from disk." //$NON-NLS-1$
            : THE_DATABASE_FILES + at(db.dbDir)
                + " were NOT deleted (locked, already absent, or not a recognised infobase directory " //$NON-NLS-1$
                + "without a 1Cv8.1CD) — check/remove the directory manually."; //$NON-NLS-1$
    }
}
