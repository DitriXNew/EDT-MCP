/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PROPERTY_ENTRIES_SCHEMA;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreparation.HolderChange;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceAddress;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Sets one or more properties of a metadata node (a top-level object or a member) addressed by a 1C
 * full-name FQN. Every property is VALIDATED before any write: an unknown / non-assignable property
 * is rejected with the list of assignable properties, and an out-of-range value (e.g. an enum value
 * that is not a valid literal) is rejected with the allowed values - so the error is actionable.
 * Replaces the former {@code set_metadata_property} (which set only Comment / Synonym).
 *
 * <p>Renaming is out of scope: setting the {@code name} property is refused with a pointer to
 * {@code rename_metadata_object}, because a Name change must cascade across all references.</p>
 */
public abstract class ModifyMetadataService extends AbstractMetadataWriteTool
{
    public static final String TOOL_NAME = "modify_metadata"; //$NON-NLS-1$

    static final String COMMON_FORM_MDCLASS_DISCOVERY_HINT =
        "The common form's own metadata properties are listed by get_metadata_details with " //$NON-NLS-1$
            + "assignable:true on the same FQN."; //$NON-NLS-1$

    /** The same guidance for an owned form, whose metadata object sits in its owner (issue #995). */
    public static final String OWNED_FORM_MDCLASS_DISCOVERY_HINT =
        "The form's own metadata properties (synonym, comment, usePurposes, ...) are listed by " //$NON-NLS-1$
            + "get_metadata_details with assignable:true on the same FQN."; //$NON-NLS-1$

    /**
     * Asks the destructive-consent gate. A test seam: the production default delegates to
     * {@link DestructiveConsentGate#getInstance()}, which stays a private static final singleton, while
     * a unit test substitutes a requester answering REJECT / TIMEOUT (or recording that it was never
     * asked at all) to prove the branch's dispatch. Mirrors the seam {@code DeleteMetadataTool} uses
     * (issue #295 review).
     */
    @FunctionalInterface
    public interface ConsentRequester
    {
        /**
         * @param toolName the gated tool's name
         * @param preview what the user is being asked to authorize
         * @return the verdict
         */
        ConsentDecision request(String toolName, ConsentPreview preview);
    }

    final ModificationConsent consent;

    /** Production instance: consent goes to the real gate. */
    public ModifyMetadataService()
    {
        this((tool, preview) -> DestructiveConsentGate.getInstance().requireConsent(tool, preview));
    }

    /**
     * Test seam constructor.
     *
     * @param consentRequester the consent source to use instead of the singleton gate
     */
    protected ModifyMetadataService(ConsentRequester consentRequester)
    {
        this.consent = new ModificationConsent(consentRequester);
    }

    protected static final String KEY_APPLIED = PropertyWriteOutcome.KEY_APPLIED;

    /** Output result key: whether the change was exported to disk. */
    protected static final String KEY_PERSISTED = PropertyWriteOutcome.KEY_PERSISTED;

    /**
     * Output result key: the event handlers a form item's KIND change took with it, each named
     * {@code "Event (Procedure)"} (issue #601) - the ones the new kind publishes no event for, plus
     * any that went with an ext-info node the new type pairs with nothing to replace. Reported only
     * when non-empty, like {@code demotedMainAttributes}: a change to something the caller did not
     * address. The BSL procedure is never touched, only the subscription.
     */
    public static final String KEY_REMOVED_EVENT_HANDLERS = "removedEventHandlers"; //$NON-NLS-1$
    /** The size defaults a field's retype set on its fresh ext-info, as {@code feature=value}. */
    public static final String KEY_INITIALIZED_EXT_INFO_DEFAULTS = "initializedExtInfoDefaults"; //$NON-NLS-1$

    /** Echoes the locale a localized property was actually written under (#298). */
    protected static final String KEY_LANGUAGE = LocalizedWriteReport.KEY_LANGUAGE;

