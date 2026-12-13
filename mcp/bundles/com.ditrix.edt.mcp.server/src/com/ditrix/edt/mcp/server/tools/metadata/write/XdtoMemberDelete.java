/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.putBlockingReferences;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRequest.unavailableModelError;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.DeleteWrite;
import com.ditrix.edt.mcp.server.tools.metadata.write.XdtoMemberRemoval.XdtoDeleteResult;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

/** Resolves a package member before consent and exports the changed XDTO package. */
public final class XdtoMemberDelete
{
    private final DeleteMetadataService service;

    public XdtoMemberDelete(DeleteMetadataService service)
    {
        this.service = service;
    }

    // ==================== XDTO package members (cross-model hop, issue #183 stream 1) ====================

    /**
     * Deletes an XDTO PACKAGE MEMBER (an ObjectType or a Property, package-global or nested in an
     * ObjectType) addressed by {@code ref}. The md-refactoring service is mdclass-only, so the member is
     * removed directly (EMF list removal - {@code ObjectType.getProperties()} is containment, so
     * removing an ObjectType cascades its own properties). Two-phase like the rest of the tool:
     * {@code confirm=false} previews (a rolled-back read, since the package's content is a lazy
     * {@code @ExternalProperty}), {@code confirm=true} removes it (behind the SAME
     * {@link DestructiveConsentGate} the generic mdclass delete path uses) and force-exports the owning
     * package.
     */
    String deleteXdtoMember(DeleteProject ctx, String normFqn, XdtoWriter.MemberRef ref,
        boolean confirm)
    {
        MetadataNodeResolver.ObjectIdentity pkg = DeleteProject.readPreparation(ctx.project,
            () -> MetadataNodeResolver.resolveIdentity(ctx.preparationScope.get(), ref.packageFqn));
        if (pkg == null || !"XDTOPackage".equals(pkg.kind())) //$NON-NLS-1$
        {
            return ToolResult.error("XDTOPackage not found: " + ref.packageFqn //$NON-NLS-1$
                + ". Use get_metadata_objects to find an FQN.").toJson(); //$NON-NLS-1$
        }
        // The generator is needed only on the confirm=true (write) path - to derive the content's own
        // export FQN from the OWNER (never via bmGetFqn() on the content itself; see
        // XdtoWriter.resolvePackageContent's javadoc for why that throws BmAssertionException even on
        // content that looks "attached").
        ITopObjectFqnGenerator fqnGenerator = EdtAccess.projects().getTopObjectFqnGenerator();
        if (confirm && fqnGenerator == null)
        {
            return ToolResult.error("ITopObjectFqnGenerator not available").toJson(); //$NON-NLS-1$
        }
        BmModelResolver.Resolution modelResolution = BmModelResolver.resolve(ctx.project);
        if (!modelResolution.isAvailable())
        {
            return unavailableModelError(modelResolution, "Nothing was deleted."); //$NON-NLS-1$
        }
        IBmModel bmModel = modelResolution.getModel();
        final long pkgBmId = pkg.bmId();
        // The RESOLVED package's canonical FQN: with the yo fallback the caller-typed spelling may
        // differ from the stored name, and force-export must target the stored top object.
        final String pkgExportFqn = pkg.fqn();
        return confirm
            ? performXdtoMemberDelete(ctx, normFqn, ref, bmModel, pkgBmId, fqnGenerator, pkgExportFqn)
            : buildXdtoMemberDeletePreview(normFqn, ref, bmModel, pkgBmId);
    }

    /**
     * What a pre-write lookup of an XDTO member found. Two OUTCOMES, not one, because the two callers
     * owe the caller different errors: the confirm path must be able to report the package-level
     * failure with the SAME message the write transaction would have produced, instead of collapsing
     * it into "member not found" (issue #331 review).
     *
     * <p>Package-visible so a unit test can hand each of the three states to
     * {@link #gateXdtoMemberDelete} and check what the caller is told - and, above all, that the two
     * miss states are told it without a consent prompt ever being raised.</p>
     */
    public static final class XdtoLookup
    {
        /** Whether the owning package resolved inside the transaction at all. */
        public final boolean packageResolved;

