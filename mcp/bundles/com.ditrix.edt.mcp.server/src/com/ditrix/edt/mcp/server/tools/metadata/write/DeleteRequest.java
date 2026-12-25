/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.SETTLE_TIMEOUT_MS;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.TOOL_NAME;

import java.util.Map;

import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.FormAttributeUsage;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

/** Validates arguments and routes a resolved project to its deletion workflow. */
final class DeleteRequest
{
    private final DeleteMetadataService service;

    DeleteRequest(DeleteMetadataService service)
    {
        this.service = service;
    }

    String beforeUiThreadOrError(Map<String, String> params)
    {
        if (!requiresCascade(params))
        {
            return null;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        return ToolWaitBudget.call(TOOL_NAME + " preflight", SETTLE_TIMEOUT_MS, //$NON-NLS-1$
            () -> service.cascadeSettler.settle(projectName, ToolWaitBudget.innerWaitMs(MetadataCascadeBudget.SETTLE_WAIT_MS)),
            false);
    }

    private static boolean requiresCascade(Map<String, String> params)
    {
        if (params.containsKey(MetadataDeleteBatch.OPERATIONS))
        {
            return false;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty() || fqn == null || fqn.isEmpty())
        {
            return false;
        }
        try
        {
            return requiresCascade(MetadataTypeUtils.normalizeFqn(fqn));
        }
        catch (RuntimeException e)
        {
            // Preserve the existing UI-thread validation/error path for a malformed specialized FQN.
            return false;
        }
    }

    private static boolean requiresCascade(String normFqn)
    {
        return FormMemberAddress.parse(normFqn) == null
            && FormMemberAddress.parseOwnedFormObject(normFqn) == null
            && XdtoWriter.parseMemberRef(normFqn) == null
            && PredefinedWriter.parseRef(normFqn) == null;
    }

    String executeOnUiThread(Map<String, String> params)
    {
        try
        {
            return delete(params);
        }
        finally
        {
            if (requiresCascade(params))
            {
                BslIndexBuild.scheduleFollowUp();
            }
        }
    }

    private String delete(Map<String, String> params)
    {
        if (params.containsKey("operations"))
        {
            return new FormBatchDelete(service).deleteFormBatch(params);
        }
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$
        if (!confirm)
        {
            // A preview writes nothing, on every branch - the flag IS the gate. Said once, here,
            // and safe against being wrong: an actual write record always beats it.
            WriteScope.recordNothingQueued();
        }
        boolean force = JsonUtils.extractBooleanArgument(params, "force", false); //$NON-NLS-1$
        String expectedHash = JsonUtils.extractStringArgument(params, "expectedHash"); //$NON-NLS-1$

        // Normalized BEFORE the context is resolved, because the FQN goes IN: the specialized
        // deletes below (predefined item, XDTO member) return before the generic path that
        // appends the addressing hint, so a type this project kind cannot hold was reported as a
        // missing local owner - sending the caller to look for something that can never be here
        // (issue #309).
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        // Validate subsystem chain requests before context resolution can run the tolerant support
        // lookup - by the one rule modify_metadata applies too, whether or not the address parses as a
        // chain (Subsystem.A..Subsystem.B, Subsystem.A.Catalog.B; issue #897).
        String malformed = SubsystemUtils.malformedChainError(normFqn);
        if (malformed != null)
        {
            return ToolResult.error(malformed + " Nothing was deleted.").toJson(); //$NON-NLS-1$
        }
        DeleteProject ctx = service.resolveDeleteProject(projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }

        return dispatchDelete(ctx, projectName, fqn, normFqn, confirm, force, expectedHash);
    }

    private String dispatchDelete(DeleteProject ctx, String projectName, String fqn, String normFqn,
        boolean confirm, boolean force, String expectedHash)
    {
        // A FQN addressing a FORM member (item / attribute / command / handler) is handled by a
        // dedicated branch: form members live on the editable Form content model (a cross-model hop),
        // not the mdclass tree, and are removed directly (the md-refactoring service is mdclass-only).
        FormElementWriter.FormMemberRef formRef = FormMemberAddress.parse(normFqn);
        if (formRef != null)
        {
            String columnErr = FormAttributeUsage.columnAddressingError(formRef);
            if (columnErr != null)
            {
                return ToolResult.error(columnErr).toJson();
            }
            return new FormMemberDelete(service).deleteFormMember(ctx, normFqn, formRef, confirm, expectedHash);
        }

        // A 4-part form FQN (Type.Object.Form.FormName) addresses the FORM OBJECT itself. create_metadata
        // accepts this FQN to CREATE an owned form; to stay symmetric, delete it the same way: an
        // owned BasicForm is removed by cascade through its owner's 'forms' collection, not by the
        // md-refactoring service (it is not a top object, so resolveExisting / the delete refactoring see
        // nothing here). A CommonForm (2 parts) is NOT matched - it is a real top object handled below.
        FormElementWriter.FormObjectRef formObjectRef = FormMemberAddress.parseOwnedFormObject(normFqn);
        if (formObjectRef != null)
        {
            return new FormObjectDelete(service).deleteFormObject(ctx, normFqn, formObjectRef, confirm);
        }

        // A FQN addressing an XDTO PACKAGE MEMBER (an ObjectType or a Property - issue #183 stream 1)
        // is handled by a dedicated branch too: it lives on the package's lazily materialized
        // xdto.model content (a cross-model hop), not the mdclass tree, so the md-refactoring service
        // (mdclass-only) cannot see it - removed directly instead, mirroring the form-member delete's
        // two-phase preview/confirm shape.
        XdtoWriter.MemberRef xdtoRef = XdtoWriter.parseMemberRef(normFqn);
        if (xdtoRef != null)
        {
            return new XdtoMemberDelete(service).deleteXdtoMember(ctx, normFqn, xdtoRef, confirm);
        }

        // A FQN addressing a PREDEFINED item (Catalog/ChartOfCharacteristicTypes.Name.Predefined.Item)
        // is handled by a dedicated branch too: the predefined content is a plain EMF containment on
        // the owner, not a top object the md-refactoring service can see (issue #293).
        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(normFqn);
        if (predefinedRef != null)
        {
            return new PredefinedItemDelete(service).deletePredefinedItem(ctx, normFqn, predefinedRef, confirm, force);
        }

        // The md-refactoring service is needed ONLY by the generic mdclass path below - the
        // form-member / form-object / XDTO-member / predefined-item branches above delete directly
        // through their own content models, so its unavailability (e.g. during startup) must not block
        // them.
        IMdRefactoringService refactoringService = EdtAccess.editors().getMdRefactoringService();
        if (refactoringService == null)
        {
            return ToolResult.error("IMdRefactoringService not available").toJson(); //$NON-NLS-1$
        }

        final String requested = normFqn;
        return DeleteProject.prepareWrite(ctx.project, () -> {
            DeleteProject current = com.ditrix.edt.mcp.server.host.HostKind.current()
                == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                ? service.resolveDeleteProject(projectName, requested) : ctx;
            if (current.hasError()) return () -> current.error;
            return new MdClassDelete(service).planGenericDelete(current, fqn, requested, confirm, force, refactoringService);
        });
    }

    static String unavailableModelError(BmModelResolver.Resolution resolution,
        String stateStatement)
    {
        return ToolResult.error(resolution.actionableError(TOOL_NAME, stateStatement)).toJson();
    }

    // ==================== FORM members (cross-model hop) ====================

    /** The project's platform version, or {@code null} when it cannot be resolved. */
    static Version platformVersionOf(DeleteProject ctx)
    {
        return com.ditrix.edt.mcp.server.utils.ProjectContext.platformVersion(ctx.project);
    }
}
