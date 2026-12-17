/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.fqnOrNull;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.topObject;
import static com.ditrix.edt.mcp.server.utils.DcsTargetReferences.typeName;
import static com.ditrix.edt.mcp.server.utils.DcsTargetResolver.failure;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Failure;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.FailureCode;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Resolution;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.RootClassification;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/** Captures stable BM identities in a host read before a DCS transaction. */
final class DcsTargetIdentity
{
    private static final String DCS_ROOT_TARGET = "DCS root target '"; //$NON-NLS-1$

    private DcsTargetIdentity() { }

    /** No live metadata object crosses from target navigation into the later content transaction. */
    record RootIdentity(long objectId, long ownerId, String ownerFqn, Failure failure)
    {
        static RootIdentity failed(Resolution resolution)
        {
            return new RootIdentity(0, 0, null, resolution.failure());
        }
    }

    private static MetadataScope scopeInRead(ProjectContext.ConfigurationResult context)
    {
        return com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? ProjectContext.of(context.project().getName()).resolveMetadataRootInTransaction().scope() : context.scope();
    }

    static RootIdentity captureRoot(ProjectContext.ConfigurationResult context,
        RootClassification classification, boolean report)
    {
        return ReadToolExecution.readOnHost(context.project(), "Resolve DCS target", () ->
            rootInRead(context, classification.normalizedRoot, report));
    }

    private static RootIdentity rootInRead(ProjectContext.ConfigurationResult context, String fqn, boolean report)
    {
        String ownerType = DcsMainSchemaOwner.expectedType(fqn);
        var node = MetadataNodeResolver.resolveExisting(scopeInRead(context), fqn);
        if (node == null) return RootIdentity.failed(notFound(fqn, report
            ? "Verify the " + ownerType + " programmatic Name with get_metadata_objects, then retry."
            : "Verify the template programmatic Name and owner FQN with get_metadata_details, then retry."));
        if (report ? !DcsMainSchemaOwner.supports(node.object) : !(node.object instanceof BasicTemplate))
            return RootIdentity.failed(wrongType(fqn, node.object, report
                ? "Address an existing " + ownerType + ".<Name> root."
                : "Address a CommonTemplate or an object's Template member."));
        return identify(fqn, node.object);
    }

    private static RootIdentity identify(String fqn, EObject value)
    {
        if (!(value instanceof IBmObject object))
            return RootIdentity.failed(bmObjectUnavailable(fqn, value));
        IBmObject owner = topObject(object);
        String ownerFqn = fqnOrNull(owner);
        if (owner == null || ownerFqn == null) return RootIdentity.failed(exportOwnerUnavailable(fqn));
        return new RootIdentity(object.bmGetId(), owner.bmGetId(), ownerFqn, null);
    }

    static RootIdentity captureForm(ProjectContext.ConfigurationResult context, String fqn,
        String formPath)
    {
        return ReadToolExecution.readOnHost(context.project(), "Resolve DCS form", () -> {
            MdObject form = FormStructureReader.resolveMdForm(scopeInRead(context), formPath);
            if (form == null) return RootIdentity.failed(notFound(fqn,
                "Verify the form and attribute programmatic Names with get_metadata_details, then retry."));
            if (!(form instanceof IBmObject object)) return RootIdentity.failed(bmObjectUnavailable(fqn, form));
            return new RootIdentity(object.bmGetId(), 0, null, null);
        });
    }

    private static Resolution notFound(String fqn, String fix)
    {
        return failure(FailureCode.TARGET_NOT_FOUND, fqn, null,
            DCS_ROOT_TARGET + fqn + "' was not found. " + fix); //$NON-NLS-1$
    }

    private static Resolution wrongType(String fqn, EObject actual, String fix)
    {
        String actualType = typeName(actual);
        return failure(FailureCode.WRONG_TARGET_TYPE, fqn, actualType,
            DCS_ROOT_TARGET + fqn + "' is '" + actualType + "', which cannot own the " //$NON-NLS-1$ //$NON-NLS-2$
                + "requested DCS content. " + fix); //$NON-NLS-1$
    }

    private static Resolution bmObjectUnavailable(String fqn, EObject actual)
    {
        return failure(FailureCode.BM_OBJECT_UNAVAILABLE, fqn, typeName(actual),
            DCS_ROOT_TARGET + fqn + "' is not a managed BM object. Re-open or clean the " //$NON-NLS-1$
                + "project, then retry."); //$NON-NLS-1$
    }

    private static Resolution exportOwnerUnavailable(String fqn)
    {
        return failure(FailureCode.BM_OBJECT_UNAVAILABLE, fqn, null,
            "Cannot determine the top-level force-export target for DCS root '" + fqn //$NON-NLS-1$
                + "'. Re-open or clean the project, then retry; if it persists, report the FQN."); //$NON-NLS-1$
    }
}
