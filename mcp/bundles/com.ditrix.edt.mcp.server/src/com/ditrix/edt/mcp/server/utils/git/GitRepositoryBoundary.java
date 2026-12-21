/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import static com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver.discoverFromLocationFor;
import static com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver.mappingRepository;
import static com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver.projectError;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver.Discovery;

/** Checks whether a new git repository would overlap an existing one. */
public final class GitRepositoryBoundary
{
    private GitRepositoryBoundary()
    {
    }

    /**
     * Where {@code git init} may create a repository for a project: the project's own folder, or an
     * actionable error JSON. The inverse of {@link #resolve}: that one needs a repository and this
     * one refuses when there already is one, because {@code git init} inside an existing work tree
     * creates a NESTED repository - the outer one then sees the project as an untracked directory
     * and its history stops following the project's files.
     * <p>
     * "Already a repository" is asked of the same two sources {@link #resolve} uses - the EGit
     * mapping and a {@code .git} found up the tree - so a project the other git tools can run in
     * is exactly a project {@code init} refuses. The filesystem half is
     * {@link #existingRepositoryRefusal}.
     *
     * @param projectName the MCP {@code projectName} argument
     * @return the folder to initialise, or the refusal
     */
    public static InitTarget resolveInitTarget(String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        String projectError = projectError(ctx, projectName);
        if (projectError != null)
        {
            return InitTarget.refused(projectError);
        }
        IProject project = ctx.project();

        Repository mapped = mappingRepository(project);
        if (mapped != null)
        {
            // Borrowed from EGit: read, never closed here (see Resolution#closeIfOwned).
            return InitTarget.refused(ToolResult.error(nestedRepositoryMessage(projectName,
                project.getLocation() == null ? null : project.getLocation().toFile(), repositoryRoot(project.getLocation() == null ? null : project.getLocation().toFile(), mapped),
                "the project is shared with Git (EGit) in that repository")).toJson()); //$NON-NLS-1$
        }
        if (project.getLocation() == null)
        {
            return InitTarget.refused(ToolResult.error("Project '" + projectName //$NON-NLS-1$
                + "' has no folder on the local file system, so there is nowhere to create a git " //$NON-NLS-1$
                + "repository for it.").toJson()); //$NON-NLS-1$
        }
        File folder = project.getLocation().toFile();
        if (!folder.isDirectory())
        {
            return InitTarget.refused(ToolResult.error("The folder of project '" + projectName //$NON-NLS-1$
                + "' does not exist on disk. Refresh or re-import the project in EDT, then " //$NON-NLS-1$
                + "retry.").toJson()); //$NON-NLS-1$
        }
        String refusal = existingRepositoryRefusal(folder, projectName);
        if (refusal != null)
        {
            return InitTarget.refused(ToolResult.error(refusal).toJson());
        }
        return new InitTarget(folder, null);
    }

