/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeCatalogue.ProducedTypeSuffix;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonElement;

/**
 * Builds a 1C data type ({@code TypeDescription}) from a structured spec, for the {@code type}
 * property of an attribute / dimension / resource. The spec is a JSON object:
 *
 * <pre>
 * { "types": [ {"kind":"String", "length":50},
 *              {"kind":"Number", "precision":10, "scale":2, "nonNegative":true},
 *              {"kind":"Date", "fractions":"DateTime"},
 *              {"kind":"Boolean"},
 *              {"kind":"Ref", "ref":"Catalog.Goods"} ] }
 * </pre>
 *
 * Primitive kinds: String / Number / Boolean / Date (qualifiers given inline); ValueStorage / UUID /
 * ValueTable / ValueTree are platform types that carry no qualifiers - the last two are in-memory
 * collections this builder builds only for a FORM attribute (issue #295) and for a DefinedType's own
 * type (issue #727). A reference is
 * {@code {"kind":"Ref", "ref":"Type.Name"}} (the ref FQN is resolved bilingually) or
 * {@code {"kind":"CatalogRef", "ref":"Name"}}; without {@code ref}, {@code {"kind":"DocumentRef"}} (also
 * {@code ДокументСсылка}, {@code AnyRef}) is the platform's generic reference type set, which the stored
 * feature's own EDT type editor must offer (issue #966). A concrete produced type is
 * {@code {"kind":"DocumentObject", "ref":"Invoice"}} (a qualified {@code Document.Invoice}
 * ref is accepted too); omitting {@code ref} selects the corresponding abstract produced type. A
 * DefinedType is accepted as
 * {@code {"kind":"DefinedType", "ref":"Name"}}, as a Ref to {@code DefinedType.Name}, or as the
 * inline kind {@code {"kind":"DefinedType.Name"}}; its type set is shared from the metadata model.
 * A characteristic value uses {@code {"kind":"Characteristic", "ref":"Name"}} or
 * {@code {"kind":"Characteristic.Name"}} (also {@code Характеристика}); it shares the named chart's TypeSet.
 * The {@code types} list may mix several (a composite type). The shape is validated before any
 * platform call, so a malformed spec fails fast.
 * <p>
 * On a {@link TypeTarget#FORM_ATTRIBUTE} the vocabulary is not a fixed list: ANY type name the
 * platform version knows is accepted (ValueList, SpreadsheetDocument, Chart, GanttChart, Dendrogram,
 * Planner, GeographicalSchema, GraphicalSchema, StandardPeriod, TypeDescription, Picture, Color,
 * FormattedString, DataCompositionSettingsComposer, ...), in EITHER language - the platform type
 * provider indexes each type under both its English and its Russian name, so no alias table is kept
 * here (issue #369). Those types live only in a form's data, so the stored and parameter targets refuse
 * them with {@code formOnlyTypeRefusal}. {@code DynamicList} is refused even on a form attribute: it
 * needs its query too, which {@code modify_metadata}'s {@code queryText} path owns.
 * <p>
 * A {@link TypeTarget#DEFINED_TYPE} builds the same vocabulary as a FORM attribute and then leaves the
 * verdict on every built item to EDT's own DefinedType category ({@link DefinedTypeCategory}); a
 * defined type holds no query, so its {@code DynamicList} is that category's call too (issue #727).
 */
public final class MetadataTypeBuilder
{
    /**
     * A parsed {@code <metadata-token><produced-suffix>} kind. The metadata token may be top-level or
     * nested; {@link #isNested()} distinguishes the two. Package-visible for pure tests.
     */
    static final class ProducedTypeKind
    {
        final String prefix;
        final String englishMetadataType;
        final String producedSuffix;
        final String featureName;
        private final boolean nested;

        ProducedTypeKind(String prefix, String englishMetadataType, ProducedTypeSuffix suffix,
            boolean nested)
        {
            this.prefix = prefix;
            this.englishMetadataType = englishMetadataType;
            this.producedSuffix = suffix.english;
            this.featureName = suffix.featureName;
            this.nested = nested;
        }

