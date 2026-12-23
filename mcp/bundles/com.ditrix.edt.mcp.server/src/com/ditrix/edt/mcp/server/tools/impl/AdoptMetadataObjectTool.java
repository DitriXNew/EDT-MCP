/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.sourceInRead;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects.chooseTarget;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects.projectKindRefusal;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects.sourceNotFound;

import java.util.Map;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptedUpdate;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionProjects.TargetChoice;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionService;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionSource;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/**
 * Adopts a base-configuration metadata object — or one of its members
 * (a form, an attribute, a tabular section, ...) — into a configuration EXTENSION, so
 * the extension can override / intercept it. This is the MCP counterpart of EDT's
 * "Add To Extension" (Alt+F3) for the OBJECT/metadata side; adopting BSL code/methods
 * (the {@code &Before/&After/&Around/&ChangeAndValidate} interceptors) is a separate,
 * deliberately-not-implemented concern.
 * <p>
 * The whole adopt+attach is performed by the platform service
 * {@link IModelObjectAdopter#adoptAndAttach(EObject, IExtensionProject, org.eclipse.core.runtime.IProgressMonitor)}:
 * its list overload joins the tool's global-context BM write task and creates the adopted copy with
 * {@code ObjectBelonging.ADOPTED}, attaches it by generated FQN, and - only when the extension root
 * keeps mapping by IDs and the platform version is above 8.3.14 - wires the
 * {@code extendedConfigurationObject} UUID link to the base object (by-ID mapping; otherwise the copy
 * is mapped by name, and the result says so, see {@link AdoptionMapping#byNameMappingNote}). This
 * tool resolves the source object and the target extension, calls that service, and then
 * force-exports the new {@code .mdo} (+ the extension's {@code Configuration.mdo}
 * registration) so the change survives a refresh / clean_project / EDT restart.
 * <p>
 * {@code action='status'} and {@code action='update'} work on an object that is already adopted: whether its copy
 * is behind its source, and EDT's own update of the copy from the source ({@link AdoptedUpdate}). They are modes
 * of this tool because EDT offers the update at the same place: "Add To Extension" on an adopted object asks
 * whether to update it.
 */
