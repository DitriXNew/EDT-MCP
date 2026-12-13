/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyRead.Rendered;

/**
 * Introspects the ASSIGNABLE properties of a metadata {@link EObject}: which structural features a
 * client may set, what kind of value each takes, the allowed values (for an enum), and the current
 * value. This is the single source of truth shared by the {@code get_metadata_details} "assignable"
 * view (human-readable) and {@code modify_metadata}'s validation (availability + value-validity).
 *
 * <p>A feature is considered assignable when it is changeable and not derived / transient / volatile,
 * and is not a containment reference (those are normally child collections - attributes / tabular
 * sections / forms / commands - created via {@code create_metadata}, not set as a scalar value).
 * Small containment value shapes with an explicit wire grammar are admitted separately, as are the
 * non-containment lists of inferred fields and standard form commands
 * ({@link ValueKind#FIELD_LIST} and {@link ValueKind#EXCLUDED_COMMANDS}).</p>
 */
public final class MetadataPropertyIntrospector
{
    /**
     * The {@code AdjustableBoolean} flag the wire boolean of an {@link ValueKind#ADJUSTABLE_BOOLEAN}
     * property addresses. Its sibling {@code for} list (per-role values) is addressed by the object form.
     */
    public static final String COMMON_FEATURE = "common"; //$NON-NLS-1$

    /**
     * The "allowed values" cell of a command's {@code group}: both forms {@code modify_metadata} takes.
     * The standard names themselves depend on the platform version; an unknown one is refused with the
     * full list. The forms are inline code: a bare {@code <Name>} is an HTML tag to a Markdown renderer,
     * which would show the cell as just {@code CommandGroup.}.
     */
    static final String COMMAND_GROUP_ALLOWED =
        "`CommandGroup.<Name>` or a standard group name (e.g. `ActionsPanelTools`)"; //$NON-NLS-1$