        /** Whether the prefix names a top-level or runtime-type-publishing nested metadata object. */
        boolean hasKnownMetadataType()
        {
            return englishMetadataType != null;
        }

        /**
         * The spelling the platform publishes for this produced type: the canonical English
         * metadata token plus the matched suffix's declared spelling. The prefix the caller typed
         * is deliberately NOT reused - a nested segment is accepted in either language and in the
         * plural, and only this reconstruction names a kind the platform's type index carries.
         *
         * @return the canonical kind, or {@code null} when the prefix names no metadata type
         */
        String canonicalKind()
        {
            return englishMetadataType == null ? null : englishMetadataType + producedSuffix;
        }

        boolean isNested()
        {
            return nested;
        }
    }
    static final int MAX_NUMBER_PRECISION = 38;

    /**
     * The build outcome: exactly one of {@link #typeDescription} / {@link #error} is non-null. A failure
     * is classified where it is produced, never afterwards from its text.
     */
    public static final class Result
    {
        /** The built type, or {@code null} on error. */
        public final TypeDescription typeDescription;
        /** The error message, or {@code null} on success. */
        public final String error;
        /** {@code true} when {@link #error} is a platform/server failure, not a problem with the spec. */
        public final boolean platformFailure;
        /** The exception behind a platform failure, or {@code null} when none was raised. */
        public final Throwable cause;

        Result(TypeDescription typeDescription, String error, boolean platformFailure,
            Throwable cause)
        {
            this.typeDescription = typeDescription;
            this.error = error;
            this.platformFailure = platformFailure;
            this.cause = cause;
        }

        /**
         * This platform failure as an unmarked exception with {@code message}. The platform's own
         * exception rides as SUPPRESSED, not as the cause, so the client keeps our message while the
         * log keeps its stack.
         *
         * @param message the message the caller shows for this failure
         * @return the exception to raise or log
         */
        public IllegalStateException asException(String message)
        {
            IllegalStateException failure = new IllegalStateException(message);
            if (cause != null)
            {
                failure.addSuppressed(cause);
            }
            return failure;
        }

        static Result error(String message)
        {
            return new Result(null, message, false, null);
        }

        static Result platformError(String message)
        {
            return platformError(message, null);
        }

        static Result platformError(String message, Throwable cause)
        {
            return new Result(null, message, true, cause);
        }
    }

    private MetadataTypeBuilder()
    {
        // utility class
    }

    /**
     * Validates the spec SHAPE without touching the platform (so a malformed spec is rejectable in a
     * unit test); returns an error message, or {@code null} when the shape is acceptable.
     *
     * @param spec the candidate {@code type} value
     * @return the shape error, or {@code null}
     */
    public static String validateShape(JsonElement spec)
    {
        return MetadataTypeShape.validateShape(spec, TypeTarget.METADATA);
    }

