/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.applyChanges;
import static com.ditrix.edt.mcp.server.utils.MetadataBatchValidation.declaredCodesAfterBatch;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.validateAndPrepare;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationTarget.BmFetchPlan;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.BatchContext;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.ditrix.edt.mcp.server.utils.TypeChangeDefaults;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonObject;

final class PropertyModification
{
    private final ModifyMetadataService service;

    PropertyModification(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Applies a generic 'properties' change to the resolved node through the BM write boundary (the
     * remaining case once the form / role / content branches are ruled out): resolves the BM re-fetch
     * strategy and the platform version, validates + prepares every change (fail fast, no partial
     * mutation), runs the destructive-consent gate for a retype, then applies the changes inside ONE BM
     * write transaction and force-exports the TOP object. Extracted verbatim from
     * {@link ModifyMetadataService#executeOnUiThread}; the reject conditions, the consent-gate call and the force-export are
     * unchanged.
     */
    String applyGenericPropertyChanges(WriteProject ctx, String projectName, String normFqn,
        MetadataNodeResolver.MetadataNode node, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        return WriteProject.prepareWrite(ctx.project, () -> {
            WriteProject current = HostKind.current() == HostKind.HEADLESS
                ? service.resolveWriteProject(projectName, normFqn) : ctx;
            if (current.hasError()) return () -> current.error;
            MetadataNodeResolver.MetadataNode currentNode = HostKind.current() == HostKind.HEADLESS
                ? ModificationTarget.resolveGenericWriteNode(current.scope, normFqn) : node;
            if (currentNode == null) return () -> ToolResult.error("Node no longer exists: " + normFqn).toJson();
            return prepareGenericPropertyChanges(current, projectName, normFqn, currentNode,
                currentNode.object, properties, normReport);
        });
    }

    private java.util.function.Supplier<String> prepareGenericPropertyChanges(WriteProject ctx, String projectName, String normFqn,
        MetadataNodeResolver.MetadataNode node, MdObject target, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        Configuration config = ctx.config;

        // Resolve the BM re-fetch strategy (mutation must re-fetch inside the write tx). Only TOP
        // objects are re-fetchable by bmId, so for a member we re-fetch the TOP object and
        // re-navigate to the leaf's owner BY NAME inside the tx - this is what lets a member of a
        // NESTED object (e.g. a tabular-section attribute) be modified, not just a direct member.
        final String[] parts = normFqn.split("\\."); //$NON-NLS-1$
        BmFetchPlan plan = ModificationTarget.resolveBmFetchPlan(ctx.scope, node, target, parts);
        if (plan.error != null)
        {
            return () -> plan.error;
        }
        // Type descriptions and native compatibilityMode require the project runtime.
        final Version version = ctx.platformVersion();

        // Validate every property against the introspected schema BEFORE any write (fail fast, no
        // partial mutation). On success, collect the prepared changes to apply inside the tx. Computed
        // once so an unresolved 'type' reference can append the extension-adopt hint (issue #262).
        boolean isExtensionProject = ExtensionOriginUtils.isExtensionProject(ctx.project);
        List<PreparedChange> changes = new ArrayList<>();
        String prepErr = validateAndPrepare(new BatchContext(ctx.project, ctx.scope, config, version), target,
            properties, changes, normReport, isExtensionProject, service::buildTypeDescription);
        if (prepErr != null)
        {
            return () -> prepErr;
        }

        // A change of an object an extension ADOPTED goes where EDT keeps it - its extension block - or
        // refuses the call, before the consent gate and the write (issues #709 / #710).
        AdoptedPropertyRouter.Routing routing = PropertyChangePlan.routeAdopted(normFqn, ctx.project, ctx.scope, config, version,
            target, changes, AdoptedPropertyRouter::route);
        if (routing.isRefused())
        {
            return routing::refusal;
        }
        if (changes.isEmpty() && !routing.notes().isEmpty())
        {
            // Every change of the call leaves the object as it is: nothing to write, nothing to export -
            // a finding, published as an empty writtenProjects (#408).
            WriteScope.recordNothingQueued();
            return () -> ModificationResult.buildModifiedResult(normFqn, List.of(), false, normReport, List.of(), null,
                TypeChangeDefaults.Reset.NONE, routing.notes());
        }

        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            return () -> ToolResult.error(ModifyMetadataService.ERR_NO_BM_MANAGER).toJson();
        }
        IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return () -> ToolResult.error(ModifyMetadataService.ERR_NO_BM_MODEL + projectName).toJson();
        }

        final List<String> applied = PropertyChangePlan.appliedFeatureNames(changes);
        XdtoNamespaceWrite namespace = XdtoNamespaceWrite.prepare(config, applied);
        if (namespace.error() != null)
        {
            return namespace.error();
        }
        // Read OUTSIDE the write transaction (a plain configuration read, like the language
        // resolution the prepare step already did); only the per-object present locales are
        // collected inside. Issue #298.
        final List<String> declaredCodes = ctx.scope.declaredOrOverride(
            declaredCodesAfterBatch(config, target, properties));
        final List<String> externalLocales = ModificationLocales.externalLocalesForWrite(ctx, declaredCodes);
        final TemplateType requestedTemplateType = PropertyChangePlan.requestedTemplateType(changes);

        return () -> {
            String consentErr = service.consent.consentThenBaseCheck(normFqn, changes, routing);
            if (consentErr != null)
            {
                return consentErr;
            }

            PropertyWriteOutcome outcome = new PropertyWriteOutcome();
            try (TemplateContentSupport.Context templates = new TemplateContentSupport.Context(ctx.project))
            {
                BmTransactions.<Void>write(bmModel, "ModifyMetadata", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject applyTo = plan.resolveApplyTarget(tx, parts);
                    outcome.fileOwnerFqn = ReferencedTopObjects.fileOwnerFqn(applyTo);
                    String oldNamespace = namespace.beforeChange(applyTo);
                    outcome.localizedReport.rememberPreState(applyTo, changes);
                    outcome.retypeTemplate(applyTo, requestedTemplateType, templates, tx, normFqn);
                    outcome.typeReset = applyChanges(applyTo, changes, tx, normFqn);
                    outcome.localizedReport.collectWithLocales(applyTo, changes, declaredCodes,
                        ModificationLocales.localesInUseDuringWrite(ctx, tx, declaredCodes, externalLocales));
                    namespace.synchronize(tx, applyTo, oldNamespace, outcome);
                    return null;
                });
                templates.commit();
            }
            catch (Exception e)
            {
                return TemplateContentSupport.failureAnswer(e, ModificationResult.propertyWriteFailure(e));
            }

            boolean persisted = BmTransactions.forceExportToDisk(ctx.project, outcome.exportFqns(changes));
            return ModificationResult.buildModifiedResult(normFqn, applied, persisted, normReport, outcome.cascadedPackageNames,
                outcome.localizedReport, outcome.typeReset, PropertyChangePlan.adoptedNotes(routing, changes));
        };
    }
}