    /** Locales IN USE that still have no value for a localized property just written (#298). */
    protected static final String KEY_LOCALES_MISSING = LocalizedWriteReport.KEY_LOCALES_MISSING;

    /** Set when a write targets a declared language the configuration's own synonym does not use. */
    protected static final String KEY_LOCALE_UNUSED = LocalizedWriteReport.KEY_LOCALE_UNUSED;

    /** Locales whose EXISTING text this call did not touch - they now describe the old value. */
    protected static final String KEY_LOCALES_STALE = LocalizedWriteReport.KEY_LOCALES_STALE;

    /** Output value for {@link McpKeys#ACTION}: the node was modified. */
    static final String VAL_MODIFIED = PropertyWriteOutcome.VAL_MODIFIED;
    static final String ERR_FORM_NOT_FOUND_PREFIX = FormStructuralEdit.ERR_FORM_NOT_FOUND_PREFIX;

    /** Payload / output key: the ROLE rights array. */
    protected static final String KEY_RIGHTS = "rights"; //$NON-NLS-1$

    /** Payload / output key: the ROLE RLS templates array. */
    protected static final String KEY_TEMPLATES = "templates"; //$NON-NLS-1$

    /** Payload / output key: the ROLE properties object. */
    protected static final String KEY_ROLE_PROPERTIES = "roleProperties"; //$NON-NLS-1$

    /** Payload / output key: the membership content array / counts object. */
    protected static final String KEY_CONTENT = "content"; //$NON-NLS-1$

    /** Payload / output key: the command-interface changes array / applied-counts object. */
    public static final String KEY_COMMANDS = "commands"; //$NON-NLS-1$

    /** Input schema of 'properties': the shared entry schema plus the optional control {@code state}. */
    protected static final String MODIFY_PROPERTY_ENTRIES_SCHEMA = PROPERTY_ENTRIES_SCHEMA.replace(
        "\"language\":{\"type\":\"string\"}", //$NON-NLS-1$
        "\"language\":{\"type\":\"string\"},\"state\":{\"type\":\"string\",\"enum\":" //$NON-NLS-1$
            + "[\"None\",\"Checked\",\"Extended\",\"Notify\"]}"); //$NON-NLS-1$

    /** Input schema of {@link #KEY_RIGHTS}: the members {@code RoleRightsWriter} reads. */
    protected static final String RIGHTS_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"object\":{\"type\":\"string\"},\"right\":{\"type\":\"string\"}," //$NON-NLS-1$
        + "\"value\":{\"type\":[\"boolean\",\"string\"],\"enum\":[true,false,\"set\",\"unset\",\"provided\"]}," //$NON-NLS-1$
        + "\"rls\":{\"type\":\"string\"},\"rlsFields\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}," //$NON-NLS-1$
        + "\"required\":[\"object\",\"right\"],\"additionalProperties\":false}}"; //$NON-NLS-1$

    /** Input schema of {@link #KEY_TEMPLATES}; a blank {@code op} means add, so the enum has no "". */
    protected static final String TEMPLATES_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"op\":{\"type\":\"string\",\"enum\":[\"add\",\"edit\",\"delete\"]},\"name\":{\"type\":\"string\"}," //$NON-NLS-1$
        + "\"condition\":{\"type\":\"string\"},\"fromRole\":{\"type\":\"string\"}," //$NON-NLS-1$
        + "\"fromProject\":{\"type\":\"string\"},\"fromName\":{\"type\":\"string\"}}," //$NON-NLS-1$
        + "\"required\":[\"name\"],\"additionalProperties\":false}}"; //$NON-NLS-1$

    /** Input schema of {@link #KEY_ROLE_PROPERTIES}. */
    protected static final String ROLE_PROPERTIES_SCHEMA = "{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"setForNewObjects\":{\"type\":\"boolean\"},\"setForAttributesByDefault\":{\"type\":\"boolean\"}," //$NON-NLS-1$
        + "\"independentRightsOfChildObjects\":{\"type\":\"boolean\"}},\"additionalProperties\":false}"; //$NON-NLS-1$

