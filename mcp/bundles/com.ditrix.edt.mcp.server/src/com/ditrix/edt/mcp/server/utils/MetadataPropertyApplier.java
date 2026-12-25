// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.metadata.mdclass.StyleElementType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Shared metadata property preparation and application. */
public final class MetadataPropertyApplier
{
    private MetadataPropertyApplier() { }

    @FunctionalInterface
    public interface TypeBuilder
    {
        MetadataTypeBuilder.Result build(JsonElement spec, Configuration config, MetadataScope scope,
            Version version, boolean extension, MetadataTypeBuilder.TypeTarget target);
    }

    /** Property/JSON key: the value of a property entry. */
    public static final String KEY_VALUE = "value";

    /** Input schema of a {@code properties} argument: {@code value} is untyped, its form depends on the property. */
    public static final String PROPERTY_ENTRIES_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\"," //$NON-NLS-1$
        + "\"properties\":{\"name\":{\"type\":\"string\"},\"value\":{},\"language\":{\"type\":\"string\"}}," //$NON-NLS-1$
        + "\"required\":[\"name\"],\"additionalProperties\":false}}"; //$NON-NLS-1$

    public static final String KEY_COMMON = "common";

    public static final String KEY_ROLES = "roles";

    /** A ScheduledJob's method-reference property (guarded by {@link MethodReferenceValidator}). */
    public static final String PROP_METHOD_NAME = "methodName";

    /** Error-message fragment between an FQN and its EClass name (e.g. "'X' is a Catalog"). */
    public static final String MSG_IS_A = "' is a ";

    /** Common prefix of every {@link MetadataReferenceCheckPreparation#validateReferenceTarget} error. */
    public static final String MSG_REFERENCE_TARGET = "Reference target '";

    /** Common infix of every {@link MetadataReferenceCheckPreparation#validateReferenceTarget} error, between the value and the property. */
    public static final String MSG_FOR_PROP = "' for '";

    /**
     * Applies a validated batch to its target inside the write transaction: the type writes first, then
     * every other change, in batch order. A type write is EDT's type change, which resets the properties
     * that depend on the type the way the designer does (see {@link TypeChangeDefaults}); applying it
     * first keeps a property the same call sets explicitly - quick choice, indexing, full-text search,
     * ... - from being undone by those resets. A repeated property is decided by its LAST write, and so
     * is a repeated type: only the last type write of each feature is applied, so the resets compare the
     * stored type with the type the batch ends with, never with one it merely passes through. A batch
     * therefore means its end state in whatever order it lists its properties (issue #700).
     * Package-visible for tests.
     *
     * @param target the object the batch is written to, inside {@code tx}
     * @param changes the prepared changes, in the caller's order
     * @param tx the write transaction
     * @return what the type writes reset besides the type; {@link TypeChangeDefaults.Reset#NONE} when
     *         they reset nothing
     */
    public static TypeChangeDefaults.Reset applyChanges(EObject target, List<PreparedChange> changes,
        IBmTransaction tx)
    {
        return applyChanges(target, changes, tx, null);
    }

    /**
     * {@link #applyChanges(EObject, List, IBmTransaction)}, naming {@code fqn} in a refusal. Before anything is
     * written, every change the adopted-object routing wrote as prepared is checked again on the object read
     * inside the transaction ({@link AdoptedPropertyRouter#requireStillWritten}): an extension state set to
     * None while the call waited would make EDT's {@code .mdo} writer drop the value, so the write refuses and
     * rolls back instead of reporting a value the file never gets (#709 / #710).
     *
     * @param target the object the batch is written to, inside {@code tx}
     * @param changes the prepared changes, in the caller's order
     * @param tx the write transaction
     * @param fqn the FQN the call addresses, for a refusal, or {@code null}
     * @return what the type writes reset besides the type
     */
    public static TypeChangeDefaults.Reset applyChanges(EObject target, List<PreparedChange> changes,
        IBmTransaction tx, String fqn)
    {
        return MetadataPropertyBatch.applyChanges(target, changes, tx, fqn);
    }