public class AdoptMetadataObjectTool extends AbstractMetadataWriteTool
{
    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished, WriteScope scope)
    {
        if (HostKind.current() != HostKind.HEADLESS
            || ToolResult.isErrorPayload(result)) return result;
        var response = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
        String extension = resultString(response, AdoptionResults.KEY_EXTENSION_PROJECT);
        for (String fqn : scope.exportedTopObjects(extension))
        {
            String[] parts = fqn.split("\\.");
            if (parts.length != 2 || MetadataTypeUtils.getConfigReferenceName(parts[0]) == null) continue;
            if (!drainEstablished || MetadataRegistration.verify(extension,
                "src/Configuration/Configuration.mdo", "Configuration", fqn)
                != MetadataRegistration.State.PRESENT)
            {
                return ToolResult.errorAfterMutation("Adoption changed extension '" + extension
                    + "', but Configuration.mdo does not confirm registration of '" + fqn
                    + "' on disk. Run resync_to_disk and inspect the extension before retrying or committing.")
                    .put("fqn", fqn).put(AdoptionResults.KEY_EXTENSION_PROJECT, extension).toJson();
            }
        }
        return result;
    }

    private static final String INCLUDE_REFERENCED_PICTURES = "includeReferencedPictures"; //$NON-NLS-1$
    private static final String EXTENSION_PROJECT_NAME = "extensionProjectName"; //$NON-NLS-1$
    public static final String NAME = "adopt_metadata_object"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Add a base-configuration object or member to an extension for customization (action='adopt'), or " //$NON-NLS-1$
            + "bring an adopted copy up to date with its changed source: call action='status' first to see what " //$NON-NLS-1$
            + "differs, then action='update' to apply it. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('adopt_metadata_object')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "The BASE configuration EDT project that owns the object (NOT the extension) (required)", //$NON-NLS-1$
                true)
            .stringProperty("fqn", //$NON-NLS-1$
                "Full-name FQN of the object or member to adopt (required), e.g. 'Catalog.Products', " //$NON-NLS-1$
                    + "'Catalog.Products.Attribute.Weight', 'Catalog.Products.Form.ItemForm'", //$NON-NLS-1$
                true)
            .stringProperty(EXTENSION_PROJECT_NAME,
                "Target extension EDT project name; REQUIRED only when more than one extension extends " //$NON-NLS-1$
                    + "the configuration (otherwise the single extension is used automatically)") //$NON-NLS-1$
            .booleanProperty(INCLUDE_REFERENCED_PICTURES,
                "Adopt referenced CommonPicture dependencies; forms only, default false") //$NON-NLS-1$
            .enumProperty(McpKeys.ACTION,
                "Default adopt. status: is the adopted copy behind its source (read-only); update: refresh the " //$NON-NLS-1$
                    + "adopted copy from its source", //$NON-NLS-1$
                ACTION_ADOPT, AdoptedUpdate.STATUS, AdoptedUpdate.UPDATE)
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'adopted' or 'alreadyAdopted'; 'status' or 'updated' for those actions") //$NON-NLS-1$
            .stringProperty("fqn", "FQN of the adopted object in the extension") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(AdoptionResults.KEY_EXTENSION_PROJECT, "The extension the object was adopted into") //$NON-NLS-1$
            .stringProperty(AdoptionResults.KEY_OBJECT_BELONGING, "ADOPTED (the object is now an adopted copy)") //$NON-NLS-1$
            .booleanProperty(AdoptionResults.KEY_PERSISTED, //$NON-NLS-1$
                "Whether the platform accepted a save task for the change. The tool then waits for the " //$NON-NLS-1$
                    + "export queue of the EXTENSION project to drain before answering, so a success normally " //$NON-NLS-1$
                    + "means the write has already run - but that establishes the queue is empty, not that " //$NON-NLS-1$
                    + "the bytes are correct (a platform-side write failure is logged inside EDT), and the " //$NON-NLS-1$
                    + "wait is skipped where the export state cannot be observed", false) //$NON-NLS-1$
            .objectProperty("dependencies", "Form dependencies when includeReferencedPictures=true", JsonSchemaBuilder.object() //$NON-NLS-1$ //$NON-NLS-2$
                .objectProperty("commonPictures", "Referenced common pictures", JsonSchemaBuilder.object() //$NON-NLS-1$ //$NON-NLS-2$
                    .stringArrayProperty("found", "Canonical picture FQNs referenced by the form", true) //$NON-NLS-1$ //$NON-NLS-2$
                    .stringArrayProperty("adopted", "Picture FQNs newly adopted by this call", true) //$NON-NLS-1$ //$NON-NLS-2$
                    .stringArrayProperty("alreadyPresent", "Picture FQNs already present in the extension", true) //$NON-NLS-1$ //$NON-NLS-2$
                    .stringArrayProperty("unresolved", "Unreadable content or picture references that could not be adopted", true), //$NON-NLS-1$ //$NON-NLS-2$
                    true), false)
            .booleanProperty("formAdopted", "Whether the form is observed as adopted after a platform failure") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .stringArrayProperty(AdoptionResults.KEY_CASCADED_OBJECTS,
                "Additional metadata top objects added by EDT, excluding the requested object's implicit " //$NON-NLS-1$
                    + "owner/parent chain; sorted FQNs, capped at 100; absent when none were added") //$NON-NLS-1$
            .integerProperty(AdoptionResults.KEY_CASCADED_COUNT,
                "Total additional top objects added, including those beyond cascadedObjects' cap; absent when zero") //$NON-NLS-1$
            .enumProperty(AdoptionResults.KEY_CASCADE_ATTRIBUTION,
                "Present as 'unavailable' when adoption committed but its cascade could not be determined", //$NON-NLS-1$
                "unavailable") //$NON-NLS-1$
            .stringProperty(AdoptionResults.KEY_WARNING,
                "Post-commit cascade attribution warning; inspect the extension instead of retrying adoption") //$NON-NLS-1$
            .stringProperty(AdoptedUpdate.KEY_KIND, "status/update: what kind of object the address names") //$NON-NLS-1$
            .booleanProperty(AdoptedUpdate.KEY_UPDATABLE, "status: whether EDT can update the adopted copy") //$NON-NLS-1$
            .enumProperty(AdoptedUpdate.KEY_STALENESS,
                "status/update: whether the adopted copy matches its source; notTracked when EDT keeps no copy of " //$NON-NLS-1$
                    + "the source for this kind", //$NON-NLS-1$
                AdoptedUpdate.UP_TO_DATE, AdoptedUpdate.BEHIND, AdoptedUpdate.NOT_TRACKED)
            .integerProperty(AdoptedUpdate.KEY_DIFFERENCE_COUNT, "status: how many differences there are") //$NON-NLS-1$
            .objectArrayProperty(AdoptedUpdate.KEY_DIFFERENCES,
                "status: up to 50 differences {path, change, source, base}; change is added, removed, changed " //$NON-NLS-1$
                    + "or reordered, source is the current source, base the copy kept at adoption") //$NON-NLS-1$
            .integerProperty(AdoptedUpdate.KEY_APPLIED_COUNT, "update: how many differences the update addressed") //$NON-NLS-1$
            .objectArrayProperty(AdoptedUpdate.KEY_APPLIED,
                "update: up to 50 of the differences found before the update, shaped like differences") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE,
                "Present when the object was already adopted, and when the adopted copy carries no " //$NON-NLS-1$
                    + "extendedConfigurationObject link, so it is mapped to the base by name rather than by ID (it " //$NON-NLS-1$
                    + "says the likely reason and, where it can, how to change it)") //$NON-NLS-1$
            .build();
    }

    private static final String ACTION_ADOPT = "adopt"; //$NON-NLS-1$

    /** How long an update waits for the extension's pending export: EDT's form merge reads the stored copy from disk. */
    private static final long EXPORT_SETTLE_MS = 15_000L;

    /** How long a caller waits for an update's UI-thread work, whatever that thread is dispatching meanwhile. */
    static final long UPDATE_BOUND_MS = ServerTiming.CLIENT_ANSWER_BUDGET_MS;

    @Override
    protected long uiThreadBoundMs(Map<String, String> params)
    {
        return isUpdate(params) ? UPDATE_BOUND_MS : super.uiThreadBoundMs(params);
    }

    @Override
    protected String uiThreadBoundError(Map<String, String> params, long timeoutMs, BoundedJob.Outcome outcome)
    {
        if (isUpdate(params) && (outcome == BoundedJob.Outcome.TIMED_OUT || outcome == BoundedJob.Outcome.INTERRUPTED))
        {
            return ToolResult.error(AdoptedUpdate.timeoutText(Math.max(1L, Math.round(timeoutMs / 1000.0)))).toJson();
        }
        return super.uiThreadBoundError(params, timeoutMs, outcome);
    }

    private static boolean isUpdate(Map<String, String> params)
    {
        return AdoptedUpdate.UPDATE.equals(AdoptedUpdate.action(JsonUtils.extractStringArgument(params, McpKeys.ACTION)));
    }

    @Override
    protected boolean mutatingCall(Map<String, String> params)
    {
        return !AdoptedUpdate.STATUS.equals(AdoptedUpdate.action(JsonUtils.extractStringArgument(params, McpKeys.ACTION)));
    }

    @Override
    protected boolean reportsWrittenObjectMarkers(Map<String, String> params)
    {
        return AdoptedUpdate.UPDATE.equals(AdoptedUpdate.action(JsonUtils.extractStringArgument(params, McpKeys.ACTION)));
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        String refusal = actionRefusal(params);
        if (refusal != null)
        {
            return refusal;
        }
        refusal = ReferencedTopObjects.memberOperationRefusal(NAME, JsonUtils.extractStringArgument(params, "fqn")); //$NON-NLS-1$
        if (refusal != null || !AdoptedUpdate.UPDATE.equals(
            AdoptedUpdate.action(JsonUtils.extractStringArgument(params, McpKeys.ACTION))))
        {
            return refusal;
        }
        return pendingExportRefusal(params);
    }

    /** The refusal for an unknown action or an option the action does not take, or {@code null}. */
    static String actionRefusal(Map<String, String> params)
    {
        String raw = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
        String action = AdoptedUpdate.action(raw);
        if (action == null)
        {
            return "Unknown action '" + raw + "'. Use 'adopt' (the default), 'status' or 'update'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!ACTION_ADOPT.equals(action) && JsonUtils.extractBooleanArgument(params, INCLUDE_REFERENCED_PICTURES, false))
        {
            return "includeReferencedPictures applies to action='adopt' only. Omit it for action='" + action + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * Off the UI thread: an update waits, bounded, until the extension's earlier changes are on disk, and refuses
     * unless that is observed - EDT's form merge reads its common ancestor from the stored base copy on disk.
     */
    private String pendingExportRefusal(Map<String, String> params)
    {
        String extension = extensionToSettle(params);
        if (extension == null)
        {
            return null; // the main path names the problem
        }
        BuildUtils.DiskExportState state = exportProbe().waitForDiskExport(extension, EXPORT_SETTLE_MS);
        if (state == BuildUtils.DiskExportState.DRAINED)
        {
            return null;
        }
        if (state == BuildUtils.DiskExportState.PENDING)
        {
            return AdoptedUpdate.notBegun("extension '" + extension + "' is still writing earlier changes to disk, " //$NON-NLS-1$ //$NON-NLS-2$
                + "and EDT's update reads the adopted form's stored base copy from disk") + " " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.RETRY_SAME_CALL + " once list_projects reports the extension ready."; //$NON-NLS-1$
        }
        return AdoptedUpdate.notBegun("it could not be confirmed that extension '" + extension //$NON-NLS-1$
            + "' has written its earlier changes to disk, and EDT's update reads the adopted form's stored base copy " //$NON-NLS-1$
            + "from disk") + " " + McpConstants.RETRY_SAME_CALL_LATER //$NON-NLS-1$ //$NON-NLS-2$
            + " If this persists, run resync_to_disk on the extension first."; //$NON-NLS-1$
    }

    /** Test seam: the extension an update writes into, or {@code null} when the main path will refuse anyway. */
    String extensionToSettle(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        com.ditrix.edt.mcp.server.utils.ProjectContext base = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        IV8ProjectManager v8pm = EdtAccess.projects().getV8ProjectManager();
        if (!base.exists() || v8pm == null)
        {
            return null;
        }
        TargetChoice choice = chooseTarget(v8pm.getProjects(IExtensionProject.class), base.project(), projectName,
            JsonUtils.extractStringArgument(params, EXTENSION_PROJECT_NAME));
        return choice.error() != null ? null : choice.target().getProject().getName();
    }

    /** Test seam: how the extension's export queue is observed. */
    WriteExportBarrier.Environment exportProbe()
    {
        return WriteExportBarrier.PLATFORM;
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params) throws Exception
    {
        String argErr = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (argErr != null)
        {
            return argErr;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        String extensionProjectName = JsonUtils.extractStringArgument(params, EXTENSION_PROJECT_NAME);
        boolean includeReferencedPictures = JsonUtils.extractBooleanArgument(params, INCLUDE_REFERENCED_PICTURES, false);
        String actionRefusal = actionRefusal(params);
        if (actionRefusal != null)
        {
            return ToolResult.error(actionRefusal).toJson();
        }
        String action = AdoptedUpdate.action(JsonUtils.extractStringArgument(params, McpKeys.ACTION));
        if (includeReferencedPictures && !isFormFqn(fqn))
        {
            return ToolResult.error("includeReferencedPictures=true requires a form FQN, got '" + fqn //$NON-NLS-1$
                + "'. Use CommonForm.Name or Type.Object.Form.Name, or omit includeReferencedPictures.").toJson(); //$NON-NLS-1$
        }
        String memberRefusal = ReferencedTopObjects.memberOperationRefusal(NAME, fqn);
        if (memberRefusal != null)
        {
            return ToolResult.error(memberRefusal).toJson();
        }

        ProjectContext ctx = resolveProjectAndConfig(projectName);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        String projectKindError = projectKindRefusal(ctx.scope, projectName);
        if (projectKindError != null)
        {
            return ToolResult.error(projectKindError).toJson();
        }

        if (!ACTION_ADOPT.equals(action))
        {
            return statusOrUpdate(ctx, projectName, fqn, extensionProjectName, action);
        }
        return adopt(ctx, projectName, fqn, extensionProjectName, includeReferencedPictures);
    }

    private String statusOrUpdate(ProjectContext ctx, String projectName, String fqn, String extensionProjectName,
        String action)
    {
        TargetAndAdopter resolved = targetAndAdopter(ctx, projectName, extensionProjectName);
        if (resolved.error() != null)
        {
            return resolved.error();
        }
        IExtensionProject target = resolved.target();
        IModelObjectAdopter adopter = resolved.adopter();
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        if (AdoptedUpdate.STATUS.equals(action))
        {
            return AdoptedUpdate.statusAnswer(ctx.project, () -> preparationScope(ctx), normFqn, target, adopter);
        }
        String extensionReload = ProjectStateChecker.checkoutReloadErrorOrNull(target.getProject());
        if (extensionReload != null)
        {
            return ToolResult.error(extensionReload).toJson();
        }
        return AdoptedUpdate.updateAnswer(ctx.project, () -> preparationScope(ctx), normFqn, target, adopter);
    }

    private String adopt(ProjectContext ctx, String projectName, String fqn, String extensionProjectName,
        boolean includeReferencedPictures) throws Exception
    {
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        // Resolve the source - a subsystem by its chain, a form, any other top object or member -
        // through the one dispatch the vendor-support guard judges an address with, together with
        // the address every result below names it by (for a subsystem, its chain as list_subsystems
        // prints it).
        AdoptionSource source = readPreparation(ctx.project, () -> AdoptionSource.resolve(preparationScope(ctx), normFqn));
        if (source == null)
        {
            return ToolResult.error(sourceNotFound(normFqn)).toJson();
        }

        TargetAndAdopter resolved = targetAndAdopter(ctx, projectName, extensionProjectName);
        if (resolved.error() != null)
        {
            return resolved.error();
        }
        IExtensionProject target = resolved.target();
        IModelObjectAdopter adopter = resolved.adopter();

        if (!readPreparation(ctx.project, () -> adopter.isAdoptable(sourceInRead(ctx.project, source.fqn, source.object))))
        {
            return AdoptionResults.notAdoptableError(source);
        }

        // The write gate asked about projectName - the BASE; the adoption writes into the EXTENSION, and one this server
        // just switched still holds the previous branch's model (#922).
        String extensionReload = ProjectStateChecker.checkoutReloadErrorOrNull(target.getProject());
        if (extensionReload != null)
        {
            return ToolResult.error(extensionReload).toJson();
        }

        return AdoptionService.adopt(ctx.project, ctx.scope, () -> preparationScope(ctx), source, target,
            adopter, includeReferencedPictures);
    }

    /** The target extension and EDT's adopter, or the error JSON that names what is missing. */
    private record TargetAndAdopter(IExtensionProject target, IModelObjectAdopter adopter, String error)
    {
    }

    private static TargetAndAdopter targetAndAdopter(ProjectContext ctx, String projectName, String extensionProjectName)
    {
        // The configuration extensions whose parent is this config project.
        IV8ProjectManager v8pm = EdtAccess.projects().getV8ProjectManager();
        if (v8pm == null)
        {
            return new TargetAndAdopter(null, null, ToolResult.error("V8 project manager not available").toJson()); //$NON-NLS-1$
        }
        TargetChoice choice = chooseTarget(v8pm.getProjects(IExtensionProject.class), ctx.project, projectName,
            extensionProjectName);
        if (choice.error() != null)
        {
            return new TargetAndAdopter(null, null, ToolResult.error(choice.error()).toJson());
        }
        IModelObjectAdopter adopter = ServiceAccess.get(IModelObjectAdopter.class);
        if (adopter == null)
        {
            return new TargetAndAdopter(null, null, ToolResult.error("Model object adopter service not available " //$NON-NLS-1$
                + "(the md.extension bundle may be inactive).").toJson()); //$NON-NLS-1$
        }
        return new TargetAndAdopter(choice.target(), adopter, null);
    }

    /** Validate the address before any project/model work; type tokens are bilingual. */
    static boolean isFormFqn(String fqn)
    {
        String normalized = MetadataTypeUtils.normalizeFqn(fqn);
        String[] parts = normalized == null ? new String[0] : normalized.split("\\.", -1); //$NON-NLS-1$
        return parts.length == 2 && "CommonForm".equals(parts[0]) && !parts[1].isEmpty() //$NON-NLS-1$
            || parts.length == 4 && MetadataTypeUtils.toEnglishSingular(parts[0]) != null
                && MetadataTypeUtils.resolveNestedKind(parts[2]) != null
                && "Form".equals(MetadataTypeUtils.resolveNestedKind(parts[2]).getEnglish()) //$NON-NLS-1$
                && MetadataTypeUtils.typeCanContain(parts[0], "forms") //$NON-NLS-1$
                && !parts[0].isEmpty()
                && !parts[1].isEmpty() && !parts[3].isEmpty();
    }
}