    /**
     * What the built {@link TypeDescription} will be attached to. This decides whether the IN-MEMORY
     * collection kinds (ValueTable / ValueTree) are acceptable: the platform materializes them only in
     * a form's data, never in the database, so a stored metadata attribute must reject them (issue
     * #295). EDT itself does NOT validate this - a ValueTable written into a {@code .mdo} attribute
     * passes a full revalidation silently and only breaks later, in the platform - which is exactly why
     * the refusal has to happen here.
     * Produced runtime object types are accepted only for {@link #FORM_ATTRIBUTE}, {@link #EVENT_SOURCE}
     * and {@link #DEFINED_TYPE}: a form attribute holds a runtime object because a form's data is where
     * the platform materializes one, an event subscription's source names the object whose events fire,
     * and a defined type takes what EDT's DefinedType type editor offers.
     */
    public enum TypeTarget
    {
        /** A persisted metadata feature (an attribute, a resource, a predefined item's value, ...). */
        METADATA,
        /** Supported declarative cell values; deliberately excludes runtime/reference types. */
        SPREADSHEET_CELL,
        /**
         * An event subscription's {@code source}: the one stored feature whose value is a runtime
         * OBJECT type ({@code DocumentObject.X}, {@code InformationRegisterRecordManager.X}, ...)
         * rather than a persistable value.
         */
        EVENT_SOURCE,
        /** A form attribute (or one of its columns) - the only place an in-memory collection lives. */
        FORM_ATTRIBUTE,
        /**
         * A data-composition (DCS) parameter's {@code valueType}. Not a stored metadata feature: the
         * refusal the METADATA target gives ("never in a stored metadata feature", "use ValueStorage")
         * would be untrue here, so this target owns its own wording, which claims only what this tool
         * actually does - it does not build the collection kinds for a DCS parameter (issue #295
         * review).
         */
        DCS_PARAMETER,
        /**
         * A session parameter's {@code type}: an in-memory value held for the session, not a stored
         * feature. Accepts the METADATA vocabulary plus the fixed collections (FixedArray /
         * FixedStructure / FixedMap), and owns its refusal wording for the same reason DCS_PARAMETER
         * does.
         */
        SESSION_PARAMETER,
        /**
         * A DefinedType's own {@code type} - the type list a reusable defined type stands for (issue
         * #727). Not a database-stored attribute, and its vocabulary is EDT's, not a list kept here: an
         * item is built as for a FORM attribute (a concrete produced type such as
         * {@code DocumentObject.X}, the collections, any platform type the version knows) and must then
         * be a member of EDT's type category {@code UserDefinedTypeInfoCategory} - the one
         * {@code MdTypeProvider} builds the DefinedType type editor from - for the project's platform
         * version. An item that category does not offer ({@code CatalogList},
         * {@code InformationRegisterRecordManager}, another DefinedType) is refused in this target's own
         * words; a category that cannot answer refuses the whole type as the platform's failure, never as
         * a pass and never by another target's rule. The category judges each item alone: EDT's rule for
         * a composite type (a type that must stand alone, such as ValueTable, mixed with others) is left
         * to EDT's own validation of the written DefinedType.
         */
        DEFINED_TYPE
    }

    /**
     * Builds the {@link TypeDescription} from a validated spec for a persisted METADATA feature.
     *
     * @param spec the {@code type} value (object with a {@code types} array)
     * @param config the configuration (to resolve reference targets)
     * @param version the platform version (to create primitive type proxies)
     * @return the result (type or error)
     */
    public static Result build(JsonElement spec, Configuration config, Version version)
    {
        return build(spec, config, version, false);
    }

    /**
     * Builds the {@link TypeDescription} from a validated spec, like {@link #build(JsonElement,
     * Configuration, Version)}, additionally appending an extension-adopt hint to an unresolved-reference
     * error when {@code isExtensionProject} is {@code true} (issue #262): a reference target that lives
     * in the BASE configuration is invisible to an EXTENSION project until it is adopted
     * ({@code adopt_metadata_object}), and the plain "not found" wording gives no clue why. The hint is
     * APPENDED, so the sentinel "Cannot resolve the reference target" stays a continuous substring.
     *
     * @param spec the {@code type} value (object with a {@code types} array)
     * @param config the configuration (to resolve reference targets)
     * @param version the platform version (to create primitive type proxies)
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @return the result (type or error)
     */
    public static Result build(JsonElement spec, Configuration config, Version version,
        boolean isExtensionProject)
    {
        return build(spec, config, version, isExtensionProject, TypeTarget.METADATA);
    }

    /**
     * Builds the {@link TypeDescription} from a validated spec, like {@link #build(JsonElement,
     * Configuration, Version, boolean)}, for an explicit {@code typeTarget}. Only
     * {@link TypeTarget#FORM_ATTRIBUTE} (issue #295) and {@link TypeTarget#DEFINED_TYPE} (issue #727,
     * where EDT's DefinedType category decides) accept the in-memory collection kinds; every other
     * target refuses them with an actionable error naming where they ARE allowed.
     *
     * @param spec the {@code type} value (object with a {@code types} array)
     * @param config the configuration (to resolve reference targets)
     * @param version the platform version (to create primitive type proxies)
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @param typeTarget what the built type description will be attached to
     * @return the result (type or error)
     */
    public static Result build(JsonElement spec, Configuration config, Version version,
        boolean isExtensionProject, TypeTarget typeTarget)
    {
        return build(spec, config, MetadataScope.ofConfiguration(config), version,
            isExtensionProject, typeTarget);
    }

