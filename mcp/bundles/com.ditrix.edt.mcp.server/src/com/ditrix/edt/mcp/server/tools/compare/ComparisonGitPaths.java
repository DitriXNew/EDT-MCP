/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import java.io.IOException;
import java.nio.file.Path;

import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.ComparisonException;

/** Resolves the project and both git revisions in the same work tree. */
final class ComparisonGitPaths
{
    private ComparisonGitPaths()
    {
    }

    /**
     * Refuses a launch whose project does not live inside the git work tree the revisions resolved
     * to.
     * <p>
     * The platform's git data source has to locate {@code projectPath} inside the repository at the
     * given revision. When the two paths do not agree in FORM - a workspace location recorded
     * through a symlink while the work tree is canonical, or a {@code .git} discovered above a
     * linked project - that lookup finds nothing and the git side comes back EMPTY instead of
     * failing. The comparison then succeeds and reports either "no differences" or every object as
     * added on main: a wrong result presented as a good one. The MIT reference this slice is modelled
     * on guards the same thing for the same reason.
     * <p>
     * Both paths are compared in their REAL form, which is the lesson of this repo's own #366/#429:
     * decide path identity the way git does, not by string prefix.
     *
     * @param projectName the project name, for the message
     * @param projectPath the project location
     * @param workTree the work tree the revisions resolved to, may be {@code null}
     * @throws ComparisonException when the project provably lies outside the work tree
     */
    // Package-private so the guard can be pinned without an EDT workspace, the same way
    // the package-scoped ComparisonEngine constructor and GitRevisionResolver.Revision.forTest are reached.
    static void requireProjectInsideWorkTree(String projectName, Path projectPath, Path workTree)
        throws ComparisonException
    {
        if (projectPath == null || workTree == null)
        {
            return;
        }
        Path realProject = toRealForm(projectPath);
        Path realWorkTree = toRealForm(workTree);
        if (realProject.startsWith(realWorkTree))
        {
            return;
        }
        throw new ComparisonException("Project '" + projectName + "' resolves to " + realProject //$NON-NLS-1$ //$NON-NLS-2$
            + ", which is not inside the git work tree " + realWorkTree //$NON-NLS-1$
            + ". Both git sides would read nothing there, and the comparison would report " //$NON-NLS-1$
            + "differences that are an artefact of the path rather than of the revisions. Open the " //$NON-NLS-1$
            + "project from inside its clone, or check the repository with " //$NON-NLS-1$
            + "'git rev-parse --show-toplevel'."); //$NON-NLS-1$
    }

    /**
     * The real, canonical form of a path, falling back to a normalised absolute path when the file
     * system cannot answer (a path that does not exist yet, or a link that cannot be read).
     *
     * @param path the path, may be {@code null}
     * @return the most canonical form obtainable, or {@code null} for a {@code null} path
     */
    private static Path toRealForm(Path path)
    {
        if (path == null)
        {
            return null;
        }
        try
        {
            return path.toRealPath();
        }
        catch (IOException e)
        {
            return path.toAbsolutePath().normalize();
        }
    }

