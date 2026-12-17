/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import static com.ditrix.edt.mcp.server.utils.git.GitCloneCleanup.deleteContentsExceptMarker;
import static com.ditrix.edt.mcp.server.utils.git.GitCloneCleanup.isPlainDirectory;
import static com.ditrix.edt.mcp.server.utils.git.GitCloneCleanup.pause;
import static com.ditrix.edt.mcp.server.utils.git.GitCloneCleanup.removeEmptyContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.git.GitCloneTarget.Checked;

/** Creates the private staging directory and installs the verified clone. */
public final class GitCloneStaging
{
    private GitCloneStaging()
    {
    }

    /** How many times a cleanup retries an entry Windows still holds a handle on. */
    private static final int CLEANUP_ATTEMPTS = 10;

    /**
     * The directory a clone is written into before it reaches its target (#934, review round 1).
     * <p>
     * git clones into {@code <container>/repo}, where the container is a fresh, uniquely named sibling of
     * the target that THIS run creates - never into the target itself. Everything a failed, cancelled or
     * timed-out clone left behind is then inside a directory that is provably this run's own, so taking
     * it back never touches the target. Only a clone that succeeded is moved into place, with one non-replacing
     * rename ({@link #install}).
     * <p>
     * The container's identity is fixed when it is created: a marker file holding a random token, and -
     * where the platform has one (POSIX) - its file key, both read WITHOUT following links.
     * {@link #remove} and {@link #install} act only on a container that is still a plain directory (not
     * a link, not a junction or other reparse point) carrying that marker: anything swapped in for it is
     * left alone, never followed. A creation time would not do: NTFS "tunnelling" hands a directory
     * re-created under the same name the old one's creation time.
     * <p>
     * Declared residual: what another program writes INTO the container while the clone runs is treated
     * as the clone's own; and the identity is checked, then the walk opens the directory - an exchange in
     * between is not seen (no portable open-by-handle walk exists in {@code java.nio}).
     * <p>
     * The test seams of this class are plain fields: a staging directory is created, used and taken back
     * by the one thread that runs its clone, a test sets a seam on that thread before it calls in, and
     * production never writes them.
     */
    public static final class Staging
    {
        /** The marker file in the container, holding {@link #token}. */
        static final String MARKER = ".edt-mcp-clone"; //$NON-NLS-1$

        private final Path container;
        private final Object fileKey;
        private final java.nio.file.attribute.FileTime created;
        private final String token;

        private Staging(Path container, Origin origin, String token)
        {
            this.container = container;
            this.fileKey = origin.fileKey;
            this.created = origin.created;
            this.token = token;
        }

        /** Test seam: how the emptied container itself is deleted. */
        public ContainerDelete containerDelete = Files::deleteIfExists;

        /** Test seam: runs right after the install's rename, before the emptied container is cleaned up. */
        Runnable afterInstallMove = () -> { };

        /** Test seam: runs at the start of the emptied-container cleanup, after ownership was proved. */
        Runnable beforeEmptyCheck = () -> { };

        /** Test seam: how the container's presence is read (without following links). */
        Presence presence = GitCloneStaging::presenceOf;

        /** @return the container directory this run created (a real path) */
        public Path path()
        {
            return container;
        }

        /** @return where git writes the clone: {@code <container>/repo} */
        public Path repository()
        {
            return container.resolve("repo"); //$NON-NLS-1$
        }

        /**
         * Whether the container is still the directory this run created: a plain directory (neither a
         * link nor a junction) with the recorded file key, holding the marker with this run's token.
         */
        public boolean unchanged()
        {
            try
            {
                BasicFileAttributes now = Files.readAttributes(container, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                if (!isPlainDirectory(now) || !java.util.Objects.equals(fileKey, now.fileKey())
                    || !created.equals(now.creationTime()))
                {
                    return false;
                }
                String held = readMarker(container.resolve(MARKER));
                return token.equals(held);
            }
            catch (IOException | RuntimeException e) // NOSONAR gone or unreadable: not provably ours
            {
                return false;
            }
        }

        /** Test seam: runs before every removal attempt after the first. */
        Runnable beforeRetry = () -> { };

        /**
         * Removes the container and everything in it. Ownership is proved again before EVERY attempt
         * ({@link #unchanged}), and the marker - the proof - is deleted LAST, only once the container
         * holds nothing else, so a retry after a partial attempt can still prove it. The container itself
         * then goes with a non-recursive delete, which cannot remove a directory that has content, so even
         * a directory swapped in at that last moment loses nothing. Anything that leads out of it (a link,
         * a junction) is removed as an entry and never entered. Read-only files are made writable first;
         * an entry Windows still holds a handle on is retried briefly.
         *
         * @return {@code true} when it is gone; {@code false} when something is left, or as soon as
         *         ownership can no longer be proved
         */
        public boolean remove()
        {
            for (int attempt = 1; attempt <= CLEANUP_ATTEMPTS; attempt++)
            {
                Boolean present = presence.of(container);
                if (present == null)
                {
                    return false; // cannot tell: not "removed"
                }
                if (!present.booleanValue())
                {
                    return true;
                }
                if (attempt > 1)
                {
                    beforeRetry.run();
                }
                if (!unchanged())
                {
                    Log.warning("git clone: the staging directory " + container //$NON-NLS-1$
                        + " can no longer be proved to be the one this clone created; it is left in place."); //$NON-NLS-1$
                    return false;
                }
                deleteContentsExceptMarker(container);
                if (removeEmptyContainer(this))
                {
                    return true;
                }
                if (attempt < CLEANUP_ATTEMPTS && !pause())
                {
                    break;
                }
            }
            return Boolean.FALSE.equals(presence.of(container));
        }
    }

