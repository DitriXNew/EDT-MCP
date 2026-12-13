/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionTarget.INFOBASE_APP_TYPE;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;

import com._1c.g5.v8.dt.common.FileUtil;
import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

/** Resolves application directories and performs best-effort cleanup when authorized. */
final class InfobaseDirectory
{
    private InfobaseDirectory()
    {
    }

    static boolean deleteIfUnshared(boolean deleteDatabaseFiles, Path dbDir, SharedDatabase dbShared)
    {
        return deleteDatabaseFiles && dbDir != null && !dbShared.keepsFiles()
            && deleteDatabaseDirBestEffort(dbDir);
    }

    /**
     * An application's on-disk database directory for the shared-files guard: a FILE infobase via
     * its connection string, OR a standalone (wst) server via its served-database path. Answers
     * {@code null} only for a kind with no local directory; a read that fails RAISES.
     */
    static Path applicationDbDirOrThrow(IApplication app) throws ReflectiveOperationException
    {
        // Once the kind is known, missing data is UNREADABLE, never "no local directory": only a
        // server connection string or an RDBMS database really has none.
        if (app instanceof IInfobaseApplication)
        {
            return databaseDirectory(app);
        }
        return otherApplicationDirectory(app);
    }

    static Path otherApplicationDirectory(IApplication app) throws ReflectiveOperationException
    {
        String typeId = (app != null && app.getType() != null) ? app.getType().getId() : null;
        if (INFOBASE_APP_TYPE.equals(typeId))
        {
            throw new IllegalStateException("an infobase-type application exposes no infobase"); //$NON-NLS-1$
        }
        if (StandaloneServerSupport.WST_SERVER_APP_TYPE.equals(typeId))
        {
            return StandaloneServerSupport.servedDatabaseDirOrThrow(app);
        }
        return null;
    }

    static Path databaseDirectory(IApplication app) throws ReflectiveOperationException
    {
        InfobaseReference ref = ((IInfobaseApplication)app).getInfobase();
        IConnectionString cs = ref != null ? ref.getConnectionString() : null;
        if (cs == null)
        {
            throw new IllegalStateException("the infobase connection string is unreadable"); //$NON-NLS-1$
        }
        if (!(cs instanceof FileConnectionString))
        {
            return null;
        }
        String path = ((FileConnectionString)cs).getFile();
        if (path == null || path.isBlank())
        {
            throw new IllegalStateException("the file connection names no directory"); //$NON-NLS-1$
        }
        return Paths.get(path.trim());
    }

    /**
     * Best-effort recursive delete of an infobase database directory via EDT's
     * {@code FileUtil.deleteRecursivelyWithRetries} (3 attempts, 500 ms apart; the same primitive the
     * standalone-server delete uses). Non-fatal: a locked/undeletable directory is logged and the call
     * returns {@code false} (the registration is already removed; the message tells the user to delete
     * the directory manually). Returns {@code true} only when the directory is gone afterwards.
     * The tool returns a success response, so no {@code Failed tools/call} WARNING exists; this
     * diagnostic is the single triage entry and therefore uses WARNING rather than INFO/Refusals.
     * Only environmental {@link IOException} failures are demoted; an unexpected
     * {@link RuntimeException} keeps ERROR with its stack.
     */
    static boolean deleteDatabaseDirBestEffort(Path dir)
    {
        if (dir == null)
        {
            return false;
        }
        // Resolve to an ABSOLUTE path first: getParent()==null is a filesystem-root test ONLY for an
        // absolute path — a single-segment RELATIVE path ("MyInfobase") or "." also has no parent and
        // would otherwise be wrongly refused as if it were a drive root.
        dir = dir.toAbsolutePath().normalize();
        // SAFETY: the directory is user-supplied (create_infobase's infobaseFile) and mode='register'
        // accepts ANY folder that merely contains a 1Cv8.1CD — so a recursive delete could wipe unrelated
        // sibling files or a drive root. Refuse a filesystem root, and only delete a directory that
        // actually looks like a 1C file infobase (carries a 1Cv8.1CD).
        if (dir.getNameCount() == 0 || dir.getParent() == null)
        {
            Log.warning("delete_infobase: refusing to delete the filesystem root '" + dir //$NON-NLS-1$
                + "'"); //$NON-NLS-1$
            return false;
        }
        if (!dir.resolve("1Cv8.1CD").toFile().exists()) //$NON-NLS-1$
        {
            Log.warning("delete_infobase: '" + dir + "' is not a 1C infobase directory " //$NON-NLS-1$ //$NON-NLS-2$
                + "(no 1Cv8.1CD) — NOT deleting it"); //$NON-NLS-1$
            return false;
        }
        try
        {
            FileUtil.deleteRecursivelyWithRetries(dir);
            return !dir.toFile().exists();
        }
        catch (IOException e)
        {
            Log.warning("delete_infobase: could not delete the database directory '" + dir //$NON-NLS-1$
                + "' (non-fatal — the registration is already removed; delete it manually): " //$NON-NLS-1$
                + e.getClass().getSimpleName() + ": " + PlatformFailures.describe(e)); //$NON-NLS-1$
            return false;
        }
        catch (RuntimeException e)
        {
            Log.error("delete_infobase: could not delete the database directory '" + dir //$NON-NLS-1$
                + "' (non-fatal — the registration is already removed; delete it manually)", e); //$NON-NLS-1$
            return false;
        }
    }
}
