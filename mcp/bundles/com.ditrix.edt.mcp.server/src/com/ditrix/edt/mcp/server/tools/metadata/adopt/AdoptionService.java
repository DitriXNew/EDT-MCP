/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.adoptedCopy;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.readAdoptionLookup;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.sourceInRead;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionMapping.keepsMappingByIds;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects.extensionModel;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects.platformVersion;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.adoptedResult;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.alreadyAdoptedResult;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.adoptUnderWorkspaceRule;

import java.util.function.Supplier;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionMapping.MappingEvidence;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.AdoptionChanges;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.AdoptionWrite;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.WriteScope;

import org.eclipse.core.resources.IProject;

public final class AdoptionService
{
    private AdoptionService() { }

    public static String adopt(IProject project, MetadataScope scope, Supplier<MetadataScope> preparationScope,
        AdoptionSource source, IExtensionProject target, IModelObjectAdopter adopter,
        boolean includeReferencedPictures) throws Exception
    {
        String extName = target.getProject().getName();
        // The mapping note says what the COPY is - whether it carries the extendedConfigurationObject link to its base
        // object - and the root's flag and the platform version only name the likely reason (#706). The flag is read
        // before the adoption, as EDT's copier reads it during the adoption.
        IBmModel extensionModel = extensionModel(target);
        MappingEvidence mapping = new MappingEvidence(extName, extensionModel, platformVersion(target),
            extensionModel == null ? null : keepsMappingByIds(extensionModel));

        if (includeReferencedPictures)
        {
            FormPicturePlan plan = new FormPicturePlan(project, preparationScope, source, target, adopter, extensionModel);
            String early = plan.preflight(mapping);
            return early == null ? new FormAdoption(plan).execute(project, scope, mapping) : early;
        }

        if (readAdoptionLookup(target, () -> adopter.isAdopted(sourceInRead(target.getParentProject(), source.fqn, source.object), target)))
        {
            // A SUCCESS that changes nothing: adoptAndAttach is never called, so no export is
            // queued anywhere. Stated rather than left silent, because "queued nothing" and "did
            // not say" owe the barrier different answers.
            WriteScope.recordNothingQueued();
            // The existing copy's link was decided when it was adopted, under the flag and the version of that time.
            return alreadyAdoptedResult(source, extName,
                mapping.forEarlierCopy(adoptedCopy(adopter, source.object, source.fqn, target)));
        }

        // Vendor support (#642) does not apply: the base side is only read, and EDT reads support
        // only for a NATIVE configuration root - an extension's root is ADOPTED, so nothing here locks.

        if (extensionModel == null)
        {
            return ToolResult.error("Cannot inspect extension '" + extName //$NON-NLS-1$
                + "' before adoption. Wait for the project to finish loading and retry.").toJson(); //$NON-NLS-1$
        }
        AdoptionWrite write = adoptUnderWorkspaceRule(project.getWorkspace(), extensionModel,
            adopter, source.object, scope, source.fqn, target);
        Long adoptedId = write.copyId;
        if (adoptedId == null)
        {
            WriteScope.recordNothingQueued();
            return alreadyAdoptedResult(source, extName,
                mapping.forEarlierCopy(adoptedCopy(adopter, source.object, source.fqn, target)));
        }

        AdoptionChanges changes = write.changes;
        // The global-context commit also schedules EDT's cascade exports; explicitly submit every
        // added metadata TOP here so WriteScope/history and the export barrier share the full set.
        boolean persisted = changes.persistToDisk(target.getProject());

        // What the new copy IS, read back after the adoption - not what the flag and the version say it should be.
        return adoptedResult(source, extName, persisted, mapping.forNewCopy(adoptedId), changes);
    }
}
