/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The restricted options, source URL and destination accepted by clone. */
final class GitCloneGrammar
{
    private GitCloneGrammar()
    {
    }

    /** A {@code git clone} command, parsed: its two operands. */
    static final class CloneCommand
    {
        private final String url;
        private final String directory;
        private final int directoryIndex;

        CloneCommand(String url, String directory, int directoryIndex)
        {
            this.url = url;
            this.directory = directory;
            this.directoryIndex = directoryIndex;
        }

        /** @return the remote URL */
        String url()
        {
            return url;
        }

        /** @return the target directory, as spelled */
        String directory()
        {
            return directory;
        }

        /** @return the directory's index among the tokens after {@code clone} */
        int directoryIndex()
        {
            return directoryIndex;
        }
    }

    /** The {@code git clone} long options that take no value. */
    private static final Set<String> CLONE_FLAGS = Set.of("--quiet", "--single-branch", "--no-checkout"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** The {@code git clone} long options that take one. */
    private static final Set<String> CLONE_VALUE_OPTIONS = Set.of("--branch", "--depth", "--filter", "--origin"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * Refuses anything in a {@code git clone} command outside its allow-list, and returns the two
     * operands. An ALLOW-list, like {@code init}'s: most of {@code clone}'s options would make the clone
     * something else - a repository that borrows another's objects ({@code --reference*},
     * {@code --shared}, {@code --local}), one whose git directory lives elsewhere
     * ({@code --separate-git-dir}), no work tree at all ({@code --bare}, {@code --mirror}), more
     * repositories from URLs nobody checked ({@code --recurse-submodules}), configuration written into
     * the new repository ({@code -c} / {@code --config}, which can set {@code core.sshCommand}) or a
     * program run on the remote side ({@code -u} / {@code --upload-pack}, {@code --template}).
     * <p>
     * Accepted, spelled in full: {@code -q}/{@code --quiet}, {@code -n}/{@code --no-checkout},
     * {@code --single-branch}, {@code -b}/{@code --branch <name>}, {@code --depth <n>},
     * {@code --filter <spec>}, {@code -o}/{@code --origin <name>} - a value attached with {@code =} or as
     * the next token, the short ones also clustered ({@code -qb main}, {@code -bmain}) the way git reads
     * them - and {@code --}. Then exactly two operands: the URL ({@link GitRemoteArgument#checkCloneUrl}) and an ABSOLUTE
     * directory without {@code .} or {@code ..} segments, so the path judged is the path git uses.
     *
     * @param args the tokens after {@code clone}
     * @return the parsed operands
     * @throws GitCommand.CommandRejectedException naming the token and what is accepted instead
     */
    static CloneCommand checkCloneGrammar(List<String> args) throws GitCommand.CommandRejectedException
    {
        List<Integer> operands = new ArrayList<>();
        boolean endOfOptions = false;
        int i = 0;
        while (i < args.size())
        {
            String token = args.get(i);
            if (endOfOptions || !token.startsWith("-") || "-".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                operands.add(Integer.valueOf(i));
            }
            else if ("--".equals(token)) //$NON-NLS-1$
            {
                endOfOptions = true;
            }
            else
            {
                i = token.startsWith("--") ? checkLongOption(token, args, i) : checkCloneCluster(token, args, i); //$NON-NLS-1$
            }
            i++;
        }
        if (operands.size() != 2)
        {
            throw new GitCommand.CommandRejectedException("'git clone' takes exactly two operands here, the URL and an " //$NON-NLS-1$
                + "absolute target directory: 'clone <url> <directory>', e.g. 'clone " //$NON-NLS-1$
                + "https://example.com/team/repo.git C:\\work\\repo'. Got " + operands.size() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String url = args.get(operands.get(0).intValue());
        GitRemoteArgument.checkCloneUrl(url);
        int directoryIndex = operands.get(1).intValue();
        String directory = args.get(directoryIndex);
        checkCloneDirectory(directory);
        return new CloneCommand(url, directory, directoryIndex);
    }

    private static int checkLongOption(String token, List<String> args, int index)
        throws GitCommand.CommandRejectedException
    {
        int eq = token.indexOf('=');
        String name = eq > 0 ? token.substring(0, eq) : token;
        if (CLONE_FLAGS.contains(name))
        {
            if (eq > 0)
            {
                throw new GitCommand.CommandRejectedException("The option '" + name //$NON-NLS-1$
                    + "' of 'git clone' takes no value. Drop the '=...' part."); //$NON-NLS-1$
            }
            return index;
        }
        if (!CLONE_VALUE_OPTIONS.contains(name))
        {
            throw cloneOptionRefused(GitCommand.safeToken(name));
        }
        if (eq > 0)
        {
            GitCloneOptions.checkCloneValue(name, token.substring(eq + 1));
            return index;
        }
        return checkNextValue(name, args, index);
    }

    private static int checkNextValue(String option, List<String> args, int index)
        throws GitCommand.CommandRejectedException
    {
        int next = index + 1;
        GitCloneOptions.checkCloneValue(option, next < args.size() ? args.get(next) : null);
        return next;
    }

    /**
     * One short-option cluster of {@code git clone}: any of {@code q} and {@code n}, then optionally
     * {@code b} or {@code o}, whose value is the rest of the cluster or, when that is empty, the next
     * token.
     *
     * @return the index of the last token consumed
     */
    private static int checkCloneCluster(String token, List<String> args, int index)
        throws GitCommand.CommandRejectedException
    {
        for (int c = 1; c < token.length(); c++)
        {
            char letter = token.charAt(c);
            if (letter == 'q' || letter == 'n')
            {
                continue;
            }
            if (letter == 'b' || letter == 'o')
            {
                String option = letter == 'b' ? "--branch" : "--origin"; //$NON-NLS-1$ //$NON-NLS-2$
                String attached = token.substring(c + 1);
                if (!attached.isEmpty())
                {
                    GitCloneOptions.checkCloneValue(option, attached);
                    return index;
                }
                return checkNextValue(option, args, index);
            }
            throw cloneOptionRefused("-" + letter); //$NON-NLS-1$
        }
        return index;
    }

    /** Refuses a target directory that is not absolute or carries {@code .} / {@code ..} segments. */
    private static void checkCloneDirectory(String directory) throws GitCommand.CommandRejectedException
    {
        Path path;
        try
        {
            path = Paths.get(directory);
        }
        catch (InvalidPathException e)
        {
            throw new GitCommand.CommandRejectedException("The clone target '" + GitCommand.safeToken(directory) //$NON-NLS-1$
                + "' is not a valid path on this machine (" + e.getReason() + ")."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!path.isAbsolute())
        {
            throw new GitCommand.CommandRejectedException("The clone target must be an ABSOLUTE directory path (e.g. " //$NON-NLS-1$
                + "'C:\\work\\repo' or '/home/me/work/repo'), so it is clear where the repository lands; got '" //$NON-NLS-1$
                + GitCommand.safeToken(directory) + "'."); //$NON-NLS-1$
        }
        for (Path segment : path)
        {
            String name = segment.toString();
            if (".".equals(name) || "..".equals(name)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                throw new GitCommand.CommandRejectedException("The clone target must not contain '.' or '..' segments: " //$NON-NLS-1$
                    + "spell the directory out, so the path checked is the path git uses."); //$NON-NLS-1$
            }
        }
    }

    private static GitCommand.CommandRejectedException cloneOptionRefused(String option)
    {
        return new GitCommand.CommandRejectedException("The option '" + option + "' is not accepted for 'git clone'. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Accepted, spelled in full: -q/--quiet, -n/--no-checkout, --single-branch, -b/--branch <name>, " //$NON-NLS-1$
            + "--depth <n>, --filter <spec>, -o/--origin <name>. Refused among others: -c/--config (writes " //$NON-NLS-1$
            + "configuration such as core.sshCommand into the new repository), -u/--upload-pack and " //$NON-NLS-1$
            + "--template (run programs), --bare, --mirror and --separate-git-dir (no work tree in the " //$NON-NLS-1$
            + "directory), --reference, --shared and --local (borrow another repository's objects), " //$NON-NLS-1$
            + "--recurse-submodules (more repositories from URLs nobody checked)."); //$NON-NLS-1$
    }
}
