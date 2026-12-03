// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Map;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.CommittedCloneInventory;

/** A clone's recovery inventory belongs to its invocation, independently of intermediate responses. */
public abstract class AbstractMetadataCloneTool extends AbstractMetadataWriteTool
{
    @Override
    protected final Invocation invocation()
    {
        return new Invocation()
        {
            private volatile CommittedCloneInventory inventory;

            @Override
            public String execute(Map<String, String> params, BoundedJob.CallEvidence call) throws Exception
            {
                if (!call.enter())
                {
                    return ToolResult.error("The call was revoked before model entry; preview again.").toJson();
                }
                try
                {
                    return executeClone(params, committed -> inventory = CommittedCloneInventory.capture(committed));
                }
                finally
                {
                    call.returned();
                }
            }

            @Override
            protected String finish(String result)
            {
                CommittedCloneInventory committed = inventory;
                return committed == null ? result : committed.result(result);
            }
        };
    }

    @Override
    protected final String executeOnUiThread(Map<String, String> params) throws Exception
    {
        throw new IllegalStateException("Clone writes require the per-call committed-inventory continuation.");
    }

    /** onCommitted runs immediately after the BM commit, before workspace/DD cleanup or export submission. */
    protected abstract String executeClone(Map<String, String> params, Consumer<String> onCommitted) throws Exception;
}
