/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.PredefinedProperties;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.Refusals;

public final class PredefinedModification
{
    private final ModifyMetadataService service;

    PredefinedModification(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Dispatches a FQN addressing a PREDEFINED item on a {@code Catalog},
     * {@code ChartOfCharacteristicTypes}, {@code ChartOfCalculationTypes} or {@code ChartOfAccounts}
     * owner ({@code Type.Owner.Predefined.ItemName}). Refuses the sibling payloads (Role / membership
     * {@code content}) up front so they are never silently dropped,
     * then validates the owner kind (in lockstep with {@link PredefinedWriter#unsupportedOwnerTypeError}),
     * parses the properties via the SHARED {@link PredefinedProperties#parseProperties} (which also refuses
     * {@code name} and {@code parent} - a move - on modify), resolves the owner (yo-fallback) and
     * mutates it via {@link PredefinedWriter#modify} inside a BM write transaction. The owner kind is
     * NOT switched on here: every owner flows through the SAME generic path, with the per-owner
     * property vocabulary and its gating living inside {@link PredefinedWriter}. Like create, there is
     * no separate top object to attach - only the owner's canonical FQN is force-exported.
     */
    String dispatchPredefinedItemFqn(WriteProject ctx, String normFqn,
        PredefinedWriter.PredefinedRef ref, ModifyArgs args)
    {
        return WriteProject.prepareWrite(ctx.project, () -> {
            WriteProject current = HostKind.current() == HostKind.HEADLESS
                ? service.resolveWriteProject(args.projectName, normFqn) : ctx;
            if (current.hasError()) return () -> current.error;
            return preparePredefinedModification(current, normFqn, ref, args);
        });
    }

    private java.util.function.Supplier<String> preparePredefinedModification(WriteProject ctx, String normFqn,
        PredefinedWriter.PredefinedRef ref, ModifyArgs args)
    {
        if (args.hasRolePayload || args.hasContentPayload)
        {
            return () -> ToolResult.error("'rights'/'templates'/'roleProperties'/'content' do not apply to " //$NON-NLS-1$
                + "a predefined item; '" + normFqn + "' addresses a predefined item. Use 'properties' " //$NON-NLS-1$ //$NON-NLS-2$
                + "(description / code on every owner, isFolder on a Catalog / " //$NON-NLS-1$ //$NON-NLS-2$
                + "ChartOfCharacteristicTypes, plus the owner-specific properties named in this " //$NON-NLS-1$
                + "tool's description).").toJson(); //$NON-NLS-1$
        }

        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            return () -> ToolResult.error(ownerTypeErr).toJson();
        }

        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        String propErr = PredefinedProperties.parseProperties(args.properties, true, props);
        if (propErr != null)
        {
            return () -> propErr;
        }

        Configuration config = ctx.config;
        // A ChartOfCharacteristicTypes item's valueType is the one per-item property that needs a
        // resolution context (Configuration + platform Version) PredefinedWriter itself cannot reach:
        // it is built via MetadataTypeBuilder, the SAME platform machinery an attribute's type uses.
        // (extDimensionTypes[].characteristicType is NOT a consumer - the writer resolves it by
        // navigating the live model, not against config.) Stash the SAME context the generic
        // attribute-type path (resolvePlatformVersion / ExtensionOriginUtils.isExtensionProject)
        // resolves on props for PredefinedWriter#modify to use. Configuration is fetched in the write:
        // only the version and project-kind flag survive preparation as scalars.
        props.version = ctx.platformVersion();
        props.isExtensionProject = ExtensionOriginUtils.isExtensionProject(ctx.project);
        // Owner resolution uses the yo-fallback; force-export targets the RESOLVED owner's canonical FQN.
        MetadataNodeResolver.ResolvedNode ownerResolved =
            MetadataNodeResolver.resolveExistingWithYoFallback(ctx.scope, ref.ownerFqn());
        if (ownerResolved.node == null)
        {
            return () -> ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use get_metadata_objects to list available objects." //$NON-NLS-1$
                + MetadataNodeResolver.yoNotFoundHint(ref.ownerFqn())
                + ctx.scope.addressingHint(ref.ownerFqn())).toJson();
        }
        MdObject owner = ownerResolved.node.object;
        String refusal = predefinedOwnerRefusal(ctx, ref, owner);
        if (refusal != null) { return () -> refusal; }

        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            return () -> ToolResult.error(ModifyMetadataService.ERR_NO_BM_MANAGER).toJson();
        }
        IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return () -> ToolResult.error(ModifyMetadataService.ERR_NO_BM_MODEL + args.projectName).toJson();
        }

        // Retyping a predefined item is as destructive as retyping an attribute (it can drop stored
        // values on the next database update), so it goes through the SAME consent gate the ordinary
        // valueType path uses - BEFORE the write transaction opens.
        final long ownerBmId = ((IBmObject)owner).bmGetId();
        final String itemName = ref.itemName;
        final String ownerFqn = ref.ownerFqn();
        return () -> writePredefined(ctx.project, normFqn, args.normReport, props,
            () -> PredefinedItemWrite.commit(bmModel, ownerBmId, config, props,
                txOwner -> modifyPredefinedInWrite(txOwner, itemName, props, ownerFqn)));
    }