    /**
     * Why {@code git init} must not run in {@code folder}, judged from the file system alone, or
     * {@code null} when no repository is there or above it.
     * <p>
     * Three answers refuse. A {@code .git} entry in the folder OR IN ANY FOLDER ABOVE IT - a
     * directory, a file, or a link, even a broken one: JGit's
     * upward search skips a {@code .git} file it cannot follow and would report "nothing here", while
     * git itself stops at that file ({@code fatal: invalid gitfile format}, measured on git 2.35), so
     * the walk runs before JGit is asked. A repository JGit finds up the tree without a {@code .git}
     * entry (a bare one), because initialising inside it nests one repository in another. And a
     * repository up the tree that could not be OPENED: that is not "no repository", so it fails closed
     * rather than nesting under a repository nobody could inspect.
     * <p>
     * Every check runs on the folder's REAL path as well as on its spelling: a project folder reached
     * through a junction or a symbolic link has the ancestors of its target, which are the ones git
     * walks (measured on git 2.35 / Windows: in a junction to a folder inside a work tree,
     * {@code rev-parse --show-toplevel} names that work tree and {@code init} nests a repository in
     * it). The real path is checked first, so a refusal places the physical repository root. A real
     * path that cannot be resolved refuses (fail closed).
     * <p>
     * Not atomic with the {@code git init} that follows: a repository created in between is not
     * seen. Public so {@code GitTool}'s tests can drive it against a real directory.
     *
     * @param folder the project folder {@code git init} would run in
     * @param projectName the project's name, for the message and the log line
     * @return the refusal text, or {@code null} when the folder may be initialised
     */
    public static String existingRepositoryRefusal(File folder, String projectName)
    {
        Enclosing enclosing = enclosingRepository(folder, "git init", "project '" + projectName + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        switch (enclosing.kind())
        {
            case REAL_PATH_UNRESOLVED:
                return "The real location of the folder of project '" + projectName //$NON-NLS-1$
                    + "' could not be resolved, so this tool cannot tell whether it lies inside a git repository. " //$NON-NLS-1$
                    + "'git init' is refused rather than run blind: check the folder (and any link or junction " //$NON-NLS-1$
                    + "on its path) in a terminal."; //$NON-NLS-1$
            case ENTRY:
                return nestedRepositoryMessage(projectName, folder, enclosing.root(),
                    enclosing.atStart() ? "the project folder already holds a '.git' entry" //$NON-NLS-1$
                        : "the project folder lies inside that repository"); //$NON-NLS-1$
            case UNREADABLE:
                return "A git repository was found above the folder of project '" + projectName //$NON-NLS-1$
                    + "', but it could not be opened, so this tool cannot tell whether " //$NON-NLS-1$
                    + "the project already belongs to it. 'git init' is refused rather than run blind: " //$NON-NLS-1$
                    + "check that repository and the git configuration in a terminal."; //$NON-NLS-1$
            case FOUND:
                return nestedRepositoryMessage(projectName, folder, enclosing.root(),
                    "the project folder lies inside that repository"); //$NON-NLS-1$
            default:
                return null;
        }
    }

    /**
     * What git would find at or above {@code folder}: the judgement {@code git init} and
     * {@code git clone} both need before they create a repository there (#934), with the wording
     * left to each of them.
     * <p>
     * The walk is the one {@link #existingRepositoryRefusal} documents: a {@code .git} entry of any
     * kind (not followed, a broken one included) in the folder or in any folder above it, on the
     * folder's REAL path first and then on its spelling; then a repository JGit finds without such an
     * entry (a bare one); and a repository up the tree that cannot be opened, which is not "none". A
     * real path that cannot be resolved is its own answer, so the caller fails closed.
     *
     * @param folder an existing folder
     * @param operation the git operation asking, for the log line (e.g. {@code git init})
     * @param subject what the folder is, for the log line (e.g. {@code project 'Sales'})
     * @return the verdict (never {@code null})
     */
    public static Enclosing enclosingRepository(File folder, String operation, String subject)
    {
        File lexical = folder.getAbsoluteFile();
        File real;
        try
        {
            real = lexical.toPath().toRealPath().toFile();
        }
        catch (IOException | RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly(
                operation + ": resolving the real path failed for " + subject, e), null); //$NON-NLS-1$
            return new Enclosing(Enclosing.Kind.REAL_PATH_UNRESOLVED, null, false);
        }
        for (File start : real.equals(lexical) ? List.of(real) : List.of(real, lexical))
        {
            File holder = nearestDotGitHolder(start);
            if (holder != null)
            {
                return new Enclosing(Enclosing.Kind.ENTRY, holder, holder.equals(start));
            }
        }
        Discovery discovery = discoverFromLocationFor(real, subject);
        if (discovery.configUnreadable())
        {
            return new Enclosing(Enclosing.Kind.UNREADABLE, null, false);
        }
        Repository found = discovery.repository();
        if (found == null)
        {
            return new Enclosing(Enclosing.Kind.NONE, null, false);
        }
        try
        {
            return new Enclosing(Enclosing.Kind.FOUND, repositoryRoot(real, found), false);
        }
        finally
        {
            found.close();
        }
    }

    /** The outcome of {@link #enclosingRepository}. */
    public static final class Enclosing
    {
        /** What was found. */
        public enum Kind
        {
            /** No repository at or above the folder. */
            NONE,
            /** The folder's real path could not be resolved: nothing is known. */
            REAL_PATH_UNRESOLVED,
            /** A {@code .git} entry in the folder or above it; {@link #root()} is the folder holding it. */
            ENTRY,
            /** A repository JGit found without a {@code .git} entry on the walk; {@link #root()} names it. */
            FOUND,
            /** A repository above the folder that could not be opened. */
            UNREADABLE
        }

        private final Kind kind;
        private final File root;
        private final boolean atStart;