    /**
     * Builds the {@link TypeDescription} against an explicit metadata resolution scope. This is the
     * scope-aware counterpart of {@link #build(JsonElement, Configuration, Version, boolean,
     * TypeTarget)}; callers that only have a {@link Configuration} keep the previous resolution root
     * through {@link MetadataScope#ofConfiguration(Configuration)}.
     *
     * @param spec the {@code type} value (object with a {@code types} array)
     * @param config the configuration (used by the existing reference-type paths)
     * @param scope the project resolution root; {@code null} falls back to the configuration scope
     * @param version the platform version (to create primitive type proxies, and the version a
     *     {@link TypeTarget#DEFINED_TYPE} asks EDT's DefinedType category for)
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @param typeTarget what the built type description will be attached to
     * @return the result (type or error)
     */
    public static Result build(JsonElement spec, Configuration config, MetadataScope scope,
        Version version, boolean isExtensionProject, TypeTarget typeTarget)
    {
        String shapeError = MetadataTypeShape.validateShape(spec, typeTarget);
        if (shapeError != null)
        {
            return Result.error(shapeError);
        }
        return MetadataTypeAssembly.buildShaped(spec, IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version),
            config, scope, version, isExtensionProject, typeTarget);
    }

    /**
     * Builds the {@link TypeDescription} against a platform type provider the caller already holds,
     * instead of looking one up by platform version. Otherwise identical to {@link #build(JsonElement,
     * Configuration, MetadataScope, Version, boolean, TypeTarget)}: the spec is validated first, and a
     * missing provider is a platform failure. A spec naming only platform kinds (String / Number /
     * Boolean / Date / ValueStorage / UUID ...) resolves against the provider alone, so its caller may
     * pass {@code null} for {@code config} and {@code scope}; a reference kind needs the configuration.
     *
     * @param spec the {@code type} value (object with a {@code types} array)
     * @param provider the platform type provider for the project's version (may be {@code null})
     * @param config the configuration (used by the reference-type paths); may be {@code null}
     * @param scope the project resolution root; {@code null} falls back to the configuration scope
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @param typeTarget what the built type description will be attached to; a
     *     {@link TypeTarget#DEFINED_TYPE} is refused here, because this overload carries no platform
     *     version to ask EDT's DefinedType category for
     * @return the result (type or error)
     */
    public static Result buildWithProvider(JsonElement spec, IEObjectProvider provider, Configuration config,
        MetadataScope scope, boolean isExtensionProject, TypeTarget typeTarget)
    {
        return buildWithProvider(spec, provider, config, scope, null, isExtensionProject, typeTarget);
    }

    /**
     * {@link #buildWithProvider(JsonElement, IEObjectProvider, Configuration, MetadataScope, boolean,
     * TypeTarget)} with the project's platform version, which a {@link TypeTarget#DEFINED_TYPE} asks EDT's
     * DefinedType category for.
     *
     * @param spec the {@code type} value (object with a {@code types} array)
     * @param provider the platform type provider for the project's version (may be {@code null})
     * @param config the configuration (used by the reference-type paths); may be {@code null}
     * @param scope the project resolution root; {@code null} falls back to the configuration scope
     * @param version the project's platform version; {@code null} when unknown
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @param typeTarget what the built type description will be attached to
     * @return the result (type or error)
     */
    static Result buildWithProvider(JsonElement spec, IEObjectProvider provider, Configuration config,
        MetadataScope scope, Version version, boolean isExtensionProject, TypeTarget typeTarget)
    {
        String shapeError = MetadataTypeShape.validateShape(spec, typeTarget);
        if (shapeError != null)
        {
            return Result.error(shapeError);
        }
        return MetadataTypeAssembly.buildShaped(spec, provider, config, scope, version, isExtensionProject, typeTarget);
    }
}
