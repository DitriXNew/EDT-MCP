// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

/**
 * The job mode of a confirmed base change (#1080): a preview, a refusal and "unchanged" answer in the call; the
 * change and the wait for the restart run as a job that holds the extension and commits right before EDT is asked.
 */
public final class BaseProjectJobs
{
    private BaseProjectJobs() { }

    public static String run(String extension, String base, boolean confirm, int waitSeconds)
    {
        return run(new Request(extension, base, confirm, BaseProjectChange.RESTART_BUDGET_MS), new EdtPlatform(),
            BackgroundJobs.shared(), waitSeconds);
    }

    static String run(Request request, Platform platform, BackgroundJobs jobs, int waitSeconds)
    {
        if (!request.confirm())
        {
            return BaseProjectChange.run(request, platform);
        }
        String extension = request.projectName();
        OperationJob.Call call = new OperationJob.Call(NAME, "the base project change of '" + extension + "'", //$NON-NLS-1$ //$NON-NLS-2$
            "Check list_projects and DT-INF/PROJECT.PMF of the extension before calling again.", //$NON-NLS-1$
            OperationJob.DEFAULT_BUDGET_MS, OperationJob.Hold.project(extension),
            Map.of(McpKeys.PROJECT, extension, "baseProject", request.baseProjectName())); //$NON-NLS-1$
        // Asked first: the checks would read what that job is changing.
        String answer = OperationJob.busyRefusal(jobs, call);
        if (answer == null)
        {
            answer = BaseProjectChange.answerWithoutChange(request, platform);
        }
        return answer != null ? answer : OperationJob.run(jobs, call, waitSeconds,
            steps -> BaseProjectChange.run(request, platform, () -> steps.commit("EDT was asked to change the base " //$NON-NLS-1$
                + "project; it then restarts the extension. From here the job is not cancellable."))); //$NON-NLS-1$
    }
}