    /** The kind of value an assignable property takes - drives validation and rendering. */
    public enum ValueKind
    {
        /** A free-text string (e.g. name, comment). */
        STRING,
        /** An ExchangePlan's this-node UUID. */
        UUID,
        /** A boolean flag. */
        BOOLEAN,
        /** An integer (e.g. a length / precision). */
        INTEGER,
        /** A 64-bit integer. */
        LONG,
        /** An enum: only one of {@link PropertyInfo#allowedValues} is valid. */
        ENUM,
        /**
         * A many-valued enum attribute, set by replacing the whole list with enum literals. The EDT
         * metamodel census found three such features in {@code MdClass.xcore}:
         * {@code BasicForm.usePurposes}, {@code Configuration.usePurposes}, and
         * {@code Configuration.requiredMobileApplicationPermissions}; {@code Form.xcore} has none.
         * The measured rule is therefore generic across the shape rather than tied to one property.
         */
        MANY_ENUM,
        /** The localized synonym map, keyed by language code. */
        LOCALIZED_STRING,
        /** A 1C data type (mcore {@code TypeDescription}); set via the structured type form. */
        TYPE_DESCRIPTION,
        /** A single reference to another metadata object, set by its FQN. */
        REFERENCE,
        /** A list of references to other metadata objects, set (replaced) by an array of FQNs. */
        MANY_REFERENCE,
        /**
         * A many-valued containment of mcore {@code Value} objects, set by replacing the whole list
         * from a JSON array of strings. The EDT metamodel census found this shape exactly once in
         * {@code MdClass.xcore} ({@code WebService.xdtoPackages}) and zero times in
         * {@code Form.xcore}; the measured generic rule is therefore narrower than a feature-name
         * special case while still leaving every other many containment excluded as a child list.
         */
        MCORE_VALUE_LIST,
        /**
         * A contained mcore {@code Picture}: set by {@code StdPicture.<Name>} or
         * {@code StdExtPicture.<Name>} for a platform picture, or {@code CommonPicture.<Name>} for a
         * configuration picture. Like
         * {@link #STYLE_VALUE}, this is a single-valued containment reference classified explicitly.
         */
        PICTURE,
        /**
         * A contained mcore {@link com._1c.g5.v8.dt.mcore.QName}: set by {@code {name, nsUri}} or the compact
         * {@code {nsUri}name} spelling. Like {@link #STYLE_VALUE}, this is a single-valued containment
         * reference classified explicitly.
         */
        QNAME,
        /**
         * A {@link com._1c.g5.v8.dt.metadata.mdclass.StyleItem StyleItem}'s {@code value}: an mcore
         * {@code Value} (a Color or a Font) set via the structured {@code {color:...}} / {@code {font:...}}
         * form (see {@link StyleValueBuilder}). It is a single-valued containment reference - excluded
         * from the generic containment-ref filter, so it is classified explicitly.
         */
        STYLE_VALUE,
        /**
         * A contained {@link com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean AdjustableBoolean}:
         * a flag the designer stores as a nested object ({@code common}) that MAY additionally carry
         * per-role values ({@code for}). On the wire it is a plain boolean addressing {@code common}
         * (role values preserved), or {@code {common?, roles?}} (issue #719, see
         * {@link AdjustableBooleanSupport}).
         *
         * <p>Like {@link #STYLE_VALUE} this is a single-valued containment reference, so the generic
         * containment filter would drop it - it is classified explicitly. Classifying it by its TARGET
         * TYPE rather than by feature name covers every such flag with one rule: a form attribute's
         * {@code view} / {@code edit} (issue #382), a form item's {@code userVisible}, a form command's
         * {@code use}.</p>
         */
        ADJUSTABLE_BOOLEAN,
        /**
         * A single contained mcore {@code Color} - a form item's {@code textColor},
         * {@code titleBackColor}, ... - set via {@code {color:...}} (see {@link AppearanceValueBuilder}).
         */
        COLOR,
        /**
         * A single contained mcore {@code Font} - a form item's {@code font}, {@code titleFont}, ... -
         * set via {@code {font:...}} (see {@link AppearanceValueBuilder}).
         */
        FONT,
        /**
         * A form attribute's "Use always" checkboxes, published as {@code useAlways} over the model's
         * {@code notDefaultUseAlwaysAttributes} list (issue #661, see {@link UseAlwaysSupport}).
         */
        USE_ALWAYS,
        /**
         * A list of the object's OWN fields - {@code inputByString} and {@code dataLockFields} of the
         * eight BasicDbObject kinds (issue #740) - set by replacing the whole list from a JSON array of
         * field addresses ({@code Catalog.Goods.StandardAttribute.Description},
         * {@code Catalog.Goods.Attribute.Weight}, {@code CommonAttribute.Org}): the grammar EDT itself
         * writes into the {@code .mdo}, read back unchanged.
         *
         * <p>The entries reference TRANSIENT fields EDT derives and rebuilds on every recompute, so the
         * write stores BM proxies addressed by field id, as EDT's own initializer does, and the
         * {@link PropertyInfo#allowedValues} are the addresses EDT offers for that list - per object,
         * read from the model's source types (see {@link FieldListSupport}).</p>
         */
        FIELD_LIST,
        /** A form source's standard command names; the whole exclusion set is replaced. */
        EXCLUDED_COMMANDS,
        /** A metadata member fill value or whole choice-parameter/link list (ValueSpec grammar). */
        MEMBER_VALUES,
        /** An input field's wrapped ValueSpecs or form data-path links. */
        FORM_CHOICE_VALUES,
        /**
         * A ScheduledJob's {@code schedule}: an external-property top object, set by the structured
         * object of {@link ScheduledJobScheduleSupport} (issue #1145). Opened for that one feature only.
         */
        SCHEDULE
    }

    /** One collection element's display name and complete comparison identity. */
    public record CollectionItem(String text, String identity)
    {
    }

