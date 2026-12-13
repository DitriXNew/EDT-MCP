/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FieldAvailability.availability;
import static com.ditrix.edt.mcp.server.utils.FieldAvailability.reading;
import static com.ditrix.edt.mcp.server.utils.FieldListEntries.parse;
import static com.ditrix.edt.mcp.server.utils.FieldListSupport.STANDARD_ATTRIBUTE;
import static com.ditrix.edt.mcp.server.utils.FieldReferences.symbolicName;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.FieldAvailability.Availability;
import com.ditrix.edt.mcp.server.utils.FieldAvailability.Values;
import com.ditrix.edt.mcp.server.utils.FieldListEntries.Target;
import com.ditrix.edt.mcp.server.utils.FieldListSupport.OfferChange;
import com._1c.g5.v8.dt.mcore.DerivedField;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.FieldSource;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.DbObjectAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Table;

/** Checks field eligibility and predicts changes in the submitted batch. */
final class FieldOffers
{
    private FieldOffers() { }

    /** EDT's fixed field of an object-data table: its own reference, never a key field. */
    private static final String TABLE_REF_FIELD = "Ref"; //$NON-NLS-1$

    static OfferChange firstChange(MdObject owner, EStructuralFeature list, SourceType source,
        List<String> entries, Map<EStructuralFeature, Object> ends)
    {
        String ownerAddress = MetadataNodeResolver.addressOf(owner);
        List<Field> fields = owner instanceof FieldSource ? fieldsOf(owner) : Collections.<Field> emptyList();
        Values now = owner::eGet;
        Values after = feature -> ends.containsKey(feature) ? ends.get(feature) : owner.eGet(feature);
        for (String entry : entries)
        {
            Target target = new Target();
            if (parse(entry, owner, ownerAddress, list.getName(), target) != null
                || !STANDARD_ATTRIBUTE.equals(target.kind))
            {
                continue;
            }
            Field match = find(fields, target.kind, target.name);
            Availability rule = availability(owner, source, match != null ? match.getName() : target.name);
            if (rule == null)
            {
                continue;
            }
            boolean offeredNow = rule.offered.test(now);
            if (offeredNow == rule.offered.test(after))
            {
                continue;
            }
            return describeChange(rule, now, after, ownerAddress, offeredNow);
        }
        return null;
    }

    private static OfferChange describeChange(Availability rule, Values now, Values after,
        String ownerAddress, boolean offeredNow)
    {
        List<String> changed = new ArrayList<>();
        for (EStructuralFeature feature : rule.decidedBy)
        {
            if (!Objects.equals(reading(feature, now.of(feature)), reading(feature, after.of(feature))))
            {
                changed.add(feature.getName());
            }
        }
        return new OfferChange(symbolicName(ownerAddress, STANDARD_ATTRIBUTE, rule.field), offeredNow,
            rule.byValidator, changed);
    }

    /**
     * Whether {@code field} of {@code owner} is offered for the list of {@code source}: the editor's
     * rule, narrowed by the validator's.
     */
    static boolean isOffered(EObject owner, Field field, SourceType source)
    {
        if (source == SourceType.EDB_TABLE_KEY_FIELDS)
        {
            return field != null && owner instanceof Table && !TABLE_REF_FIELD.equals(field.getName());
        }
        return field != null && field.getSourceTypes().contains(source) && !validatorRejects(owner, field, source);
    }

    /**
     * Whether EDT's model validator rejects {@code field} of {@code owner} in the list of
     * {@code source} although EDT's editor offers it. On the eight kinds the validator is narrower than
     * MdFieldInferrer in two places (md 27.1 / 28.0, metadata 19.0 / 19.1):
     * <ul>
     * <li>input by string: ValidationUtil.isInputByStringReady accepts a derived field only from an
     * object attribute or a common attribute, so a task's addressing attribute is marked (error 4);</li>
     * <li>data locking on an exchange plan: FixedFieldDescriptorProvider.createExchangePlanDataLockFields
     * admits Code and Description only while their length is not 0 (their {@code byValidator} rules of
     * {@link FieldAvailability#AVAILABILITY}) and has no ExchangeDate at all,
     * while the inferrer gives all three FIELDS_FOR_LOCKING whatever the lengths, so they are marked
     * (error 81). ValidationUtil.isDataLockReady judges a standard field by its name against that
     * table, and a derived field by its type, of which the inferrer never offers more. On the seven
     * other kinds every standard field the inferrer offers for data locking is in the validator's
     * table.</li>
     * </ul>
     */
    private static boolean validatorRejects(EObject owner, Field field, SourceType source)
    {
        if (source == SourceType.FIELDS_FOR_LOCKING)
        {
            return owner instanceof ExchangePlan && !(field instanceof DerivedField)
                && exchangePlanLockRejects((ExchangePlan)owner, field.getName());
        }
        // A table's derived fields stand for its own table fields (origin mdclass.Field), not for an object
        // attribute: the attribute rule below is the BasicDbObject validator's and does not apply to them.
        if (source != SourceType.INPUT_BY_STRING || !(field instanceof DerivedField) || owner instanceof Table)
        {
            return false;
        }
        EObject origin = ((DerivedField)field).getSource();
        return !(origin instanceof DbObjectAttribute || origin instanceof CommonAttribute);
    }

    /**
     * Whether EDT's validator refuses the exchange plan's standard field {@code name} for data locking
     * ({@link FieldOffers#validatorRejects}): its ExchangeDate always, its Code and Description by their
     * {@code byValidator} rules of {@link FieldAvailability#AVAILABILITY} - the one place their length condition is written.
     */
    private static boolean exchangePlanLockRejects(ExchangePlan plan, String name)
    {
        if ("ExchangeDate".equals(name)) //$NON-NLS-1$
        {
            return true;
        }
        Availability rule = availability(plan, SourceType.FIELDS_FOR_LOCKING, name);
        return rule != null && rule.byValidator && !rule.offered.test(plan::eGet);
    }

    /** Reads the wire value into address strings: an array of strings, or one string. */
    /**
     * The field of that kind and name - the kind compared with the field's own prefix, the name with
     * its English {@code name} and its Russian {@code nameRu}, case aside. The Russian names of the
     * standard fields are the model's own: MdFieldInferrer writes them as literals into
     * {@code nameRu}, so no list of names is kept here. An attribute's derived field carries its
     * programmatic Name as both {@code name} and {@code nameRu} (MdFieldInferrer.newDerivedField); a
     * common attribute's field has NO {@code nameRu} (CommonAttributeFieldInferrer sets it to null, md
     * 27.1 and 28.0), so it is matched by its Name alone, and the comparison is null-safe.
     */
    static Field find(List<Field> fields, String kind, String name)
    {
        for (Field field : fields)
        {
            if (field != null && kind.equalsIgnoreCase(field.getFieldIdPrefix())
                && (name.equalsIgnoreCase(field.getName()) || name.equalsIgnoreCase(field.getNameRu())))
            {
                return field;
            }
        }
        return null;
    }

    static List<Field> fieldsOf(EObject owner)
    {
        try
        {
            return new ArrayList<>(((FieldSource)owner).getFields());
        }
        catch (RuntimeException e)
        {
            return Collections.emptyList();
        }
    }
}
