/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.git.GitJobAnswer;


/** A parsed and validated git invocation. No repository is opened until validation succeeds. */
public final class GitCommand
{
    private static final String MERGE = "merge"; //$NON-NLS-1$

    /** MCP tool name. */
    public static final String NAME = "git"; //$NON-NLS-1$

    public static final String KEY_COMMAND = "command"; //$NON-NLS-1$
    public static final String KEY_EXIT_CODE = "exitCode"; //$NON-NLS-1$
    public static final String KEY_OUTPUT = "output"; //$NON-NLS-1$
    public static final String KEY_TRUNCATED = "truncated"; //$NON-NLS-1$

    /**
     * Upper bound on the command STRING. Everything reflected back - the rejection text, the echoed
     * {@code command}, the consent preview - is derived from it, so an unbounded one would let a
     * multi-megabyte argument flood the response, the log and the consent dialog.
     */
    static final int MAX_COMMAND_CHARS = 4_000;

    /** The subcommand that creates a repository in the project folder (#934). */
    static final String INIT = "init"; //$NON-NLS-1$

    /** The subcommand that copies a remote repository into a new directory (#934). */
    static final String CLONE = "clone"; //$NON-NLS-1$

    /**
     * The git subcommands the parser accepts - a minimal dev-loop + inspection set. Anything else is
     * rejected with an actionable error (extend deliberately). Deliberately EXCLUDED: {@code config}
     * (sets {@code core.sshCommand} / aliases = arbitrary exec), {@code clean} / {@code gc} /
     * {@code reset} (irrecoverable data loss), {@code filter-branch} / {@code submodule} /
     * {@code worktree} / {@code daemon} / {@code credential}.
     * <p>
     * {@code init} is IN, on its own terms (#934): it is the one subcommand that runs where there is
     * NO repository yet, so it takes the project's own folder instead of a resolved repository
     * ({@link GitInit#executeInit}), refuses a project that already belongs to one, and accepts only the
     * narrow grammar of {@link GitInit#checkInitGrammar}.
     * <p>
     * {@code clone} is IN on its own terms too (#934): it takes no project at all - the target is its
     * directory operand, judged by {@link GitCloneTarget} - accepts only the grammar of
     * {@link GitCloneGrammar#checkCloneGrammar}, and runs as a background job ({@link GitClone#executeClone}).
     */
    static final Set<String> ALLOWED_SUBCOMMANDS = Set.of(
        "status", "diff", "log", "show", "blame", "ls-files", "rev-parse", "describe", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ // NOSONAR git subcommand, not the KEY_STATUS result key
        "add", "restore", "commit", "stash", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "fetch", "pull", "push", MERGE, "cherry-pick", "revert", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "branch", "checkout", "switch", "tag", "remote", INIT, CLONE); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /** The result key naming the directory a clone went into. */
    public static final String KEY_DIRECTORY = "directory"; //$NON-NLS-1$

    /** The result key of the background job a command runs in. */
    public static final String KEY_JOB_ID = GitJobAnswer.KEY_JOB_ID;

    /** The result key of that job's state: {@code running}, {@code done}, {@code failed}, {@code cancelled}. */
    public static final String KEY_STATUS = GitJobAnswer.KEY_STATUS;

    /** The result key of what EDT's git integration cannot use in a fresh clone. */
    public static final String KEY_WARNINGS = "warnings"; //$NON-NLS-1$

    /** The result key saying whether a failed clone was taken back. */
    public static final String KEY_CLEANED_UP = "cleanedUp"; //$NON-NLS-1$

    /** The result key that carries what to do after a successful {@code init}. */
    public static final String KEY_NEXT_STEP = GitJobAnswer.KEY_NEXT_STEP;

    /**
     * Subcommands whose {@code -s} is the short spelling of {@code --strategy} (a PROGRAM name).
     * NOT {@code cherry-pick} / {@code revert}: there {@code -s} is {@code --signoff}, which is
     * harmless - their {@code --strategy} is blocked by the long-option list like everywhere else.
     */
    private static final Set<String> STRATEGY_SUBCOMMANDS =
        Set.of(MERGE, "pull"); //$NON-NLS-1$

