/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FieldAvailability.decidesAvailability;
import static com.ditrix.edt.mcp.server.utils.FieldListEntries.readEntries;
import static com.ditrix.edt.mcp.server.utils.FieldListResolution.resolveEntries;
import static com.ditrix.edt.mcp.server.utils.FieldOffers.firstChange;
import static com.ditrix.edt.mcp.server.utils.FieldOffers.isOffered;
import static com.ditrix.edt.mcp.server.utils.FieldReferences.addressOfUri;
import static com.ditrix.edt.mcp.server.utils.FieldReferences.isBlank;
import static com.ditrix.edt.mcp.server.utils.FieldReferences.replaceFields;
import static com.ditrix.edt.mcp.server.utils.FieldReferences.symbolicName;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.FieldSource;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.google.gson.JsonElement;

/**
 * A list of an object's OWN fields - {@code inputByString} ("Ввод по строке") and
 * {@code dataLockFields} ("Поля блокировки данных") of the eight BasicDbObject kinds (issue #740).
 *
 * <p>The same machinery serves the three field lists of an external data source {@code Table}
 * ({@code keyFields}, {@code inputByString}, {@code dataLockFields}; issue #1131): its derived fields carry the
 * prefix {@code Field}, so an address is {@code ExternalDataSource.<Source>.Table.<Table>.Field.<Name>}, and a
 * stored proxy is the same {@code /fields:Field:<Name>} of the table's own BM URI (an external data source
 * table is a BM top object of its own: its own {@code .mdo}).</p>
 *
 * <h2>What the model holds</h2>
 * <p>Both are {@code refers mcore.Field[]} declared once, on {@code BasicDbObject}
 * ({@code model/MdClass.xcore} :1125 / :1151 on 2026.2, :1124 / :1150 on 2026.1). The fields they point
 * at are TRANSIENT derived data: {@code FieldSource.fields} is {@code contains transient Field[]},
 * rebuilt by EDT's MdFieldInferrer on every recompute, so neither a field object nor its BM id survives
 * from one transaction to the next. What does survive is the field id - {@code fieldIdPrefix + ":" +
 * name}, e.g. {@code StandardAttribute:Description} or {@code Attribute:Weight}. EDT's own initializer
 * (AbstractBasicDbObjectInitializer.getInputByStringFieldUris, identical in md 27.1 and 28.0) therefore
 * stores an entry as a {@code Field} PROXY whose URI is the owner's BM URI plus
 * {@code /fields:<encoded field id>}, and {@link #apply} writes exactly that.</p>
 *
 * <h2>The address grammar</h2>
 * <p>The address of a field is the symbolic name EDT writes into the {@code .mdo}
 * (MdSymbolicNameServiceDelegate): {@code <Type>.<Object>.<Prefix>.<Name>} -
 * {@code Catalog.Goods.StandardAttribute.Description}, {@code Catalog.Goods.Attribute.Weight},
 * {@code Task.Job.AddressingAttribute.Executor}, {@code ChartOfAccounts.Main.AccountingFlag.Currency} -
 * and {@code CommonAttribute.<Name>} for a common attribute's field. It is read back in English, as
 * stored; it is accepted bilingual (the type and kind tokens through {@link MetadataTypeUtils}, a
 * standard field's name through the model's own {@code nameRu}).</p>
 *
 * <h2>Which fields are offered</h2>
 * <p>Read from the model, never tabulated here: EDT's property editor lists
 * {@code FieldsSourceUtil.getFields(object, f -> f.getSourceTypes().contains(SOURCE))} with
 * {@link SourceType#INPUT_BY_STRING} for input by string and {@link SourceType#FIELDS_FOR_LOCKING} for
 * data locking ({@code FieldsSourceContentProvider$InputByStringContentProvider} /
 * {@code $DataLockFieldsContentProvider}, md.ui). Two corrections are applied on top, the two places
 * where EDT's model validator is narrower than its editor ({@code validatorRejects}): a task's
 * addressing attribute is not offered for input by string ({@code ValidationUtil.isInputByStringReady}
 * accepts a derived input-by-string field only from an object attribute or a common attribute; error
 * 4), and an exchange plan's ExchangeDate, and its Code / Description while the length is 0, are not
 * offered for data locking ({@code FixedFieldDescriptorProvider.createExchangePlanDataLockFields};
 * error 81) - each would be written and then marked. The intersection of the two is what this class
 * offers.</p>
 *
 * <h2>Which properties decide it</h2>
 * <p>Where a property of the object decides whether EDT offers a standard field - a length, the hierarchy,
 * the owners, the action period - the rule is written down once, in {@link FieldAvailability#AVAILABILITY}: the exchange
 * plan's data-lock correction reads it, and modify_metadata's batch guard judges it on the values a call
 * leaves ({@link FieldListSupport#offerChange}).</p>
 */
