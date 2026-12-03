/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.MetadataRegistration;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.copy.IModelObjectCopySupport;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.WorkspaceModelWrite;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDiskVerifier;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.SecureXml;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Previewed, native EDT cloning of one configuration top object. */
public class CloneMetadataObjectTool extends AbstractMetadataWriteTool
{
    public static final String NAME = "clone_metadata_object";

    /** The optional destination project of a cross-project clone (issue #933 PR-3). */
    static final String TARGET_PROJECT_NAME = "targetProjectName";

    /**
     * The closing run of sentence punctuation. The lookbehind lets a match start only where a run
     * begins, so a long run that does not end the text is not retried from each of its characters.
     */
    private static final java.util.regex.Pattern TRAILING_PUNCTUATION =
        java.util.regex.Pattern.compile("(?<![.!?])[.!?]+$"); //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Clone one metadata object with EDT's native paste semantics. Call once without confirm to preview, "
            + "then repeat the same newName and transfer selection with confirm=true and expectedHash. "
            + "Code text stays unchanged; incoming relations transfer only when selected. "
            + "Full parameters and examples: call get_tool_guide('clone_metadata_object').";
    }

    @Override
    public String getInputSchema()
    {
        JsonObject schema = JsonParser.parseString(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Configuration or extension project of the source (an extension's own "
                + "objects only); the clone stays here unless targetProjectName is set", true)
            .stringProperty(TARGET_PROJECT_NAME, "Another configuration or extension project to clone into; omit to "
                + "clone inside projectName. No transfer; references missing there are refused")
            .stringProperty("fqn", "Top Catalog, Document, Report, DataProcessor, Constant, Enum, InformationRegister, "
                + "ScheduledJob, non-global CommonModule, Role, CommonForm, ExchangePlan, CommonTemplate, "
                + "CommonCommand, FunctionalOption or CommonPicture FQN. "
                + "Only the TYPE token may be Russian/English; "
                + "Name is a programmatic identifier, not a synonym", true)
            .stringProperty("newName", "Unused 1C identifier; omit for EDT's automatic free name")
            .booleanProperty("confirm", "Default false: preview only. True requires expectedHash from the same preview scope")
            .stringProperty("expectedHash", "contentHash from preview; required with confirm=true")
            .objectArrayProperty("transfer", "Default []: keep incoming relations unchanged. Select {kind:'subsystem'|"
                + "'roleRights', owner:'Subsystem.X'|'Role.Y'} and preview that selection before confirming")
            .build()).getAsJsonObject();
        JsonObject item = JsonParser.parseString(JsonSchemaBuilder.object()
            .enumProperty("kind", "Relation to replicate", true, "subsystem", "roleRights")
            .stringProperty("owner", "Owner FQN from incomingRelations with transferSupport=supported", true)
            .build()).getAsJsonObject();
        item.addProperty("additionalProperties", false);
        schema.getAsJsonObject("properties").getAsJsonObject("transfer").add("items", item);
        return GsonProvider.toJson(schema);
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true)
            .enumProperty("action", "Preview or applied native clone", "preview", "cloned")
            .stringProperty("sourceFqn", "Canonical source FQN")
            .stringProperty("fqn", "Actual created FQN, present after cloning")
            .stringProperty(TARGET_PROJECT_NAME, "Destination project of a cross-project clone")
            .stringArrayProperty("missingReferences", "On a cross-project refusal: referenced objects the destination "
                + "lacks")
            .stringProperty("contentHash", "Preview token covering source, disk, destination names and selected owners")
            .stringProperty("namePolicy", "callerSupplied or edtAutomatic")
            .objectArrayProperty("incomingRelations", "Incoming references grouped by kind; each has owner and transferSupport")
            .booleanProperty("referenceScanComplete", "Whether the indexed incoming reference scan was complete")
            .booleanProperty("supported", "Whether this source passed clone validation")
            .objectArrayProperty("resources", "Source file inventory, or destination files with expected hashes after cloning")
            .objectArrayProperty("codeReferences", "Literal source-name occurrences in copied text files: file and 1-based line")
            .objectArrayProperty("transferred", "Explicit relation selections applied")
            .objectArrayProperty("selectedTransfers", "Explicit selections included in this preview scope")
            .objectArrayProperty("notCopied", "Incoming relations left on the source")
            .integerProperty("modelObjects", "Number of owned model nodes inventoried")
            .stringProperty("codeReferencePolicy", "preserveText; no semantic BSL/query rewriting")
            .stringProperty("incomingReferencePolicy", "explicitSelection")
            .stringProperty("roleMembershipPolicy", "platformDefaultsExceptSelectedRows")
            .stringProperty("subsystemMembershipPolicy", "selectedOnly")
            .booleanProperty("persisted", "True only after export drain and resource verification")
            .stringProperty("warning", "Runtime acceptance limits and partial-result recovery advice")
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .build();
    }

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn");
        if (required != null)
        {
            return required;
        }
        String error = MetadataClonePlan.requestError(JsonUtils.extractStringArgument(params, "fqn"),
            JsonUtils.extractStringArgument(params, "newName"),
            JsonUtils.extractBooleanArgument(params, "confirm", false),
            JsonUtils.extractStringArgument(params, "expectedHash"), params.get("transfer"));
        if (error == null)
        {
            error = targetRequestError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
                params.containsKey(TARGET_PROJECT_NAME), JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME),
                JsonUtils.extractObjectArray(params, "transfer"));
        }
        return error == null ? null : ToolResult.error(error).toJson();
    }

    /** The cross-project clone writes only the destination, so no source-project relation can be transferred. */
    static String targetRequestError(String projectName, boolean present, String target, List<JsonObject> transfer)
    {
        if (present && (target == null || target.isBlank()))
        {
            return "targetProjectName is blank. Pass the destination project from list_projects, or omit it to clone "
                + "inside projectName.";
        }
        if (crossProject(projectName, target) && !transfer.isEmpty())
        {
            return "transfer is not supported with targetProjectName '" + target + "': the selected owners belong to "
                + "project '" + projectName + "', and a cross-project clone writes only the destination. Omit "
                + "transfer, then add the clone to the destination's subsystems and roles with modify_metadata.";
        }
        return null;
    }

    /** Whether the call names a destination other than the source project; the same name is today's clone. */
    static boolean crossProject(String projectName, String target)
    {
        return target != null && !target.isBlank() && !target.equals(projectName);
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        return exportGateError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME));
    }

    /**
     * The shared pre-flight of a clone: both projects exist, the destination is not rebuilding and both exports
     * are drained. Used by {@code clone_metadata_set} too.
     *
     * @param target the destination project, {@code null} or the source name for a clone in one project
     * @return the refusal text, {@code null} when the projects are ready
     */
    static String exportGateError(String projectName, String target)
    {
        com.ditrix.edt.mcp.server.utils.ProjectContext project =
            com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        if (!project.exists())
        {
            return com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(projectName);
        }
        if (crossProject(projectName, target))
        {
            com.ditrix.edt.mcp.server.utils.ProjectContext destination =
                com.ditrix.edt.mcp.server.utils.ProjectContext.of(target);
            if (!destination.exists())
            {
                return com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(target);
            }
            // The shared write gate asks about projectName only; the destination is the project written.
            String gate = com.ditrix.edt.mcp.server.utils.ProjectStateChecker.modelBuildingErrorOrNull(target);
            if (gate != null)
            {
                return gate;
            }
            if (BuildUtils.waitForDiskExport(destination.project(), 10_000L) != BuildUtils.DiskExportState.DRAINED)
            {
                return "Destination export is not confirmed for project '" + target
                    + "'. Wait for list_projects to report it ready, then preview again.";
            }
        }
        return BuildUtils.waitForDiskExport(project.project(), 10_000L) == BuildUtils.DiskExportState.DRAINED
            ? null : "Source export is not confirmed for project '" + projectName
                + "'. Save the source, wait for list_projects to report ready, then preview again.";
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params) throws Exception
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = MetadataTypeUtils.normalizeFqn(JsonUtils.extractStringArgument(params, "fqn"));
        String newName = JsonUtils.extractStringArgument(params, "newName");
        boolean confirm = JsonUtils.extractBooleanArgument(params, "confirm", false);
        String expectedHash = JsonUtils.extractStringArgument(params, "expectedHash");
        List<JsonObject> transfer = JsonUtils.extractObjectArray(params, "transfer");
        ProjectContext ctx = resolveProjectAndScope(projectName);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        if (Activator.getDefault().getV8ProjectManager() == null)
        {
            return ToolResult.error("EDT's project manager is unavailable. Wait for the project to load "
                + "or restart EDT, then preview again.").toJson();
        }
        if (ctx.scope.isExternalObjects())
        {
            return ToolResult.error("Project '" + projectName + "' is an external-objects project. "
                + "Use list_projects and select a configuration or extension project; external-objects projects "
                + "are unsupported by clone_metadata_object.").toJson();
        }
        String target = JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME);
        if (crossProject(projectName, target))
        {
            return executeIntoProject(ctx, target, fqn, newName, confirm, expectedHash);
        }
        // EDT's configuration copier asks the same question to keep extension properties of the copy.
        boolean extensionProject =
            Activator.getDefault().getV8ProjectManager().getProject(ctx.project) instanceof IExtensionProject;
        BmModelResolver.Resolution resolution = BmModelResolver.resolve(ctx.project);
        if (!resolution.isAvailable())
        {
            return ToolResult.error(resolution.actionableError(NAME, "Nothing was written.")).toJson();
        }
        IModelObjectCopySupport service = ServiceAccess.get(IModelObjectCopySupport.class);
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        ITopObjectFqnGenerator generator = ServiceAccess.get(ITopObjectFqnGenerator.class);
        if (service == null || provider == null || generator == null)
        {
            return ToolResult.error("EDT native metadata-copy/filesystem services are unavailable. "
                + "Wait for the configuration project to load or restart EDT, then preview again.").toJson();
        }
        IBmModel model = resolution.getModel();
        IProjectFileSystemSupport fs = provider.getProjectFileSystemSupport(ctx.project);
        if (fs == null)
        {
            return ToolResult.error("Project filesystem is unavailable for '" + projectName
                + "'. Refresh/reopen the configuration and preview again.").toJson();
        }
        MetadataCloneEditors.requireClean(ctx.project);
        // An extension's base configuration is read in the same transaction, by its namespace, like a
        // cross-project clone does: a name taken there is a clash too.
        IProject baseHandle = extensionProject
            ? ((IExtensionProject)Activator.getDefault().getV8ProjectManager().getProject(ctx.project))
                .getParentProject() : null;
        BmModelResolver.Resolution baseResolution = baseHandle == null ? null : BmModelResolver.resolve(baseHandle);
        String baseNamespace = baseResolution != null && baseResolution.isAvailable()
            ? baseResolution.getModel().getEngine().getId() : null;
        String baseName = baseHandle == null ? null : baseHandle.getName();
        MetadataClonePlan preview;
        try
        {
            preview = BmTransactions.read(model, NAME + ": preview", (tx, monitor) -> {
                Configuration config = (Configuration)tx.getTopObjectByFqn("Configuration");
                MdObject source = MetadataClonePlan.source(config, fqn);
                Configuration base = baseOf(tx, extensionProject, baseNamespace, baseName, projectName);
                checkDestination(config, source, newName, projectName, base, baseName);
                return MetadataClonePlan.capture(ctx.project, model, config, source, newName, transfer, fs, true,
                    extensionProject, base, baseName);
            });
        }
        catch (RuntimeException e)
        {
            return previewError(fqn, e);
        }
        if (!confirm)
        {
            WriteScope.recordNothingQueued();
            return answer(preview, newName).put("action", "preview").put("contentHash", preview.hash())
                .put("resources", sourceResources(preview)).put("transferred", List.of())
                .put("selectedTransfers", transfer).put("notCopied", notCopied(preview.incoming, transfer))
                .put("codeReferences", sourceTextReferences(ctx.project, preview))
                .put("warning", withKindWarnings("No name is reserved. Code, queries and DCS text stay unchanged; "
                    + "role defaults may grant rights. The indexed reference scan is best effort; dynamic code "
                    + "references and binary template text may not be discoverable.", preview)).toJson();
        }
        if (!ContentHash.matches(preview.fingerprint, expectedHash))
        {
            return drift();
        }
        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME,
            new ConsentPreview("Clone metadata object", preview.sourceFqn + " -> "
                + (newName == null ? "EDT automatic name" : newName), 1 + transfer.size(),
                List.of(preview.sourceFqn)));
        if (decision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        MetadataCloneEditors.requireClean(ctx.project);
        AtomicReference<String> actualFqn = new AtomicReference<>();
        AtomicReference<List<String>> dirty = new AtomicReference<>(List.of());
        AtomicReference<String> result = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
        // A partial result still describes a clone that may exist, so it keeps the same warning.
        String applyWarning = withKindWarnings("Texts are preserved. Do not retry this non-idempotent "
            + "operation after a timeout or partial error; inspect the returned FQN first. Predefined "
            + "item ids follow EDT native paste semantics.", preview);
        try
        {
            result.set(WorkspaceModelWrite.run(ctx.project.getWorkspace(), model, NAME,
                () -> BmTransactions.writeInGlobalContext(model, NAME, (tx, progress) -> {
                Configuration config = (Configuration)tx.getTopObjectByFqn("Configuration");
                MdObject source = MetadataClonePlan.source(config, fqn);
                Configuration base = baseOf(tx, extensionProject, baseNamespace, baseName, projectName);
                checkDestination(config, source, newName, projectName, base, baseName);
                MetadataClonePlan current = MetadataClonePlan.capture(ctx.project, model, config, source,
                    newName, transfer, fs, false, extensionProject, base, baseName);
                if (!ContentHash.matches(current.fingerprint, expectedHash))
                {
                    throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_object without "
                        + "confirm again, then use its new contentHash and the same transfer selection.");
                }
                WriteScope.recordUndeterminable("native copy may write external files before failure", List.of(projectName));
                started.set(true);
                // The name EDT would generate is computed by the same algorithm and passed explicitly: every check
                // above ran on it, so the copier cannot pick another one.
                String name = MetadataClonePlan.effectiveName(config, source, newName);
                NativeMetadataClone copier = NativeMetadataClone.create(tx, model, config, source, name,
                    attached -> actualFqn.set(attached.eClass().getName() + "." + attached.getName()));
                MdObject clone = (MdObject)copier.copy(source, config, MetadataClonePlan.collection(config, source));
                if (!(clone instanceof IBmObject) || model.getEngine().getCurrentTransaction() != tx)
                {
                    throw new IllegalStateException("EDT native copy did not join this transaction. Inspect the project "
                        + "with get_metadata_objects before retrying.");
                }
                String created = clone.eClass().getName() + "." + clone.getName();
                actualFqn.set(created);
                if (fs.getFile(clone).exists())
                {
                    throw new IllegalStateException("Clone metadata file already exists for '" + created
                        + "'. Inspect the destination and choose an unused name.");
                }
                validateClone(source, clone, name);
                Set<String> exports = new LinkedHashSet<>(copier.attachedTopFqns());
                exports.add(created);
                exports.addAll(MetadataClonePlan.collectTopFqns(MetadataClonePlan.graph(clone)));
                exports.addAll(MetadataClonePlan.transfer(config, source, clone, transfer, generator));
                exports.add(((IBmObject)config).bmGetFqn());
                dirty.set(new ArrayList<>(exports));
                JsonArray resources = resourceManifest(preview, source, clone, fs);
                for (String attachedFqn : copier.attachedTopFqns())
                {
                    addModelResource(resources, tx.getTopObjectByFqn(attachedFqn), fs);
                }
                addModelResource(resources, config, fs);
                for (JsonObject selected : transfer)
                {
                    MdObject owner = com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.resolveAddress(
                        MetadataScope.ofConfiguration(config), MetadataTypeUtils.normalizeFqn(
                            selected.get("owner").getAsString()), false);
                    for (EObject object : MetadataClonePlan.graph(owner).values())
                    {
                        if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
                        {
                            JsonObject resource = addModelResource(resources, object, fs);
                            if ("roleRights".equals(selected.get("kind").getAsString())
                                && object instanceof com._1c.g5.v8.dt.rights.model.RoleDescription)
                            {
                                resource.addProperty("rlsObject", created);
                            }
                        }
                    }
                }
                return answer(preview, newName).put("action", "cloned").put("fqn", created)
                    .put("selectedTransfers", transfer)
                    .put("notCopied", notCopied(preview.incoming, transfer))
                    .put("cloneModelHash", ContentHash.of(MetadataClonePlan.modelFingerprint(clone)))
                    .put("configurationFile", fs.getFile(config).getProjectRelativePath().toPortableString())
                    .put("collection", MetadataClonePlan.collection(config, source).getName())
                    .put("resources", resources).put("transferred", transfer).put("persisted", false)
                    .put("warning", applyWarning).toJson();
            })));
            WriteScope.recordWrite(ctx.project);
            if (!BmTransactions.forceExportToDisk(ctx.project, dirty.get()))
            {
                return committedFailure(result.get(),
                    partial(actualFqn.get(), "EDT did not accept all export requests", applyWarning));
            }
            return result.get();
        }
        catch (Exception e)
        {
            return committedFailure(result.get(), started.get()
                ? partial(actualFqn.get(), unwrapCauseMessage(e), applyWarning)
                : ToolResult.error(unwrapCauseMessage(e)).toJson());
        }
    }

    /**
     * The base configuration of an extension project, read in {@code tx}; {@code null} outside an extension. A clone
     * of any kind inside an extension needs it: the extension inherits the base's objects, so the clone's name is
     * checked against them like a clone written into the extension from another project.
     */
    static Configuration baseOf(IBmTransaction tx, boolean extensionProject, String baseNamespace,
        String baseName, String projectName)
    {
        if (!extensionProject)
        {
            return null;
        }
        if (baseNamespace == null)
        {
            throw new MetadataClonePlan.Refusal("Extension '" + projectName + "' has no loaded base configuration "
                + "project, so the clone's name cannot be checked against the objects the extension inherits from "
                + "it. Import or open the base project, wait for list_projects to report it ready, then preview "
                + "again.");
        }
        return MetadataCloneDestination.source(tx, baseNamespace, baseName);
    }

    private static void checkDestination(Configuration config, MdObject source, String newName, String projectName,
        Configuration base, String baseName)
    {
        String target = source.eClass().getName() + "." + MetadataClonePlan.effectiveName(config, source, newName);
        String refusal = VendorSupportGuard.refusalFor(config, MetadataScope.ofConfiguration(config),
            "Configuration", target, "modified to create a clone");
        if (refusal != null)
        {
            throw new IllegalArgumentException(refusal);
        }
        MetadataClonePlan.checkName(config, source, newName, projectName, base, baseName);
    }

    /**
     * Issue #933 PR-3: a clone into another project. EDT's own cross-project paste runs the DESTINATION's copier in one
     * destination task; a BM transaction reads every active namespace by URI, so this preview and this write each read
     * the source, the destination and an extension destination's base configuration in ONE transaction of the
     * destination model - no second transaction is opened on this thread. Incoming relations stay in the source.
     */
    private String executeIntoProject(ProjectContext source, String targetName, String fqn, String newName,
        boolean confirm, String expectedHash) throws Exception
    {
        String projectName = source.project.getName();
        String reload = com.ditrix.edt.mcp.server.utils.ProjectStateChecker.checkoutReloadErrorOrNull(targetName);
        if (reload != null)
        {
            return ToolResult.error(reload).toJson();
        }
        ProjectContext target = resolveProjectAndScope(targetName);
        if (target.hasError())
        {
            return target.error;
        }
        if (target.scope.isExternalObjects())
        {
            return ToolResult.error("Project '" + targetName + "' is an external-objects project. Use list_projects "
                + "and pass a configuration or extension project as targetProjectName; external-objects projects are "
                + "unsupported by clone_metadata_object.").toJson();
        }
        com._1c.g5.v8.dt.core.platform.IV8Project destinationProject =
            Activator.getDefault().getV8ProjectManager().getProject(target.project);
        boolean extension = destinationProject instanceof IExtensionProject;
        IProject baseProject = extension ? ((IExtensionProject)destinationProject).getParentProject() : null;
        if (extension && baseProject == null)
        {
            return ToolResult.error("Extension '" + targetName + "' has no loaded base configuration project. Import "
                + "or open its base project, wait for list_projects to report it ready, then preview again.").toJson();
        }
        BmModelResolver.Resolution sourceResolution = BmModelResolver.resolve(source.project);
        BmModelResolver.Resolution targetResolution = BmModelResolver.resolve(target.project);
        BmModelResolver.Resolution baseResolution = extension ? BmModelResolver.resolve(baseProject) : null;
        for (BmModelResolver.Resolution resolution : java.util.Arrays.asList(sourceResolution, targetResolution,
            baseResolution))
        {
            if (resolution != null && !resolution.isAvailable())
            {
                return ToolResult.error(resolution.actionableError(NAME, "Nothing was written.")).toJson();
            }
        }
        IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        if (ServiceAccess.get(IModelObjectCopySupport.class) == null || provider == null
            || ServiceAccess.get(ITopObjectFqnGenerator.class) == null)
        {
            return ToolResult.error("EDT native metadata-copy/filesystem services are unavailable. "
                + "Wait for the projects to load or restart EDT, then preview again.").toJson();
        }
        IProjectFileSystemSupport sourceFs = provider.getProjectFileSystemSupport(source.project);
        IProjectFileSystemSupport targetFs = provider.getProjectFileSystemSupport(target.project);
        if (sourceFs == null || targetFs == null)
        {
            return ToolResult.error("Project filesystem is unavailable for '" + (sourceFs == null ? projectName
                : targetName) + "'. Refresh/reopen the project and preview again.").toJson();
        }
        IBmModel sourceModel = sourceResolution.getModel();
        IBmModel model = targetResolution.getModel();
        String sourceNamespace = sourceModel.getEngine().getId();
        String targetNamespace = model.getEngine().getId();
        String baseNamespace = baseResolution == null ? null : baseResolution.getModel().getEngine().getId();
        String baseName = baseProject == null ? null : baseProject.getName();
        com._1c.g5.v8.dt.core.platform.IV8Project sourceProject =
            Activator.getDefault().getV8ProjectManager().getProject(source.project);
        String sourceBaseNamespace = sourceBaseNamespace(sourceProject instanceof IExtensionProject
            ? ((IExtensionProject)sourceProject).getParentProject() : null, target.project, targetNamespace,
            baseProject, baseNamespace);
        IProject destinationHandle = target.project;
        CrossRead read = tx -> {
            Configuration sourceConfig = MetadataCloneDestination.source(tx, sourceNamespace, projectName);
            MetadataCloneDestination destination = MetadataCloneDestination.read(tx, targetName, targetNamespace,
                extension, baseName, baseNamespace, sourceNamespace, sourceBaseNamespace,
                folder -> destinationHandle.getFolder(new org.eclipse.core.runtime.Path(folder)).exists());
            return new CrossState(sourceConfig, destination, MetadataClonePlan.source(sourceConfig, fqn));
        };
        MetadataCloneEditors.requireClean(source.project);
        MetadataCloneEditors.requireClean(target.project);
        MetadataClonePlan preview;
        try
        {
            preview = BmTransactions.read(model, NAME + ": cross-project preview", (tx, monitor) -> {
                CrossState state = read.apply(tx);
                MetadataCloneDestination destination = state.destination();
                MdObject object = state.object();
                vendorCheck(destination.configuration, object, MetadataCloneDestination.effectiveName(object, newName));
                return MetadataClonePlan.captureInto(destination, source.project, sourceModel, state.sourceConfig(),
                    object, newName, sourceFs, true);
            });
        }
        catch (RuntimeException e)
        {
            return previewError(fqn, e);
        }
        String crossWarning = "The clone is written into project '" + targetName + "' only; incoming relations stay "
            + "in '" + projectName + "' (see notCopied). Module text is copied unchanged: code that names objects "
            + "absent in '" + targetName + "' will show errors there.";
        if (!confirm)
        {
            WriteScope.recordNothingQueued();
            return answer(preview, newName).put("action", "preview").put(TARGET_PROJECT_NAME, targetName)
                .put("contentHash", preview.hash()).put("resources", sourceResources(preview))
                .put("transferred", List.of()).put("selectedTransfers", List.of()).put("notCopied", preview.incoming)
                .put("codeReferences", sourceTextReferences(source.project, preview))
                .put("warning", withKindWarnings("No name is reserved. " + crossWarning + " The indexed reference "
                    + "scan is best effort; dynamic code references and binary template text may not be "
                    + "discoverable.", preview)).toJson();
        }
        if (!ContentHash.matches(preview.fingerprint, expectedHash))
        {
            return drift();
        }
        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME,
            new ConsentPreview("Clone metadata object", preview.sourceFqn + " -> " + targetName + ": "
                + (newName == null ? "the source name" : newName), 1, List.of(preview.sourceFqn)));
        if (decision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        MetadataCloneEditors.requireClean(source.project);
        MetadataCloneEditors.requireClean(target.project);
        AtomicReference<String> actualFqn = new AtomicReference<>();
        AtomicReference<List<String>> dirty = new AtomicReference<>(List.of());
        AtomicReference<String> result = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
        String applyWarning = withKindWarnings("Texts are preserved. " + crossWarning + " Do not retry this "
            + "non-idempotent operation after a timeout or partial error; inspect the returned FQN in '" + targetName
            + "' first.", preview);
        try
        {
            result.set(WorkspaceModelWrite.run(target.project.getWorkspace(), model, NAME,
                () -> BmTransactions.writeInGlobalContext(model, NAME, (tx, progress) -> {
                CrossState state = read.apply(tx);
                MetadataCloneDestination destination = state.destination();
                MdObject object = state.object();
                String name = MetadataCloneDestination.effectiveName(object, newName);
                vendorCheck(destination.configuration, object, name);
                MetadataClonePlan current = MetadataClonePlan.captureInto(destination, source.project, sourceModel,
                    state.sourceConfig(), object, newName, sourceFs, false);
                if (!ContentHash.matches(current.fingerprint, expectedHash))
                {
                    throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_object without "
                        + "confirm again with the same targetProjectName, then use its new contentHash.");
                }
                WriteScope.recordUndeterminable("native copy may write external files before failure",
                    List.of(targetName));
                started.set(true);
                Configuration config = destination.configuration;
                // The name is passed explicitly: it is the one checked above, so EDT never picks another.
                NativeMetadataClone copier = NativeMetadataClone.create(tx, model, config, object, name,
                    attached -> actualFqn.set(attached.eClass().getName() + "." + attached.getName()));
                MdObject clone = (MdObject)copier.copy(object, config, MetadataClonePlan.collection(config, object));
                if (!(clone instanceof IBmObject) || model.getEngine().getCurrentTransaction() != tx)
                {
                    throw new IllegalStateException("EDT native copy did not join this transaction. Inspect project '"
                        + targetName + "' with get_metadata_objects before retrying.");
                }
                String created = clone.eClass().getName() + "." + clone.getName();
                actualFqn.set(created);
                if (targetFs.getFile(clone).exists())
                {
                    throw new IllegalStateException("Clone metadata file already exists for '" + created
                        + "' in '" + targetName + "'. Inspect the destination and choose an unused name.");
                }
                validateClone(object, clone, name, sourceNamespace);
                Set<String> exports = new LinkedHashSet<>(copier.attachedTopFqns());
                exports.add(created);
                exports.addAll(MetadataClonePlan.collectTopFqns(MetadataClonePlan.graph(clone)));
                exports.add(((IBmObject)config).bmGetFqn());
                dirty.set(new ArrayList<>(exports));
                JsonArray resources = resourceManifest(preview, object, clone, sourceFs, targetFs);
                for (String attachedFqn : copier.attachedTopFqns())
                {
                    addModelResource(resources, tx.getTopObjectByFqn(attachedFqn), targetFs);
                }
                addModelResource(resources, config, targetFs);
                return answer(preview, newName).put("action", "cloned").put("fqn", created)
                    .put(TARGET_PROJECT_NAME, targetName).put("selectedTransfers", List.of())
                    .put("notCopied", preview.incoming)
                    .put("cloneModelHash", ContentHash.of(MetadataClonePlan.modelFingerprint(clone)))
                    .put("configurationFile", targetFs.getFile(config).getProjectRelativePath().toPortableString())
                    .put("collection", MetadataClonePlan.collection(config, object).getName())
                    .put("resources", resources).put("transferred", List.of()).put("persisted", false)
                    .put("warning", applyWarning).toJson();
            })));
            WriteScope.recordWrite(target.project);
            if (!BmTransactions.forceExportToDisk(target.project, dirty.get()))
            {
                return committedFailure(result.get(),
                    partial(actualFqn.get(), "EDT did not accept all export requests", applyWarning));
            }
            return result.get();
        }
        catch (Exception e)
        {
            if (!started.get() && MetadataClonePlan.Refusal.in(e) != null)
            {
                // The destination changed since the preview into a refusal (a new name, a removed object).
                return previewError(fqn, new IllegalStateException(e));
            }
            return committedFailure(result.get(), started.get()
                ? partial(actualFqn.get(), unwrapCauseMessage(e), applyWarning)
                : ToolResult.error(unwrapCauseMessage(e)).toJson());
        }
    }

    /**
     * The namespace of the base configuration of a source extension, known when that base is one of the projects of
     * this clone: the destination itself, or the base of the destination extension. Only then does one extended
     * configuration hold the source and the clone, and nothing else is asked about that base.
     *
     * @param sourceBase the base configuration project of the source extension, {@code null} for a source that is
     *     not an extension or has no loaded base
     * @param destinationBase the base configuration project of the destination extension, {@code null} otherwise
     */
    static String sourceBaseNamespace(IProject sourceBase, IProject destination, String destinationNamespace,
        IProject destinationBase, String destinationBaseNamespace)
    {
        if (sourceBase == null)
        {
            return null;
        }
        return sourceBase.equals(destination) ? destinationNamespace
            : sourceBase.equals(destinationBase) ? destinationBaseNamespace : null;
    }

    /** Reads the cross-project state in the transaction it is given. */
    @FunctionalInterface
    private interface CrossRead
    {
        CrossState apply(com._1c.g5.v8.bm.core.IBmTransaction tx);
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

    static void validateClone(MdObject source, MdObject clone, String newName)
    {
        validateClone(source, clone, newName, null);
    }

    /**
     * @param sourceNamespace the source's BM namespace when the clone lives in ANOTHER project: then no clone
     *     reference may stay in the source namespace at all, and a top address equal to the source's (the clone keeps
     *     the source name) is the clone itself; {@code null} for a clone in the same project
     */
    static void validateClone(MdObject source, MdObject clone, String newName, String sourceNamespace)
    {
        if (source == clone || source.getUuid().equals(clone.getUuid())
            || (newName != null && !newName.equals(clone.getName())))
        {
            throw new IllegalStateException("EDT did not create a new identity under the requested name. "
                + "Inspect get_metadata_objects and do not repeat confirm.");
        }
        if (source instanceof ExchangePlan original && clone instanceof ExchangePlan copy
            && (copy.getThisNode() == null || copy.getThisNode().equals(original.getThisNode())))
        {
            throw new IllegalStateException("ExchangePlan." + copy.getName() + " has no fresh thisNode UUID. "
                + "Inspect the clone in EDT before retrying.");
        }
        Map<String, EObject> originals = MetadataClonePlan.graph(source);
        Map<String, EObject> copies = MetadataClonePlan.graph(clone);
        for (Map.Entry<String, EObject> entry : originals.entrySet())
        {
            EObject counterpart = copies.get(entry.getKey());
            if (counterpart == null || counterpart == entry.getValue())
            {
                throw new IllegalStateException("Incomplete native copy at '" + entry.getKey()
                    + "'. Inspect the clone before retrying.");
            }
            if (counterpart instanceof MdObject
                && ((MdObject)counterpart).getUuid().equals(((MdObject)entry.getValue()).getUuid()))
            {
                throw new IllegalStateException("A copied metadata node kept the source UUID at '"
                    + entry.getKey() + "'. Inspect the clone before retrying.");
            }
            for (org.eclipse.emf.ecore.EReference reference : counterpart.eClass().getEAllReferences())
            {
                if (reference.isDerived() || reference.isContainment() || reference.isContainer()
                    || (reference.isTransient() && !MetadataClonePlan.external(reference)))
                {
                    continue;
                }
                Object value = counterpart.eGet(reference, false);
                Iterable<?> targets = value instanceof Iterable<?> ? (Iterable<?>)value : java.util.Arrays.asList(value);
                for (Object target : targets)
                {
                    boolean originalTarget = originals.containsValue(target);
                    if (target instanceof EObject && source instanceof IBmObject)
                    {
                        org.eclipse.emf.common.util.URI uri = org.eclipse.emf.ecore.util.EcoreUtil.getURI((EObject)target);
                        if (com._1c.g5.v8.bm.core.BmUriUtil.isBmUri(uri))
                        {
                            originalTarget |= targetsSource(uri, ((IBmObject)source).bmGetFqn(), sourceNamespace,
                                source.getName().equals(clone.getName()));
                        }
                    }
                    if (originalTarget)
                    {
                        throw new IllegalStateException("Clone reference '" + reference.getName()
                            + "' still targets an original owned node at '" + entry.getKey()
                            + "'. Inspect the clone before retrying.");
                    }
                }
            }
        }
    }

    /**
     * Whether a clone reference still points at the source. In one project that is any address inside the source's
     * top object. In another project a reference left in the source namespace is never valid, and the source's
     * address in the destination namespace is the clone's own exactly when the clone kept the source name.
     *
     * @param uri a BM reference of the clone
     * @param sourceTop the source's top FQN
     * @param sourceNamespace the source namespace of a cross-project clone, {@code null} in one project
     * @param keptName whether the clone has the source's name
     */
    static boolean targetsSource(org.eclipse.emf.common.util.URI uri, String sourceTop, String sourceNamespace,
        boolean keptName)
    {
        String top = com._1c.g5.v8.bm.core.BmUriUtil.extractTopObjectFqn(uri);
        boolean sourceAddress = top != null && sourceTop != null
            && (top.equals(sourceTop) || top.startsWith(sourceTop + "."));
        if (sourceNamespace == null)
        {
            return sourceAddress;
        }
        return sourceNamespace.equals(com._1c.g5.v8.bm.core.BmUriUtil.extractNamespace(uri))
            || (sourceAddress && !keptName);
    }

    static JsonArray resourceManifest(MetadataClonePlan plan, MdObject source, MdObject clone,
        IProjectFileSystemSupport fs)
    {
        return resourceManifest(plan, source, clone, fs, fs);
    }

    /** @param sourceFs the source project's filesystem; {@code fs} is the clone's (the same in one project) */
    static JsonArray resourceManifest(MetadataClonePlan plan, MdObject source, MdObject clone,
        IProjectFileSystemSupport sourceFs, IProjectFileSystemSupport fs)
    {
        Map<String, EObject> originals = MetadataClonePlan.graph(source);
        Map<String, EObject> copies = MetadataClonePlan.graph(clone);
        Map<String, IFile> from = MetadataClonePlan.ownedResources(originals, sourceFs);
        Map<String, IFile> to = MetadataClonePlan.destinationResources(copies, fs);
        Map<String, JsonObject> files = new java.util.LinkedHashMap<>();
        IFile sourceFile = sourceFs.getFile(source);
        for (Map.Entry<String, IFile> entry : from.entrySet())
        {
            IFile target = to.get(entry.getKey());
            if (target == null)
            {
                throw new IllegalStateException("Native copy omitted owned resource '" + entry.getKey()
                    + "'. Inspect the clone before retrying.");
            }
            String relative = entry.getValue().getProjectRelativePath().makeRelativeTo(
                sourceFile.getParent().getProjectRelativePath()).toPortableString();
            String hash = plan.files.get(relative);
            if (hash == null)
            {
                throw new IllegalStateException("Source resource inventory changed. Inspect the clone before retrying.");
            }
            String path = target.getProjectRelativePath().toPortableString();
            JsonObject resource = files.computeIfAbsent(path, key -> new JsonObject());
            resource.addProperty("file", path);
            resource.addProperty("sourceHash", hash);
            resource.addProperty("copied", true);
            if (entry.getKey().startsWith(MetadataClonePlan.PICTURE_CONTENT_KEY))
            {
                // EDT copies the blob stream and the exporter writes it unchanged, so the bytes are verified like
                // any copied file; only the scan for source-name references skips them.
                resource.addProperty("pictureContent", true);
            }
            boolean modeled = entry.getKey().endsWith("@model")
                || (resource.has("modeled") && resource.get("modeled").getAsBoolean());
            resource.addProperty("modeled", modeled);
            if (entry.getValue().equals(sourceFile))
            {
                resource.addProperty("expectedRoot", true);
                resource.addProperty("uuid", clone.getUuid().toString());
                resource.addProperty("name", clone.getName());
            }
        }
        JsonArray manifest = new JsonArray();
        files.values().forEach(manifest::add);
        for (EObject object : copies.values())
        {
            if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
            {
                addModelResource(manifest, object, fs);
            }
        }
        return manifest;
    }

    static JsonObject addModelResource(JsonArray resources, EObject object, IProjectFileSystemSupport fs)
    {
        IFile file = fs.getFile(object);
        if (file == null)
        {
            throw new IllegalStateException("Cannot identify an exported model file; inspect the clone in EDT.");
        }
        String path = file.getProjectRelativePath().toPortableString();
        JsonObject resource = null;
        for (JsonElement element : resources)
        {
            if (path.equals(element.getAsJsonObject().get("file").getAsString()))
            {
                resource = element.getAsJsonObject();
                break;
            }
        }
        if (resource == null)
        {
            resource = new JsonObject();
            resource.addProperty("file", path);
            resources.add(resource);
        }
        resource.addProperty("modeled", true);
        resource.addProperty("modelFqn", ((IBmObject)object).bmGetFqn());
        resource.addProperty("modelHash", ContentHash.of(MetadataClonePlan.modelFingerprint(object)));
        return resource;
    }

    private static ToolResult answer(MetadataClonePlan preview, String newName)
    {
        return ToolResult.success().put("sourceFqn", preview.sourceFqn)
            .put("supported", true)
            .put("namePolicy", newName == null ? "edtAutomatic" : "callerSupplied")
            .put("incomingRelations", preview.incoming).put("notCopied", preview.incoming)
            .put("referenceScanComplete", preview.referenceScanComplete).put("modelObjects", preview.modelObjects)
            .put("codeReferencePolicy", "preserveText").put("incomingReferencePolicy", "explicitSelection")
            .put("roleMembershipPolicy", "platformDefaultsExceptSelectedRows")
            .put("subsystemMembershipPolicy", "selectedOnly");
    }

    /** A kind refusal is final; any other preview failure may be a stale source worth a resync. */
    static String previewError(String fqn, RuntimeException e)
    {
        MetadataClonePlan.Refusal refusal = MetadataClonePlan.Refusal.in(e);
        if (refusal instanceof MetadataCloneDestination.MissingReferences)
        {
            return ToolResult.error("Cannot clone '" + fqn + "': " + refusal.getMessage())
                .put("missingReferences", ((MetadataCloneDestination.MissingReferences)refusal).references).toJson();
        }
        if (refusal != null)
        {
            return ToolResult.error("Cannot clone '" + fqn + "': " + refusal.getMessage()).toJson();
        }
        return ToolResult.error("Cannot preview '" + fqn + "': " + withoutTrailingPunctuation(unwrapCauseMessage(e))
            + ". Save/refresh the source or use resync_to_disk, then preview again.").toJson();
    }

    static String withKindWarnings(String warning, MetadataClonePlan preview)
    {
        return preview.kindWarnings.isEmpty() ? warning
            : warning + " " + String.join(" ", preview.kindWarnings);
    }

    private static JsonArray sourceResources(MetadataClonePlan preview)
    {
        JsonArray result = new JsonArray();
        preview.files.forEach((path, hash) -> {
            JsonObject file = new JsonObject();
            file.addProperty("file", preview.folder + "/" + path);
            file.addProperty("sourceHash", hash);
            result.add(file);
        });
        return result;
    }

    private static JsonArray sourceTextReferences(IProject project, MetadataClonePlan preview) throws Exception
    {
        JsonArray result = new JsonArray();
        for (Map.Entry<String, String> entry : preview.files.entrySet())
        {
            String path = preview.folder + "/" + entry.getKey();
            if (path.equals(preview.sourceFile))
            {
                continue;
            }
            try (InputStream input = project.getFile(path).getContents(true))
            {
                byte[] bytes = input.readAllBytes();
                if (!entry.getValue().equals(MetadataClonePlan.bytesHash(bytes)))
                {
                    throw new IllegalStateException("Source file changed: '" + path + "'. Preview again.");
                }
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.indexOf('\0') < 0 && text.indexOf('\ufffd') < 0)
                {
                    result.addAll(MetadataClonePlan.textReferences(path, text, preview.sourceFqn));
                }
            }
        }
        return result;
    }

    private static JsonArray notCopied(JsonArray incoming, List<JsonObject> transfer)
    {
        JsonArray result = new JsonArray();
        for (JsonElement element : incoming)
        {
            JsonObject relation = element.getAsJsonObject();
            boolean selected = transfer.stream().anyMatch(item ->
                item.get("kind").getAsString().equals(relation.get("kind").getAsString())
                    && MetadataTypeUtils.normalizeFqn(item.get("owner").getAsString())
                        .equalsIgnoreCase(relation.get("owner").getAsString()));
            if (!selected)
            {
                result.add(element);
            }
        }
        return result;
    }

    private static String drift()
    {
        return ToolResult.error("expectedHash does not match the preview scope. Run clone_metadata_object without "
            + "confirm again, with the intended newName and transfer selection, then use its contentHash.").toJson();
    }

    /** The text without its closing run of {@code .}, {@code !} and {@code ?}, so a sentence can follow it. */
    static String withoutTrailingPunctuation(String text)
    {
        return TRAILING_PUNCTUATION.matcher(text).replaceFirst(""); //$NON-NLS-1$
    }

    static String partial(String fqn, String reason)
    {
        return partial(fqn, reason, null);
    }

    /** The apply warning (with its kind warnings) stays on a partial result: the clone may already exist. */
    static String partial(String fqn, String reason, String warning)
    {
        ToolResult result = ToolResult.error("Clone apply did not complete verification: "
            + withoutTrailingPunctuation(reason) + ". "
            + (fqn == null ? "No created FQN was established; inspect get_metadata_objects and project files. "
                : "Inspect clone '" + fqn + "' with get_metadata_details and its project files. ")
            + "External files may have been written even if BM rolled back. Nothing was cleaned up automatically. "
            + "Do not repeat confirm; use resync_to_disk or delete_metadata on the verified clone FQN to recover.")
            .put("fqn", fqn).put("mutationOutcomeUnknown", true);
        if (warning != null && !warning.isBlank())
        {
            result.put("warning", warning);
        }
        return result.toJson();
    }

    /**
     * The failure of an apply that created several objects: the result names every FQN, so a recovery can inspect
     * or delete each of them.
     *
     * @param committed {@code true} when the BM transaction committed (the objects exist, only export or the
     *     verification failed); {@code false} when the outcome is unknown (BM rolled back, files may remain)
     */
    static ToolResult partialSet(List<String> fqns, String reason, String warning, boolean committed)
    {
        ToolResult result = ToolResult.error("Clone set apply did not complete verification: "
            + withoutTrailingPunctuation(reason) + ". "
            + (fqns.isEmpty() ? "No created FQN was established; inspect get_metadata_objects and project files. "
                : "Inspect the objects " + String.join(", ", fqns)
                    + " with get_metadata_details and the project files. ")
            + (committed
                ? "The model change is committed; use resync_to_disk to re-export, or delete_metadata on each FQN to "
                    + "remove the set. "
                : "External files may have been written even if BM rolled back. ")
            + "Nothing was cleaned up automatically. Do not repeat confirm.")
            .put("fqns", fqns);
        result.put(committed ? "mutationCommitted" : "mutationOutcomeUnknown", true);
        if (warning != null && !warning.isBlank())
        {
            result.put("warning", warning);
        }
        return result;
    }

    /** The export barrier of the base class, as a value. */
    @FunctionalInterface
    interface Barrier
    {
        String await(Map<String, String> params, String result, WriteScope scope);
    }

    /**
     * Runs the export barrier of an apply and, when it fails after the commit (pending timeout, barrier exception),
     * keeps what the apply knew: the created FQNs and the resource manifest. Shared by the clone tools, so every
     * failure of the barrier has the same recovery inventory as a failure of the verification.
     *
     * @param result the apply result handed to the barrier
     * @return the barrier's answer, an error enriched with {@code fqn}/{@code fqns} and {@code resources}
     */
    static String keepInventory(String result, WriteScope scope, Barrier barrier, Map<String, String> params)
    {
        String answered;
        try
        {
            answered = barrier.await(params, result, scope);
        }
        catch (RuntimeException e)
        {
            answered = scope.markErrorAfterRecordedWrite(ToolResult.error(
                e.getMessage() == null ? "The export barrier failed" : e.getMessage()).toJson());
        }
        return committedFailure(result, answered);
    }

    /** Restores each part of the committed inventory independently, including export submission failures. */
    static String committedFailure(String result, String answered)
    {
        JsonObject applied = result == null || ToolResult.isErrorPayload(result) ? null : parseObject(result);
        if (applied == null || !"cloned".equals(resultString(applied, "action"))
            || !ToolResult.isErrorPayload(answered))
        {
            return answered;
        }
        JsonObject error = parseObject(answered);
        if (error == null)
        {
            return answered;
        }
        if (applied.has("cloneModelHashes"))
        {
            JsonArray fqns = new JsonArray();
            applied.getAsJsonObject("cloneModelHashes").keySet().forEach(fqns::add);
            error.add("fqns", fqns);
        }
        else if (applied.has("fqn"))
        {
            error.add("fqn", applied.get("fqn"));
        }
        if (applied.has("resources"))
        {
            error.add("resources", applied.get("resources"));
        }
        error.remove("mutationOutcomeUnknown");
        error.addProperty("mutationCommitted", true);
        if (applied.has("warning"))
        {
            error.add("warning", applied.get("warning"));
        }
        if (error.has("error"))
        {
            error.addProperty("error", error.get("error").getAsString()
                + " The created objects and the expected files are listed in fqn/fqns and resources; inspect them "
                + "before any retry.");
        }
        return GsonProvider.toJson(error);
    }

    private static JsonObject parseObject(String json)
    {
        try
        {
            JsonElement element = JsonParser.parseString(json);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    @Override
    protected String awaitDiskExport(Map<String, String> params, String result, WriteScope scope)
    {
        return keepInventory(result, scope, super::awaitDiskExport, params);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        if (!"cloned".equals(resultString(response, "action")))
        {
            return result;
        }
        String fqn = resultString(response, "fqn");
        String warning = resultString(response, "warning");
        if (!drainEstablished)
        {
            return partial(fqn, "export completion is unobservable", warning);
        }
        // The clone lives in the destination of a cross-project clone, which the result names.
        String target = resultString(response, TARGET_PROJECT_NAME);
        IProject project = com.ditrix.edt.mcp.server.utils.ProjectContext.of(
            target != null ? target : JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME)).project();
        JsonArray references = new JsonArray();
        try
        {
            String failure = verifyCommittedClone(project, response,
                Map.of(fqn, resultString(response, "cloneModelHash")), resultString(response, "configurationFile"),
                resultString(response, "sourceFqn"), references, reason -> partial(fqn, reason, warning));
            if (failure != null)
            {
                return failure;
            }
            response.remove("cloneModelHash");
            response.remove("configurationFile");
            response.remove("collection");
            response.add("codeReferences", references);
            response.addProperty("persisted", true);
            return GsonProvider.toJson(response);
        }
        catch (Exception e)
        {
            return partial(fqn, unwrapCauseMessage(e), warning);
        }
    }

    /**
     * Verifies committed clones after the export drained: the models still hash as they were committed, every
     * exported file is on disk with its expected content, a clone's root file carries its identity, and
     * {@code Configuration.mdo} registers each clone. Shared by {@code clone_metadata_set}.
     *
     * @param project the project the clones live in
     * @param response the apply result; each resource gets {@code verified:true}
     * @param cloneHashes created top FQN to the model hash taken inside the write transaction
     * @param configurationFile project-relative path of {@code Configuration.mdo}
     * @param sourceFqn the source FQN for literal source-name references, or {@code null}
     * @param references receives literal source-name occurrences in copied text, {@code null} to skip them
     * @param partial builds the partial-failure result for a reason
     * @return {@code null} when everything verified, else the result to return
     */
    static String verifyCommittedClone(IProject project, JsonObject response, Map<String, String> cloneHashes,
        String configurationFile, String sourceFqn, JsonArray references,
        java.util.function.Function<String, String> partial)
    {
        try
        {
            BmModelResolver.Resolution model = BmModelResolver.resolve(project);
            if (!model.isAvailable())
            {
                return partial.apply("the model became unavailable during export");
            }
            for (Map.Entry<String, String> expected : cloneHashes.entrySet())
            {
                String currentHash = BmTransactions.read(model.getModel(), NAME + ": verify committed clone",
                    (tx, monitor) -> {
                        MdObject clone = MetadataClonePlan.source((Configuration)tx.getTopObjectByFqn("Configuration"),
                            expected.getKey());
                        return ContentHash.of(MetadataClonePlan.modelFingerprint(clone));
                    });
                if (!currentHash.equals(expected.getValue()))
                {
                    return partial.apply("the clone model changed while export was finishing");
                }
            }
            BmTransactions.read(model.getModel(), NAME + ": verify exported models", (tx, monitor) -> {
                for (JsonElement element : response.getAsJsonArray("resources"))
                {
                    JsonObject resource = element.getAsJsonObject();
                    if (resource.get("modeled").getAsBoolean())
                    {
                        EObject object = tx.getTopObjectByFqn(resource.get("modelFqn").getAsString());
                        if (object == null || !ContentHash.of(MetadataClonePlan.modelFingerprint(object))
                            .equals(resource.get("modelHash").getAsString()))
                        {
                            throw new IllegalStateException("A written model changed during export: "
                                + resource.get("modelFqn").getAsString());
                        }
                    }
                }
                return null;
            });
            for (JsonElement element : response.getAsJsonArray("resources"))
            {
                JsonObject resource = element.getAsJsonObject();
                IFile file = project.getFile(resource.get("file").getAsString());
                boolean picture = resource.has("pictureContent") && resource.get("pictureContent").getAsBoolean();
                byte[] bytes = MetadataCloneDiskVerifier.verifyCopiedFile(file,
                    resource.get("modeled").getAsBoolean() ? null : resource.get("sourceHash").getAsString());
                if (resource.has("expectedRoot") && resource.get("expectedRoot").getAsBoolean())
                {
                    org.w3c.dom.Element root = SecureXml.documentBuilderFactory().newDocumentBuilder()
                        .parse(new java.io.ByteArrayInputStream(bytes)).getDocumentElement();
                    if (!resource.get("uuid").getAsString().equals(root.getAttribute("uuid"))
                        || !root.getElementsByTagName("name").item(0).getTextContent()
                            .equals(resource.get("name").getAsString()))
                    {
                        return partial.apply("exported root identity/name differ from the clone model");
                    }
                }
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (references != null && !picture && resource.has("copied")
                    && resource.get("copied").getAsBoolean()
                    && !(resource.has("expectedRoot") && resource.get("expectedRoot").getAsBoolean())
                    && text.indexOf('\0') < 0 && text.indexOf('\ufffd') < 0)
                {
                    references.addAll(MetadataClonePlan.textReferences(file.getProjectRelativePath().toPortableString(),
                        text, sourceFqn));
                }
                if (references != null && resource.has("rlsObject"))
                {
                    references.addAll(com.ditrix.edt.mcp.server.utils.MetadataCloneRlsReferences.find(
                        file.getProjectRelativePath().toPortableString(), text, sourceFqn,
                        resource.get("rlsObject").getAsString()));
                    resource.remove("rlsObject");
                }
                resource.addProperty("verified", true);
                resource.remove("modelHash");
            }
            for (String fqn : cloneHashes.keySet())
            {
                if (MetadataRegistration.verify(project.getName(), configurationFile, "Configuration", fqn)
                    != MetadataRegistration.State.PRESENT)
                {
                    return partial.apply("Configuration.mdo does not register the clone"
                        + (cloneHashes.size() > 1 ? " " + fqn : ""));
                }
            }
            return null;
        }
        catch (Exception e)
        {
            return partial.apply(unwrapCauseMessage(e));
        }
    }
}
