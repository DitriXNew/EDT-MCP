/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationTarget.BmFetchPlan;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationTarget.ResolvedTarget;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.TypeChangeDefaults;
import com.ditrix.edt.mcp.server.utils.WriteScope;

final class PropertyStateEdit
{
    private final ModifyMetadataService service;

    PropertyStateEdit(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Sets the control state of adopted properties ({@code properties=[{name, state}]}) on the root of an
     * extension or on any adopted object (issues #1063 / #1062). It is a write of its own, not a value write:
     * it decides everything in the read preparation ({@link AdoptedPropertyStates#plan}), then sets the
     * states in ONE BM write transaction through EDT's {@code IMdAdoptedPropertyAccess} - Checked after the
     * base value was copied in - and exports the object's top object. The write transaction first decides
     * every requested step again and refuses the whole call when one differs from the plan, so the answer is
     * true of each of them; a call that changes nothing answers from the read preparation and writes nothing.
     */
    String modifyPropertyStates(WriteProject ctx, ModifyArgs args, String normFqn)
    {
        if (args.hasRolePayload || args.hasContentPayload || args.hasCommandsPayload)
        {
            return ToolResult.error("A call that sets property states takes only 'properties' entries of the form " //$NON-NLS-1$
                + "{name, state}; send rights / templates / roleProperties / content / commands in another call." //$NON-NLS-1$
                + ModificationTarget.NOTHING_CHANGED).toJson();
        }
        AdoptedPropertyStates.Parsed parsed = AdoptedPropertyStates.parse(args.properties);
        if (parsed.error() != null)
        {
            return ToolResult.error(parsed.error() + ModificationTarget.NOTHING_CHANGED).toJson();
        }
        if (!ExtensionOriginUtils.isExtensionProject(ctx.project))
        {
            return ToolResult.error("Project '" + ctx.project.getName() + "' is not an extension, so it has no " //$NON-NLS-1$ //$NON-NLS-2$
                + "adopted properties whose state could be set. Select an extension project with list_projects." //$NON-NLS-1$
                + ModificationTarget.NOTHING_CHANGED).toJson();
        }
        return WriteProject.prepareWrite(ctx.project, () -> preparePropertyStates(ctx, args, normFqn, parsed));
    }

    private java.util.function.Supplier<String> preparePropertyStates(WriteProject ctx, ModifyArgs args,
        String normFqn, AdoptedPropertyStates.Parsed parsed)
    {
        boolean headless = HostKind.current() == HostKind.HEADLESS;
        WriteProject current = headless ? service.resolveWriteProject(args.projectName, normFqn) : ctx;
        if (current.hasError())
        {
            return () -> current.error;
        }
        MetadataScope scope = headless ? current.scope : ctx.preparationScope();
        ResolvedTarget resolved = PropertyStateTarget.resolveStateTarget(scope, args.fqn, normFqn);
        if (resolved.error != null)
        {
            return () -> resolved.error;
        }
        MetadataNodeResolver.MetadataNode node = resolved.node;
        final String targetFqn = resolved.normFqn;
        MdObject target = node.object;
        String[] parts = targetFqn.split("\\."); //$NON-NLS-1$
        BmFetchPlan fetch = ModificationTarget.resolveBmFetchPlan(scope, node, target, parts);
        if (fetch.error != null)
        {
            return () -> fetch.error;
        }
        AdoptedPropertyStates.Plan plan = AdoptedPropertyStates.plan(current.project, target, targetFqn,
            current.platformVersion(), parsed.requests());
        if (plan.error() != null)
        {
            return () -> ToolResult.error(plan.error()).toJson();
        }
        if (!plan.changes())
        {
            WriteScope.recordNothingQueued();
            return () -> ModificationResult.buildModifiedResult(targetFqn, List.of(), false, args.normReport, List.of(), null,
                TypeChangeDefaults.Reset.NONE, plan.notes());
        }
        return prepareStateWrite(current.project, args, targetFqn, fetch, parts, plan);
    }

    private static java.util.function.Supplier<String> prepareStateWrite(IProject project, ModifyArgs args,
        String targetFqn, BmFetchPlan fetch, String[] parts, AdoptedPropertyStates.Plan plan)
    {
        var access = ExtensionServices.adoptedPropertyAccess();
        if (access == null)
        {
            return () -> ToolResult.error("EDT's IMdAdoptedPropertyAccess service is unavailable, so the " //$NON-NLS-1$
                + "states cannot be set. Retry once EDT has finished starting." + ModificationTarget.NOTHING_CHANGED).toJson(); //$NON-NLS-1$
        }
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            return () -> ToolResult.error(ModifyMetadataService.ERR_NO_BM_MANAGER).toJson();
        }
        IBmModel bmModel = BmModelResolver.resolve(project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return () -> ToolResult.error(ModifyMetadataService.ERR_NO_BM_MODEL + args.projectName).toJson();
        }
        return () -> {
            final String[] fileOwnerFqn = { null };
            try
            {
                BmTransactions.<Void>write(bmModel, "ModifyPropertyStates", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject applyTo = fetch.resolveApplyTarget(tx, parts);
                    fileOwnerFqn[0] = ReferencedTopObjects.fileOwnerFqn(applyTo);
                    // Every requested step is confirmed on this transaction's object, and on the base read
                    // again, before anything is written. The base is another BM model: its read cannot be
                    // held across this commit without a cross-model lock order, so a base edit that lands
                    // after that read is left to EDT's validator (AdoptedPropertyStates#confirm).
                    AdoptedPropertyStates.apply(project, applyTo, plan, access);
                    return null;
                });
            }
            catch (Exception e)
            {
                return propertyStateFailure(e, targetFqn);
            }
            boolean persisted = BmTransactions.forceExportToDisk(project, List.of(fileOwnerFqn[0]));
            return ModificationResult.buildModifiedResult(targetFqn, plan.changedNames(), persisted, args.normReport, List.of(), null,
                TypeChangeDefaults.Reset.NONE, plan.notes());
        };
    }

    private static String propertyStateFailure(Exception e, String targetFqn)
    {
        for (Throwable cause = e; cause != null; cause = cause.getCause())
        {
            if (cause instanceof AdoptedPropertyStates.ConcurrentChangeException)
            {
                return ToolResult.error("The property states of " + targetFqn + " were not set: " //$NON-NLS-1$ //$NON-NLS-2$
                    + cause.getMessage() + ". Read the states again and retry.").toJson(); //$NON-NLS-1$
            }
            if (cause.getCause() == cause)
            {
                break;
            }
        }
        Refusals.log("Error setting property states", e); //$NON-NLS-1$
        return ToolResult.error("Failed to set the property states: " + WriteProject.failureMessage(e)).toJson(); //$NON-NLS-1$
    }
}
