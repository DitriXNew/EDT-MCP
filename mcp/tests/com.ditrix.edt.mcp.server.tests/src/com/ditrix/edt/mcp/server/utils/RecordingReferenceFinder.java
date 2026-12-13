// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.util.IAcceptor;

/** Empty index for exercising the scope policy without an Xtext injector. */
final class RecordingReferenceFinder implements BslReferenceSearch.Finder
{
    private int scoped;
    private int workspace;

    @Override
    public void findReferences(Iterable<URI> targets, Iterable<URI> sources,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
    {
        scoped++;
    }

    @Override
    public void findAllReferences(Iterable<URI> targets, IAcceptor<IReferenceDescription> acceptor,
        IProgressMonitor monitor)
    {
        workspace++;
    }

    void assertUnused()
    {
        org.junit.Assert.assertEquals("Scoped search after cancellation", 0, scoped);
        org.junit.Assert.assertEquals("Workspace search after cancellation", 0, workspace);
    }
}
