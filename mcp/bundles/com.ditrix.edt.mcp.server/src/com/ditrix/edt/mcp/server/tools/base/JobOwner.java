// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Map;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/** What the tool that started a job says about the answer a job tool delivers for it. */
public final class JobOwner
{
    private JobOwner()
    {
    }

    /**
     * Whether the polled job's answer may carry infobase data, as its owning tool declares.
     *
     * @param jobs the registry
     * @param params the poll's parameters
     * @param jobIdKey the job id parameter
     * @return {@code true} when the job is known and its owner returns infobase data
     */
    public static boolean returnsInfobaseData(BackgroundJobs jobs, Map<String, String> params, String jobIdKey)
    {
        String jobId = params == null ? null : params.get(jobIdKey);
        JobSnapshot job = jobId == null ? null : jobs.get(jobId.trim());
        IMcpTool owner = job == null ? null : McpToolRegistry.getInstance().getTool(job.getOwningTool());
        return owner != null && owner.returnsInfobaseData();
    }
}
