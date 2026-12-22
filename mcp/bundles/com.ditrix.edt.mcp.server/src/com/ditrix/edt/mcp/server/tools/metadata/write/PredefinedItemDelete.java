/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.putBlockingReferences;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRequest.unavailableModelError;
import static com.ditrix.edt.mcp.server.tools.metadata.write.PredefinedDeleteReferences.predefinedDeleteWouldBlock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.PredefinedDeleteReferences.PredefinedRefScan;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;

/** Resolves a predefined item and verifies incoming references before requesting consent. */
final class PredefinedItemDelete
{
    private static final String ON = "' on "; //$NON-NLS-1$
    private static final String FROM = "' from "; //$NON-NLS-1$

    private final DeleteMetadataService service;

    PredefinedItemDelete(DeleteMetadataService service)
    {
        this.service = service;
    }

    // ==================== PREDEFINED item (a plain EMF containment on the owner) ====================

    /**
     * Deletes a PREDEFINED item addressed by {@code Type.Owner.Predefined.ItemName}. Two-phase like
     * the rest of this tool: {@code confirm=false} previews (a FOLDER's preview reports how many
     * nested items the delete would cascade), {@code confirm=true} removes it from its ACTUAL
     * containing list and force-exports the OWNER's canonical FQN (the predefined content is a plain
     * EMF containment - there is no separate top object to detach, unlike an owned form).
     */
    String deletePredefinedItem(DeleteProject ctx, String normFqn,
        PredefinedWriter.PredefinedRef ref, boolean confirm, boolean force)
    {
        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            return ToolResult.error(ownerTypeErr).toJson();
        }

        PredefinedTarget target = DeleteProject.readPreparation(ctx.project, () -> resolvePredefined(ctx.preparationScope.get(), ref));
        if (target.error != null) return target.error;
        PredefinedWriter.DeletePreview preview = target.preview;
        if (!preview.found)
        {
            return ToolResult.error("Predefined item not found: '" + ref.itemName + ON //$NON-NLS-1$
                + ref.ownerFqn() + ". Use get_metadata_details to list the owner's predefined items.") //$NON-NLS-1$
                .toJson();
        }

        // Incoming-reference check (issue #296 P1): a predefined item CAN be referenced elsewhere in
        // the model (e.g. a DynamicList filter, another object's default value referencing this
        // item), so deleting it unconditionally could silently leave a dangling reference. Mirrors
        // the generic-node delete path above (collectRefactoringProblems / force), reusing the SAME
        // back-reference mechanism find_references' MetadataReferenceService uses.
        //
        // FAIL-CLOSED (P1 fix): the scan can fail to run to completion (no BM model/manager, a missing
        // owner/item inside the transaction, or a per-item getBackReferences exception) - that is NOT
        // the same as "genuinely zero references" and must never be silently treated as safe. See
        // PredefinedRefScan#completed.
        PredefinedRefScan refScan = PredefinedDeleteReferences.scan(ctx.project, target.ownerId, ref);

        if (!confirm)
        {
            return buildPredefinedItemDeletePreview(normFqn, ref, preview, refScan);
        }

        if (predefinedDeleteWouldBlock(refScan, force))
        {
            // Distinct message for the two block reasons: an UNVERIFIED scan vs. actual references.
            String reason = !refScan.completed
                ? "Could not verify incoming references to predefined item '" + ref.itemName + ON //$NON-NLS-1$
                    + ref.ownerFqn() + " (the project may still be building or the reference index is " //$NON-NLS-1$
                    + "unavailable). Retry when the project is ready, or pass force=true to delete " //$NON-NLS-1$
                    + "without the reference check." //$NON-NLS-1$
                : "Cannot delete predefined item '" + ref.itemName + ON + ref.ownerFqn() //$NON-NLS-1$
                    + ": it is still referenced by " + refScan.refs.size() + " place(s). Remove the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "references first, or call again with force=true to delete anyway (those " //$NON-NLS-1$
                    + "references will be left dangling)."; //$NON-NLS-1$
            ToolResult blocked = ToolResult.error(reason)
                .put(McpKeys.ACTION, "blocked") //$NON-NLS-1$
                .put("fqn", normFqn) //$NON-NLS-1$
                .put(DeleteMetadataService.KEY_BLOCKING, true);
            return putBlockingReferences(blocked, refScan.refs).toJson();
        }

        // Destructive-operation consent gate, through the tool's single authorization point: the LAST
        // check before the mutation, mirroring every other branch. delete_metadata is a gated tool, and
        // a FOLDER delete cascades its whole content tree - so an interactive session that requires
        // confirmation must get the dialog here too. On ALLOW the behaviour is unchanged; headless /
        // env-bypass never block. Reached only when the reference check completed with nothing
        // blocking, OR force=true bypasses either an incomplete check or a non-empty blocking set.
        ConsentPreview consentPreview = predefinedConsent(normFqn, ref, preview, refScan);
        return service.deleteWithConsent(consentPreview,
            () -> performPredefinedItemDelete(ctx.project, target.ownerId, normFqn, ref, refScan, force));
    }