    /** The introspected schema of one assignable property. */
    public static final class PropertyInfo
    {
        /** The programmatic feature name (e.g. {@code "comment"}, {@code "indexing"}). */
        public final String name;
        /** The value kind. */
        public final ValueKind valueKind;
        /** The current value rendered as text (may be {@code null} / empty). */
        public final String currentValue;

        /** Collection elements for bounded table rendering; null for scalar or unreadable values. */
        public final List<CollectionItem> collectionItems;
        /**
         * The same value in the form that answers "is this the SAME value?", which for some kinds
         * is not the form that answers "what should a reader see?".
         * <p>
         * {@link #currentValue} is display text, and display text is allowed to drop what a reader
         * does not need. A metadata reference renders as the target's bare {@code Name} - the
         * shortest thing that reads well beside the property - so a broad reference holding
         * {@code Catalog.Foo} on one side and {@code Document.Foo} on the other renders the same
         * word {@code Foo} for both. A consumer that COMPARES two sides by their rendered text
         * therefore called two different targets equal. This field carries the target qualified by
         * its metadata type, so a comparison sees the difference the display legitimately hides.
         * <p>
         * A type description also includes a comparison identity independent of its compact
         * display. Defaulted qualifier groups compare like absent groups; see
         * {@link MetadataTypeIdentity#renderTypeDescription}.
         * <p>
         * A LOCALIZED STRING is the third, and it hides the STRUCTURE rather than a detail of the
         * value. It renders as {@code key=value} pairs joined by {@code ", "} - separators that
         * free text may itself contain - so {@code {en: "Hi, de=Hallo"}} and
         * {@code {en: "Hi", de: "Hallo"}} are one string on the page and two different synonyms in
         * the model; and the {@code EMap}'s own order is insertion order, which two sides carrying
         * the same translations need not share. This field carries the pairs as a key-sorted JSON
         * object instead, which is injective and order-independent; see
         * {@link MetadataCollectionRead#renderLocalizedString}.
         * <p>
         * For every other kind it is the same string as {@link #currentValue}: those renderings
         * already distinguish the values they show. It is never {@code null} while
         * {@code currentValue} is not, so a caller needing an identity never needs a second branch.
         * <p>
         * <b>The reverse DOES happen, and it is the point of the field:</b> a reference target that
         * is there but carries no printable name renders an EMPTY cell and still has an identity -
         * its type. A blank cell is the right thing to print for a nameless target (a name column
         * must not invent one), and it is the WRONG thing to compare, because an unset reference
         * prints the same blank. Nothing but this field separates "points at an unnamed object" from
         * "points at nothing". See {@link MetadataReferenceLabels#referenceTarget(Object)}.
         * <p>
         * <b>What it does NOT establish:</b> two targets of the same metadata type carrying the
         * same {@code Name} under different owners are still one string here. It is a SEMANTIC
         * identity, and it has to be - the two sides of a comparison are different models, so an
         * object-level identity (a resource URI, a BM id) would make every logically identical
         * target look different, which is the opposite error and the worse one.
         */
        public final String valueIdentity;
        /**
         * Whether reading or rendering the value FAILED, as opposed to the property being empty.
         * <p>
         * Both outcomes leave {@link #currentValue} {@code null}, and until this flag existed they
         * were the same answer to a reader: a dangling proxy whose {@code eGet} threw rendered as
         * the same blank as a property nobody had set. A consumer that shows values side by side
         * then presents a failure as a fact about the model - and one that COMPARES them calls two
         * sides equal because neither could be read.
         */
        public final boolean readFailed;
        /** For {@link ValueKind#ENUM} / {@link ValueKind#MANY_ENUM}: allowed literal names. */
        public final List<String> allowedValues;
        /** The owning {@link EStructuralFeature} (for the applier; not serialized). */
        public final EStructuralFeature feature;
        /**
         * Whether this property lives on the element's nested {@code <extInfo>} EObject (a layout /
         * kind-specific sub-object) rather than on the element itself. A caller that WRITES the value
         * must therefore route the {@code eSet} to the extInfo holder (creating it when absent), not to
         * the element. Always {@code false} for a direct feature - the only case on the mdclass path.
         */
        public final boolean onExtInfo;

