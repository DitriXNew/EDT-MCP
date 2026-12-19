/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.util.Map;
import java.util.Set;

/** Blocked options, short option clusters and file-taking flags shared by the parser and operand checks. */
final class GitOptions
{
    private static final String COMMIT = "commit"; //$NON-NLS-1$

    private GitOptions()
    {
    }

    /**
     * Long options that could make git execute an arbitrary program or operate on a different
     * repository, rejected wherever they appear (by exact value or as a {@code <flag>=<value>} prefix):
     * the {@code --upload-pack} / {@code --receive-pack} / {@code --exec} remote/step-program options and
     * the {@code --config} / {@code --config-env} inline-config (can set {@code core.sshCommand}) and the
     * {@code --git-dir} / {@code --work-tree} / {@code --exec-path} / {@code --namespace} repository
     * redirections; plus {@code --ext-diff} (runs the configured external diff driver), {@code --output}
     * ({@code git diff --output=<file>} writes an arbitrary file) and {@code --help} (spawns the man
     * viewer). These are all long flags that are never a legitimate flag of a whitelisted SUBcommand in
     * a way we want to allow, so blocking them everywhere has no false positives. The short {@code -c} /
     * {@code -C}
     * globals are NOT in this set (they are legitimate subcommand flags, e.g. {@code commit -c} /
     * {@code branch -C}); their dangerous global form is instead rejected by the rule that the first
     * token must be a bare subcommand, so no global option can precede it. {@code rebase} (whose
     * {@code --exec}/{@code -x} runs a command per step) is deliberately omitted from the whitelist.
     */
    static final Set<String> BLOCKED_FLAGS = Set.of(
        "--upload-pack", "--receive-pack", "--exec", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "--config", "--config-env", //$NON-NLS-1$ //$NON-NLS-2$
        "--git-dir", "--work-tree", "--exec-path", "--namespace", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "--ext-diff", "--textconv", "--output", "--help", "--no-index", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        // Options that take an ARBITRARY FILE as their operand on an otherwise allowlisted
        // subcommand: 'blame --contents <file>' prints that file's lines, and 'commit/tag/merge
        // --file <file>' copies it into the message, where 'log' reads it straight back out. The
        // diff-operand guard cannot see these - the path is an option VALUE, not an operand.
        "--contents", "--file", "--template", "--pathspec-from-file", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "--ignore-revs-file", "--exclude-from", //$NON-NLS-1$ //$NON-NLS-2$
        // 'diff/log/show --orderfile=<file>' reads that file; the short '-O<file>' stays, checked for containment.
        "--orderfile", //$NON-NLS-1$
        // A merge strategy is a PROGRAM: git runs 'git-<strategy>' from PATH, so '-s pwn' is an
        // arbitrary-program option in the same class as --upload-pack. The default strategy needs no
        // flag, so refusing the option costs nothing here. ('-X'/--strategy-option only configures
        // the built-in strategy and stays allowed.)
        "--strategy", //$NON-NLS-1$
        // --exclude-per-directory is resolved by git RELATIVE TO EVERY DIRECTORY it walks, so
        // '../../secret.rules' escapes the work tree from a nested one - the containment check can
        // only resolve against the root.
        "--exclude-per-directory", //$NON-NLS-1$
        // --encoding=UTF-16 (or any non-UTF-8) makes git emit bytes this tool decodes as UTF-8, so a
        // credential in the output no longer looks like a URL to the redaction and passes through.
        "--encoding"); //$NON-NLS-1$

    static void checkBlockedOption(String token, String subcommand)
        throws GitCommand.CommandRejectedException
    {
        // 'rev-parse --git-dir' just PRINTS the resolved .git path - it redirects nothing, and
        // it is the documented way to ask where the repository is. Only the exact spelling, and
        // only for that subcommand; '--git-dir=<path>' stays blocked everywhere.
        boolean revParseGitDir = "rev-parse".equals(subcommand) && "--git-dir".equals(token); //$NON-NLS-1$ //$NON-NLS-2$
        if (!revParseGitDir && isBlockedFlag(token))
        {
            throw new GitCommand.CommandRejectedException("The option '" + GitCommand.safeToken(token) //$NON-NLS-1$
                + "' is not allowed: it could make " //$NON-NLS-1$
                + "git run an arbitrary program, read/write files outside the repository, or operate on " //$NON-NLS-1$
                + "a different repository. Remove it and retry."); //$NON-NLS-1$
        }
    }

    static void checkMessageSource(String token, String subcommand)
        throws GitCommand.CommandRejectedException
    {
        if (clusterCarries(token, 'F', subcommand)
            || (COMMIT.equals(subcommand) && clusterCarries(token, 't', subcommand)))
        {
            throw new GitCommand.CommandRejectedException("This command carries '-F' (or 'commit -t'), " //$NON-NLS-1$
                + "which reads the message or its template from a FILE and would copy a file " //$NON-NLS-1$
                + "this tool does not govern into the repository. Pass the message inline with " //$NON-NLS-1$
                + "-m instead."); //$NON-NLS-1$
        }
    }