    /**
     * What a property batch is validated against: the project (nullable, as in {@link PrepareContext}), the root
     * an FQN resolves against ({@code null} for the configuration's own), the configuration and the runtime.
     */
    public record BatchContext(IProject project, MetadataScope scope, Configuration config, Version version)
    {
    }

    public static String validateAndPrepare(BatchContext context, MdObject target, List<JsonObject> properties,
        List<PreparedChange> changes, MdNameNormalizer.Report normReport, boolean isExtensionProject)
    {
        return validateAndPrepare(context, target, properties, changes, normReport, isExtensionProject,
            MetadataPropertyApplier::buildTypeDescription);
    }

    public static String validateAndPrepare(BatchContext context, MdObject target, List<JsonObject> properties,
        List<PreparedChange> changes, MdNameNormalizer.Report normReport, boolean isExtensionProject,
        TypeBuilder typeBuilder)
    {
        return MetadataPropertyBatch.validateAndPrepare(context, target, properties, changes, normReport,
            isExtensionProject, typeBuilder);
    }

    /**
     * {@code create_metadata}'s seam (issue #930): validates and prepares {@code properties} for an object of
     * {@code prototype}'s kind by THIS tool's rules - {@link #validateAndPrepare}, the same names, value kinds,
     * allowed values and refusals - so a property create accepts at creation is the one this tool would set,
     * never a second vocabulary. The prepared changes are written with {@link #applyChanges} inside the
     * creating transaction.
     *
     * <p>{@code prototype} is a detached object of the kind being created, never attached to a model: the
     * preparation reads only its class and its own values, and every reference it prepares is captured by
     * BM id, re-fetched inside the transaction.</p>
     *
     * @return the refusal JSON of the first property that does not validate, or {@code null}
     */
    public static String prepareForCreate(IProject project, MetadataScope scope, Configuration config, Version version, // NOSONAR the modify preparation's context, passed through as is
        MdObject prototype, List<JsonObject> properties, List<PreparedChange> changes,
        MdNameNormalizer.Report normReport, boolean isExtensionProject)
    {
        return validateAndPrepare(new BatchContext(project, scope, config, version), prototype, properties, changes,
            normReport, isExtensionProject);
    }

    public static final String PROP_HANDLER = "handler";

    /**
     * Immutable bundle of {@link #prepare}'s {@link Configuration} + {@link Version} parameters - the
     * model context every {@code ValueKind} branch resolves references / types against. Folded together
     * purely to bring {@link #prepare}'s parameter count under the 7-parameter threshold (S107); no
     * behaviour change. {@code project} is nullable: it is {@code null} on the form-member path (a form
     * member is never a ScheduledJob / EventSubscription, so {@link MetadataPropertyPreparation#validateMethodReference} never
     * dereferences it there) and only non-null on the mdclass path.
     */
    public static final class PrepareContext
    {
        public final IProject project;

        public final Configuration config;

        /** The ROOT an FQN resolves against: a configuration, or external-objects roots. */
        public final MetadataScope scope;

        public final Version version;

        /** Codes declared AFTER this batch; empty when it changes no language code. */
        public final List<String> declaredAfterBatch;

        /**
         * What a {@code TYPE_DESCRIPTION} property prepared in this context will be attached to. It is
         * the CALL SITE that knows this (the form-member path vs the mdclass path), so the answer is
         * carried here rather than sniffed off the resolved feature - issue #295.
         */
        public final MetadataTypeBuilder.TypeTarget typeTarget;
        final TypeBuilder typeBuilder;

        public PrepareContext(IProject project, MetadataScope scope, Configuration config, Version version,
            List<String> declaredAfterBatch)
        {
            this(project, scope, config, version, declaredAfterBatch,
                MetadataTypeBuilder.TypeTarget.METADATA, MetadataPropertyApplier::buildTypeDescription);
        }

        PrepareContext(IProject project, MetadataScope scope, Configuration config, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version,
            List<String> declaredAfterBatch, MetadataTypeBuilder.TypeTarget typeTarget, TypeBuilder typeBuilder)
        {
            this.project = project;
            this.scope = scope == null ? MetadataScope.ofConfiguration(config) : scope;
            this.config = config;
            this.version = version;
            this.declaredAfterBatch = declaredAfterBatch;
            this.typeTarget = typeTarget;
            this.typeBuilder = typeBuilder;
        }

