/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.util.regex.Pattern;

import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

/** Checks the values accepted for both short and long clone options. */
final class GitCloneOptions
{
    private GitCloneOptions()
    {
    }

    /** git's documented filter-spec forms a clone accepts; {@code sparse:} and {@code combine:} are not among them. */
    private static final Pattern CLONE_FILTER = Pattern.compile(
        "blob:none|blob:limit=\\d++[kKmMgG]?+|tree:\\d++|object:type=(?:blob|tree|commit|tag)"); //$NON-NLS-1$

    /** Refuses a missing or malformed value of a value-taking clone option. */
    static void checkCloneValue(String option, String value) throws GitCommand.CommandRejectedException
    {
        if (value == null || value.isEmpty() || value.startsWith("-")) //$NON-NLS-1$
        {
            throw new GitCommand.CommandRejectedException("'git clone " + option + "' needs a value right after it " //$NON-NLS-1$ //$NON-NLS-2$
                + "(e.g. '" + option + "=" + exampleValue(option) + "'); it must not start with '-'."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        switch (option)
        {
            case "--branch" -> checkBranch(value); //$NON-NLS-1$
            case "--origin" -> checkOrigin(value); //$NON-NLS-1$
            case "--depth" -> checkDepth(value); //$NON-NLS-1$
            default -> checkFilter(value);
        }
    }

    private static void checkBranch(String value)
        throws GitCommand.CommandRejectedException
    {
        if (Constants.HEAD.equals(value) || !Repository.isValidRefName(Constants.R_HEADS + value))
        {
            throw new GitCommand.CommandRejectedException("The branch given to 'git clone --branch' is not a " //$NON-NLS-1$
                + "valid branch or tag name. Pass a plain name such as 'main' or 'v1.0'."); //$NON-NLS-1$
        }
    }

    private static void checkOrigin(String value)
        throws GitCommand.CommandRejectedException
    {
        if (!Repository.isValidRefName(Constants.R_REMOTES + value + "/HEAD")) //$NON-NLS-1$
        {
            throw new GitCommand.CommandRejectedException("The remote name given to 'git clone --origin' is not " //$NON-NLS-1$
                + "a valid remote name. Pass a plain name such as 'upstream'."); //$NON-NLS-1$
        }
    }

    private static void checkDepth(String value)
        throws GitCommand.CommandRejectedException
    {
        if (!value.matches("[1-9]\\d{0,8}")) //$NON-NLS-1$
        {
            throw new GitCommand.CommandRejectedException("'git clone --depth' needs a positive whole number of " //$NON-NLS-1$
                + "commits, e.g. '--depth=1'."); //$NON-NLS-1$
        }
    }

    private static void checkFilter(String value)
        throws GitCommand.CommandRejectedException
    {
        if (!CLONE_FILTER.matcher(value).matches())
        {
            throw new GitCommand.CommandRejectedException("'git clone --filter' accepts one of git's filter specs: " //$NON-NLS-1$
                + "'blob:none', 'blob:limit=<n>[k|m|g]', 'tree:<depth>' or " //$NON-NLS-1$
                + "'object:type=<blob|tree|commit|tag>'. 'sparse:' and 'combine:' are not accepted."); //$NON-NLS-1$
        }
    }

    private static String exampleValue(String option)
    {
        switch (option)
        {
            case "--depth": //$NON-NLS-1$
                return "1"; //$NON-NLS-1$
            case "--filter": //$NON-NLS-1$
                return "blob:none"; //$NON-NLS-1$
            case "--origin": //$NON-NLS-1$
                return "upstream"; //$NON-NLS-1$
            default:
                return "main"; //$NON-NLS-1$
        }
    }
}