    private static String predefinedOwnerRefusal(WriteProject ctx, PredefinedWriter.PredefinedRef ref, MdObject owner)
    {
        if (!(owner instanceof IBmObject))
        {
            return ToolResult.error("Owner object is not a BM object").toJson(); //$NON-NLS-1$
        }
        // The predefined items of an owner an extension adopted reach its .mdo only when the extension
        // marks them; otherwise EDT's .mdo writer drops the whole list (issues #709 / #710).
        return AdoptedPropertyRouter.refusalIfDropped(owner,
            owner.eClass().getEStructuralFeature("predefined"), ref.ownerFqn(), ctx.project, //$NON-NLS-1$
            ctx.platformVersion());
    }

    /** Asks consent for a retype, then runs {@code commit} (the BM write) and exports and reports its result. */
    private static String writePredefined(IProject project, String normFqn, MdNameNormalizer.Report report,
        PredefinedWriter.ItemProps props, Supplier<PredefinedItemWrite> commit)
    {
        if (props.valueTypeSet)
        {
            String consentErr = consentForPredefinedRetype(normFqn);
            if (consentErr != null)
            {
                return consentErr;
            }
        }

        PredefinedItemWrite written;
        try
        {
            written = commit.get();
        }
        catch (Exception e)
        {
            Refusals.log("Error modifying predefined item", e); //$NON-NLS-1$
            return ToolResult.error("Failed to modify: " + WriteProject.failureMessage(e)).toJson(); //$NON-NLS-1$
        }

        boolean persisted = BmTransactions.forceExportToDisk(project, written.ownerFqn());
        String modified = ModificationResult.buildModifiedResult(normFqn, PredefinedItemWrite.appliedProperties(props),
            persisted, report);
        return written.destination() == null ? modified
            : ToolResult.parse(modified).put("destination", written.destination()).toJson(); //$NON-NLS-1$
    }

    /**
     * The predefined-item write inside its transaction: first checks again, on the owner read inside the
     * transaction, that EDT's {@code .mdo} writer still keeps the owner's predefined items
     * ({@link AdoptedPropertyRouter#requireStillWritten}). The guard before the consent gate of a retype judged
     * it, and the extension state of 'predefined' can be set to None while the call waits there; written
     * anyway, the item would not reach the file while the call reports it written (#709 / #710). A
     * package-visible seam, so the check is pinned headless.
     *
     * @param txOwner the owner, read inside the write transaction
     * @param itemName the predefined item's name
     * @param props the parsed item properties
     * @param ownerFqn the owner's FQN as the call addresses it, for a refusal
     * @return the writer's result
     * @throws IllegalStateException when the owner's predefined items would now be dropped (rolls back)
     */
    public static PredefinedWriter.WriteResult modifyPredefinedInWrite(EObject txOwner, String itemName,
        PredefinedWriter.ItemProps props, String ownerFqn)
    {
        AdoptedPropertyRouter.requireStillWritten(txOwner, txOwner.eClass().getEStructuralFeature("predefined"), //$NON-NLS-1$
            null, ownerFqn);
        return PredefinedWriter.modify(txOwner, itemName, props);
    }

    /**
     * The predefined-item counterpart of {@link ModificationConsent#consentForTypeChanges}: a
     * {@code ChartOfCharacteristicTypes} predefined item's {@code valueType} is a real RETYPE (or a
     * clear), so it must pass the same destructive-consent gate an ordinary attribute retype does,
     * before the write transaction opens.
     *
     * @param normFqn the predefined item's normalized FQN
     * @return a ready {@link ToolResult#error} JSON payload when consent was not granted, else
     *         {@code null}
     */
    private static String consentForPredefinedRetype(String normFqn)
    {
        ConsentPreview preview = new ConsentPreview(
            "Change the data type of " + normFqn, //$NON-NLS-1$
            "Retyping stored data can drop existing values on the next database update.", //$NON-NLS-1$
            1, List.of(ModifyMetadataService.PROP_VALUE_TYPE));
        ConsentDecision consentDecision = DestructiveConsentGate.getInstance().requireConsent(ModifyMetadataService.TOOL_NAME, preview);
        if (consentDecision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(consentDecision, ModifyMetadataService.TOOL_NAME)).toJson();
        }
        return null;
    }
}
