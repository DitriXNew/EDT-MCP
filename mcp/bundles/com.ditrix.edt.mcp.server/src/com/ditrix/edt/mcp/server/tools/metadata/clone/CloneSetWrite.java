/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.NAME;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Captured;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.WorkspaceModelWrite;
import com.ditrix.edt.mcp.server.utils.WriteScope;

final class CloneSetWrite
{
    private final Setup s;
    private final String projectName;
    private final String targetName;
    private final Request request;
    private final CloneCallEvidence evidence;
    private final List<String> created = new ArrayList<>();
    private final List<String> written = new ArrayList<>();
    private final AtomicReference<List<String>> dirty = new AtomicReference<>(List.of());
    private final AtomicBoolean started = new AtomicBoolean();
    private final CloneRollback rollback = new CloneRollback();

    CloneSetWrite(Setup s, String projectName, String targetName, Request request, CloneCallEvidence evidence)
    {
        this.s = s;
        this.projectName = projectName;
        this.targetName = targetName;
        this.request = request;
        this.evidence = evidence;
    }

    String run(String warning)
    {
        AtomicReference<String> result = new AtomicReference<>();
        try
        {
            WorkspaceModelWrite.run(s.target().getWorkspace(), s.model(), NAME, () -> rollback.write(s.target(),
                () -> evidence.write(() -> BmTransactions.writeInGlobalContext(s.model(), NAME, (tx, progress) -> {
                    evidence.enterTransaction();
                    return rollback.body(() -> apply(tx, warning));
                }, event -> evidence.committed()))), result::set);
            WriteScope.recordWrite(s.target());
            if (!BmTransactions.forceExportToDisk(s.target(), dirty.get()))
            {
                return CloneProblems.partialSet(
                    created, "EDT did not accept all export requests", warning, true).toJson();
            }
            return result.get();
        }
        catch (Exception e)
        {
            if (!started.get())
            {
                return MetadataClonePlan.Refusal.in(e) != null
                    ? CloneSetProblems.previewError(new IllegalStateException(e)) : ToolResult.error(unwrapCauseMessage(e)).toJson();
            }
            CloneRollback.Outcome undone = rollback.outcome();
            if (undone == null)
            {
                return CloneProblems.partialSet(created, unwrapCauseMessage(e), warning, false)
                    .put("writtenFiles", written).toJson();
            }
            if (undone.remaining().isEmpty())
            {
                WriteScope.recordUndone();
            }
            return CloneProblems.rolledBack(unwrapCauseMessage(e), warning, undone).toJson();
        }
    }

    private String apply(IBmTransaction tx, String warning)
    {
        List<NativeMetadataClone> copiers = new ArrayList<>();
        created.clear(); // A deadlock retry executes the task again.
        written.clear();
        try
        {
            Captured current = CloneSetCapture.capture(tx, s, projectName, targetName, request);
            if (!ContentHash.matches(current.fingerprint.toString(), request.expectedHash()))
            {
                throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_set without "
                    + "confirm again with the same arguments, then use its new contentHash.");
            }
            WriteScope.recordUndeterminable("native copy may write external files before failure",
                List.of(targetName));
            started.set(true);
            evidence.plan(current.items.stream().map(item -> item.newFqn).toList());
            return new CloneSetCopy(s, current, request.rename(), targetName, created, copiers, rollback)
                .copy(tx, projectName, warning, dirty);
        }
        finally
        {
            copiers.forEach(copier -> written.addAll(copier.writtenFiles()));
        }
    }
}