        PropertyInfo(String name, ValueKind valueKind, String currentValue, List<String> allowedValues,
            EStructuralFeature feature)
        {
            this(name, valueKind, currentValue, allowedValues, feature, false);
        }

        PropertyInfo(String name, ValueKind valueKind, String currentValue, List<String> allowedValues,
            EStructuralFeature feature, boolean onExtInfo)
        {
            this(name, valueKind, currentValue, allowedValues, feature, onExtInfo, false);
        }

        PropertyInfo(String name, ValueKind valueKind, String currentValue, List<String> allowedValues,
            EStructuralFeature feature, boolean onExtInfo, boolean readFailed)
        {
            this(name, valueKind, currentValue, null, allowedValues, feature, onExtInfo, readFailed);
        }

        PropertyInfo(String name, ValueKind valueKind, String currentValue, String valueIdentity,
            List<String> allowedValues, EStructuralFeature feature, boolean onExtInfo,
            boolean readFailed)
        {
            this(name, valueKind, currentValue, valueIdentity, allowedValues, feature, onExtInfo,
                readFailed, null);
        }

        PropertyInfo(String name, ValueKind valueKind, String currentValue, String valueIdentity,
            List<String> allowedValues, EStructuralFeature feature, boolean onExtInfo,
            boolean readFailed, List<CollectionItem> collectionItems)
        {
            this.name = name;
            this.valueKind = valueKind;
            this.currentValue = currentValue;
            this.collectionItems = collectionItems == null ? null : List.copyOf(collectionItems);
            // A kind with nothing to qualify identifies itself by what it renders. The fallback
            // lives here rather than at each call site so the two fields cannot drift apart.
            this.valueIdentity = valueIdentity == null ? currentValue : valueIdentity;
            this.allowedValues = allowedValues == null ? Collections.emptyList()
                : Collections.unmodifiableList(allowedValues);
            this.feature = feature;
            this.onExtInfo = onExtInfo;
            this.readFailed = readFailed;
        }
    }

    private MetadataPropertyIntrospector()
    {
        // utility class
    }

    /**
     * Returns the assignable properties of {@code obj}, in the model's feature order.
     *
     * @param obj the object to introspect (e.g. a Catalog, a CatalogAttribute, a Dimension)
     * @return the assignable property schemas (never {@code null}; empty if {@code obj} is null)
     */
    public static List<PropertyInfo> introspect(EObject obj)
    {
        return introspectOnly(obj, name -> true);
    }

    /**
     * Returns the assignable properties of {@code obj} whose wire name {@code admit} accepts, in the
     * model's feature order - {@link #introspect(EObject)} restricted BEFORE any current value is read.
     *
     * <p>The restriction is not a filter over the finished list: a property the predicate rejects is
     * never read or rendered at all. That is the point for a configuration root (issue #741), whose
     * object collections hold every top object of the configuration - thousands on an ERP-size one - while
     * the view asks for a handful of scalar properties.</p>
     *
     * @param obj the object to introspect
     * @param admit accepts the wire names (as {@link PropertyInfo#name} reports them) to return
     * @return the admitted assignable property schemas (never {@code null}; empty if {@code obj} is null)
     */
    public static List<PropertyInfo> introspectOnly(EObject obj, Predicate<String> admit)
    {
        List<PropertyInfo> result = new ArrayList<>();
        if (obj == null)
        {
            return result;
        }
        for (EStructuralFeature feature : obj.eClass().getEAllStructuralFeatures()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (!MetadataFeatureKinds.isAssignable(feature))
            {
                continue;
            }
            ValueKind kind = MetadataFeatureKinds.classify(feature);
            if (kind == null)
            {
                continue;
            }
            if (!admit.test(MetadataFeatureKinds.propertyName(feature, kind)))
            {
                continue;
            }
            Rendered current = MetadataPropertyRead.renderCurrent(obj, feature, kind);
            result.add(new PropertyInfo(MetadataFeatureKinds.propertyName(feature, kind), kind, current.text, current.identity,
                MetadataPropertyChoices.allowedValuesFor(obj, feature, kind), feature, false, current.failed, current.items));
        }
        return result;
    }