        /** {eClassName} of the member, or {@code null} when it is not there. */
        public final String[] member;

        public XdtoLookup(boolean packageResolved, String[] member)
        {
            this.packageResolved = packageResolved;
            this.member = member;
        }
    }

    /**
     * Locates the target member inside a rolled-back (read-with-materialize) transaction - the
     * package's content is a lazy {@code @ExternalProperty}, so even a pure read has to materialize it.
     * Shared by the preview and the confirm path so both ask the model the same question, and so the
     * confirm path can answer "not found" BEFORE the consent gate (issue #331). It is a separate
     * transaction from the write, so it is a pre-check and not a guarantee: the write re-locates the
     * member and reports its own error if it went in between.
     *
     * @param bmModel the project's BM model
     * @param pkgBmId the owning XDTO package's BM id
     * @param ref the parsed member ref
     * @return what the lookup found; never {@code null}
     */
    private static XdtoLookup locateXdtoMemberInModel(IBmModel bmModel, long pkgBmId,
        XdtoWriter.MemberRef ref)
    {
        return BmTransactions.executeAndRollback(bmModel, "DeleteXdtoMemberLookup", (tx, pm) -> //$NON-NLS-1$
        {
            Object inTx = tx.getObjectById(pkgBmId);
            if (!(inTx instanceof XDTOPackage))
            {
                return new XdtoLookup(false, null);
            }
            return new XdtoLookup(true, XdtoMemberRemoval.locateXdtoMember(((XDTOPackage)inTx).getPackage(), ref));
        });
    }

