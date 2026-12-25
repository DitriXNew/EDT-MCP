/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.junit.Test;

/** A delete reports BSL callers from the same index a rename reads, so its pre-flight builds the changes too. */
public class DeleteIndexSettleTest
{
    @Test
    public void testTheDeletePreflightBuildsChangesNoBuildIsScheduledFor()
    {
        AtomicBoolean built = new AtomicBoolean();
        IResourceChangeListener listener = event -> built.compareAndSet(false,
            event.getBuildKind() == IncrementalProjectBuilder.INCREMENTAL_BUILD);
        ResourcesPlugin.getWorkspace().addResourceChangeListener(listener, IResourceChangeEvent.PRE_BUILD);
        try
        {
            assertNull(DeleteMetadataService.settleIndexAndData("NoSuchProject1617", 30_000)); //$NON-NLS-1$
        }
        finally
        {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(listener);
        }
        assertTrue("the delete pre-flight ran no build of its own", built.get()); //$NON-NLS-1$
    }
}