        Enclosing(Kind kind, File root, boolean atStart)
        {
            this.kind = kind;
            this.root = root;
            this.atStart = atStart;
        }

        /** @return what was found */
        public Kind kind()
        {
            return kind;
        }

        /** @return the root of the repository found ({@link Kind#ENTRY} / {@link Kind#FOUND}), else {@code null} */
        public File root()
        {
            return root;
        }

        /** @return {@code true} when the {@code .git} entry is in the folder itself rather than above it */
        public boolean atStart()
        {
            return atStart;
        }
    }

    /**
     * The refusal for a project that already belongs to a repository: it names the repository's
     * root, so the caller can run its commands there instead.
     */
    private static String nestedRepositoryMessage(String projectName, File folder, File root, String why)
    {
        return "Project '" + projectName + "' already belongs to " + whereIs(folder, root) //$NON-NLS-1$
            + " (" + why + "). 'git init' here would create a repository nested inside it, so it " //$NON-NLS-1$ //$NON-NLS-2$
            + "is refused. Run git commands for this project without 'init' - they use that " //$NON-NLS-1$
            + "repository."; //$NON-NLS-1$
    }

    /**
     * Names a repository root by where it lies from the project folder, never by its location: the answer must not
     * show where the project lives.
     */
    static String whereIs(File folder, File root)
    {
        if (folder == null || root == null)
        {
            return "a git repository"; //$NON-NLS-1$
        }
        java.nio.file.Path start = realOrAbsolute(folder);
        java.nio.file.Path top = realOrAbsolute(root);
        if (start.equals(top))
        {
            return "the git repository in the project folder itself"; //$NON-NLS-1$
        }
        if (start.startsWith(top))
        {
            int levels = start.getNameCount() - top.getNameCount();
            return "the git repository whose root is " + levels //$NON-NLS-1$
                + (levels == 1 ? " folder" : " folders") + " above the project folder"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return "a git repository outside the project folder, reached through a link on its path"; //$NON-NLS-1$
    }

    private static java.nio.file.Path realOrAbsolute(File file)
    {
        try
        {
            return file.toPath().toRealPath();
        }
        catch (IOException | RuntimeException e)
        {
            return file.toPath().toAbsolutePath().normalize();
        }
    }

    /**
     * The folder to name as the root of the repository {@code start} belongs to: the nearest folder at
     * or above {@code start} that holds a {@code .git} entry - which is what git itself walks to - or,
     * when there is none, what JGit reports. The walk comes first because the bundled JGit 6.8 reports
     * a LINKED worktree ({@code git worktree add}) as bare, and its git directory
     * ({@code <main>/.git/worktrees/<name>}) is not where the project's files are.
     *
     * @param start the folder the search started from ({@code null} when there is none)
     * @param repository the repository that was found
     * @return the work tree root to name
     */
    private static File repositoryRoot(File start, Repository repository)
    {
        File holder = nearestDotGitHolder(start);
        if (holder != null)
        {
            return holder;
        }
        return repository.isBare() ? repository.getDirectory() : repository.getWorkTree();
    }

    /**
     * The nearest folder at or above {@code start} holding a {@code .git} entry of any kind (not
     * followed), or {@code null} when there is none.
     */
    private static File nearestDotGitHolder(File start)
    {
        for (File dir = start == null ? null : start.getAbsoluteFile(); dir != null; dir = dir.getParentFile())
        {
            if (Files.exists(dir.toPath().resolve(Constants.DOT_GIT), LinkOption.NOFOLLOW_LINKS))
            {
                return dir;
            }
        }
        return null;
    }

    /**
     * The outcome of {@link #resolveInitTarget}: the project folder to initialise, or a ready
     * error JSON.
     */
    public static final class InitTarget
    {
        private final File folder;
        private final String errorJson;

        private InitTarget(File folder, String errorJson)
        {
            this.folder = folder;
            this.errorJson = errorJson;
        }

        private static InitTarget refused(String errorJson)
        {
            return new InitTarget(null, errorJson);
        }

        /** @return {@code true} when the folder may be initialised (no error). */
        public boolean ok()
        {
            return errorJson == null;
        }

        /** @return the project folder (absent on error). */
        public File folder()
        {
            return folder;
        }

        /** @return the error JSON to return from {@code execute}, or {@code null} on success. */
        public String errorJson()
        {
            return errorJson;
        }
    }
}
