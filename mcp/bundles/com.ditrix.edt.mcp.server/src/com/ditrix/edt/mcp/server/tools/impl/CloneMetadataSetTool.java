/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.md.copy.IModelObjectCopySupport;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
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
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WorkspaceModelWrite;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Previewed, native EDT cloning of a set of configuration top objects into another project, with an optional
 * prefix swap. The copier of EDT moves one object at a time and keeps links between the objects pointing at the
 * source, so this tool copies every member with a rename hook and then retargets the links inside the set.
 */
public class CloneMetadataSetTool extends AbstractMetadataWriteTool
{
    public static final String NAME = "clone_metadata_set";

    /** The most objects one set may hold. */
    static final int MAX_OBJECTS = 100;

    static final String FQNS = "fqns";
    static final String FROM_PREFIX = "fromPrefix";
    static final String TO_PREFIX = "toPrefix";
    private static final String TARGET_PROJECT_NAME = "targetProjectName"; //$NON-NLS-1$

    /** How many prefixed names that belong to no object of the set a preview lists. */
    private static final int MAX_UNMATCHED = 50;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Clone a set of metadata objects into another project with EDT's native copy, optionally swapping a "
            + "name prefix. Call without confirm to preview the plan, then repeat the same arguments with "
            + "confirm=true and expectedHash. Every token starting with fromPrefix is rewritten in module text, "
            + "strings and model strings; links between the objects follow. "
            + "Full parameters and examples: call get_tool_guide('clone_metadata_set').";
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Configuration or extension project of the source (an extension's "
                + "own objects only)", true)
            .stringProperty(TARGET_PROJECT_NAME, "Another configuration or extension project to clone into", true)
            .stringArrayProperty(FQNS, "1.." + MAX_OBJECTS + " top object FQNs (Catalog, Document, Report, "
                + "DataProcessor, Constant, Enum, InformationRegister, ScheduledJob, non-global CommonModule, Role, "
                + "CommonForm, ExchangePlan, CommonTemplate, CommonCommand, FunctionalOption, CommonPicture). Only "
                + "the TYPE token may be Russian/English; Name is a programmatic identifier", true)
            .stringProperty(FROM_PREFIX, "Name prefix in the source, for example Old_; only with toPrefix")
            .stringProperty(TO_PREFIX, "New prefix replacing fromPrefix; only with fromPrefix")
            .booleanProperty("confirm", "Default false: preview only. True requires expectedHash from the same preview")
            .stringProperty("expectedHash", "contentHash from preview; required with confirm=true")
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true)
            .enumProperty("action", "Preview or applied clone", "preview", "cloned")
            .stringProperty(McpKeys.PROJECT_NAME, "Source project")
            .stringProperty(TARGET_PROJECT_NAME, "Destination project")
            .stringProperty(FROM_PREFIX, "Prefix replaced in names and text")
            .stringProperty(TO_PREFIX, "Prefix put in its place")
            .stringProperty("contentHash", "Preview token covering the members, the destination and the rewrite plan")
            .objectArrayProperty("objects", "Per object: sourceFqn, fqn (the created FQN after cloning), renamed")
            .objectProperty("renames", "Plan counters: memberNames, modelStrings, moduleFiles, moduleTokens")
            .objectArrayProperty("moduleRewrites", "Source module files with replacements: file, tokens")
            .objectArrayProperty("unmatchedPrefixedNames", "Prefixed names in text that belong to no object of the "
                + "set: name, newName, file, line. They must exist in the destination under the new name")
            .booleanProperty("unmatchedTruncated", "True when unmatchedPrefixedNames lists only the first entries")
            .stringArrayProperty("missingReferences", "On a refusal: objects the destination lacks")
            .stringArrayProperty("addToSet", "On a refusal: source objects with the prefix to add to fqns")
            .objectArrayProperty("resources", "Destination files with expected hashes after cloning")
            .booleanProperty("persisted", "True only after export drain and resource verification")
            .stringProperty("warning", "Limits of the clone and partial-result recovery advice")
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .build();
    }

    // ------------------------------------------------------------------ request

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, TARGET_PROJECT_NAME, FQNS);
        if (required != null)
        {
            return required;
        }
        String error = requestError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME),
            JsonUtils.extractArrayArgument(params, FQNS), params.containsKey(FROM_PREFIX),
            JsonUtils.extractStringArgument(params, FROM_PREFIX), params.containsKey(TO_PREFIX),
            JsonUtils.extractStringArgument(params, TO_PREFIX),
            JsonUtils.extractBooleanArgument(params, "confirm", false),
            JsonUtils.extractStringArgument(params, "expectedHash"));
        return error == null ? null : ToolResult.error(error).toJson();
    }

    /** The refusal text of a malformed request, {@code null} when it may go on. */
    static String requestError(String projectName, String target, List<String> fqns, boolean fromPresent,
        String from, boolean toPresent, String to, boolean confirm, String expectedHash)
    {
        if (target == null || target.isBlank())
        {
            return "targetProjectName is blank. Pass the destination project from list_projects.";
        }
        if (target.equals(projectName))
        {
            return "targetProjectName equals projectName '" + projectName + "'. clone_metadata_set copies between two "
                + "projects; clone inside one project with clone_metadata_object.";
        }
        if (fqns == null || fqns.isEmpty())
        {
            return "fqns is empty. Pass 1.." + MAX_OBJECTS + " top object FQNs such as Catalog.Name.";
        }
        if (fqns.size() > MAX_OBJECTS)
        {
            return "fqns holds " + fqns.size() + " objects; the limit is " + MAX_OBJECTS + ". Clone the set in "
                + "several calls, adopting or cloning the objects that others reference first.";
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String fqn : fqns)
        {
            String error = MetadataClonePlan.requestError(fqn, null, false, null, null);
            if (error != null)
            {
                return error;
            }
            if (!seen.add(MetadataTypeUtils.normalizeFqn(fqn).toLowerCase(Locale.ROOT)))
            {
                return "fqns lists '" + fqn + "' more than once. Pass each object once.";
            }
        }
        if (fromPresent != toPresent)
        {
            return "Pass fromPrefix and toPrefix together, or neither to clone without renaming.";
        }
        if (fromPresent)
        {
            for (String prefix : new String[] {from, to})
            {
                if (prefix == null || prefix.isBlank() || !StringUtils.isValidName(prefix))
                {
                    return "Invalid prefix '" + prefix + "'. Pass 1C identifier text: letters, digits and "
                        + "underscores, not starting with a digit.";
                }
            }
            if (from.equalsIgnoreCase(to))
            {
                return "fromPrefix and toPrefix are the same '" + from + "'. Omit both to clone without renaming.";
            }
        }
        if (confirm && (expectedHash == null || expectedHash.isBlank()))
        {
            return "confirm=true requires expectedHash. Preview first and pass its contentHash.";
        }
        return null;
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        return CloneMetadataObjectTool.exportGateError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME));
    }

    @Override
    protected boolean reportsWrittenObjectMarkers()
    {
        return true;
    }

    /** Every exported object is a clone except the {@code Configuration} root that registers them. */
    @Override
    protected List<String> writtenObjectSlice(Map<String, String> params, List<String> exportedFqns)
    {
        List<String> slice = new ArrayList<>();
        for (String fqn : exportedFqns)
        {
            if (!"Configuration".equals(fqn))
            {
                slice.add(fqn);
            }
        }
        return slice;
    }

    // ------------------------------------------------------------------ plan

    /** One object of the set, valid only inside the transaction that read it. */
    private static final class Item
    {
        final MdObject source;
        final String sourceFqn;
        final String newName;
        final String newFqn;
        final Map<String, NativeMetadataClone.FilePlan> filePlans = new LinkedHashMap<>();
        MetadataClonePlan plan;

        Item(MdObject source, PrefixRename rename)
        {
            this.source = source;
            this.sourceFqn = source.eClass().getName() + "." + source.getName();
            this.newName = rename.name(source.getName());
            this.newFqn = source.eClass().getName() + "." + newName;
        }
    }

    /** What a read of the source and the destination produced: live objects plus the plain-data plan. */
    private static final class Captured
    {
        final List<Item> items = new ArrayList<>();
        final StringBuilder fingerprint = new StringBuilder();
        final JsonArray objects = new JsonArray();
        final JsonArray moduleRewrites = new JsonArray();
        final JsonArray unmatched = new JsonArray();
        boolean unmatchedTruncated;
        int memberNames;
        int modelStrings;
        int moduleFiles;
        int moduleTokens;
        final Set<String> warnings = new LinkedHashSet<>();
        Configuration sourceConfig;
        MetadataCloneDestination destination;
    }

    /** The refusal for references the destination lacks, with the source objects that would close the gap. */
    private static final class SetMissingReferences extends MetadataClonePlan.Refusal
    {
        private static final long serialVersionUID = 1L;

        final transient List<String> references;
        final transient List<String> addToSet;

        SetMissingReferences(String message, List<String> references, List<String> addToSet)
        {
            super(message);
            this.references = List.copyOf(references);
            this.addToSet = List.copyOf(addToSet);
        }
    }

    /** The projects, models and file systems of one call. */
    private record Setup(com.ditrix.edt.mcp.server.utils.ProjectContext source, ProjectContext target,
        IBmModel sourceModel, IBmModel model, String sourceNamespace, String targetNamespace, boolean extension,
        String baseName, String baseNamespace, String sourceBaseNamespace, IProjectFileSystemSupport sourceFs,
        IProjectFileSystemSupport targetFs, ITopObjectFqnGenerator generator)
    {
    }

    private record Request(List<String> fqns, PrefixRename rename, boolean confirm, String expectedHash)
    {
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params) throws Exception
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String targetName = JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME);
        List<String> fqns = new ArrayList<>();
        for (String fqn : JsonUtils.extractArrayArgument(params, FQNS))
        {
            fqns.add(MetadataTypeUtils.normalizeFqn(fqn));
        }
        String from = JsonUtils.extractStringArgument(params, FROM_PREFIX);
        String to = JsonUtils.extractStringArgument(params, TO_PREFIX);
        Request request = new Request(fqns, from == null ? PrefixRename.NONE : new PrefixRename(from, to),
            JsonUtils.extractBooleanArgument(params, "confirm", false),
            JsonUtils.extractStringArgument(params, "expectedHash"));
        Object setup = setup(projectName, targetName);
        if (setup instanceof String error)
        {
            return error;
        }
        return run((Setup)setup, projectName, targetName, request);
    }

    /** The resolved call context, or the JSON error to return. */
    private Object setup(String projectName, String targetName)
    {
        ProjectContext source = resolveProjectAndScope(projectName);
        if (source.hasError())
        {
            return source.error;
        }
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
        for (ProjectContext context : List.of(source, target))
        {
            if (context.scope.isExternalObjects())
            {
                return ToolResult.error("Project '" + context.project.getName() + "' is an external-objects project. "
                    + "Pass configuration or extension projects; external-objects projects are unsupported by "
                    + NAME + ".").toJson();
            }
        }
        if (Activator.getDefault().getV8ProjectManager() == null)
        {
            return ToolResult.error("EDT's project manager is unavailable. Wait for the project to load "
                + "or restart EDT, then preview again.").toJson();
        }
        IV8Project destinationProject = Activator.getDefault().getV8ProjectManager().getProject(target.project);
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
        ITopObjectFqnGenerator generator = ServiceAccess.get(ITopObjectFqnGenerator.class);
        if (ServiceAccess.get(IModelObjectCopySupport.class) == null || provider == null || generator == null)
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
        String targetNamespace = model.getEngine().getId();
        String baseNamespace = baseResolution == null ? null : baseResolution.getModel().getEngine().getId();
        IV8Project sourceProject = Activator.getDefault().getV8ProjectManager().getProject(source.project);
        String sourceBaseNamespace = CloneMetadataObjectTool.sourceBaseNamespace(
            sourceProject instanceof IExtensionProject ? ((IExtensionProject)sourceProject).getParentProject() : null,
            target.project, targetNamespace, baseProject, baseNamespace);
        return new Setup(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName), target, sourceModel, model,
            sourceModel.getEngine().getId(), targetNamespace, extension,
            baseProject == null ? null : baseProject.getName(), baseNamespace, sourceBaseNamespace, sourceFs,
            targetFs, generator);
    }

    private String run(Setup s, String projectName, String targetName, Request request) throws Exception
    {
        PrefixRename rename = request.rename();
        MetadataCloneEditors.requireClean(s.source().project());
        MetadataCloneEditors.requireClean(s.target().project);
        Captured preview;
        try
        {
            preview = BmTransactions.read(s.model(), NAME + ": preview", (tx, monitor) -> capture(
                tx, s, projectName, targetName, request, true));
        }
        catch (RuntimeException e)
        {
            return previewError(e);
        }
        if (!request.confirm())
        {
            WriteScope.recordNothingQueued();
            return previewResult(preview, projectName, targetName, rename).toJson();
        }
        if (!ContentHash.matches(preview.fingerprint.toString(), request.expectedHash()))
        {
            return drift();
        }
        List<String> sourceFqns = new ArrayList<>();
        preview.items.forEach(item -> sourceFqns.add(item.sourceFqn));
        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME,
            new ConsentPreview("Clone metadata set", sourceFqns.size()
                + " objects: " + projectName + " -> " + targetName, sourceFqns.size(), sourceFqns));
        if (decision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        MetadataCloneEditors.requireClean(s.source().project());
        MetadataCloneEditors.requireClean(s.target().project);
        String warning = warningOf(preview, targetName, projectName, true);
        List<String> created = new ArrayList<>();
        List<NativeMetadataClone> copiers = new ArrayList<>();
        AtomicReference<List<String>> dirty = new AtomicReference<>(List.of());
        AtomicReference<String> result = new AtomicReference<>();
        AtomicBoolean started = new AtomicBoolean();
        try
        {
            result.set(WorkspaceModelWrite.run(s.target().project.getWorkspace(), s.model(), NAME,
                () -> BmTransactions.writeInGlobalContext(s.model(), NAME, (tx, progress) -> {
                Captured current = capture(tx, s, projectName, targetName, request, false);
                if (!ContentHash.matches(current.fingerprint.toString(), request.expectedHash()))
                {
                    throw new IllegalArgumentException("Preview scope changed. Run clone_metadata_set without "
                        + "confirm again with the same arguments, then use its new contentHash.");
                }
                WriteScope.recordUndeterminable("native copy may write external files before failure",
                    List.of(targetName));
                started.set(true);
                Configuration config = current.destination.configuration;
                List<MetadataSetReferences.Member> members = new ArrayList<>();
                Map<String, String> cloneHashes = new LinkedHashMap<>();
                JsonArray objects = new JsonArray();
                Set<String> exports = new LinkedHashSet<>();
                List<MdObject> clones = new ArrayList<>();
                for (Item item : current.items)
                {
                    NativeMetadataClone copier = NativeMetadataClone.create(tx, s.model(), config, item.source,
                        item.newName, attached -> created.add(attached.eClass().getName() + "." + attached.getName()),
                        rename).withFilePlans(item.filePlans);
                    copiers.add(copier);
                    MdObject clone = (MdObject)copier.copy(item.source, config,
                        MetadataClonePlan.collection(config, item.source));
                    if (!(clone instanceof IBmObject) || s.model().getEngine().getCurrentTransaction() != tx)
                    {
                        throw new IllegalStateException("EDT native copy did not join this transaction. Inspect "
                            + "project '" + targetName + "' with get_metadata_objects before retrying.");
                    }
                    NativeMetadataClone.restoreSynonyms(item.source, clone);
                    String top = clone.eClass().getName() + "." + clone.getName();
                    if (!created.contains(top))
                    {
                        created.add(top);
                    }
                    if (!top.equals(item.newFqn))
                    {
                        throw new IllegalStateException("EDT named the clone of " + item.sourceFqn + " '" + top
                            + "' instead of '" + item.newFqn + "'. Inspect the destination before retrying.");
                    }
                    if (s.targetFs().getFile(clone).exists())
                    {
                        throw new IllegalStateException("Clone metadata file already exists for '" + top + "' in '"
                            + targetName + "'. Inspect the destination and choose another prefix.");
                    }
                    members.add(new MetadataSetReferences.Member(item.source, clone));
                    clones.add(clone);
                }
                MetadataSetReferences.retarget(members, s.sourceNamespace(), s.targetNamespace(), rename,
                    tx::getObjectByUri);
                MetadataSetReferences.validateSet(members, s.sourceNamespace(), s.targetNamespace(), rename,
                    tx::getObjectByUri);
                JsonArray resources = new JsonArray();
                for (int i = 0; i < current.items.size(); i++)
                {
                    Item item = current.items.get(i);
                    MdObject clone = clones.get(i);
                    NativeMetadataClone copier = copiers.get(i);
                    exports.addAll(copier.attachedTopFqns());
                    exports.add(item.newFqn);
                    exports.addAll(MetadataClonePlan.collectTopFqns(MetadataClonePlan.graph(clone)));
                    cloneHashes.put(item.newFqn, ContentHash.of(MetadataClonePlan.modelFingerprint(clone)));
                    JsonObject entry = new JsonObject();
                    entry.addProperty("sourceFqn", item.sourceFqn);
                    entry.addProperty("fqn", item.newFqn);
                    entry.addProperty("renamed", !item.newName.equals(item.source.getName()));
                    objects.add(entry);
                    for (JsonElement element : CloneMetadataObjectTool.resourceManifest(item.plan, item.source, clone,
                        s.sourceFs(), s.targetFs()))
                    {
                        JsonObject resource = element.getAsJsonObject();
                        String rewritten = copier.rewrittenHashes().get(resource.get("file").getAsString());
                        if (rewritten != null)
                        {
                            resource.addProperty("sourceHash", rewritten);
                            resource.addProperty("rewritten", true);
                        }
                        addResource(resources, resource);
                    }
                    for (String attachedFqn : copier.attachedTopFqns())
                    {
                        CloneMetadataObjectTool.addModelResource(resources, tx.getTopObjectByFqn(attachedFqn),
                            s.targetFs());
                    }
                }
                exports.add(((IBmObject)config).bmGetFqn());
                dirty.set(new ArrayList<>(exports));
                CloneMetadataObjectTool.addModelResource(resources, config, s.targetFs());
                ToolResult answer = ToolResult.success().put("action", "cloned")
                    .put(McpKeys.PROJECT_NAME, projectName).put(TARGET_PROJECT_NAME, targetName);
                if (rename.active())
                {
                    answer.put(FROM_PREFIX, rename.from()).put(TO_PREFIX, rename.to());
                }
                JsonObject hashes = new JsonObject();
                cloneHashes.forEach(hashes::addProperty);
                return answer.put("objects", objects).put("cloneModelHashes", hashes)
                    .put("configurationFile", s.targetFs().getFile(config).getProjectRelativePath().toPortableString())
                    .put("resources", resources).put("persisted", false).put("warning", warning).toJson();
            })));
            WriteScope.recordWrite(s.target().project);
            if (!BmTransactions.forceExportToDisk(s.target().project, dirty.get()))
            {
                return CloneMetadataObjectTool.committedFailure(result.get(), CloneMetadataObjectTool.partialSet(
                    created, "EDT did not accept all export requests", warning, true).toJson());
            }
            return result.get();
        }
        catch (Exception e)
        {
            if (!started.get())
            {
                return MetadataClonePlan.Refusal.in(e) != null
                    ? previewError(new IllegalStateException(e)) : ToolResult.error(unwrapCauseMessage(e)).toJson();
            }
            List<String> written = new ArrayList<>();
            copiers.forEach(copier -> written.addAll(copier.writtenFiles()));
            return CloneMetadataObjectTool.committedFailure(result.get(),
                CloneMetadataObjectTool.partialSet(created, unwrapCauseMessage(e), warning, false)
                    .put("writtenFiles", written).toJson());
        }
    }

    private static void addResource(JsonArray resources, JsonObject resource)
    {
        String file = resource.get("file").getAsString();
        for (JsonElement element : resources)
        {
            if (file.equals(element.getAsJsonObject().get("file").getAsString()))
            {
                return;
            }
        }
        resources.add(resource);
    }

    /**
     * Reads the members, the destination and the base in {@code tx}, refuses what cannot be cloned and plans the
     * rewrite. The fingerprint covers every member, the destination state, the prefixes and the rewritten bytes.
     */
    private static Captured capture(com._1c.g5.v8.bm.core.IBmTransaction tx, Setup s, String projectName,
        String targetName, Request request, boolean preview)
    {
        PrefixRename rename = request.rename();
        IProject destinationHandle = s.target().project;
        Captured captured = new Captured();
        captured.sourceConfig = MetadataCloneDestination.source(tx, s.sourceNamespace(), projectName);
        captured.destination = MetadataCloneDestination.read(tx, targetName, s.targetNamespace(), s.extension(),
            s.baseName(), s.baseNamespace(), s.sourceNamespace(), s.sourceBaseNamespace(),
            folder -> destinationHandle.getFolder(new org.eclipse.core.runtime.Path(folder)).exists());
        for (String fqn : request.fqns())
        {
            try
            {
                captured.items.add(new Item(MetadataClonePlan.source(captured.sourceConfig, fqn), rename));
            }
            catch (RuntimeException e)
            {
                throw memberFailure(fqn, e);
            }
        }
        captured.items.sort(Comparator.comparing((Item item) -> item.source.eClass().getName())
            .thenComparing(item -> item.source.getName(), String.CASE_INSENSITIVE_ORDER));
        Set<String> setTops = new LinkedHashSet<>();
        Map<String, String> newNames = new LinkedHashMap<>();
        for (Item item : captured.items)
        {
            if (!setTops.add(item.sourceFqn))
            {
                throw new MetadataClonePlan.Refusal("fqns names " + item.sourceFqn + " more than once.");
            }
            String previous = newNames.put(item.newFqn.toLowerCase(Locale.ROOT), item.sourceFqn);
            if (previous != null)
            {
                throw new MetadataClonePlan.Refusal(previous + " and " + item.sourceFqn + " would both be named "
                    + item.newFqn + ".");
            }
        }
        Set<String> knownNames = new TreeSet<>();
        Set<String> missing = new TreeSet<>();
        String missingMessage = null;
        captured.fingerprint.append("set\nfrom=").append(rename.from()).append("\nto=").append(rename.to()).append('\n');
        for (Item item : captured.items)
        {
            checkMemberNames(item, rename);
            MetadataClonePlan.graph(item.source).values().forEach(node -> {
                if (node instanceof MdObject md && md.getName() != null)
                {
                    knownNames.add(md.getName().toLowerCase(Locale.ROOT));
                }
            });
            try
            {
                vendorCheck(captured.destination.configuration, item.source, item.newName);
                item.plan = MetadataClonePlan.captureInto(captured.destination, s.source().project(), s.sourceModel(),
                    captured.sourceConfig, item.source, item.newName, s.sourceFs(), false, setTops);
            }
            catch (MetadataCloneDestination.MissingReferences e)
            {
                missing.addAll(e.references);
                missingMessage = e.getMessage();
            }
            catch (RuntimeException e)
            {
                throw memberFailure(item.sourceFqn, e);
            }
            String prefixWarning = MetadataClonePlan.prefixWarning(captured.destination.configuration, item.source,
                item.newName);
            if (prefixWarning != null)
            {
                captured.warnings.add(prefixWarning);
            }
        }
        if (!missing.isEmpty())
        {
            throw missingRefusal(captured, s, new ArrayList<>(missing), rename, missingMessage);
        }
        for (Item item : captured.items)
        {
            captured.fingerprint.append(item.sourceFqn).append("->").append(item.newName).append('\n')
                .append(item.plan.fingerprint).append('\n');
            captured.warnings.addAll(item.plan.kindWarnings);
            planRewrites(captured, item, s, knownNames, rename);
            JsonObject entry = new JsonObject();
            entry.addProperty("sourceFqn", item.sourceFqn);
            entry.addProperty("fqn", item.newFqn);
            entry.addProperty("renamed", !item.newName.equals(item.source.getName()));
            captured.objects.add(entry);
        }
        return captured;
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

    /** A failure of one member keeps its kind (refusal or plain) and names the member. */
    private static RuntimeException memberFailure(String fqn, RuntimeException e)
    {
        MetadataClonePlan.Refusal refusal = MetadataClonePlan.Refusal.in(e);
        if (refusal != null)
        {
            return new MetadataClonePlan.Refusal(fqn + ": " + setAdvice(refusal.getMessage()));
        }
        if (e instanceof IllegalArgumentException)
        {
            return new IllegalArgumentException(fqn + ": " + setAdvice(e.getMessage()), e);
        }
        return e;
    }

    /** The shared clone refusals advise a newName, which this tool does not have: say what to change here. */
    static String setAdvice(String message)
    {
        if (message == null)
        {
            return null;
        }
        return message.replace("Choose another newName.", "Choose another toPrefix, or leave this object out of fqns.")
            .replace("Pass a newName that is unused there.", "Choose another toPrefix, or leave this object out of fqns.")
            .replace("Pass a newName that is not a session parameter name.",
                "Choose another toPrefix, or leave this object out of fqns.");
    }

    /** Two members of one owner that the prefix swap would give the same name. */
    private static void checkMemberNames(Item item, PrefixRename rename)
    {
        Map<EObject, Map<String, String>> byOwner = new IdentityHashMap<>();
        for (EObject node : MetadataClonePlan.graph(item.source).values())
        {
            if (!(node instanceof MdObject member) || member.eContainer() == null || member.getName() == null
                || member.eContainmentFeature() == null)
            {
                continue;
            }
            String renamed = rename.name(member.getName());
            String key = member.eContainmentFeature().getName() + ":" + renamed.toLowerCase(Locale.ROOT);
            String previous = byOwner.computeIfAbsent(member.eContainer(), owner -> new LinkedHashMap<>())
                .put(key, member.getName());
            if (previous != null && !previous.equals(member.getName()))
            {
                throw new MetadataClonePlan.Refusal(item.sourceFqn + ": members " + previous + " and "
                    + member.getName() + " would both be named " + renamed + ". Rename one of them in the source, or choose "
                    + "another toPrefix.");
            }
        }
        checkElementNames(item.sourceFqn, item.source, rename);
    }

    /**
     * Named elements that are not metadata objects (form attributes, commands and items, and the like) have their
     * name rewritten like any model string. Two of one uniqueness scope must not become the same name, compared
     * case-insensitively: the items of a form share one scope whatever their nesting, every other element is unique
     * among the elements of its owner's feature.
     */
    static void checkElementNames(String sourceFqn, EObject root, PrefixRename rename)
    {
        Map<String, String> seen = new LinkedHashMap<>();
        Map<EObject, Integer> owners = new IdentityHashMap<>();
        for (EObject node : MetadataClonePlan.graph(root).values())
        {
            if (!(node instanceof com._1c.g5.v8.dt.mcore.NamedElement element) || node instanceof MdObject
                || element.getName() == null || element.eContainer() == null)
            {
                continue;
            }
            String renamed = rename.text(element.getName());
            String scope;
            if (node instanceof com._1c.g5.v8.dt.form.model.FormItem)
            {
                EObject form = element.eContainer();
                while (form.eContainer() != null && !(form instanceof com._1c.g5.v8.dt.form.model.Form))
                {
                    form = form.eContainer();
                }
                scope = "items of " + owners.computeIfAbsent(form, owner -> owners.size());
            }
            else
            {
                scope = element.eContainmentFeature().getName() + " of "
                    + owners.computeIfAbsent(element.eContainer(), owner -> owners.size());
            }
            String previous = seen.put(scope + ":" + renamed.toLowerCase(Locale.ROOT), element.getName());
            if (previous != null && !previous.equals(element.getName()))
            {
                throw new MetadataClonePlan.Refusal(sourceFqn + ": " + element.eClass().getName() + " names "
                    + previous + " and " + element.getName() + " would both become " + renamed + ". Rename one of them in the "
                    + "source, or choose another toPrefix.");
            }
        }
    }

    private static SetMissingReferences missingRefusal(Captured captured, Setup s, List<String> missing,
        PrefixRename rename, String message)
    {
        Set<String> addToSet = new TreeSet<>();
        for (String reference : missing)
        {
            String top = reference.contains("#") ? reference.substring(0, reference.indexOf('#')) : reference;
            String[] parts = top.split("\\.", 3);
            if (parts.length < 2 || !MetadataClonePlan.SUPPORTED.contains(parts[0]))
            {
                continue;
            }
            MdObject object = MetadataTypeUtils.findObject(captured.sourceConfig, parts[0], parts[1]);
            boolean wanted = object != null && (!rename.active() || !rename.name(object.getName())
                .equals(object.getName()));
            if (wanted && !com.ditrix.edt.mcp.server.utils.ExtensionServices.isAdopted(object))
            {
                addToSet.add(parts[0] + "." + object.getName());
            }
        }
        String text = message == null ? "references are missing in the destination" : message;
        if (!addToSet.isEmpty())
        {
            text += " Objects of the source that belong to the set: add " + String.join(", ", addToSet)
                + " to fqns, then preview again.";
        }
        return new SetMissingReferences(text, missing, new ArrayList<>(addToSet));
    }

    /** Counts what the prefix swap changes and lists the files and prefixed names it touches. */
    private static void planRewrites(Captured captured, Item item, Setup s, Set<String> knownNames,
        PrefixRename rename)
    {
        if (!rename.active())
        {
            return;
        }
        for (EObject node : MetadataClonePlan.graph(item.source).values())
        {
            if (node instanceof MdObject member && member.getName() != null
                && !rename.name(member.getName()).equals(member.getName()))
            {
                captured.memberNames++;
            }
            for (EAttribute attribute : node.eClass().getEAllAttributes())
            {
                if (attribute.isDerived() || attribute.isTransient() || !NativeMetadataClone.renamesStrings(attribute)
                    || !node.eIsSet(attribute))
                {
                    continue;
                }
                Object value = node.eGet(attribute);
                List<?> values = value instanceof List<?> list ? list : java.util.Collections.singletonList(value);
                for (Object text : values)
                {
                    if (text instanceof String string)
                    {
                        List<PrefixRename.Occurrence> found = rename.scan(string);
                        if (!found.isEmpty())
                        {
                            captured.modelStrings++;
                            addUnmatched(captured, found, knownNames, item.sourceFqn + " " + attribute.getName(), 0);
                        }
                    }
                }
            }
        }
        for (Map.Entry<String, String> file : item.plan.files.entrySet())
        {
            if (!file.getKey().toLowerCase(Locale.ROOT).endsWith(".bsl"))
            {
                continue;
            }
            String path = item.plan.folder + "/" + file.getKey();
            byte[] bytes;
            try (InputStream input = s.source().project().getFile(path).getContents(true))
            {
                bytes = input.readAllBytes();
            }
            catch (Exception e)
            {
                throw new IllegalStateException("Cannot read '" + path + "'. Save and refresh the source, then "
                    + "preview again.", e);
            }
            if (!file.getValue().equals(MetadataClonePlan.bytesHash(bytes)))
            {
                throw new IllegalStateException("Source file changed: '" + path + "'. Preview again.");
            }
            // Every module is decoded strictly, also one without a prefixed token: apply rewrites each file and
            // refuses invalid UTF-8, which would leave the earlier files of the set behind.
            byte[] rewritten = rewriteStrictly(item.sourceFqn, path, bytes, rename);
            String outputHash = MetadataClonePlan.bytesHash(rewritten);
            item.filePlans.put(path, new NativeMetadataClone.FilePlan(file.getValue(), outputHash));
            List<PrefixRename.Occurrence> found = rename.scan(new String(bytes, StandardCharsets.UTF_8));
            if (found.isEmpty())
            {
                continue;
            }
            captured.moduleFiles++;
            captured.moduleTokens += found.size();
            JsonObject entry = new JsonObject();
            entry.addProperty("file", path);
            entry.addProperty("tokens", found.size());
            captured.moduleRewrites.add(entry);
            captured.fingerprint.append("rewrite:").append(path).append('=').append(outputHash).append('\n');
            addUnmatched(captured, found, knownNames, path, 1);
        }
    }

    /** The rewritten bytes of a module; invalid UTF-8 is a refusal of the preview, not a failure of the apply. */
    static byte[] rewriteStrictly(String sourceFqn, String path, byte[] bytes, PrefixRename rename)
    {
        try
        {
            return rename.rewriteUtf8(bytes);
        }
        catch (IllegalArgumentException e)
        {
            throw new MetadataClonePlan.Refusal(sourceFqn + ": the module '" + path + "' is not valid UTF-8 and "
                + "cannot be rewritten safely. Convert it to UTF-8 and preview again.");
        }
    }

    private static void addUnmatched(Captured captured, List<PrefixRename.Occurrence> found, Set<String> knownNames,
        String where, int lineBase)
    {
        for (PrefixRename.Occurrence occurrence : found)
        {
            if (knownNames.contains(occurrence.token().toLowerCase(Locale.ROOT)))
            {
                continue;
            }
            if (captured.unmatched.size() >= MAX_UNMATCHED)
            {
                captured.unmatchedTruncated = true;
                return;
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("name", occurrence.token());
            entry.addProperty("newName", occurrence.newToken());
            entry.addProperty("file", where);
            if (lineBase > 0)
            {
                entry.addProperty("line", occurrence.line());
            }
            captured.unmatched.add(entry);
        }
    }

    // ------------------------------------------------------------------ results

    private static ToolResult previewResult(Captured preview, String projectName, String targetName,
        PrefixRename rename)
    {
        JsonObject renames = new JsonObject();
        renames.addProperty("memberNames", preview.memberNames);
        renames.addProperty("modelStrings", preview.modelStrings);
        renames.addProperty("moduleFiles", preview.moduleFiles);
        renames.addProperty("moduleTokens", preview.moduleTokens);
        ToolResult result = ToolResult.success().put("action", "preview").put(McpKeys.PROJECT_NAME, projectName)
            .put(TARGET_PROJECT_NAME, targetName);
        if (rename.active())
        {
            result.put(FROM_PREFIX, rename.from()).put(TO_PREFIX, rename.to());
        }
        result.put("contentHash", ContentHash.of(preview.fingerprint.toString())).put("objects", preview.objects)
            .put("renames", renames).put("moduleRewrites", preview.moduleRewrites)
            .put("unmatchedPrefixedNames", preview.unmatched);
        if (preview.unmatchedTruncated)
        {
            result.put("unmatchedTruncated", true);
        }
        return result.put("warning", warningOf(preview, targetName, projectName, false));
    }

    private static String warningOf(Captured preview, String targetName, String projectName, boolean applied)
    {
        StringBuilder text = new StringBuilder("The set is written into project '").append(targetName)
            .append("' only; incoming relations of the sources stay in '").append(projectName)
            .append("' (find_references lists them). Every token starting with the prefix was rewritten in module "
                + "text, strings, comments and model strings, also those naming objects outside the set: see "
                + "unmatchedPrefixedNames. Not rewritten: synonyms and titles, .mxlx, .dcs, .html and binary files. ");
        text.append(applied ? "Do not retry this non-idempotent operation after a timeout or partial error; inspect "
            + "the returned objects in '" + targetName + "' first." : "No name is reserved by the preview.");
        for (String warning : preview.warnings)
        {
            text.append(' ').append(warning);
        }
        return text.toString();
    }

    /** A kind or name refusal is final; any other preview failure may be a stale source worth a resync. */
    static String previewError(RuntimeException e)
    {
        MetadataClonePlan.Refusal refusal = MetadataClonePlan.Refusal.in(e);
        if (refusal instanceof SetMissingReferences missing)
        {
            return ToolResult.error("Cannot clone the set: " + missing.getMessage())
                .put("missingReferences", missing.references).put("addToSet", missing.addToSet).toJson();
        }
        if (refusal != null)
        {
            return ToolResult.error("Cannot clone the set: " + refusal.getMessage()).toJson();
        }
        if (e instanceof IllegalArgumentException)
        {
            return ToolResult.error("Cannot clone the set: " + e.getMessage()).toJson();
        }
        return ToolResult.error("Cannot preview the set: "
            + CloneMetadataObjectTool.withoutTrailingPunctuation(unwrapCauseMessage(e))
            + ". Save/refresh the source or use resync_to_disk, then preview again.").toJson();
    }

    private static String drift()
    {
        return ToolResult.error("expectedHash does not match the preview scope. Run clone_metadata_set without "
            + "confirm again with the same arguments, then use its contentHash.").toJson();
    }

    /** A barrier that fails after the commit keeps the created FQNs and the resource manifest of the apply. */
    @Override
    protected String awaitDiskExport(Map<String, String> params, String result, WriteScope scope)
    {
        return CloneMetadataObjectTool.keepInventory(result, scope, super::awaitDiskExport, params);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        if (!"cloned".equals(resultString(response, "action")))
        {
            return result;
        }
        String warning = resultString(response, "warning");
        Map<String, String> hashes = new LinkedHashMap<>();
        response.getAsJsonObject("cloneModelHashes").entrySet()
            .forEach(entry -> hashes.put(entry.getKey(), entry.getValue().getAsString()));
        List<String> fqns = new ArrayList<>(hashes.keySet());
        if (!drainEstablished)
        {
            return CloneMetadataObjectTool.partialSet(fqns, "export completion is unobservable", warning, true)
                .toJson();
        }
        IProject project = com.ditrix.edt.mcp.server.utils.ProjectContext.of(
            resultString(response, TARGET_PROJECT_NAME)).project();
        String failure = CloneMetadataObjectTool.verifyCommittedClone(project, response, hashes,
            resultString(response, "configurationFile"), null, null,
            reason -> CloneMetadataObjectTool.partialSet(fqns, reason, warning, true).toJson());
        if (failure != null)
        {
            return failure;
        }
        response.remove("cloneModelHashes");
        response.remove("configurationFile");
        response.addProperty("persisted", true);
        return GsonProvider.toJson(response);
    }
}
