/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.rename.HostedRename.IRenameAction;
import com.ditrix.edt.mcp.server.tools.rename.RenameConfirmJobs;
import com.ditrix.edt.mcp.server.tools.rename.RenameOperation;
import com.ditrix.edt.mcp.server.tools.rename.RenameOptions;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight.CascadeSettler;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreviewJobs;
import com.ditrix.edt.mcp.server.tools.rename.RenameReports.HandlerNote;
import com.ditrix.edt.mcp.server.tools.rename.RenameReports;
import com.ditrix.edt.mcp.server.tools.rename.RenameTextPolicy;
import com.ditrix.edt.mcp.server.utils.AutosortWait;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.FormHandlerHints;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;

/**
 * Tool to rename a metadata object, one of its members, or a managed-form element, with
 * full refactoring support.
 *
 * Two-phase workflow:
 * 1. Preview mode (confirm=false, default): Returns list of affected refactoring items and problems.
 * 2. Execute mode (confirm=true): Performs the rename with all cascading code updates.
 * <p>
 * A form-element FQN ({@code Type.Object.Form.FormName.<Kind>.Name}, or its
 * {@code CommonForm.FormName.<Kind>.Name} variant) is dispatched to its own branch in the
 * service and renamed through EDT's own form refactoring; every other FQN takes the mdclass
 * path. Both branches produce the same preview / apply contract, so nothing in this adapter
 * distinguishes them - see {@link com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService} for what each cascade covers and
 * which form shapes it refuses.
 * <p>
 * Routes rename requests to {@link RenameOperation} and the metadata rename service. The thread boundary follows EDT's own rename (issue
 * #975): a preview is computed on a background job thread, as EDT's rename computes its refactoring
 * on a forked worker, so EDT's UI thread stays free and the deadline can cancel the passes that poll
 * their monitor; a confirm is a job too (#1080) and still applies on the UI thread, where EDT's wizard performs it.
 */
public class RenameMetadataObjectTool implements IMcpTool
{
    public static final String NAME = "rename_metadata_object"; //$NON-NLS-1$

    final RenameReports reports;
    final RenamePreviewJobs previews;
    private final RenameOperation operation;

    /** Production instance: settle through the live EDT-backed project-state checker. */
    public RenameMetadataObjectTool()
    {
        this(RenamePreflight.productionSettler());
    }

    /** Package-visible test seam for settling before the rename work starts. */
    RenameMetadataObjectTool(CascadeSettler cascadeSettler)
    {
        this(cascadeSettler, BackgroundJobs.shared());
    }

    /** Isolated registry seam for headless job lifecycle tests. */
    RenameMetadataObjectTool(CascadeSettler cascadeSettler, BackgroundJobs jobs)
    {
        this(cascadeSettler, jobs, ModuleMarkers.PLATFORM, FormHandlerHints::forFormMember);
    }