    static ConsentPreview predefinedConsent(String normFqn, PredefinedWriter.PredefinedRef ref,
        PredefinedWriter.DeletePreview preview, PredefinedRefScan refScan)
    {
        int cascadeTotal = 1 + preview.descendantCount;
        // Cascade wording follows the real containment-descendant count, not isFolder: a
        // ChartOfAccounts parent account (isFolder=false) still cascades its childItems, so the
        // subtitle must report the count. The "(a folder)" label stays gated on isFolder.
        String folderLabel = preview.isFolder ? " (a folder)" : ""; //$NON-NLS-1$ //$NON-NLS-2$
        StringBuilder consentSubtitle = new StringBuilder(preview.descendantCount > 0
            ? "This deletes predefined item '" + ref.itemName + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + folderLabel + " and its " //$NON-NLS-1$
                + preview.descendantCount + " nested item(s) from " + ref.ownerFqn() + "." //$NON-NLS-1$ //$NON-NLS-2$
            : "This deletes predefined item '" + ref.itemName + FROM + ref.ownerFqn() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        if (!refScan.completed)
        {
            consentSubtitle.append(' ').append("The incoming-reference check did not complete " //$NON-NLS-1$
                + "(force=true bypasses it); any references to this item are UNVERIFIED and may be " //$NON-NLS-1$
                + "left dangling."); //$NON-NLS-1$
        }
        else if (!refScan.refs.isEmpty())
        {
            consentSubtitle.append(' ').append(refScan.refs.size())
                .append(" incoming reference(s) will be left dangling."); //$NON-NLS-1$
        }
        consentSubtitle.append(missingReferencesNote(refScan));
        return new ConsentPreview(
            "Delete predefined item", //$NON-NLS-1$
            consentSubtitle.toString(), cascadeTotal, Collections.singletonList(normFqn));
    }

    /**
     * Preview (no mutation): a {name, type} row for the item itself AND one per cascaded descendant
     * (a folder delete removes its whole content tree - the structured {@code items} must list
     * everything the confirm would remove, like the owned-form preview does), plus a message noting
     * a folder's cascade count AND (issue #296 P1) the incoming-reference count - or, when the scan
     * did NOT run to completion, that the check could not be completed (so a confirm=true may still
     * be blocked) - so a caller sees the block coming before ever calling confirm=true.
     */
    static String buildPredefinedItemDeletePreview(String normFqn, PredefinedWriter.PredefinedRef ref,
        PredefinedWriter.DeletePreview preview, PredefinedRefScan refScan)
    {
        Map<String, Object> head = new java.util.LinkedHashMap<>();
        head.put("name", ref.itemName); //$NON-NLS-1$
        head.put("type", preview.kind); //$NON-NLS-1$
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(head);
        for (String[] descendant : preview.descendants)
        {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("name", descendant[0]); //$NON-NLS-1$
            row.put("type", descendant[1]); //$NON-NLS-1$
            items.add(row);
        }

        // A cascade is driven by CONTAINMENT descendants, NOT by isFolder: a ChartOfAccounts parent
        // account is NOT a folder yet its childItems DO cascade (isFolder=false, descendantCount>0).
        // The "(a FOLDER)" label stays gated on isFolder so a non-folder cascading owner is not
        // mislabelled, but the cascade wording itself follows the real descendant count.
        boolean cascades = preview.descendantCount > 0;
        // A confirm=true delete WITHOUT force would block when the scan found references OR did not
        // complete - the SAME decision the confirm path makes - so the preview's blocking flag never
        // contradicts what a subsequent confirm actually does.
        boolean wouldBlock = predefinedDeleteWouldBlock(refScan, false);
        boolean hasBlocking = refScan.completed && !refScan.refs.isEmpty();
        String folderLabel = preview.isFolder ? " (a FOLDER)" : ""; //$NON-NLS-1$ //$NON-NLS-2$
        StringBuilder message = new StringBuilder(cascades
            ? "Preview: deleting predefined item '" + ref.itemName + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + folderLabel + " from " //$NON-NLS-1$
                + ref.ownerFqn() + " would remove it AND its " + preview.descendantCount //$NON-NLS-1$
                + " nested item(s)." //$NON-NLS-1$
            : "Preview: deleting predefined item '" + ref.itemName + FROM + ref.ownerFqn() //$NON-NLS-1$
                + " would remove the item itself."); //$NON-NLS-1$
        if (!refScan.completed)
        {
            message.append(" The incoming-reference check could NOT be completed (the project may " //$NON-NLS-1$
                + "still be building or the reference index is unavailable): a confirm=true delete may " //$NON-NLS-1$
                + "be BLOCKED unless force=true is also passed."); //$NON-NLS-1$
        }
        else if (hasBlocking)
        {
            message.append(" It is referenced by ").append(refScan.refs.size()) //$NON-NLS-1$
                .append(" place(s) that cannot be auto-cleaned: a confirm=true delete will be BLOCKED " //$NON-NLS-1$
                    + "unless force=true is also passed (force leaves these references dangling)."); //$NON-NLS-1$
        }
        message.append(missingReferencesNote(refScan)).append(" Call confirm=true to apply."); //$NON-NLS-1$

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(DeleteMetadataService.KEY_REFACTORING_TITLE, "Delete predefined item " + ref.itemName) //$NON-NLS-1$
            .put(DeleteMetadataService.KEY_ITEMS, items)
            .put(DeleteMetadataService.KEY_BLOCKING, wouldBlock);
        return putScanState(putBlockingReferences(result, refScan.refs), refScan)
            .put(McpKeys.MESSAGE, message.toString())
            .toJson();
    }

    /** The sentence for a project whose BSL index may lack references; empty when EDT checks every module. */
    static String missingReferencesNote(PredefinedRefScan refScan)
    {
        return refScan.skippedChecks.any() ? ' ' + refScan.skippedChecks.referencesNote() : ""; //$NON-NLS-1$
    }

    /** Flags a completed scan whose BSL index may lack references; an incomplete one is told by the message. */
    static ToolResult putScanState(ToolResult result, PredefinedRefScan refScan)
    {
        return refScan.skippedChecks.any() ? result.put(DeleteProblems.KEY_BSL_SCAN_COMPLETE, false) : result;
    }

    /**
     * Delete inside a WRITE transaction: re-fetch the owner, remove the item, export the owner FQN.
     * {@code refScan} / {@code force} are used only to compose the result message (the actual
     * block/force decision already ran in the caller before this is reached).
     */
    private static PredefinedTarget resolvePredefined(MetadataScope scope, PredefinedWriter.PredefinedRef ref)
    {
        var resolved = MetadataNodeResolver.resolveExistingWithYoFallback(scope, ref.ownerFqn());
        if (resolved.node == null) return new PredefinedTarget(0, null,
            ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". "
                + "Use get_metadata_objects to list available objects."
                + MetadataNodeResolver.yoNotFoundHint(ref.ownerFqn())).toJson());
        MdObject owner = resolved.node.object;
        if (!(owner instanceof IBmObject bm)) return new PredefinedTarget(0, null,
            ToolResult.error("Owner object is not a BM object").toJson());
        return new PredefinedTarget(bm.bmGetId(), PredefinedWriter.preview(owner, ref.itemName), null);
    }