    /** The prefix of a staging directory's name - hidden on POSIX, and recognisable as this tool's. */
    static final String STAGING_PREFIX = ".edt-mcp-clone-"; //$NON-NLS-1$

    /**
     * Creates the staging container for a clone into {@code checked}: a new, uniquely named directory
     * beside the target, created atomically (it fails if anything is there already), with its marker.
     *
     * @param checked the checked target
     * @return the staging directory
     * @throws IOException when it cannot be created or its identity cannot be recorded
     */
    public static Staging createStaging(Checked checked) throws IOException
    {
        return createStaging(checked, GitCloneStaging::writeMarker);
    }

    /** How the marker is written; a test passes one that fails. */
    @FunctionalInterface
    interface MarkerWriter
    {
        void write(Path marker, String token) throws IOException;
    }

    /**
     * {@link #createStaging(Checked)} with the marker write as a seam. When anything after the
     * directory's creation fails, the half-made container is taken back before the failure propagates:
     * the caller has no handle on it to do that.
     */
    static Staging createStaging(Checked checked, MarkerWriter writer) throws IOException
    {
        return createStaging(checked, created -> { }, writer);
    }

    /** What a directory was right after this run created it, read without following links. */
    private static final class Origin
    {
        final Object fileKey;
        final java.nio.file.attribute.FileTime created;

        private Origin(Object fileKey, java.nio.file.attribute.FileTime created)
        {
            this.fileKey = fileKey;
            this.created = created;
        }

        /** @return the origin of {@code dir}, or {@code null} when it is not a plain directory */
        static Origin of(Path dir) throws IOException
        {
            BasicFileAttributes attrs = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return isPlainDirectory(attrs) ? new Origin(attrs.fileKey(), attrs.creationTime()) : null;
        }

        /** @return {@code true} when {@code dir} is still that plain directory */
        boolean matches(Path dir)
        {
            try
            {
                Origin now = of(dir);
                return now != null && java.util.Objects.equals(fileKey, now.fileKey) && created.equals(now.created);
            }
            catch (IOException | RuntimeException e) // NOSONAR gone or unreadable: not provably ours
            {
                return false;
            }
        }
    }

    /** Thrown when the fresh container is no longer the directory this run created. */
    public static final class StagingReplacedException extends IOException
    {
        private static final long serialVersionUID = 1L;

        StagingReplacedException(Path container)
        {
            super("the staging directory '" + container + "' was replaced by something else (a link, a junction " //$NON-NLS-1$ //$NON-NLS-2$
                + "or another directory) while it was being set up, so nothing in it was touched; check that " //$NON-NLS-1$
                + "path by hand"); //$NON-NLS-1$
        }
    }

