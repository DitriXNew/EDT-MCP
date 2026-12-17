/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreparation.HolderChange;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.ExcludedCommandsSupport;
import com.ditrix.edt.mcp.server.utils.FormHandlerCleanup;
import com.ditrix.edt.mcp.server.utils.FormRootExtInfo;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonObject;

final class FormPropertyWrite
{
    private static final String EXT_INFO = "extInfo"; //$NON-NLS-1$

    private final ModifyMetadataService service;

    FormPropertyWrite(ModifyMetadataService service)
    {
        this.service = service;
    }

    /** Resolves the form-model EObject whose ordinary properties the shared apply loop will set. */
    @FunctionalInterface
    interface FormPropertyTargetResolver
    {
        EObject resolve(EObject formModel);
    }

    /**
     * Applies ordinary properties to either the form MODEL ROOT or a resolved form member. This is
     * the single form property loop: it prepares every {@link HolderChange} before applying any,
     * performs the extInfo holder hop, tracks localized pre/post state, records applied features and
     * returns the common modified/persisted/normalization result shape.
     */
    String applyFormProperties(WriteProject ctx, String normFqn, // NOSONAR shared root/member contract
        List<JsonObject> properties, MdNameNormalizer.Report normReport,
        FormElementWriter.FormEditContext fctx, Version version, String taskName,
        FormPropertyTargetResolver targetResolver, String nonAssignableHint)
    {
        // A form root's/member's title is localized too, so it gets the same report the mdclass path
        // gives (issue #298). The declared codes are read OUTSIDE the write transaction.
        final List<String> declaredCodes = WriteProject.readPreparation(ctx.project, () -> ctx.preparationScope().declaredLanguageCodes());
        final List<String> externalLocales = ModificationLocales.externalLocalesForWrite(ctx, declaredCodes);
        FormWriteOutcome outcome = new FormWriteOutcome();
        // Validate + apply inside ONE BM write transaction: resolve the target, validate every
        // property (a failure throws FormValidationException carrying the JSON error BEFORE any eSet,
        // so the tx rolls back with no partial mutation), then apply. A member is re-navigated by name
        // inside the tx; the root is the re-fetched content form itself. Building the change values
        // and setting them in the SAME tx avoids any cross-transaction detached-object concern.
        final boolean persisted = FormElementWriter.writeEditableForm(fctx, taskName,
            (formModel, tx) ->
            {
                EObject target = targetResolver.resolve(formModel);
                List<HolderChange> changes =
                    new FormMemberPreparation(service).prepareBatch(ctx.transactionScope(tx), version, target, properties, normReport,
                        nonAssignableHint);
                // Read translations after all writes, while their receivers still belong to this transaction.
                for (LocalizedChange localized : outcome.apply(formModel, tx, target, changes, properties, version))
                {
                    outcome.localizedReport.collectWithLocales(localized.holder(), List.of(localized.change()),
                        declaredCodes, ModificationLocales.localesInUseDuringWrite(ctx, tx, declaredCodes, externalLocales));
                }
            });
        return outcome.result(normFqn, normReport, persisted);
    }

    private record LocalizedChange(EObject holder, PreparedChange change) { }

    private static final class FormWriteOutcome
    {
        final List<String> applied = new ArrayList<>();
        final LocalizedWriteReport localizedReport = new LocalizedWriteReport();
        // Attributes this call took the main flag AWAY from - a change to a member the caller did
        // not address, so it is reported rather than left to be discovered.
        final List<String> demotedMains = new ArrayList<>();
        // Same rule for the bindings a KIND change took with it (issue #601): the caller addressed
        // the item's type, not its subscriptions, so a removal it did not ask for is reported.
        final List<String> removedHandlers = new ArrayList<>();
        // Sizes (and steps) the retyped field's fresh ext-info was given, because EDT rejects zero.
        final List<String> initializedDefaults = new ArrayList<>();

        final List<String> writtenExcludedCommands = new ArrayList<>();