        /**
         * The FORM-member variant. A form attribute is the one place the platform holds an in-memory
         * collection type (ValueTable / ValueTree), so this context admits those kinds (#295); on the
         * mdclass path only a defined type's own type does, through
         * {@link MetadataPropertyTypePreparation#typeTargetForFeature} (#727).
         * {@code project} is {@code null} here, as the class doc explains.
         *
         * @param scope the resolution root the member belongs to
         * @param version the platform version
         * @return a context whose type target is a form attribute
         */
        public static PrepareContext forFormMember(MetadataScope scope, Version version)
        {
            return forFormMember(scope, version, MetadataPropertyApplier::buildTypeDescription);
        }

        public static PrepareContext forFormMember(MetadataScope scope, Version version, TypeBuilder typeBuilder)
        {
            MetadataScope effective = scope == null ? MetadataScope.ofConfiguration(null) : scope;
            return new PrepareContext(null, effective, effective.configuration(), version, null,
                MetadataTypeBuilder.TypeTarget.FORM_ATTRIBUTE, typeBuilder);
        }
    }

    /**
     * Validates one property against the introspected schema and, on success, appends a
     * {@link PreparedChange}. Returns a JSON error string on failure, or {@code null} on success.
     * Accepts any {@link EObject} so it serves both mdclass nodes and form members (the introspector
     * and the prepared change are EClass-driven, not mdclass-specific).
     *
     * <p>{@code extInfo} is the element's nested {@code <extInfo>} EObject (a form element's layout /
     * kind-specific sub-object, e.g. a UsualGroup's {@code UsualGroupExtInfo}) when the property may
     * live there, or {@code null} on the mdclass path (an mdclass object has no extInfo, so the
     * extInfo traversal is a no-op and this behaves exactly as before). A property found on the
     * extInfo carries {@code info.onExtInfo == true}; the {@link PreparedChange} is built against the
     * extInfo's feature, and the caller routes the {@code eSet} to the extInfo holder.</p>
     *
     * <p>{@code isExtensionProject} is threaded down only to append the extension-adopt hint (issue
     * #262) to an unresolved {@code TYPE_DESCRIPTION} reference; every other {@code ValueKind} ignores
     * it.</p>
     */
    public static String prepare(PrepareContext ctx, EObject target, EObject extInfo,
        JsonObject prop, List<PreparedChange> out, MdNameNormalizer.Report normReport,
        boolean isExtensionProject)
    {
        return MetadataPropertyPreparation.prepare(ctx, target, extInfo, prop, out, normReport, isExtensionProject);
    }

    /** Platform dependency seam; preparation and its guards remain shared with the live writer. */
    public static MetadataTypeBuilder.Result buildTypeDescription(JsonElement spec, Configuration config,
        MetadataScope scope, Version version, boolean extension, MetadataTypeBuilder.TypeTarget target)
    {
        return MetadataPropertyTypePreparation.buildTypeDescription(spec, config, scope, version, extension, target);
    }

    /**
     * Error for a missing / empty {@code value}: this tool never clears a property on an omitted
     * value (a clear must be explicit), matching the former set_metadata_property's "empty = not
     * provided" guard.
     */
    public static String requireValueError(String name)
    {
        return ToolResult.error("Property '" + name + "' needs a non-empty 'value'. modify_metadata " //$NON-NLS-1$ //$NON-NLS-2$
            + "does not clear a property on an empty value.").toJson(); //$NON-NLS-1$
    }

    /**
     * The STYLE_VALUE-only binding of a {@link PreparedChange}: the sibling {@code type} feature
     * (Color / Font) and the {@link StyleElementType} to set on it alongside the value, so the style
     * item's type stays consistent with the value it holds. A parameter-object that keeps the
     * {@link PreparedChange} constructor below the 7-parameter bar; {@code null} for every non-style
     * change. Carries no behaviour.
     */
    public static final class StyleBinding
    {
        public final EStructuralFeature typeFeature;
        public final StyleElementType type;

        StyleBinding(EStructuralFeature typeFeature, StyleElementType type)
        {
            this.typeFeature = typeFeature;
            this.type = type;
        }
    }