    /**
     * {@link #createStaging(Checked, MarkerWriter)} with a second seam, run right after the directory is
     * created. The fresh directory is proved a plain directory (not a link, not a junction) and its
     * origin - file key where the platform has one, creation time - recorded BEFORE anything is written
     * into it; the marker goes in only while it still matches, and the finished container must pass
     * {@link Staging#unchanged}. A cleanup after a failure touches nothing unless the directory still
     * matches that origin; otherwise {@link StagingReplacedException} reports it, nothing removed.
     */
    static Staging createStaging(Checked checked, java.util.function.Consumer<Path> afterCreate, MarkerWriter writer)
        throws IOException
    {
        Path parent = checked.real().getParent();
        String name = STAGING_PREFIX + java.util.UUID.randomUUID().toString().substring(0, 8) + "-" //$NON-NLS-1$
            + checked.real().getFileName();
        Path created = Files.createDirectory(parent.resolve(name));
        Origin origin = Origin.of(created);
        if (origin == null)
        {
            throw new StagingReplacedException(created);
        }
        afterCreate.accept(created);
        String token = java.util.UUID.randomUUID().toString();
        try
        {
            if (!origin.matches(created))
            {
                throw new StagingReplacedException(created);
            }
            writer.write(created.resolve(Staging.MARKER), token);
            Staging staging = new Staging(created, origin, token);
            if (!staging.unchanged())
            {
                throw new StagingReplacedException(created);
            }
            return staging;
        }
        catch (IOException | RuntimeException e)
        {
            rollBackCreation(created, origin, e);
            throw e;
        }
    }

    private static void rollBackCreation(Path created, Origin origin, Exception e) throws IOException
    {
        // Only what this call just made, and only while the directory is provably the one it made:
        // the marker, if it was written, then the directory, with a non-recursive delete that fails
        // rather than remove anything another program put there.
        if (!origin.matches(created))
        {
            Log.warning("git clone: the half-made staging directory " + created //$NON-NLS-1$
                + " was replaced; nothing in it was touched"); //$NON-NLS-1$
            throw e instanceof StagingReplacedException ? (StagingReplacedException)e
                : new StagingReplacedException(created);
        }
        try
        {
            Files.deleteIfExists(created.resolve(Staging.MARKER));
            Files.deleteIfExists(created);
        }
        catch (IOException | RuntimeException again) // NOSONAR the original failure is what propagates
        {
            Log.warning("git clone: the half-made staging directory " + created //$NON-NLS-1$
                + " could not be removed"); //$NON-NLS-1$
        }
    }

    /** How a path's presence is read; a test passes one that fails. */
    @FunctionalInterface
    interface Presence
    {
        /** @return {@code true} present, {@code false} gone, {@code null} when it cannot be told */
        Boolean of(Path path);
    }

    /**
     * Whether {@code path} is there, read without following links: {@code false} only on
     * {@link java.nio.file.NoSuchFileException}; any other failure (access denied, an unreadable parent)
     * is {@code null}, "cannot tell" - which a cleanup must never read as "already removed", unlike
     * {@link Files#exists}.
     */
    static Boolean presenceOf(Path path)
    {
        try
        {
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return Boolean.TRUE;
        }
        catch (java.nio.file.NoSuchFileException e)
        {
            return Boolean.FALSE;
        }
        catch (IOException | RuntimeException e)
        {
            return null; // NOSONAR tri-state: null = presence cannot be determined
        }
    }

    /** How the emptied container is deleted; a test passes one that fails. */
    @FunctionalInterface
    public interface ContainerDelete
    {
        /**
         * @param container the emptied container
         * @return whether it was there
         * @throws IOException when it cannot be deleted
         */
        boolean delete(Path container) throws IOException;
    }