        List<LocalizedChange> apply(EObject formModel, IBmTransaction tx, EObject target, List<HolderChange> changes,
            List<JsonObject> properties, Version version)
        {
            List<LocalizedChange> localized = new ArrayList<>();
            boolean mainFlagWritten = false;
            boolean itemKindWritten = false;
            final List<Object> pairingBefore = FormItemPairing.itemPairingOf(target);
            for (HolderChange hc : changes)
            {
                // A direct feature lands on the target; a property on the nested <extInfo> lands
                // on the extInfo holder, created (or reused) here now that every property has
                // validated. Mixing both in one call routes each change to its correct receiver.
                EObject holder = hc.onExtInfo
                    ? com.ditrix.edt.mcp.server.utils.FormItemPairing.ensureExtInfo(formModel, target, initializedDefaults) : target;
                // BEFORE the write: whether this locale already held text decides if the
                // OTHER locales go stale (see LocalizedWriteReport.rememberPreState).
                localizedReport.rememberPreState(holder, List.of(hc.change));
                hc.change.applyTo(holder, tx);
                if (hc.change.scalarValue instanceof ExcludedCommandsSupport.Plan plan)
                {
                    writtenExcludedCommands.clear();
                    writtenExcludedCommands.addAll(plan.names());
                }
                applied.add(hc.change.featureName());
                if (FormItemPairing.syncExtInfoAfter(hc, formModel, target, removedHandlers, initializedDefaults))
                {
                    applied.add(EXT_INFO);
                }
                mainFlagWritten = mainFlagWritten || FormItemPairing.decidesFormExtInfo(hc);
                itemKindWritten = itemKindWritten || FormItemPairing.writesItemKind(hc);
                if (hc.change.isLocalized())
                {
                    // Remember the receiver the change actually landed on: a title on the
                    // member and one on its <extInfo> live in different objects.
                    localized.add(new LocalizedChange(holder, hc.change));
                }
            }
            // Which events the item still publishes is decided ONCE, on the kind the batch
            // LEAVES. Per change it would answer about an intermediate kind: applied in order,
            // [type=LabelField, type=InputField] would drop, at the LabelField step, the very
            // subscriptions InputField publishes. Same last-write-wins rule the retype verdict
            // and the main flag follow.
            if (FormItemPairing.pairingChanged(itemKindWritten, pairingBefore, target))
            {
                removedHandlers.addAll(
                    FormHandlerCleanup.dropUnpublishedItemHandlers(target, version));
            }
            // A main-attribute promotion is the platform's setMainAttribute: it demotes the
            // previous main first, then re-derives the root ext-info from the FINAL state of
            // the batch (per change it would depend on the order the properties arrived in).
            if (mainFlagWritten)
            {
                syncMain(formModel, target, properties);
            }
            return localized;
        }

        private void syncMain(EObject formModel, EObject target, List<JsonObject> properties)
        {
            // Demoted by the PROMOTION the batch performed, even when a later write in the
            // same batch takes the flag back off this one.
            if (FormRetypeCheck.mainPromotedIn(properties))
            {
                demotedMains.addAll(
                    FormRootExtInfo.demoteOtherMainAttributes(formModel, target));
            }
            if (FormRootExtInfo.syncFormExtInfo(formModel) != null
                && !applied.contains(EXT_INFO))
            {
                applied.add(EXT_INFO);
            }
        }

        String result(String normFqn, MdNameNormalizer.Report normReport, boolean persisted)
        {
            ToolResult result = ToolResult.success()
                .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
                .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
                .put(ModifyMetadataService.KEY_APPLIED, applied)
                .put(ModifyMetadataService.KEY_PERSISTED, persisted);
            if (applied.contains(ExcludedCommandsSupport.PROPERTY))
            {
                result.put(ExcludedCommandsSupport.PROPERTY, writtenExcludedCommands);
            }
            localizedReport.addTo(result);
            normReport.addTo(result);
            if (!demotedMains.isEmpty())
            {
                result.put("demotedMainAttributes", demotedMains); //$NON-NLS-1$
            }
            if (!removedHandlers.isEmpty())
            {
                result.put(ModifyMetadataService.KEY_REMOVED_EVENT_HANDLERS, removedHandlers);
            }
            if (!initializedDefaults.isEmpty())
            {
                result.put(ModifyMetadataService.KEY_INITIALIZED_EXT_INFO_DEFAULTS, initializedDefaults);
            }
            return result
                .put(McpKeys.MESSAGE, ModifyMetadataService.MSG_MODIFIED_PREFIX + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + " (" + String.join(", ", applied) + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .toJson();
        }
    }
}
