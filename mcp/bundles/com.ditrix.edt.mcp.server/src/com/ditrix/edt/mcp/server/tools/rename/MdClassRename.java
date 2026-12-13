/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;
import java.util.List;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.RenameEditorGuard;
import com.ditrix.edt.mcp.server.utils.SpreadsheetRenameGuard;
import com.ditrix.edt.mcp.server.utils.SpreadsheetRenameOwners;
import com.ditrix.edt.mcp.server.utils.SpreadsheetRenameRepair;

/** Plans an EDT metadata rename after verifying editors and support locks. */
final class MdClassRename
{
    private final MetadataRenameService service;

    MdClassRename(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * Creates the EDT mdclass rename refactoring only after the shared BM resolver has verified the
     * target and dependent project models. Package-visible so the null-model refusal is covered
     * without requiring a live workbench.
     */
    String prepareMdClassRename(IProject project, String objectFqn, String newName,
        MdObject targetObject, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, IMdRefactoringService refactoringService,
        BmModelResolver.Resolution modelResolution)
    {
        return ReadToolExecution.readOnHost(project, "Prepare metadata rename", () ->
            planMdClassRename(project, objectFqn, newName, targetObject, confirm, disableRequest,
                expectedHash, maxResults, progress, refactoringService, modelResolution)).get();
    }

    java.util.function.Supplier<String> planMdClassRename(IProject project, String objectFqn, String newName,
        MdObject targetObject, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, IMdRefactoringService refactoringService,
        BmModelResolver.Resolution modelResolution)
    {
        if (!modelResolution.isAvailable())
        {
            return () -> ToolResult.error(modelResolution.actionableError(MetadataRenameService.TOOL_NAME,
                "Nothing was renamed.") + " If verification still fails, check get_server_status.").toJson(); //$NON-NLS-1$
        }

        return () -> createMdClassRename(project, objectFqn, newName, targetObject, confirm,
            disableRequest, expectedHash, maxResults, progress, refactoringService);
    }

    /**
     * Builds EDT's mdclass refactoring, then the preview or the apply. Package-visible so the
     * cancellation and read-boundary checks of a preview can be exercised with a mocked service.
     */
    String createMdClassRename(IProject project, String objectFqn, String newName,
        MdObject targetObject, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, IMdRefactoringService refactoringService)
    {
        // Native initialization builds the workspace, so it must run after the preparation read ends.
        // Create refactoring (returns collection because it may also rename in extension projects)
        Collection<IRefactoring> refactorings;
        // EDT's pass below takes no monitor: a preview already stopped must not start it.
        service.control.checkCanceled();
        var initialEditors = service.verifyEditors.apply(project, List.of());
        if (initialEditors.refusal() != null)
        {
            return ToolResult.error(initialEditors.refusal()).toJson();
        }
        var spreadsheetOwners = confirm ? SpreadsheetRenameOwners.capture(project, targetObject) : null;
        SpreadsheetRenameRepair.Scope spreadsheetRepair;
        try
        {
            spreadsheetRepair = SpreadsheetRenameRepair.prepare(project, targetObject, confirm);
        }
        catch (SpreadsheetRenameRepair.DependencyLookupException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        final RenameEditorGuard.Verification planningEditors;
        try (spreadsheetRepair)
        {
            planningEditors = confirm ? recheckPlanningEditors(project, initialEditors, spreadsheetRepair) : initialEditors;
            if (planningEditors.refusal() != null)
            {
                return ToolResult.error(planningEditors.refusal()).toJson();
            }
            service.control.checkCanceled();
            refactorings = refactoringService.createMdObjectRenameRefactoring(targetObject, newName);
        }
        catch (RuntimeException e)
        {
            // A preview stopped mid-pass can leave EDT's refactoring half-initialized; that is a stop, not an error.
            service.control.rethrowIfCanceled();
            Log.error("Could not prepare rename refactoring for " + objectFqn, e); //$NON-NLS-1$
            return ToolResult.error("Could not prepare rename of '" + objectFqn + "' in project '" //$NON-NLS-1$ //$NON-NLS-2$
                + project.getName() + "'. Nothing was renamed; no cascade started. Use list_projects " //$NON-NLS-1$
                + "to check the project state and get_metadata_details to verify the target, then " //$NON-NLS-1$
                + "retry rename_metadata_object.").toJson(); //$NON-NLS-1$
        }
        if (refactorings == null || refactorings.isEmpty())
        {
            return ToolResult.error("Failed to create rename refactoring for: " + objectFqn
                + ". Nothing was renamed. Use get_metadata_details to verify the target, then retry.").toJson(); //$NON-NLS-1$
        }
        // EDT's pass above takes no monitor; a preview stopped while it ran goes no further.
        service.control.checkCanceled();

        return service.readBoundary(project, "Prepare metadata rename changes", () -> {
            String lockedReferrers = RenameTargets.supportLockRefusal(objectFqn, refactorings);
            if (lockedReferrers != null)
            {
                return (java.util.function.Supplier<String>)() -> ToolResult.error(lockedReferrers).toJson();
            }
            if (!confirm)
            {
                // Preview mode - collect all items and problems. Built AFTER this read ends, like the
                // apply below: its Xtext passes may hand work to EDT's UI thread (an open editor's
                // document, save or reconcile), and a BM read held meanwhile keeps a UI-thread write
                // transaction waiting for its resource locks - each thread would wait for the other.
                return (java.util.function.Supplier<String>)() -> service.preview.buildPreview(project, objectFqn, newName,
                    targetObject, refactorings, maxResults);
            }
            else
            {
                // Execute mode - perform the rename, applying any disabled indices
                return (java.util.function.Supplier<String>)() -> new RenameExecution(service).performRename(project, objectFqn, newName,
                    refactorings, disableRequest, expectedHash, progress,
                    "metadata object", planningEditors.projects(), () -> SpreadsheetRenameGuard.refusal(project, targetObject, objectFqn, //$NON-NLS-1$
                        spreadsheetOwners, refactorings.size(), spreadsheetRepair));
            }
        }).get();
    }

    private RenameEditorGuard.Verification recheckPlanningEditors(IProject project,
        RenameEditorGuard.Verification initialEditors, SpreadsheetRenameRepair.Scope spreadsheetRepair)
    {
        // Preparation can see a different set of dependents than the first editor check.
        // Before EDT's planner can implicitly save editors, check both that set and the
        // currently discoverable dependents, even when the repair is inactive.
        var previouslySeen = new java.util.LinkedHashSet<>(initialEditors.projects());
        previouslySeen.addAll(spreadsheetRepair.planningDependents());
        return service.verifyEditors.apply(project, previouslySeen);
    }
}