    private static void writeMarker(Path marker, String token) throws IOException
    {
        Files.write(marker, token.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
            java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
    }

    /** The longest marker read: a token is 36 ASCII characters. */
    private static final int MAX_MARKER_BYTES = 256;

    /**
     * The marker's content, read without following a link: the file is opened with
     * {@code NOFOLLOW_LINKS} (a link in its place fails to open) and read up to
     * {@link #MAX_MARKER_BYTES} - a regular file is required first, so neither a link, a directory nor
     * a device is read, and a huge file is not read through.
     *
     * @return the content, or {@code null} when it is not a small regular file
     */
    static String readMarker(Path marker) throws IOException
    {
        BasicFileAttributes attrs = Files.readAttributes(marker, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.size() > MAX_MARKER_BYTES)
        {
            return null;
        }
        try (java.nio.channels.SeekableByteChannel channel = Files.newByteChannel(marker,
            java.util.Set.<java.nio.file.OpenOption>of(java.nio.file.StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)))
        {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(MAX_MARKER_BYTES + 1);
            while (buffer.hasRemaining() && channel.read(buffer) > 0)
            {
                // read up to the bound
            }
            if (buffer.position() > MAX_MARKER_BYTES)
            {
                return null;
            }
            return new String(buffer.array(), 0, buffer.position(), java.nio.charset.StandardCharsets.US_ASCII);
        }
    }
    /**
     * Moves a successful clone into its NEW target with one rename of {@code <container>/repo} that never
     * replaces anything (atomic on Windows; on POSIX a check for the target, then the rename): the container must still be this run's ({@link Staging#unchanged}) and
     * {@code repo} a plain directory (not a link or junction swapped in after git exited), both read
     * without following links just before the rename. The emptied container is removed afterwards; when
     * that fails - or the container can no longer be proved this run's, in which case nothing is deleted -
     * the clone is still in place and the leftover is reported, not hidden.
     * <p>
     * Declared residual: on POSIX an empty directory created at the target between the move's own check and
     * its rename(2) is replaced (no no-replace rename is reachable from Java 17 without native code); and
     * the checks are made, then the rename runs.
     *
     * @param staging the staging directory holding the clone
     * @param checked the checked target
     * @return the outcome
     */
    public static Installed install(Staging staging, Checked checked)
    {
        Path target = checked.real();
        if (!staging.unchanged())
        {
            return Installed.refused("The staging directory '" + staging.path() + "' is no longer the one this " //$NON-NLS-1$ //$NON-NLS-2$
                + "clone created, so the clone was not moved to '" + target + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        try
        {
            BasicFileAttributes repo = Files.readAttributes(staging.repository(), BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            if (!isPlainDirectory(repo))
            {
                return Installed.refused("The cloned repository '" + staging.repository() + "' is no longer a plain " //$NON-NLS-1$ //$NON-NLS-2$
                    + "directory (a link or junction was put there after git ended), so nothing was moved to '" //$NON-NLS-1$
                    + target + "'."); //$NON-NLS-1$
            }
        }
        catch (IOException | RuntimeException e)
        {
            return Installed.refused("The cloned repository '" + staging.repository() + "' could not be read (" //$NON-NLS-1$ //$NON-NLS-2$
                + e.getClass().getSimpleName() + "), so nothing was moved to '" + target + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        try
        {
            // NOT ATOMIC_MOVE: that is rename(2) on POSIX, which silently REPLACES an empty directory, and
            // MOVEFILE_REPLACE_EXISTING on Windows. A plain move never replaces: Windows moves with
            // MoveFileEx(0), which fails if the target exists, atomically; POSIX checks for the target
            // (FileAlreadyExistsException) and then renames - the window between the two is the declared
            // residual. The staging directory is the target's sibling, so this stays one rename on the same
            // file system (a non-empty directory is never copied across: DirectoryNotEmptyException).
            Files.move(staging.repository(), target);
        }
        catch (IOException | RuntimeException e)
        {
            return Installed.refused("The clone could not be moved to '" + target + "' (" + e.getClass().getSimpleName() //$NON-NLS-1$ //$NON-NLS-2$
                + "): something was created there while it ran."); //$NON-NLS-1$
        }
        staging.afterInstallMove.run();
        Boolean present = staging.presence.of(staging.path());
        if (Boolean.FALSE.equals(present))
        {
            return Installed.done(); // already gone: nothing is left over
        }
        if (present == null || !staging.unchanged())
        {
            // Cannot be proved this run's any more: nothing is deleted, the path is reported.
            Log.warning("git clone: cloned to " + target + ", but the staging directory " //$NON-NLS-1$ //$NON-NLS-2$
                + staging.path() + " can no longer be proved to be this clone's; it is left in place"); //$NON-NLS-1$
            return Installed.doneWithLeftover(staging.path());
        }
        if (!removeEmptyContainer(staging))
        {
            Log.warning("git clone: cloned to " + target + ", but its emptied staging directory " //$NON-NLS-1$ //$NON-NLS-2$
                + staging.path() + " could not be removed"); //$NON-NLS-1$
            return Installed.doneWithLeftover(staging.path());
        }
        return Installed.done();
    }

    /** The outcome of {@link #install}: done (perhaps with a staging leftover), or why not. */
    public static final class Installed
    {
        private final String refusal;
        private final Path stagingLeftover;

        private Installed(String refusal, Path stagingLeftover)
        {
            this.refusal = refusal;
            this.stagingLeftover = stagingLeftover;
        }

        static Installed done()
        {
            return new Installed(null, null);
        }

        static Installed doneWithLeftover(Path stagingLeftover)
        {
            return new Installed(null, stagingLeftover);
        }

        static Installed refused(String refusal)
        {
            return new Installed(refusal, null);
        }

        /** @return {@code true} when the clone is in place */
        public boolean ok()
        {
            return refusal == null;
        }

        /** @return why the clone is not in place, or {@code null} */
        public String refusal()
        {
            return refusal;
        }

        /** @return the emptied staging directory left behind after a successful install, or {@code null} */
        public Path stagingLeftover()
        {
            return stagingLeftover;
        }
    }
}
