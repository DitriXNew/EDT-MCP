/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;

import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.CreateTarget;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Creates a metadata node addressed by a 1C full-name FQN: a top-level object
 * ({@code Catalog.Products}) or a subordinate member
 * ({@code Catalog.Products.Attribute.Weight}, {@code InformationRegister.Prices.Dimension.Product},
 * {@code Enum.Colors.EnumValue.Red}). Unifies the former {@code create_metadata_object} (top-level)
 * and {@code add_metadata_attribute} (member) tools behind one FQN-addressed surface.
 */
public abstract class CreateMetadataService extends AbstractMetadataWriteTool
{
    public static final String TOOL_NAME = "create_metadata"; //$NON-NLS-1$

    /** Canonical English singular type name for the CommonModule object. */
    static final String TYPE_COMMON_MODULE = "CommonModule"; //$NON-NLS-1$

    /** Canonical English singular type name for the XDTOPackage object. */
    static final String TYPE_XDTO_PACKAGE = "XDTOPackage"; //$NON-NLS-1$

    /** Schema / param key: extension event call type. */
    protected static final String KEY_CALL_TYPE = "callType"; //$NON-NLS-1$

    /** Schema / param key: stale-intent precondition guard. */
    protected static final String KEY_EXPECTED_NOT_EXISTS = "expectedNotExists"; //$NON-NLS-1$

    /** Schema / param key: register the new form as the owner's default form. */
    protected static final String KEY_SET_AS_DEFAULT = "setAsDefault"; //$NON-NLS-1$

    /** Schema / param key: generate content for the selected form purpose. */
    protected static final String KEY_GENERATE_CONTENT = "generateContent"; //$NON-NLS-1$
    protected static final String KEY_FORM_TYPE = "formType"; //$NON-NLS-1$

    /** Schema / param key: the owner attribute names to render as bound fields on a generated form. */
    protected static final String KEY_OBJECT_FIELDS = "objectFields"; //$NON-NLS-1$

    /** Schema / param key: CommonModule kind selector. */
    protected static final String KEY_COMMON_MODULE_KIND = "commonModuleKind"; //$NON-NLS-1$

    /** Schema / param key: XDTOPackage target namespace. */
    protected static final String KEY_TARGET_NAMESPACE = "targetNamespace"; //$NON-NLS-1$

    /** Output key: whether the change was exported to disk. */
    protected static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$

    /** Output key: names of the optional attributes applied (XDTO member create only). */
    protected static final String KEY_APPLIED = "applied"; //$NON-NLS-1$

    /** Locales IN USE that still have no value for the localized property just written (#298). */
    protected static final String KEY_LOCALES_MISSING = "localesMissing"; //$NON-NLS-1$

    /** Set when the write targets a declared language the configuration's own synonym does not use. */
    protected static final String KEY_LOCALE_UNUSED = "localeUnusedInConfiguration"; //$NON-NLS-1$

    /** Property / output key: the synonym display name. */
    protected static final String KEY_SYNONYM = "synonym"; //$NON-NLS-1$

    /** Property / output key: the language code. */
    protected static final String KEY_LANGUAGE = "language"; //$NON-NLS-1$

    /** Property entry key: the property value. */
    static final String KEY_VALUE = "value"; //$NON-NLS-1$

    /** Output value: the action a successful create reports. */
    static final String VAL_CREATED = "created"; //$NON-NLS-1$

    /** Error: required EDT services are not available. */
    static final String ERR_SERVICES_UNAVAILABLE = "Required EDT services not available"; //$NON-NLS-1$

    /** Error: the service that names a form's content object is unavailable. */
    static final String ERR_NO_FQN_GENERATOR =
        "ITopObjectFqnGenerator not available (needed to attach the content form under its " //$NON-NLS-1$
            + "canonical FQN)"; //$NON-NLS-1$

    /** Error: the service that registers a role's rights model is unavailable. */
    static final String ERR_NO_ROLE_FQN_GENERATOR =
        "The role was not created because ITopObjectFqnGenerator is not available. The generator " //$NON-NLS-1$
            + "is needed to register the role's rights model under its canonical FQN; without that " //$NON-NLS-1$
            + "model, the role would be invalid for the configurator and an incremental " //$NON-NLS-1$
            + "configuration load would fail for the whole configuration."; //$NON-NLS-1$

