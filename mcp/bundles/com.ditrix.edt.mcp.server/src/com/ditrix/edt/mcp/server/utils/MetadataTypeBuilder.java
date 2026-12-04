/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.DateQualifiers;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.NumberQualifiers;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.md.resource.MdTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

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
     * The RUSSIAN platform names of the primitives, parallel to {@link #EN_PRIMITIVE_NAMES}. Read-side
     * only: a resolved type answers its name in the configuration's language, while a spec always
     * spells its {@code kind} the way {@link #normalizePrimitive} maps it.
     */
    private static final String[] RU_PRIMITIVE_NAMES = {
        MetadataLanguageUtils.cp(0x0421, 0x0442, 0x0440, 0x043e, 0x043a, 0x0430), // Stroka
        MetadataLanguageUtils.cp(0x0427, 0x0438, 0x0441, 0x043b, 0x043e), // Chislo
        MetadataLanguageUtils.cp(0x0411, 0x0443, 0x043b, 0x0435, 0x0432, 0x043e), // Bulevo
        MetadataLanguageUtils.cp(0x0414, 0x0430, 0x0442, 0x0430) }; // Data

    /** The canonical ENGLISH platform names of the primitives, parallel to {@link #RU_PRIMITIVE_NAMES}. */
    private static final String[] EN_PRIMITIVE_NAMES = {"String", "Number", "Boolean", "Date"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** Accepted JSON members for each kind-specific type-item grammar. */
    private static final String[] STRING_ITEM_MEMBERS = {"kind", "length", "fixed"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static final String[] NUMBER_ITEM_MEMBERS = {"kind", "precision", "scale", "nonNegative"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final String[] DATE_ITEM_MEMBERS = {"kind", "fractions"}; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String[] REF_ITEM_MEMBERS = {"kind", "ref"}; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String[] MEMBERLESS_ITEM_MEMBERS = {"kind"}; //$NON-NLS-1$

    /** The reusable metadata type-set kind in both supported type-token languages. */
    private static final String DEFINED_TYPE_KIND = "DefinedType"; //$NON-NLS-1$
    private static final String CHARACTERISTIC_KIND = "Characteristic"; //$NON-NLS-1$
    private static final String RU_CHARACTERISTIC_KIND = "Характеристика"; //$NON-NLS-1$
    private static final String RU_DEFINED_TYPE_KIND = MetadataLanguageUtils.cp(0x041E, 0x043F, 0x0440,
        0x0435, 0x0434, 0x0435, 0x043B, 0x044F, 0x0435, 0x043C, 0x044B, 0x0439, 0x0422, 0x0438,
        0x043F);

    /**
     * The platform's StandardPeriod type in both spellings - the one platform value a data-composition
     * parameter takes beyond the primitives and references (EDT's ParameterCategoryTypeInfoProvider
     * includes it; issue #665).
     */
    private static final String STANDARD_PERIOD = "StandardPeriod"; //$NON-NLS-1$
    private static final String RU_STANDARD_PERIOD = MetadataLanguageUtils.cp(0x0421, 0x0442, 0x0430,
        0x043D, 0x0434, 0x0430, 0x0440, 0x0442, 0x043D, 0x044B, 0x0439, 0x041F, 0x0435, 0x0440, 0x0438,
        0x043E, 0x0434);

    /** One bilingual produced-type suffix and the generated holder feature that carries it. */
    private static final class ProducedTypeSuffix
    {
        final String english;
        final String russian;
        final String featureName;

        ProducedTypeSuffix(String english, String russian, String featureName)
        {
            this.english = english;
            this.russian = russian;
            this.featureName = featureName;
        }

        boolean matches(String candidate)
        {
            return english.equalsIgnoreCase(candidate) || russian.equalsIgnoreCase(candidate);
        }
    }

    /**
     * Produced-type suffixes published by the platform naming catalogue, paired with the verified EMF
     * feature names on the generated {@link MdTypes} holder interfaces.
     */
    private static final ProducedTypeSuffix[] PRODUCED_TYPE_SUFFIXES = {
        new ProducedTypeSuffix("Object", "\u041E\u0431\u044A\u0435\u043A\u0442", "objectType"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new ProducedTypeSuffix("Manager", "\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440", //$NON-NLS-1$ //$NON-NLS-2$
            "managerType"), //$NON-NLS-1$
        new ProducedTypeSuffix("Record", "\u0417\u0430\u043F\u0438\u0441\u044C", //$NON-NLS-1$ //$NON-NLS-2$
            "recordType"), //$NON-NLS-1$
        new ProducedTypeSuffix("RecordSet", //$NON-NLS-1$
            "\u041D\u0430\u0431\u043E\u0440\u0417\u0430\u043F\u0438\u0441\u0435\u0439", //$NON-NLS-1$
            "recordSetType"), //$NON-NLS-1$
        new ProducedTypeSuffix("RecordManager", //$NON-NLS-1$
            "\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440\u0417\u0430\u043F\u0438\u0441\u0438", //$NON-NLS-1$
            "recordManagerType"), //$NON-NLS-1$
        new ProducedTypeSuffix("ValueManager", //$NON-NLS-1$
            "\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440\u0417\u043D\u0430\u0447\u0435\u043D\u0438\u044F", //$NON-NLS-1$
            "valueManagerType"), //$NON-NLS-1$
        new ProducedTypeSuffix("RecordKey", //$NON-NLS-1$
            "\u041A\u043B\u044E\u0447\u0417\u0430\u043F\u0438\u0441\u0438", "recordKeyType"), //$NON-NLS-1$ //$NON-NLS-2$
        new ProducedTypeSuffix("List", "\u0421\u043F\u0438\u0441\u043E\u043A", "listType"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new ProducedTypeSuffix("Selection", //$NON-NLS-1$
            "\u0412\u044B\u0431\u043E\u0440\u043A\u0430", "selectionType"), //$NON-NLS-1$ //$NON-NLS-2$
        new ProducedTypeSuffix("Ref", "\u0421\u0441\u044B\u043B\u043A\u0430", "refType") }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * Catalogue of the produced types the platform declares for nested metadata objects. Each key is
     * a nested FQN segment and each value contains the produced-type feature names declared by that
     * segment's owning EMF class. A nested segment qualifies only for a feature in its own set. This
     * mapping is maintained manually; no mechanism keeps it synchronized with the platform model.
     */
    private static final Map<String, Set<String>> NESTED_PRODUCED_TYPE_FEATURES = Map.of(
        "Recalculation", //$NON-NLS-1$
        Set.of("recordType", "managerType", "recordSetType")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * The platform narrows event-subscription source candidates through
     * {@code EventSourceTypeInfoCategory}, whose membership is platform data not readable from the
     * checked-in sources. This suffix list is anchored in a census of {@code <types>} values under
     * the EventSubscriptions of a full production ERP configuration. It deliberately does not
     * impose a per-metadata-kind restriction: the census establishes which suffixes occur, not which
     * kind/suffix pairs the platform prohibits, and an unproven pair matrix would create false
     * refusals.
     */
    private static final String[] EVENT_SOURCE_PRODUCED_TYPE_SUFFIXES = {
        "Object", "Manager", "RecordSet", "RecordManager", "ValueManager"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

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

    /**
     * The WIDEST qualifier the platform accepts anywhere: a variable String of 1024, a Number of 38
     * digits. EDT narrows both PER CONTEXT (a fixed String to 100, most attribute kinds to a Number
     * of 32, while a DCS type is capped nowhere), and that context is unknown at shape-validation
     * time - so validating against the widest limit refuses only what no context can hold, and leaves
     * the narrower per-context rule to EDT`s own validator, which surfaces it as a project error.
     */
    private static final int MAX_STRING_LENGTH = 1024;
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

        private Result(TypeDescription typeDescription, String error, boolean platformFailure,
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
    }

    private MetadataTypeBuilder()
    {
        // utility class
    }

    /** Detached authored type whose non-containment references retain only their BM URIs. */
    public static TypeDescription snapshotTypeDescription(TypeDescription value)
    {
        if (value == null) return null;
        TypeDescription copy = org.eclipse.emf.ecore.util.EcoreUtil.copy(value);
        copy.getTypes().clear();
        for (TypeItem item : value.getTypes()) copy.getTypes().add(snapshotTypeReference(item));
        return copy;
    }

    /** Capture inside the producing read; a detached root alone does not detach its referenced Type. */
    public static TypeItem snapshotTypeReference(TypeItem item)
    {
        if (!(item instanceof com._1c.g5.v8.bm.core.IBmObject bm) || bm.bmIsTransient()) return item;
        var uri = bm.bmGetUri();
        if (uri == null) throw Refusals.state("Cannot capture the metadata type identity. Re-read the object and retry.");
        TypeItem proxy = (TypeItem)org.eclipse.emf.ecore.util.EcoreUtil.create(item.eClass());
        ((org.eclipse.emf.ecore.InternalEObject)proxy).eSetProxyURI(uri);
        return proxy;
    }

    /** Resolve a captured BM type identity in the transaction that will consume it. */
    public static TypeItem typeInTransaction(TypeItem item, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        if (item.eIsProxy())
        {
            var uri = ((org.eclipse.emf.ecore.InternalEObject)item).eProxyURI();
            if (com._1c.g5.v8.bm.core.BmUriUtil.isBmUri(uri))
            {
                Object current = tx.getObjectByUri(uri);
                if (!(current instanceof TypeItem))
                    throw Refusals.state("The metadata type no longer exists. Re-read the object before retrying.");
                return (TypeItem)current;
            }
        }
        return item;
    }

    /** Keeps the detached qualifiers while resolving every captured type reference in the active write. */
    public static TypeDescription typesInTransaction(TypeDescription value, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        TypeDescription copy = org.eclipse.emf.ecore.util.EcoreUtil.copy(value);
        copy.getTypes().clear();
        for (TypeItem item : value.getTypes()) copy.getTypes().add(typeInTransaction(item, tx));
        return copy;
    }

    private static Result error(String message)
    {
        return new Result(null, message, false, null);
    }

    private static Result platformError(String message)
    {
        return platformError(message, null);
    }

    private static Result platformError(String message, Throwable cause)
    {
        return new Result(null, message, true, cause);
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
        return validateShape(spec, TypeTarget.METADATA);
    }

    /** Target-aware shape validation keeps non-metadata target grammars unchanged. */
    private static String validateShape(JsonElement spec, TypeTarget typeTarget)
    {
        if (spec == null || !spec.isJsonObject())
        {
            return "type value must be an object like {types:[{kind:'String', length:50}]}."; //$NON-NLS-1$
        }
        JsonElement typesEl = spec.getAsJsonObject().get("types"); //$NON-NLS-1$
        if (typesEl == null || !typesEl.isJsonArray() || typesEl.getAsJsonArray().isEmpty())
        {
            return "type.types must be a non-empty array of {kind, ...} items."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.SPREADSHEET_CELL)
        {
            for (String key : spec.getAsJsonObject().keySet())
            {
                if (!"types".equals(key)) //$NON-NLS-1$
                    return "Unknown valueType member '" + key + "'; use {types:[{kind:'Number'}]}."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        JsonArray types = typesEl.getAsJsonArray();
        Set<String> cellPrimitives = new HashSet<>();
        for (int i = 0; i < types.size(); i++)
        {
            JsonElement itemEl = types.get(i);
            if (!itemEl.isJsonObject())
            {
                return "each entry of type.types must be an object like {kind:'String'}."; //$NON-NLS-1$
            }
            JsonObject item = itemEl.getAsJsonObject();
            String kind = jsonString(item.get("kind")); //$NON-NLS-1$
            if (kind == null || kind.trim().isEmpty())
            {
                return "Invalid member 'kind' in type.types[" + i + "]. Expected a non-empty " //$NON-NLS-1$ //$NON-NLS-2$
                    + "string naming String/Number/Boolean/Date, a DefinedType/Ref, or a platform type."; //$NON-NLS-1$
            }
            if (typeTarget == TypeTarget.SPREADSHEET_CELL)
            {
                String primitive = normalizePrimitive(kind);
                if (primitive == null)
                    return "Cell valueType kind '" + kind //$NON-NLS-1$
                        + "' is unsupported; use String, Number, Date or Boolean (English or Russian)."; //$NON-NLS-1$
                // TypeDescription has one qualifier object per primitive, shared by all its aliases.
                // Keep this cell policy local; metadata/form type-set semantics are unchanged.
                if (!cellPrimitives.add(primitive))
                    return "Duplicate cell valueType kind '" + kind + "' in type.types[" + i //$NON-NLS-1$ //$NON-NLS-2$
                        + "] resolves to " + primitive + "; use each primitive kind only once " //$NON-NLS-1$ //$NON-NLS-2$
                        + "(English/Russian aliases count as the same kind)."; //$NON-NLS-1$
            }
            String memberError = validateItemMembers(item, kind, i, typeTarget);
            if (memberError != null)
            {
                return memberError;
            }
        }
        return null;
    }

    /**
     * Refuses a member that the item's OWN kind cannot consume. Keeping the sets kind-specific is
     * important: advertising the union would make a misplaced {@code length} on Number look valid and
     * preserve the same silent-drop ambiguity this validation removes. Non-primitive platform kinds
     * (ValueStorage / UUID / form-only values / an as-yet unknown kind) carry no inline qualifiers, so
     * their only accepted member is {@code kind}; unknown-kind resolution still reports the kind itself
     * later when the item has no extra member.
     */
    private static String validateItemMembers(JsonObject item, String kind, int index,
        TypeTarget typeTarget)
    {
        String primitive = normalizePrimitive(kind);
        ProducedTypeKind producedKind = typeTarget != TypeTarget.DCS_PARAMETER
            ? splitProducedTypeKind(kind) : null;
        String[] accepted;
        if ("String".equals(primitive)) //$NON-NLS-1$
        {
            accepted = STRING_ITEM_MEMBERS;
        }
        else if ("Number".equals(primitive)) //$NON-NLS-1$
        {
            accepted = NUMBER_ITEM_MEMBERS;
        }
        else if ("Date".equals(primitive)) //$NON-NLS-1$
        {
            accepted = DATE_ITEM_MEMBERS;
        }
        // Inline type-set and Ref classifications must stay in this order as in addType; a mismatch
        // can validate a member that the selected addType branch ignores.
        else if (isInlineDefinedTypeKind(kind) || inlineCharacteristicName(kind) != null)
        {
            accepted = MEMBERLESS_ITEM_MEMBERS;
        }
        else if (isRefKind(kind) || isCharacteristicKind(kind) || producedKind != null)
        {
            accepted = REF_ITEM_MEMBERS;
        }
        else
        {
            // Boolean and every qualifier-free platform kind accept only `kind`.
            accepted = MEMBERLESS_ITEM_MEMBERS;
        }

        Set<String> allowed = new HashSet<>(Arrays.asList(accepted));
        for (String member : item.keySet())
        {
            if (!allowed.contains(member))
            {
                return "Unknown member '" + member + "' in type.types[" + index //$NON-NLS-1$ //$NON-NLS-2$
                    + "]. Accepted members: " + String.join(", ", accepted) + ". Remove '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + member + "' or use one of them."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if ("String".equals(primitive)) //$NON-NLS-1$
        {
            return validateStringItem(item, index);
        }
        if ("Number".equals(primitive)) //$NON-NLS-1$
        {
            return validateNumberItem(item, index);
        }
        if ("Date".equals(primitive)) //$NON-NLS-1$
        {
            return validateDateItem(item, index);
        }
        if (isInlineDefinedTypeKind(kind) || inlineCharacteristicName(kind) != null)
        {
            return null;
        }
        if (producedKind != null || isTypedRefKind(kind))
        {
            // Without ref a <Type>Ref kind names the generic reference type set (issue #966), as an
            // omitted ref names the abstract produced type; a ref that IS given must still be usable.
            return item.has("ref") ? validateRefItem(item, index) : null; //$NON-NLS-1$
        }
        if (isRefKind(kind) || isCharacteristicKind(kind))
        {
            return validateRefItem(item, index);
        }
        // Boolean and platform/memberless kinds have no value-bearing member beyond the already
        // validated non-empty string `kind`.
        return null;
    }

    private static String validateStringItem(JsonObject item, int index)
    {
        Integer length = null;
        if (item.has("length")) //$NON-NLS-1$
        {
            length = strictInt(item.get("length")); //$NON-NLS-1$
            if (length == null || length.intValue() < 0 || length.intValue() > MAX_STRING_LENGTH)
            {
                return invalidMember("length", index, //$NON-NLS-1$
                    "an integer from 0 to " + MAX_STRING_LENGTH + " (0 means unlimited)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (item.has("fixed")) //$NON-NLS-1$
        {
            if (!isBoolean(item.get("fixed"))) //$NON-NLS-1$
            {
                return invalidMember("fixed", index, "true or false"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!item.has("length")) //$NON-NLS-1$
            {
                return invalidMember("fixed", index, //$NON-NLS-1$
                    "true or false together with a 'length' member"); //$NON-NLS-1$
            }
            if (item.get("fixed").getAsBoolean() && length.intValue() == 0) //$NON-NLS-1$
            {
                return invalidMember("fixed", index, //$NON-NLS-1$
                    "false when 'length' is 0 (unlimited), or true only with a positive 'length'"); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String validateNumberItem(JsonObject item, int index)
    {
        Integer precision = null;
        if (item.has("precision")) //$NON-NLS-1$
        {
            precision = strictInt(item.get("precision")); //$NON-NLS-1$
            if (precision == null || precision.intValue() < 1
                || precision.intValue() > MAX_NUMBER_PRECISION)
            {
                return invalidMember("precision", index, //$NON-NLS-1$
                    "an integer from 1 to " + MAX_NUMBER_PRECISION); //$NON-NLS-1$
            }
        }
        if (item.has("scale")) //$NON-NLS-1$
        {
            Integer scale = strictInt(item.get("scale")); //$NON-NLS-1$
            if (scale == null)
            {
                return invalidMember("scale", index, "an integer from 0 to precision"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (precision == null)
            {
                return invalidMember("scale", index, //$NON-NLS-1$
                    "an integer from 0 to precision together with a 'precision' member"); //$NON-NLS-1$
            }
            if (scale.intValue() < 0 || scale.intValue() > precision.intValue())
            {
                return invalidMember("scale", index, //$NON-NLS-1$
                    "an integer from 0 to the requested precision (" + precision + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (item.has("nonNegative")) //$NON-NLS-1$
        {
            if (!isBoolean(item.get("nonNegative"))) //$NON-NLS-1$
            {
                return invalidMember("nonNegative", index, "true or false"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (precision == null)
            {
                return invalidMember("nonNegative", index, //$NON-NLS-1$
                    "true or false together with a 'precision' member"); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String validateDateItem(JsonObject item, int index)
    {
        if (!item.has("fractions")) //$NON-NLS-1$
        {
            return null;
        }
        String fractions = jsonString(item.get("fractions")); //$NON-NLS-1$
        if (fractions == null || !("date".equalsIgnoreCase(fractions.trim()) //$NON-NLS-1$
            || "time".equalsIgnoreCase(fractions.trim()) //$NON-NLS-1$
            || "datetime".equalsIgnoreCase(fractions.trim()))) //$NON-NLS-1$
        {
            return invalidMember("fractions", index, //$NON-NLS-1$
                "one of the strings DateTime, Date, or Time"); //$NON-NLS-1$
        }
        return null;
    }

    private static String validateRefItem(JsonObject item, int index)
    {
        String ref = jsonString(item.get("ref")); //$NON-NLS-1$
        if (ref == null || ref.trim().isEmpty())
        {
            return invalidMember("ref", index, //$NON-NLS-1$
                "a non-empty reference target string such as 'Catalog.Products' or 'MoneyAmount' " //$NON-NLS-1$
                    + "for kind 'DefinedType' or 'Characteristic'"); //$NON-NLS-1$
        }
        return null;
    }

    private static String invalidMember(String member, int index, String expected)
    {
        return "Invalid member '" + member + "' in type.types[" + index + "]. Expected " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + expected + "."; //$NON-NLS-1$
    }

    private static Integer strictInt(JsonElement value)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
        {
            return null;
        }
        try
        {
            return Integer.valueOf(new BigDecimal(value.getAsString()).intValueExact());
        }
        catch (ArithmeticException | NumberFormatException e)
        {
            return null;
        }
    }

    private static boolean isBoolean(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
    }

    private static String jsonString(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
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
        String shapeError = validateShape(spec, typeTarget);
        if (shapeError != null)
        {
            return error(shapeError);
        }
        return buildShaped(spec, IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version),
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
        String shapeError = validateShape(spec, typeTarget);
        if (shapeError != null)
        {
            return error(shapeError);
        }
        return buildShaped(spec, provider, config, scope, version, isExtensionProject, typeTarget);
    }

    /**
     * Builds an already shape-validated spec; a missing provider is the platform's failure. For a
     * {@link TypeTarget#DEFINED_TYPE} it opens EDT's DefinedType category once and has it judge every
     * type item each spec entry built (issue #727).
     */
    private static Result buildShaped(JsonElement spec, IEObjectProvider provider, Configuration config,
        MetadataScope scope, Version version, boolean isExtensionProject, TypeTarget typeTarget)
    {
        if (provider == null)
        {
            return platformError("Platform type provider is not available for this configuration version."); //$NON-NLS-1$
        }
        DefinedTypeCategory definedTypeCategory = null;
        if (typeTarget == TypeTarget.DEFINED_TYPE)
        {
            try
            {
                definedTypeCategory = DefinedTypeCategory.open(version);
            }
            catch (DefinedTypeCategory.Unavailable e)
            {
                return platformError(definedTypeCategoryUnavailable(e), e.getCause());
            }
        }

        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        MetadataScope effectiveScope = scope == null ? MetadataScope.ofConfiguration(config) : scope;
        JsonArray types = spec.getAsJsonObject().getAsJsonArray("types"); //$NON-NLS-1$
        for (int index = 0; index < types.size(); index++)
        {
            JsonObject item = types.get(index).getAsJsonObject();
            String kind = asString(item.get("kind")).trim(); //$NON-NLS-1$
            int builtBefore = td.getTypes().size();
            Result failure = appendType(td, item, kind, provider, config, effectiveScope,
                isExtensionProject, typeTarget);
            if (failure == null && definedTypeCategory != null)
            {
                failure = requireOfferedForDefinedType(definedTypeCategory, td.getTypes(), builtBefore, index,
                    kind);
            }
            if (failure != null)
            {
                return failure;
            }
        }
        return new Result(td, null, false, null);
    }

    /**
     * Has EDT's DefinedType category judge the type items one spec entry built ({@code types} from
     * {@code from} on). The first item the category does not offer refuses the whole type in the defined
     * type's own words; a category that cannot answer refuses it as the platform's failure - never a
     * pass, and never another target's rule.
     *
     * @return the failure, or {@code null} when the category offers every item
     */
    private static Result requireOfferedForDefinedType(DefinedTypeCategory category, List<TypeItem> types,
        int from, int index, String kind)
    {
        for (int i = from; i < types.size(); i++)
        {
            DefinedTypeCategory.Verdict verdict;
            try
            {
                verdict = category.judge(types.get(i));
            }
            catch (DefinedTypeCategory.Unavailable e)
            {
                return platformError(definedTypeItemUnchecked(index, kind, e), e.getCause());
            }
            if (!verdict.offered())
            {
                return error(definedTypeRefusal(index, kind, verdict.typeName()));
            }
        }
        return null;
    }

    /** How a refusal names EDT's DefinedType category. */
    private static final String DEFINED_TYPE_CATEGORY =
        "EDT's DefinedType type category '" + DefinedTypeCategory.CATEGORY_NAME + "'"; //$NON-NLS-1$ //$NON-NLS-2$

    /** The close of a refusal for a DefinedType category that could not answer. */
    private static final String DEFINED_TYPE_UNAVAILABLE_ADVICE =
        ". Nothing was written; retry, and restart EDT if it persists."; //$NON-NLS-1$

    /**
     * The refusal of a type EDT's DefinedType type editor does not offer (issue #727). It names the
     * entry, the type the category judged and the category itself - and not the stored-feature rule,
     * which a defined type does not follow.
     */
    private static String definedTypeRefusal(int index, String kind, String typeName)
    {
        String judged = typeName.equalsIgnoreCase(kind) ? "" : ", the type '" + typeName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return "Type kind '" + kind + "' (type.types[" + index + "]" + judged //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ") cannot be part of a defined type: EDT's DefinedType type editor does not offer it (EDT type " //$NON-NLS-1$
            + "category '" + DefinedTypeCategory.CATEGORY_NAME + "'). Remove it from the defined type's " //$NON-NLS-1$ //$NON-NLS-2$
            + "type list."; //$NON-NLS-1$
    }

    /** The refusal of a whole defined type whose category could not be opened. */
    private static String definedTypeCategoryUnavailable(DefinedTypeCategory.Unavailable reason)
    {
        return "A defined type's type list is checked against " + DEFINED_TYPE_CATEGORY //$NON-NLS-1$
            + ", which is unavailable: " + reason.getMessage() + DEFINED_TYPE_UNAVAILABLE_ADVICE; //$NON-NLS-1$
    }

    /** The refusal of a whole defined type because the category could not judge one of its entries. */
    private static String definedTypeItemUnchecked(int index, String kind, DefinedTypeCategory.Unavailable reason)
    {
        return "Type kind '" + kind + "' (type.types[" + index + "]) could not be checked against " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + DEFINED_TYPE_CATEGORY + ": " + reason.getMessage() + DEFINED_TYPE_UNAVAILABLE_ADVICE; //$NON-NLS-1$
    }

    /** The platform pseudo-type a form list attribute carries as its value type. */
    private static final String DYNAMIC_LIST_TYPE = "DynamicList"; //$NON-NLS-1$

    /**
     * The English-singular TYPE tokens whose object form carries a main {@code Object} attribute of type
     * {@code <Type>Object.<Name>} - the reference / object metadata kinds with an object module (Catalog,
     * Document, the three ChartOf* plans, ExchangePlan, BusinessProcess, Task) plus Report / DataProcessor
     * (whose object form's main attribute is likewise {@code ReportObject} / {@code DataProcessorObject}).
     * Record-based owners (Information / Accumulation / Accounting / Calculation registers), Constant,
     * Enum, etc. are deliberately EXCLUDED: their object/record form's main data source is not a
     * {@code <Type>Object} value type, so seeding an {@code Object} attribute there would be semantically
     * wrong (issue #208 review).
     */
    private static final Set<String> OBJECT_FORM_TYPES = new HashSet<>(Arrays.asList(
        "Catalog", "Document", "ChartOfCharacteristicTypes", "ChartOfAccounts", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "ChartOfCalculationTypes", "ExchangePlan", "BusinessProcess", "Task", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "Report", "DataProcessor", //$NON-NLS-1$ //$NON-NLS-2$
        // The standalone twins: an external data processor / report has exactly the same object
        // form with a main Object attribute (the committed ExternalObjects fixture is that shape),
        // and its produced types carry the objectType the seed reads. Leaving them out made
        // generateContent=true silently seed nothing on an external owner (issue #309 review).
        "ExternalDataProcessor", "ExternalReport")); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Whether a metadata owner addressed by {@code englishSingularType} (the canonical English-singular
     * TYPE token, e.g. {@code Catalog} / {@code Document}) has an object form whose main attribute is the
     * {@code Object} attribute of type {@code <Type>Object.<Name>}. Only for such owners may
     * {@code create_metadata}'s {@code generateContent} seed the main {@code Object} attribute; for any
     * other owner (registers, Constant, ...) the object-form {@code Object} attribute does not apply, so
     * the seed must be skipped. The check is on the static type KIND, not on a runtime proxy resolve (a
     * Catalog created in the same BM transaction may not yet resolve its {@code CatalogObject.X} proxy, but
     * it IS an object-form type and must still be seeded). See issue #208.
     *
     * @param englishSingularType the owner's English-singular TYPE token, or {@code null}
     * @return {@code true} when the owner carries a {@code <Type>Object} main form attribute
     */
    public static boolean hasObjectFormMainAttribute(String englishSingularType)
    {
        return englishSingularType != null && OBJECT_FORM_TYPES.contains(englishSingularType);
    }

    /**
     * Splits a produced-type kind into its bilingual metadata-token prefix and canonical suffix. The
     * prefix scan runs from longest to shortest and delegates every candidate to
     * {@link MetadataTypeUtils#toEnglishSingular(String)}; this is what keeps long tokens such as
     * {@code ChartOfCalculationTypesObject} intact instead of guessing from a local token table.
     *
     * <p>When the kind ends in a family suffix but its prefix names neither a top-level metadata object
     * nor a nested object that declares the suffix's feature, the returned item carries a {@code null}
     * {@link ProducedTypeKind#englishMetadataType}. A non-null value may still identify such a nested
     * object, which top-level lookup and object resolution cannot resolve;
     * {@link ProducedTypeKind#isNested()} distinguishes it. A DefinedType is deliberately excluded
     * because its existing TypeSet grammar is separate.</p>
     *
     * @param kind the requested type kind
     * @return the split, or {@code null} when the kind does not have this family shape
     */
    static ProducedTypeKind splitProducedTypeKind(String kind)
    {
        if (kind == null)
        {
            return null;
        }
        String candidate = kind.trim();
        if (candidate.isEmpty() || isDynamicListKind(candidate)
            || "ValueList".equalsIgnoreCase(candidate)) //$NON-NLS-1$
        {
            return null;
        }
        // Ref stays in the suffix table above, because the "it offers:" listing is honest to name
        // CatalogRef among a Catalog's produced types - but this SPLIT never claims a Ref spelling.
        // <Type>Ref already has its own branch here, with its own resolution and its own
        // extension-adopt hint, and it is the most-used kind in the tool: rerouting it through this
        // family would silently change the behaviour of the thing most callers depend on, to reach a
        // type that branch already builds. The family exists for what Ref cannot name.
        // No produced-type prefix contains a dot, but an inline DefinedType name may end in a suffix.
        if (isRefKind(candidate) || isInlineDefinedTypeKind(candidate)
            || inlineCharacteristicName(candidate) != null)
        {
            return null;
        }

        for (int split = candidate.length() - 1; split > 0; split--)
        {
            String prefix = candidate.substring(0, split);
            String englishMetadataType = MetadataTypeUtils.toEnglishSingular(prefix);
            if (englishMetadataType == null)
            {
                continue;
            }
            ProducedTypeSuffix suffix = producedTypeSuffix(candidate.substring(split));
            if (suffix != null && !DEFINED_TYPE_KIND.equals(englishMetadataType))
            {
                return new ProducedTypeKind(prefix, englishMetadataType, suffix, false);
            }
        }

        // Run the nested pass only after the top-level pass completes: EnumValueManager must split as
        // top-level Enum + ValueManager, not nested EnumValue + Manager.
        for (int split = candidate.length() - 1; split > 0; split--)
        {
            String prefix = candidate.substring(0, split);
            MetadataTypeUtils.NestedKindInfo nestedKind =
                MetadataTypeUtils.resolveNestedKind(prefix);
            if (nestedKind == null)
            {
                continue;
            }
            ProducedTypeSuffix suffix = producedTypeSuffix(candidate.substring(split));
            if (suffix != null
                && nestedProducedTypeFeatures(nestedKind.getEnglish()).contains(suffix.featureName))
            {
                return new ProducedTypeKind(prefix, nestedKind.getEnglish(), suffix, true);
            }
        }

        ProducedTypeSuffix suffix = trailingProducedTypeSuffix(candidate);
        if (suffix == null)
        {
            return null;
        }
        int suffixLength = matchingSuffixLength(candidate, suffix);
        String prefix = candidate.substring(0, candidate.length() - suffixLength);
        String englishMetadataType = MetadataTypeUtils.toEnglishSingular(prefix);
        if (DEFINED_TYPE_KIND.equals(englishMetadataType))
        {
            return null;
        }
        return prefix.isEmpty() ? null : new ProducedTypeKind(prefix, null, suffix, false);
    }

    private static ProducedTypeSuffix producedTypeSuffix(String candidate)
    {
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            if (suffix.matches(candidate))
            {
                return suffix;
            }
        }
        return null;
    }

    static Set<String> nestedProducedTypeFeatures(String englishNestedKind)
    {
        Set<String> features = NESTED_PRODUCED_TYPE_FEATURES.get(englishNestedKind);
        return features == null ? Set.of() : features;
    }

    static boolean hasProducedTypeSuffixFeature(String featureName)
    {
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            if (suffix.featureName.equals(featureName))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean isCataloguedNestedProducedTypePrefix(String prefix)
    {
        MetadataTypeUtils.NestedKindInfo nestedKind = MetadataTypeUtils.resolveNestedKind(prefix);
        return nestedKind != null
            && NESTED_PRODUCED_TYPE_FEATURES.containsKey(nestedKind.getEnglish());
    }

    /** Returns the longest matching suffix, so RecordManager / ValueManager never become Manager. */
    private static ProducedTypeSuffix trailingProducedTypeSuffix(String candidate)
    {
        ProducedTypeSuffix best = null;
        int bestLength = -1;
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            int length = matchingSuffixLength(candidate, suffix);
            if (length > bestLength)
            {
                best = suffix;
                bestLength = length;
            }
        }
        return bestLength >= 0 ? best : null;
    }

    /**
     * The length of the trailing suffix this candidate carries, or {@code -1} when it carries none.
     * <p>
     * The comparison is {@code >=}, not {@code >}, so a candidate that IS a bare suffix
     * ({@code "RecordManager"}, {@code "ValueManager"}) matches at its full length and leaves an empty
     * prefix, which the caller rejects. A VALID kind is {@code <MetadataType><Suffix>} and is therefore
     * strictly longer than its suffix, so the two spellings of this test are identical for everything
     * this tool builds - they part only on a bare suffix, which names no object either way. There the
     * shorter reading is actively misleading: {@code >} would fall back to {@code Manager} and blame the
     * phantom prefix {@code "Record"}, a token the caller never typed.
     */
    private static int matchingSuffixLength(String candidate, ProducedTypeSuffix suffix)
    {
        if (candidate.length() >= suffix.english.length()
            && candidate.regionMatches(true, candidate.length() - suffix.english.length(),
                suffix.english, 0, suffix.english.length()))
        {
            return suffix.english.length();
        }
        if (candidate.length() >= suffix.russian.length()
            && candidate.regionMatches(true, candidate.length() - suffix.russian.length(),
                suffix.russian, 0, suffix.russian.length()))
        {
            return suffix.russian.length();
        }
        return -1;
    }

    /**
     * Builds a {@link TypeDescription} carrying ONLY the {@code DynamicList} platform pseudo-type - the
     * value type a form list attribute uses ({@code <types>DynamicList</types>} on disk). Reuses the
     * same platform type provider as {@link #build}. Returns {@code null} when the platform version is
     * unknown, the provider is unavailable, or the platform does not expose a {@code DynamicList} type
     * proxy; the caller then relies on the {@code DynamicListExtInfo} alone (which EDT also accepts as a
     * dynamic list). The returned object is an mcore {@code TypeDescription} ready to {@code eSet} onto a
     * form attribute's {@code valueType} feature.
     *
     * @param version the platform version (to create the type proxy)
     * @return the dynamic-list type description, or {@code null} when it cannot be built
     */
    public static EObject dynamicListType(Version version)
    {
        if (version == null)
        {
            return null;
        }
        IEObjectProvider provider =
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version);
        if (provider == null)
        {
            return null;
        }
        EObject proxy = provider.createProxy(DYNAMIC_LIST_TYPE);
        if (!(proxy instanceof TypeItem))
        {
            return null;
        }
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        td.getTypes().add((TypeItem)proxy);
        return td;
    }

    /**
     * Builds a {@link TypeDescription} carrying ONLY the OBJECT value-type of {@code owner} - the type the
     * main {@code Object} attribute of a managed object form carries
     * ({@code <types><Type>Object.<Name></types>} on disk, e.g. {@code DocumentObject.Invoice} /
     * {@code CatalogObject.Goods}). The object type is taken from the owner's OWN produced types (the same
     * path {@code MetadataReferenceService.collectProducedTypesReferences} uses), NOT synthesized from a
     * type token: {@link MdClassUtil#getProducedTypes} returns the owner's derived {@link MdTypes}, and
     * the holder's generic {@code objectType} feature carries an {@link MdType} whose
     * {@link MdType#getType() Type} is the {@code <Type>Object.<Name>} value the attribute needs. The owner
     * is a PRE-EXISTING object resolved inside the same BM transaction, so its produced-types derived data
     * is already computed and resolvable here.
     * <p>
     * Mirrors the working {@link #addType} Ref path: the model-owned {@code Type} is added straight into a
     * fresh {@code TypeDescription}'s {@code getTypes()} - a NON-containment reference list, so the type is
     * SHARED (not detached from the owner's produced types). Returns {@code null} when the owner is blank,
     * has no produced object type yet, or is not an object-form owner (the caller then seeds the attribute
     * without a value type rather than failing). The returned object is an mcore {@code TypeDescription}
     * ready to {@code eSet} onto a form attribute's {@code valueType} feature. Never throws
     * (unattended-safe). The wrong path would be {@code MdTypeUtil.getRefType}, which yields the REF type
     * ({@code CatalogRef.X}); the main {@code Object} attribute needs the OBJECT type
     * ({@code <Type>Object.<Name>}) from the holder's {@code objectType} feature.
     *
     * @param owner the owner metadata object (re-fetched inside the active BM transaction), or {@code null}
     * @return the object value-type description, or {@code null} when it cannot be built
     */
    public static EObject objectType(EObject owner)
    {
        if (!(owner instanceof MdObject))
        {
            return null;
        }
        // The produced-types holder is a per-kind subtype (CatalogTypes, DocumentTypes,
        // DataProcessorTypes, ...), and not every subtype extends BasicDbObjectTypes. Read the
        // common EMF feature generically through eGet instead of gating on a generated subtype.
        Type objType = modelProducedType((MdObject)owner, "objectType"); //$NON-NLS-1$
        if (objType == null)
        {
            return null;
        }
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        // getTypes() is a NON-containment reference list, so the model-owned Type is SHARED, not detached
        // (the same way the Ref path adds MdTypeUtil.getRefType(target) - itself a model-owned Type).
        td.getTypes().add(objType);
        return td;
    }

    /** Reads one model-owned produced {@link Type} through its holder's generic EMF feature. */
    private static Type modelProducedType(MdObject owner, String featureName)
    {
        try
        {
            MdTypes producedTypes = MdClassUtil.getProducedTypes(owner);
            MdType mdType = featureValue(producedTypes, featureName, MdType.class);
            return mdType != null ? mdType.getType() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    // Package-visible (not private) so MetadataTypeBuilderTest can exercise the Ref-not-found branch -
    // including the extension-adopt hint - directly, without a registered platform type `provider`
    // (which only the primitive branch needs; see MetadataTypeBuilderTest's class doc).
    static String addType(TypeDescription td, JsonObject item, String kind,
        IEObjectProvider provider, Configuration config, boolean isExtensionProject, TypeTarget typeTarget)
    {
        return addType(td, item, kind, provider, config, MetadataScope.ofConfiguration(config),
            isExtensionProject, typeTarget);
    }

    /**
     * Scope-aware test seam over {@link #appendType}: the failure's message, or {@code null} on success.
     */
    static String addType(TypeDescription td, JsonObject item, String kind,
        IEObjectProvider provider, Configuration config, MetadataScope scope,
        boolean isExtensionProject, TypeTarget typeTarget)
    {
        Result failure = appendType(td, item, kind, provider, config, scope, isExtensionProject,
            typeTarget);
        return failure == null ? null : failure.error;
    }

    /**
     * Appends the one type {@code item} names to {@code td}. Returns {@code null} on success, else the
     * failure, classified as the caller's refusal or the platform's failure at the branch producing it.
     */
    static Result appendType(TypeDescription td, JsonObject item, String kind,
        IEObjectProvider provider, Configuration config, MetadataScope scope,
        boolean isExtensionProject, TypeTarget typeTarget)
    {
        MetadataScope effectiveScope = scope == null ? MetadataScope.ofConfiguration(config) : scope;
        ProducedTypeKind producedKind = typeTarget != TypeTarget.DCS_PARAMETER
            ? splitProducedTypeKind(kind) : null;
        if (typeTarget == TypeTarget.EVENT_SOURCE && producedKind != null
            && producedKind.hasKnownMetadataType() && !isEventSourceProducedType(producedKind))
        {
            return error(eventSourceProducedTypeRefusal(kind));
        }
        if (producedKind != null && producedKind.hasKnownMetadataType() && item.has("ref")) //$NON-NLS-1$
        {
            return addConcreteProducedType(td, item, kind, producedKind, effectiveScope,
                isExtensionProject, typeTarget);
        }

        String characteristicName = inlineCharacteristicName(kind);
        if (isCharacteristicKind(kind) || characteristicName != null)
        {
            String name = characteristicName != null ? characteristicName : asString(item.get("ref")); //$NON-NLS-1$
            MdObject chart = MetadataTypeUtils.findObject(config, "ChartOfCharacteristicTypes", name); //$NON-NLS-1$
            String requested = CHARACTERISTIC_KIND + "." + name; //$NON-NLS-1$
            if (!(chart instanceof ChartOfCharacteristicTypes))
            {
                return error("Cannot resolve '" + requested + "'. Use the programmatic Name of an existing " //$NON-NLS-1$ //$NON-NLS-2$
                    + "ChartOfCharacteristicTypes, not its synonym. Use get_metadata_objects to find it, " //$NON-NLS-1$
                    + "then pass {kind:'Characteristic', ref:'Name'} or {kind:'Characteristic.Name'}." //$NON-NLS-1$
                    + extensionAdoptHint(isExtensionProject));
            }
            return addContainerTypeSet(td, chart, requested, CHARACTERISTIC_KIND);
        }

        if (isInlineDefinedTypeKind(kind))
        {
            MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(config, kind);
            if (node == null || !isDefinedType(node.object))
            {
                return error(unresolvedDefinedType(kind, kind, isExtensionProject));
            }
            return addContainerTypeSet(td, node.object, kind, DEFINED_TYPE_KIND);
        }

        if (isRefKind(kind))
        {
            if (!item.has("ref") && isTypedRefKind(kind)) //$NON-NLS-1$
            {
                return addGenericReferenceType(td, kind, provider, typeTarget);
            }
            String ref = asString(item.get("ref")); //$NON-NLS-1$
            MdObject target = resolveRefTarget(config, kind, ref);
            if (target == null)
            {
                if (isDefinedTypeKind(kind))
                {
                    return error(unresolvedDefinedType(kind, ref, isExtensionProject));
                }
                return error("Cannot resolve the reference target for kind '" + kind + "' ref '" //$NON-NLS-1$ //$NON-NLS-2$
                    + ref + "'. Use {kind:'Ref', ref:'Catalog.Name'} (or ref:'CatalogRef.Name') or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "{kind:'CatalogRef', ref:'Name'} and check the object exists." //$NON-NLS-1$
                    + genericReferenceHint(kind, ref) + extensionAdoptHint(isExtensionProject));
            }
            if (isDefinedType(target))
            {
                String requested = isDefinedTypeKind(kind) ? kind + "." + ref : ref; //$NON-NLS-1$
                return addContainerTypeSet(td, target, requested, DEFINED_TYPE_KIND);
            }
            String memberRefusal = ReferencedTopObjects.memberOperationRefusal("Metadata type assignment", ref); //$NON-NLS-1$
            if (memberRefusal != null)
            {
                return error(memberRefusal);
            }
            Type refType;
            boolean routed = true;
            try
            {
                // The generic getRefType(MdObject) dispatcher does NOT route Enum (it has a separate
                // overload) and THROWS AssertionError for kinds with no ref type (registers, reports,
                // ...). AssertionError is an Error, so it would escape the tool's catch(Exception) - // NOSONAR explanatory comment, not commented-out code
                // route Enum explicitly and convert the AssertionError into a clean error Result.
                refType = (target instanceof com._1c.g5.v8.dt.metadata.mdclass.Enum)
                    ? MdTypeUtil.getRefType((com._1c.g5.v8.dt.metadata.mdclass.Enum)target)
                    : MdTypeUtil.getRefType(target);
            }
            catch (AssertionError e)
            {
                refType = null;
                routed = false;
            }
            if (refType == null && !routed)
            {
                return error("Object '" + target.getName() + "' is not a reference type. Only objects with a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Ref type (Catalog / Document / Enum / ChartOf* / ExchangePlan / BusinessProcess / " //$NON-NLS-1$
                    + "Task) can be referenced."); //$NON-NLS-1$
            }
            if (refType == null)
            {
                // The dispatcher routed a reference kind but its produced Ref type is absent: derived data.
                return platformError("Object '" + target.getName() + "' " + REF_TYPE_UNAVAILABLE //$NON-NLS-1$ //$NON-NLS-2$
                    + " Wait for project indexing to finish, run revalidate_objects for the object " //$NON-NLS-1$
                    + "if needed, and retry."); //$NON-NLS-1$
            }
            td.getTypes().add(refType);
            return null;
        }

        String primitive = normalizePrimitive(kind);
        if (primitive != null)
        {
            EObject proxy = provider.createProxy(primitive);
            if (!(proxy instanceof TypeItem))
            {
                return platformError(primitiveNotCreated(primitive));
            }
            td.getTypes().add((TypeItem)proxy);
            applyQualifiers(td, item, primitive);
            return null;
        }

        String[] simpleTypeCandidates = platformSimpleTypeCandidates(kind);
        if (simpleTypeCandidates.length > 0)
        {
            if (isCollectionKind(kind) && !buildsFormVocabulary(typeTarget))
            {
                return error(collectionKindRefusal(kind, typeTarget));
            }
            return addSimplePlatformType(td, provider, simpleTypeCandidates);
        }

        // Any OTHER type the platform knows for this version - ValueList, SpreadsheetDocument, Chart,
        // StandardPeriod, TypeDescription, ... (issue #369). The provider indexes every type under BOTH
        // its English and its Russian name, so the bilingual spelling resolves with no alias table here.
        TypeProbe probe = probeTypeItem(provider, kind);
        if (probe.item() == null && probe.crash() == null && isStandardPeriodKind(kind))
        {
            // The type index knows only the exact spellings, while the DCS value spec writes the
            // same type 'standardPeriod' (issue #920): any case resolves through the English name.
            probe = probeTypeItem(provider, STANDARD_PERIOD);
        }
        TypeItem platformType = probe.item();
        if (platformType != null)
        {
            // A form list needs its query; a DefinedType's type list holds none, so there EDT's
            // DefinedType category decides a DynamicList like any other type.
            if (isDynamicListKind(kind) && typeTarget != TypeTarget.DEFINED_TYPE)
            {
                return error(dynamicListKindRefusal(kind));
            }
            if (!buildsFormVocabulary(typeTarget))
            {
                // EDT's ParameterCategoryTypeInfoProvider explicitly includes StandardPeriod.
                if ((typeTarget == TypeTarget.EVENT_SOURCE && producedKind != null
                    && producedKind.hasKnownMetadataType())
                    || (typeTarget == TypeTarget.DCS_PARAMETER && isStandardPeriodKind(kind))
                    || (typeTarget == TypeTarget.SESSION_PARAMETER && isFixedCollectionKind(kind)))
                {
                    td.getTypes().add(platformType);
                    return null;
                }
                if ((typeTarget == TypeTarget.METADATA || typeTarget == TypeTarget.SESSION_PARAMETER)
                    && producedKind != null && producedKind.hasKnownMetadataType())
                {
                    return error(producedTypeRefusal(kind));
                }
                return error(formOnlyTypeRefusal(kind, typeTarget));
            }
            td.getTypes().add(platformType);
            return null;
        }
        if (probe.crash() != null)
        {
            return platformError(PLATFORM_TYPE_NOT_CREATED + " Tried: " + kind + ".", probe.crash()); //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (producedKind != null && !producedKind.hasKnownMetadataType()
            && !isCataloguedNestedProducedTypePrefix(producedKind.prefix))
        {
            return error(unknownProducedTypePrefix(kind, producedKind));
        }

        return error(unknownTypeKindRefusal(kind, typeTarget));
    }

    /**
     * The refusal of a kind that names no type this platform version knows, worded for the TARGET like
     * {@link #formOnlyTypeRefusal}. A DefinedType's own type lists only what EDT's DefinedType category
     * offers, so its advice names neither another DefinedType nor an abstract produced type, nor sends
     * the caller to a FORM attribute - EDT refuses the first two there, and the third is not where the
     * caller is setting a type (issue #727).
     *
     * @param kind the requested kind, as the caller spelled it
     * @param typeTarget what the type description was being built for
     * @return the actionable refusal
     */
    private static String unknownTypeKindRefusal(String kind, TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DEFINED_TYPE)
        {
            return "Unknown type kind '" + kind + "'. A defined type takes what EDT's DefinedType type " //$NON-NLS-1$ //$NON-NLS-2$
                + "editor offers: String / Number / Boolean / Date / ValueStorage / UUID, a reference " //$NON-NLS-1$
                + "({kind:'Ref', ref:'Type.Name'}), a produced type with its ref such as " //$NON-NLS-1$
                + "{kind:'DocumentObject', ref:'Invoice'}, or a platform value such as ValueTable / " //$NON-NLS-1$
                + "ValueTree / FixedArray / ValueList (English or Russian) - this one names no type this " //$NON-NLS-1$
                + "platform version knows."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.DCS_PARAMETER)
        {
            // Produced types and the form-only platform values are not built here, so the general
            // inventory would advertise kinds this target refuses (issue #920).
            return "Unknown type kind '" + kind + "'. A data-composition parameter or field takes String / " //$NON-NLS-1$ //$NON-NLS-2$
                + "Number / Boolean / Date / ValueStorage / UUID, " + STANDARD_PERIOD + " (" + RU_STANDARD_PERIOD //$NON-NLS-1$ //$NON-NLS-2$
                + "), a DefinedType ({kind:'DefinedType', ref:'Name'}), a characteristic value " //$NON-NLS-1$
                + "({kind:'Characteristic', ref:'Name'}), or a reference " //$NON-NLS-1$
                + "({kind:'Ref', ref:'Catalog.Name'}, {kind:'Ref', ref:'CatalogRef.Name'} or " //$NON-NLS-1$
                + "{kind:'CatalogRef', ref:'Name'}) - this one names no type this platform version knows."; //$NON-NLS-1$
        }
        return "Unknown type kind '" + kind //$NON-NLS-1$
            + "'. Use String / Number / Boolean / Date / ValueStorage / " //$NON-NLS-1$
            + "UUID, ValueTable / ValueTree (in-memory collections - a FORM attribute or a " //$NON-NLS-1$
            + "DefinedType's own type only), a " //$NON-NLS-1$
            + "DefinedType ({kind:'DefinedType', ref:'Name'} or {kind:'DefinedType.Name'}), a " //$NON-NLS-1$
            + "produced type ({kind:'DocumentObject', ref:'Invoice'} or " //$NON-NLS-1$
            + "{kind:'ExchangePlanObject'}), or a reference ({kind:'Ref', ref:'Type.Name'}). On a " //$NON-NLS-1$
            + "FORM attribute any platform type name " //$NON-NLS-1$
            + "also works (ValueList / SpreadsheetDocument / Chart / StandardPeriod / ..., English or " //$NON-NLS-1$
            + "Russian) - this one names no type this platform version knows."; //$NON-NLS-1$
    }

    private static boolean isEventSourceProducedType(ProducedTypeKind producedKind)
    {
        for (String suffix : EVENT_SOURCE_PRODUCED_TYPE_SUFFIXES)
        {
            if (suffix.equals(producedKind.producedSuffix))
            {
                return true;
            }
        }
        return false;
    }

    private static String eventSourceProducedTypeRefusal(String kind)
    {
        return "Type kind '" + kind + "' cannot be used as an event subscription's source: an " //$NON-NLS-1$ //$NON-NLS-2$
            + "event subscription's source is an object that publishes write events. Accepted " //$NON-NLS-1$
            + "produced-type suffixes: " + String.join(", ", EVENT_SOURCE_PRODUCED_TYPE_SUFFIXES) //$NON-NLS-1$ //$NON-NLS-2$
            + "."; //$NON-NLS-1$
    }

    /**
     * Whether {@code typeTarget} builds the whole vocabulary a FORM attribute builds: concrete produced
     * types, the in-memory collections and any platform type the version knows. A
     * {@link TypeTarget#DEFINED_TYPE} builds it too, and then leaves the verdict on every built item to
     * EDT's DefinedType category.
     */
    private static boolean buildsFormVocabulary(TypeTarget typeTarget)
    {
        return typeTarget == TypeTarget.FORM_ATTRIBUTE || typeTarget == TypeTarget.DEFINED_TYPE;
    }

    /** Adds one concrete model-owned produced Type to the non-containment type list. */
    private static Result addConcreteProducedType(TypeDescription td, JsonObject item, String kind,
        ProducedTypeKind producedKind, MetadataScope scope, boolean isExtensionProject,
        TypeTarget typeTarget)
    {
        if (typeTarget != TypeTarget.EVENT_SOURCE && !buildsFormVocabulary(typeTarget))
        {
            return error(producedTypeRefusal(kind));
        }
        if (producedKind.isNested())
        {
            // The advice must name the CANONICAL produced type, not replay the caller's spelling:
            // the nested split accepts a plural segment (RecalculationsRecordSet) that the platform
            // type index does not publish, so echoing it hands back a retry that cannot resolve.
            String canonical = producedKind.hasKnownMetadataType()
                ? producedKind.canonicalKind() : kind;
            // A defined type gets no retry (issue #727): EDT's DefinedType category takes a one-segment
            // name only from a fixed list of platform values (and the SettingsStorageManager type set),
            // so the abstract form would be refused in turn.
            String retry = typeTarget == TypeTarget.DEFINED_TYPE
                ? " A defined type does not take its abstract form either: EDT's DefinedType type editor " //$NON-NLS-1$
                    + "does not offer it. Remove it from the defined type's type list." //$NON-NLS-1$
                : " Pass {kind:'" + canonical + "'} without ref to use its abstract form."; //$NON-NLS-1$ //$NON-NLS-2$
            if ("Recalculation".equals(producedKind.englishMetadataType)) //$NON-NLS-1$
            {
                return error("Type kind '" + kind + "' is a produced type of a NESTED object (" //$NON-NLS-1$ //$NON-NLS-2$
                    + producedKind.englishMetadataType + " lives inside its owning register" //$NON-NLS-1$
                    + "), which cannot be addressed by ref." + retry); //$NON-NLS-1$
            }
            return error("Type kind '" + kind + "' is a produced type of a NESTED object; a nested " //$NON-NLS-1$ //$NON-NLS-2$
                + "object is addressed through its owner, not by ref." + retry); //$NON-NLS-1$
        }
        String rawRef = jsonString(item.get("ref")); //$NON-NLS-1$
        if (rawRef == null || rawRef.trim().isEmpty())
        {
            return error("Type kind '" + kind + "' requires a non-empty 'ref'. Pass the object's bare " //$NON-NLS-1$ //$NON-NLS-2$
                + "Name or a qualified metadata FQN such as '" + producedKind.englishMetadataType //$NON-NLS-1$
                + ".Name'."); //$NON-NLS-1$
        }
        String ref = rawRef.trim();

        int dot = ref.indexOf('.');
        if (dot > 0)
        {
            String refToken = ref.substring(0, dot);
            String refEnglishType = MetadataTypeUtils.toEnglishSingular(refToken);
            if (refEnglishType != null
                && !producedKind.englishMetadataType.equalsIgnoreCase(refEnglishType))
            {
                return error("Type kind '" + kind + "' selects metadata type '" //$NON-NLS-1$ //$NON-NLS-2$
                    + producedKind.englishMetadataType + "', but qualified ref '" + ref //$NON-NLS-1$ //$NON-NLS-2$
                    + "' selects metadata type '" + refEnglishType + "'. Make the kind and ref type " //$NON-NLS-1$ //$NON-NLS-2$
                    + "tokens match, or pass the bare object Name as ref."); //$NON-NLS-1$
            }
        }

        MdObject target = resolveProducedTypeTarget(scope, producedKind, ref);
        if (target == null)
        {
            return error("Cannot resolve the reference target for kind '" + kind + "' ref '" //$NON-NLS-1$ //$NON-NLS-2$
                + ref + "'. Use {kind:'" + producedKind.englishMetadataType //$NON-NLS-1$ //$NON-NLS-2$
                + producedKind.producedSuffix + "', ref:'Name'} or pass ref:'" //$NON-NLS-1$
                + producedKind.englishMetadataType + ".Name', and check the object exists." //$NON-NLS-1$
                + extensionAdoptHint(isExtensionProject));
        }

        MdTypes producedTypes;
        RuntimeException readFailure = null;
        try
        {
            producedTypes = MdClassUtil.getProducedTypes(target);
        }
        catch (RuntimeException e)
        {
            producedTypes = null;
            readFailure = e;
        }
        String objectFqn = producedKind.englishMetadataType + "." + target.getName(); //$NON-NLS-1$
        if (producedTypes == null || producedTypes.eClass() == null)
        {
            return platformError("Object '" + objectFqn + "' " + PRODUCED_TYPES_UNAVAILABLE //$NON-NLS-1$ //$NON-NLS-2$
                + " Wait for project indexing to finish, run revalidate_objects for the object " //$NON-NLS-1$
                + "if needed, and retry.", readFailure); //$NON-NLS-1$
        }

        EStructuralFeature feature =
            producedTypes.eClass().getEStructuralFeature(producedKind.featureName);
        if (feature == null)
        {
            return error(unsupportedProducedType(objectFqn, kind, producedKind, producedTypes));
        }

        MdType mdType;
        Type modelType;
        try
        {
            Object value = producedTypes.eGet(feature);
            mdType = value instanceof MdType ? (MdType)value : null;
            modelType = mdType != null ? mdType.getType() : null;
        }
        catch (RuntimeException e)
        {
            modelType = null;
            readFailure = e;
        }
        if (modelType == null)
        {
            return platformError("Object '" + objectFqn + "' offers produced type '" //$NON-NLS-1$ //$NON-NLS-2$
                + producedKind.englishMetadataType + producedKind.producedSuffix + "', but its " //$NON-NLS-1$
                + "producedTypes/" + producedKind.featureName + PRODUCED_TYPE_CHAIN_UNAVAILABLE + " " //$NON-NLS-1$ //$NON-NLS-2$
                + "Wait for project indexing to finish, run revalidate_objects for the object if " //$NON-NLS-1$
                + "needed, and retry. Available produced types: " //$NON-NLS-1$
                + availableProducedTypeKinds(producedTypes, producedKind.englishMetadataType) + ".", //$NON-NLS-1$
                readFailure);
        }

        // TypeDescription.types is NON-containment: share the model-owned Type, do not copy it.
        td.getTypes().add(modelType);
        return null;
    }

    private static MdObject resolveProducedTypeTarget(MetadataScope scope,
        ProducedTypeKind producedKind, String ref)
    {
        // An external-objects form can name both its project's own objects and objects from the
        // linked configuration. Consult the scope first: if both roots ever expose the same
        // type+Name, the object owned by this project wins. Only an external scope gets the linked-
        // configuration fallback; an ordinary scope already delegates to its Configuration, so its
        // single-root result (including a miss) remains exactly unchanged.
        if (ref.indexOf('.') < 0)
        {
            MdObject target = scope.findObject(producedKind.englishMetadataType, ref);
            if (target != null || !scope.isExternalObjects())
            {
                return target;
            }
            return MetadataTypeUtils.findObject(scope.configuration(),
                producedKind.englishMetadataType, ref);
        }
        MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(scope, ref);
        if ((node == null || !node.topLevel) && scope.isExternalObjects())
        {
            node = MetadataNodeResolver.resolveExisting(scope.configuration(), ref);
        }
        return node != null && node.topLevel ? node.object : null;
    }

    private static String unsupportedProducedType(String objectFqn, String kind,
        ProducedTypeKind producedKind, MdTypes producedTypes)
    {
        return "Object '" + objectFqn + "' does not offer produced type '" //$NON-NLS-1$ //$NON-NLS-2$
            + producedKind.producedSuffix + "' requested by kind '" + kind + "'. It offers: " //$NON-NLS-1$ //$NON-NLS-2$
            + availableProducedTypeKinds(producedTypes, producedKind.englishMetadataType)
            + ". Use one of those kinds, or choose an object whose produced types include '" //$NON-NLS-1$
            + producedKind.producedSuffix + "'."; //$NON-NLS-1$
    }

    private static String availableProducedTypeKinds(MdTypes producedTypes, String englishMetadataType)
    {
        List<String> available = new ArrayList<>();
        if (producedTypes != null && producedTypes.eClass() != null)
        {
            for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
            {
                if (producedTypes.eClass().getEStructuralFeature(suffix.featureName) != null)
                {
                    available.add(englishMetadataType + suffix.english);
                }
            }
        }
        return available.isEmpty()
            ? "none from the Object / Manager / Record / RecordSet / RecordManager / ValueManager / " //$NON-NLS-1$
                + "RecordKey / List / Selection / Ref family" : String.join(", ", available); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String unknownProducedTypePrefix(String kind, ProducedTypeKind producedKind)
    {
        return "Type kind '" + kind + "' uses produced-type suffix '" //$NON-NLS-1$ //$NON-NLS-2$
            + producedKind.producedSuffix + "', but prefix '" + producedKind.prefix //$NON-NLS-1$
            + "' is not a known metadata type token. Replace it with a supported English or Russian " //$NON-NLS-1$
            + "metadata type token, for example {kind:'Document" + producedKind.producedSuffix //$NON-NLS-1$
            + "', ref:'Invoice'}."; //$NON-NLS-1$
    }

    /** Adds a DefinedType's or characteristic chart's model-owned TypeSet without expanding it. */
    private static Result addContainerTypeSet(TypeDescription td, MdObject owner, String requested,
        String typeKind)
    {
        TypeItem typeSet = null;
        try
        {
            MdTypes producedTypes = MdClassUtil.getProducedTypes(owner);
            EObject containerType = featureValue(producedTypes, "containerType", EObject.class); //$NON-NLS-1$
            typeSet = featureValue(containerType, "typeSet", TypeItem.class); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            return platformError(unavailableContainerTypeChain(requested, typeKind), e);
        }
        if (typeSet == null)
        {
            return platformError(unavailableContainerTypeChain(requested, typeKind));
        }
        // TypeDescription.types is NON-containment: share the model-owned TypeSet, do not copy it.
        td.getTypes().add(typeSet);
        return null;
    }

    private static String unavailableContainerTypeChain(String requested, String typeKind)
    {
        return typeKind + " '" + requested + "' resolved, but " + CONTAINER_TYPE_CHAIN_UNAVAILABLE + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "Wait for project indexing to finish, run revalidate_objects for the " + typeKind + " if " //$NON-NLS-1$ //$NON-NLS-2$
            + "needed, and retry."; //$NON-NLS-1$
    }

    private static boolean isCharacteristicKind(String kind)
    {
        return kind != null && (CHARACTERISTIC_KIND.equalsIgnoreCase(kind.trim())
            || RU_CHARACTERISTIC_KIND.equalsIgnoreCase(kind.trim()));
    }

    /** The token is bilingual; the remaining segment is the chart's programmatic Name. */
    private static String inlineCharacteristicName(String kind)
    {
        if (kind == null)
        {
            return null;
        }
        String candidate = kind.trim();
        int dot = candidate.indexOf('.');
        return dot > 0 && dot < candidate.length() - 1 && isCharacteristicKind(candidate.substring(0, dot))
            ? candidate.substring(dot + 1) : null;
    }

    /** Reads one named EMF feature without depending on a per-kind generated holder interface. */
    private static <T> T featureValue(EObject owner, String featureName, Class<T> valueClass)
    {
        if (owner == null || owner.eClass() == null)
        {
            return null;
        }
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature == null)
        {
            return null;
        }
        Object value = owner.eGet(feature);
        return valueClass.isInstance(value) ? valueClass.cast(value) : null;
    }

    private static String unresolvedDefinedType(String kind, String ref, boolean isExtensionProject)
    {
        String requested = isInlineDefinedTypeKind(kind) ? kind : kind + "." + ref; //$NON-NLS-1$
        return "Cannot resolve the reference target for DefinedType '" + requested + "'. Use " //$NON-NLS-1$ //$NON-NLS-2$
            + "{kind:'DefinedType', ref:'Name'}, {kind:'Ref', ref:'DefinedType.Name'}, or " //$NON-NLS-1$
            + "{kind:'DefinedType.Name'}, and check the object exists." //$NON-NLS-1$
            + extensionAdoptHint(isExtensionProject);
    }

    /** The platform pseudo-type name a form list attribute carries, in both languages. */
    private static final String RU_DYNAMIC_LIST = MetadataLanguageUtils.cp(0x0414, 0x0438, 0x043d, 0x0430,
        0x043c, 0x0438, 0x0447, 0x0435, 0x0441, 0x043a, 0x0438, 0x0439, 0x0421, 0x043f, 0x0438, 0x0441,
        0x043e, 0x043a); // DinamicheskijSpisok

    /**
     * Whether {@code kind} names the {@code DynamicList} pseudo-type. It resolves like any other platform
     * type, but a dynamic list is NOT just a value type: it also needs its {@code DynamicListExtInfo}
     * query settings, which {@code modify_metadata}'s {@code queryText} / {@code mainTable} path owns
     * (and which prompts its own conversion consent). Building it from a bare {@code type} spec would
     * produce a list with no query, so the spec refuses it and names the property that does the job.
     *
     * @param kind the raw {@code kind} token from the spec
     * @return {@code true} for the dynamic-list pseudo-type in either language
     */
    static boolean isDynamicListKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        return DYNAMIC_LIST_TYPE.equalsIgnoreCase(k) || RU_DYNAMIC_LIST.equalsIgnoreCase(k);
    }

    /** The refusal of a bare {@code DynamicList} type spec, naming the property that builds one. */
    private static String dynamicListKindRefusal(String kind)
    {
        return "Type kind '" + kind + "' is the dynamic-list pseudo-type, which a bare type spec " //$NON-NLS-1$ //$NON-NLS-2$
            + "cannot build: a dynamic list also needs its query. Convert the form attribute with the " //$NON-NLS-1$
            + "'queryText' property instead (optionally with 'customQuery' / 'mainTable'), e.g. " //$NON-NLS-1$
            + "{name:'queryText', value:'SELECT Ref FROM Catalog.Products'}."; //$NON-NLS-1$
    }

    /**
     * The refusal of a platform type this version DOES know but which this tool does not build for the
     * target at hand (SpreadsheetDocument, Chart, ValueList, StandardPeriod, ...): a FORM attribute takes
     * it, and so does a DefinedType's own type when EDT's DefinedType category offers it (issue #727), so
     * no wording may call a form attribute the ONLY place it is built. Worded per TARGET like
     * {@link #collectionKindRefusal}, and worded as a statement about what this TOOL builds rather than
     * about what the platform can store: the reachable set here is the whole platform type system, so a
     * blanket "the database cannot hold this" would over-claim for its edges. What every target can say
     * truthfully is where the type IS accepted.
     * <p>
     * The type is named as RECOGNIZED (it is) rather than as unknown - the "Unknown type kind" wording
     * sent callers hunting for a spelling mistake that was not there (issue #369).
     *
     * @param kind the requested kind, as the caller spelled it
     * @param typeTarget what the type description was being built for
     * @return the actionable refusal
     */
    private static String formOnlyTypeRefusal(String kind, TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DCS_PARAMETER)
        {
            return "Type kind '" + kind + "' is a platform value this tool does not build for a " //$NON-NLS-1$ //$NON-NLS-2$
                + "data-composition parameter: it belongs on a FORM attribute (fqn " //$NON-NLS-1$
                + "'Type.Object.Form.FormName.Attribute.Name'). Give " //$NON-NLS-1$
                + "the parameter a primitive, " + STANDARD_PERIOD + " or a reference type instead."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (typeTarget == TypeTarget.SESSION_PARAMETER)
        {
            return "Type kind '" + kind + "' is a platform value this tool does not build for a " //$NON-NLS-1$ //$NON-NLS-2$
                + "session parameter. " + SESSION_PARAMETER_VOCABULARY; //$NON-NLS-1$
        }
        return "Type kind '" + kind + "' is a platform value this tool does not build for a stored " //$NON-NLS-1$ //$NON-NLS-2$
            + "metadata feature: it belongs on a FORM attribute (fqn " //$NON-NLS-1$
            + "'Type.Object.Form.FormName.Attribute.Name'). Set " //$NON-NLS-1$
            + "it on a form attribute; a stored feature takes String / Number / Boolean / Date / " //$NON-NLS-1$
            + "ValueStorage / UUID or a reference ({kind:'Ref', ref:'Type.Name'})."; //$NON-NLS-1$
    }

    /** The refusal of a runtime produced type on an ordinary persisted metadata feature. */
    private static String producedTypeRefusal(String kind)
    {
        return "Type kind '" + kind + "' is a runtime object type: it belongs on an event " //$NON-NLS-1$ //$NON-NLS-2$
            + "subscription's 'source' or on a FORM attribute (fqn " //$NON-NLS-1$
            + "'Type.Object.Form.FormName.Attribute.Name'). A stored metadata feature takes a " //$NON-NLS-1$
            + "reference ({kind:'Ref', ref:'Type.Name'}) or a primitive " //$NON-NLS-1$
            + "(String / Number / Boolean / Date) instead."; //$NON-NLS-1$
    }

    /**
     * The refusal of an in-memory collection kind, worded for the TARGET that refused it. The stored
     * metadata wording ("never in a stored metadata feature", "use {@code ValueStorage}") is TRUE only
     * for a persisted feature; a DCS parameter is neither stored nor served by {@code ValueStorage}, so
     * repeating it there would state a platform fact that does not hold and give advice that does not
     * apply (issue #295 review). Each target claims only what is true of it.
     *
     * @param kind the requested collection kind
     * @param typeTarget what the type description was being built for
     * @return the actionable refusal
     */
    private static String collectionKindRefusal(String kind, TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DCS_PARAMETER)
        {
            return "Type kind '" + kind + "' is an IN-MEMORY collection, and this tool does not build " //$NON-NLS-1$ //$NON-NLS-2$
                + "one for a data-composition parameter: the collection kinds belong on a FORM " //$NON-NLS-1$
                + "attribute (fqn 'Type.Object.Form.FormName.Attribute.Name'). Give the parameter a " //$NON-NLS-1$
                + "primitive or a reference type instead."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.SESSION_PARAMETER)
        {
            return "Type kind '" + kind + "' is a collection this tool does not build for a session " //$NON-NLS-1$ //$NON-NLS-2$
                + "parameter. " + SESSION_PARAMETER_VOCABULARY; //$NON-NLS-1$
        }
        return "Type kind '" + kind + "' is an IN-MEMORY collection: the platform holds it " //$NON-NLS-1$ //$NON-NLS-2$
            + "only in a FORM attribute (fqn 'Type.Object.Form.FormName.Attribute.Name'), " //$NON-NLS-1$
            + "never in a stored metadata feature. Set it on a form attribute, or use " //$NON-NLS-1$
            + "{kind:'ValueStorage'} to persist arbitrary data here."; //$NON-NLS-1$
    }

    /**
     * Resolves a NO-QUALIFIER platform type (ValueStorage / UUID / ValueTable / ValueTree) by trying
     * each candidate proxy name in order and adding the first one that resolves to a real {@link TypeItem}.
     * {@code createProxy} THROWS for a name the provider does not know (verified in issue #262), so
     * each attempt is guarded; this tolerates a platform-version rename of the same type (the
     * candidate list is name-tolerance, never a retry of a DIFFERENT type). Mirrors the try/catch
     * idiom {@link FormElementWriter#resolveType} already uses for the same reason.
     *
     * @param td the type description to append the resolved type to
     * @param provider the platform type provider
     * @param candidates the proxy names to try, in resolution order
     * @return {@code null} on success, or the platform failure naming every tried candidate name
     */
    private static Result addSimplePlatformType(TypeDescription td, IEObjectProvider provider, String[] candidates)
    {
        RuntimeException crash = null;
        for (String candidate : candidates)
        {
            TypeProbe probe = probeTypeItem(provider, candidate);
            if (probe.item() != null)
            {
                td.getTypes().add(probe.item());
                return null;
            }
            if (crash == null)
            {
                crash = probe.crash();
            }
        }
        // A KNOWN kind the present provider built under none of its names is the platform's failure.
        return platformError(PLATFORM_TYPE_NOT_CREATED + " Tried: " + String.join(", ", candidates) + ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            crash);
    }

    /** Opens the error for a KNOWN kind the present provider did not build - a platform failure. */
    private static final String PLATFORM_TYPE_NOT_CREATED = "Could not create the platform type."; //$NON-NLS-1$

    /** A known primitive the provider did not build - opened like every other platform-type failure. */
    static String primitiveNotCreated(String primitive)
    {
        return PLATFORM_TYPE_NOT_CREATED + " Tried: " + primitive + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A resolved object whose produced types the platform did not yield - not the spec's fault. */
    private static final String PRODUCED_TYPES_UNAVAILABLE =
        "resolved, but its produced types are not available yet."; //$NON-NLS-1$

    /** A resolved reference kind whose produced Ref type the platform did not yield - not the spec's fault. */
    private static final String REF_TYPE_UNAVAILABLE =
        "resolved, but its Ref type is not available yet."; //$NON-NLS-1$

    /** A produced type whose model type chain the platform did not yield - not the spec's fault. */
    private static final String PRODUCED_TYPE_CHAIN_UNAVAILABLE = "/type chain is not available yet."; //$NON-NLS-1$

    /** An existing metadata type set whose produced chain the platform did not yield. */
    private static final String CONTAINER_TYPE_CHAIN_UNAVAILABLE =
        "its producedTypes/containerType/typeSet chain is not available yet."; //$NON-NLS-1$

    /**
     * What the provider answered for one name: the built item, or the exception of a name it KNOWS
     * but failed to build; both {@code null} means the name is unknown (or there is no provider).
     */
    record TypeProbe(TypeItem item, RuntimeException crash)
    {
    }

    /**
     * Creates the proxy for {@code name}. The provider THROWS for an unknown name, so a throw is told
     * apart by asking whether the provider has a description for that name: only a KNOWN name's throw
     * is kept as the provider's own failure. A {@code null} provider resolves nothing (the tests
     * exercise the refusal branches without one).
     */
    static TypeProbe probeTypeItem(IEObjectProvider provider, String name)
    {
        return probeTypeItem(provider, name, false);
    }

    /**
     * {@link #probeTypeItem(IEObjectProvider, String)}, where {@code known} says the caller already knows
     * the platform declares {@code name}: its throw is then kept as the provider's failure whatever the
     * provider's own lookup answers.
     */
    static TypeProbe probeTypeItem(IEObjectProvider provider, String name, boolean known)
    {
        if (provider == null)
        {
            return new TypeProbe(null, null);
        }
        try
        {
            EObject proxy = provider.createProxy(name);
            return new TypeProbe((proxy instanceof TypeItem) ? (TypeItem)proxy : null, null);
        }
        catch (RuntimeException e)
        {
            return new TypeProbe(null, known || knowsName(provider, name, e) ? e : null);
        }
    }

    /**
     * Whether {@code <EnglishType>Ref} names a metadata type whose objects have a Ref type, read off the
     * metamodel ({@code <Type>.producedTypes.refType}), never a list kept here: {@code DocumentRef} yes,
     * {@code InformationRegisterRef} no.
     */
    static boolean hasRefType(String canonicalRefName)
    {
        String suffix = refTypeSuffix().english;
        if (canonicalRefName == null || !canonicalRefName.endsWith(suffix))
        {
            return false;
        }
        EClassifier type = MdClassPackage.eINSTANCE
            .getEClassifier(canonicalRefName.substring(0, canonicalRefName.length() - suffix.length()));
        if (!(type instanceof EClass))
        {
            return false;
        }
        EStructuralFeature produced = ((EClass)type).getEStructuralFeature("producedTypes"); //$NON-NLS-1$
        return produced instanceof EReference
            && ((EReference)produced).getEReferenceType().getEStructuralFeature("refType") != null; //$NON-NLS-1$
    }

    /** Whether the provider indexes {@code name}; a lookup that itself fails counts as known. */
    private static boolean knowsName(IEObjectProvider provider, String name, RuntimeException failure)
    {
        try
        {
            return provider.getEObjectDescription(name) != null;
        }
        catch (RuntimeException e)
        {
            failure.addSuppressed(e);
            return true;
        }
    }

    private static void applyQualifiers(TypeDescription td, JsonObject item, String primitive)
    {
        if ("String".equals(primitive)) //$NON-NLS-1$
        {
            Integer length = asInt(item.get("length")); //$NON-NLS-1$
            if (length != null)
            {
                StringQualifiers q = McoreFactory.eINSTANCE.createStringQualifiers();
                q.setLength(length.intValue());
                q.setFixed(asBool(item.get("fixed"), false)); //$NON-NLS-1$
                td.setStringQualifiers(q);
            }
        }
        else if ("Number".equals(primitive)) //$NON-NLS-1$
        {
            Integer precision = asInt(item.get("precision")); //$NON-NLS-1$
            if (precision != null)
            {
                Integer scale = asInt(item.get("scale")); //$NON-NLS-1$
                NumberQualifiers q = McoreFactory.eINSTANCE.createNumberQualifiers();
                q.setPrecision(precision.intValue());
                q.setScale(scale != null ? scale.intValue() : 0);
                q.setNonNegative(asBool(item.get("nonNegative"), false)); //$NON-NLS-1$
                td.setNumberQualifiers(q);
            }
        }
        else if ("Date".equals(primitive)) //$NON-NLS-1$
        {
            DateQualifiers q = McoreFactory.eINSTANCE.createDateQualifiers();
            q.setDateFractions(parseFractions(asString(item.get("fractions")))); //$NON-NLS-1$
            td.setDateQualifiers(q);
        }
    }

    /**
     * A reference-shaped kind is DefinedType, literal Ref, or a {@code <Type>Ref} token - with the Ref
     * suffix in either language ({@code CatalogRef} / {@code СправочникСсылка}), the platform naming
     * catalogue's own Ref entry rather than a second spelling list.
     */
    static boolean isRefKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = Objects.requireNonNull(kind.trim());
        return isDefinedTypeKind(k) || k.equalsIgnoreCase("Ref") || isTypedRefKind(k); //$NON-NLS-1$
    }

    /**
     * Whether {@code kind} is a {@code <Type>Ref} token: a non-empty prefix followed by the Ref suffix in
     * either language. With {@code ref} it names one object's reference type ({@code CatalogRef.Goods});
     * without it, the generic reference type set the platform declares under that name
     * ({@code CatalogRef}, {@code DocumentRef}, {@code AnyRef}, ...; issue #966).
     */
    static boolean isTypedRefKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        int suffixLength = matchingSuffixLength(k, refTypeSuffix());
        return suffixLength > 0 && k.length() > suffixLength && !isDefinedTypeKind(k);
    }

    /**
     * Adds the generic reference type set a {@code <Type>Ref} kind names without {@code ref} - the
     * platform's {@code DocumentRef} / {@code ДокументСсылка} "any document" type (issue #966). It is the
     * platform type provider's own {@code TypeSet} (the one EDT's type editor lists and a {@code .mdo}
     * stores as {@code <types>DocumentRef</types>}), never a list kept here: a name the provider does not
     * index as a type set is refused as unknown. Which FEATURE may hold it is EDT's call too
     * ({@link GenericReferenceTypeOffer} for a stored feature, the DefinedType category, the form type
     * picker); a data-composition parameter and an event-subscription source are not built here.
     */
    private static Result addGenericReferenceType(TypeDescription td, String kind, IEObjectProvider provider,
        TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DCS_PARAMETER || typeTarget == TypeTarget.EVENT_SOURCE)
        {
            return error("Type kind '" + kind + "' without ref is the generic reference type (any object of " //$NON-NLS-1$ //$NON-NLS-2$
                + "that kind), which this tool does not build for " //$NON-NLS-1$
                + (typeTarget == TypeTarget.DCS_PARAMETER ? "a data-composition parameter" //$NON-NLS-1$
                    : "an event subscription's source") //$NON-NLS-1$
                + ". Name the object: {kind:'" + kind + "', ref:'Name'}."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String canonical = canonicalGenericReferenceName(kind);
        // A kind over a metadata type whose objects HAVE a Ref type names a generic reference the platform
        // declares, so the provider's throw on it is its own failure even when its lookup is empty (#970).
        boolean declared = canonical != null && hasRefType(canonical);
        TypeProbe probe = probeTypeItem(provider, kind, declared && canonical.equals(kind.trim()));
        if (probe.item() == null && probe.crash() == null && canonical != null && !canonical.equals(kind))
        {
            probe = probeTypeItem(provider, canonical, declared);
        }
        if (probe.crash() != null)
        {
            return platformError(PLATFORM_TYPE_NOT_CREATED + " Tried: " + kind + ".", probe.crash()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        TypeItem item = probe.item();
        if (item == null || item.eClass() == null || !McorePackage.Literals.TYPE_SET.isSuperTypeOf(item.eClass()))
        {
            return error("Type kind '" + kind + "' without ref names no generic reference type this platform " //$NON-NLS-1$ //$NON-NLS-2$
                + "version knows. A generic reference is a reference kind such as {kind:'DocumentRef'} or " //$NON-NLS-1$
                + "{kind:'CatalogRef'} (also AnyRef, or the Russian spelling); a reference to one object is " //$NON-NLS-1$
                + "{kind:'" + kind + "', ref:'Name'} or {kind:'Ref', ref:'Type.Name'}."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        td.getTypes().add(item);
        return null;
    }

    /**
     * The English name of the generic reference type a {@code <MetadataType>Ref} kind spells in any
     * language or case ({@code ДокументСсылка} / {@code documentref} name {@code DocumentRef}); {@code null}
     * when the prefix is no metadata type token ({@code AnyRef} is then looked up as spelled).
     */
    static String canonicalGenericReferenceName(String kind)
    {
        if (!isTypedRefKind(kind))
        {
            return null;
        }
        String k = kind.trim();
        String english = MetadataTypeUtils.toEnglishSingular(
            k.substring(0, k.length() - matchingSuffixLength(k, refTypeSuffix())));
        return english == null || DEFINED_TYPE_KIND.equals(english) ? null : english + refTypeSuffix().english;
    }

    /**
     * The pointer appended when a literal {@code Ref} names a metadata TYPE rather than an object
     * ({@code {kind:'Ref', ref:'Document'}} or {@code ref:'DocumentRef'}): the generic reference to any
     * object of that kind is its own kind without ref - one grammar, not a second spelling of it (#966).
     */
    private static String genericReferenceHint(String kind, String ref)
    {
        if (!"Ref".equalsIgnoreCase(kind.trim()) || ref == null || ref.trim().indexOf('.') >= 0) //$NON-NLS-1$
        {
            return ""; //$NON-NLS-1$
        }
        String token = ref.trim();
        String generic = canonicalGenericReferenceName(token);
        if (generic == null)
        {
            String english = MetadataTypeUtils.toEnglishSingular(token);
            generic = english == null || DEFINED_TYPE_KIND.equals(english) ? null
                : english + refTypeSuffix().english;
        }
        return generic == null ? "" //$NON-NLS-1$
            : " '" + token + "' names a metadata type, not an object: the generic reference to any object " //$NON-NLS-1$ //$NON-NLS-2$
                + "of that kind is {kind:'" + generic + "'} without ref."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether the kind names the platform's StandardPeriod, in either language and in ANY case: the DCS
     * value spec spells the same type {@code standardPeriod} (issue #920).
     */
    static boolean isStandardPeriodKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        return STANDARD_PERIOD.equalsIgnoreCase(k) || RU_STANDARD_PERIOD.equalsIgnoreCase(k);
    }

    /** Whether the kind is the explicit bilingual DefinedType token (without an inline object name). */
    static boolean isDefinedTypeKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        return DEFINED_TYPE_KIND.equalsIgnoreCase(k) || RU_DEFINED_TYPE_KIND.equalsIgnoreCase(k);
    }

    /** Whether the whole kind is a bilingual DefinedType FQN such as DefinedType.MoneyAmount. */
    static boolean isInlineDefinedTypeKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String normalized = MetadataTypeUtils.normalizeFqn(kind.trim());
        String prefix = DEFINED_TYPE_KIND + "."; //$NON-NLS-1$
        return normalized != null && normalized.length() > prefix.length()
            && normalized.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static boolean isDefinedType(MdObject object)
    {
        return object != null && object.eClass() != null
            && MdClassPackage.Literals.DEFINED_TYPE.isSuperTypeOf(object.eClass());
    }

    /**
     * The extension-adopt hint appended to an unresolved-reference error (issue #262 "Мелочь (UX)"): a
     * reference target that exists in the BASE configuration is simply invisible to an EXTENSION
     * project's resolvers until it is adopted, and the plain "not found" wording gives no clue why. Empty
     * (never {@code null}) for a base-configuration project, so callers can append it unconditionally.
     *
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @return the hint sentence (with a leading space), or an empty string
     */
    static String extensionAdoptHint(boolean isExtensionProject)
    {
        return isExtensionProject
            ? " If this is an extension project, adopt the target object from the base " //$NON-NLS-1$
                + "configuration first (adopt_metadata_object) and retry." //$NON-NLS-1$
            : ""; //$NON-NLS-1$
    }

    private static MdObject resolveRefTarget(Configuration config, String kind, String ref)
    {
        if (ref == null || ref.isEmpty())
        {
            return null;
        }
        if (isDefinedTypeKind(kind))
        {
            return MetadataTypeUtils.findObject(config, kind, ref);
        }
        if (kind.equalsIgnoreCase("Ref")) //$NON-NLS-1$
        {
            // ref is a full FQN ('Type.Name'), or the reference TYPE name the platform stores and every
            // read prints ('CatalogRef.Name', issue #920); resolve it bilingually.
            String address = objectAddressOfRefTypeName(ref);
            MetadataNodeResolver.MetadataNode node =
                MetadataNodeResolver.resolveExisting(config, address != null ? address : ref);
            return node != null ? node.object : null;
        }
        // kind is '<Type>Ref' (either language); the leading token is the type, ref is the object Name.
        String trimmed = kind.trim();
        String type = trimmed.substring(0, trimmed.length() - matchingSuffixLength(trimmed, refTypeSuffix()));
        return MetadataTypeUtils.findObject(config, type, ref);
    }

    /**
     * The object address a reference TYPE name stands for (issue #920): {@code CatalogRef.Goods}, or the
     * same name spelled with the Russian reference token, names {@code Catalog.Goods}. This is how the
     * platform names every object's Ref type - the {@code .mdo} / {@code .dcs} store it so and every read
     * prints it - so a caller copying a read type back into {@code {kind:'Ref', ref:...}} lands the same
     * type as the object address. The suffix is the platform naming catalogue's own Ref entry
     * ({@link #PRODUCED_TYPE_SUFFIXES}), never a second spelling list.
     *
     * @param ref the {@code ref} of a literal {@code Ref} kind
     * @return {@code <EnglishType>.<Name>} when {@code ref} is exactly {@code <TypeToken>Ref.<Name>} over a
     *     top-level metadata type other than DefinedType; {@code null} otherwise (an object address, a
     *     member address or anything else passes through unchanged)
     */
    static String objectAddressOfRefTypeName(String ref)
    {
        if (ref == null)
        {
            return null;
        }
        String candidate = ref.trim();
        int dot = candidate.indexOf('.');
        if (dot <= 0 || dot == candidate.length() - 1 || candidate.indexOf('.', dot + 1) >= 0)
        {
            return null;
        }
        String token = candidate.substring(0, dot);
        int suffixLength = matchingSuffixLength(token, refTypeSuffix());
        if (suffixLength < 0)
        {
            return null;
        }
        // A bare suffix leaves an empty prefix, which names no type.
        String englishType = MetadataTypeUtils.toEnglishSingular(token.substring(0, token.length() - suffixLength));
        if (englishType == null || DEFINED_TYPE_KIND.equals(englishType))
        {
            return null;
        }
        return englishType + candidate.substring(dot);
    }

    /** The naming catalogue's Ref entry ({@code Ref} / its Russian token, feature {@code refType}). */
    private static ProducedTypeSuffix refTypeSuffix()
    {
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            if ("refType".equals(suffix.featureName)) //$NON-NLS-1$
            {
                return suffix;
            }
        }
        throw new IllegalStateException("The produced-type catalogue has no Ref entry."); //$NON-NLS-1$
    }

    /** Maps a primitive kind to its canonical platform type name, or {@code null} if not a primitive. */
    static String normalizePrimitive(String kind)
    {
        if (kind == null)
        {
            return null;
        }
        switch (kind.trim().toLowerCase(Locale.ROOT))
        {
            case "строка": //$NON-NLS-1$
            case "string": //$NON-NLS-1$
                return "String"; //$NON-NLS-1$
            case "число": //$NON-NLS-1$
            case "number": //$NON-NLS-1$
                return "Number"; //$NON-NLS-1$
            case "булево": //$NON-NLS-1$
            case "boolean": //$NON-NLS-1$
            case "bool": //$NON-NLS-1$
                return "Boolean"; //$NON-NLS-1$
            case "дата": //$NON-NLS-1$
            case "date": //$NON-NLS-1$
                return "Date"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    /**
     * Maps a NO-QUALIFIER platform type kind (ValueStorage / UUID / ValueTable / ValueTree, bilingual,
     * case-insensitive) to its candidate platform proxy NAMES, in resolution order, or an empty array
     * when {@code kind} is none of them. The collection kinds (ValueTable / ValueTree) are in-memory
     * types: the platform stores them only in a FORM attribute, never in a database attribute (issue
     * #295). Unlike {@link #normalizePrimitive}, a kind here may carry MORE THAN ONE candidate name:
     * some platform versions expose the type under a different proxy name (issue #279), and
     * {@code createProxy} throws for a name it does not know, so the caller tries each name in turn -
     * {@link #addSimplePlatformType} does the trying. These kinds take no inline qualifiers
     * ({@link #applyQualifiers} is never invoked for them).
     *
     * @param kind the raw {@code kind} token from the spec
     * @return the candidate proxy names, or an empty array when {@code kind} is not one of the
     *             no-qualifier platform types (ValueStorage / UUID / ValueTable / ValueTree)
     */
    static String[] platformSimpleTypeCandidates(String kind)
    {
        if (kind == null)
        {
            return new String[0];
        }
        switch (kind.trim().toLowerCase(Locale.ROOT))
        {
            case "valuestorage": //$NON-NLS-1$
            case "хранилищезначения": //$NON-NLS-1$
                return new String[] { "ValueStorage" }; //$NON-NLS-1$
            case "uuid": //$NON-NLS-1$
            case "uniqueidentifier": //$NON-NLS-1$
            case "уникальныйидентификатор": //$NON-NLS-1$
                return new String[] { "UUID", "UniqueIdentifier" }; //$NON-NLS-1$ //$NON-NLS-2$
            case "valuetable": //$NON-NLS-1$
            case "таблицазначений": //$NON-NLS-1$
                return new String[] { "ValueTable" }; //$NON-NLS-1$
            case "valuetree": //$NON-NLS-1$
            case "деревозначений": //$NON-NLS-1$
                return new String[] { "ValueTree" }; //$NON-NLS-1$
            default:
                return new String[0];
        }
    }

    /**
     * Whether {@code kind} names an IN-MEMORY collection (ValueTable / ValueTree). Keyed off the
     * CANONICAL name {@link #platformSimpleTypeCandidates} resolves to, so the bilingual alias list
     * stays in exactly one place.
     *
     * @param kind the raw {@code kind} token from the spec
     * @return {@code true} for a collection kind, {@code false} for anything else
     */
    public static boolean isCollectionKind(String kind)
    {
        String[] candidates = platformSimpleTypeCandidates(kind);
        return candidates.length > 0
            && ("ValueTable".equals(candidates[0]) || "ValueTree".equals(candidates[0])); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** What a session parameter's type accepts, appended to each of its refusals. */
    private static final String SESSION_PARAMETER_VOCABULARY = "A session parameter takes FixedArray / " //$NON-NLS-1$
        + "FixedStructure / FixedMap, String / Number / Boolean / Date / ValueStorage / UUID or a " //$NON-NLS-1$
        + "reference ({kind:'Ref', ref:'Type.Name'}); for Array / Structure / Map use the Fixed " //$NON-NLS-1$
        + "counterpart."; //$NON-NLS-1$

    /**
     * Whether {@code kind} names a fixed collection (FixedArray / FixedStructure / FixedMap, English or
     * Russian) - the platform values a session parameter holds on top of the METADATA vocabulary.
     *
     * @param kind the raw {@code kind} token from the spec
     * @return {@code true} for a fixed collection kind
     */
    static boolean isFixedCollectionKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        switch (kind.trim().toLowerCase(Locale.ROOT))
        {
            case "fixedarray": //$NON-NLS-1$
            case "фиксированныймассив": //$NON-NLS-1$
            case "fixedstructure": //$NON-NLS-1$
            case "фиксированнаяструктура": //$NON-NLS-1$
            case "fixedmap": //$NON-NLS-1$
            case "фиксированноесоответствие": //$NON-NLS-1$
                return true;
            default:
                return false;
        }
    }

    /**
     * Whether {@code kindOrTypeName} names a platform type that owns NO addressable member - nothing a
     * dotted path can continue into. Answered for the spec vocabulary (a {@code kind} token) and for a
     * RESOLVED platform type name alike: the two coincide for every type this builder produces without
     * a reference, and the Russian names ARE the Russian kind aliases.
     *
     * <p>The classification is DERIVED from the maps a spec is resolved with -
     * {@link #platformSimpleTypeCandidates} for the no-qualifier platform types and
     * {@link #normalizePrimitive} for the qualified primitives - minus the collections
     * ({@link #isCollectionKind}), which own their {@code columns}. A kind added to the builder is
     * therefore classified here by construction, instead of being re-listed by every caller that needs
     * to know whether a path may continue: the caller-side list knew String / Number / Boolean / Date
     * and had silently fallen behind ValueStorage and UUID (issue #295 review).</p>
     *
     * <p>Not asked of the platform type system, on purpose. The query does exist
     * ({@code Type.getContextDef().allProperties()}), but the types on a form attribute are
     * {@link IEObjectProvider} PROXIES - which is why the readers go through {@code McoreUtil}, whose
     * accessors are proxy-aware - and a raw feature read of an unresolved proxy answers "no
     * properties", which is exactly the answer that REFUSES a path. A predicate whose failure mode is
     * indistinguishable from its refusal verdict cannot be used to refuse. Reference kinds answer
     * {@code false}: their members live in the metadata, which this classification deliberately does
     * not read.</p>
     *
     * @param kindOrTypeName a spec {@code kind} token or a resolved platform type name, either language
     * @return {@code true} only for a type this builder knows to own no addressable member
     */
    public static boolean isMemberlessType(String kindOrTypeName)
    {
        if (kindOrTypeName == null || kindOrTypeName.isEmpty())
        {
            return false;
        }
        if (platformSimpleTypeCandidates(kindOrTypeName).length > 0)
        {
            // ValueStorage / UUID hold one opaque value; ValueTable / ValueTree own their columns.
            return !isCollectionKind(kindOrTypeName);
        }
        return normalizePrimitiveTypeName(kindOrTypeName) != null;
    }

    /**
     * The canonical platform name of a PRIMITIVE, accepting a resolved Russian type name as well as
     * every EN {@code kind} token {@link #normalizePrimitive} maps. Kept beside it so the primitive
     * vocabulary lives in one place; the Russian names are read-side only (a spec still spells its
     * kinds the way the tool documents them).
     *
     * @param typeName a {@code kind} token or a resolved platform type name
     * @return the canonical EN name, or {@code null} when it names no primitive
     */
    private static String normalizePrimitiveTypeName(String typeName)
    {
        String canonical = normalizePrimitive(typeName);
        if (canonical != null)
        {
            return canonical;
        }
        String trimmed = Objects.requireNonNull(typeName).trim();
        for (int i = 0; i < RU_PRIMITIVE_NAMES.length; i++)
        {
            if (RU_PRIMITIVE_NAMES[i].equalsIgnoreCase(trimmed))
            {
                return EN_PRIMITIVE_NAMES[i];
            }
        }
        return null;
    }

    /** Parses the date-fractions name; defaults to date+time. */
    static DateFractions parseFractions(String fractions)
    {
        if (fractions == null)
        {
            return DateFractions.DATE_TIME;
        }
        switch (fractions.trim().toLowerCase(Locale.ROOT))
        {
            case "date": //$NON-NLS-1$
                return DateFractions.DATE;
            case "time": //$NON-NLS-1$
                return DateFractions.TIME;
            case "datetime": //$NON-NLS-1$
            default:
                return DateFractions.DATE_TIME;
        }
    }

    /**
     * Whether two value types describe the SAME type - used to tell a real retype from a write that
     * leaves the member's type exactly as it was (issue #599).
     *
     * <p>The two failure directions are NOT equal in cost. Answering "different" for equal types
     * costs one dialog nobody needed; answering "same" for DIFFERENT types silences a destructive
     * consent gate and loses stored data without a question. So nothing is equal by default: the
     * answer is {@code true} only for two descriptions whose every type NAMES itself and matches
     * position by position, with equal qualifiers. Everything else - an absent or non-description
     * value, an EMPTY type list (which would leave the verdict to the qualifiers alone), a type item
     * whose name cannot be read, a proxy the type-name resolver does not know - is DIFFERENT.</p>
     *
     * <p>Identity is the type NAME, which is also what the {@code .form} / {@code .mdo} file stores,
     * and {@link McoreUtil#getTypeName} answers the ENGLISH name for a resolved type and for a proxy
     * alike - so a type written in either language compares identically. The EClass is deliberately
     * not compared: the stored side is normally a lazily resolved proxy and the built side a fresh
     * one, and requiring the same class there would call every identical type different.</p>
     *
     * <p>The structural comparison itself is the platform's own {@link McoreUtil#compareTypeDescriptions}
     * - order-sensitive over the type list and exact over the string / number / date / BINARY
     * qualifiers, including "set" vs "unset" (a {@code String} written with no length is therefore
     * NOT the same as a stored {@code String(10)}). It is called only once every name on both sides
     * has been read, because it dereferences those names without a null check.</p>
     *
     * @param current the type the member carries now (anything at all; only a {@code TypeDescription}
     *            can compare equal)
     * @param next the type the batch would leave on it
     * @return {@code true} only when the two are certainly the same type
     */
    public static boolean describesSameType(Object current, Object next)
    {
        if (!(current instanceof TypeDescription) || !(next instanceof TypeDescription))
        {
            return false;
        }
        TypeDescription stored = (TypeDescription)current;
        TypeDescription built = (TypeDescription)next;
        List<TypeItem> storedTypes = stored.getTypes();
        List<TypeItem> builtTypes = built.getTypes();
        if (storedTypes.isEmpty() || storedTypes.size() != builtTypes.size())
        {
            return false;
        }
        for (int i = 0; i < storedTypes.size(); i++)
        {
            if (comparableTypeName(storedTypes.get(i)) == null
                || comparableTypeName(builtTypes.get(i)) == null)
            {
                return false;
            }
        }
        return McoreUtil.compareTypeDescriptions(stored, built);
    }

    /**
     * The name a type item can be COMPARED by, or {@code null} when it names nothing this process can
     * read - an unresolved proxy whose URI the type-name resolver does not know throws or answers
     * null there, and a type that names nothing may not compare equal to anything.
     */
    private static String comparableTypeName(TypeItem item)
    {
        if (item == null)
        {
            return null;
        }
        try
        {
            String name = McoreUtil.getTypeName(item);
            return name == null || name.isEmpty() ? null : name;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static String asString(JsonElement el)
    {
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private static Integer asInt(JsonElement el)
    {
        try
        {
            return (el != null && el.isJsonPrimitive()) ? Integer.valueOf(el.getAsInt()) : null;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private static boolean asBool(JsonElement el, boolean dflt)
    {
        if (el == null || !el.isJsonPrimitive())
        {
            return dflt;
        }
        try
        {
            return el.getAsBoolean();
        }
        catch (Exception e)
        {
            return dflt;
        }
    }
}
