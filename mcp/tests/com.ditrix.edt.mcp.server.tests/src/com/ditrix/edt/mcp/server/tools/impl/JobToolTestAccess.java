// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

/** Creates job tools backed by a test-owned job registry. */
public final class JobToolTestAccess
{
    private JobToolTestAccess() {}

    public static GetJobStatusTool statusTool(BackgroundJobs jobs)
    {
        return new GetJobStatusTool(jobs);
    }

    public static CancelJobTool cancelTool(BackgroundJobs jobs)
    {
        return new CancelJobTool(jobs);
    }
}