    /**
     * @return {@code true} when {@code token} is a blocked long flag - by exact name, its
     *         {@code --flag=value} form, OR an <b>abbreviation</b> of one. Git resolves any unambiguous
     *         prefix of a long option (so {@code --upload-pa} means {@code --upload-pack}); we therefore
     *         reject any {@code --<opt>} whose {@code <opt>} is a prefix of a blocked flag's name. Only
     *         {@code --} long options are inspected (the dangerous global {@code -c}/{@code -C} shorts are
     *         already rejected by the rule that the first token must be a bare subcommand).
     */
    private static boolean isBlockedFlag(String token)
    {
        if (!token.startsWith("--") || token.length() <= 2) //$NON-NLS-1$
        {
            return false;
        }
        int eq = token.indexOf('=');
        String opt = (eq >= 0 ? token.substring(2, eq) : token.substring(2)); // option name without "--"/"=value"
        if (opt.isEmpty())
        {
            return false;
        }
        for (String flag : BLOCKED_FLAGS)
        {
            if (flag.startsWith(opt, 2)) // opt is a (possibly full) prefix of this blocked long flag
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The short options that take a FILE for the subcommands whose operands are scanned:
     * {@code diff -O<order-file>}, {@code blame -S<revs-file>}, {@code commit}/{@code tag}/
     * {@code merge -F<message-file>}, {@code ls-files -X<exclude-file>}. Their separated spellings
     * are refused outright by the parser; this map is what finds the value ATTACHED inside a cluster.
     */
    static final Map<String, String> FILE_TAKING_SHORT_OPTIONS = Map.of(
        "diff", "O", //$NON-NLS-1$ //$NON-NLS-2$
        "log", "O", //$NON-NLS-1$ //$NON-NLS-2$
        "show", "O", //$NON-NLS-1$ //$NON-NLS-2$
        "blame", "S", //$NON-NLS-1$ //$NON-NLS-2$
        COMMIT, "Ft", //$NON-NLS-1$
        "tag", "F", //$NON-NLS-1$ //$NON-NLS-2$
        "merge", "F", //$NON-NLS-1$ //$NON-NLS-2$
        "ls-files", "X"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * The short options that consume the REST of their cluster as a value, PER SUBCOMMAND - the same
     * letter differs: {@code -c} takes a commit for {@code commit} but is the value-less
     * {@code --cached} for {@code ls-files} and {@code blame}, and {@code -n} is a line count for
     * {@code tag} but {@code --no-stat} for {@code merge}. A cluster scan stops at one of these,
     * because everything after it is that option's value rather than another flag.
     * <p>
     * Only the subcommands whose clusters are scanned appear here; an unlisted one stops at nothing,
     * which errs toward refusing a cluster rather than letting a file/strategy option through.
     */
    static final Map<String, String> VALUE_TAKING_SHORT_OPTIONS = Map.of(
        "diff", "SGlU", //$NON-NLS-1$ //$NON-NLS-2$
        "log", "SGLnU", //$NON-NLS-1$ //$NON-NLS-2$
        "show", "SGU", //$NON-NLS-1$ //$NON-NLS-2$
        COMMIT, "mcCuSt", //$NON-NLS-1$
        "tag", "mnu", //$NON-NLS-1$ //$NON-NLS-2$
        "merge", "mXS", //$NON-NLS-1$ //$NON-NLS-2$
        "pull", "XSjor", //$NON-NLS-1$ //$NON-NLS-2$
        "blame", "LCM", //$NON-NLS-1$ //$NON-NLS-2$
        "ls-files", "x"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Whether a single-dash token can carry {@code -s} (the strategy PROGRAM) for a merge-like
     * subcommand. The cluster is read left to right and STOPS at the first letter that takes a value
     * ({@code -m} a message, {@code -X} a strategy option): everything after it is that value, not
     * more flags, so {@code merge -Xours} and {@code merge -mfixes} stay accepted while
     * {@code merge -nspwn} (git reads {@code -n -s pwn}) does not.
     *
     * @param token the token to inspect
     * @return {@code true} when the token can select a strategy
     */
    static boolean selectsStrategy(String token, String subcommand)
    {
        return clusterCarries(token, 's', subcommand);
    }

    /**
     * Whether a single-dash token carries {@code flag} as an OPTION - including inside a cluster
     * ({@code -qF<file>} is {@code -q -F <file>}).
     * <p>
     * The cluster is read left to right and STOPS at the first letter that takes a value
     * ({@link #VALUE_TAKING_SHORT_OPTIONS}): everything after such a letter is that value, not more
     * flags, so {@code merge -Xours}, {@code commit -mfixes} and {@code tag -mFine} are not mistaken
     * for it. Telling every value-taking letter of every subcommand apart would mean reimplementing
     * git's option arity; this short list covers the ones that can precede a file/strategy flag in
     * the subcommands where those flags exist, and an unexpected cluster is refused rather than
     * silently allowed.
     *
     * @param token the token to inspect
     * @param flag the option letter to look for
     * @param subcommand the git subcommand, which decides which letters take a value
     * @return {@code true} when the token can carry that option
     */
    static boolean clusterCarries(String token, char flag, String subcommand)
    {
        if (token.length() < 2 || token.charAt(0) != '-' || token.charAt(1) == '-')
        {
            return false;
        }
        String valueTaking = VALUE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        for (int i = 1; i < token.length(); i++)
        {
            char c = token.charAt(i);
            if (c == flag)
            {
                return true;
            }
            if (valueTaking.indexOf(c) >= 0)
            {
                return false;
            }
        }
        return false;
    }
}