    /**
     * Subcommands whose {@code -F} is the short spelling of {@code --file} (read the message from a
     * file). Scoped, because {@code -F} means {@code --fixed-strings} for {@code log}, which is
     * legitimate.
     */
    private static final Set<String> MESSAGE_FILE_SUBCOMMANDS =
        Set.of("commit", "tag", MERGE); //$NON-NLS-1$ //$NON-NLS-2$

    private final List<String> argv;

    public GitCommand(String command) throws CommandRejectedException
    {
        argv = parseCommand(command);
    }

    public boolean requiresProject()
    {
        return !CLONE.equals(argv.get(1));
    }

    /**
     * Runs the command.
     *
     * @param projectName the addressed project, or {@code null} for {@code clone}
     * @param waitSeconds the per-call wait of a command that runs as a job (a clone, {@link GitRepositoryJobs})
     * @return the result JSON
     */
    public String execute(String projectName, int waitSeconds)
    {
        // The one argument holds several operands: each parsed operand is a caller value, kept whole.
        LocationScrubber.keepAsCaller(argv.subList(1, argv.size()));
        return switch (argv.get(1))
        {
            case CLONE -> LocationScrubber.scrubAnswer(new GitClone().executeClone(projectName, argv, waitSeconds));
            case INIT -> GitInit.executeInit(projectName, argv);
            default -> GitRepositoryCommand.execute(projectName, argv, waitSeconds);
        };
    }

    // ==================== parser (security-critical) ====================

    /**
     * Parses a shell-style git command string into a clean argument vector {@code [git, <subcommand>,
     * ...]}, rejecting anything outside the safe contract. Package-visible for direct unit testing.
     *
     * @param command the user-supplied command string
     * @return the argv to execute (always starts with {@code git})
     * @throws CommandRejectedException when the command is empty, unbalanced-quoted, uses a blocked
     *             exec-flag, leads with an option instead of a subcommand, or names a non-whitelisted
     *             subcommand
     */
    static List<String> parseCommand(String command) throws CommandRejectedException
    {
        if (command != null && command.length() > MAX_COMMAND_CHARS)
        {
            throw new CommandRejectedException("The command is longer than " + MAX_COMMAND_CHARS //$NON-NLS-1$
                + " characters. Everything this tool reports back is derived from it (the echoed " //$NON-NLS-1$
                + "command, errors, the consent preview), so send a shorter one."); //$NON-NLS-1$
        }
        List<String> tokens = tokenize(command);
        if (!tokens.isEmpty() && "git".equals(tokens.get(0))) //$NON-NLS-1$
        {
            tokens = tokens.subList(1, tokens.size());
        }
        if (tokens.isEmpty())
        {
            throw new CommandRejectedException("Empty git command. Provide a subcommand, e.g. 'status', " //$NON-NLS-1$
                + "'diff', 'commit -m \"msg\"', 'push origin main'."); //$NON-NLS-1$
        }
        validateArguments(tokens);
        validateSubcommand(tokens);
        List<String> argv = new ArrayList<>(tokens.size() + 1);
        argv.add("git"); //$NON-NLS-1$
        argv.addAll(tokens);
        return argv;
    }