    /**
     * Extends {@link #introspect(EObject)} with the assignable properties that live on {@code element}'s
     * nested {@code <extInfo>} EObject - a general, model-agnostic path for ANY element that carries an
     * extInfo (e.g. a form group's {@code UsualGroupExtInfo} layout props). The direct-element
     * properties come first (each with {@code onExtInfo == false}); the {@code extInfoEClass}'s
     * assignable features are then appended (each with {@code onExtInfo == true}), skipping any whose
     * name collides with a direct feature (DIRECT-precedence). The extInfo properties are listed from
     * their EClass only (no instance), so their {@code currentValue} is {@code null}; use
     * {@link #introspect(EObject, EObject)} to also render the current values from a live extInfo
     * instance.
     *
     * <p>{@code extInfoEClass == null} - the mdclass path, where an object has no extInfo - makes this
     * exactly {@link #introspect(EObject)}.</p>
     *
     * @param element the element to introspect (e.g. a form group)
     * @param extInfoEClass the element's concrete extInfo EClass, or {@code null} when it has none
     * @return the direct-then-extInfo assignable property schemas (never {@code null})
     */
    public static List<PropertyInfo> introspect(EObject element, EClass extInfoEClass)
    {
        return MetadataExtensionProperties.introspectWithExtInfo(element, extInfoEClass, null);
    }

    /**
     * Like {@link #introspect(EObject, EClass)} but reads the extInfo properties' CURRENT values from
     * the live {@code extInfo} instance (whose EClass supplies the feature list). {@code extInfo == null}
     * - the element has no extInfo yet - makes this exactly {@link #introspect(EObject)}.
     *
     * @param element the element to introspect
     * @param extInfo the element's live extInfo instance, or {@code null} when it has none
     * @return the direct-then-extInfo assignable property schemas, extInfo currents rendered
     */
    public static List<PropertyInfo> introspect(EObject element, EObject extInfo)
    {
        return MetadataExtensionProperties.introspectWithExtInfo(element, extInfo == null ? null : extInfo.eClass(), extInfo);
    }

    /**
     * Finds the assignable property named {@code name} (case-insensitive) on {@code obj}, with the
     * current value rendered.
     *
     * @param obj the object
     * @param name the feature name
     * @return the property info, or {@code null} if no such assignable property exists
     */
    public static PropertyInfo find(EObject obj, String name)
    {
        if (obj == null || name == null)
        {
            return null;
        }
        for (PropertyInfo info : introspect(obj))
        {
            if (info.name.equalsIgnoreCase(name))
            {
                return info;
            }
        }
        return null;
    }

    /**
     * Lightweight variant of {@link #find}: locates and classifies ONLY the matched feature and
     * skips the current-value rendering ({@code currentValue} stays {@code null}). {@link #find}
     * runs the full {@link #introspect}, which renders the current value (an {@code eGet} + proxy +
     * type rendering) for EVERY assignable feature of the object - per-property validation (e.g.
     * {@code modify_metadata}'s prepare step, on the UI thread) never reads {@code currentValue},
     * so it must not pay that cost N times.
     *
     * <p>For the same reason the allowed values are the FEATURE's only: a {@link ValueKind#FIELD_LIST}
     * comes back with none, because which fields EDT offers is a property of the object, and the
     * preparation reads them from it itself ({@link FieldListSupport#resolve}).</p>
     *
     * @param obj the object
     * @param name the feature name (case-insensitive)
     * @return the property info WITHOUT a rendered current value, or {@code null} if no such
     *         assignable property exists
     */
    public static PropertyInfo findFeature(EObject obj, String name)
    {
        if (obj == null || name == null)
        {
            return null;
        }
        for (EStructuralFeature feature : obj.eClass().getEAllStructuralFeatures()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (!MetadataFeatureKinds.isAssignable(feature))
            {
                continue;
            }
            ValueKind kind = MetadataFeatureKinds.classify(feature);
            if (kind == null || !MetadataFeatureKinds.propertyName(feature, kind).equalsIgnoreCase(name))
            {
                continue;
            }
            return new PropertyInfo(MetadataFeatureKinds.propertyName(feature, kind), kind, null, MetadataPropertyChoices.allowedValuesFor(feature, kind),
                feature);
        }
        return null;
    }

