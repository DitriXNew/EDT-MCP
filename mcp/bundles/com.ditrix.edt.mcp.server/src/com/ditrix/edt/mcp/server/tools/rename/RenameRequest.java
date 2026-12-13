/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;

/** Validates the request and selects the form, predefined or metadata rename path. */
final class RenameRequest
{
    private final MetadataRenameService service;

    RenameRequest(MetadataRenameService service)
    {
        this.service = service;
    }

    String resolve(String projectName, String objectFqn, String newName,
        boolean confirm, DisableRequest disableRequest, String expectedHash, int maxResults,
        RenameProgress progress)
    {
        // ONE point of judgment for BOTH branches, and it runs before anything is resolved: an
        // identifier is an identifier whether the target lives in the mdclass tree or on a form, so
        // the rule cannot sit inside one of the two paths.
        String badName = MetadataRenameService.invalidNewNameError(newName);
        if (badName != null)
        {
            return ToolResult.error(badName).toJson();
        }

        String memberRefusal = ReferencedTopObjects.memberOperationRefusal(MetadataRenameService.TOOL_NAME, objectFqn);
        if (memberRefusal != null)
        {
            return ToolResult.error(memberRefusal).toJson();
        }

        // An empty or padded segment is refused for EVERY branch, before any is chosen: the form-element
        // parser drops a trailing empty segment and its kind lookup trims, so the form branch would
        // otherwise rename the element a shorter or trimmed address names.
        String malformed = MetadataRenameService.malformedAddressRefusal(MetadataTypeUtils.normalizeFqn(objectFqn));
        if (malformed != null)
        {
            return ToolResult.error(malformed).toJson();
        }

        // Resolve the project and its metadata ROOT: a configuration, or the own roots of an external-objects
        // project - which may be linked to no base configuration at all, and then has none (issue #994).
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveMetadataRoot(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        IProject project = resolved.project();
        Configuration config = resolved.configuration();
        MetadataScope rootScope = resolved.scope();

        objectFqn = MetadataTypeUtils.normalizeFqn(objectFqn);

        // Vendor support, before any refactoring exists: EDT's rename checks only the referencing
        // objects, never the renamed one itself (#642).
        String locked = RenameTargets.vendorSupportRefusal(rootScope, objectFqn);
        if (locked != null)
        {
            return ToolResult.error(locked).toJson();
        }

        // A FQN addressing a FORM element (attribute / column / command / field / button / group /
        // decoration / table) is handled by a dedicated branch BEFORE the mdclass path, mirroring how
        // delete_metadata dispatches the same shapes: form elements live on the form's content model,
        // not the mdclass tree, so resolveTarget below can never see them. The dispatch precedes the
        // IMdRefactoringService lookup on purpose - a form rename must not fail because an unrelated
        // mdclass service is unavailable (issue #381).
        FormElementWriter.FormMemberRef formRef = FormMemberAddress.parse(objectFqn);
        if (formRef != null)
        {
            return new FormRename(service).renameFormMember(project, rootScope, objectFqn, newName, confirm, disableRequest,
                expectedHash, maxResults, progress, formRef);
        }

        // Get refactoring service
        IMdRefactoringService refactoringService = EdtAccess.editors().getMdRefactoringService();
        if (refactoringService == null)
        {
            return ToolResult.error("IMdRefactoringService not available").toJson(); //$NON-NLS-1$
        }

        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(objectFqn);
        if (predefinedRef != null)
        {
            return new PredefinedRename(service).renamePredefinedItem(project, config, objectFqn, newName, confirm, disableRequest,
                expectedHash, maxResults, progress, predefinedRef, refactoringService);
        }

        // Find the object
        final String normalizedFqn = objectFqn;
        return service.readBoundary(project, "Prepare metadata rename", () -> {
            Configuration currentConfig = com.ditrix.edt.mcp.server.host.HostKind.current()
                == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                ? EdtAccess.projects().getConfigurationProvider().getConfiguration(project) : config;
            MetadataScope scope = MetadataScope.of(project, currentConfig);
            MdObject targetObject = RenameTargets.resolveTarget(scope, normalizedFqn);
            if (targetObject == null)
            {
                String notFound = RenameTargets.notFoundMessage(scope, normalizedFqn);
                return (java.util.function.Supplier<String>)() -> ToolResult.error(notFound).toJson();
            }
            String clash = RenameTargets.nameClashRefusal(scope, normalizedFqn, targetObject, newName);
            if (clash != null)
            {
                return (java.util.function.Supplier<String>)() -> ToolResult.error(clash).toJson();
            }

            // NB: an ADOPTED object in a configuration extension CAN be renamed - exactly as the EDT UI rename
            // allows. A copy adopted while its extension's root kept keepMappingToExtendedConfigurationObjectsByIDs
            // on a platform above 8.3.14 holds its link to the base object by UUID in a separate field
            // (extendedConfigurationObject), which the EDT rename refactoring below leaves intact. A copy adopted
            // without it has no such link (EDT never adds one later), and renaming it breaks its mapping, as in the
            // UI; adopt_metadata_object says which kind a copy is. (Do NOT refuse adopted objects.)

            BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(project);
            return new MdClassRename(service).planMdClassRename(project, normalizedFqn, newName, targetObject, confirm,
                disableRequest, expectedHash, maxResults, progress, refactoringService, modelResolution);
        }).get();
    }
}