    private static void validateSubcommand(List<String> tokens) throws CommandRejectedException
    {
        String subcommand = tokens.get(0);
        if (subcommand.startsWith("-")) //$NON-NLS-1$
        {
            throw new CommandRejectedException("Expected a git subcommand first, but got the option '" //$NON-NLS-1$
                + safeToken(subcommand)
                + "'. Global options (e.g. -c / -C) are not accepted; start with a subcommand " //$NON-NLS-1$
                + "such as 'status' or 'commit'."); //$NON-NLS-1$
        }
        if (!ALLOWED_SUBCOMMANDS.contains(subcommand))
        {
            throw new CommandRejectedException("git subcommand '" //$NON-NLS-1$
                + GitRedaction.redactCredentialUrls(subcommand) + "' is not supported. " //$NON-NLS-1$
                + "Supported: " + String.join(", ", new TreeSet<>(ALLOWED_SUBCOMMANDS)) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (INIT.equals(subcommand))
        {
            GitInit.checkInitGrammar(tokens.subList(1, tokens.size()));
        }
        if (CLONE.equals(subcommand))
        {
            GitCloneGrammar.checkCloneGrammar(tokens.subList(1, tokens.size()));
        }
    }

    private static void validateArguments(List<String> tokens)
        throws CommandRejectedException
    {
        String subcommand = tokens.get(0);
        // Fail-closed: scan EVERY token for a denied flag - NOT stopping at a "--", because git may
        // consume a standalone "--" as the value of a preceding option (e.g. 'fetch --server-option --'),
        // leaving a later "--<blocked>" still parsed as an option. Over-rejecting a positional operand
        // that merely looks like a denied flag is the safe trade.
        // A credential URL only matters where git can turn the token into a REMOTE. Restricting the
        // scan to those subcommands is what keeps a legitimate value - a commit message or a
        // 'log -S<text>' / '--grep=' search string that merely contains a URL - from being refused.
        // The remote-URL guards (credential URL, transport helper, unsafe scheme) run only where a
        // token can actually BECOME a remote. Elsewhere such a string is ordinary text - a commit
        // message may legitimately carry 'vscode://file/...' or an 'ext::' prefix, and rejecting it
        // would be a false alarm about a value git never resolves.
        // A clone's URL operand becomes the new repository's remote: the same guards apply to it.
        boolean scanUrls = GitRemoteCheck.REMOTE_SUBCOMMANDS.contains(subcommand) || CLONE.equals(subcommand);
        boolean scanMessageFile = MESSAGE_FILE_SUBCOMMANDS.contains(subcommand);
        // The SHORT spellings of the file-reading options, each meaningful only for one subcommand:
        // 'blame -S <revs-file>' and 'ls-files -X <exclude-file>'. Both letters mean something else
        // elsewhere ('log -S' is the pickaxe, 'merge -X' a strategy option), so they are scoped.
        // '-s' is the short --strategy for the merge-like subcommands; elsewhere ('log -s',
        // 'show -s') it means --no-patch, which is harmless.
        boolean scanStrategy = STRATEGY_SUBCOMMANDS.contains(subcommand);
        String shortFileFlag = null;
        if ("blame".equals(subcommand)) //$NON-NLS-1$
        {
            shortFileFlag = "-S"; //$NON-NLS-1$
        }
        else if ("ls-files".equals(subcommand)) //$NON-NLS-1$
        {
            shortFileFlag = "-X"; //$NON-NLS-1$
        }
        for (String token : tokens)
        {
            // A URL can arrive as an option's VALUE ('--repo=https://host/r.git'), and the scheme
            // pattern is anchored, so every URL guard runs on the value rather than the raw token.
            String urlCandidate = GitRemoteArgument.urlCandidateOf(token);
            if (scanUrls)
            {
                GitRemoteArgument.checkRemoteCharacters(urlCandidate);
            }
            GitOptions.checkBlockedOption(token, subcommand);
            if (scanUrls)
            {
                GitRemoteArgument.checkTransport(urlCandidate);
            }
            if (scanMessageFile)
            {
                GitOptions.checkMessageSource(token, subcommand);
            }
            checkShortOptions(token, subcommand, scanStrategy, shortFileFlag);
            if (scanUrls)
            {
                GitRemoteArgument.checkRemoteCredentials(token, urlCandidate);
            }
        }
    }

    private static void checkShortOptions(String token, String subcommand, boolean scanStrategy,
        String shortFileFlag)
        throws CommandRejectedException
    {
        if (scanStrategy && GitOptions.selectsStrategy(token, subcommand))
        {
            // Any single-dash token carrying 's', not just a leading '-s': git reads '-nspwn' as
            // '-n -s pwn'. Telling a clustered FLAG from a letter inside an attached value would
            // mean reimplementing git's per-subcommand option arity, so the whole cluster is
            // refused - pass the message separately (-m "...") if that is what carried the 's'.
            throw new CommandRejectedException("This command can select a merge STRATEGY ('-s', " //$NON-NLS-1$
                + "possibly inside a cluster such as '-ns'), which git runs as the program " //$NON-NLS-1$
                + "'git-<strategy>' from PATH - this tool does not run arbitrary programs. Drop " //$NON-NLS-1$
                + "'-s' (git's default strategy needs no flag) and pass any message as a " //$NON-NLS-1$
                + "separate -m \"...\" argument."); //$NON-NLS-1$
        }
        if (shortFileFlag != null && GitOptions.clusterCarries(token, shortFileFlag.charAt(1), subcommand))
        {
            throw new CommandRejectedException("This command carries '" + shortFileFlag //$NON-NLS-1$
                + "', which takes a FILE whose contents git reports back, so the option is " //$NON-NLS-1$
                + "refused whatever the path (a cluster such as '-w" + shortFileFlag.charAt(1) //$NON-NLS-1$
                + "<file>' carries it too) - drop it; read a BSL module of the project with read_module_source " //$NON-NLS-1$
                + "by its fqn and moduleType."); //$NON-NLS-1$
        }
    }

    /**
     * A token safe to quote back in an error: the option NAME without its attached value.
     * <p>
     * A refused command can carry a secret in that value
     * ({@code --config=http.extraHeader=Authorization:Bearer <token>}, a credential URL on
     * {@code --upload-pack=...}), and the error text travels back to the client, into the model's
     * context and into client logs. The name alone is what makes the message actionable, so
     * the value is dropped rather than reflected.
     *
     * @param token the rejected token
     * @return the option name with its value replaced, or the token itself when it carries none
     */
    static String safeToken(String token)
    {
        if (token.length() > 2 && token.charAt(0) == '-' && token.charAt(1) != '-')
        {
            // A SHORT option carries its value attached, and that value may itself contain an '='
            // ('-FBearer_s3cret=x'), so the cut has to happen HERE, before any '=' is looked for.
            return token.substring(0, 2) + "***"; //$NON-NLS-1$
        }
        int equals = token.indexOf('=');
        if (equals >= 0)
        {
            return token.substring(0, equals + 1) + "***"; //$NON-NLS-1$
        }
        return token;
    }

    /**
     * Splits a command string into tokens, honouring single and double quotes (which group whitespace,
     * e.g. a commit message) and are then stripped. NOT a shell: no variable expansion, no metacharacter
     * handling, no backslash escapes - metacharacters are ordinary literals (the command is executed via
     * an argument vector, never a shell). Package-visible for direct unit testing.
     *
     * @param command the command string
     * @return the tokens (never {@code null})
     * @throws CommandRejectedException on an unbalanced quote
     */
    static List<String> tokenize(String command) throws CommandRejectedException
    {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inToken = false;
        int i = 0;
        while (i < command.length())
        {
            char c = command.charAt(i);
            if (c == '\'' || c == '"')
            {
                // There is no shell expansion or escape syntax. Only a matching quote ends the span.
                int end = command.indexOf(c, i + 1);
                if (end < 0)
                {
                    throw new CommandRejectedException("Unbalanced quote in the git command."); //$NON-NLS-1$
                }
                current.append(command, i + 1, end);
                i = end;
                inToken = true; // An empty quoted string still counts as one argument.
            }
            else if (Character.isWhitespace(c))
            {
                if (inToken)
                {
                    tokens.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
            }
            else
            {
                current.append(c);
                inToken = true;
            }
            i++;
        }
        if (inToken)
        {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /** Thrown by the parser when a command is outside the safe contract; its message is the tool error. */
    public static final class CommandRejectedException extends Exception
    {
        private static final long serialVersionUID = 1L;

        CommandRejectedException(String message)
        {
            super(message);
        }
    }
}
