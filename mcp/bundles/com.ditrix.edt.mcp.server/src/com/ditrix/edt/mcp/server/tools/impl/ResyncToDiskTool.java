/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.resync.ResyncFields;
import com.ditrix.edt.mcp.server.tools.resync.ResyncGuards;
import com.ditrix.edt.mcp.server.tools.resync.ResyncRevalidation;
import com.ditrix.edt.mcp.server.tools.resync.ResyncRefresh;
import com.ditrix.edt.mcp.server.tools.resync.ResyncSweep;
import com.ditrix.edt.mcp.server.tools.resync.ResaveTargets;
import com.ditrix.edt.mcp.server.tools.resync.DanglingReferences;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;

/**
 * Bulk re-synchronizes the in-memory BM model to the on-disk {@code src/}
 * {@code .mdo} files and reports any pre-existing BM&harr;disk desync.
 * <p>
 * <b>Why this exists.</b> A metadata write commits into the in-memory BM model
 * and {@link com.ditrix.edt.mcp.server.utils.BmTransactions#forceExportToDisk} flushes only the <em>single</em>
 * changed top object to disk. Objects created in earlier sessions (before that
 * per-object flush existed) live in the BM model and the
 * {@code Configuration.mdo} object list, yet have no {@code .mdo} on disk. The
 * desync is invisible until {@code update_database} / XML import fails with
 * "object file does not exist - /Subsystems/X.mdo; /Roles/Y.mdo; ...".
 * {@code clean_project} re-imports disk&rarr;BM (the wrong direction) and cannot
 * recreate the missing files.
 * <p>
 * This tool walks every top object of the project's BM model
 * ({@link com._1c.g5.v8.bm.core.IBmTransaction#getTopObjectIterator()}, which catches all kinds, not
 * just the collections an enumeration would special-case) and keeps only the
 * real metadata objects ({@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} - the ones that map to a {@code .mdo}
 * file), then computes which of them have no {@code .mdo} on disk and calls
 * {@link IBmModelManager#forceExport(com._1c.g5.v8.dt.core.platform.IDtProject, List)}
 * (via {@link com.ditrix.edt.mcp.server.utils.BmTransactions#forceExportToDisk}) for that MISSING SUBSET only, so
 * the absent {@code .mdo} files are (re)written under {@code src/}. The export
 * runs on the SWT UI thread, so re-serializing every object of a large
 * configuration there just to restore a handful of files would freeze the
 * workbench for no benefit; {@code fullExport=true} opts in to the
 * export-everything refresh when a full rewrite is actually wanted. Internal BM
 * top objects that are not {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} and therefore have no {@code .mdo} -
 * content forms ({@code com._1c.g5.v8.dt.form.model.Form}, persisted as
 * {@code .form}) and BSL module reference/context index objects
 * ({@code Module.bsl.mRIdx} / {@code Module.bsl.mCtxIdx}) - are excluded so they
 * are not mis-reported as a missing-{@code .mdo} desync. The full export itself
 * rewrites every {@code .mdo} and every content form's {@code Form.form}
 * ({@link com.ditrix.edt.mcp.server.utils.MetadataTopObjects#exportableSnapshot}); other content files (templates,
 * rights, command interfaces) are not rewritten.
 * <p>
 * <b>Scoped re-save.</b> {@code objects} names top objects or forms to re-write from
 * the model as they stand; a form resolves to its content form, so its
 * {@code Form.form} is rewritten. It is exclusive with the other write modes.
 * <p>
 * <b>Integrity report.</b> Before exporting, the tool computes the expected
 * {@code .mdo} path for each top object ({@code src/<TypeDir>/<Name>/<Name>.mdo},
 * via {@link com.ditrix.edt.mcp.server.utils.MetadataPathResolver#resolveTopObjectMdoPath(String)}) and records
 * the ones that are missing on disk - that set is the actual desync. After the
 * export it re-checks and reports anything still missing (normally none). With
 * default parameters the run is idempotent and writes nothing on an in-sync
 * project (the missing set is empty, so there is nothing to export and no model
 * change); a second run reports {@code 0} missing again.
 * <p>
 * <b>Dangling-reference cleanup.</b> Independently of the missing-{@code .mdo}
 * desync above, a {@code Configuration.mdo} can still <em>register</em> objects
 * that have neither a {@code .mdo} file nor a BM body - "dangling" / "orphaned"
 * entries left behind when an object's body was lost but its registration in a
 * Configuration reference collection ({@code webServices}, {@code commonForms},
 * {@code subsystems}, &hellip;) was not. EDT surfaces each as a
 * {@code md-reference-intergrity} warning ("a lost reference is set in field X
 * at position N"), and {@code update_database} / XML import fail because the
 * Configuration points at non-existent object bodies. {@code delete_metadata}
 * cannot remove them (no BM object to delete). These entries are
 * <b>unresolved EMF proxies</b> in the Configuration's many-valued
 * {@link com._1c.g5.v8.dt.metadata.mdclass.MdObject} references. This tool detects them with the same check the
 * codebase already uses for BM references - {@link org.eclipse.emf.ecore.InternalEObject#eIsProxy()}
 * combined, for a BM proxy URI, with
 * {@link com._1c.g5.v8.bm.core.BmUriUtil#extractTopObjectFqn(org.eclipse.emf.common.util.URI)} +
 * {@link com._1c.g5.v8.bm.core.IBmTransaction#getTopObjectByFqn(String)} returning {@code null} - so
 * only genuinely unresolvable entries are touched, never a valid reference. By
 * default the scan is REPORT-ONLY ({@code danglingFound} + {@code danglingDetails},
 * no model change). Removal is an explicit, destructive opt-in: when
 * {@code cleanDanglingReferences} is {@code true} the proxy elements are removed
 * from their collections inside a BM transaction and the {@code Configuration}
 * top object is re-exported, REWRITING {@code Configuration.mdo} so it no longer
 * registers them; the project then validates clean and {@code update_database}
 * unblocks. The removal is reported as {@code danglingRemovedCount} /
 * {@code danglingRemoved} ONLY after the transaction has committed - a failed
 * write task surfaces as {@code danglingWarning} with no removal claim. The scan
 * is idempotent (a clean project reports {@code danglingFound 0}).
 */