    /**
     * Extends {@link #findFeature(EObject, String)} to also resolve a property that lives on
     * {@code element}'s nested extInfo instance. A DIRECT feature of {@code element} wins on a name
     * collision (returned with {@code onExtInfo == false}); only when the element has no such direct
     * assignable feature is {@code extInfo}'s feature returned (with {@code onExtInfo == true}), so the
     * caller can route the write to the extInfo holder. Like {@link #findFeature(EObject, String)} the
     * current value is NOT rendered.
     *
     * @param element the element (e.g. a form group)
     * @param extInfo the element's live extInfo instance, or {@code null}
     * @param name the feature name (case-insensitive)
     * @return the property info - its {@code onExtInfo} telling the caller which receiver to write - or
     *         {@code null} if neither the element nor its extInfo has such an assignable property
     */
    public static PropertyInfo findFeature(EObject element, EObject extInfo, String name)
    {
        PropertyInfo direct = findFeature(element, name);
        if (direct != null)
        {
            return direct;
        }
        PropertyInfo onExt = findFeature(extInfo, name);
        if (onExt == null)
        {
            return null;
        }
        return new PropertyInfo(onExt.name, onExt.valueKind, onExt.currentValue, onExt.valueIdentity,
            onExt.allowedValues, onExt.feature, true, onExt.readFailed, onExt.collectionItems);
    }

    /**
     * Returns the assignable property names of {@code obj}, for an actionable "available properties"
     * error hint. Names-only iteration: no current value is rendered.
     *
     * @param obj the object
     * @return the assignable feature names (never {@code null})
     */
    public static List<String> assignableNames(EObject obj)
    {
        List<String> names = new ArrayList<>();
        if (obj == null)
        {
            return names;
        }
        for (EStructuralFeature feature : obj.eClass().getEAllStructuralFeatures())
        {
            ValueKind kind = MetadataFeatureKinds.isAssignable(feature) ? MetadataFeatureKinds.classify(feature) : null;
            if (kind != null)
            {
                names.add(MetadataFeatureKinds.propertyName(feature, kind));
            }
        }
        return names;
    }

    /**
     * Extends {@link #assignableNames(EObject)} with the assignable feature names on {@code element}'s
     * nested extInfo (its {@code extInfoEClass}), so an actionable "available properties" hint covers
     * the extInfo layout props too. Direct names come first; an extInfo name that collides with a
     * direct one is dropped (DIRECT-precedence). {@code extInfoEClass == null} makes this exactly
     * {@link #assignableNames(EObject)}.
     *
     * @param element the element
     * @param extInfoEClass the element's concrete extInfo EClass, or {@code null}
     * @return the direct-then-extInfo assignable feature names (never {@code null})
     */
    public static List<String> assignableNames(EObject element, EClass extInfoEClass)
    {
        List<String> names = assignableNames(element);
        if (extInfoEClass == null)
        {
            return names;
        }
        for (EStructuralFeature feature : extInfoEClass.getEAllStructuralFeatures())
        {
            if (MetadataFeatureKinds.isAssignable(feature) && MetadataFeatureKinds.classify(feature) != null
                && !MetadataExtensionProperties.containsIgnoreCase(names, feature.getName()))
            {
                names.add(feature.getName());
            }
        }
        return names;
    }
}
