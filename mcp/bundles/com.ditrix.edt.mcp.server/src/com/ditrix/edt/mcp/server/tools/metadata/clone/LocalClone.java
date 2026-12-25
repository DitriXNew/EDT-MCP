/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.NAME;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;

record LocalClone(IProject project, String projectName, String fqn, String newName, List<JsonObject> transfer,
    IBmModel model, IProjectFileSystemSupport fs, ITopObjectFqnGenerator generator, boolean extensionProject,
    String baseNamespace, String baseName)
{
    String run(boolean confirm, String expectedHash, CloneCallEvidence evidence) throws Exception
    {
        MetadataClonePlan preview;
        try
        {
            preview = BmTransactions.read(model, NAME + ": preview", (tx, monitor) -> {
                Configuration config = (Configuration)tx.getTopObjectByFqn(ConfigurationRoot.FQN);
                MdObject source = MetadataClonePlan.source(config, fqn);
                Configuration base = CloneProjects.baseOf(tx, extensionProject, baseNamespace, baseName, projectName);
                checkDestination(config, source, newName, projectName, base, baseName);
                return MetadataClonePlan.capture(new MetadataClonePlan.Origin(project, model, config, source, fs),
                    newName, transfer, true, extensionProject, base, baseName);
            });
        }
        catch (RuntimeException e)
        {
            return ClonePreview.previewError(fqn, e);
        }
        if (!confirm)
        {
            WriteScope.recordNothingQueued();
            return ClonePreview.answer(preview, newName).put("action", "preview").put("contentHash", preview.hash())
                .put("resources", ClonePreview.sourceResources(preview)).put("transferred", List.of())
                .put("selectedTransfers", transfer).put("notCopied", ClonePreview.notCopied(preview.incoming, transfer))
                .put("codeReferences", ClonePreview.sourceTextReferences(project, preview))
                .put("warning", ClonePreview.withKindWarnings("No name is reserved. Code, queries and DCS text stay unchanged; "
                    + "role defaults may grant rights. The indexed reference scan is best effort; dynamic code "
                    + "references and binary template text may not be discoverable.", preview)).toJson();
        }
        if (!ContentHash.matches(preview.fingerprint, expectedHash))
        {
            return ClonePreview.drift();
        }
        String denied = CloneConsent.confirm(
            new ConsentPreview("Clone metadata object", preview.sourceFqn + " -> "
                + (newName == null ? "EDT automatic name" : newName), 1 + transfer.size(),
                List.of(preview.sourceFqn)));
        if (denied != null) return denied;
        MetadataCloneEditors.requireClean(project);
        String applyWarning = ClonePreview.withKindWarnings("Texts are preserved. Do not retry this non-idempotent "
            + "operation after a timeout or partial error; inspect the returned FQN first. Predefined "
            + "item ids follow EDT native paste semantics.", preview);
        CloneWrite write = new CloneWrite();
        return write.run(project, model, evidence, applyWarning, null,
            tx -> apply(tx, preview, expectedHash, evidence, applyWarning, write));
    }

    private String apply(IBmTransaction tx, MetadataClonePlan preview, String expectedHash, CloneCallEvidence evidence,
        String applyWarning, CloneWrite write)
    {
        Configuration config = (Configuration)tx.getTopObjectByFqn(ConfigurationRoot.FQN);
        MdObject source = MetadataClonePlan.source(config, fqn);
        Configuration base = CloneProjects.baseOf(tx, extensionProject, baseNamespace, baseName, projectName);
        checkDestination(config, source, newName, projectName, base, baseName);
        MetadataClonePlan current = MetadataClonePlan.capture(
            new MetadataClonePlan.Origin(project, model, config, source, fs), newName, transfer, false,
            extensionProject, base, baseName);
        if (!ContentHash.matches(current.fingerprint, expectedHash))
        {
            throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_object without "
                + "confirm again, then use its new contentHash and the same transfer selection.");
        }
        WriteScope.recordUndeterminable("native copy may write external files before failure", List.of(projectName));
        write.started.set(true);
        // The name EDT would generate is computed by the same algorithm and passed explicitly: every check
        // above ran on it, so the copier cannot pick another one.
        String name = MetadataClonePlan.effectiveName(config, source, newName);
        evidence.plan(source.eClass().getName() + "." + name);
        NativeMetadataClone copier = NativeMetadataClone.create(tx, model, config, source, name,
            attached -> write.actualFqn.set(attached.eClass().getName() + "." + attached.getName()));
        write.rollback.copiers.add(copier);
        MdObject clone = (MdObject)copier.copy(source, config, MetadataClonePlan.collection(config, source));
        if (!(clone instanceof IBmObject) || model.getEngine().getCurrentTransaction() != tx)
        {
            throw new IllegalStateException("EDT native copy did not join this transaction. Inspect the project "
                + "with get_metadata_objects before retrying.");
        }
        String created = clone.eClass().getName() + "." + clone.getName();
        write.actualFqn.set(created);
        if (fs.getFile(clone).exists())
        {
            throw new IllegalStateException("Clone metadata file already exists for '" + created
                + "'. Inspect the destination and choose an unused name.");
        }
        CloneValidation.validateClone(source, clone, name);
        MetadataOrdering.keepAutosorted(config, MetadataClonePlan.collection(config, source),
            MetadataAutoSort.forAdditions(project));
        Set<String> exports = new LinkedHashSet<>(copier.attachedTopFqns());
        exports.add(created);
        exports.addAll(MetadataClonePlan.collectTopFqns(MetadataClonePlan.graph(clone)));
        exports.addAll(MetadataClonePlan.transfer(config, source, clone, transfer, generator));
        exports.add(((IBmObject)config).bmGetFqn());
        write.dirty.set(new ArrayList<>(exports));
        JsonArray resources = CloneResources.resourceManifest(preview, source, clone, fs);
        for (String attachedFqn : copier.attachedTopFqns())
        {
            CloneResources.addModelResource(resources, tx.getTopObjectByFqn(attachedFqn), fs);
        }
        CloneResources.addModelResource(resources, config, fs);
        CloneResources.addTransfers(resources, config, transfer, fs, created);
        return ClonePreview.answer(preview, newName).put("action", "cloned").put("fqn", created)
            .put("selectedTransfers", transfer)
            .put("notCopied", ClonePreview.notCopied(preview.incoming, transfer))
            .put("cloneModelHash", ContentHash.of(MetadataClonePlan.postconditionFingerprint(clone)))
            .put("configurationFile", fs.getFile(config).getProjectRelativePath().toPortableString())
            .put("collection", MetadataClonePlan.collection(config, source).getName())
            .put("resources", resources).put("transferred", transfer).put("persisted", false)
            .put("warning", applyWarning).toJson();
    }

    private static void checkDestination(Configuration config, MdObject source, String newName, String projectName,
        Configuration base, String baseName)
    {
        String target = source.eClass().getName() + "." + MetadataClonePlan.effectiveName(config, source, newName);
        String refusal = VendorSupportGuard.refusalFor(config, MetadataScope.ofConfiguration(config),
            ConfigurationRoot.FQN, target, "modified to create a clone");
        if (refusal != null)
        {
            throw new IllegalArgumentException(refusal);
        }
        MetadataClonePlan.checkName(config, source, newName, projectName, base, baseName);
    }

}
