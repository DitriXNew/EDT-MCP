/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/** Exports a completed headless rename and reports its state. */
public final class HeadlessRename
{
    private HeadlessRename()
    {
    }

    static String afterRename(String renamed, RenameProgress progress, String projectName, String objectFqn,
        String newName)
    {
        if (HostKind.current() == HostKind.HEADLESS && progress.getPhase() == RenameProgress.Phase.APPLIED)
        {
            // Native rename exports the object; explicitly export its registering root before answering.
            // An external-objects project has no Configuration: its root object is the top object.
            com.ditrix.edt.mcp.server.utils.MetadataScope externalRoot = externalObjectsScope(projectName);
            boolean externalObjects = externalRoot != null;
            String exportFqn = headlessExportFqn(objectFqn, newName, externalObjects,
                top -> storedTopFqn(projectName, externalRoot, top));
            WriteScope scope = new WriteScope();
            AtomicBoolean queued = new AtomicBoolean();
            WriteScope.runWithScope(scope, () -> queued.set(BmTransactions.forceExportToDisk(
                ProjectContext.of(projectName).project(), exportFqn)));
            WriteExportBarrier.Outcome export = queued.get()
                ? WriteExportBarrier.await(scope, ToolWaitBudget.innerWaitMs(WriteExportBarrier.DEADLINE_MS),
                    WriteExportBarrier.PLATFORM)
                : new WriteExportBarrier.Outcome(false, null);
            if (queued.get() && !export.drained())
                return WriteExportBarrier.notConfirmedAfterMutation(projectName, export.pendingProject() != null
                    ? BuildUtils.DiskExportState.PENDING : BuildUtils.DiskExportState.UNOBSERVABLE);
            return RenamePreflight.withSkippedChecksNote(finishHeadlessRename(projectName, objectFqn, newName, renamed,
                queued.get(), export.drained(), externalObjects), () -> RenamePreflight.skippedChecks(projectName));
        }
        return RenamePreflight.withSkippedChecksNote(renamed, () -> RenamePreflight.skippedChecks(projectName));
    }

    public static String finishHeadlessRename(String projectName, String oldFqn, String newName, String result,
        boolean queued, boolean drained)
    {
        return finishHeadlessRename(projectName, oldFqn, newName, result, queued, drained, false);
    }

    /**
     * Whether {@code projectName} is an external data processors/reports project: it has no
     * {@code Configuration}, so a headless rename there exports and confirms its own root object instead.
     */
    static com.ditrix.edt.mcp.server.utils.MetadataScope externalObjectsScope(String projectName)
    {
        ProjectContext.ConfigurationResult root = ProjectContext.resolveMetadataRoot(projectName);
        return root.ok() && root.scope() != null && root.scope().isExternalObjects() ? root.scope() : null;
    }

    /**
     * The stored BM FQN of the external root {@code top} ({@code Type.Name}) names: the address resolves its
     * Name ignoring case, BM's top-object lookup does not, so the export must use the Name as stored.
     * Falls back to {@code top} when the root does not resolve.
     */
    private static String storedTopFqn(String projectName,
        com.ditrix.edt.mcp.server.utils.MetadataScope scope, String top)
    {
        String[] parts = top.split("\\.", 2); //$NON-NLS-1$
        if (parts.length != 2)
        {
            return top;
        }
        String stored = ReadToolExecution.readOnHost(ProjectContext.of(projectName).project(),
            "Resolve the renamed external root", () -> { //$NON-NLS-1$
                com._1c.g5.v8.dt.metadata.mdclass.MdObject root = scope.findObject(parts[0], parts[1]);
                return root instanceof com._1c.g5.v8.bm.core.IBmObject bm && bm.bmIsTop() ? bm.bmGetFqn() : null;
            });
        return stored == null ? top : stored;
    }

    /**
     * The top object a headless rename exports before answering: the {@code Configuration} that registers
     * a configuration's objects, or - in an external-objects project, which has none - the root object the
     * renamed target belongs to, under its NEW name when the root itself was renamed (issue #994).
     *
     * @param objectFqn the rename target as the caller addressed it
     * @param newName the new Name
     * @param externalObjects whether the project is an external-objects one
     * @param storedTop maps a member's root {@code Type.Name} as addressed to the root's stored FQN (the
     *     address matches the Name ignoring case, the BM lookup of the export does not)
     * @return the FQN of the top object to export
     */
    public static String headlessExportFqn(String objectFqn, String newName, boolean externalObjects,
        java.util.function.UnaryOperator<String> storedTop)
    {
        if (!externalObjects)
        {
            return "Configuration"; //$NON-NLS-1$
        }
        String[] parts = MetadataTypeUtils.toCanonicalEnglishFqn(objectFqn).split("\\."); //$NON-NLS-1$
        // A renamed root carries the new Name exactly as given; a member's root keeps its stored Name.
        return parts.length == 2 ? parts[0] + "." + newName : storedTop.apply(parts[0] + "." + parts[1]); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * {@link #finishHeadlessRename(String, String, String, String, boolean, boolean)} for either kind of
     * project: in an external-objects project there is no {@code Configuration.mdo} registration to
     * confirm, so the drained export of the root object is the confirmation.
     */
    public static String finishHeadlessRename(String projectName, String oldFqn, String newName, String result,
        boolean queued, boolean drained, boolean externalObjects)
    {
        if (externalObjects)
        {
            return queued && drained ? result
                : WriteExportBarrier.notConfirmedAfterMutation(projectName, BuildUtils.DiskExportState.UNOBSERVABLE);
        }
        if (queued && !drained)
            return WriteExportBarrier.notConfirmedAfterMutation(projectName, BuildUtils.DiskExportState.UNOBSERVABLE);
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(oldFqn);
        String[] parts = canonical.split("\\.");
        boolean registered = queued && drained && (parts.length != 2
            || MetadataRegistration.verifyRename(projectName, canonical,
                parts[0] + "." + newName));
        if (!queued || !drained || !registered)
        {
            return ToolResult.error("Rename changed the model, but Configuration.mdo does not confirm the registration change from " + oldFqn + " to " + newName + ". "
                + "Use resync_to_disk and inspect the files before retrying or committing.")
                .put("mutationCommitted", true).toJson();
        }
        return result;
    }
}
