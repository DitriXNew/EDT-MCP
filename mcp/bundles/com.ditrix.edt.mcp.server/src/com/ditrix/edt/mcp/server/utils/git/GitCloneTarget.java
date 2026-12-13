/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import static com.ditrix.edt.mcp.server.utils.git.GitCloneStaging.STAGING_PREFIX;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.util.FS;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Where {@code git clone} may create a repository (#934), and the cleanup of one that did not finish.
 * <p>
 * The rules, judged on the file system before anything runs (and again after the consent prompt):
 * <ul>
 * <li>the target's PARENT exists - this tool creates nothing above it, only its staging directory beside
 * the target and, at the end, the target itself;</li>
 * <li>the target is NEW - nothing is at that path yet, not even an empty directory: the clone arrives
 * there in one rename that never replaces anything ({@link GitCloneStaging#install}), and nothing of the target's is ever merged or rolled back;</li>
 * <li>it is not inside, and does not contain, the folder of an EDT workspace project;</li>
 * <li>it is not inside a git work tree, judged by the same walk {@code git init} uses
 * ({@link GitRepositoryBoundary#enclosingRepository}): a clone there nests one repository inside
 * another.</li>
 * </ul>
 * Paths are compared on their REAL location as well as their spelling, so a link or junction on the way
 * cannot carry a target past a rule; anything that cannot be resolved refuses (fail closed). None of it
 * is atomic with the clone that follows: a directory another program fills in between is not seen, which
 * is why the run claims the target ({@link #claim}) and clones into a staging directory of its own
 * ({@link com.ditrix.edt.mcp.server.utils.git.GitCloneStaging.Staging}), moving the result into the target only once git has succeeded.
 */
public final class GitCloneTarget
{
    /** The clone targets of this server that are being set up, run or cleaned up right now. */
    private static final List<Claim> CLAIMS = new ArrayList<>();

    private GitCloneTarget()
    {
        // Utility class
    }

    /** A workspace project and the folder it lives in. */
    public static final class ProjectFolder
    {
        private final String name;
        private final Path location;

        /**
         * @param name the project's name
         * @param location its folder on disk
         */
        public ProjectFolder(String name, Path location)
        {
            this.name = name;
            this.location = location;
        }

        /** @return the project's name */
        public String name()
        {
            return name;
        }

        /** @return its folder */
        public Path location()
        {
            return location;
        }
    }

    /** The verdict of {@link #check}: a target to clone into, or the refusal. */
    public static final class Checked
    {
        private final Path target;
        private final Path real;
        private final String refusal;

        private Checked(Path target, Path real, String refusal)
        {
            this.target = target;
            this.real = real;
            this.refusal = refusal;
        }

        private static Checked refused(String refusal)
        {
            return new Checked(null, null, refusal);
        }

        /** @return {@code true} when the clone may go there */
        public boolean ok()
        {
            return refusal == null;
        }

        /** @return the refusal text, or {@code null} */
        public String refusal()
        {
            return refusal;
        }

        /** @return the target as it was spelled (absolute) */
        public Path target()
        {
            return target;
        }

        /** @return the target's real location: what git is given and what the consent prompt names */
        public Path real()
        {
            return real;
        }
    }

    /**
     * Every workspace project's folder, open or closed - a closed project's files are still its own.
     *
     * @return the folders (a project without a location on disk is skipped)
     */
    public static List<ProjectFolder> workspaceProjectFolders()
    {
        List<ProjectFolder> folders = new ArrayList<>();
        for (IProject project : ProjectContext.allProjects())
        {
            IPath location = project.getLocation();
            if (location != null)
            {
                folders.add(new ProjectFolder(project.getName(), location.toFile().toPath()));
            }
        }
        return folders;
    }

    /**
     * Judges {@code target} against the rules in the class comment.
     *
     * @param target the absolute clone target the command named
     * @param projects the workspace project folders it must stay clear of
     * @return the target to use, or the refusal
     */
    public static Checked check(Path target, List<ProjectFolder> projects)
    {
        Path spelled = target.toAbsolutePath();
        Path parent = spelled.getParent();
        if (parent == null || spelled.getFileName() == null)
        {
            return Checked.refused("The clone target '" + spelled + "' is a filesystem root. Name a new " //$NON-NLS-1$ //$NON-NLS-2$
                + "directory under it instead."); //$NON-NLS-1$
        }
        if (!Files.isDirectory(parent))
        {
            return Checked.refused("The parent directory of the clone target, '" + parent + "', does not " //$NON-NLS-1$ //$NON-NLS-2$
                + "exist. This tool creates nothing above the target: create '" + parent //$NON-NLS-1$
                + "' first, or name a target whose parent exists."); //$NON-NLS-1$
        }
        String inStaging = stagingPathRefusal(spelled);
        if (inStaging != null)
        {
            return Checked.refused(inStaging);
        }
        String occupied = existingTargetRefusal(spelled);
        if (occupied != null)
        {
            return Checked.refused(occupied);
        }
        Path real;
        try
        {
            real = parent.toRealPath().resolve(spelled.getFileName().toString());
        }
        catch (IOException | RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly(
                "git clone: resolving the real path failed for the clone target", e), null); //$NON-NLS-1$
            return Checked.refused("The real location of the clone target '" + spelled + "' could not be " //$NON-NLS-1$ //$NON-NLS-2$
                + "resolved, so this tool cannot tell where the clone would land. The clone is refused " //$NON-NLS-1$
                + "rather than run blind: check the path (and any link or junction on it) in a terminal."); //$NON-NLS-1$
        }
        String realInStaging = stagingPathRefusal(real);
        if (realInStaging != null)
        {
            return Checked.refused(realInStaging);
        }
        String projectRefusal = projectRefusal(spelled, real, projects);
        if (projectRefusal != null)
        {
            return Checked.refused(projectRefusal);
        }
        return checkRepositoryBoundary(spelled, real, parent);
    }

    static Checked checkRepositoryBoundary(Path spelled, Path real, Path parent)
    {
        File start = parent.toFile();
        GitRepositoryBoundary.Enclosing enclosing =
            GitRepositoryBoundary.enclosingRepository(start, "git clone", "the clone target"); //$NON-NLS-1$ //$NON-NLS-2$
        switch (enclosing.kind())
        {
            case REAL_PATH_UNRESOLVED:
                return Checked.refused("The real location of the clone target '" + spelled + "' could not " //$NON-NLS-1$ //$NON-NLS-2$
                    + "be resolved, so this tool cannot tell whether it lies inside a git repository. The " //$NON-NLS-1$
                    + "clone is refused rather than run blind: check the path in a terminal."); //$NON-NLS-1$
            case UNREADABLE:
                return Checked.refused("A git repository was found above the clone target '" + spelled //$NON-NLS-1$
                    + "', but it could not be opened, so this tool cannot tell whether the target lies " //$NON-NLS-1$
                    + "inside it. The clone is refused rather than run blind: check that repository and " //$NON-NLS-1$
                    + "the git configuration in a terminal."); //$NON-NLS-1$
            case ENTRY:
            case FOUND:
                return Checked.refused("The clone target '" + spelled + "' lies inside the git repository at '" //$NON-NLS-1$ //$NON-NLS-2$
                    + enclosing.root() + "'. A clone there would create a repository nested inside it (the " //$NON-NLS-1$
                    + "outer one would see it as untracked files), so it is refused. Name a directory " //$NON-NLS-1$
                    + "outside every git work tree."); //$NON-NLS-1$
            default:
                return new Checked(spelled, real, null);
        }
    }

    /**
     * Why {@code target} is refused for being - or lying under - a clone's staging directory
     * ({@link GitCloneStaging#STAGING_PREFIX}): such a path belongs to a clone of this tool (running, or left behind)
     * and can never be a legitimate target; a clone there would have its work removed by that clone's
     * rollback, or remove it.
     */
    private static String stagingPathRefusal(Path target)
    {
        for (Path segment : target)
        {
            if (segment.toString().startsWith(STAGING_PREFIX))
            {
                return "The clone target '" + target + "' is, or lies inside, a staging directory of another " //$NON-NLS-1$ //$NON-NLS-2$
                    + "clone ('" + segment + "'). Such a path is never a clone target: pick a new path outside it."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    /**
     * Why {@code target} cannot be cloned into because something is already there, or {@code null}
     * when nothing is. Only a NEW directory is accepted - an existing one, even an empty one, is
     * refused: the clone is then installed with ONE non-replacing rename, and nothing of the target's has to be
     * judged, merged or rolled back.
     */
    private static String existingTargetRefusal(Path target)
    {
        try
        {
            Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }
        catch (java.nio.file.NoSuchFileException e)
        {
            return null;
        }
        catch (IOException | RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly("git clone: reading the clone target failed", e), null); //$NON-NLS-1$
            return "The clone target '" + target + "' could not be read, so this tool cannot tell whether " //$NON-NLS-1$ //$NON-NLS-2$
                + "something is already there. The clone is refused: check the path in a terminal."; //$NON-NLS-1$
        }
        return "The clone target '" + target + "' already exists. This tool clones only into a NEW directory, " //$NON-NLS-1$ //$NON-NLS-2$
            + "which it creates: remove the empty directory or pick a new path."; //$NON-NLS-1$
    }

    /** Why {@code target} collides with a workspace project's folder, or {@code null}. */
    private static String projectRefusal(Path spelled, Path real, List<ProjectFolder> projects)
    {
        for (ProjectFolder project : projects)
        {
            Path lexical = project.location().toAbsolutePath().normalize();
            Path physical = bestEffortRealPath(lexical);
            for (Path folder : List.of(physical, lexical))
            {
                if (real.startsWith(folder) || spelled.startsWith(folder))
                {
                    return "The clone target '" + spelled + "' lies inside the folder of EDT project '" //$NON-NLS-1$ //$NON-NLS-2$
                        + project.name() + "' (" + lexical + "). A clone there would put a second " //$NON-NLS-1$ //$NON-NLS-2$
                        + "repository among the project's own files, so it is refused. Name a directory " //$NON-NLS-1$
                        + "outside every workspace project folder."; //$NON-NLS-1$
                }
                if (folder.startsWith(real) || folder.startsWith(spelled))
                {
                    return "The folder of EDT project '" + project.name() + "' (" + lexical //$NON-NLS-1$ //$NON-NLS-2$
                        + ") lies inside the clone target '" + spelled + "', so the clone is refused. " //$NON-NLS-1$ //$NON-NLS-2$
                        + "Name a directory that holds no workspace project."; //$NON-NLS-1$
                }
            }
        }
        return null;
    }

    /** The real path of what still exists of {@code path}, with the rest appended as spelled. */
    private static Path bestEffortRealPath(Path path)
    {
        for (Path existing = path; existing != null; existing = existing.getParent())
        {
            try
            {
                Path physical = existing.toRealPath();
                Path missing = existing.relativize(path);
                return missing.toString().isEmpty() ? physical : physical.resolve(missing);
            }
            catch (IOException | RuntimeException e) // NOSONAR walk further up: this ancestor is gone too
            {
                // try the parent next
            }
        }
        return path;
    }

    // ==================== the claim on a target ====================

    /**
     * A clone target this server is setting up, running or cleaning up. Two clones into one directory
     * would race each other's cleanup - the second could remove what the first created - so a target
     * (or one that contains it, or lies inside it) is held by one clone at a time.
     */
    public static final class Claim implements AutoCloseable
    {
        private final Path real;
        // The fields below are guarded by CLAIMS: claim() reads them while it holds that lock.
        private Path staging;
        private BooleanSupplier alive;
        private boolean released;

        private Claim(Path real)
        {
            this.real = real;
        }

        /**
         * Ties the claim to the job that runs the clone. Until it is tied the claim is held
         * unconditionally (its owner is still setting the clone up on the calling thread); afterwards a
         * claim whose job can no longer run - a job cancelled before it started never reaches its own
         * release - is given up by the next clone that meets it.
         *
         * @param stillRunning whether the job still owns the clone
         */
        public void bindTo(BooleanSupplier stillRunning)
        {
            synchronized (CLAIMS)
            {
                alive = stillRunning;
            }
        }

        /** Called with {@code CLAIMS} held. */
        boolean live()
        {
            BooleanSupplier check = alive;
            return check == null || check.getAsBoolean();
        }

        /**
         * Extends the claim to the clone's staging directory, so no other clone of this server can target
         * a path inside it (which this clone's rollback would remove) while the claim is held.
         *
         * @param container the staging directory
         */
        public void coverStaging(Path container)
        {
            synchronized (CLAIMS)
            {
                staging = container;
            }
        }

        /**
         * Called with {@code CLAIMS} held.
         *
         * @return whether {@code path} overlaps the target or the staging directory this claim holds
         */
        boolean overlaps(Path path)
        {
            Path held = staging;
            return real.startsWith(path) || path.startsWith(real)
                || (held != null && (held.startsWith(path) || path.startsWith(held)));
        }

        /** Releases the claim; idempotent. */
        @Override
        public void close()
        {
            synchronized (CLAIMS)
            {
                if (!released)
                {
                    released = true;
                    CLAIMS.remove(this);
                }
            }
        }
    }

    /**
     * Claims {@code real} for one clone.
     *
     * @param real the target's real location
     * @return the claim, or {@code null} when another clone of this server holds the target, a
     *         directory inside it, or one that contains it
     */
    public static Claim claim(Path real)
    {
        synchronized (CLAIMS)
        {
            for (Iterator<Claim> it = CLAIMS.iterator(); it.hasNext();)
            {
                Claim held = it.next();
                if (!held.overlaps(real))
                {
                    continue;
                }
                if (held.live())
                {
                    return null;
                }
                held.released = true;
                it.remove();
            }
            Claim claim = new Claim(real);
            CLAIMS.add(claim);
            return claim;
        }
    }

    // ==================== what EDT can read ====================

    /**
     * What the repository just cloned into {@code target} is that the git integration bundled with EDT
     * (JGit 6.8) cannot fully use - read from its {@code .git/config}. A clone takes the remote's format,
     * so this is only known once it exists.
     *
     * @param target the clone target
     * @return the warnings, empty when there is nothing to say (or the configuration cannot be read)
     */
    public static List<String> formatWarnings(Path target)
    {
        List<String> warnings = new ArrayList<>();
        File config = target.resolve(Constants.DOT_GIT).resolve("config").toFile(); //$NON-NLS-1$
        if (!config.isFile())
        {
            return warnings;
        }
        try
        {
            FileBasedConfig stored = new FileBasedConfig(config, FS.DETECTED);
            stored.load();
            String objectFormat = stored.getString("extensions", null, "objectformat"); //$NON-NLS-1$ //$NON-NLS-2$
            if (objectFormat != null && !"sha1".equals(objectFormat.trim().toLowerCase(Locale.ROOT))) //$NON-NLS-1$
            {
                warnings.add("The remote is a " + objectFormat.trim() + " repository: the git integration " //$NON-NLS-1$ //$NON-NLS-2$
                    + "bundled with EDT (JGit 6.8) opens one but cannot read its objects, so EDT's Team " //$NON-NLS-1$
                    + "features will fail on it. Work with it through this tool or a terminal."); //$NON-NLS-1$
            }
            if (stored.getString("extensions", null, "partialclone") != null) //$NON-NLS-1$ //$NON-NLS-2$
            {
                warnings.add("This is a partial clone (--filter): objects it left out are fetched on demand " //$NON-NLS-1$
                    + "by git, but not by the git integration bundled with EDT (JGit 6.8), so EDT can fail " //$NON-NLS-1$
                    + "on history it has not got. Run such commands through this tool instead."); //$NON-NLS-1$
            }
        }
        catch (IOException | RuntimeException | org.eclipse.jgit.errors.ConfigInvalidException e)
        {
            Log.error(GitFailureLog.typesOnly("git clone: reading the cloned configuration failed", e), null); //$NON-NLS-1$
        }
        return warnings;
    }
}
