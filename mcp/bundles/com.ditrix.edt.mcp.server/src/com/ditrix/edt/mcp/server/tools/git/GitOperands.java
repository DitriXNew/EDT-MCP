/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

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
            String candidate = afterPathspecSeparator ? token : escapingCandidate(token, subcommand, root);
            if (candidate != null && (!afterPathspecSeparator || escapesRepository(candidate, root, true, true)))
            {
                return "'" + GitRedaction.redactCredentialUrls(candidate) + "' points outside the repository '" + root //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. git would read that file - 'diff' compares it on disk, and options such as " //$NON-NLS-1$
                    + "'blame --contents' or 'commit -F' take it as their value - and this tool governs " //$NON-NLS-1$
                    + "only the project. Pass a path inside the project."; //$NON-NLS-1$
            }
        }
        return null;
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

    private static boolean resolvedOutsideRoot(Path candidate, Path root, boolean lexicalToo)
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
        if (!Files.exists(resolved))
        {
            // Nothing to read: git's implicit --no-index would fail on its own, so this is a
            // revision or a search string, not an escape.
            return false;
        }
        // toRealPath, not normalize: an in-repository symlink or junction ('external' -> /etc)
        // is lexically inside the root while its content lives outside it.
        return !resolved.toRealPath().startsWith(root);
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
        if (!token.startsWith("-")) //$NON-NLS-1$
        {
            // A plain operand: a path only if it resolves to something real outside the tree.
            return escapesRepository(token, root, false, false) ? token : null;
        }
        if (token.startsWith("--")) //$NON-NLS-1$
        {
            int equals = token.indexOf('=');
            String value = equals >= 0 ? token.substring(equals + 1) : ""; //$NON-NLS-1$
            // A long option's value is not necessarily a path either ('--grep=/api/v1').
            return escapesRepository(value, root, false, false) ? value : null;
        }
        return escapingShortOption(token, subcommand, root);
    }

    private static String escapingShortOption(String token, String subcommand, Path root)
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
                return escapesRepository(tail, root, false, true) ? tail : null;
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
        boolean knownPath)
    {
        if (token.isEmpty())
        {
            return false;
        }
        if (PathSpelling.isNetworkOrDevice(token))
        {
            // A network share or device path is refused by its spelling: testing it would open a connection.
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
            return resolvedOutsideRoot(candidate, root, lexicalToo);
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
