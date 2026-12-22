// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

/** A job poll answers for the tool that started the job, so redaction does not depend on the polling call. */
public class JobOwnerTest
{
    private static final String JOB_ID = "jobId"; //$NON-NLS-1$

    private final BackgroundJobs jobs = new BackgroundJobs(10, 1);

    @Before
    public void registerTools()
    {
        BuiltInToolRegistrar.registerAll(McpToolRegistry.getInstance());
    }

    @After
    public void tearDown()
    {
        jobs.close();
        McpToolRegistry.getInstance().clear();
    }

    @Test
    public void theOwnersDeclarationDecides()
    {
        assertTrue(poll(started("infobase_extensions"))); //$NON-NLS-1$
        assertTrue(poll(" " + started("standalone_server") + " ")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(poll(started("update_database"))); //$NON-NLS-1$
    }

    @Test
    public void anUnknownJobOrOwnerCarriesNoInfobaseData()
    {
        assertFalse(poll("no-such-job")); //$NON-NLS-1$
        assertFalse(poll(started("no_such_tool"))); //$NON-NLS-1$
        assertFalse(JobOwner.returnsInfobaseData(jobs, Map.of(), JOB_ID));
        assertFalse(JobOwner.returnsInfobaseData(jobs, null, JOB_ID));
    }

    private String started(String owner)
    {
        return jobs.start(owner, 60_000L, "accepted", progress -> "{}").getId(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean poll(String jobId)
    {
        return JobOwner.returnsInfobaseData(jobs, Map.of(JOB_ID, jobId), JOB_ID);
    }
}
