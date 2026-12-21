/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreationModel.BmContext;

import java.util.List;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedProperties;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.google.gson.JsonObject;

/** Resolves a predefined owner and inserts the planned item into its content. */
final class CreatePredefinedItem
{
    private final Session session;

    /** Filled inside the write transaction: the owner's canonical FQN and the created item's kind. */
    private static final class InsertedItem
    {
        private String canonicalOwnerFqn;
        private String createdKind;
    }

    CreatePredefinedItem(Session session)
    {
        this.session = session;
    }

    /**
     * Creates a PREDEFINED item on a {@code Catalog}, {@code ChartOfCharacteristicTypes},
     * {@code ChartOfCalculationTypes} or {@code ChartOfAccounts} owner, addressed by
     * {@code Type.Owner.Predefined.ItemName}. The owner kind is NOT switched on here: every owner
     * flows through the SAME generic path (parse via {@link PredefinedProperties#parseProperties}, mutate
     * via {@link PredefinedWriter#create}), which admits the supported owners in lockstep with
     * {@link PredefinedWriter#unsupportedOwnerTypeError} - the per-owner property vocabulary and its
     * gating live inside {@link PredefinedWriter}, not in this wiring. Unlike a form object, the
     * predefined content is a plain EMF containment on the owner (verified from {@code MdClass.xcore})
     * - there is no separate top object to attach, so the mutation runs on the OWNER (re-fetched by
     * bmId inside the write transaction) and only the owner's canonical FQN is force-exported.
     */
    String createPredefinedItem(String projectName, String normFqn,
        PredefinedWriter.PredefinedRef ref, List<JsonObject> properties, boolean expectedNotExists,
        MdNameNormalizer.Report normReport)
    {
        return Session.prepare(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project(), () ->
            preparePredefinedItem(projectName, normFqn, ref, properties, expectedNotExists, normReport));
    }

    private Supplier<String> preparePredefinedItem(String projectName, String normFqn,
        PredefinedWriter.PredefinedRef ref, List<JsonObject> properties, boolean expectedNotExists,
        MdNameNormalizer.Report normReport)
    {
        // This tool's normalizeYo contract normalizes 'ё'->'е' in the new node's NAME (the trailing
        // FQN segment) - a predefined item's Name is exactly that, so normalize it here too (with
        // normalizeYo=false the report is a no-op and the 'ё' is kept). The stored Name is thus
        // standard-compliant (mdo-ru-name-unallowed-letter), and later read/modify/delete tolerate
        // the original 'ё' spelling via PredefinedWriter's yo-fallback lookup.
        String itemName = normReport.apply("name", ref.itemName); //$NON-NLS-1$
        if (!CreationNames.isValidIdentifier(itemName))
        {
            return () -> ToolResult.error("Invalid name '" + itemName + "'. A name must start with a " //$NON-NLS-1$ //$NON-NLS-2$
                + "letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
        }
        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            return () -> ToolResult.error(ownerTypeErr).toJson();
        }

        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        String propErr = PredefinedProperties.parseProperties(properties, false, props);
        if (propErr != null)
        {
            return () -> propErr;
        }
        // Same normalizeYo policy for the description (free text) and the 'parent' folder reference
        // (a Name the caller supplies, resolved against the already-normalized stored folder Names) -
        // on CREATE only; modify_metadata promises free text stays exactly as supplied.
        if (props.descriptionSet && props.description != null)
        {
            props.description = normReport.apply("description", props.description); //$NON-NLS-1$
        }
        if (props.parentName != null)
        {
            props.parentName = normReport.apply("parent", props.parentName); //$NON-NLS-1$
        }

        return planPredefinedWrite(projectName, normFqn, ref, itemName, props, expectedNotExists, normReport);
    }

