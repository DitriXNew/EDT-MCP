/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.FileProbe;
import com.ditrix.edt.mcp.server.utils.PathSpelling;

/** Checks command operands against the work tree before consent. */
final class GitOperands
{
    private GitOperands()
    {
    }

    /**
     * Rejects a token that would make git read a file OUTSIDE the repository.
     * <p>
     * Two spellings do that. {@code diff} applies its filesystem-compare form IMPLICITLY when a path
     * lies outside the work tree ({@code --no-index} is refused, but not needed), and several options
     * take a FILE as their value - {@code blame --contents}/{@code -S}, {@code commit -F},
     * {@code ls-files -X}, {@code diff -O}. The blocked-flag list refuses their separated spellings;
     * this guard is the structural backstop for the ATTACHED ones, examining every operand together
     * with the value carried by an option ({@code --opt=value}, and the tail that follows a
     * file-taking letter inside a short cluster).
     * <p>
     * A token is judged by what it could actually READ - refused only when an EXISTING file or
     * directory outside the work tree sits at that path - so revisions ({@code HEAD~1},
     * {@code main..feature}), messages and search strings pass untouched. Past the pathspec
     * {@code --} every token is a path, so one that leaves the work tree is refused outright.
     * <p>
     * Two limits are deliberate. Only the file options git documents are followed into a cluster: an
     * unknown short one that takes a file would be missed rather than guessed at, since guessing
     * means reimplementing git's per-option arity. And an existence check is not atomic with git's
     * open, so a path created or re-pointed in between is not covered - a strict guarantee would need OS-level
     * containment, which is out of scope for a tool the operator enables deliberately.
     *
     * @param argv the validated argument vector ({@code argv[0]} is git, {@code argv[1]} the subcommand)
     * @param workTree the repository work tree
     * @return an actionable error message, or {@code null} when every token stays inside
     */
    static String outsideRepositoryOperand(List<String> argv, File workTree)
    {
        return outsideRepositoryOperand(argv, workTree, FileProbe.SYSTEM);
    }

