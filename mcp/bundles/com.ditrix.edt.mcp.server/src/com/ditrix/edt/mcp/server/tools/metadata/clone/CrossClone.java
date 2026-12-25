/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.NAME;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.TARGET_PROJECT_NAME;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonArray;

import org.eclipse.core.resources.IProject;

record CrossClone(IProject source, IProject target, String projectName, String targetName, String fqn, String newName,
    IBmModel sourceModel, IBmModel model, IProjectFileSystemSupport sourceFs, IProjectFileSystemSupport targetFs,
    String sourceNamespace, String targetNamespace, boolean extension, String baseName, String baseNamespace,
    String sourceBaseNamespace)
{
    private CrossState read(IBmTransaction tx)
    {
        Configuration sourceConfig = MetadataCloneDestination.source(tx, sourceNamespace, projectName);
        MetadataCloneDestination destination = MetadataCloneDestination.read(tx,
            new MetadataCloneDestination.Projects(targetName, targetNamespace, extension, baseName, baseNamespace,
                sourceNamespace, sourceBaseNamespace),
            folder -> target.getFolder(new org.eclipse.core.runtime.Path(folder)).exists());
        return new CrossState(sourceConfig, destination, MetadataClonePlan.source(sourceConfig, fqn));
    }

    String run(boolean confirm, String expectedHash, CloneCallEvidence evidence) throws Exception
    {
        MetadataCloneEditors.requireClean(source);
        MetadataCloneEditors.requireClean(target);
        MetadataClonePlan preview;
        try
        {
            preview = BmTransactions.read(model, NAME + ": cross-project preview", (tx, monitor) -> {
                CrossState state = read(tx);
                MetadataCloneDestination destination = state.destination();
                MdObject object = state.object();
                vendorCheck(destination.configuration, object, MetadataCloneDestination.effectiveName(object, newName));
                return MetadataClonePlan.captureInto(destination,
                    new MetadataClonePlan.Origin(source, sourceModel, state.sourceConfig(), object, sourceFs), newName,
                    true);
            });
        }
        catch (RuntimeException e)
        {
            return ClonePreview.previewError(fqn, e);
        }
        String crossWarning = "The clone is written into project '" + targetName + "' only; incoming relations stay "
            + "in '" + projectName + "' (see notCopied). Module text is copied unchanged: code that names objects "
            + "absent in '" + targetName + "' will show errors there.";
        if (!confirm)
        {
            WriteScope.recordNothingQueued();
            return ClonePreview.answer(preview, newName).put("action", "preview").put(TARGET_PROJECT_NAME, targetName)
                .put("contentHash", preview.hash()).put("resources", ClonePreview.sourceResources(preview))
                .put("transferred", List.of()).put("selectedTransfers", List.of()).put("notCopied", preview.incoming)
                .put("codeReferences", ClonePreview.sourceTextReferences(source, preview))
                .put("warning", ClonePreview.withKindWarnings("No name is reserved. " + crossWarning + " The indexed reference "
                    + "scan is best effort; dynamic code references and binary template text may not be "
                    + "discoverable.", preview)).toJson();
        }
        if (!ContentHash.matches(preview.fingerprint, expectedHash))
        {
            return ClonePreview.drift();
        }
        String denied = CloneConsent.confirm(
            new ConsentPreview("Clone metadata object", preview.sourceFqn + " -> " + targetName + ": "
                + (newName == null ? "the source name" : newName), 1, List.of(preview.sourceFqn)));
        if (denied != null) return denied;
        MetadataCloneEditors.requireClean(source);
        MetadataCloneEditors.requireClean(target);
        String applyWarning = ClonePreview.withKindWarnings("Texts are preserved. " + crossWarning + " Do not retry this "
            + "non-idempotent operation after a timeout or partial error; inspect the returned FQN in '" + targetName
            + "' first.", preview);
        CloneWrite write = new CloneWrite();
        return write.run(target, model, evidence, applyWarning, fqn,
            tx -> apply(tx, preview, expectedHash, evidence, applyWarning, write));
    }

    private String apply(IBmTransaction tx, MetadataClonePlan preview, String expectedHash, CloneCallEvidence evidence,
        String applyWarning, CloneWrite write)
    {
        CrossState state = read(tx);
        MetadataCloneDestination destination = state.destination();
        MdObject object = state.object();
        String name = MetadataCloneDestination.effectiveName(object, newName);
        vendorCheck(destination.configuration, object, name);
        MetadataClonePlan current = MetadataClonePlan.captureInto(destination,
            new MetadataClonePlan.Origin(source, sourceModel, state.sourceConfig(), object, sourceFs), newName, false);
        if (!ContentHash.matches(current.fingerprint, expectedHash))
        {
            throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_object without "
                + "confirm again with the same targetProjectName, then use its new contentHash.");
        }
        WriteScope.recordUndeterminable("native copy may write external files before failure",
            List.of(targetName));
        write.started.set(true);
        evidence.plan(object.eClass().getName() + "." + name);
        Configuration config = destination.configuration;
        // The name is passed explicitly: it is the one checked above, so EDT never picks another.
        NativeMetadataClone copier = NativeMetadataClone.create(tx, model, config, object, name,
            attached -> write.actualFqn.set(attached.eClass().getName() + "." + attached.getName()));
        write.rollback.copiers.add(copier);
        MdObject clone = (MdObject)copier.copy(object, config, MetadataClonePlan.collection(config, object));
        if (!(clone instanceof IBmObject) || model.getEngine().getCurrentTransaction() != tx)
        {
            throw new IllegalStateException("EDT native copy did not join this transaction. Inspect project '"
                + targetName + "' with get_metadata_objects before retrying.");
        }
        String created = clone.eClass().getName() + "." + clone.getName();
        write.actualFqn.set(created);
        if (targetFs.getFile(clone).exists())
        {
            throw new IllegalStateException("Clone metadata file already exists for '" + created
                + "' in '" + targetName + "'. Inspect the destination and choose an unused name.");
        }
        CloneValidation.validateClone(object, clone, name, sourceNamespace);
        MetadataOrdering.keepAutosorted(config, MetadataClonePlan.collection(config, object),
            MetadataAutoSort.forAdditions(target));
        Set<String> exports = new LinkedHashSet<>(copier.attachedTopFqns());
        exports.add(created);
        exports.addAll(MetadataClonePlan.collectTopFqns(MetadataClonePlan.graph(clone)));
        exports.add(((IBmObject)config).bmGetFqn());
        write.dirty.set(new ArrayList<>(exports));
        JsonArray resources = CloneResources.resourceManifest(preview, object, clone, sourceFs, targetFs);
        for (String attachedFqn : copier.attachedTopFqns())
        {
            CloneResources.addModelResource(resources, tx.getTopObjectByFqn(attachedFqn), targetFs);
        }
        CloneResources.addModelResource(resources, config, targetFs);
        return ClonePreview.answer(preview, newName).put("action", "cloned").put("fqn", created)
            .put(TARGET_PROJECT_NAME, targetName).put("selectedTransfers", List.of())
            .put("notCopied", preview.incoming)
            .put("cloneModelHash", ContentHash.of(MetadataClonePlan.postconditionFingerprint(clone)))
            .put("configurationFile", targetFs.getFile(config).getProjectRelativePath().toPortableString())
            .put("collection", MetadataClonePlan.collection(config, object).getName())
            .put("resources", resources).put("transferred", List.of()).put("persisted", false)
            .put("warning", applyWarning).toJson();
    }

    /** The source configuration, the destination and the source object, all read in one transaction. */
    private record CrossState(Configuration sourceConfig, MetadataCloneDestination destination, MdObject object)
    {
    }

    private static void vendorCheck(Configuration destination, MdObject source, String name)
    {
        String refusal = VendorSupportGuard.refusalFor(destination, MetadataScope.ofConfiguration(destination),
            "Configuration", source.eClass().getName() + "." + name, "modified to create a clone");
        if (refusal != null)
        {
            throw new IllegalArgumentException(refusal);
        }
    }

}
