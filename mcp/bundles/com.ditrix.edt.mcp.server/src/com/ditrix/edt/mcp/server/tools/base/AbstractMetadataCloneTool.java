// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;

/** A clone's recovery inventory belongs to its invocation, independently of intermediate responses. */
public abstract class AbstractMetadataCloneTool extends AbstractMetadataWriteTool
{
    @Override
    protected final Invocation invocation()
    {
        return new Invocation()
        {
            private final CloneCallEvidence evidence = new CloneCallEvidence();

            @Override
            public BoundedJob.CallEvidence callEvidence()
            {
                return evidence;
            }

            @Override
            public String execute(Map<String, String> params, BoundedJob.CallEvidence call) throws Exception
            {
                if (call != evidence)
                {
                    throw new IllegalArgumentException("Clone invocation requires its own call evidence.");
                }
                if (call.isRevoked())
                {
                    return ToolResult.error("The call was revoked before model entry; preview again.").toJson();
                }
                return executeClone(params, evidence);
            }

            @Override
            protected String finish(String result)
            {
                return evidence.result(result);
            }
        };
    }

    @Override
    protected final String executeOnUiThread(Map<String, String> params) throws Exception
    {
        throw new IllegalStateException("Clone writes require the per-call committed-inventory continuation.");
    }

    /** The transaction and its detached recovery plan must be recorded through this invocation's evidence. */
    protected abstract String executeClone(Map<String, String> params, CloneCallEvidence evidence) throws Exception;
}
