// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.host.Log;

/**
 * Applies an EDT refactoring as EDT's own rename and delete dialogs do: in one workspace operation that holds the
 * workspace root, so resource changes are delivered only after it. Delivered in between, the first rewritten module
 * starts EDT's background import, which waits for the computation pipeline the refactoring has blocked, while the
 * refactoring waits for that import: neither ends, and EDT's UI thread stays blocked.
 */
public final class RefactoringApply
{
    private RefactoringApply()
    {
    }

    /**
     * Runs {@code apply} once the workspace root is free; the wait is short on EDT's UI thread
     * ({@link BoundedRule#waitMsForThisThread()}). {@code apply} admits the mutation itself, so a refusal carries
     * no mutation marker.
     *
     * @param tool the tool name, for the refusal
     * @param apply applies the refactoring
     * @return {@code null} when {@code apply} ran, or the refusal JSON: it did not run and never will
     */
    public static String run(String tool, Runnable apply)
    {
        return run(ResourcesPlugin.getWorkspace(), WriteStartGate.within(BoundedRule.waitMsForThisThread()), tool, apply);
    }

    static String run(IWorkspace workspace, WriteStartGate gate, String tool, Runnable apply)
    {
        try
        {
            BoundedRule.run(workspace, workspace.getRoot(), gate, monitor -> {
                if (gate.enter())
                {
                    apply.run();
                }
            });
        }
        catch (CoreException e)
        {
            if (!gate.entered())
            {
                throw new IllegalStateException(e.getMessage(), e);
            }
            // The refactoring has run; only the workspace's own end of the operation failed.
            Log.error("The workspace operation of " + tool + " ended with an error", e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return gate.entered() ? null : gate.refusal(tool, "the workspace", workspace.getRoot()); //$NON-NLS-1$
    }
}