    /** Seam: {@code probe} answers every filesystem question asked about a token. */
    static String outsideRepositoryOperand(List<String> argv, File workTree, FileProbe probe)
    {
        if (argv.size() < 2)
        {
            return null;
        }
        Path root = repositoryRoot(workTree);
        String subcommand = argv.get(1);
        boolean afterPathspecSeparator = false;
        for (int i = 2; i < argv.size(); i++)
        {
            String token = argv.get(i);
            if (!afterPathspecSeparator && "--".equals(token)) //$NON-NLS-1$
            {
                afterPathspecSeparator = true;
                continue;
            }
            String candidate = afterPathspecSeparator ? token : escapingCandidate(token, subcommand, root, probe);
            if (candidate != null && (!afterPathspecSeparator || escapesRepository(candidate, root, true, true, probe)))
            {
                return "'" + GitRedaction.redactCredentialUrls(candidate) + "' points outside the repository '" + root //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. git would read that file - 'diff' compares it on disk, and options such as " //$NON-NLS-1$
                    + "'blame --contents' or 'commit -F' take it as their value - and this tool governs " //$NON-NLS-1$
                    + "only the project. Pass a path inside the project." //$NON-NLS-1$
                    + attachHint(afterPathspecSeparator || token.startsWith("-") ? null : argv.get(i - 1), token, subcommand); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * When a refused plain token follows a short option whose last letter takes a value, how to pass it as that
     * option's value: attached, as one argument, which git reads as the value and never as a path.
     */
    private static String attachHint(String previous, String token, String subcommand)
    {
        if (previous == null || previous.length() < 2 || previous.charAt(0) != '-' || previous.charAt(1) == '-')
        {
            return ""; //$NON-NLS-1$
        }
        // Attached, the token must become a VALUE: the cluster's first letter that consumes the rest must be its
        // last, and must take a value - a file-taking letter would read the attached token as a file.
        String valueTaking = GitOptions.VALUE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        String fileTaking = GitOptions.FILE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        int first = 1;
        while (first < previous.length() && valueTaking.indexOf(previous.charAt(first)) < 0
            && fileTaking.indexOf(previous.charAt(first)) < 0)
        {
            first++;
        }
        if (first != previous.length() - 1 || fileTaking.indexOf(previous.charAt(first)) >= 0)
        {
            return ""; //$NON-NLS-1$
        }
        return " If it is the value of '" + previous + "' and not a path, attach it to the option as one argument: '" //$NON-NLS-1$ //$NON-NLS-2$
            + GitRedaction.redactCredentialUrls(previous + token) + "'."; //$NON-NLS-1$
    }

    private static Path repositoryRoot(File workTree)
    {
        try
        {
            return workTree.toPath().toRealPath();
        }
        catch (IOException e)
        {
            return workTree.toPath().toAbsolutePath().normalize();
        }
    }

    private static boolean resolvedOutsideRoot(Path candidate, Path root, boolean lexicalToo, FileProbe probe)
        throws IOException
    {
        Path resolved = candidate.isAbsolute() ? candidate : root.resolve(candidate);
        if (lexicalToo && !resolved.normalize().startsWith(root))
        {
            // After the pathspec '--' every token IS a path, so a path that leaves the repository
            // is refused even when nothing is there yet - closing the window in which the file
            // could appear between this check and git opening it.
            return true;
        }
        if (!probe.exists(resolved))
        {
            // Nothing to read: git's implicit --no-index would fail on its own, so this is a
            // revision or a search string, not an escape.
            return false;
        }
        // toRealPath, not normalize: an in-repository symlink or junction ('external' -> /etc)
        // is lexically inside the root while its content lives outside it.
        return !probe.realPath(resolved).startsWith(root);
    }

    /**
     * The part of a token that would make git read OUTSIDE the repository, or {@code null} when none
     * does.
     * <p>
     * An operand is tested as itself; a long option's value after its {@code =}; and, for a short
     * one, the tail that follows a FILE-taking letter of this subcommand ({@code diff -O<order-file>},
     * {@code blame -S<revs-file>}, {@code commit -F<message-file>}, {@code ls-files -X<exclude-file>}),
     * which git accepts inside a cluster ({@code diff -pO<file>} is {@code -p -O <file>}). Testing
     * every suffix instead would reject a legitimate value that merely CONTAINS a path
     * ({@code log -Sfoo/etc/passwd} is a pickaxe string), so the letter is what anchors the scan.
     *
     * @param token the raw token
     * @param subcommand the git subcommand, which decides which letters take a file
     * @param root the canonical repository work tree
     * @return the offending path, or {@code null} when the token stays inside
     */
    static String escapingCandidate(String token, String subcommand, Path root)
    {
        return escapingCandidate(token, subcommand, root, FileProbe.SYSTEM);
    }

    private static String escapingCandidate(String token, String subcommand, Path root, FileProbe probe)
    {
        if (!token.startsWith("-")) //$NON-NLS-1$
        {
            // A plain operand may be a path git opens, so a network one is refused unopened; any other is a path
            // only if it resolves to something real outside the tree.
            return PathSpelling.isNetworkOrDevice(token) || escapesRepository(token, root, false, false, probe)
                ? token : null;
        }
        if (token.startsWith("--")) //$NON-NLS-1$
        {
            int equals = token.indexOf('=');
            String value = equals >= 0 ? token.substring(equals + 1) : ""; //$NON-NLS-1$
            // A long option's value is not necessarily a path ('--grep=//api/v1'): the options that take a file are
            // blocked (GitOptions.BLOCKED_FLAGS), so a network value is left unopened rather than refused.
            if (PathSpelling.isNetworkOrDevice(value))
            {
                return null;
            }
            return escapesRepository(value, root, false, false, probe) ? value : null;
        }
        return escapingShortOption(token, subcommand, root, probe);
    }

    private static String escapingShortOption(String token, String subcommand, Path root, FileProbe probe)
    {
        String fileLetters = GitOptions.FILE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        String valueTaking = GitOptions.VALUE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        for (int i = 1; i < token.length(); i++)
        {
            char c = token.charAt(i);
            if (fileLetters.indexOf(c) >= 0)
            {
                String tail = token.substring(i + 1);
                // This one IS a path: the letter in front of it takes a file.
                return escapesRepository(tail, root, false, true, probe) ? tail : null;
            }
            if (valueTaking.indexOf(c) >= 0)
            {
                // The rest is THIS option's value, not another flag: 'diff -SfooO<path>' searches for
                // the string "fooO<path>", it does not open an order file.
                return null;
            }
        }
        return null;
    }

    /**
     * Whether a candidate path resolves outside {@code root}.
     *
     * @param token the operand to test
     * @param root the canonical repository work tree
     * @param lexicalToo whether a path that leaves the repository is refused even when nothing
     *            exists there yet - true past the pathspec {@code --}, where every token IS a path
     * @param knownPath whether the token is KNOWN to be a path (a file-taking option's value, or an
     *            operand past {@code --}); an ordinary value that merely starts with {@code /} is
     *            not one, and must be judged by what it actually resolves to
     * @return {@code true} when the token is a path that leaves the repository
     */
    private static boolean escapesRepository(String token, Path root, boolean lexicalToo,
        boolean knownPath, FileProbe probe)
    {
        if (token.isEmpty())
        {
            return false;
        }
        if (PathSpelling.isNetworkOrDevice(token))
        {
            // Callers pass only a token that may be a path: a network or device one is refused unopened.
            return true;
        }
        char first = token.charAt(0);
        boolean rootRelative = first == '/' || first == '\\';
        try
        {
            Path candidate = Paths.get(token);
            if (rootRelative && !candidate.isAbsolute() && knownPath)
            {
                // Windows: '/etc/passwd' is not absolute for Java, but git resolves it against a root
                // of its own (the MSYS prefix) - a location outside this repository either way, and
                // one this JVM cannot test for existence. Only for a token that IS a path: an
                // ordinary value may start with '/' ('log --grep=/api/v1/users', a commit message
                // "/fix search") and reads nothing.
                return true;
            }
            return resolvedOutsideRoot(candidate, root, lexicalToo, probe);
        }
        catch (InvalidPathException e)
        {
            // Not a filesystem path at all (a revision such as 'main..feature'): nothing to escape.
            return rootRelative;
        }
        catch (IOException e)
        {
            // The path exists but cannot be canonicalized - refuse rather than guess.
            return true;
        }
    }
}