public class ResyncToDiskTool extends AbstractMetadataWriteTool
{
    public static final String NAME = "resync_to_disk"; //$NON-NLS-1$

    /** Input key: how long this call waits for the revalidation clean before answering with its jobId. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    static final int DEFAULT_WAIT_SECONDS = 20;

    static final int MAX_WAIT_SECONDS = 45;

    @Override
    public String getName()
    {
        return NAME;
    }

    /**
     * resync_to_disk itself never runs as a background job; its long part, the {@code revalidate=true} clean, is a
     * {@code clean_project} job handed to the caller ({@link CleanProjectTool#revalidationClean}), which reserves the
     * project for itself and would refuse itself inside a write job that already holds it. The export before it stays
     * synchronous and has no cancel point: its UI-thread part reads the model and hands save tasks to EDT, which
     * cannot recall them, and the wait for those saves is bounded by the export barrier.
     */
    @Override
    protected boolean jobModeRequested(Map<String, String> params)
    {
        return false;
    }

    @Override
    public String getDescription()
    {
        return "Write the in-memory model back out to the on-disk src/ files and report model-to-disk " //$NON-NLS-1$
            + "desync; fixes 'object file does not exist' failures and dangling Configuration.mdo " //$NON-NLS-1$
            + "references, and re-saves named objects or forms (objects) from the model without changing " //$NON-NLS-1$
            + "them. Direction MODEL -> DISK, the opposite of clean_project. Dangling references are " //$NON-NLS-1$
            + "REPORTED by default, not removed. Three opt-in modes are DESTRUCTIVE: re-exporting every " //$NON-NLS-1$
            + "object or re-saving named ones overwrites on-disk edits - a value the model does not hold, " //$NON-NLS-1$
            + "such as an enum literal EDT dropped on load, is lost for good - and removing dangling " //$NON-NLS-1$
            + "references rewrites Configuration.mdo. Role-rights entries whose object no longer exists are also REPORTED by " //$NON-NLS-1$
            + "default; call once to review them, then again with cleanOrphanRoleRights=true to remove " //$NON-NLS-1$
            + "the proven-absent ones. objects also reports the re-saved objects' EDT markers. revalidate=true runs " //$NON-NLS-1$
            + "clean_project as a job: an unfinished one returns its jobId - poll get_job_status; the export is " //$NON-NLS-1$
            + "already done. Parameters and examples: get_tool_guide('resync_to_disk')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .booleanProperty(ResyncFields.KEY_CLEAN_DANGLING_REFERENCES,
                "When true, REMOVE dangling/orphaned references from Configuration.mdo - entries " //$NON-NLS-1$
                    + "that register an object with no .mdo and no BM body (unresolved proxies), " //$NON-NLS-1$
                    + "the source of md-reference-intergrity 'lost reference' warnings that block " //$NON-NLS-1$
                    + "update_database / XML import. Destructive: rewrites Configuration.mdo. " //$NON-NLS-1$
                    + "Default: false - only report danglingFound + danglingDetails without " //$NON-NLS-1$
                    + "changing anything.") //$NON-NLS-1$
            .booleanProperty(ResyncFields.KEY_CLEAN_ORPHAN_ROLE_RIGHTS,
                "When true, REMOVE the role-rights entries (with their RLS) whose target object is " //$NON-NLS-1$
                    + "proven absent - rewrites those roles' Rights.rights. Entries judged undetermined " //$NON-NLS-1$
                    + "are never removed. Default: false - only report orphanRoleRights.") //$NON-NLS-1$
            .booleanProperty(ResyncFields.KEY_FULL_EXPORT,
                "When true, rewrite EVERY .mdo and every Form.form from the model (other content files, " //$NON-NLS-1$
                    + "such as templates and rights, are not rewritten): a full disk refresh, slow on a large " //$NON-NLS-1$
                    + "configuration - the export runs on the UI thread. " //$NON-NLS-1$
                    + "Default: false - export only the objects whose .mdo is missing on disk.") //$NON-NLS-1$
            .stringArrayProperty(ResyncFields.KEY_OBJECTS,
                "FQNs of metadata objects or forms to re-save from the model as they stand, unchanged, e.g. " //$NON-NLS-1$
                    + "['Catalog.Goods.Form.ItemForm'] (a form rewrites its Form.form) or ['Catalog.Goods']; " //$NON-NLS-1$
                    + "Russian type tokens accepted. Needs overwriteDiskEdits=true; not combinable with " //$NON-NLS-1$
                    + "fullExport, cleanDanglingReferences or cleanOrphanRoleRights.") //$NON-NLS-1$
            .booleanProperty(ResyncFields.KEY_OVERWRITE_DISK_EDITS,
                "Required confirmation for fullExport=true and for objects: re-exporting from the " //$NON-NLS-1$
                    + "in-memory model OVERWRITES on-disk edits, and a value EDT dropped on load (e.g. an " //$NON-NLS-1$
                    + "unknown enum literal) is lost for good. Default: false - both are rejected unless " //$NON-NLS-1$
                    + "this is true.") //$NON-NLS-1$
            .booleanProperty(ResyncFields.KEY_REVALIDATE,
                "When true, schedule a full project revalidation (clean build) after the export so " //$NON-NLS-1$
                    + "stale markers refresh. Default: false (export only).") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS, "With revalidate=true: seconds this call waits for the clean " //$NON-NLS-1$
                + "before returning its jobId, default " + DEFAULT_WAIT_SECONDS + ", integer 0.." + MAX_WAIT_SECONDS //$NON-NLS-1$ //$NON-NLS-2$
                + "; expiry does not cancel the clean", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return WrittenObjectMarkers.declareOutput(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the export succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT_NAME, "The project that was re-synchronized") //$NON-NLS-1$
            .integerProperty("objectsExported", //$NON-NLS-1$
                "Number of top objects queued for (re)writing - the missing subset by default, every " //$NON-NLS-1$
                    + ".mdo and Form.form when fullExport=true, the resolved ones with objects. The tool " //$NON-NLS-1$
                    + "waits for the export queue to drain before " //$NON-NLS-1$
                    + "answering, so a success normally means the writes have already run - but that " //$NON-NLS-1$
                    + "establishes the queue is empty, not that the bytes are correct (a platform-side " //$NON-NLS-1$
                    + "write failure is logged inside EDT), and the wait is skipped where the export " //$NON-NLS-1$
                    + "state cannot be observed") //$NON-NLS-1$
            .integerProperty("totalTopObjects", "Total metadata top objects walked in the BM model") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(ResyncFields.KEY_FULL_EXPORT, "Whether a full export of every top object was requested") //$NON-NLS-1$
            .integerProperty("missingBeforeCount", "Top objects that had no .mdo on disk before the export") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("missingBefore", "FQNs that were missing on disk before the export") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("stillMissingCount", "Top objects still missing on disk after the export") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("stillMissing", "FQNs still missing on disk after the export") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(ResyncFields.KEY_CLEAN_DANGLING_REFERENCES, "Whether dangling-reference removal was requested") //$NON-NLS-1$
            .integerProperty("danglingFound", "Dangling (unresolved-proxy) references detected in Configuration.mdo") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("danglingRemovedCount", "Dangling references actually removed (0 in report-only mode)") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("danglingRemoved", "Removed dangling entries: [{field, lostFqn, position}]") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("danglingDetails", "All dangling entries found: [{field, lostFqn, position}]") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("danglingWarning", "Set when the dangling scan/cleanup could not complete cleanly") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(ResyncFields.KEY_CLEAN_ORPHAN_ROLE_RIGHTS, "Whether orphaned role-rights removal was requested") //$NON-NLS-1$
            .integerProperty("orphanRoleRightsFound", //$NON-NLS-1$
                "Role-rights entries whose target is proven absent (the removable ones)") //$NON-NLS-1$
            .integerProperty("orphanRoleRightsUndetermined", //$NON-NLS-1$
                "Role-rights entries whose target does not resolve but whose absence could not be proven") //$NON-NLS-1$
            .integerProperty("orphanRoleRightsRemovedCount", "Entries actually removed (0 in report-only mode)") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("orphanRoleRights", //$NON-NLS-1$
                "Unresolved role-rights entries: [{role, target, verdict: absent|undetermined, rights, hasRls, " //$NON-NLS-1$
                    + "reason?}]") //$NON-NLS-1$
            .integerProperty("orphanRlsFieldsFound", //$NON-NLS-1$
                "RLS field references that do not resolve (the total; the list below is capped)") //$NON-NLS-1$
            .objectArrayProperty("orphanRlsFields", //$NON-NLS-1$
                "RLS field references that do not resolve (report-only): [{role, target, right, field}]") //$NON-NLS-1$
            .stringProperty("orphanRoleRightsWarning", //$NON-NLS-1$
                "Set when the orphaned role-rights sweep could not complete cleanly") //$NON-NLS-1$
            .booleanProperty(ResyncFields.KEY_REVALIDATE, "Whether a post-export revalidation was requested") //$NON-NLS-1$
            .stringProperty(ResyncRevalidation.KEY_REVALIDATE_WARNING,
                "Set when the optional post-export revalidation failed, was skipped or is still running") //$NON-NLS-1$
            .stringProperty(ResyncRevalidation.KEY_REVALIDATE_STATUS,
                "running while the revalidation clean continues as the job jobId") //$NON-NLS-1$
            .stringProperty(CleanProjectJobs.KEY_JOB_ID,
                "The clean_project job of a revalidation still running; poll get_job_status") //$NON-NLS-1$
            .objectArrayProperty(ResyncFields.KEY_RESAVED,
                "objects mode only: [{object, fqn, file, state}] - the requested address, the top object " //$NON-NLS-1$
                    + "re-saved, its project-relative file, and state written | unchanged (not proven " //$NON-NLS-1$
                    + "rewritten: same time stamp and size) | missing | unknown (no file path known)") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable summary of the outcome") //$NON-NLS-1$
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION))
            .build();
    }

    /** Markers are reported for the re-saved objects only; the other modes keep their reply unchanged. */
    @Override
    protected boolean reportsWrittenObjectMarkers(Map<String, String> params)
    {
        return params.get(ResyncFields.KEY_OBJECTS) != null;
    }

    /** Every re-saved object is a target, {@code Configuration} included when named. */
    @Override
    protected List<String> writtenObjectSlice(Map<String, String> params, List<String> exportedFqns)
    {
        return exportedFqns;
    }

    /**
     * @param waitSeconds how long the call waits for the clean job
     * @return the revalidation delegate; overridden only by tests, so the ORDER of the drain and
     *     the rebuild can be observed without a live workspace
     */
    UnaryOperator<String> revalidator(int waitSeconds)
    {
        return projectName -> CleanProjectTool.revalidationClean(projectName, waitSeconds * 1000L);
    }

    /** waitSeconds is refused before anything is resolved or written. */
    @Override
    protected String validateRequest(Map<String, String> params)
    {
        if (waitSeconds(params) == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        return super.validateRequest(params);
    }

    private static Integer waitSeconds(Map<String, String> params)
    {
        return BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        // Runs AFTER the export barrier, and off the UI thread. Revalidation first: it is the step
        // whose whole point is to read the exported bytes, so it must not be ordered behind a
        // best-effort report refresh that might return early.
        Integer wait = waitSeconds(params);
        String revalidated = ResyncRevalidation.revalidateAfterExport(params, result, drainEstablished,
            revalidator(wait == null ? DEFAULT_WAIT_SECONDS : wait.intValue()));
        return ResyncRefresh.refresh(params, revalidated, drainEstablished,
            json -> resultString(json, McpKeys.MESSAGE));
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        boolean revalidate = JsonUtils.extractBooleanArgument(params, ResyncFields.KEY_REVALIDATE, false);
        // Default FALSE (report-only): removing the dangling entries rewrites
        // Configuration.mdo, so the destructive step must be an explicit opt-in, never
        // a side effect of a diagnostic run.
        boolean cleanDangling = JsonUtils.extractBooleanArgument(params, ResyncFields.KEY_CLEAN_DANGLING_REFERENCES, false);
        // Default FALSE (report-only), like cleanDanglingReferences: the report IS the preview.
        boolean cleanOrphanRights = JsonUtils.extractBooleanArgument(params, ResyncFields.KEY_CLEAN_ORPHAN_ROLE_RIGHTS, false);
        // Default FALSE: only the objects whose .mdo is actually missing are exported;
        // true re-exports everything (a full disk refresh, slow on the UI thread).
        boolean fullExport = JsonUtils.extractBooleanArgument(params, ResyncFields.KEY_FULL_EXPORT, false);
        // Default FALSE: fullExport re-exports EVERY .mdo from the in-memory model and would
        // overwrite any on-disk edits, so it must be confirmed with overwriteDiskEdits=true.
        boolean overwriteDiskEdits = JsonUtils.extractBooleanArgument(params, ResyncFields.KEY_OVERWRITE_DISK_EDITS, false);
        List<String> objects = JsonArrayArguments.extractArrayArgument(params, ResyncFields.KEY_OBJECTS);
        String error = ResyncGuards.validate(params, objects, fullExport, cleanDangling, cleanOrphanRights,
            overwriteDiskEdits);
        if (error != null)
        {
            return error;
        }

        ProjectContext ctx = resolveProjectAndConfig(projectName);
        if (ctx.hasError())
        {
            return ctx.error;
        }

        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            return ToolResult.error("IBmModelManager not available").toJson(); //$NON-NLS-1$
        }
        IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return ToolResult.error("BM model not available for project: " + projectName).toJson(); //$NON-NLS-1$
        }
        if (objects != null)
        {
            return ResaveTargets.resave(ctx.project, bmModel, objects, revalidate, tx -> transactionScope(ctx, tx));
        }
        return ResyncSweep.export(projectName, ctx.project, bmModel, fullExport, cleanDangling, cleanOrphanRights,
            revalidate, () -> cleanDanglingReferences(ctx.config, bmModel, ctx.project, cleanDangling));
    }

    /** Read the configuration identity on the selected host, before opening the cleanup transaction. */
    public static DanglingReferences.DanglingResult cleanDanglingReferences(Configuration config, IBmModel bmModel,
        IProject project, boolean remove)
    {
        return DanglingReferences.clean(config, bmModel, project, remove, work -> readPreparation(project, work));
    }
}