    /** Input schema of {@link #KEY_CONTENT}: the members the three membership writers read. */
    protected static final String CONTENT_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"op\":{\"type\":\"string\",\"enum\":[\"add\",\"remove\"]},\"metadata\":{\"type\":\"string\"}," //$NON-NLS-1$
        + "\"use\":{\"type\":\"string\",\"enum\":[\"Use\",\"DontUse\",\"Auto\"]}," //$NON-NLS-1$
        + "\"autoRecord\":{\"type\":\"string\",\"enum\":[\"Allow\",\"Deny\"]}}," //$NON-NLS-1$
        + "\"required\":[\"metadata\"],\"additionalProperties\":false}}"; //$NON-NLS-1$

    /** Input schema of {@link #KEY_COMMANDS}: the entry keys {@code CommandInterfaceSection} accepts. */
    protected static final String COMMANDS_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"command\":{\"type\":\"string\"},\"visible\":{\"type\":\"boolean\"}," //$NON-NLS-1$
        + "\"roles\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"role\":{\"type\":\"string\"}," //$NON-NLS-1$
        + "\"visible\":{\"type\":[\"boolean\",\"string\",\"null\"],\"enum\":[true,false,\"default\"]}}," //$NON-NLS-1$
        + "\"required\":[\"role\",\"visible\"],\"additionalProperties\":false}}," //$NON-NLS-1$
        + "\"mainSection\":{\"type\":\"string\",\"enum\":[\"add\",\"remove\"]," //$NON-NLS-1$
        + "\"description\":\"Main section only: add or remove stored placement/overrides.\"}," //$NON-NLS-1$
        + "\"group\":{\"type\":\"string\"},\"after\":{\"type\":\"string\"},\"before\":{\"type\":\"string\"}}," //$NON-NLS-1$
        + "\"required\":[\"command\"],\"additionalProperties\":false}}"; //$NON-NLS-1$

    /** Output key: what a command interface stores after a {@link #KEY_COMMANDS} change. */
    protected static final String KEY_STORED = "stored"; //$NON-NLS-1$

    protected static final String KEY_EXTENSION_STATE = "extensionState"; //$NON-NLS-1$

    protected static final String KEY_STATE_SWITCHED = "stateSwitched"; //$NON-NLS-1$

    /** Output key: the commands of {@link #KEY_COMMANDS} entries that changed nothing. */
    protected static final String KEY_UNCHANGED = "unchanged"; //$NON-NLS-1$

    /** How long a command-interface edit waits for EDT to finish recomputing the section. */
    private static final long COMMAND_INTERFACE_WAIT_MS = 15_000L;

    /** Shared BM bootstrap failure messages (java:S1192). */
    static final String ERR_NO_BM_MANAGER = "IBmModelManager not available"; //$NON-NLS-1$
    static final String ERR_NO_BM_MODEL = "BM model not available for project: "; //$NON-NLS-1$

    /** Output count key: members attached. */
    static final String KEY_ADDED = "added"; //$NON-NLS-1$

    /** Output count key: members detached. */
    static final String KEY_REMOVED = "removed"; //$NON-NLS-1$

    /** The form attribute's value-type feature / property alias. */
    static final String PROP_VALUE_TYPE = "valueType"; //$NON-NLS-1$
    /** The form-attribute flag that names the form's main data source. */
    static final String PROP_MAIN = "main"; //$NON-NLS-1$

    /** Confirmation-message prefix for a completed modify. */
    static final String MSG_MODIFIED_PREFIX = "Modified "; //$NON-NLS-1$

    /** Confirmation-message fragment before a removed count. */
    static final String MSG_REMOVED_COUNT = ", removed: "; //$NON-NLS-1$

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        ModifyArgs args = parseModifyArgs(params);
        if (args.error != null)
        {
            return args.error;
        }