    private record PredefinedTarget(long ownerId, PredefinedWriter.DeletePreview preview, String error) { }

    private String performPredefinedItemDelete(IProject project, long ownerBmId,
        String normFqn, PredefinedWriter.PredefinedRef ref, PredefinedRefScan refScan,
        boolean force)
    {
        BmModelResolver.Resolution modelResolution = BmModelResolver.resolve(project);
        if (!modelResolution.isAvailable())
        {
            return unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
        }
        IBmModel bmModel = modelResolution.getModel();

        final String itemName = ref.itemName;
        // Force-export must target the owner's CANONICAL FQN (its own bmGetFqn()), never the
        // caller's spelling; and the cascade count in the result message is re-taken INSIDE the
        // write transaction (the pre-confirm preview may be stale by the time confirm runs).
        final String[] canonicalOwnerFqnHolder = new String[1];
        final PredefinedWriter.DeletePreview[] txPreviewHolder = new PredefinedWriter.DeletePreview[1];

        try
        {
            BmTransactions.<Void>write(bmModel, "DeletePredefinedItem", (tx, pm) -> //$NON-NLS-1$
            {
                EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
                if (txOwner == null)
                {
                    throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$
                }
                canonicalOwnerFqnHolder[0] = ((IBmObject)txOwner).bmGetFqn();
                txPreviewHolder[0] = PredefinedWriter.preview(txOwner, itemName);
                PredefinedWriter.WriteResult result = PredefinedWriter.delete(txOwner, itemName);
                if (result.isError())
                {
                    throw new IllegalStateException(result.error);
                }
                return null;
            });
        }
        catch (Exception e)
        {
            Log.error("Error deleting predefined item", e); //$NON-NLS-1$
            return ToolResult.error("Delete failed: " + DeleteMetadataService.failureMessage(e)).toJson(); //$NON-NLS-1$
        }

        boolean persisted = BmTransactions.forceExportToDisk(project, canonicalOwnerFqnHolder[0]);
        return executedAnswer(normFqn, ref, txPreviewHolder[0], refScan, force, persisted);
    }

