/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.swt.widgets.Display;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTopObjects;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.RoleRightsOrphans;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Bulk re-synchronizes the in-memory BM model to the on-disk {@code src/}
 * {@code .mdo} files and reports any pre-existing BM&harr;disk desync.
 * <p>
 * <b>Why this exists.</b> A metadata write commits into the in-memory BM model
 * and {@link BmTransactions#forceExportToDisk} flushes only the <em>single</em>
 * changed top object to disk. Objects created in earlier sessions (before that
 * per-object flush existed) live in the BM model and the
 * {@code Configuration.mdo} object list, yet have no {@code .mdo} on disk. The
 * desync is invisible until {@code update_database} / XML import fails with
 * "object file does not exist - /Subsystems/X.mdo; /Roles/Y.mdo; ...".
 * {@code clean_project} re-imports disk&rarr;BM (the wrong direction) and cannot
 * recreate the missing files.
 * <p>
 * This tool walks every top object of the project's BM model
 * ({@link IBmTransaction#getTopObjectIterator()}, which catches all kinds, not
 * just the collections an enumeration would special-case) and keeps only the
 * real metadata objects ({@link MdObject} - the ones that map to a {@code .mdo}
 * file), then computes which of them have no {@code .mdo} on disk and calls
 * {@link IBmModelManager#forceExport(com._1c.g5.v8.dt.core.platform.IDtProject, List)}
 * (via {@link BmTransactions#forceExportToDisk}) for that MISSING SUBSET only, so
 * the absent {@code .mdo} files are (re)written under {@code src/}. The export
 * runs on the SWT UI thread, so re-serializing every object of a large
 * configuration there just to restore a handful of files would freeze the
 * workbench for no benefit; {@code fullExport=true} opts in to the
 * export-everything refresh when a full rewrite is actually wanted. Internal BM
 * top objects that are not {@link MdObject} and therefore have no {@code .mdo} -
 * content forms ({@code com._1c.g5.v8.dt.form.model.Form}, persisted as
 * {@code .form}) and BSL module reference/context index objects
 * ({@code Module.bsl.mRIdx} / {@code Module.bsl.mCtxIdx}) - are excluded so they
 * are not mis-reported as a missing-{@code .mdo} desync. The full export itself
 * rewrites every {@code .mdo} and every content form's {@code Form.form}
 * ({@link MetadataTopObjects#exportableSnapshot}); other content files (templates,
 * rights, command interfaces) are not rewritten.
 * <p>
 * <b>Scoped re-save.</b> {@code objects} names top objects or forms to re-write from
 * the model as they stand; a form resolves to its content form, so its
 * {@code Form.form} is rewritten. It is exclusive with the other write modes.
 * <p>
 * <b>Integrity report.</b> Before exporting, the tool computes the expected
 * {@code .mdo} path for each top object ({@code src/<TypeDir>/<Name>/<Name>.mdo},
 * via {@link MetadataPathResolver#resolveTopObjectMdoPath(String)}) and records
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
 * {@link MdObject} references. This tool detects them with the same check the
 * codebase already uses for BM references - {@link InternalEObject#eIsProxy()}
 * combined, for a BM proxy URI, with
 * {@link BmUriUtil#extractTopObjectFqn(URI)} +
 * {@link IBmTransaction#getTopObjectByFqn(String)} returning {@code null} - so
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

    /** Param: opt-in flag to remove dangling/orphaned references from Configuration.mdo. */
    private static final String KEY_CLEAN_DANGLING_REFERENCES = "cleanDanglingReferences"; //$NON-NLS-1$

    /** Param: opt-in flag to remove role-rights entries whose target is proven absent. */
    private static final String KEY_CLEAN_ORPHAN_ROLE_RIGHTS = "cleanOrphanRoleRights"; //$NON-NLS-1$

    /** Param: opt-in flag to force-export every top object instead of the missing subset. */
    private static final String KEY_FULL_EXPORT = "fullExport"; //$NON-NLS-1$

    /** Param: required confirmation that a {@code fullExport} may overwrite on-disk edits. */
    private static final String KEY_OVERWRITE_DISK_EDITS = "overwriteDiskEdits"; //$NON-NLS-1$

    /** Param: opt-in flag to schedule a full project revalidation after the export. */
    private static final String KEY_REVALIDATE = "revalidate"; //$NON-NLS-1$

    /** Param: FQNs of top objects or forms to re-save from the model without changing them. */
    static final String KEY_OBJECTS = "objects"; //$NON-NLS-1$

    /** Result: the per-object outcome of a scoped re-save. */
    private static final String KEY_RESAVED = "resaved"; //$NON-NLS-1$

    /** Transit fields of a {@link #KEY_RESAVED} row: the file's state before the export. */
    private static final String PREVIOUS_MODIFIED = "previousModified"; //$NON-NLS-1$
    private static final String PREVIOUS_SIZE = "previousSize"; //$NON-NLS-1$

    /** Cap on how many FQNs are listed back in the JSON to keep responses bounded. */
    private static final int MAX_LISTED_FQNS = 500;

    /** The danglingWarning when vendor support kept the entries a cleanup was asked to remove. */
    static final String LOCKED_DANGLING_WARNING = "The dangling references were not removed: the " //$NON-NLS-1$
        + "configuration is under vendor support and its support rule does not allow changes (or that " //$NON-NLS-1$
        + "could not be checked). Nothing was changed in Configuration.mdo. Ask the user to allow changes " //$NON-NLS-1$
        + "in EDT's support settings (Configuration > Support > Support settings), then run resync_to_disk " //$NON-NLS-1$
        + "again with cleanDanglingReferences=true; this server does not change support settings."; //$NON-NLS-1$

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

    @Override
    public String getName()
    {
        return NAME;
    }

    /**
     * resync_to_disk never runs as a background job. Its {@code revalidate=true} step calls
     * {@link CleanProjectTool#cleanProject}, which reserves the project for a clean job of its own; inside a write
     * job that already holds the project that reservation would refuse itself. Giving this tool a job mode needs the
     * clean to run under the caller's reservation first (#1080).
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
            + "the proven-absent ones. objects also reports the re-saved objects' EDT markers; with " //$NON-NLS-1$
            + "revalidate=true the call takes about 6 s plus the marker wait. Parameters and examples: get_tool_guide('resync_to_disk')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .booleanProperty(KEY_CLEAN_DANGLING_REFERENCES,
                "When true, REMOVE dangling/orphaned references from Configuration.mdo - entries " //$NON-NLS-1$
                    + "that register an object with no .mdo and no BM body (unresolved proxies), " //$NON-NLS-1$
                    + "the source of md-reference-intergrity 'lost reference' warnings that block " //$NON-NLS-1$
                    + "update_database / XML import. Destructive: rewrites Configuration.mdo. " //$NON-NLS-1$
                    + "Default: false - only report danglingFound + danglingDetails without " //$NON-NLS-1$
                    + "changing anything.") //$NON-NLS-1$
            .booleanProperty(KEY_CLEAN_ORPHAN_ROLE_RIGHTS,
                "When true, REMOVE the role-rights entries (with their RLS) whose target object is " //$NON-NLS-1$
                    + "proven absent - rewrites those roles' Rights.rights. Entries judged undetermined " //$NON-NLS-1$
                    + "are never removed. Default: false - only report orphanRoleRights.") //$NON-NLS-1$
            .booleanProperty(KEY_FULL_EXPORT,
                "When true, rewrite EVERY .mdo and every Form.form from the model (other content files, " //$NON-NLS-1$
                    + "such as templates and rights, are not rewritten): a full disk refresh, slow on a large " //$NON-NLS-1$
                    + "configuration - the export runs on the UI thread. " //$NON-NLS-1$
                    + "Default: false - export only the objects whose .mdo is missing on disk.") //$NON-NLS-1$
            .stringArrayProperty(KEY_OBJECTS,
                "FQNs of metadata objects or forms to re-save from the model as they stand, unchanged, e.g. " //$NON-NLS-1$
                    + "['Catalog.Goods.Form.ItemForm'] (a form rewrites its Form.form) or ['Catalog.Goods']; " //$NON-NLS-1$
                    + "Russian type tokens accepted. Needs overwriteDiskEdits=true; not combinable with " //$NON-NLS-1$
                    + "fullExport, cleanDanglingReferences or cleanOrphanRoleRights.") //$NON-NLS-1$
            .booleanProperty(KEY_OVERWRITE_DISK_EDITS,
                "Required confirmation for fullExport=true and for objects: re-exporting from the " //$NON-NLS-1$
                    + "in-memory model OVERWRITES on-disk edits, and a value EDT dropped on load (e.g. an " //$NON-NLS-1$
                    + "unknown enum literal) is lost for good. Default: false - both are rejected unless " //$NON-NLS-1$
                    + "this is true.") //$NON-NLS-1$
            .booleanProperty(KEY_REVALIDATE,
                "When true, schedule a full project revalidation (clean build) after the export so " //$NON-NLS-1$
                    + "stale markers refresh. Default: false (export only).") //$NON-NLS-1$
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
            .booleanProperty(KEY_FULL_EXPORT, "Whether a full export of every top object was requested") //$NON-NLS-1$
            .integerProperty("missingBeforeCount", "Top objects that had no .mdo on disk before the export") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("missingBefore", "FQNs that were missing on disk before the export") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("stillMissingCount", "Top objects still missing on disk after the export") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("stillMissing", "FQNs still missing on disk after the export") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(KEY_CLEAN_DANGLING_REFERENCES, "Whether dangling-reference removal was requested") //$NON-NLS-1$
            .integerProperty("danglingFound", "Dangling (unresolved-proxy) references detected in Configuration.mdo") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("danglingRemovedCount", "Dangling references actually removed (0 in report-only mode)") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("danglingRemoved", "Removed dangling entries: [{field, lostFqn, position}]") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("danglingDetails", "All dangling entries found: [{field, lostFqn, position}]") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("danglingWarning", "Set when the dangling scan/cleanup could not complete cleanly") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(KEY_CLEAN_ORPHAN_ROLE_RIGHTS, "Whether orphaned role-rights removal was requested") //$NON-NLS-1$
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
            .booleanProperty(KEY_REVALIDATE, "Whether a post-export revalidation was requested") //$NON-NLS-1$
            .stringProperty("revalidateWarning", "Set when the optional post-export revalidation failed") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty(KEY_RESAVED,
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
        return params.get(KEY_OBJECTS) != null;
    }

    /** Every re-saved object is a target, {@code Configuration} included when named. */
    @Override
    protected List<String> writtenObjectSlice(Map<String, String> params, List<String> exportedFqns)
    {
        return exportedFqns;
    }

    /**
     * @return the revalidation delegate; overridden only by tests, so the ORDER of the drain and
     *     the rebuild can be observed without a live workspace
     */
    UnaryOperator<String> revalidator()
    {
        return CleanProjectTool::cleanProject;
    }

    /**
     * Runs the optional post-export revalidation and folds its warning into the result.
     * <p>
     * Deliberately here rather than in {@code executeOnUiThread}: {@code revalidate=true} asks for
     * a rebuild THAT SEES THE EXPORT, and inside the UI-thread body the export is still queued. A
     * local wait there would not do either - it would block the UI thread on EDT's own pipeline,
     * which is the deadlock this whole barrier is arranged to avoid. Running after the barrier
     * costs no second wait: the barrier has already done the waiting there was to do.
     * <p>
     * It is SKIPPED when the barrier could not observe the export at all. That state means the
     * bytes are UNKNOWN, not known-stale - but a rebuild is only worth running on bytes known to
     * be current, so running anyway could reproduce the defect this move fixes, with a different
     * cause and no way to tell afterwards.
     *
     * @param params the tool parameters
     * @param result the JSON produced so far
     * @param drainEstablished whether the export was observed to finish
     * @return the result, with {@code revalidateWarning} added when the revalidation reported one
     *     or was skipped
     */
    private String revalidateAfterExport(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        String projectName = params.get(McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isEmpty()
            || !JsonUtils.extractBooleanArgument(params, KEY_REVALIDATE, false))
        {
            return result;
        }
        if (!drainEstablished)
        {
            return withRevalidateWarning(result, "Revalidation was skipped: the export to disk " //$NON-NLS-1$
                + "could not be confirmed, and a rebuild started from unconfirmed bytes could " //$NON-NLS-1$
                + "report on a stale state. Re-run resync_to_disk with revalidate=true once the " //$NON-NLS-1$
                + "project reports ready."); //$NON-NLS-1$
        }
        // Reached only on a SUCCESS envelope (the base class does not call this otherwise), and a
        // failed export answers with an error - so "the export succeeded" is already established.
        String warning = runOptionalRevalidation(projectName, true, true, revalidator());
        return warning == null ? result : withRevalidateWarning(result, warning);
    }

    /**
     * Adds {@code revalidateWarning} to a result, leaving it untouched when it cannot be parsed.
     *
     * @param result the JSON produced so far
     * @param warning the warning to attach
     * @return the result with the warning attached
     */
    private static String withRevalidateWarning(String result, String warning)
    {
        try
        {
            JsonObject json = JsonParser.parseString(result).getAsJsonObject();
            json.addProperty("revalidateWarning", warning); //$NON-NLS-1$
            return GsonProvider.get().toJson(json);
        }
        catch (RuntimeException e)
        {
            Activator.logError("Could not attach a revalidation warning", e); //$NON-NLS-1$
            return result;
        }
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        // Runs AFTER the export barrier, and off the UI thread. Revalidation first: it is the step
        // whose whole point is to read the exported bytes, so it must not be ordered behind a
        // best-effort report refresh that might return early.
        String revalidated = revalidateAfterExport(params, result, drainEstablished);

        // This tool REPORTS on disk, and it sampled disk inside executeOnUiThread - before the
        // export queue had drained. Anything it found "still missing" there may exist by the time
        // the caller reads the answer, so the sample is retaken now that the wait has finished.
        // Reporting the earlier moment would describe a state that no longer exists.
        String projectName = params.get(McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isEmpty())
        {
            return revalidated;
        }
        try
        {
            JsonObject json = JsonParser.parseString(revalidated).getAsJsonObject();
            JsonElement resaved = json.get(KEY_RESAVED);
            if (resaved != null && resaved.isJsonArray())
            {
                com.ditrix.edt.mcp.server.utils.ProjectContext context =
                    com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
                File root = context.exists() ? projectRootOf(context.project()) : null;
                json.addProperty(McpKeys.MESSAGE, settleResaved(resaved.getAsJsonArray(), root, drainEstablished));
                return GsonProvider.get().toJson(json);
            }
            JsonElement before = json.get("missingBefore"); //$NON-NLS-1$
            if (before == null || !before.isJsonArray() || before.getAsJsonArray().isEmpty())
            {
                return revalidated;
            }
            List<String> candidates = new ArrayList<>();
            before.getAsJsonArray().forEach(e -> candidates.add(e.getAsString()));
            // The listed set is CAPPED at MAX_LISTED_FQNS, so on a large desync it is a subset,
            // and a subset cannot support a verdict about the WHOLE. Such a report is therefore
            // LABELLED rather than recomputed: silently returning the pre-barrier numbers was a
            // defect of its own (the caller was told files were absent that the barrier had in
            // fact waited out), but recomputing from the subset and publishing its count as the
            // project's would be worse - a response contradicting itself.
            JsonElement beforeCount = json.get("missingBeforeCount"); //$NON-NLS-1$
            boolean truncated = beforeCount != null && beforeCount.getAsInt() != candidates.size();

            // A TRUNCATED list cannot support a verdict about the whole project, and the structured
            // fields are documented as whole-project figures - so they are NOT overwritten from a
            // subset. Writing the subset's count into stillMissingCount would produce a response
            // that contradicts itself: missingBeforeCount 600 next to stillMissingCount 0 while
            // 100 unlisted files are still absent. The caveat is added FIRST, before any early
            // return, so it cannot be skipped by the "nothing changed" path below. It needs no
            // project either, so it is settled before the workspace is touched.
            if (truncated)
            {
                // Worded to SUPERSEDE, not merely to add: the summary above says "still missing
                // after export", and leaving that to stand next to a staleness note would make the
                // message argue with itself.
                json.addProperty(McpKeys.MESSAGE, resultString(json, McpKeys.MESSAGE)
                    + " Correction to the figures above: missingBefore/stillMissing list at most " //$NON-NLS-1$
                    + MAX_LISTED_FQNS + " entries while " + beforeCount.getAsInt() //$NON-NLS-1$
                    + " object(s) were missing, so stillMissing/stillMissingCount are the values " //$NON-NLS-1$
                    + "sampled at the earlier check and were NOT re-read afterwards. They may or " //$NON-NLS-1$
                    + "may not still hold; re-run resync_to_disk to get a current figure."); //$NON-NLS-1$
                return GsonProvider.get().toJson(json);
            }

            // Fully qualified: the base class has its own nested ProjectContext, which shadows
            // the shared resolver inside every subclass.
            com.ditrix.edt.mcp.server.utils.ProjectContext context = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
            if (!context.exists())
            {
                // `revalidated`, not `result`: the revalidation may already have attached a warning,
                // and every other exit from here preserves it. Returning the pre-revalidation
                // payload would drop exactly the news the caller needs.
                return revalidated;
            }
            List<String> stillMissing = findMissingMdoFiles(context.project(), candidates);
            // Compared as a SET, not by size: one file arriving while another disappears leaves the
            // count equal and the named entries wrong, which is the failure this refresh exists to
            // prevent rather than one it may reproduce.
            JsonElement previous = json.get("stillMissing"); //$NON-NLS-1$
            List<String> previousMissing = new ArrayList<>();
            if (previous != null && previous.isJsonArray())
            {
                previous.getAsJsonArray().forEach(e -> previousMissing.add(e.getAsString()));
            }
            if (new LinkedHashSet<>(previousMissing).equals(new LinkedHashSet<>(stillMissing)))
            {
                return revalidated;
            }
            json.add("stillMissing", GsonProvider.get().toJsonTree(stillMissing)); //$NON-NLS-1$
            json.addProperty("stillMissingCount", stillMissing.size()); //$NON-NLS-1$
            json.addProperty(McpKeys.MESSAGE,
                buildMessage(true, json.get("objectsExported").getAsInt(), //$NON-NLS-1$
                    json.get(KEY_FULL_EXPORT).getAsBoolean(), candidates.size(), stillMissing.size(),
                    json.get("danglingFound").getAsInt(), //$NON-NLS-1$
                    json.get("danglingRemovedCount").getAsInt() > 0, //$NON-NLS-1$
                    json.get(KEY_CLEAN_DANGLING_REFERENCES).getAsBoolean())
                    + orphanSummaryFrom(json));
            return GsonProvider.get().toJson(json);
        }
        catch (RuntimeException e)
        {
            // A result we cannot restate is still a valid result; never fail the call over the
            // freshness of a report field.
            Activator.logError("Could not refresh the resync disk report after the export wait", e); //$NON-NLS-1$
            return revalidated;
        }
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        boolean revalidate = JsonUtils.extractBooleanArgument(params, KEY_REVALIDATE, false);
        // Default FALSE (report-only): removing the dangling entries rewrites
        // Configuration.mdo, so the destructive step must be an explicit opt-in, never
        // a side effect of a diagnostic run.
        boolean cleanDangling = JsonUtils.extractBooleanArgument(params, KEY_CLEAN_DANGLING_REFERENCES, false);
        // Default FALSE (report-only), like cleanDanglingReferences: the report IS the preview.
        boolean cleanOrphanRights = JsonUtils.extractBooleanArgument(params, KEY_CLEAN_ORPHAN_ROLE_RIGHTS, false);
        // Default FALSE: only the objects whose .mdo is actually missing are exported; // NOSONAR explanatory comment, not commented-out code
        // true re-exports everything (a full disk refresh, slow on the UI thread).
        boolean fullExport = JsonUtils.extractBooleanArgument(params, KEY_FULL_EXPORT, false);
        // Default FALSE: fullExport re-exports EVERY .mdo from the in-memory model and would
        // overwrite any on-disk edits, so it must be confirmed with overwriteDiskEdits=true.
        boolean overwriteDiskEdits = JsonUtils.extractBooleanArgument(params, KEY_OVERWRITE_DISK_EDITS, false);
        List<String> objects = JsonUtils.extractArrayArgument(params, KEY_OBJECTS);
        if (params.get(KEY_OBJECTS) != null)
        {
            String objectsError = objectsGuardError(objects, fullExport, cleanDangling, cleanOrphanRights,
                overwriteDiskEdits);
            if (objectsError != null)
            {
                return objectsError;
            }
        }
        // Guard is an early-return BEFORE any BM read (unattended-safe): an unconfirmed fullExport
        // is rejected without touching the model. Only gates fullExport - the default missing-only
        // resync and cleanDanglingReferences paths are unaffected.
        String guardError = fullExportGuardError(fullExport, overwriteDiskEdits);
        if (guardError != null)
        {
            return guardError;
        }

        ProjectContext ctx = resolveProjectAndConfig(projectName);
        if (ctx.hasError())
        {
            return ctx.error;
        }

        IBmModelManager bmModelManager = Activator.getDefault().getBmModelManager();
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
            return resave(ctx, bmModel, objects, revalidate);
        }

        // Step 1: enumerate the real metadata top objects of the configuration via
        // the BM model. getTopObjectIterator() yields every IBmObject top object
        // regardless of kind (so nothing is missed the way a per-collection walk
        // could), and the collector keeps only MdObject instances - the ones that
        // map to a .mdo file - filtering out internal non-metadata top objects
        // (content forms, BSL module index objects) that have no .mdo by design.
        List<String> allFqns = MetadataTopObjects.snapshot(bmModel);

        // Step 2: integrity check BEFORE the export - which registered objects have
        // no .mdo on disk. This pre-export set is the real desync we are catching up.
        List<String> missingBefore = findMissingMdoFiles(ctx.project, allFqns);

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
        boolean exported = exportFqns.isEmpty() || BmTransactions.forceExportToDisk(ctx.project, exportFqns);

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
            findMissingMdoFilesWithWait(ctx.project, missingBefore, MDO_FLUSH_WAIT_MS, MDO_FLUSH_POLL_MS);

        // Step 5: clean dangling/orphaned references in Configuration.mdo. These are
        // unresolved proxies registered in the Configuration's MdObject collections
        // with no .mdo and no BM body - the source of md-reference-intergrity "lost
        // reference" warnings that block update_database / XML import. Detection and
        // (optional) removal run in a single BM task; when entries are removed the
        // Configuration top object is re-exported so Configuration.mdo no longer
        // registers them.
        DanglingResult dangling =
            cleanDanglingReferences(ctx.config, bmModel, ctx.project, cleanDangling);

        // Step 5b: role-rights entries whose target no longer exists (deleted outside EDT's delete
        // refactoring). Reported by default; only proven-absent entries are removed on request.
        RoleRightsOrphans.Sweep orphans = RoleRightsOrphans.sweep(ctx.project, bmModel, cleanOrphanRights);

        // Step 6 (optional, best-effort) does NOT happen here. Revalidation rebuilds FROM DISK,
        // and at this point the export it is supposed to validate is still queued - so running it
        // now would rebuild from the previous bytes and report on them, which is precisely the
        // guarantee the caller asked for by passing revalidate=true. It runs in
        // refreshAfterExportAwait instead, after the export barrier. That is also the thread
        // clean_project normally runs on: CleanProjectTool implements IMcpTool directly, so its
        // own calls are off the UI thread, and this was the odd one out.

        // The force-export swallows failures and returns false (unresolved
        // services/project, or the export threw). `exported` is true when the export
        // list was empty (a genuine in-sync no-op), so false here always means an
        // export was expected but did not run/succeed - report success:false so the
        // caller is not misled by a success envelope.
        boolean exportFailed = !exported;
        ToolResult result = exportFailed
            ? ToolResult.error("Force-export to disk did not run or failed (services/project/FQN " //$NON-NLS-1$
                + "unresolved or export threw); see message/objectsExported") //$NON-NLS-1$
            : ToolResult.success();
        result.put(McpKeys.PROJECT_NAME, projectName)
            .put("objectsExported", exported ? exportFqns.size() : 0) //$NON-NLS-1$
            .put("totalTopObjects", allFqns.size()) //$NON-NLS-1$
            .put(KEY_FULL_EXPORT, fullExport)
            .put(KEY_REVALIDATE, revalidate)
            .put("missingBeforeCount", missingBefore.size()) //$NON-NLS-1$
            .put("missingBefore", limit(missingBefore)) //$NON-NLS-1$
            .put("stillMissingCount", stillMissing.size()) //$NON-NLS-1$
            .put("stillMissing", limit(stillMissing)) //$NON-NLS-1$
            .put(KEY_CLEAN_DANGLING_REFERENCES, cleanDangling)
            .put("danglingFound", dangling.found) //$NON-NLS-1$
            .put("danglingRemovedCount", dangling.removedCount()) //$NON-NLS-1$
            // danglingRemoved: the entries actually removed (empty in report-only mode).
            // danglingDetails: every dangling entry found, shown even when nothing was
            // removed so a report-only run still surfaces what is dangling.
            .put("danglingRemoved", limitObjects(dangling.removedFromModel ? dangling.details //$NON-NLS-1$
                : Collections.emptyList()))
            .put("danglingDetails", limitObjects(dangling.details)); //$NON-NLS-1$
        if (dangling.warning != null)
        {
            result.put("danglingWarning", dangling.warning); //$NON-NLS-1$
        }
        putOrphanRoleRights(result, orphans, cleanOrphanRights);
        result.put(McpKeys.MESSAGE, buildMessage(exported, exported ? exportFqns.size() : 0, fullExport,
            missingBefore.size(), stillMissing.size(), dangling.found, dangling.removedFromModel,
            cleanDangling) + orphanSummary(orphans.scan.count(RoleRightsOrphans.Verdict.ABSENT),
                orphans.scan.count(RoleRightsOrphans.Verdict.UNDETERMINED), orphans.removed().size(),
                orphans.scan.rlsFields.size(), cleanOrphanRights));
        return result.toJson();
    }

    /**
     * Step 6 (optional, best-effort): refresh stale validation markers. Only runs when a
     * revalidation was requested AND the export actually succeeded - a failed export must
     * not then trigger a full clean build. Any failure is swallowed (logged) and surfaced
     * as the returned warning. The revalidation delegate is injected ({@link #revalidator()} in
     * production), so the reporting contract can be tested without a live workspace.
     *
     * @param projectName the project to revalidate
     * @param revalidate whether revalidation was requested
     * @param exported whether the export succeeded
     * @param revalidator the delegate that revalidates and returns a tool result envelope
     * @return the warning message when revalidation failed or was reported as failed, else {@code null}
     */
    static String runOptionalRevalidation(String projectName, boolean revalidate, boolean exported,
        UnaryOperator<String> revalidator)
    {
        if (revalidate && exported)
        {
            try
            {
                // clean_project REPORTS most failures instead of throwing (a missed clean-build
                // deadline, a project that went missing/closed). Ignoring the returned envelope
                // would let resync_to_disk claim success while EDT is still mid-rebuild.
                return revalidateWarningFrom(revalidator.apply(projectName));
            }
            catch (Exception e)
            {
                Activator.logError("Error revalidating after resync_to_disk: " + projectName, e); //$NON-NLS-1$
                return unwrapCauseMessage(e);
            }
        }
        return null;
    }

    /**
     * Extracts the warning to surface from a {@code clean_project} result envelope.
     *
     * <p>Uses the same error rule as the protocol layer: ONLY an explicit {@code success == false}
     * boolean marks an error payload, so a successful result that happens to carry an
     * {@code error}-named field is not mistaken for a failure.
     *
     * @param cleanResultJson the JSON returned by {@link CleanProjectTool#cleanProject(String)}
     * @return the message to report as {@code revalidateWarning}, or {@code null} when the
     *     revalidation succeeded (or the payload is not a readable envelope)
     */
    static String revalidateWarningFrom(String cleanResultJson)
    {
        if (cleanResultJson == null || cleanResultJson.isEmpty())
        {
            return null;
        }
        try
        {
            JsonElement element = JsonParser.parseString(cleanResultJson);
            if (!element.isJsonObject())
            {
                return null;
            }
            JsonObject obj = element.getAsJsonObject();
            JsonElement success = obj.get("success"); //$NON-NLS-1$
            boolean isError = success != null && success.isJsonPrimitive()
                && success.getAsJsonPrimitive().isBoolean() && !success.getAsBoolean();
            JsonElement status = obj.get("status"); //$NON-NLS-1$
            boolean stillRunning = status != null && status.isJsonPrimitive() && "running".equals(status.getAsString()); //$NON-NLS-1$
            if (!isError && stillRunning)
            {
                // A pending clean_project job answers success:true; the revalidation has NOT finished.
                return "Revalidation after resync is still running" //$NON-NLS-1$
                    + (obj.has("jobId") ? " as job " + obj.get("jobId").getAsString() : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    + "; poll get_job_status."; //$NON-NLS-1$
            }
            if (!isError)
            {
                return null;
            }
            JsonElement error = obj.get("error"); //$NON-NLS-1$
            if (error != null && error.isJsonPrimitive())
            {
                return "Revalidation after resync did not complete: " + error.getAsString(); //$NON-NLS-1$
            }
            return "Revalidation after resync did not complete."; //$NON-NLS-1$
        }
        catch (Exception e) // NOSONAR an unreadable envelope must not fail the resync itself
        {
            Activator.logError("Could not read the revalidation result envelope", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * The confirm guard for {@code fullExport}: a full export re-serializes EVERY
     * {@code .mdo} from the in-memory model and would OVERWRITE any edits made
     * directly on disk, so it must be explicitly confirmed with
     * {@code overwriteDiskEdits=true}. Returns the JSON error to short-circuit
     * {@link #executeOnUiThread} with when a {@code fullExport} was requested without
     * that confirmation, otherwise {@code null} (the call proceeds).
     * <p>
     * Pure and package-private so the gate can be unit-tested headlessly. It is a
     * pre-BM early return, so an unconfirmed {@code fullExport} never touches the
     * model (unattended-safe). Only {@code fullExport} is gated: the default
     * missing-only resync and the {@code cleanDanglingReferences} path both pass
     * {@code fullExport=false} and are never blocked.
     *
     * @param fullExport whether a full export of every top object was requested
     * @param overwriteDiskEdits whether the caller confirmed overwriting on-disk edits
     * @return the JSON error when the guard rejects, otherwise {@code null}
     */
    static String fullExportGuardError(boolean fullExport, boolean overwriteDiskEdits)
    {
        if (fullExport && !overwriteDiskEdits)
        {
            return ToolResult.error("fullExport=true rewrites EVERY .mdo and Form.form from the in-memory " //$NON-NLS-1$
                + "model and would overwrite on-disk edits, including values EDT dropped on load; " //$NON-NLS-1$
                + "pass overwriteDiskEdits=true to confirm.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The pre-model refusals of a scoped re-save: an empty list, a combination with another write
     * mode, or a missing {@code overwriteDiskEdits} confirmation. Pure, so it is unit-testable.
     *
     * @param objects the requested FQNs ({@code null} when the parameter was present but unreadable)
     * @param fullExport whether a full export was requested too
     * @param cleanDangling whether the dangling cleanup was requested too
     * @param cleanOrphanRights whether the orphaned role-rights cleanup was requested too
     * @param overwriteDiskEdits whether the caller confirmed overwriting on-disk edits
     * @return the JSON error, or {@code null} when the re-save may proceed
     */
    static String objectsGuardError(List<String> objects, boolean fullExport, boolean cleanDangling,
        boolean cleanOrphanRights, boolean overwriteDiskEdits)
    {
        if (objects == null || objects.isEmpty())
        {
            return ToolResult.error("objects is empty: name at least one FQN to re-save (e.g. " //$NON-NLS-1$
                + "['Catalog.Goods.Form.ItemForm']), or omit objects for the default resync.").toJson(); //$NON-NLS-1$
        }
        List<String> others = new ArrayList<>();
        if (fullExport)
        {
            others.add(KEY_FULL_EXPORT);
        }
        if (cleanDangling)
        {
            others.add(KEY_CLEAN_DANGLING_REFERENCES);
        }
        if (cleanOrphanRights)
        {
            others.add(KEY_CLEAN_ORPHAN_ROLE_RIGHTS);
        }
        if (!others.isEmpty())
        {
            return ToolResult.error("objects cannot be combined with " + String.join(", ", others) //$NON-NLS-1$ //$NON-NLS-2$
                + ": call resync_to_disk once with objects only, and separately for the other mode.").toJson(); //$NON-NLS-1$
        }
        if (!overwriteDiskEdits)
        {
            return ToolResult.error("objects re-saves " + objects //$NON-NLS-1$
                + " from the in-memory model and overwrites their files, including on-disk edits and " //$NON-NLS-1$
                + "values EDT dropped on load (check a form first with validate_form_model); pass " //$NON-NLS-1$
                + "overwriteDiskEdits=true to confirm.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The address a requested re-save FQN resolves through: the type token normalized, and a
     * content-form FQN ({@code Catalog.X.Form.Y.Form}, {@code CommonForm.Y.Form}) reduced to its form.
     *
     * @param requested the FQN as the caller wrote it
     * @return the normalized address
     */
    static String resaveAddress(String requested)
    {
        String normalized = MetadataTypeUtils.normalizeFqn(requested.trim());
        String[] parts = normalized.split("\\.", -1); //$NON-NLS-1$
        if ((parts.length == 3 || parts.length == 5) && FormElementWriter.isFormToken(parts[parts.length - 1]))
        {
            String form = normalized.substring(0, normalized.lastIndexOf('.'));
            if (FormElementWriter.parseFormPath(form) != null)
            {
                return form;
            }
        }
        return normalized;
    }

    /** One requested object resolved to the top object whose file a re-save rewrites. */
    private record ResaveTarget(String requested, String fqn, String file, EClass eClass)
    {
    }

    /**
     * The scoped re-save: resolves every requested FQN in one read, refuses the call when any of them
     * names no file-backed top object, then force-exports exactly the resolved ones. The model is not
     * changed; the export barrier waits for the files and {@link #settleResaved} reports them.
     */
    private String resave(ProjectContext ctx, IBmModel bmModel, List<String> objects, boolean revalidate)
    {
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        IProjectFileSystemSupport fs = provider == null ? null : provider.getProjectFileSystemSupport(ctx.project);
        List<String> refusals = new ArrayList<>();
        List<ResaveTarget> targets = BmTransactions.read(bmModel, "ResolveResaveTargets", (tx, pm) -> //$NON-NLS-1$
        {
            MetadataScope scope = transactionScope(ctx, tx);
            List<ResaveTarget> resolved = new ArrayList<>();
            for (String requested : objects)
            {
                Object target = resolveResaveTarget(scope, tx::getTopObjectByFqn, requested);
                if (target instanceof IBmObject top)
                {
                    IFile file = fs == null ? null : fs.getFile(top);
                    resolved.add(new ResaveTarget(requested, top.bmGetFqn(),
                        file == null ? null : file.getProjectRelativePath().toPortableString(), top.eClass()));
                }
                else
                {
                    refusals.add((String)target);
                }
            }
            return resolved;
        });
        // Checked outside the read: the first check creates EDT's exporters.
        for (ResaveTarget target : targets)
        {
            if (!MetadataTopObjects.hasExporter(target.eClass()))
            {
                refusals.add("'" + target.requested() + "' has no file of its own in EDT."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (!refusals.isEmpty())
        {
            return ToolResult.error("Nothing was re-saved. " + String.join(" ", refusals) //$NON-NLS-1$ //$NON-NLS-2$
                + " Address a top object as 'Type.Name' and a form as 'Type.Object.Form.Name' or " //$NON-NLS-1$
                + "'CommonForm.Name'; get_metadata_objects lists what exists.").toJson(); //$NON-NLS-1$
        }

        File root = projectRootOf(ctx.project);
        LinkedHashSet<String> fqns = new LinkedHashSet<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ResaveTarget target : targets)
        {
            fqns.add(target.fqn());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("object", target.requested()); //$NON-NLS-1$
            row.put("fqn", target.fqn()); //$NON-NLS-1$
            if (target.file() != null)
            {
                row.put("file", target.file()); //$NON-NLS-1$
                File onDisk = root == null ? null : new File(root, target.file());
                boolean existed = onDisk != null && onDisk.isFile();
                row.put(PREVIOUS_MODIFIED, Long.valueOf(existed ? onDisk.lastModified() : -1L));
                row.put(PREVIOUS_SIZE, Long.valueOf(existed ? onDisk.length() : -1L));
            }
            rows.add(row);
        }
        // A re-save writes no model state, so a failed export must reach the caller as unknown.
        WriteScope.recordExportOnlyCall();
        boolean exported = BmTransactions.forceExportToDisk(ctx.project, new ArrayList<>(fqns));
        if (!exported)
        {
            // A list submission can throw after queueing part of it, so some files may be rewritten.
            return ToolResult.errorWithUnknownMutationOutcome("EDT did not complete the re-save of " + fqns //$NON-NLS-1$
                + " (services unavailable or the export threw part-way); some of these files may already " //$NON-NLS-1$
                + "have been rewritten from the model. Check them on disk (git status) and retry once the " //$NON-NLS-1$
                + "project reports ready.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.success()
            .put(McpKeys.PROJECT_NAME, ctx.project.getName())
            .put("objectsExported", fqns.size()) //$NON-NLS-1$
            .put(KEY_REVALIDATE, revalidate)
            .put(KEY_RESAVED, rows)
            .put(McpKeys.MESSAGE, "Queued " + fqns.size() + " object(s) for re-save from the model.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /**
     * Resolves one requested FQN inside the caller's read: a form to its content form, a top object to
     * itself, and any other BM top object FQN verbatim (e.g. a content-form FQN in English).
     *
     * @param scope the project's resolution root
     * @param topByFqn the transaction's top-object lookup
     * @param requested the FQN as the caller wrote it
     * @return the {@link IBmObject} to export, or the refusal sentence naming the bad value
     */
    static Object resolveResaveTarget(MetadataScope scope, java.util.function.Function<String, IBmObject> topByFqn,
        String requested)
    {
        if (requested == null || requested.isBlank())
        {
            return "An empty FQN was given."; //$NON-NLS-1$
        }
        String address = resaveAddress(requested);
        MdObject object = MetadataNodeResolver.resolveAddress(scope, address, true);
        EObject top = null;
        if (object != null && FormElementWriter.parseFormPath(address) != null)
        {
            top = FormElementWriter.getEditableForm(object);
            if (top == null)
            {
                return "'" + requested + "' is a form with no managed content model to re-save."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        else if (object instanceof IBmObject bm && !bm.bmIsTop())
        {
            String ownerFqn = ownerFqnOf(bm);
            return "'" + requested + "' is stored inside its owner's file; re-save the owner" //$NON-NLS-1$ //$NON-NLS-2$
                + (ownerFqn == null ? "" : " '" + ownerFqn + "'") + " instead."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        else if (object != null)
        {
            top = object;
        }
        else
        {
            top = topByFqn.apply(MetadataTypeUtils.toCanonicalEnglishFqn(requested.trim()));
        }
        // A content form and a top-object lookup are top objects by construction.
        if (!(top instanceof IBmObject bmTop))
        {
            return "'" + requested + "' names no object in this project."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!MetadataTopObjects.isReexportableKind(bmTop.eClass()))
        {
            // A forced export of spreadsheet template content has written the file truncated.
            return "'" + requested + "' is content stored in a file of its own (" + bmTop.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + "); re-saving content other than a form is not supported. Re-save the owning metadata " //$NON-NLS-1$
                + "object to rewrite its .mdo, and edit a template's content with template_content."; //$NON-NLS-1$
        }
        return bmTop;
    }

    /** The FQN of the top object holding {@code member}, or {@code null} when it cannot be named. */
    private static String ownerFqnOf(IBmObject member)
    {
        try
        {
            IBmObject owner = member.bmGetTopObject();
            return owner == null || owner == member ? null : owner.bmGetFqn();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Re-reads the re-saved files after the export barrier, replaces each row's transit fields with
     * its {@code state} and returns the summary sentence.
     *
     * @param rows the {@link #KEY_RESAVED} rows, updated in place
     * @param projectRoot the project directory, or {@code null} when unknown
     * @return the result message
     */
    static String settleResaved(JsonArray rows, File projectRoot, boolean drainEstablished)
    {
        int written = 0;
        int unchanged = 0;
        int missing = 0;
        int unknown = 0;
        for (JsonElement element : rows)
        {
            JsonObject row = element.getAsJsonObject();
            JsonElement file = row.get("file"); //$NON-NLS-1$
            JsonElement modified = row.remove(PREVIOUS_MODIFIED);
            JsonElement size = row.remove(PREVIOUS_SIZE);
            String state;
            if (file == null || projectRoot == null || modified == null || size == null)
            {
                state = "unknown"; //$NON-NLS-1$
                unknown++;
            }
            else
            {
                state = fileState(new File(projectRoot, file.getAsString()), modified.getAsLong(), size.getAsLong());
                switch (state)
                {
                    case "written" -> written++; //$NON-NLS-1$
                    case "unchanged" -> unchanged++; //$NON-NLS-1$
                    default -> missing++;
                }
            }
            row.addProperty("state", state); //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        if (!drainEstablished)
        {
            sb.append("EDT did not confirm that the export finished, so these states are interim disk " //$NON-NLS-1$
                + "observations and a queued export may still write: "); //$NON-NLS-1$
        }
        sb.append("Re-saved ").append(rows.size()) //$NON-NLS-1$
            .append(" object(s) from the model: ").append(written).append(" file(s) rewritten"); //$NON-NLS-1$ //$NON-NLS-2$
        if (unchanged > 0)
        {
            sb.append(", ").append(unchanged) //$NON-NLS-1$
                .append(" not proven rewritten (same time stamp and size)"); //$NON-NLS-1$
        }
        if (missing > 0)
        {
            sb.append(", ").append(missing).append(drainEstablished ? " missing after the export" //$NON-NLS-1$
                : " not on disk yet"); //$NON-NLS-1$
        }
        if (unknown > 0)
        {
            sb.append(", ").append(unknown).append(" with no known file"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.append('.').toString();
    }

    /**
     * The on-disk outcome of a re-save for one file.
     *
     * @param file the file
     * @param previousModified its modification time before the export, {@code -1} when it did not exist
     * @param previousSize its size before the export, {@code -1} when it did not exist
     * @return {@code written}, {@code unchanged} or {@code missing}
     */
    static String fileState(File file, long previousModified, long previousSize)
    {
        if (!file.isFile())
        {
            return "missing"; //$NON-NLS-1$
        }
        return previousModified < 0 || file.lastModified() != previousModified || file.length() != previousSize
            ? "written" : "unchanged"; //$NON-NLS-1$ //$NON-NLS-2$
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
     * references are removed, {@link #cleanDanglingReferences} re-exports the
     * {@code Configuration} itself.
     *
     * @param fullExport {@code true} to export every top object
     * @param allFqns every metadata top-object FQN of the project
     * @param missingBefore the FQNs whose {@code .mdo} is missing on disk
     * @return the FQNs to force-export (never {@code null})
     */
    static List<String> selectExportFqns(boolean fullExport, List<String> allFqns,
        List<String> missingBefore)
    {
        return fullExport ? allFqns : missingBefore;
    }

    /**
     * Outcome of the dangling-reference scan/cleanup: how many dangling entries
     * were found, the per-entry detail of the ones removed, and an optional
     * best-effort warning when the BM task or Configuration re-export failed.
     * Package-private so the commit-honest reporting can be unit-tested.
     */
    static final class DanglingResult
    {
        /** Total dangling (unresolved-proxy) entries detected across all collections. */
        int found;
        /**
         * {@code true} when the detected entries were removed from the model AND the
         * BM write transaction committed. Set only by {@link #runRemovalWriteTask}
         * AFTER {@link BmTransactions#write} returned - never inside the task body,
         * where the commit has not happened yet.
         */
        boolean removedFromModel;
        /** Detail of each dangling entry: {@code field}, {@code lostFqn}, {@code position}. */
        final List<Map<String, Object>> details = new ArrayList<>();
        /** Non-{@code null} when detection/removal could not be performed cleanly. */
        String warning;

        /** Number of entries actually removed (0 in report-only mode). */
        int removedCount()
        {
            return removedFromModel ? found : 0;
        }
    }

    /**
     * Detects, and (when {@code remove} is {@code true}) removes, dangling /
     * orphaned references registered in the project's {@link Configuration}.
     * <p>
     * A dangling entry is an element of one of the Configuration's many-valued
     * {@link MdObject} reference collections ({@code catalogs}, {@code subsystems},
     * {@code webServices}, {@code commonForms}, {@code commonAttributes},
     * {@code commandGroups}, {@code sessionParameters}, {@code businessProcesses},
     * &hellip;) that is an <b>unresolved EMF proxy</b>: the referenced object has no
     * {@code .mdo} and no BM body, so EDT reports it as a
     * {@code md-reference-intergrity} "lost reference" warning and
     * {@code update_database} / XML import fail.
     * <p>
     * <b>Detection.</b> Every collection is read without proxy resolution
     * ({@code eGet(ref, false)}), and each element is tested with the same check
     * the codebase already uses for BM references:
     * {@link InternalEObject#eIsProxy()} is {@code true}, and - for a BM proxy URI
     * - {@link BmUriUtil#extractTopObjectFqn(URI)} +
     * {@link IBmTransaction#getTopObjectByFqn(String)} returning {@code null}
     * confirm the target genuinely does not exist. Only the EClass reference
     * features whose type is a subtype of {@link MdObject} are scanned, and a
     * non-proxy (resolvable) element is never touched, so a valid reference is
     * never removed.
     * <p>
     * <b>Removal.</b> When {@code remove} is {@code true} the proxy elements are
     * removed from their {@link EList}s inside the same BM write transaction; the
     * change is then flushed by re-exporting the {@code Configuration} top object
     * so {@code Configuration.mdo} no longer registers them. The removal is claimed
     * ({@code removedFromModel}) ONLY after the write task has returned, i.e. after
     * the transaction committed; a throwing task reports {@code danglingWarning}
     * and no removal. When {@code remove} is {@code false} the method only reports
     * what is dangling (no model change, no re-export). The operation is
     * idempotent: a clean Configuration yields {@code found == 0} and makes no
     * change. A removal into a configuration vendor support does not allow to change
     * only reports, in a read, with {@link #LOCKED_DANGLING_WARNING}.
     *
     * @param config the project configuration (a {@link IBmObject})
     * @param bmModel the project BM model
     * @param project the workspace project (for the Configuration re-export)
     * @param remove {@code true} to remove the dangling entries, {@code false} to
     *            only report them
     * @return the {@link DanglingResult} (never {@code null})
     */
    static DanglingResult cleanDanglingReferences(Configuration config, IBmModel bmModel,
        IProject project, boolean remove)
    {
        DanglingResult result = new DanglingResult();
        if (!(config instanceof IBmObject))
        {
            result.warning = "Configuration is not a BM object; dangling-reference scan skipped."; //$NON-NLS-1$
            return result;
        }
        ConfigurationIdentity identity = readPreparation(project, () -> {
            Configuration current = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                ? com.ditrix.edt.mcp.server.utils.ProjectContext.of(project.getName())
                    .resolveMetadataRootInTransaction().configuration() : config;
            return new ConfigurationIdentity(((IBmObject)current).bmGetId(),
                com.ditrix.edt.mcp.server.HostKind.current() == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                    ? ((IBmObject)current).bmGetFqn() : null);
        });
        final long configBmId = identity.id;

        // A configuration vendor support locks keeps its entries: scanned in a read, reported, never removed.
        if (remove && !configurationEditable(bmModel, configBmId))
        {
            scanReportOnly(result, bmModel, configBmId);
            if (result.found > 0 && result.warning == null)
            {
                result.warning = LOCKED_DANGLING_WARNING;
            }
            return result;
        }

        // Detection (and, when remove=true, mutation) run inside one BM write task so
        // the same transaction that observes the proxies also removes them atomically.
        // The task body only reports whether it removed anything IN the transaction; // NOSONAR explanatory comment, not commented-out code
        // the removedFromModel claim is made by runRemovalWriteTask AFTER
        // BmTransactions.write returned, i.e. only once the transaction actually
        // committed - a failed commit must not be reported as "Removed N".
        boolean committed = runRemovalWriteTask(result,
            () -> BmTransactions.<Boolean>write(bmModel, "CleanDanglingReferences", (tx, pm) -> //$NON-NLS-1$
            {
                Configuration cfg = (Configuration)tx.getObjectById(configBmId);
                if (cfg == null)
                {
                    result.warning = "Configuration not found in transaction; dangling-reference scan skipped."; //$NON-NLS-1$
                    return Boolean.FALSE;
                }
                return Boolean.valueOf(scanAndRemove(cfg, tx, remove, result));
            }));
        if (!committed)
        {
            return result;
        }

        // Flush the cleaned Configuration to disk so Configuration.mdo no longer
        // registers the removed proxies. Only needed when something was removed.
        if (result.removedFromModel && result.found > 0)
        {
            // The model changed here whatever happens next, and the re-export below is skipped when
            // the FQN cannot be named. Stated separately so a cleanup that could not name its file
            // is still a write in this project rather than the "queued nothing" reported above.
            WriteScope.recordWrite(project);
            String configFqn = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS ? identity.fqn : ((IBmObject)config).bmGetFqn();
            if (configFqn != null && !configFqn.isEmpty())
            {
                boolean reExported = BmTransactions.forceExportToDisk(project, configFqn);
                if (!reExported)
                {
                    result.warning = "Dangling entries removed in the model but Configuration.mdo " //$NON-NLS-1$
                        + "re-export failed; run resync_to_disk again or clean_project."; //$NON-NLS-1$
                }
            }
        }
        return result;
    }

    /** Whether EDT allows editing the configuration; a check that throws counts as "no" (fail closed). */
    private record ConfigurationIdentity(long id, String fqn) { }

    private static boolean configurationEditable(IBmModel bmModel, long configBmId)
    {
        try
        {
            return BmTransactions.read(bmModel, "DanglingVendorSupportCheck", //$NON-NLS-1$
                (tx, pm) -> Boolean.valueOf(VendorSupportGuard.allowsEdit(tx.getObjectById(configBmId))))
                .booleanValue();
        }
        catch (RuntimeException e)
        {
            Activator.logError("Vendor-support check for the dangling cleanup failed", e); //$NON-NLS-1$
            return false;
        }
    }

    /** Scans for dangling entries in a read transaction, changing nothing. */
    private static void scanReportOnly(DanglingResult result, IBmModel bmModel, long configBmId)
    {
        try
        {
            BmTransactions.read(bmModel, "FindDanglingReferences", (tx, pm) -> //$NON-NLS-1$
            {
                Configuration cfg = (Configuration)tx.getObjectById(configBmId);
                if (cfg == null)
                {
                    result.warning = "Configuration not found in transaction; dangling-reference scan skipped."; //$NON-NLS-1$
                    return Boolean.FALSE;
                }
                return Boolean.valueOf(scanAndRemove(cfg, tx, false, result));
            });
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error scanning dangling references in Configuration", e); //$NON-NLS-1$
            result.warning = unwrapCauseMessage(e);
        }
    }

    /**
     * Runs the dangling-removal BM write task and applies its outcome to
     * {@code result} with commit-honest reporting: {@code removedFromModel} is set
     * ONLY after the task has returned successfully - i.e. after
     * {@link BmTransactions#write} committed the transaction. Setting it inside the
     * task body would claim "Removed N" even when the commit subsequently fails and
     * the removal is rolled back.
     * <p>
     * When the task throws, no removal is claimed ({@code removedFromModel} stays
     * {@code false}, so {@link DanglingResult#removedCount()} is {@code 0} and
     * {@code danglingRemoved} stays empty); the failure is logged and surfaced as
     * {@code result.warning} instead - the existing warning plumbing.
     *
     * @param result the result the outcome is applied to
     * @param writeTask the BM write task; returns whether entries were removed
     *            inside the transaction
     * @return {@code true} when the task completed (the transaction committed),
     *         {@code false} when it threw
     */
    static boolean runRemovalWriteTask(DanglingResult result, Callable<Boolean> writeTask)
    {
        try
        {
            result.removedFromModel = Boolean.TRUE.equals(writeTask.call());
            return true;
        }
        catch (Exception e)
        {
            Activator.logError("Error cleaning dangling references in Configuration", e); //$NON-NLS-1$
            result.warning = unwrapCauseMessage(e);
            return false;
        }
    }

    /**
     * Scans every many-valued {@link MdObject} reference of the Configuration for
     * unresolved-proxy (dangling) elements, records them in {@code result}, and -
     * when {@code remove} is {@code true} - removes them from their {@link EList}.
     * <p>
     * Runs inside the supplied BM transaction so {@link #isDanglingReference} can
     * confirm a BM proxy's target is truly absent via
     * {@link IBmTransaction#getTopObjectByFqn(String)}.
     *
     * @return whether any dangling entry was removed INSIDE the transaction. The
     *         caller ({@link #runRemovalWriteTask}) turns this into the
     *         {@code removedFromModel} claim only after the transaction commits.
     */
    @SuppressWarnings("unchecked")
    private static boolean scanAndRemove(Configuration cfg, IBmTransaction tx, boolean remove,
        DanglingResult result)
    {
        boolean removedAny = false;
        for (EReference ref : cfg.eClass().getEAllReferences()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (!isCandidateReference(ref))
            {
                continue;
            }
            // Read WITHOUT resolving proxies: a dangling target must stay a proxy so
            // eIsProxy() can detect it; resolving a valid ref returns the real object.
            Object value = cfg.eGet(ref, false);
            if (!(value instanceof EList))
            {
                continue;
            }
            EList<EObject> list = (EList<EObject>)value;
            List<EObject> dangling = collectDangling(list, ref, tx, result);
            if (remove && !dangling.isEmpty())
            {
                list.removeAll(dangling);
                removedAny = true;
            }
        }
        return removedAny;
    }

    /**
     * Decides whether a Configuration reference is a candidate "lost reference at
     * position N" collection the md-reference-integrity check reports, i.e. a
     * many-valued, persisted, changeable {@link MdObject} reference. Single-valued,
     * derived/transient/volatile/unmodifiable and non-{@code MdObject} references
     * are never the dangling source and are skipped.
     */
    private static boolean isCandidateReference(EReference ref)
    {
        if (!ref.isMany())
        {
            // Single-valued references are not the "lost reference at position N"
            // collections the md-reference-intergrity check reports; skip them.
            return false;
        }
        if (ref.isDerived() || ref.isTransient() || ref.isVolatile() || !ref.isChangeable())
        {
            // Derived/computed collections are not the persisted Configuration.mdo
            // registrations and may be unmodifiable - never the dangling source.
            return false;
        }
        return isMdObjectReference(ref);
    }

    /**
     * Scans a single many-valued reference's {@code list} for dangling proxies,
     * recording each into {@code result} (incrementing {@code result.found} and
     * appending a {field, lostFqn, position} detail entry), and returns the dangling
     * elements in encounter order. Positions are taken from a snapshot walk so the
     * reported position matches the original .mdo layout even when the caller later
     * removes earlier entries. Does not mutate {@code list}.
     */
    private static List<EObject> collectDangling(EList<EObject> list, EReference ref,
        IBmTransaction tx, DanglingResult result)
    {
        // Walk a snapshot of positions so the reported position matches the
        // original .mdo layout even as earlier entries are removed.
        List<EObject> dangling = new ArrayList<>();
        int position = 0;
        for (EObject element : list)
        {
            if (element != null && isDanglingReference(element, tx))
            {
                result.found++;
                String lostFqn = proxyFqnOf(element);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("field", ref.getName()); //$NON-NLS-1$
                entry.put("lostFqn", lostFqn != null ? lostFqn : "(unknown)"); //$NON-NLS-1$ //$NON-NLS-2$
                entry.put("position", Integer.valueOf(position)); //$NON-NLS-1$
                result.details.add(entry);
                dangling.add(element);
            }
            position++;
        }
        return dangling;
    }

    /**
     * Returns {@code true} when {@code ref} points at metadata objects, i.e. its
     * reference type is a subtype of {@link MdObject}. The Configuration also holds
     * non-{@code MdObject} references (e.g. the default-language/object pointers)
     * that are not part of the "lost reference" collections, so they are excluded.
     */
    private static boolean isMdObjectReference(EReference ref)
    {
        return ref.getEReferenceType() != null
            && MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(ref.getEReferenceType());
    }

    /**
     * Tests whether a Configuration reference element is a dangling (unresolvable)
     * entry, using the same approach the codebase applies to BM references.
     * <p>
     * The element is dangling when it is an EMF proxy that cannot be resolved: it is
     * an {@link InternalEObject} with {@link InternalEObject#eIsProxy()} set, and -
     * when the proxy URI is a BM URI - its target top object is absent from the
     * transaction ({@link IBmTransaction#getTopObjectByFqn(String)} is {@code null}).
     * A non-proxy element (a real, resolvable object) is never dangling, so a valid
     * reference is never removed.
     */
    private static boolean isDanglingReference(EObject element, IBmTransaction tx)
    {
        if (!(element instanceof InternalEObject))
        {
            return false;
        }
        InternalEObject internal = (InternalEObject)element;
        if (!internal.eIsProxy())
        {
            // Resolvable / already-resolved object: a genuine reference, never removed.
            return false;
        }
        URI proxyUri = internal.eProxyURI();
        if (proxyUri == null)
        {
            // A proxy with no URI cannot be resolved at all: dangling by definition.
            return true;
        }
        if (BmUriUtil.isBmUri(proxyUri))
        {
            // BM proxy: confirm the target top object genuinely does not exist before
            // treating it as dangling, so a not-yet-loaded-but-present object is kept.
            String fqn = BmUriUtil.extractTopObjectFqn(proxyUri);
            if (fqn == null || fqn.isEmpty())
            {
                return true;
            }
            return tx.getTopObjectByFqn(fqn) == null;
        }
        // Non-BM proxy on an MdObject reference: try one last resolution against the
        // element's own resource set; only if it stays an unresolved proxy is it
        // dangling. EcoreUtil.resolve returns the proxy unchanged when it cannot be
        // resolved, so an equal-and-still-proxy result means genuinely unresolvable.
        EObject resolved = EcoreUtil.resolve(element, element);
        return resolved == element && ((InternalEObject)resolved).eIsProxy();
    }

    /**
     * Extracts the lost FQN reported by a dangling proxy for the
     * {@code danglingRemoved} report. For a BM proxy URI this is the referenced top
     * object FQN (e.g. {@code "WebService.TestService"}); otherwise the raw proxy
     * URI string, or {@code null} when none is available.
     */
    private static String proxyFqnOf(EObject element)
    {
        if (!(element instanceof InternalEObject))
        {
            return null;
        }
        URI proxyUri = ((InternalEObject)element).eProxyURI();
        if (proxyUri == null)
        {
            return null;
        }
        if (BmUriUtil.isBmUri(proxyUri))
        {
            String fqn = BmUriUtil.extractTopObjectFqn(proxyUri);
            if (fqn != null && !fqn.isEmpty())
            {
                return fqn;
            }
        }
        return proxyUri.toString();
    }

    /**
     * Returns the subset of the given FQNs whose expected {@code .mdo} file does
     * not exist on disk under {@code src/}.
     * <p>
     * The expected path is {@code src/<TypeDir>/<Name>/<Name>.mdo}, resolved via
     * {@link MetadataPathResolver#resolveTopObjectMdoPath(String)}. FQNs whose type
     * has no {@code src/} directory layout (e.g. {@code Language}, {@code Style},
     * or the {@code Configuration} root) are skipped rather than reported as
     * missing, since they are not stored as an own {@code .mdo} under a type
     * directory. The on-disk filesystem is checked directly (not the possibly
     * stale workspace resource tree) so the result reflects reality immediately.
     *
     * @param project the workspace project
     * @param fqns the FQNs to check
     * @return the FQNs with a missing {@code .mdo} (never {@code null})
     */
    private static List<String> findMissingMdoFiles(IProject project, List<String> fqns)
    {
        File projectRoot = projectRootOf(project);
        if (projectRoot == null)
        {
            return new ArrayList<>();
        }
        return findMissingMdoFiles(projectRoot, fqns);
    }

    /**
     * Re-checks the given FQNs against disk with a short bounded wait, so a
     * {@code .mdo} that the post-export flush is about to write is counted as
     * present rather than mis-reported as still missing.
     * <p>
     * The check runs immediately and then re-polls only the FQNs still missing,
     * sleeping {@code pollMs} between rounds, until either nothing is missing or the
     * cumulative {@code waitMs} budget is exhausted. The first round is free (no
     * sleep), so an already-flushed configuration returns at once; the wait is only
     * paid while files are genuinely still landing. Returns the FQNs whose
     * {@code .mdo} is still absent after the budget elapses.
     *
     * @param project the workspace project
     * @param fqns the FQNs to re-check (typically the pre-export missing set)
     * @param waitMs total time budget in milliseconds for the file to appear
     * @param pollMs sleep between re-checks in milliseconds
     * @return the FQNs still missing on disk after the bounded wait (never {@code null})
     */
    private static List<String> findMissingMdoFilesWithWait(IProject project, List<String> fqns, long waitMs,
        long pollMs)
    {
        File projectRoot = projectRootOf(project);
        if (projectRoot == null)
        {
            return new ArrayList<>();
        }
        return findMissingMdoFilesWithWait(projectRoot, fqns, waitMs, pollMs);
    }

    /**
     * Filesystem core of {@link #findMissingMdoFilesWithWait(IProject, List, long, long)}:
     * polls {@code projectRoot} for each FQN's expected {@code .mdo} until none are
     * missing or the {@code waitMs} budget is spent. Decoupled from
     * {@link IProject} so the bounded-wait behaviour can be unit-tested against a
     * plain temp directory.
     * <p>
     * This runs on the SWT UI thread (the tool's {@code executeOnUiThread} is
     * invoked inside {@link Display#syncExec}). A bare {@link Thread#sleep} poll
     * would freeze the workbench for the whole budget AND - if any part of the
     * post-export {@code .mdo} flush tail is posted back to the UI thread
     * (asyncExec / a UI job) - starve that flush so the file never lands during
     * the wait, defeating the purpose. So when on the UI thread we PUMP the event
     * loop between existence re-checks (mirroring
     * {@code GetContentAssistTool.waitForResourceReadiness}/{@code pumpUi}): drain
     * {@link Display#readAndDispatch()}, which keeps the workbench responsive and
     * lets any UI-thread-scheduled flush run, and only sleep briefly when there
     * are no pending events. When {@link Display#getCurrent()} is {@code null}
     * (a non-UI / headless caller, including the unit tests) we fall back to the
     * plain sleep loop, since that path is not on the UI thread.
     */
    static List<String> findMissingMdoFilesWithWait(File projectRoot, List<String> fqns, long waitMs,
        long pollMs)
    {
        long deadline = System.currentTimeMillis() + Math.max(0L, waitMs);
        List<String> missing = findMissingMdoFiles(projectRoot, fqns);
        // Display.getCurrent() is null off the UI thread (and in headless tests, where
        // no SWT display thread exists); only then is the plain sleep path safe.
        Display display = com.ditrix.edt.mcp.server.HostKind.current() == com.ditrix.edt.mcp.server.HostKind.HEADLESS
            ? null : Display.getCurrent();
        while (!missing.isEmpty() && System.currentTimeMillis() < deadline)
        {
            if (display != null)
            {
                // On the UI thread: drain queued events so the workbench stays
                // responsive and any UI-scheduled flush tail can run. Only sleep
                // briefly when there is nothing to dispatch, to keep the poll bounded.
                if (!display.readAndDispatch())
                {
                    sleepQuietly(Math.max(1L, pollMs));
                }
            }
            else
            {
                // Non-UI / headless caller: plain bounded sleep between re-checks.
                if (!sleepQuietly(Math.max(1L, pollMs)))
                {
                    break;
                }
            }
            // Re-check only the still-missing subset: a file that already appeared
            // stays present, so it never returns to the missing set.
            missing = findMissingMdoFiles(projectRoot, missing);
        }
        return missing;
    }

    /**
     * Sleeps for {@code millis}, restoring the interrupt flag on interruption.
     *
     * @return {@code true} if it slept the full duration, {@code false} if it was
     *         interrupted (the caller should stop waiting)
     */
    private static boolean sleepQuietly(long millis)
    {
        try
        {
            Thread.sleep(millis);
            return true;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Filesystem core of {@link #findMissingMdoFiles(IProject, List)}: returns the
     * FQNs whose {@code .mdo} is absent under {@code projectRoot} right now (the
     * expected path - {@code src/<TypeDir>/<Name>/<Name>.mdo} relative to the
     * project root - comes from
     * {@link MetadataPathResolver#resolveTopObjectMdoPath(String)}). Decoupled
     * from {@link IProject} so it (and the bounded-wait variant) can be unit-tested.
     */
    static List<String> findMissingMdoFiles(File projectRoot, List<String> fqns)
    {
        List<String> missing = new ArrayList<>();
        for (String fqn : fqns)
        {
            String relative = MetadataPathResolver.resolveTopObjectMdoPath(fqn);
            if (relative == null)
            {
                // Type has no own .mdo file under a type directory: not a desync candidate.
                continue;
            }
            File mdoFile = new File(projectRoot, relative);
            if (!mdoFile.isFile())
            {
                missing.add(fqn);
            }
        }
        return missing;
    }

    /**
     * Resolves the project's root directory as a {@link File}, or {@code null}
     * when the project has no on-disk location.
     */
    private static File projectRootOf(IProject project)
    {
        IPath location = project.getLocation();
        if (location == null)
        {
            return null;
        }
        return location.toFile();
    }

    /** Caps a list to {@link #MAX_LISTED_FQNS} entries for a bounded JSON response. */
    private static List<String> limit(List<String> values)
    {
        if (values.size() <= MAX_LISTED_FQNS)
        {
            return values;
        }
        return new ArrayList<>(values.subList(0, MAX_LISTED_FQNS));
    }

    /** Caps a list of detail maps to {@link #MAX_LISTED_FQNS} entries. */
    private static List<Map<String, Object>> limitObjects(List<Map<String, Object>> values)
    {
        if (values.size() <= MAX_LISTED_FQNS)
        {
            return values;
        }
        return new ArrayList<>(values.subList(0, MAX_LISTED_FQNS));
    }

    /** Builds a concise human-readable summary of the outcome. */
    private static String buildMessage(boolean exported, int objectsExported, boolean fullExport,
        int missingBefore, int stillMissing, int danglingFound, boolean danglingRemovedFromModel,
        boolean cleanDangling)
    {
        StringBuilder sb = new StringBuilder();
        if (!exported)
        {
            sb.append("Export to disk did not run (services/project unavailable). ").append(missingBefore) //$NON-NLS-1$
                .append(" object(s) were missing on disk before the attempt."); //$NON-NLS-1$
        }
        else if (fullExport)
        {
            sb.append("Re-exported all ").append(objectsExported).append(" top object(s) to src/. "); //$NON-NLS-1$ //$NON-NLS-2$
            if (missingBefore == 0)
            {
                sb.append("Already in sync: no .mdo files were missing."); //$NON-NLS-1$
            }
            else
            {
                appendMissingOutcome(sb, missingBefore, stillMissing);
            }
        }
        else if (missingBefore == 0)
        {
            sb.append("Already in sync: no .mdo files were missing, nothing to export."); //$NON-NLS-1$
        }
        else
        {
            appendMissingOutcome(sb, missingBefore, stillMissing);
        }
        // Dangling-reference summary.
        sb.append(' ');
        if (danglingFound == 0)
        {
            sb.append("No dangling references in Configuration.mdo."); //$NON-NLS-1$
        }
        else if (danglingRemovedFromModel)
        {
            sb.append("Removed ").append(danglingFound) //$NON-NLS-1$
                .append(" dangling reference(s) from Configuration.mdo."); //$NON-NLS-1$
        }
        else
        {
            sb.append("Found ").append(danglingFound) //$NON-NLS-1$
                .append(" dangling reference(s) in Configuration.mdo"); //$NON-NLS-1$
            sb.append(cleanDangling
                ? " (not removed - see danglingWarning)." //$NON-NLS-1$
                : " (report-only; pass cleanDanglingReferences=true to remove them)."); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /** Adds the orphaned role-rights report (and removal outcome) to the result. */
    private static void putOrphanRoleRights(ToolResult result, RoleRightsOrphans.Sweep orphans, boolean clean)
    {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (RoleRightsOrphans.Entry entry : orphans.scan.entries)
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", entry.role); //$NON-NLS-1$
            row.put("target", entry.target); //$NON-NLS-1$
            row.put("verdict", entry.verdict.label()); //$NON-NLS-1$
            row.put("rights", entry.rights); //$NON-NLS-1$
            row.put("hasRls", Boolean.valueOf(entry.hasRls)); //$NON-NLS-1$
            if (entry.reason != null)
            {
                row.put("reason", entry.reason); //$NON-NLS-1$
            }
            entries.add(row);
        }
        List<Map<String, Object>> fields = new ArrayList<>();
        for (RoleRightsOrphans.RlsField field : orphans.scan.rlsFields)
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", field.role); //$NON-NLS-1$
            row.put("target", field.target); //$NON-NLS-1$
            row.put("right", field.right); //$NON-NLS-1$
            row.put("field", field.field); //$NON-NLS-1$
            fields.add(row);
        }
        result.put(KEY_CLEAN_ORPHAN_ROLE_RIGHTS, clean)
            .put("orphanRoleRightsFound", orphans.scan.count(RoleRightsOrphans.Verdict.ABSENT)) //$NON-NLS-1$
            .put("orphanRoleRightsUndetermined", //$NON-NLS-1$
                orphans.scan.count(RoleRightsOrphans.Verdict.UNDETERMINED))
            .put("orphanRoleRightsRemovedCount", orphans.removed().size()) //$NON-NLS-1$
            .put("orphanRoleRights", limitObjects(entries)) //$NON-NLS-1$
            .put("orphanRlsFieldsFound", fields.size()) //$NON-NLS-1$
            .put("orphanRlsFields", limitObjects(fields)); //$NON-NLS-1$
        if (orphans.warning != null)
        {
            result.put("orphanRoleRightsWarning", orphans.warning); //$NON-NLS-1$
        }
    }

    /** The orphaned role-rights sentence restated from a result JSON; empty when its fields are absent. */
    static String orphanSummaryFrom(JsonObject json)
    {
        JsonElement found = json.get("orphanRoleRightsFound"); //$NON-NLS-1$
        JsonElement undetermined = json.get("orphanRoleRightsUndetermined"); //$NON-NLS-1$
        JsonElement removed = json.get("orphanRoleRightsRemovedCount"); //$NON-NLS-1$
        JsonElement fields = json.get("orphanRlsFieldsFound"); //$NON-NLS-1$
        JsonElement clean = json.get(KEY_CLEAN_ORPHAN_ROLE_RIGHTS);
        if (found == null || undetermined == null || removed == null || fields == null || clean == null)
        {
            return ""; //$NON-NLS-1$
        }
        return orphanSummary(found.getAsInt(), undetermined.getAsInt(), removed.getAsInt(),
            fields.getAsInt(), clean.getAsBoolean());
    }

    /**
     * The orphaned role-rights sentence appended to the summary. Pure.
     *
     * @param absent entries proven absent
     * @param undetermined unresolved entries whose absence is not proven
     * @param removed entries removed
     * @param rlsFields dangling RLS field references
     * @param clean whether removal was requested
     * @return the sentence, starting with a space; empty when there is nothing to say
     */
    static String orphanSummary(int absent, int undetermined, int removed, int rlsFields, boolean clean)
    {
        if (absent == 0 && undetermined == 0 && rlsFields == 0)
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder(" Role rights: "); //$NON-NLS-1$
        if (removed > 0)
        {
            sb.append("removed ").append(removed).append(" entry(ies) on deleted objects"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            sb.append(absent).append(" entry(ies) on deleted objects"); //$NON-NLS-1$
            if (absent > 0)
            {
                sb.append(clean ? " (not removed - see orphanRoleRightsWarning)" //$NON-NLS-1$
                    : " (report-only; pass cleanOrphanRoleRights=true to remove them)"); //$NON-NLS-1$
            }
        }
        if (undetermined > 0)
        {
            sb.append("; ").append(undetermined) //$NON-NLS-1$
                .append(" unresolved entry(ies) kept - absence not proven, see each reason"); //$NON-NLS-1$
        }
        if (rlsFields > 0)
        {
            sb.append("; ").append(rlsFields) //$NON-NLS-1$
                .append(" RLS field reference(s) do not resolve (report-only)"); //$NON-NLS-1$
        }
        return sb.append('.').toString();
    }

    /** Appends the missing-before/still-missing outcome shared by both export modes. */
    private static void appendMissingOutcome(StringBuilder sb, int missingBefore, int stillMissing)
    {
        sb.append(missingBefore)
            .append(" object(s) had no .mdo on disk before and were written out"); //$NON-NLS-1$
        if (stillMissing == 0)
        {
            sb.append("; all are present now."); //$NON-NLS-1$
        }
        else
        {
            sb.append("; ").append(stillMissing).append(" still missing after export."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