    /**
     * Transaction-safe prepared Picture target. A successful result carries EITHER a platform proxy
     * or a CommonPicture BM id; it never retains a live CommonPicture across the write boundary.
     * Package-visible so the headless tests can pin that invariant and the exact refusal wording.
     */
    public static final class PicturePreparation
    {
        public final EObject platformPictureProxy;

        public final Long commonPictureBmId;

        public final String error;

        private PicturePreparation(EObject platformPictureProxy, Long commonPictureBmId,
            String error)
        {
            this.platformPictureProxy = platformPictureProxy;
            this.commonPictureBmId = commonPictureBmId;
            this.error = error;
        }

        public static PicturePreparation standard(EObject platformPictureProxy)
        {
            return new PicturePreparation(platformPictureProxy, null, null);
        }

        public static PicturePreparation common(long commonPictureBmId)
        {
            return new PicturePreparation(null, Long.valueOf(commonPictureBmId), null);
        }

        public static PicturePreparation failed(String error)
        {
            return new PicturePreparation(null, null, error);
        }
    }

    /**
     * A detached QName produced during validation, or a ready ToolResult error JSON. Exactly one field
     * is non-null. Package-visible so headless tests can pin QName refusal wording without constructing
     * the private PreparedChange or entering a BM transaction.
     */
    public static final class ContainedValuePreparation
    {
        public final EObject value;

        public final String error;

        private ContainedValuePreparation(EObject value, String error)
        {
            this.value = value;
            this.error = error;
        }

        public static ContainedValuePreparation ok(EObject value)
        {
            return new ContainedValuePreparation(value, null);
        }

        public static ContainedValuePreparation failed(String error)
        {
            return new ContainedValuePreparation(null, error);
        }
    }

    /** One transaction-safe mcore Value-list entry: either a namespace string or a reference BM id. */
    public static final class McoreValuePreparation
    {
        public final String namespaceUri;

        public final Long referenceBmId;

        private McoreValuePreparation(String namespaceUri, Long referenceBmId)
        {
            this.namespaceUri = namespaceUri;
            this.referenceBmId = referenceBmId;
        }

        public static McoreValuePreparation namespace(String namespaceUri)
        {
            return new McoreValuePreparation(namespaceUri, null);
        }

        public static McoreValuePreparation reference(long bmId)
        {
            return new McoreValuePreparation(null, Long.valueOf(bmId));
        }
    }

    /** An ordered, transaction-safe mcore Value list, or a ready ToolResult error JSON. */
    public static final class McoreValueListPreparation
    {
        public final List<McoreValuePreparation> values;

        public final String error;

        private McoreValueListPreparation(List<McoreValuePreparation> values, String error)
        {
            this.values = values;
            this.error = error;
        }

        public static McoreValueListPreparation ok(List<McoreValuePreparation> values)
        {
            return new McoreValueListPreparation(
                java.util.Collections.unmodifiableList(new ArrayList<>(values)), null);
        }

        public static McoreValueListPreparation failed(String error)
        {
            return new McoreValueListPreparation(null, error);
        }
    }

    /**
     * The object form of an {@code AdjustableBoolean} change (issue #719): an optional {@code common}
     * and role values, {@code null} dropping a role's value. Roles are kept by BM id so the write
     * re-fetches them in its own transaction.
     */
    public static final class AdjustableBooleanEdit
    {
        /** The new {@code common}, or {@code null} to keep the stored one. */
        public final Boolean common;
        /** Role -&gt; value as resolved by the preparation, in request order. */
        public final Map<Role, Boolean> roles;
        public final Map<Long, Boolean> roleIds;
        public final Map<Long, String> roleNames;

        public AdjustableBooleanEdit(Boolean common, Map<Role, Boolean> roles)
        {
            this.common = common;
            if (HostKind.current() == HostKind.HEADLESS)
            {
                Map<Long, Boolean> ids = new LinkedHashMap<>();
                Map<Long, String> names = new LinkedHashMap<>();
                roles.forEach((role, value) -> {
                    long id = ((IBmObject)role).bmGetId();
                    ids.put(id, value);
                    names.put(id, role.getName());
                });
                this.roles = Map.of();
                this.roleIds = java.util.Collections.unmodifiableMap(ids);
                this.roleNames = java.util.Collections.unmodifiableMap(names);
            }
            else
            {
                this.roles = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(roles));
                this.roleIds = Map.of();
                this.roleNames = Map.of();
            }
        }