    /** Preview inside a rolled-back (read-with-materialize) transaction: locates the target, no mutation. */
    private String buildXdtoMemberDeletePreview(String normFqn, XdtoWriter.MemberRef ref, IBmModel bmModel,
        long pkgBmId)
    {
        // The preview reports both misses as "not found" exactly as it did before the lookup gained a
        // second outcome: a preview cannot mutate, so the package-level distinction buys it nothing.
        String[] found = locateXdtoMemberInModel(bmModel, pkgBmId, ref).member;
        if (found == null)
        {
            return XdtoMemberRemoval.xdtoMemberNotFoundError(ref);
        }

        List<Map<String, Object>> items = new ArrayList<>();
        items.add(FormObjectContent.formItem(ref.memberName(), found[0]));

        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(DeleteMetadataService.KEY_REFACTORING_TITLE, "Delete XDTO member " + ref.memberName()) //$NON-NLS-1$
            .put(DeleteMetadataService.KEY_ITEMS, items)
            .put(DeleteMetadataService.KEY_BLOCKING, false);
        return putBlockingReferences(result, Collections.emptyList())
            .put(McpKeys.MESSAGE, "Preview: deleting '" + ref.memberName() + "' (" + found[0] + ") from " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ref.packageFqn
                + (ref.kind == XdtoWriter.Kind.OBJECT_TYPE ? " would remove it and all its own properties." //$NON-NLS-1$
                    : ".") //$NON-NLS-1$
                + " Cross-references to it (a Property whose type/ref points at this ObjectType) are " //$NON-NLS-1$
                + "NOT rewritten - re-check with get_metadata_details afterwards. Call confirm=true to " //$NON-NLS-1$
                + "apply.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Resolves the target, then asks the gate, then writes: the ORDER is the fix, not an accident of
     * layout. This branch used to ask FIRST and look the member up only inside the write transaction,
     * so a typo in the member name raised a destructive prompt at a human and answered "not found"
     * only after it had been dealt with - the ordering defect the form branches had already fixed
     * (issue #331). The lookup is the SAME rolled-back read the preview runs.
     *
     * @param ctx the resolved project/configuration
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed XDTO member ref
     * @param bmModel the project's BM model
     * @param pkgBmId the owning package's BM id
     * @param fqnGenerator generator for the content's own export FQN
     * @param pkgExportFqn the resolved package's canonical export FQN
     * @return the tool's JSON result
     */
    private String performXdtoMemberDelete(DeleteProject ctx, String normFqn, XdtoWriter.MemberRef ref,
        IBmModel bmModel, long pkgBmId, ITopObjectFqnGenerator fqnGenerator,
        String pkgExportFqn)
    {
        XdtoLookup found;
        try
        {
            found = locateXdtoMemberInModel(bmModel, pkgBmId, ref);
        }
        catch (Exception e)
        {
            // The lookup materializes the package's lazy content, so it can fail exactly the way the
            // write can; mapping it through the SAME helper keeps the error contract identical to
            // the one this branch had when the lookup lived inside the write transaction.
            return xdtoDeleteFailure(normFqn, e);
        }
        return gateXdtoMemberDelete(normFqn, ref, found,
            () -> writeXdtoMemberDelete(ctx, normFqn, ref, bmModel, pkgBmId, fqnGenerator, pkgExportFqn));
    }

    /**
     * The XDTO branch's authorization step, the twin of {@link #gateFormMemberDelete}: turns what the
     * pre-write lookup found into either an error or a consent prompt, and hands the branch's write to
     * {@link DeleteMetadataService#deleteWithConsent}.
     *
     * <p>Package-private and taking BOTH the lookup outcome and the write as parameters so a unit test
     * can drive all three states without an EDT context. That matters more here than anywhere else in
     * this tool: the ORDER (resolve, then ask) is what issue #331 asked for, and an order pinned only
     * by bytecode offsets would stay green if the lookup's RESULT stopped being used - the prompt would
     * come back for a target that is not there. The behavioural pin is
     * {@code DeleteMetadataServiceTest#testXdtoBranch...}; the offsets are pinned separately by
     * {@code DeleteMetadataConsentSinglePointRatchetTest}.</p>
     *
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed XDTO member ref
     * @param found what the pre-write lookup found
     * @param write this branch's mutation
     * @return the mutation's result, the refusal error, or the miss the lookup found
     */
    public String gateXdtoMemberDelete(String normFqn, XdtoWriter.MemberRef ref, XdtoLookup found, DeleteWrite write)
    {
        // Both misses answer with the error the WRITE transaction would have produced for them, so
        // moving the lookup in front of the gate changes when the caller is told, never what - and
        // neither of them reaches the gate, so a typo never raises a destructive prompt.
        if (!found.packageResolved)
        {
            return xdtoPackageUnresolvedError();
        }
        if (found.member == null)
        {
            return XdtoMemberRemoval.xdtoMemberNotFoundError(ref);
        }
        ConsentPreview preview = new ConsentPreview("Delete metadata node", //$NON-NLS-1$
            "This deletes '" + normFqn + "'" //$NON-NLS-1$ //$NON-NLS-2$
                + (ref.kind == XdtoWriter.Kind.OBJECT_TYPE ? " and all its own properties." : "."), //$NON-NLS-1$ //$NON-NLS-2$
            1, Collections.singletonList(normFqn));
        return service.deleteWithConsent(preview, write);
    }

    /**
     * The XDTO member delete itself: the write transaction and the dual force-export. Split out of
     * {@link #performXdtoMemberDelete} so the WHOLE mutation is the callback
     * {@link DeleteMetadataService#deleteWithConsent} invokes. The member is re-located inside the transaction (it may have
     * gone while the prompt was open), so the pre-gate lookup above never becomes the only check.
     *
     * <p>Call only after consent was granted.</p>
     *
     * @param ctx the resolved project/configuration
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed XDTO member ref
     * @param bmModel the project's BM model
     * @param pkgBmId the owning package's BM id
     * @param fqnGenerator generator for the content's own export FQN
     * @param pkgExportFqn the resolved package's canonical export FQN
     * @return the tool's JSON result
     */
    private String writeXdtoMemberDelete(DeleteProject ctx, String normFqn, XdtoWriter.MemberRef ref,
        IBmModel bmModel, long pkgBmId, ITopObjectFqnGenerator fqnGenerator,
        String pkgExportFqn)
    {
        XdtoDeleteResult result;
        try
        {
            result = BmTransactions.<XdtoDeleteResult> write(bmModel, "DeleteXdtoMember", (tx, pm) -> //$NON-NLS-1$
                XdtoMemberRemoval.deleteXdtoMemberInTx(tx, pkgBmId, ref, fqnGenerator));
        }
        catch (Exception e)
        {
            return xdtoDeleteFailure(normFqn, e);
        }

        // DUAL force-export, mirroring create_metadata / modify_metadata exactly: the owning
        // XDTOPackage's FQN (drains the .mdo) AND the content's OWN resource FQN (drains the sibling
        // .xdto) - exporting the package FQN alone would leave the deleted member on disk (a
        // #239-class silent false "persisted").
        List<String> exportFqns = new ArrayList<>();
        exportFqns.add(pkgExportFqn);
        if (!result.contentFqn.equals(pkgExportFqn))
        {
            exportFqns.add(result.contentFqn);
        }
        boolean persisted = BmTransactions.forceExportToDisk(ctx.project, exportFqns);
        return ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("forced", false) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, "Deleted XDTO member '" + ref.memberName() + "' (" + result.kind //$NON-NLS-1$ //$NON-NLS-2$
                + ") from " + ref.packageFqn //$NON-NLS-1$
                + (persisted ? " and persisted to disk." //$NON-NLS-1$
                    : " (in-memory only; on-disk write did not complete - re-check before relying on " //$NON-NLS-1$
                        + "it).")) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The "package is not there" error of the XDTO delete, in ONE place: the pre-gate lookup and the
     * write transaction both hit this condition and must report it identically, so that moving the
     * lookup in front of the gate (issue #331) changed when the caller hears it, not what.
     *
     * @return the tool's JSON error
     */
    static String xdtoPackageUnresolvedError()
    {
        return ToolResult.error("The XDTO package could not be resolved inside the transaction.").toJson(); //$NON-NLS-1$
    }

    /**
     * Maps an EXCEPTION from the XDTO member delete to the tool's JSON error: a ready one carried by an
     * {@link XdtoWriteException}, otherwise a logged generic. One helper for both the pre-gate lookup
     * and the write, so a failure that used to surface from inside the write transaction still reaches
     * the caller in the same shape now that the lookup runs before it (issue #331).
     *
     * <p>The generic branch names the TARGET and what to do next, because the platform message alone
     * ("Resource ... could not be loaded") does not tell the caller which delete it belongs to nor how
     * to proceed - CLAUDE.md rule #8. The message itself is kept: it is the only thing that
     * distinguishes a corrupt {@code .xdto} from a stale BM id, the same text the write path has always
     * returned, and the preview (no consent at all) reaches the identical failure - so withholding it
     * here would buy no confidentiality and cost the caller its only diagnosis. The stack trace goes to
     * the workspace error log only.</p>
     *
     * <p>Package-visible so a unit test can pin that shape.</p>
     *
     * @param fqn the normalized FQN the delete was addressed to
     * @param e the failure
     * @return the tool's JSON error
     */
    public static String xdtoDeleteFailure(String fqn, Exception e)
    {
        String ready = XdtoWriteException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Log.error("Error deleting XDTO member " + fqn, e); //$NON-NLS-1$
        return ToolResult.error("Delete failed for '" + fqn + "': " + DeleteMetadataService.failureMessage(e) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Nothing was deleted. Re-read the owning XDTO package with get_metadata_details and " //$NON-NLS-1$
            + "retry; if the package itself does not load, fix it on disk first.").toJson(); //$NON-NLS-1$
    }
}