    /** The answer of a committed delete; {@code txPreview} counts the nested items it removed. */
    static String executedAnswer(String normFqn, PredefinedWriter.PredefinedRef ref,
        PredefinedWriter.DeletePreview txPreview, PredefinedRefScan refScan, boolean force, boolean persisted)
    {
        // Cascade is driven by the CONTAINMENT descendant count, not isFolder: a ChartOfAccounts
        // parent account (isFolder=false) still cascades its childItems, so the executed-result
        // message must report the nested count too (the "(with its N nested item(s))" clause below is
        // already folder-agnostic, so Catalog/CCT output stays byte-identical - their non-folders have
        // zero containment descendants).
        boolean cascaded = txPreview != null && txPreview.descendantCount > 0;

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("forced", force); //$NON-NLS-1$
        StringBuilder message =
            new StringBuilder("Deleted predefined item '" + ref.itemName + FROM + ref.ownerFqn()); //$NON-NLS-1$
        if (cascaded)
        {
            message.append(" (with its ").append(txPreview.descendantCount).append(" nested item(s))"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        message.append(persisted ? " and persisted to disk." //$NON-NLS-1$
            : " (in-memory only; on-disk write did not complete - re-check before relying on it)."); //$NON-NLS-1$
        if (!refScan.completed)
        {
            message.append(' ').append("The incoming-reference check did not complete before this " //$NON-NLS-1$
                + "delete; any references to this item are UNVERIFIED and may be left dangling."); //$NON-NLS-1$
            if (!refScan.refs.isEmpty())
            {
                putBlockingReferences(result, refScan.refs);
            }
        }
        else if (!refScan.refs.isEmpty())
        {
            message.append(' ').append(refScan.refs.size())
                .append(" incoming reference(s) were left dangling."); //$NON-NLS-1$
            putBlockingReferences(result, refScan.refs);
        }
        message.append(missingReferencesNote(refScan));
        return putScanState(result, refScan).put(McpKeys.MESSAGE, message.toString()).toJson();
    }
}