        // Normalized BEFORE the context is resolved: the resolution refuses a type this project
        // kind cannot hold, and it has to do so ahead of the specialized dispatches below, which
        // resolve subsystems and XDTO packages through the Configuration - the BASE one for a
        // linked external-objects project (issue #309).
        String normFqn = MetadataTypeUtils.normalizeFqn(args.fqn);
        // A malformed subsystem chain is refused before the context (and its vendor-support lookup) is
        // resolved, for every payload - content as much as properties (issue #897).
        String malformedChain = ModificationTarget.malformedChainRefusal(normFqn);
        if (malformedChain != null)
        {
            return malformedChain;
        }
        WriteProject ctx = resolveWriteProject(args.projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }

        return new ModificationDispatch(this).dispatchModification(ctx, args, normFqn);
    }

    // ===== Section command interface (issue #666) ===================================================

    /**
     * Waits, off the UI thread, until EDT has recomputed the command interface a 'commands' change is
     * validated against - a content change made a moment earlier is not in it before that.
     */
    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        CommandInterfaceAddress address =
            CommandInterfaceAddress.parse(JsonUtils.extractStringArgument(params, "fqn")); //$NON-NLS-1$
        if (address == null || JsonArrayArguments.extractObjectArray(params, KEY_COMMANDS).isEmpty())
        {
            return null;
        }
        com.ditrix.edt.mcp.server.utils.ProjectContext project = com.ditrix.edt.mcp.server.utils.ProjectContext
            .of(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME));
        // A missing project is named by the regular resolution on the UI thread.
        if (!project.exists() || CommandInterfaceSupport.awaitComputed(project.project(), COMMAND_INTERFACE_WAIT_MS))
        {
            return null;
        }
        return "EDT is still computing the command interface of project '" + project.name() //$NON-NLS-1$
            + "', which a 'commands' change is validated against. Nothing was changed; retry in a few " //$NON-NLS-1$
            + "seconds."; //$NON-NLS-1$
    }

    /**
     * The property branch's pre-check verdict for an ALREADY-RESOLVED member - the body of
     * {@link FormRetypeCheck#formRetypePreflight}'s read, package-private so a unit test can drive the decision
     * itself without an EDT context.
     *
     * <p>It runs the SAME preparation the write runs ({@link FormMemberPreparation#prepareBatch}) and throws
     * the result away: every refusal that pass can produce is decided by the request and the current
     * model, never by the user's answer, so ALL of it belongs above the consent gate. Doing only part
     * of it here is exactly the defect the review found twice - the stranded-columns guard was lifted
     * while the {@code type} payload stayed below the gate, so an unbuildable type still raised a
     * destructive prompt and answered a consent denial instead of "Unknown type kind".</p>
     *
     * <p>The normalization report is a THROWAWAY: the write repeats the preparation with the real
     * one, and sharing it would report every renamed name twice.</p>
     *
     * @param scope the root reference targets resolve against
     * @param version the platform version the type payload is built for
     * @param member the resolved form member, or {@code null} when it does not exist
     * @param properties the requested property changes
     * @param normReport the caller's report - only its SETTING is used, via
     *            {@link MdNameNormalizer.Report#emptyCopy()}, so this pass reports nothing twice
     * @return a ready JSON error, {@code ""} for "do not prompt", or {@code null} to ask
     */
    public String formRetypeVerdict(MetadataScope scope, Version version, EObject member,
        List<JsonObject> properties, MdNameNormalizer.Report normReport)
    {
        return formRetypeVerdict(scope, version, member, properties, normReport, new ArrayList<>());
    }

    /**
     * {@link #formRetypeVerdict(MetadataScope, Version, EObject, List, MdNameNormalizer.Report)}
     * that also hands the PREPARED batch back. The pre-check has to know what the batch will leave
     * behind - a retype in the same call changes the very category the ext-info decision keys on -
     * and preparing it twice would report every normalized name twice.
     *
     * @param preparedOut filled with the prepared changes when the preparation succeeded
     */
    public String formRetypeVerdict(MetadataScope scope, Version version, EObject member, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        List<JsonObject> properties, MdNameNormalizer.Report normReport,
        List<HolderChange> preparedOut)
    {
        if (member == null)
        {
            return ""; //$NON-NLS-1$
        }
        try
        {
            preparedOut.addAll(
                prepareFormMemberChanges(scope, version, member, properties, normReport.emptyCopy()));
        }
        catch (FormValidationException e)
        {
            return FormValidationException.jsonOf(e);
        }
        return null;
    }

    /**
     * Validates every property of a form-model EObject (root or member) against the introspected
     * schema and builds the ordered list of {@link HolderChange}s to apply - each pairing a
     * {@link PreparedChange} with the
     * receiver it targets: the EObject itself for a direct feature, or a member's nested
     * {@code <extInfo>} holder for a layout / kind-specific property (a UsualGroup's grouping / united /
     * ... live under {@code <extInfo>}, not on the group element). Runs inside the BM write transaction
     * (called from the {@code writeEditableForm} callback) but performs NO model mutation itself - it
     * only reads the target's (and, when present, its extInfo's) schema and constructs the changes; a
     * structural-property guard or an invalid value throws {@link FormValidationException} BEFORE any
     * {@code eSet}, so the transaction rolls back with no partial mutation. The extInfo holder is
     * created (when absent) only at APPLY time by the caller, once every property has validated.
     */
    private List<HolderChange> prepareFormMemberChanges(MetadataScope scope, Version version, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        EObject member, List<JsonObject> properties, MdNameNormalizer.Report normReport)
    {
        return new FormMemberPreparation(this).prepareBatch(scope, version, member, properties, normReport, null);
    }

    /** Platform dependency seam shared with the property applier. */
    protected MetadataTypeBuilder.Result buildTypeDescription(JsonElement spec, Configuration config,
        MetadataScope scope, Version version, boolean extension, MetadataTypeBuilder.TypeTarget target)
    {
        return MetadataPropertyApplier.buildTypeDescription(spec, config, scope, version, extension, target);
    }

    /** Preserve the base tool's scoped access across preparation and BM writes. */
    static final class WriteProject
    {
        final ProjectContext context;
        final IProject project;
        final Configuration config;
        final MetadataScope scope;
        final String error;

        WriteProject(ProjectContext context)
        {
            this.context = context;
            project = context.project;
            config = context.config;
            scope = context.scope;
            error = context.error;
        }

        boolean hasError()
        {
            return context.hasError();
        }

        Version platformVersion()
        {
            return com.ditrix.edt.mcp.server.utils.ProjectContext.platformVersion(project);
        }

        MetadataScope preparationScope()
        {
            return AbstractMetadataWriteTool.preparationScope(context);
        }

        MetadataScope transactionScope(IBmTransaction tx)
        {
            return AbstractMetadataWriteTool.transactionScope(context, tx);
        }

        static <T> T readPreparation(IProject project, java.util.function.Supplier<T> work)
        {
            return AbstractMetadataWriteTool.readPreparation(project, work);
        }

        static String prepareWrite(IProject project,
            java.util.function.Supplier<java.util.function.Supplier<String>> preparation)
        {
            return AbstractMetadataWriteTool.prepareWrite(project, preparation);
        }

        static String failureMessage(Exception failure)
        {
            return unwrapCauseMessage(failure);
        }
    }

    WriteProject resolveWriteProject(String projectName, String fqn)
    {
        return new WriteProject(resolveProjectAndScope(projectName, fqn));
    }

    private static ModifyArgs parseModifyArgs(Map<String, String> params)
    {
        return ModificationRequest.parse(params);
    }

    String dispatchSubsystemContentPayload(ProjectContext context, String normFqn, ModifyArgs args)
    {
        return new SubsystemModification(this).dispatchContent(new WriteProject(context), normFqn, args);
    }
}
