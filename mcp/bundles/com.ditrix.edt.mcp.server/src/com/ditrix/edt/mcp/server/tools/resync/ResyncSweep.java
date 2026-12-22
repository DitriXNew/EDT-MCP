/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataTopObjects;
import com.ditrix.edt.mcp.server.utils.RoleRightsOrphans;

import com.ditrix.edt.mcp.server.tools.resync.DanglingReferences.DanglingResult;

/** Exports the missing or full snapshot and runs the selected cleanup passes. */
public final class ResyncSweep
{
    private ResyncSweep()
    {
    }

    /**
     * Total time budget (ms) to wait for the post-export {@code .mdo} flush to be
     * visible on the filesystem before counting a file as still missing.
     * {@link BmTransactions#forceExportToDisk} hands the objects to the platform serializer
     * synchronously, but a just-restored file can still lag a separate on-disk
     * existence check by a beat (OS/filesystem write-visibility, plus any
     * UI-scheduled tail of the export), so the re-check polls within this budget
     * rather than judging on the first probe.
     */
    private static final long MDO_FLUSH_WAIT_MS = 2500L;

    /** Poll interval (ms) between on-disk re-checks within {@link #MDO_FLUSH_WAIT_MS}. */
    private static final long MDO_FLUSH_POLL_MS = 100L;

    /**
     * What a sweep does besides restoring the missing files: export every top object, remove dangling references,
     * remove proven-absent role-rights entries, and revalidate after the export (run later, after the barrier).
     */
    public record SweepOptions(boolean fullExport, boolean cleanDangling, boolean cleanOrphanRights, boolean revalidate)
    {
    }