        /** The role edits with every role re-fetched in {@code tx} (as resolved when {@code tx} is null). */
        public Map<Role, Boolean> rolesIn(IBmTransaction tx)
        {
            Map<Role, Boolean> result = new LinkedHashMap<>();
            for (Map.Entry<Long, Boolean> entry : roleIds.entrySet())
            {
                result.put(roleIn(tx, entry.getKey()), entry.getValue());
            }
            for (Map.Entry<Role, Boolean> e : roles.entrySet())
            {
                Role role = e.getKey();
                if (tx != null && role instanceof IBmObject)
                {
                    Object inTx = tx.getObjectById(((IBmObject)role).bmGetId());
                    if (!(inTx instanceof Role))
                    {
                        throw new IllegalStateException("Role." + role.getName() //$NON-NLS-1$
                            + " is no longer in the transaction"); //$NON-NLS-1$
                    }
                    role = (Role)inTx;
                }
                result.put(role, e.getValue());
            }
            return result;
        }

        private Role roleIn(IBmTransaction tx, Long id)
        {
            if (tx == null)
            {
                throw new IllegalStateException("Role flags require the active write transaction"); //$NON-NLS-1$
            }
            if (tx.getObjectById(id) instanceof Role role)
            {
                return role;
            }
            throw new IllegalStateException("Role." + roleNames.get(id) //$NON-NLS-1$
                + " is no longer in the transaction"); //$NON-NLS-1$
        }
    }

    /** A validated, coerced change ready to apply to the re-fetched target inside the write tx. */
    public static final class PreparedChange
    {
        /** Each kind binds its write at declaration, so adding a kind requires a writer. */
        @FunctionalInterface
        private interface Write
        {
            TypeChangeDefaults.Reset apply(PreparedChange change, EObject target, IBmTransaction tx);
        }

        enum Kind
        {
            /** An adopted defined type's type, written to its type extension (#709); the value is the plan. */
            TYPE_EXTENSION(MetadataValueWrite::applyTypeExtension),
            /** An adopted event subscription's source, extended (#710); the value is the plan. */
            EXTENDED_SOURCE(MetadataValueWrite::applyExtendedSource),
            SCALAR(MetadataPlanWrite::applyScalar),
            LOCALIZED(MetadataCollectionWrite::applyLocalized),
            REFERENCE(MetadataCollectionWrite::applyReference),
            MANY_REFERENCE(MetadataCollectionWrite::applyManyReference),
            MANY_ENUM(MetadataCollectionWrite::applyManyEnum),
            MCORE_VALUE_LIST(MetadataCollectionWrite::applyMcoreValueList),
            STYLE_VALUE(MetadataValueWrite::applyStyleValue),
            CONTAINED(MetadataValueWrite::applyContained),
            ADJUSTABLE_BOOLEAN(MetadataValueWrite::applyAdjustableBoolean),
            /** A form attribute's {@code useAlways} checkboxes; the value is the list of plans. */
            USE_ALWAYS(MetadataPlanWrite::applyUseAlways),
            SETTINGS_SAVED_DATA((change, target, tx) -> SettingsSavedData.apply(change, target)),
            /** A Field/Table dataPath validated by the same planner as creation (#728). */
            FORM_DATA_PATH(MetadataPlanWrite::applyFormDataPath),
            /** A field list (issue #740); the value is the list of field ids. */
            FIELD_LIST(MetadataPlanWrite::applyFieldList),
            EXCLUDED_COMMANDS(MetadataPlanWrite::applyExcludedCommands),
            MEMBER_VALUES(MetadataPlanWrite::applyMemberValues),
            FORM_CHOICE_VALUES(MetadataPlanWrite::applyFormChoiceValues),
            /** A ScheduledJob's schedule external top object (issue #1145); the value is the plan. */
            SCHEDULE(PreparedChange::applySchedule);

            private final Write write;

            Kind(Write write)
            {
                this.write = write;
            }
        }

        /**
         * Creates a CONTAINED change's value inside the write transaction, from the object its
         * reference BM id re-fetches there ({@code null} when the change names none).
         */
        @FunctionalInterface
        public interface ContainedValue
        {
            /** @return the detached value to set, or {@code null} to unset the feature */
            EObject create(EObject referencedInTx);
        }

        public final EStructuralFeature feature;
        public final Kind kind;
        public final Object scalarValue;
        public final String localizedLanguage;
        public final String localizedValue;
        /**
         * For REFERENCE/MANY_REFERENCE: target bmIds. For a CommonPicture: its one target bmId.
         */
        public final List<Long> referenceBmIds;
        /** For a STYLE_VALUE: the sibling `type` feature + StyleElementType; {@code null} otherwise. */
        public final StyleBinding styleBinding;
        /**
         * {@code true} for a {@code TYPE_DESCRIPTION} change (the object's / attribute's {@code type} /
         * form-attribute {@code valueType}). This is the destructive case the consent gate prompts on:
         * retyping data can drop stored values on a database update. Every benign change is {@code false}.
         */
        public final boolean typeChange;
        /** The BM FQN of an external top object this change wrote (a schedule), once applied; else {@code null}. */
        private String exportFqn;

        PreparedChange(EStructuralFeature feature, Kind kind, Object scalarValue, // NOSONAR cohesive discriminated-union payload, one field per Kind (already reduced by StyleBinding); a further param-object would fragment it
            String language, String localizedValue, List<Long> referenceBmIds,
            StyleBinding styleBinding, boolean typeChange)
        {
            this.feature = feature;
            this.kind = kind;
            this.scalarValue = scalarValue;
            this.localizedLanguage = language;
            this.localizedValue = localizedValue;
            this.referenceBmIds = referenceBmIds;
            this.styleBinding = styleBinding;
            this.typeChange = typeChange;
        }

        public String featureName()
        {
            return kind == Kind.USE_ALWAYS ? UseAlwaysSupport.PROPERTY : feature.getName();
        }

        /** Whether this change retypes data (a {@code TYPE_DESCRIPTION} / form {@code valueType} set). */
        public boolean isTypeChange()
        {
            return typeChange;
        }

        /** The value this change would write - for a type change, the built {@code TypeDescription}. */
        public Object value()
        {
            return scalarValue;
        }

        public boolean isLocalized()
        {
            return kind == Kind.LOCALIZED;
        }

        /** The second feature a style value writes - the style item's {@code type} - else {@code null}. */
        public EStructuralFeature bindingFeature()
        {
            return styleBinding == null ? null : styleBinding.typeFeature;
        }

        public EStructuralFeature feature()
        {
            return feature;
        }

        /**
         * The FQN of the external top object this change wrote, which must be force-exported together
         * with the owner; {@code null} before the write and for every other kind.
         */
        public String exportFqn()
        {
            return exportFqn;
        }

        /** The locale a {@code LOCALIZED} change was written under; {@code null} for other kinds. */
        public String language()
        {
            return localizedLanguage;
        }

        /**
         * Writes this change to {@code target} inside {@code tx}. A type write is EDT's type change: on an
         * owner EDT resets type-dependent properties for, and when the type really changes, those
         * properties are reset as the designer resets them (issue #700, {@link TypeChangeDefaults}).
         *
         * @return what a type write reset besides the type; {@link TypeChangeDefaults.Reset#NONE} for
         *         every other change
         */
        public TypeChangeDefaults.Reset applyTo(EObject target, IBmTransaction tx)
        {
            return kind.write.apply(this, target, tx);
        }

        private TypeChangeDefaults.Reset applySchedule(EObject target, IBmTransaction tx)
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            exportFqn = ScheduledJobScheduleSupport.commit(tx, (ScheduledJob)target,
                (ScheduledJobScheduleSupport.Plan)scalarValue,
                activator == null ? null : activator.getTopObjectFqnGenerator());
            return TypeChangeDefaults.Reset.NONE;
        }
    }
}