public final class FieldListSupport
{
    /**
     * The field lists this class handles, each with the source type EDT's editor offers its fields by.
     *
     * <p>A closed table measured from the model: {@code mcore.Field[]} occurs five times in
     * {@code MdClass.xcore}, and all five are admitted. Two belong to a {@code BasicDbObject}
     * ({@code inputByString} / {@code dataLockFields}); three to an external data source {@code Table}
     * ({@code keyFields} / {@code inputByString} / {@code dataLockFields}, :3725 / :3739 / :3794; issue
     * #1131). A table's derived fields are inferred by the same MdFieldInferrer (prefix {@code Field},
     * one per table field), and its two source-typed lists are offered by the same source types as a
     * BasicDbObject's. Its {@code keyFields} has no source type among the inferred ones (EDT's property
     * editor, {@code FieldsSourceContentProvider$TableFieldsContentProvider}, offers every field of the
     * table except the fixed {@code Ref}); {@link FieldOffers#isOffered} applies that rule for
     * {@link SourceType#EDB_TABLE_KEY_FIELDS}.</p>
     */
    public static final Map<EReference, SourceType> ELIGIBILITY;

    static
    {
        Map<EReference, SourceType> table = new LinkedHashMap<>();
        table.put(MdClassPackage.Literals.BASIC_DB_OBJECT__INPUT_BY_STRING, SourceType.INPUT_BY_STRING);
        table.put(MdClassPackage.Literals.BASIC_DB_OBJECT__DATA_LOCK_FIELDS, SourceType.FIELDS_FOR_LOCKING);
        table.put(MdClassPackage.Literals.TABLE__KEY_FIELDS, SourceType.EDB_TABLE_KEY_FIELDS);
        table.put(MdClassPackage.Literals.TABLE__INPUT_BY_STRING, SourceType.INPUT_BY_STRING);
        table.put(MdClassPackage.Literals.TABLE__DATA_LOCK_FIELDS, SourceType.FIELDS_FOR_LOCKING);
        ELIGIBILITY = Collections.unmodifiableMap(table);
    }

    /**
     * How many addresses a listing prints before {@link Pagination#boundedListing} counts the rest - 25,
     * as {@link AppearanceValueBuilder} lists its candidates. An ERP-size document offers every lockable
     * attribute for data locking, which is several KB per row otherwise.
     */
    public static final int MAX_LISTED = 25;

    /** EDT's prefix of a standard field (MdFieldInferrer.newFixedField), and its address's kind segment. */
    static final String STANDARD_ATTRIBUTE = "StandardAttribute"; //$NON-NLS-1$

    /** The prefix of a common attribute's field: its address is the attribute's own two-segment name. */
    static final String COMMON_ATTRIBUTE = "CommonAttribute"; //$NON-NLS-1$

    private FieldListSupport()
    {
        // utility class
    }

    /**
     * Whether {@code feature} is a field list: a non-containment, many-valued reference to mcore
     * {@code Field} that is in {@link #ELIGIBILITY}. Classified by the target type (the rule the
     * introspector follows for every kind), gated by the measured table.
     *
     * @param feature the feature (may be {@code null})
     * @return whether it is one of the field lists
     */
    public static boolean isFieldListFeature(EStructuralFeature feature)
    {
        if (!(feature instanceof EReference))
        {
            return false;
        }
        EReference reference = (EReference)feature;
        EClass target = reference.getEReferenceType();
        return !reference.isContainment() && reference.isMany() && target != null
            && McorePackage.Literals.FIELD.isSuperTypeOf(target) && ELIGIBILITY.containsKey(reference);
    }

    /**
     * Whether {@code owner} is an object a configuration extension ADOPTED from its base configuration.
     * An extension cannot change an adopted object's field lists: none of EDT's 21 adoption property
     * delegates (md.extension_v8.3.8 .. v8.5.1) maps either feature, {@code MdClassExtension.xcore}
     * declares no state for them, and EDT's own editor hides both lists on an adopted object.
     *
     * @param owner the object (may be {@code null})
     * @return whether it is adopted
     */
    public static boolean isAdopted(EObject owner)
    {
        return ExtensionServices.isAdopted(owner);
    }