    public static String export(String projectName, IProject project, IBmModel bmModel, SweepOptions options,
        java.util.function.Supplier<DanglingResult> cleanup)
    {
        boolean fullExport = options.fullExport();
        boolean cleanDangling = options.cleanDangling();
        boolean cleanOrphanRights = options.cleanOrphanRights();
        boolean revalidate = options.revalidate();
        // Step 1: enumerate the real metadata top objects of the configuration via
        // the BM model. getTopObjectIterator() yields every IBmObject top object
        // regardless of kind (so nothing is missed the way a per-collection walk
        // could), and the collector keeps only MdObject instances - the ones that
        // map to a .mdo file - filtering out internal non-metadata top objects
        // (content forms, BSL module index objects) that have no .mdo by design.
        List<String> allFqns = MetadataTopObjects.snapshot(bmModel);

        // Step 2: integrity check BEFORE the export - which registered objects have
        // no .mdo on disk. This pre-export set is the real desync we are catching up.
        List<String> missingBefore = ResyncDisk.findMissingMdoFiles(project, allFqns);

        // Step 3: restore the missing .mdo files (same path the per-object persist
        // uses). By default ONLY the missingBefore subset is force-exported: the export
        // runs on the SWT UI thread, so re-serializing EVERY object of a large
        // configuration there just to restore a handful of files would freeze the
        // workbench while rewriting identical bytes. fullExport=true opts in to the
        // export-everything refresh. When the dangling cleanup (step 5) removes
        // entries it re-exports the Configuration top object itself, so that case
        // does not need a full export either.
        List<String> exportFqns = selectExportFqns(fullExport,
            fullExport ? MetadataTopObjects.exportableSnapshot(bmModel) : allFqns, missingBefore);
        // An empty export list (already in sync, no full export requested) is a genuine
        // no-op: nothing to write, trivially successful.
        if (exportFqns.isEmpty())
        {
            // A genuine no-op: already in sync, nothing handed to the export queue. Stated, because
            // the barrier owes a different answer to "queued nothing" than to "said nothing" - and
            // it is safe to state this early: the dangling cleanup below may still export, and an
            // actual record always wins over this.
            WriteScope.recordNothingQueued();
        }
        boolean exported = exportFqns.isEmpty() || BmTransactions.forceExportToDisk(project, exportFqns);

        // Step 4: re-check on disk. After a successful export the missing-before set
        // should be empty; anything still missing is surfaced so the caller knows
        // the desync was not fully resolved (e.g. a type with no src/ layout).
        // forceExportToDisk runs the platform serializer synchronously, but the just-
        // written .mdo can still lag this separate on-disk existence check by a beat
        // (OS/filesystem write-visibility, plus any UI-scheduled tail of the export),
        // so an immediate re-check could observe a file that is about to land as still
        // missing and mis-report stillMissingCount. Re-check with a short bounded wait:
        // poll each previously-missing .mdo for existence, and only the files still
        // absent after the budget elapses count as stillMissing.
        List<String> stillMissing =
            ResyncDisk.findMissingMdoFilesWithWait(project, missingBefore, MDO_FLUSH_WAIT_MS, MDO_FLUSH_POLL_MS);

        // Step 5: clean dangling/orphaned references in Configuration.mdo. These are
        // unresolved proxies registered in the Configuration's MdObject collections
        // with no .mdo and no BM body - the source of md-reference-intergrity "lost
        // reference" warnings that block update_database / XML import. Detection and
        // (optional) removal run in a single BM task; when entries are removed the
        // Configuration top object is re-exported so Configuration.mdo no longer
        // registers them.
        DanglingResult dangling = cleanup.get();

        // Step 5b: role-rights entries whose target no longer exists (deleted outside EDT's delete
        // refactoring). Reported by default; only proven-absent entries are removed on request.
        RoleRightsOrphans.Sweep orphans = RoleRightsOrphans.sweep(project, bmModel, cleanOrphanRights);

        // Step 6 (optional, best-effort) does NOT happen here. Revalidation rebuilds FROM DISK,
        // and at this point the export it is supposed to validate is still queued - so running it
        // now would rebuild from the previous bytes and report on them, which is precisely the
        // guarantee the caller asked for by passing revalidate=true. It runs in
        // refreshAfterExportAwait instead, after the export barrier. That is also the thread
        // clean_project normally runs on: CleanProjectTool implements IMcpTool directly, so its
        // own calls are off the UI thread, and this was the odd one out.

        ToolResult result = ResyncReport.envelope(exported);
        result.put(McpKeys.PROJECT_NAME, projectName)
            .put("objectsExported", exported ? exportFqns.size() : 0) //$NON-NLS-1$
            .put("totalTopObjects", allFqns.size()) //$NON-NLS-1$
            .put(ResyncFields.KEY_FULL_EXPORT, fullExport)
            .put(ResyncFields.KEY_REVALIDATE, revalidate)
            .put("missingBeforeCount", missingBefore.size()) //$NON-NLS-1$
            .put("missingBefore", ResyncReport.limit(missingBefore)) //$NON-NLS-1$
            .put("stillMissingCount", stillMissing.size()) //$NON-NLS-1$
            .put("stillMissing", ResyncReport.limit(stillMissing)) //$NON-NLS-1$
            .put(ResyncFields.KEY_CLEAN_DANGLING_REFERENCES, cleanDangling)
            .put("danglingFound", dangling.found) //$NON-NLS-1$
            .put("danglingRemovedCount", dangling.removedCount()) //$NON-NLS-1$
            // danglingRemoved: the entries actually removed (empty in report-only mode).
            // danglingDetails: every dangling entry found, shown even when nothing was
            // removed so a report-only run still surfaces what is dangling.
            .put("danglingRemoved", ResyncReport.limitObjects(dangling.removedFromModel ? dangling.details //$NON-NLS-1$
                : Collections.emptyList()))
            .put("danglingDetails", ResyncReport.limitObjects(dangling.details)); //$NON-NLS-1$
        if (dangling.warning != null)
        {
            result.put("danglingWarning", dangling.warning); //$NON-NLS-1$
        }
        ResyncReport.putOrphanRoleRights(result, orphans, cleanOrphanRights);
        ResyncReport.DanglingOutcome danglingOutcome = new ResyncReport.DanglingOutcome(dangling.found,
            dangling.removedFromModel, cleanDangling);
        result.put(McpKeys.MESSAGE, ResyncReport.buildMessage(exported, exported ? exportFqns.size() : 0, fullExport,
            missingBefore.size(), stillMissing.size(), danglingOutcome)
            + ResyncReport.orphanSummary(orphans.scan.count(RoleRightsOrphans.Verdict.ABSENT),
                orphans.scan.count(RoleRightsOrphans.Verdict.UNDETERMINED), orphans.removed().size(),
                orphans.scan.rlsFields.size(), cleanOrphanRights));
        return result.toJson();
    }

    /**
     * Decides WHICH top objects step 3 force-exports. By default only the
     * {@code missingBefore} subset - the objects whose {@code .mdo} is actually absent
     * on disk - is exported: the export runs on the SWT UI thread, and re-serializing
     * every object of a large configuration there just to restore a handful of missing
     * files would freeze the workbench while rewriting identical bytes.
     * {@code fullExport=true} opts in to the export-everything refresh.
     * <p>
     * The {@code Configuration} top object is NOT part of this decision: when dangling
     * references are removed, {@link DanglingReferences#clean} re-exports the
     * {@code Configuration} itself.
     *
     * @param fullExport {@code true} to export every top object
     * @param allFqns every metadata top-object FQN of the project
     * @param missingBefore the FQNs whose {@code .mdo} is missing on disk
     * @return the FQNs to force-export (never {@code null})
     */
    public static List<String> selectExportFqns(boolean fullExport, List<String> allFqns,
        List<String> missingBefore)
    {
        return fullExport ? allFqns : missingBefore;
    }
}