    /** Error prefix: could not resolve the V8 project. */
    static final String ERR_NO_V8_PROJECT = "Could not resolve V8 project for: "; //$NON-NLS-1$

    /** Error prefix: BM model not available for the project. */
    static final String ERR_NO_BM_MODEL = "BM model not available for project: "; //$NON-NLS-1$

    /** Error: a properties entry is missing a non-empty name. */
    static final String ERR_PROPERTY_NEEDS_NAME =
        "Each entry in 'properties' needs a non-empty 'name'."; //$NON-NLS-1$

    /** Error prefix: a property name is not supported. */
    static final String ERR_PROPERTY_PREFIX = "Property '"; //$NON-NLS-1$

    protected String executeCreate(Map<String, String> params)
    {
        return new CreationRequest(new Session()).executeCreate(params);
    }

    /**
     * The refusal for a member FQN whose PARENT exists but whose KIND that parent does not have.
     *
     * <p>The generic "cannot resolve a create target" reads as "check your spelling" and sends the
     * caller round the same loop; an {@code ExternalDataProcessor} simply has no {@code commands}
     * collection, and no re-spelling will produce one (issue #309). Naming the kinds the resolved
     * owner really has turns a dead end into the next step - and it is read off the model, so it
     * is right for every type, not just this one.</p>
     *
     * @param scope the resolution root
     * @param normFqn the normalized FQN
     * @return the ready-to-return JSON error, or {@code null} when this is not the failing case
     */
    static String unsupportedChildKindRefusal(MetadataScope scope, String normFqn)
    {
        // create_metadata requires fqn, so its normalized address is never null here.
        String[] parts = Objects.requireNonNull(normFqn).split("\\."); //$NON-NLS-1$
        if (parts.length < 4 || !MetadataNodeResolver.isValidArity(parts.length))
        {
            return null;
        }
        String ownerFqn = String.join(".", java.util.Arrays.copyOf(parts, parts.length - 2)); //$NON-NLS-1$
        MetadataNodeResolver.MetadataNode owner = MetadataNodeResolver.resolveExisting(scope, ownerFqn);
        if (owner == null || owner.object == null)
        {
            // The parent itself is missing: that is the generic message's case, not this one.
            return null;
        }
        List<String> kinds = MetadataNodeResolver.childKindsFor(owner.object);
        String kindToken = parts[parts.length - 2];
        if (kinds.stream().anyMatch(kind -> MetadataNodeResolver.featureNameForKind(kind)
            .equals(MetadataNodeResolver.featureNameForKind(kindToken))))
        {
            return null;
        }
        return ToolResult.error("'" + owner.object.eClass().getName() + " '" + owner.object.getName() //$NON-NLS-1$ //$NON-NLS-2$
            + "' has no '" + kindToken + "' members. It accepts: " //$NON-NLS-1$ //$NON-NLS-2$
            + (kinds.isEmpty() ? "no member kinds at all" : String.join(", ", kinds)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". A form is addressed separately as '" + ownerFqn + ".Form.<Name>'; see " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details for what this object already has.").toJson(); //$NON-NLS-1$
    }

    /** The actionable fallback for a missing create owner or an unknown target shape. */
    public static String createTargetNotFound(String fqn, String addressingHint)
    {
        return ToolResult.error("Cannot resolve a create target for FQN '" + fqn + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use 'Type.Name' for a top object or 'Type.Name.Kind.Name' for a member " //$NON-NLS-1$
                + "(Kind = Attribute/TabularSection/Dimension/Resource/EnumValue/Command or a " //$NON-NLS-1$
                + "type-specific child such as AccountingFlag/AddressingAttribute/Column or " //$NON-NLS-1$
                + "Table/Field/Function (ExternalDataSource); see " //$NON-NLS-1$
                + "get_tool_guide('create_metadata') for the full list). The parent must already " //$NON-NLS-1$
                + "exist; use get_metadata_objects to check." + addressingHint)
                .toJson();
    }

    /** Dispatch seam: a non-containment collection must attach a new BM top before linking it. */
    public static boolean isReferencedTopTarget(CreateTarget target)
    {
        return !target.topLevel && ReferencedTopObjects.isReferencedTopCollection(target.feature);
    }

    /** The supported, parsed properties. */
    public static final class Props
    {
        /** Every {@code synonym} entry, each with its own language (issue #1401). */
        public final CreationSynonyms synonyms = new CreationSynonyms();
        public String comment;
        public TemplateType templateType;
        /** The resolved {@code templateFile} a new AddIn or BinaryData template copies in, or null. */
        public java.nio.file.Path templateFile;
        public Integer insertPosition;
        /** A new Report / ExternalReport template becomes the report's main data composition schema. */
        public boolean setAsDefault;
        /** The create targets a template, so a refused 'type' points at 'templateType'. */
        public boolean templateTarget;
        /**
         * The properties of a SUBSYSTEM create beyond synonym / comment, set by modify_metadata's own rules
         * at creation (issue #930); empty for every other kind, which refuses them by name.
         */
        public final List<JsonObject> writerProperties = new ArrayList<>();
        /** {@link #writerProperties} as modify_metadata prepared them, applied in the creating transaction. */
        public final List<MetadataPropertyApplier.PreparedChange> writerChanges = new ArrayList<>();
    }

    /**
     * The refusal of a {@code properties} argument that is present but not an array of {name, value} objects
     * ({@link JsonArrayArguments#objectArrayShapeError}), or {@code null}: such an argument was read as "no properties",
     * and the object was created without them (issue #930). Package-visible for tests.
     *
     * @param params the raw arguments
     * @return the refusal JSON, or {@code null}
     */
    public static String propertiesShapeRefusal(Map<String, String> params)
    {
        String shape = JsonArrayArguments.objectArrayShapeError(params, "properties"); //$NON-NLS-1$
        return shape == null ? null : ToolResult.error(shape + " Nothing was created.").toJson(); //$NON-NLS-1$
    }

    public static String prepareWriterChanges(IProject project, MetadataScope scope, Configuration config, Version version, // NOSONAR the modify preparation's context, passed through as is
        EClass eClass, Props props, MdNameNormalizer.Report normReport, boolean isExtensionProject)
    {
        return CreationProperties.prepareWriterChanges(project, scope, config, version, eClass, props, normReport,
            isExtensionProject);
    }

    public String parseProperties(List<JsonObject> properties, Props out,
        MdNameNormalizer.Report normReport, boolean writerAccepted)
    {
        return CreationProperties.parseProperties(properties, out, normReport, writerAccepted);
    }

    static String asString(JsonElement el)
    {
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    /**
     * Immutable description of a successfully created mdclass node, grouping the success-result
     * inputs so {@link Session#success(SuccessInfo, String)} takes one holder instead of a long argument list.
     */
    static final class SuccessInfo
    {
        final String fqn;
        final EClass kind;
        final String name;
        final boolean persisted;
        final Props props;
        /** The synonyms written, code to text; empty when none. */
        final Map<String, String> synonyms;
        /** Declared locales with no synonym yet; {@code null} when no synonym was written. */
        final List<String> localesMissing;
        /** Whether the synonym went to a declared language the configuration itself does not use. */
        final boolean localeUnused;
        /** Type-specific options to echo back; {@code null} for a member create. */
        final TypeSpecific typeSpecific;
        final MdNameNormalizer.Report normReport;

        SuccessInfo(String fqn, EClass kind, String name, boolean persisted, Props props, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Map<String, String> synonyms, List<String> localesMissing, boolean localeUnused,
            TypeSpecific typeSpecific, MdNameNormalizer.Report normReport)
        {
            this.localesMissing = localesMissing;
            this.localeUnused = localeUnused;
            this.fqn = fqn;
            this.kind = kind;
            this.name = name;
            this.persisted = persisted;
            this.props = props;
            this.synonyms = synonyms == null ? Map.of() : synonyms;
            this.typeSpecific = typeSpecific;
            this.normReport = normReport;
        }
    }

    /**
     * Standards-compliant CommonModule kinds. Each kind corresponds to a flag combination that the
     * EDT {@code common-module-type} validator accepts. The validator compares the eight flag
     * features against a fixed set of canonical combinations and reports a BLOCKER issue when none
     * matches, so the tool must pick exactly one of those combinations rather than an arbitrary
     * subset.
     */
    public enum CommonModuleKind
    {
        /** Server-side module (the default): client ordinary + external connection + server. */
        SERVER("Server"), //$NON-NLS-1$
        /** Server module callable from the client (server call). */
        SERVER_CALL("ServerCall"), //$NON-NLS-1$
        /** Managed-application client module. */
        CLIENT_MANAGED("ClientManaged"), //$NON-NLS-1$
        /** Ordinary-application client module. */
        CLIENT_ORDINARY("ClientOrdinary"), //$NON-NLS-1$
        /** Combined client and server module. */
        CLIENT_SERVER("ClientServer"), //$NON-NLS-1$
        /** Global client module (its exports are available without the module prefix). */
        GLOBAL("Global"); //$NON-NLS-1$

        private final String token;

        CommonModuleKind(String token)
        {
            this.token = token;
        }

        public String token()
        {
            return token;
        }

        static CommonModuleKind fromToken(String value)
        {
            for (CommonModuleKind k : values())
            {
                if (k.token.equalsIgnoreCase(value))
                {
                    return k;
                }
            }
            return null;
        }

        static String quotedList()
        {
            StringBuilder sb = new StringBuilder();
            for (CommonModuleKind k : values())
            {
                if (sb.length() > 0)
                {
                    sb.append(", "); //$NON-NLS-1$
                }
                sb.append('\'').append(k.token).append('\'');
            }
            return sb.toString();
        }
    }

    /**
     * Resolved, validator-approved flag combination for a new CommonModule. Built from the
     * {@code commonModuleKind} plus the {@code serverCall}, {@code privileged} and
     * {@code returnValuesReuse} modifiers. Every combination produced here is one of the canonical
     * combinations recognized by the {@code common-module-type} check, so a freshly created module
     * never raises that warning.
     */
    public static final class CommonModuleFlags
    {
        public final CommonModuleKind kind;
        public final boolean clientManagedApplication;
        public final boolean clientOrdinaryApplication;
        public final boolean server;
        public final boolean serverCall;
        public final boolean externalConnection;
        public final boolean global;
        public final boolean privileged;
        public final ReturnValuesReuse returnValuesReuse;

        /**
         * Immutable bundle of the eight CommonModule flag features, in the canonical order
         * clientManaged, clientOrdinary, server, serverCall, externalConnection, global, privileged,
         * reuse. Groups them into a single value so the {@link CommonModuleFlags} constructor takes
         * one holder instead of a long boolean argument list.
         */
        public static final class FlagSet
        {
            public final boolean clientManagedApplication;
            public final boolean clientOrdinaryApplication;
            public final boolean server;
            public final boolean serverCall;
            public final boolean externalConnection;
            public final boolean global;
            public final boolean privileged;
            public final ReturnValuesReuse returnValuesReuse;

            public FlagSet(boolean clientManagedApplication, boolean clientOrdinaryApplication, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                boolean server, boolean serverCall, boolean externalConnection, boolean global,
                boolean privileged, ReturnValuesReuse returnValuesReuse)
            {
                this.clientManagedApplication = clientManagedApplication;
                this.clientOrdinaryApplication = clientOrdinaryApplication;
                this.server = server;
                this.serverCall = serverCall;
                this.externalConnection = externalConnection;
                this.global = global;
                this.privileged = privileged;
                this.returnValuesReuse = returnValuesReuse;
            }
        }

        CommonModuleFlags(CommonModuleKind kind, FlagSet flags)
        {
            this.kind = kind;
            this.clientManagedApplication = flags.clientManagedApplication;
            this.clientOrdinaryApplication = flags.clientOrdinaryApplication;
            this.server = flags.server;
            this.serverCall = flags.serverCall;
            this.externalConnection = flags.externalConnection;
            this.global = flags.global;
            this.privileged = flags.privileged;
            this.returnValuesReuse = flags.returnValuesReuse;
        }

        public void applyTo(CommonModule module)
        {
            module.setClientManagedApplication(clientManagedApplication);
            module.setClientOrdinaryApplication(clientOrdinaryApplication);
            module.setServer(server);
            module.setServerCall(serverCall);
            module.setExternalConnection(externalConnection);
            module.setGlobal(global);
            module.setPrivileged(privileged);
            module.setReturnValuesReuse(returnValuesReuse);
        }

        /**
         * Resolves the flag combination from the tool parameters, validating that the requested
         * kind/modifier combination has a standards-compliant (validator-accepted) flag combination.
         *
         * @param params the tool parameters
         * @return the resolved flags
         * @throws IllegalArgumentException with a clear English message if the requested combination
         *             is unknown or invalid
         */
        public static CommonModuleFlags resolve(Map<String, String> params)
        {
            return CommonModuleOptions.resolve(params);
        }
    }

    /**
     * Resolved, create-time-only options that depend on the concrete TOP-object type: a
     * validator-approved CommonModule flag combination and/or an XDTOPackage namespace. Both are
     * applied on top of the EDT factory's default content and are NOT addressable post-hoc through
     * modify_metadata (a CommonModule's flag set cannot be re-derived from a single property; an
     * XDTOPackage needs a non-empty namespace to be valid at all), which is why they are top-level
     * create arguments rather than entries in the {@code properties} array.
     */
    static final class TypeSpecific
    {
        final CommonModuleFlags commonModuleFlags;
        final String xdtoNamespace;

        TypeSpecific(CommonModuleFlags commonModuleFlags, String xdtoNamespace)
        {
            this.commonModuleFlags = commonModuleFlags;
            this.xdtoNamespace = xdtoNamespace;
        }

        /** Applies the resolved options to a freshly created top object (no-op for other types). */
        void applyTo(MdObject newObject)
        {
            if (commonModuleFlags != null && newObject instanceof CommonModule)
            {
                commonModuleFlags.applyTo((CommonModule)newObject);
            }
            if (xdtoNamespace != null && newObject instanceof XDTOPackage)
            {
                ((XDTOPackage)newObject).setNamespace(xdtoNamespace);
            }
        }
    }

    /** One call's access to the host. Project resolution retains tool-specific support checks. */
    final class Session
    {
        ResolvedProject resolve(String projectName, String fqn)
        {
            return new ResolvedProject(resolveProjectAndScope(projectName, fqn));
        }

        String parse(List<JsonObject> properties, Props props, MdNameNormalizer.Report report, boolean writer)
        {
            return parseProperties(properties, props, report, writer);
        }

        /**
         * Parses the {@code properties} array into the supported {@link Props}, refusing any other name -
         * the parse of every kind but a subsystem.
         */
        String parse(List<JsonObject> properties, Props props, MdNameNormalizer.Report report)
        {
            return parseProperties(properties, props, report, false);
        }

        String created(SuccessInfo info)
        {
            return created(info, null);
        }

        String created(SuccessInfo info, String binaryNote)
        {
            return success(info, binaryNote);
        }

        static String prepare(IProject project, Supplier<Supplier<String>> work)
        {
            return prepareWrite(project, work);
        }

        static <T> T read(IProject project, Supplier<T> work)
        {
            return readPreparation(project, work);
        }

        static String resultMember(JsonObject result, String name)
        {
            return resultString(result, name);
        }

        static String failure(Exception exception)
        {
            return unwrapCauseMessage(exception);
        }

        private static String success(SuccessInfo info, String binaryNote)
        {
            return CreationResult.success(info, binaryNote);
        }
    }

    /** Access the resolved project without caching a preparation scope across transactions. */
    static final class ResolvedProject
    {
        private final ProjectContext context;
        final IProject project;
        final Configuration config;
        final MetadataScope scope;
        final String error;

        ResolvedProject(ProjectContext context)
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

        MetadataScope freshScope()
        {
            return preparationScope(context);
        }
    }
}
