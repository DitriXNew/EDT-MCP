/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.util.List;

import com.ditrix.edt.mcp.server.utils.ExternalProcess;

/**
 * Starts the Designer process and waits for it: the seam unit tests replace with a fake Designer that reads the
 * {@code /@} file and writes a prepared {@code /Out} log. The production launcher kills the process tree on time-out
 * and on interrupt before it returns or throws, so the files can be deleted right after.
 */
@FunctionalInterface
interface DesignerProcessLauncher
{
    /** The production launcher: {@link ProcessBuilder} and {@link ExternalProcess#await}. */
    DesignerProcessLauncher PROCESS = (argv, timeoutMs) -> {
        Process process = new ProcessBuilder(argv).start();
        try
        {
            return ExternalProcess.await(process, timeoutMs, child -> child.getOutputStream().close());
        }
        catch (InterruptedException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            // E.g. an output reader that did not finish after the process exited: Designer ran, its result is unread.
            throw new StartedButUnreadException(e);
        }
    };

    /**
     * Designer was started, but waiting for it or reading its output failed: whether it changed the repository is not
     * known. The process tree is stopped before this is thrown.
     */
    final class StartedButUnreadException extends Exception
    {
        private static final long serialVersionUID = 1L;

        StartedButUnreadException(Throwable cause)
        {
            super("Designer was started, but its result could not be read.", cause); //$NON-NLS-1$
        }
    }

    /**
     * @param argv the command line: the executable, {@code DESIGNER}, {@code /@} and the parameter file
     * @param timeoutMs the time limit
     * @return the exit code and the captured output; {@code timedOut} when the limit ran out and the process was
     *     stopped
     * @throws InterruptedException when interrupted; the process is stopped first
     * @throws StartedButUnreadException when the process was started but could not be awaited or read
     * @throws Exception when the process cannot be started; nothing ran
     */
    ExternalProcess.Result run(List<String> argv, long timeoutMs) throws Exception;
}