    /**
     * The Allowed values of a field list: the addresses EDT offers for it, or none on an adopted object,
     * which cannot change the list at all.
     *
     * @param owner the object holding the list
     * @param feature the list feature
     * @return the offered addresses in model order (never {@code null})
     */
    public static List<String> allowedValues(EObject owner, EStructuralFeature feature)
    {
        return isAdopted(owner) ? Collections.emptyList() : eligibleAddresses(owner, feature);
    }

    /**
     * The addresses of the fields of {@code owner} EDT offers for {@code feature}, in model order.
     * Never throws: a field list that cannot be read offers nothing, and the preparation reports that
     * case on its own ({@link #resolve}).
     *
     * @param owner the object holding the list
     * @param feature the list feature
     * @return the offered addresses (never {@code null})
     */
    public static List<String> eligibleAddresses(EObject owner, EStructuralFeature feature)
    {
        SourceType source = ELIGIBILITY.get(feature);
        if (source == null || !(owner instanceof FieldSource))
        {
            return Collections.emptyList();
        }
        try
        {
            List<String> addresses = new ArrayList<>();
            for (Field field : ((FieldSource)owner).getFields())
            {
                String address = isOffered(owner, field, source) ? addressOf(field) : null;
                if (address != null)
                {
                    addresses.add(address);
                }
            }
            return addresses;
        }
        catch (RuntimeException e)
        {
            return Collections.emptyList();
        }
    }

