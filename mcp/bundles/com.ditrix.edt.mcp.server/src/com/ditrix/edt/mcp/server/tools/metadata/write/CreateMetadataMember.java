/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreationModel.BmContext;
import static com.ditrix.edt.mcp.server.tools.metadata.write.MemberInitialization.MemberChildSpec;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.CreateTarget;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;

/** Writes referenced top objects and owned children at their canonical model addresses. */
final class CreateMetadataMember
{
    private final Session session;

    CreateMetadataMember(Session session)
    {
        this.session = session;
    }

    /** Create and attach a separate file, then register it with its owner in both directions. */
    Supplier<String> createReferencedTopObject(IProject project, String projectName, CreateTarget target, // NOSONAR signature is inherent / public-or-test-contract
        Props props, Map<String, String> synonyms, List<String> localesMissing, boolean localeUnused,
        MdNameNormalizer.Report normReport, String configFqn)
    {
        if (!(target.owner instanceof IBmObject))
        {
            return () -> ToolResult.error("Owner is not a BM object").toJson(); //$NON-NLS-1$
        }
        BmContext bm = CreationModel.resolveBmContext(project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        final long ownerBmId = ((IBmObject)target.owner).bmGetId();
        final String[] childFqn = { null };
        final String[] parentFqn = { null };
        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreateReferencedTopObject", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject owner = (EObject)tx.getObjectById(ownerBmId);
                    if (!(owner instanceof IBmObject))
                    {
                        throw new IllegalStateException("Owner object not found in transaction"); //$NON-NLS-1$
                    }
                    if (CreationFeatures.childByName(owner, target.feature, target.childName) != null)
                    {
                        throw new IllegalStateException("Member already exists: " + target.childName); //$NON-NLS-1$
                    }
                    String ownerFqn = ((IBmObject)owner).bmGetFqn();
                    MetadataOrdering.validateInsertPosition(props.insertPosition,
                        MetadataOrdering.members(owner, target.feature).size());
                    MdObject child = CreationModel.newTopObject(bm.factory, target.elementType, bm.v8Project,
                        target.childName, MemberTypeDefaults.typeProviderFor(target.elementType, bm.version));
                    if (child == null)
                    {
                        throw new IllegalStateException("The EDT factory cannot create a '" //$NON-NLS-1$
                            + target.elementType.getName() + "' object"); //$NON-NLS-1$
                    }
                    CreationFeatures.applyScalarProps(child, props, synonyms);
                    String attached = ReferencedTopObjects.attachFqn(ownerFqn, child.eClass(), target.childName);
                    ReferencedTopObjects.attachAndLink(tx, owner, target.feature, child, attached, bm.factory);
                    MetadataOrdering.positionCreated(owner, target.feature, child, props.insertPosition,
                        bm.autosort.forCollection(target.feature));
                    childFqn[0] = attached;
                    parentFqn[0] = ownerFqn;
                    return null;
                });
            }
            catch (Exception e)
            {
                Log.error("Error creating referenced top object", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create object: " + Session.failure(e)).toJson(); //$NON-NLS-1$
            }
            List<String> exportFqns = CreationModel.dirtyFqns(childFqn[0], configFqn);
            exportFqns.add(parentFqn[0]);
            boolean persisted = BmTransactions.forceExportToDisk(project, exportFqns);
            return session.created(new SuccessInfo(childFqn[0], target.elementType, target.childName, persisted, props,
                synonyms, localesMissing, localeUnused, null, normReport));
        };
    }

    // ---- member creation (mirrors the former add_metadata_attribute, generalized) ---------------

    Supplier<String> createMember(IProject project, String projectName, CreateTarget target, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String normFqn, Props props, Map<String, String> synonyms, List<String> localesMissing,
        boolean localeUnused, MdNameNormalizer.Report normReport)
    {
        // Members are created inside a write transaction. Only TOP objects are re-fetchable by
        // bmId, so we re-fetch the TOP object and re-navigate to the leaf's owner BY NAME inside the
        // transaction - this is what lets a member of a NESTED object (e.g. a tabular-section
        // attribute) be created, not just a direct member of the top object.
        if (!(target.topObject instanceof IBmObject))
        {
            return () -> ToolResult.error("Top object is not a BM object").toJson(); //$NON-NLS-1$
        }
        BmContext bm = CreationModel.resolveBmContext(project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }

        final long topBmId = ((IBmObject)target.topObject).bmGetId();
        final String[] parts = normFqn.split("\\."); //$NON-NLS-1$
        final EStructuralFeature feature = target.feature;
        final EClass elementType = target.elementType;
        final String name = target.childName;
        // The walk starts at the root, but a referenced Table owns its members' file.
        final String[] fileOwnerFqn = { null };
        final String[] createdFqn = { normFqn };
        final IModelObjectFactory factory = bm.factory;
        final Version version = bm.version;

        final String[] templateContentFqn = { null };
        return () -> {
            final EClass createdKind;
            final String binaryNote;
            try (TemplateContentSupport.Context templates = new TemplateContentSupport.Context(project, props.templateFile))
            {
                createdKind = BmTransactions.<EClass>write(bm.bmModel, "CreateMetadataMember", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject owner = resolveMemberOwnerInTx(tx, topBmId, parts, feature, name);
                    MetadataOrdering.validateInsertPosition(props.insertPosition,
                        MetadataOrdering.members(owner, (EReference)feature).size());
                    MemberChildSpec spec =
                        new MemberChildSpec(factory, elementType, owner, version, name, props,
                            synonyms, feature);
                    MdObject child = MemberInitialization.createMemberChild(spec);
                    MetadataOrdering.positionCreated(owner, (EReference)feature, child, props.insertPosition,
                        bm.autosort.forCollection((EReference)feature));
                    MetadataPropertyApplier.applyChanges(child, props.writerChanges, tx, normFqn);
                    fileOwnerFqn[0] = ReferencedTopObjects.fileOwnerFqn(owner);
                    createdFqn[0] = createdMemberAddress(parts[0], child, normFqn);
                    if (child instanceof BasicTemplate)
                    {
                        templateContentFqn[0] = templates.initialize((BasicTemplate)child,
                            props.templateType == null ? TemplateType.SPREADSHEET_DOCUMENT : props.templateType, tx);
                    }
                    return child.eClass();
                });
                templates.commit();
                binaryNote = templates.binaryNote();
            }
            catch (Exception e)
            {
                Refusals.log("Error creating metadata member", e); //$NON-NLS-1$
                return TemplateContentSupport.failureAnswer(e,
                    ToolResult.error("Failed to create member: " + Session.failure(e)).toJson()); //$NON-NLS-1$
            }

            boolean persisted = BmTransactions.forceExportToDisk(project, templateContentFqn[0] == null
                ? List.of(fileOwnerFqn[0]) : List.of(fileOwnerFqn[0], templateContentFqn[0]));
            return session.created(new SuccessInfo(createdFqn[0], createdKind, name, persisted, props, synonyms,
                localesMissing, localeUnused, null, normReport), binaryNote);
        };
    }

    private static String createdMemberAddress(String ownerType, MdObject child, String requested)
    {
        if ("ExternalDataSource".equals(ownerType)) //$NON-NLS-1$
        {
            String canonical = MetadataNodeResolver.resolvableAddressOf(child);
            if (canonical != null)
            {
                return canonical;
            }
        }
        return requested;
    }

    /**
     * Re-fetches the member's TOP object by {@code topBmId} inside the transaction and re-navigates
     * to the leaf's owner BY NAME (per the FQN {@code parts}), then asserts the new member does not
     * already exist on {@code feature}. Returns the resolved owner. Runs inside the write
     * transaction; performs no mutation.
     *
     * @throws RuntimeException if the top object or owner cannot be re-resolved, or the member exists
     */
    private static EObject resolveMemberOwnerInTx(IBmTransaction tx, long topBmId, String[] parts,
        EStructuralFeature feature, String name)
    {
        EObject top = (EObject)tx.getObjectById(topBmId);
        if (top == null)
        {
            throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
        }
        EObject owner = MetadataNodeResolver.resolveOwnerInTx(top, parts);
        if (owner == null)
        {
            throw new RuntimeException("Could not re-navigate to the owner inside the transaction"); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
        }
        if (CreationFeatures.childByName(owner, feature, name) != null)
        {
            throw new RuntimeException("Member already exists: " + name); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
        }
        return owner;
    }
}
