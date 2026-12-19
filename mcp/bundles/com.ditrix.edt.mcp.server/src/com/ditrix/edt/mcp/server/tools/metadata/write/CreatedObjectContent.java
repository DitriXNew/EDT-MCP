/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateTopObject.TopLevelRequest;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreationModel.BmContext;

import java.util.List;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com.ditrix.edt.mcp.server.utils.FormContentWriter;
import com.ditrix.edt.mcp.server.utils.FormObjectWriter;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.RoleRightsWriter;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

/** Initializes external content and tracks its export addresses in the creation transaction. */
final class CreatedObjectContent
{
    private final IModelObjectFactory formFactory;
    private final ITopObjectFqnGenerator fqnGenerator;
    private final boolean russianAutoNames;
    private String formContentFqn;
    private String rightsFqn;
    private String xdtoContentFqn;
    private String templateContentFqn;

    /** The form factory, the top-object FQN generator and the script variant the content is built with. */
    CreatedObjectContent(IModelObjectFactory formFactory, ITopObjectFqnGenerator fqnGenerator, boolean russianAutoNames)
    {
        this.formFactory = formFactory;
        this.fqnGenerator = fqnGenerator;
        this.russianAutoNames = russianAutoNames;
    }

    void initialize(IBmTransaction tx, MdObject newObject, TopLevelRequest req, BmContext bm,
        TemplateContentSupport.Context templates)
    {
        // A CommonForm is a BasicForm: without its content Form (the file Form.form) the
        // form is a descriptor only - the content object is never a BM top object, so every
        // later member create fails with "bmGetFqn may be called on attached BM objects
        // only" and the editor renders it empty. Seeded HERE, in the creating transaction,
        // for the same reason the XDTOPackage content is (below): a later, separate
        // transaction does not durably serialize a freshly materialized external property.
        // Same order as the owned-form path: attach the content, then fillDefaultReferences,
        // then re-assert the command bar's id sentinel it resets (issue #189).
        if (newObject instanceof BasicForm)
        {
            formContentFqn = FormObjectWriter.createCommonFormContent(tx,
                (BasicForm)newObject, formFactory, fqnGenerator, bm.version, russianAutoNames);
        }
        bm.factory.fillDefaultReferences(newObject);
        // A subsystem's properties beyond synonym / comment, by modify_metadata's own writer,
        // after the factory defaults they replace (issue #930); empty for every other kind.
        MetadataPropertyApplier.applyChanges(newObject, req.props.writerChanges, tx, req.normFqn);
        if (newObject instanceof BasicTemplate)
        {
            templateContentFqn = templates.initialize((BasicTemplate)newObject,
                req.props.templateType == null ? TemplateType.SPREADSHEET_DOCUMENT : req.props.templateType, tx);
        }
        if (formContentFqn != null)
        {
            FormContentWriter.enforceContentFormCommandBarId((BasicForm)newObject);
        }
        // A role without its rights model is not merely incomplete: the configurator then
        // refuses to load the WHOLE configuration, and re-saving the role in EDT does not
        // bring the file back. Attached in the CREATING transaction, like the content below.
        if (newObject instanceof Role)
        {
            rightsFqn =
                RoleRightsWriter.attachRoleDescription(tx, (Role)newObject, fqnGenerator);
        }
        // An XDTOPackage's content (Package.xdto) is a lazy @ExternalProperty; a live-stand
        // finding showed the platform does NOT durably serialize it when it is first
        // materialized in a LATER, separate transaction (the first member-edit call) - each
        // subsequent edit re-materialized an empty content, discarding the previous one.
        // Materializing it HERE instead, in the SAME transaction that creates and attaches the
        // owning XDTOPackage, makes Package.xdto exist from creation, so every later member
        // edit hits the proven-working EXISTING-content path. Best-effort: a resolution
        // failure here is NOT fatal to the top-object create itself (the content still
        // materializes lazily on the first member edit, same as before this change) - it is
        // just not force-exported in THIS commit.
        if (newObject instanceof XDTOPackage && fqnGenerator != null)
        {
            XdtoWriter.ContentResolution resolved =
                XdtoWriter.resolvePackageContent((XDTOPackage)newObject, tx, fqnGenerator);
            if (resolved.error == null)
            {
                xdtoContentFqn = resolved.contentFqn;
            }
        }
    }

    List<String> exportFqns(TopLevelRequest req, String configFqn)
    {
        List<String> exportFqns = CreationModel.dirtyFqns(req.normFqn, configFqn);
        addDistinct(exportFqns, formContentFqn);
        addDistinct(exportFqns, rightsFqn);
        addDistinct(exportFqns, xdtoContentFqn);
        if (templateContentFqn != null)
        {
            exportFqns.add(templateContentFqn);
        }
        for (MetadataPropertyApplier.PreparedChange change : req.props.writerChanges)
        {
            addDistinct(exportFqns, change.exportFqn());
        }
        return exportFqns;
    }

    private static void addDistinct(List<String> exportFqns, String fqn)
    {
        if (fqn != null && !exportFqns.contains(fqn))
        {
            exportFqns.add(fqn);
        }
    }
}