    /**
     * The address EDT stores for one entry of a field list, from either form the entry takes: a stored
     * PROXY (its BM URI is decoded, {@link FieldReferences#addressOfUri}) or a field the proxy resolved to (its owner's
     * address, prefix and name). The two forms of the same entry give the same string.
     *
     * <p>For a resolved field this ports the 3-line naming rule of
     * {@code MdSymbolicNameServiceDelegate.generateFieldSymbolicName} instead of calling
     * {@code MdUtil.getFullyQualifiedName}: that one needs Guice-backed providers, and for a derived
     * field it returns the SOURCE object's FQN - which, for the five prefixes a BasicDbObject's own
     * fields carry, is exactly owner + prefix + name.</p>
     *
     * @param element a list entry (may be {@code null} or anything else)
     * @return the address, or {@code null} when it cannot be determined
     */
    public static String addressOf(Object element)
    {
        if (!(element instanceof EObject))
        {
            return null;
        }
        EObject object = (EObject)element;
        if (object.eIsProxy())
        {
            return object instanceof InternalEObject ? addressOfUri(((InternalEObject)object).eProxyURI()) : null;
        }
        if (!(object instanceof Field))
        {
            return null;
        }
        Field field = (Field)object;
        EObject owner = field.eContainer();
        String prefix = field.getFieldIdPrefix();
        String name = field.getName();
        if (!(owner instanceof MdObject) || isBlank(prefix) || isBlank(name))
        {
            return null;
        }
        return symbolicName(MetadataNodeResolver.addressOf((MdObject)owner), prefix, name);
    }
    /**
     * Resolves a field-list value to the field ids it names, refusing anything EDT would not hold.
     *
     * <p>The value is a JSON array of addresses (a bare address is a one-element list; {@code []}
     * clears). Each address must name a field of {@code owner} ITSELF, and that field must be offered
     * for this list - judged on the object as it stands, before the call. Every refusal names what it
     * refused, and a refused address also lists what IS offered; nothing is resolved on a refusal.</p>
     *
     * @param owner the object holding the list
     * @param feature the list feature (one of {@link #ELIGIBILITY})
     * @param property the property name as the call spelled it, for the messages
     * @param value the wire value
     * @param fieldIdsOut receives the field ids in order, only when everything resolved
     * @return a plain-text refusal, or {@code null} on success
     */
    public static String resolve(EObject owner, EStructuralFeature feature, String property, JsonElement value,
        List<String> fieldIdsOut)
    {
        SourceType source = ELIGIBILITY.get(feature);
        if (source == null || !(owner instanceof FieldSource) || !(owner instanceof MdObject))
        {
            return "'" + property + "' is not a field list of this object."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String ownerAddress = MetadataNodeResolver.addressOf((MdObject)owner);
        if (isAdopted(owner))
        {
            return "'" + property + "' of " + ownerAddress + " cannot be changed here: " + ownerAddress //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " is an adopted object, and an extension cannot change an adopted object's " //$NON-NLS-1$
                + "input-by-string or data-lock fields (EDT keeps no extension state for them and its own " //$NON-NLS-1$
                + "editor hides both lists). Change it in the base configuration."; //$NON-NLS-1$
        }
        return resolveEntries(owner, feature, property, value, fieldIdsOut, ownerAddress, source);
    }

    /**
     * Replaces the list on {@code target} - the object as re-fetched inside the write transaction - by
     * proxies of {@code fieldIds}. Only field ids cross the prepare/write boundary: the derived fields
     * may have been rebuilt in between, and a proxy is what EDT itself stores and resolves later.
     *
     * @param target the top object in the write transaction
     * @param feature the list feature
     * @param fieldIds the field ids, in order
     * @throws IllegalStateException when {@code target} is not an attached BM top object
     */
    public static void apply(EObject target, EStructuralFeature feature, List<String> fieldIds)
    {
        IBmObject top = target instanceof IBmObject ? (IBmObject)target : null;
        IBmEngine engine = top != null && top.bmIsTop() ? top.bmGetEngine() : null;
        replaceFields(target, feature, fieldIds, top, engine);
    }

    /**
     * A standard field a field-list value names whose offer for that list a call would change - the answer
     * {@link FieldListSupport#offerChange} gives modify_metadata's batch guard.
     */
    public static final class OfferChange
    {
        /** The field's canonical address. */
        public final String address;

        /**
         * Whether the field is offered now - for a {@link #byValidator} field, accepted by EDT's validator:
         * {@code true}, the call takes it away; {@code false}, it brings it back.
         */
        public final boolean offeredNow;

        /**
         * Whether only EDT's validator decides the field: an exchange plan's Code and Description for data
         * locking, which EDT's editor offers whatever the length - so a refusal speaks of what the validator
         * accepts, never of EDT ceasing to offer the field.
         */
        public final boolean byValidator;

        /** The deciding properties the call changes, by their model names, in the order of EDT's rule. */
        public final List<String> properties;

        OfferChange(String address, boolean offeredNow, boolean byValidator, List<String> properties)
        {
            this.address = address;
            this.offeredNow = offeredNow;
            this.byValidator = byValidator;
            this.properties = Collections.unmodifiableList(properties);
        }
    }

    /**
     * Whether {@code feature} decides the offer of a standard field on some kind ({@link FieldAvailability#AVAILABILITY}) -
     * the properties of a batch whose values {@link FieldListSupport#offerChange} needs.
     *
     * @param feature an object's feature (may be {@code null})
     * @return whether a rule reads it
     */
    public static boolean isDecidingProperty(EStructuralFeature feature)
    {
        return decidesAvailability(feature);
    }

    /**
     * The first standard field a field-list value NAMES whose offer for that list a call would change - the
     * question of modify_metadata's batch guard. EDT's rule for the field ({@link FieldAvailability#AVAILABILITY}) is judged
     * on the object's current property values and on the values the call leaves: {@code ends}, where a
     * property the call does not write keeps its current value and everything the call writes applies
     * together. A field whose offer stays as it is - offered before and after, or neither - is left to
     * {@link #resolve}, which judges the list on the object as it stands, and for that field that is also how
     * the call leaves it. A standard field without a rule is offered, or not, whatever the properties say, so
     * no call changes it.
     *
     * <p>The rule is judged on property values both times, never on the derived fields: one rule on two sets
     * of values cannot disagree with itself while EDT's derived data catches up with an earlier call. Which
     * field an entry names is read with the parser and the field lookup {@link #resolve} uses, minus every
     * eligibility check; a value of the wrong shape, or an entry the parser cannot place, is skipped -
     * {@link #resolve} refuses it on its own, so nothing is written either way. A standard field named in
     * English is recognized even before EDT has computed the fields; a Russian name is looked up in
     * them.</p>
     *
     * @param owner the object holding the list
     * @param list the list feature (one of {@link #ELIGIBILITY})
     * @param value the list's wire value
     * @param ends the value the call leaves in each deciding property it writes, keyed by the owner's own
     *            feature: an {@code Integer} length, a {@code Boolean} flag, an enum literal's instance, or a
     *            collection of owners, of which only its emptiness is read
     * @return the first such field, or {@code null} when the call changes the offer of none
     */
    public static OfferChange offerChange(EObject owner, EStructuralFeature list, JsonElement value,
        Map<EStructuralFeature, Object> ends)
    {
        SourceType source = ELIGIBILITY.get(list);
        if (source == null || !(owner instanceof MdObject) || ends.isEmpty())
        {
            return null;
        }
        // The reader and the parser take a property name only to word a refusal; none is wanted here.
        List<String> entries = new ArrayList<>();
        if (readEntries(list.getName(), value, entries) != null)
        {
            return null;
        }
        return firstChange((MdObject)owner, list, source, entries, ends);
    }
}
