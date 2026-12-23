/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.NAME;
import static com.ditrix.edt.mcp.server.tools.metadata.clone.ClonePreview.previewError;
import static com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems.partial;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.WorkspaceModelWrite;
import com.ditrix.edt.mcp.server.utils.WriteScope;

import org.eclipse.core.resources.IProject;

/** The recovery evidence and export boundary for one native copy. */
final class CloneWrite
{
    final AtomicReference<String> actualFqn = new AtomicReference<>();
    final AtomicReference<List<String>> dirty = new AtomicReference<>(List.of());
    final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
    /** The copier of this call registers here, so a rolled-back apply removes the files it wrote. */
    final CloneRollback rollback = new CloneRollback();

    String run(IProject project, IBmModel model, CloneCallEvidence evidence, String applyWarning, String crossFqn,
        java.util.function.Function<IBmTransaction, String> action)
    {
        AtomicReference<String> result = new AtomicReference<>();
        try
        {
            WorkspaceModelWrite.run(project.getWorkspace(), model, NAME, () -> rollback.write(project,
                () -> evidence.write(() -> BmTransactions.writeInGlobalContext(model, NAME, (tx, progress) -> {
                    evidence.enterTransaction();
                    actualFqn.set(null);
                    return rollback.body(() -> action.apply(tx));
                }, event -> evidence.committed()))), result::set);
            WriteScope.recordWrite(project);
            if (!BmTransactions.forceExportToDisk(project, dirty.get()))
            {
                return partial(actualFqn.get(), "EDT did not accept all export requests", applyWarning);
            }
            return result.get();
        }
        catch (Exception e)
        {
            if (crossFqn != null && !started.get() && MetadataClonePlan.Refusal.in(e) != null)
            {
                // The destination changed since the preview into a refusal (a new name, a removed object).
                return previewError(crossFqn, new IllegalStateException(e));
            }
            if (!started.get())
            {
                return ToolResult.error(unwrapCauseMessage(e)).toJson();
            }
            CloneRollback.Outcome undone = rollback.outcome();
            if (undone == null)
            {
                return partial(actualFqn.get(), unwrapCauseMessage(e), applyWarning);
            }
            if (undone.remaining().isEmpty())
            {
                WriteScope.recordUndone();
            }
            return CloneProblems.rolledBack(unwrapCauseMessage(e), applyWarning, undone).toJson();
        }
    }
}