    /** Seams for the report that follows a confirm: the marker platform and the handler note. */
    RenameMetadataObjectTool(CascadeSettler cascadeSettler, BackgroundJobs jobs,
        ModuleMarkers.Environment markerEnvironment, HandlerNote handlerNote)
    {
        reports = new RenameReports(handlerNote);
        previews = new RenamePreviewJobs(cascadeSettler, jobs);
        RenameConfirmJobs confirms = new RenameConfirmJobs(cascadeSettler, jobs, this::unknownProjectOrNull);
        operation = new RenameOperation(confirms, markerEnvironment, reports,
            new RenameOperation.LifecycleChecks(this::lifecycleRefusalOrNull, this::registeredBeforeHandOffOrNull,
                this::uiThreadLifecycleRefusalOrNull),
            this::startOrAttachJob, AutosortWait.PLATFORM);
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Rename a metadata object or member and rewrite the references EDT RESOLVES for it. " //$NON-NLS-1$
            + "CASCADES ACROSS THE WHOLE CONFIGURATION - BSL, forms, roles, subsystems - but a reference " //$NON-NLS-1$
            + "the refactoring cannot resolve (a dynamically built name) is left pointing at the old " //$NON-NLS-1$
            + "name. It ALSO REPLACES TEXT: whole-word matches of the old name in query texts, other string " //$NON-NLS-1$
            + "literals and comments. By default an ordinary word in a comment or an NStr text is left alone. " //$NON-NLS-1$
            + "Two-phase: call once WITHOUT confirm to " //$NON-NLS-1$
            + "see the edit scope, then again with confirm=true to apply. If the old name is an ordinary word " //$NON-NLS-1$
            + "(Stores, Items, Price), first read EVERY preview row whose Kind starts with 'text-' (its Source is the " //$NON-NLS-1$
            + "line; page with offset while the answer gives nextOffset) and pass the wrong ones in disableIndices. " //$NON-NLS-1$
            + "Pass textOccurrences=include only to replace the ordinary words too; do not pass exclude to protect " //$NON-NLS-1$
            + "comments - it also leaves the old name in query texts, which then fail at run time. " //$NON-NLS-1$
            + "A long call continues " //$NON-NLS-1$
            + "as a background job - poll get_job_status, never repeat a running confirm. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('rename_metadata_object')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name.", true) //$NON-NLS-1$
            .stringProperty(RenameOptions.KEY_OBJECT_FQN,
                "FQN of the rename target: an object ('Catalog.Products'), a member " + //$NON-NLS-1$
                "('Document.SalesOrder.Attribute.Amount', 'DataProcessor.Import.Command.Open', " + //$NON-NLS-1$
                "'Catalog.Products.Form.ItemForm'), a predefined item " + //$NON-NLS-1$
                "('Catalog.Units.Predefined.Piece'), or a managed-form element " + //$NON-NLS-1$
                "('Catalog.Products.Form.ItemForm.Field.Price', " + //$NON-NLS-1$
                "'CommonForm.Settings.Group.Main', " + //$NON-NLS-1$
                "'Catalog.Products.Form.ItemForm.Attribute.Rows.Column.Price'). Russian type " + //$NON-NLS-1$
                "and kind tokens are also accepted.", true) //$NON-NLS-1$
            .stringProperty(RenameOptions.KEY_NEW_NAME,
                "New programmatic Name for the rename target (the object, member or " + //$NON-NLS-1$
                "form element addressed by objectFqn).", true) //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "true = apply the rename; default false = preview only.") //$NON-NLS-1$
            .booleanProperty(RenameOptions.KEY_AWAIT_MARKERS,
                "Confirm only: wait for EDT's validation and report the markers that appeared in the " //$NON-NLS-1$
                + "project since the rename began, plus the note on handlers of a renamed form element " //$NON-NLS-1$
                + "(default true); false returns at once and skips both.") //$NON-NLS-1$
            .stringProperty("disableIndices", //$NON-NLS-1$
                "Comma-separated '#' indices of preview rows to leave unchanged, e.g. '2,3,5': only rows with " //$NON-NLS-1$
                + "Skippable yes, and only together with expectedHash.") //$NON-NLS-1$
            .stringProperty("expectedHash", //$NON-NLS-1$
                "Optimistic-lock token from the preview's contentHash; required when confirm=true " //$NON-NLS-1$
                + "and disableIndices is non-empty.") //$NON-NLS-1$
            .integerProperty(RenameOptions.KEY_MAX_RESULTS,
                "Preview only: the most rows on a page (default " + RenameOptions.DEFAULT_MAX_RESULTS //$NON-NLS-1$
                + "; 0 = as many as fit in one answer).") //$NON-NLS-1$
            .integerProperty(RenameOptions.KEY_OFFSET,
                "Preview only: how many rows to skip (default 0). Pass the answer's nextOffset, with the other " //$NON-NLS-1$
                + "arguments unchanged, to read the next page.") //$NON-NLS-1$
            .integerProperty(RenameOptions.KEY_WAIT_SECONDS,
                "How long this call waits before returning a jobId (default " //$NON-NLS-1$
                + RenameOptions.DEFAULT_WAIT_SECONDS + ", accepts 0.." + RenameOptions.MAX_WAIT_SECONDS //$NON-NLS-1$
                + "; 0 returns immediately). Poll get_job_status for the preview with its contentHash, or for " //$NON-NLS-1$
                + "the confirm's report.", 0, RenameOptions.MAX_WAIT_SECONDS) //$NON-NLS-1$
            .enumProperty(RenameOptions.KEY_TEXT_OCCURRENCES,
                "Which module text matches of the old name are REPLACED. qualified (default): Kind text-qualified " //$NON-NLS-1$
                + "(Catalog.Stores, CatalogRef.Stores) and text-code (the name alone in code or a string, such as " //$NON-NLS-1$
                + "query text), but not text-word (the name alone in a comment or an NStr text). include: all three. " //$NON-NLS-1$
                + "exclude: none, so query texts keep the old name. Use the same value for preview and confirm.", //$NON-NLS-1$
                RenameTextPolicy.QUALIFIED.id(), RenameTextPolicy.INCLUDE.id(), RenameTextPolicy.EXCLUDE.id())
            .integerProperty(RenameOptions.KEY_TIMEOUT,
                "Bounds the server-side computation, not the HTTP call (default " //$NON-NLS-1$
                + RenameOptions.DEFAULT_RENAME_TIMEOUT_SECONDS + ", clamped to " + RenameOptions.MIN_RENAME_TIMEOUT_SECONDS //$NON-NLS-1$
                + ".." + RenameOptions.MAX_RENAME_TIMEOUT_SECONDS + " seconds); it cannot keep the call alive. " //$NON-NLS-1$ //$NON-NLS-2$
                + "waitSeconds bounds the call. A timeout ends in a FAILED job naming the stage; EDT may " //$NON-NLS-1$
                + "still finish a confirmed rename after it: verify the model. The pre-flight index " //$NON-NLS-1$
                + "drain has a separate 60s bound inside the job; confirm reserves consent " //$NON-NLS-1$
                + "separately (prompt capped at 55s, plus its probe).") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName != null && !projectName.isEmpty())
        {
            return "rename-refactoring-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "rename-refactoring.md"; //$NON-NLS-1$
    }

    /**
     * The lifecycle pre-gate (#1106), see {@link ProjectLifecycle#writeRefusalOrNull(String, String)}. Package-visible
     * test seam.
     *
     * @param projectName the project named in the call
     * @return the refusal, or {@code null} to go on
     */
    String lifecycleRefusalOrNull(String projectName)
    {
        return ProjectLifecycle.writeRefusalOrNull(projectName, NAME);
    }

    /** The refusal of a confirm for a project the workspace does not have. Package-visible test seam. */
    String unknownProjectOrNull(String projectName)
    {
        return ProjectContext.of(projectName).exists() ? null : ProjectContext.notFoundMessage(projectName);
    }

    /** Whether EDT holds the project, read off the UI thread before the late re-check. Package-visible test seam. */
    Boolean registeredBeforeHandOffOrNull(String projectName)
    {
        return ProjectLifecycle.dtProjectRegisteredOrNull(projectName);
    }

    /**
     * The cheap lifecycle re-check made ON the UI thread right before the confirm's rename (#1106), the same one
     * the shared metadata writers make ({@link ProjectLifecycle#uiThreadWriteRefusalOrNull(String, String,
     * boolean)}). Package-visible test seam.
     */
    String uiThreadLifecycleRefusalOrNull(String projectName, boolean registeredBefore)
    {
        return ProjectLifecycle.uiThreadWriteRefusalOrNull(projectName, NAME, registeredBefore);
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return operation.execute(params);
    }

    String startOrAttachJob(RenamePreviewJobs.PreviewRequest request, int waitSeconds, IRenameAction action)
    {
        return previews.startOrAttachJob(request, waitSeconds, action);
    }
}