    /**
     * The three paths the two git data sources are built from, ALL in their real form, and the
     * only place they are produced.
     * <p>
     * Canonicalising them for the guard alone was half a fix. The guard decides path identity the
     * way git does, so it stops answering "outside the work tree" for a project that is inside it
     * under a different spelling - but the descriptors were then handed the ORIGINAL, mutually
     * inconsistent paths, and the platform's git data source has to derive the project's location
     * RELATIVE TO the repository out of exactly those two. When the two disagree in form - a
     * workspace location recorded through a symlink against a canonical work tree - that
     * subtraction yields nothing, both git sides read empty, and the comparison reports every
     * object as added on main: a wrong answer presented as a good one, which is the very outcome
     * the guard exists to prevent. So the canonical forms are what the descriptors get, and the
     * raw ones are consumed here and never seen again.
     * <p>
     * BOTH git sides are canonicalised, not just the one the guard looks at. The two revisions are
     * resolved independently, so they can arrive spelled differently; a comparison whose "other"
     * side reads the project and whose "ancestor" side reads nothing would report the ancestor as
     * empty and every object as added since it - a difference that is an artefact of the spelling.
     * <p>
     * And BOTH are GUARDED, for the same reason they are both canonicalised. The two revisions are
     * resolved by two independent calls, so they can answer with two DIFFERENT work trees - the
     * project's repository binding changed between them, or one revision resolved through a linked
     * worktree - and checking only the other side let the ancestor's data source be built over a
     * repository nothing had established the project lives in. The mismatch is refused first and
     * names both paths, because "the ancestor read nothing" and "the ancestor read a different
     * repository" call for different fixes and neither is visible in a comparison that quietly
     * succeeds.
     *
     * @param projectName the project name, for the message
     * @param projectPath the project location as the workspace records it
     * @param otherWorkTree the work tree the other revision resolved to, may be {@code null}
     * @param ancestorWorkTree the work tree the ancestor revision resolved to, may be {@code null}
     * @return the canonical paths to build the data sources from
     * @throws ComparisonException when the two sides resolved to different work trees, or when the
     *     project provably lies outside one of them
     */
    // Package-private so the canonicalisation can be pinned without an EDT workspace, the same way
    // requireProjectInsideWorkTree is.
    static GitSidePaths gitSidePaths(String projectName, Path projectPath, Path otherWorkTree,
        Path ancestorWorkTree) throws ComparisonException
    {
        GitSidePaths sides = new GitSidePaths(toRealForm(projectPath), toRealForm(otherWorkTree),
            toRealForm(ancestorWorkTree));
        requireOneWorkTree(projectName, sides.otherWorkTree(), sides.ancestorWorkTree());
        requireProjectInsideWorkTree(projectName, sides.projectPath(), sides.otherWorkTree());
        requireProjectInsideWorkTree(projectName, sides.projectPath(), sides.ancestorWorkTree());
        return sides;
    }

    /**
     * Refuses a launch whose two revisions resolved to DIFFERENT git work trees.
     * <p>
     * A three-way comparison is three views of one repository. The two revisions are resolved by
     * two independent calls, though, so nothing in the call chain makes them answer with the same
     * work tree: a repository binding that changed between the two resolutions, or a revision that
     * resolved through a linked worktree, produces two, and the comparison would then read its
     * "other" side out of one repository and its ancestor out of another. The result is a report
     * whose every difference is an artefact of the pairing, presented as a difference between
     * revisions.
     * <p>
     * Compared in REAL form, and only when BOTH are known: one side that could not be resolved to a
     * work tree at all is a gap in what this server could see, not a mismatch, and the per-side
     * guard already declines to claim anything about it.
     *
     * @param projectName the project name, for the message
     * @param otherWorkTree the other side's work tree in real form, may be {@code null}
     * @param ancestorWorkTree the ancestor side's work tree in real form, may be {@code null}
     * @throws ComparisonException when the two sides name two different work trees
     */
    // Package-private for the same reason requireProjectInsideWorkTree is.
    static void requireOneWorkTree(String projectName, Path otherWorkTree, Path ancestorWorkTree)
        throws ComparisonException
    {
        if (otherWorkTree == null || ancestorWorkTree == null
            || otherWorkTree.equals(ancestorWorkTree))
        {
            return;
        }
        throw new ComparisonException("The two revisions of '" + projectName //$NON-NLS-1$
            + "' resolved to DIFFERENT git work trees: the other side to " + otherWorkTree //$NON-NLS-1$
            + " and the common ancestor to " + ancestorWorkTree //$NON-NLS-1$
            + ". A three-way comparison is three views of ONE repository, so the two sides would " //$NON-NLS-1$
            + "be read out of two, and every difference in the report would be an artefact of " //$NON-NLS-1$
            + "that pairing rather than of the revisions. Name two revisions of the same " //$NON-NLS-1$
            + "repository, and check the project's binding with 'git rev-parse " //$NON-NLS-1$
            + "--show-toplevel'."); //$NON-NLS-1$
    }

    /** The canonical paths one launch hands to the platform's two git data sources. */
    static final class GitSidePaths
    {
        private final Path projectPath;

        private final Path otherWorkTree;

        private final Path ancestorWorkTree;

        GitSidePaths(Path projectPath, Path otherWorkTree, Path ancestorWorkTree)
        {
            this.projectPath = projectPath;
            this.otherWorkTree = otherWorkTree;
            this.ancestorWorkTree = ancestorWorkTree;
        }

        /**
         * @return the project location, in real form
         */
        Path projectPath()
        {
            return projectPath;
        }

        /**
         * @return the other side's work tree, in real form, or {@code null} when unknown
         */
        Path otherWorkTree()
        {
            return otherWorkTree;
        }

        /**
         * @return the ancestor side's work tree, in real form, or {@code null} when unknown
         */
        Path ancestorWorkTree()
        {
            return ancestorWorkTree;
        }
    }
}
