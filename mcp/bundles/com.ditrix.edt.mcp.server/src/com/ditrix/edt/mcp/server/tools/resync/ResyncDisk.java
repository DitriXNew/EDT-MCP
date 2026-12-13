/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;

/** Checks expected metadata files with a bounded wait for pending writes. */
public final class ResyncDisk
{
    private ResyncDisk()
    {
    }

    /**
     * Returns the subset of the given FQNs whose expected {@code .mdo} file does
     * not exist on disk under {@code src/}.
     * <p>
     * The expected path is {@code src/<TypeDir>/<Name>/<Name>.mdo}, resolved via
     * {@link MetadataPathResolver#resolveTopObjectMdoPath(String)}. FQNs whose type
     * has no {@code src/} directory layout (e.g. {@code Language}, {@code Style},
     * or the {@code Configuration} root) are skipped rather than reported as
     * missing, since they are not stored as an own {@code .mdo} under a type
     * directory. The on-disk filesystem is checked directly (not the possibly
     * stale workspace resource tree) so the result reflects reality immediately.
     *
     * @param project the workspace project
     * @param fqns the FQNs to check
     * @return the FQNs with a missing {@code .mdo} (never {@code null})
     */
    public static List<String> findMissingMdoFiles(IProject project, List<String> fqns)
    {
        File projectRoot = projectRootOf(project);
        if (projectRoot == null)
        {
            return new ArrayList<>();
        }
        return findMissingMdoFiles(projectRoot, fqns);
    }

    /**
     * Re-checks the given FQNs against disk with a short bounded wait, so a
     * {@code .mdo} that the post-export flush is about to write is counted as
     * present rather than mis-reported as still missing.
     * <p>
     * The check runs immediately and then re-polls only the FQNs still missing,
     * sleeping {@code pollMs} between rounds, until either nothing is missing or the
     * cumulative {@code waitMs} budget is exhausted. The first round is free (no
     * sleep), so an already-flushed configuration returns at once; the wait is only
     * paid while files are genuinely still landing. Returns the FQNs whose
     * {@code .mdo} is still absent after the budget elapses.
     *
     * @param project the workspace project
     * @param fqns the FQNs to re-check (typically the pre-export missing set)
     * @param waitMs total time budget in milliseconds for the file to appear
     * @param pollMs sleep between re-checks in milliseconds
     * @return the FQNs still missing on disk after the bounded wait (never {@code null})
     */
    public static List<String> findMissingMdoFilesWithWait(IProject project, List<String> fqns, long waitMs,
        long pollMs)
    {
        File projectRoot = projectRootOf(project);
        if (projectRoot == null)
        {
            return new ArrayList<>();
        }
        return findMissingMdoFilesWithWait(projectRoot, fqns, waitMs, pollMs);
    }

    /**
     * Filesystem core of {@link #findMissingMdoFilesWithWait(IProject, List, long, long)}:
     * polls {@code projectRoot} for each FQN's expected {@code .mdo} until none are
     * missing or the {@code waitMs} budget is spent. Decoupled from
     * {@link IProject} so the bounded-wait behaviour can be unit-tested against a
     * plain temp directory.
     * <p>
     * This runs on the SWT UI thread (the tool's {@code executeOnUiThread} is
     * invoked inside {@link Display#syncExec}). A bare {@link Thread#sleep} poll
     * would freeze the workbench for the whole budget AND - if any part of the
     * post-export {@code .mdo} flush tail is posted back to the UI thread
     * (asyncExec / a UI job) - starve that flush so the file never lands during
     * the wait, defeating the purpose. So when on the UI thread we PUMP the event
     * loop between existence re-checks (mirroring
     * {@code GetContentAssistTool.waitForResourceReadiness}/{@code pumpUi}): drain
     * {@link Display#readAndDispatch()}, which keeps the workbench responsive and
     * lets any UI-thread-scheduled flush run, and only sleep briefly when there
     * are no pending events. When {@link Display#getCurrent()} is {@code null}
     * (a non-UI / headless caller, including the unit tests) we fall back to the
     * plain sleep loop, since that path is not on the UI thread.
     */
    public static List<String> findMissingMdoFilesWithWait(File projectRoot, List<String> fqns, long waitMs,
        long pollMs)
    {
        long deadline = System.currentTimeMillis() + Math.max(0L, waitMs);
        List<String> missing = findMissingMdoFiles(projectRoot, fqns);
        // Display.getCurrent() is null off the UI thread (and in headless tests, where
        // no SWT display thread exists); only then is the plain sleep path safe.
        Display display = com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? null : Display.getCurrent();
        while (!missing.isEmpty() && System.currentTimeMillis() < deadline)
        {
            if (display != null)
            {
                // On the UI thread: drain queued events so the workbench stays
                // responsive and any UI-scheduled flush tail can run. Only sleep
                // briefly when there is nothing to dispatch, to keep the poll bounded.
                if (!display.readAndDispatch())
                {
                    sleepQuietly(Math.max(1L, pollMs));
                }
            }
            else
            {
                // Non-UI / headless caller: plain bounded sleep between re-checks.
                if (!sleepQuietly(Math.max(1L, pollMs)))
                {
                    break;
                }
            }
            // Re-check only the still-missing subset: a file that already appeared
            // stays present, so it never returns to the missing set.
            missing = findMissingMdoFiles(projectRoot, missing);
        }
        return missing;
    }

    /**
     * Sleeps for {@code millis}, restoring the interrupt flag on interruption.
     *
     * @return {@code true} if it slept the full duration, {@code false} if it was
     *         interrupted (the caller should stop waiting)
     */
    private static boolean sleepQuietly(long millis)
    {
        try
        {
            Thread.sleep(millis);
            return true;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Filesystem core of {@link #findMissingMdoFiles(IProject, List)}: returns the
     * FQNs whose {@code .mdo} is absent under {@code projectRoot} right now (the
     * expected path - {@code src/<TypeDir>/<Name>/<Name>.mdo} relative to the
     * project root - comes from
     * {@link MetadataPathResolver#resolveTopObjectMdoPath(String)}). Decoupled
     * from {@link IProject} so it (and the bounded-wait variant) can be unit-tested.
     */
    public static List<String> findMissingMdoFiles(File projectRoot, List<String> fqns)
    {
        List<String> missing = new ArrayList<>();
        for (String fqn : fqns)
        {
            String relative = MetadataPathResolver.resolveTopObjectMdoPath(fqn);
            if (relative == null)
            {
                // Type has no own .mdo file under a type directory: not a desync candidate.
                continue;
            }
            File mdoFile = new File(projectRoot, relative);
            if (!mdoFile.isFile())
            {
                missing.add(fqn);
            }
        }
        return missing;
    }

    /**
     * Resolves the project's root directory as a {@link File}, or {@code null}
     * when the project has no on-disk location.
     */
    static File projectRootOf(IProject project)
    {
        IPath location = project.getLocation();
        if (location == null)
        {
            return null;
        }
        return location.toFile();
    }
}
