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
        return ExternalProcess.await(process, timeoutMs, child -> child.getOutputStream().close());
    };

    /**
     * @param argv the command line: the executable, {@code DESIGNER}, {@code /@} and the parameter file
     * @param timeoutMs the time limit
     * @return the exit code and the captured output; {@code timedOut} when the limit ran out and the process was
     *     stopped
     * @throws InterruptedException when interrupted; the process is stopped first
     * @throws Exception when the process cannot be started or awaited
     */
    ExternalProcess.Result run(List<String> argv, long timeoutMs) throws Exception;
}