    private Supplier<String> planPredefinedWrite(String projectName, String normFqn,
        PredefinedWriter.PredefinedRef ref, String itemName, PredefinedWriter.ItemProps props,
        boolean expectedNotExists, MdNameNormalizer.Report normReport)
    {
        ResolvedProject ctx = session.resolve(projectName, normFqn);
        if (ctx.hasError())
        {
            return () -> ctx.error;
        }
        IProject project = ctx.project;
        Configuration config = ctx.config;

        // Owner resolution uses the yo-fallback (create_metadata itself normalizes 'yo'->'ye' in Names
        // by default), and force-export targets the RESOLVED owner's canonical FQN.
        MetadataNodeResolver.ResolvedNode ownerResolved =
            MetadataNodeResolver.resolveExistingWithYoFallback(config, ref.ownerFqn());
        if (ownerResolved.node == null)
        {
            return () -> ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use get_metadata_objects to list available objects." //$NON-NLS-1$
                + MetadataNodeResolver.yoNotFoundHint(ref.ownerFqn())).toJson();
        }
        MdObject owner = ownerResolved.node.object;
        if (!(owner instanceof IBmObject))
        {
            return () -> ToolResult.error("Owner object is not a BM object").toJson(); //$NON-NLS-1$
        }

        BmContext bm = CreationModel.resolveBmContext(project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        // A ChartOfCharacteristicTypes item's valueType is the one per-item property that needs a
        // resolution context (Configuration + platform Version) PredefinedWriter itself cannot reach:
        // it is built via MetadataTypeBuilder, the SAME platform machinery an attribute's type uses.
        // (extDimensionTypes[].characteristicType is NOT a consumer - the writer resolves it by
        // navigating the live model, not against config.) Keep only the scalar context here;
        // the write re-fetches its Configuration before PredefinedWriter#create uses it.
        props.version = bm.version;
        props.isExtensionProject = ExtensionOriginUtils.isExtensionProject(project);

        final long ownerBmId = ((IBmObject)owner).bmGetId();
        final String createItemName = itemName;
        // The force-export must target the owner's CANONICAL FQN (its own bmGetFqn()), never the
        // caller's spelling (ownerResolved.fqn echoes the input) - a case/spelling variant that
        // still resolves would otherwise export a non-existent FQN and leave the change in memory.
        final InsertedItem inserted = new InsertedItem();

        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreatePredefinedItem", (tx, pm) -> //$NON-NLS-1$
                {
                    return insertPredefinedItem(tx, ownerBmId, config, props, createItemName, expectedNotExists,
                        inserted);
                });
            }
            catch (Exception e)
            {
                Refusals.log("Error creating predefined item", e); //$NON-NLS-1$
                return ToolResult.error(Session.failure(e)).toJson();
            }

            boolean persisted = BmTransactions.forceExportToDisk(project, inserted.canonicalOwnerFqn);
            ToolResult result = ToolResult.success()
                .put(McpKeys.ACTION, VAL_CREATED)
                .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
                .put("kind", inserted.createdKind) //$NON-NLS-1$
                .put("name", itemName) //$NON-NLS-1$
                .put(KEY_PERSISTED, persisted);
            normReport.addTo(result);
            return result.put(McpKeys.MESSAGE, "Created " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)).toJson(); //$NON-NLS-1$
        };
    }

    private static Void insertPredefinedItem(IBmTransaction tx, long ownerBmId, Configuration config,
        PredefinedWriter.ItemProps props, String createItemName, boolean expectedNotExists, InsertedItem inserted)
    {
        EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
        if (txOwner == null)
        {
            throw new IllegalStateException("Owner object not found in transaction"); //$NON-NLS-1$
        }
        inserted.canonicalOwnerFqn = ((IBmObject)txOwner).bmGetFqn();
        props.config = HostKind.current() == HostKind.HEADLESS
            ? (Configuration)tx.getTopObjectByFqn("Configuration") : config; //$NON-NLS-1$
        PredefinedWriter.WriteResult result =
            PredefinedWriter.create(txOwner, createItemName, props, expectedNotExists);
        if (result.isError())
        {
            // A refusal: the message is OUR validation's, so mark it and keep the log quiet.
            throw Refusals.state(result.error);
        }
        inserted.createdKind = result.item.eClass().getName();
        return null;
    }
}
