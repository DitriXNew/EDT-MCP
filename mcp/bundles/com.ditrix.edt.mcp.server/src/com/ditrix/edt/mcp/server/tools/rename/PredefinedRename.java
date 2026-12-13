/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Resolves and prepares predefined item renames within the owning object. */
final class PredefinedRename
{
    private final MetadataRenameService service;

    PredefinedRename(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * Renames a PREDEFINED item ({@code Type.Owner.Predefined.Item}) through EDT's own
     * {@code createPredefinedItemRenameRefactoring}: the item object keeps its UUID, and the
     * refactoring rewrites the references EDT resolves. The owner and item are resolved and a
     * clashing name is refused inside a read; the refactoring is built, previewed and applied
     * outside it, exactly as the other branches.
     */
    String renamePredefinedItem(IProject project, Configuration config, String normFqn,
        String newName, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, PredefinedWriter.PredefinedRef ref,
        IMdRefactoringService refactoringService)
    {
        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            return ToolResult.error(ownerTypeErr).toJson();
        }
        BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(project);
        if (!modelResolution.isAvailable())
        {
            return ToolResult.error(modelResolution.actionableError(MetadataRenameService.TOOL_NAME, "Nothing was renamed.") //$NON-NLS-1$
                + " If verification still fails, check get_server_status.").toJson(); //$NON-NLS-1$
        }
        PredefinedRenameTarget prepared = service.readBoundary(project, "Prepare predefined item rename", //$NON-NLS-1$
            () -> resolvePredefinedRename(project, config, ref, newName));
        if (prepared.refusal != null)
        {
            return prepared.refusal;
        }
        PredefinedItem target = prepared.item;
        service.control.checkCanceled();
        var planningEditors = service.verifyEditors.apply(project, List.of());
        if (planningEditors.refusal() != null)
        {
            return ToolResult.error(planningEditors.refusal()).toJson();
        }
        IRefactoring refactoring;
        try
        {
            refactoring = refactoringService.createPredefinedItemRenameRefactoring(target, newName);
        }
        catch (RuntimeException e)
        {
            Log.error("Could not prepare predefined item rename for " + normFqn, e); //$NON-NLS-1$
            return ToolResult.error("Could not prepare rename of predefined item '" + normFqn //$NON-NLS-1$
                + "'. Nothing was renamed; no cascade started. Use get_metadata_details to verify the " //$NON-NLS-1$
                + "item, then retry rename_metadata_object.").toJson(); //$NON-NLS-1$
        }
        if (refactoring == null)
        {
            return ToolResult.error("EDT created no rename refactoring for '" + normFqn //$NON-NLS-1$
                + "'. Nothing was renamed. Use get_metadata_details to verify the item, then retry.").toJson(); //$NON-NLS-1$
        }
        service.control.checkCanceled();
        Collection<IRefactoring> refactorings = Collections.singletonList(refactoring);
        String lockedReferrers = service.readBoundary(project, "Check predefined item rename referrers", //$NON-NLS-1$
            () -> RenameTargets.supportLockRefusal(normFqn, refactorings));
        if (lockedReferrers != null)
        {
            return ToolResult.error(lockedReferrers).toJson();
        }
        if (!confirm)
        {
            return service.preview.renderPreview(normFqn, newName, refactorings, maxResults,
                Collections.emptyMap(), Collections.emptyList());
        }
        return new RenameExecution(service).performRename(project, normFqn, newName, refactorings, disableRequest, expectedHash, progress,
            "predefined item", planningEditors.projects()); //$NON-NLS-1$
    }

    private record PredefinedRenameTarget(PredefinedItem item, String refusal) {}

    private static PredefinedRenameTarget resolvePredefinedRename(IProject project, Configuration config,
        PredefinedWriter.PredefinedRef ref, String newName)
    {
        Configuration currentConfig = com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? EdtAccess.projects().getConfigurationProvider().getConfiguration(project) : config;
        MdObject owner = RenameTargets.resolveTarget(MetadataScope.of(project, currentConfig), ref.ownerFqn());
        if (owner == null)
        {
            return new PredefinedRenameTarget(null, ToolResult.error("Owner object not found: " + ref.ownerFqn() //$NON-NLS-1$
                + ". Use get_metadata_objects to list the objects. Nothing was renamed.").toJson()); //$NON-NLS-1$
        }
        String dropped = AdoptedPropertyRouter.refusalIfDropped(owner,
            owner.eClass().getEStructuralFeature("predefined"), ref.ownerFqn(), project, //$NON-NLS-1$
            ProjectContext.platformVersion(project));
        if (dropped != null)
        {
            return new PredefinedRenameTarget(null, dropped);
        }
        PredefinedTarget resolved = predefinedTarget(owner, ref.ownerFqn(), ref.itemName, newName);
        if (resolved.refusal() != null)
        {
            return new PredefinedRenameTarget(null, ToolResult.error(resolved.refusal()).toJson());
        }
        return new PredefinedRenameTarget(resolved.item(), null);
    }

    /** The predefined item a rename targets, or why it is refused. */
    record PredefinedTarget(PredefinedItem item, String refusal)
    {
    }

    /**
     * Resolves the renamed item on {@code owner} and refuses a missing item, an unchanged name and a
     * Name another item of the owner already has (unique across its whole tree, ignoring case).
     * Package-visible for tests.
     */
    static PredefinedTarget predefinedTarget(EObject owner, String ownerFqn, String itemName, String newName)
    {
        PredefinedItem item = PredefinedLookup.findByName(owner, itemName);
        if (item == null)
        {
            return new PredefinedTarget(null, "Predefined item not found: '" + itemName + "' on " + ownerFqn //$NON-NLS-1$ //$NON-NLS-2$
                + ". Use get_metadata_details on the owner to list its predefined items. Nothing was renamed."); //$NON-NLS-1$
        }
        if (newName.equals(item.getName()))
        {
            return new PredefinedTarget(null, "The predefined item is already named '" + newName //$NON-NLS-1$
                + "'. Nothing was renamed."); //$NON-NLS-1$
        }
        PredefinedItem clash = PredefinedLookup.findByNameExact(owner, newName);
        if (clash != null && clash != item)
        {
            return new PredefinedTarget(null, "A predefined item named '" + clash.getName() + "' already exists on " //$NON-NLS-1$ //$NON-NLS-2$
                + ownerFqn + " (Names are unique across the owner's whole tree, ignoring case). " //$NON-NLS-1$
                + "Choose another name. Nothing was renamed."); //$NON-NLS-1$
        }
        return new PredefinedTarget(item, null);
    }
}
