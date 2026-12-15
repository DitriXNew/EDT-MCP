/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.egit.core.op.BranchOperation;
import org.eclipse.jgit.api.CheckoutResult;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.host.Log;

/**
 * Owns one EGit operation and the evidence read by both completion paths.
 * EGit applies workspace scheduling rules and refreshes mapped projects during checkout.
 * Keep that dependency here so the reload policy only needs the JGit result.
 */
// EGit exposes checkout with workspace refresh only through its internal BranchOperation.
@SuppressWarnings("restriction")
final class EGitCheckoutJob extends Job
{
    private final Repository repository;
    private final BranchOperation operation;
    private volatile boolean entered;
    private final AtomicReference<CoreException> failure = new AtomicReference<>();

    EGitCheckoutJob(Repository repository, String fullRef)
    {
        super("Checkout git branch: " + fullRef); //$NON-NLS-1$
        this.repository = repository;
        operation = new BranchOperation(repository, fullRef);
        setUser(false);
        setSystem(true);
    }

    @Override
    protected IStatus run(IProgressMonitor monitor)
    {
        entered = true;
        try
        {
            operation.execute(monitor);
        }
        catch (CoreException e)
        {
            failure.set(e);
        }
        return Status.OK_STATUS;
    }

    boolean entered()
    {
        return entered;
    }

    CoreException failure()
    {
        return failure.get();
    }

    CheckoutResult checkoutResult()
    {
        return operation.getResult(repository);
    }

    /** JGit's status after a late checkout, or {@code null} when it has none (or cannot be read). */
    CheckoutResult.Status lateStatus()
    {
        try
        {
            CheckoutResult result = checkoutResult();
            return result == null ? null : result.getStatus();
        }
        catch (RuntimeException e) // NOSONAR an unreadable status is concluded as unknown (pinned)
        {
            Log.error("git checkout: the result of a late checkout could not be read", e); //$NON-NLS-1$
            return null;
        }
    }
}
