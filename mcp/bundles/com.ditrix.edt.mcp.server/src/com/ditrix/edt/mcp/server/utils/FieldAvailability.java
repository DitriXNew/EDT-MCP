/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.metadata.mdclass.HierarchyType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** Models the EDT property dependencies of standard field availability. */
final class FieldAvailability
{
    private FieldAvailability() { }

    /**
     * When EDT offers a standard field for a field list, as rules over the object's own properties - written
     * down once, here: modify_metadata's batch guard judges them on the values a call leaves
     * ({@link FieldListSupport#offerChange}), and the exchange plan's data-lock correction reads them
     * ({@link FieldOffers#validatorRejects}). One rule per kind and standard field whose offer a property of that
     * object decides, for the lists it decides it for; a standard field without a rule is offered, or not,
     * whatever the object's properties say.
     *
     * <p>Measured from EDT's MdFieldInferrer (md 27.1 {@code md.resource}, md 28.0
     * {@code internal.md.bm.derived.inferrers}; the same rules on both lines). EDT creates each of these
     * fields whatever the properties say; a property only decides whether the inferrer gives the field the
     * list's source type:</p>
     * <ul>
     * <li>Code / Description / Number, for both lists, while the object's {@code codeLength} /
     * {@code descriptionLength} / {@code numberLength} is above 0;</li>
     * <li>Parent, for data locking, while a catalog or a chart of characteristic types is
     * {@code hierarchical} - a chart of accounts' Parent is lockable whatever its properties;</li>
     * <li>IsFolder, for data locking, while a chart of characteristic types is {@code hierarchical}, and
     * while a catalog is hierarchical with the {@code hierarchyType} HierarchyFoldersAndItems;</li>
     * <li>a catalog's Owner, for data locking, while the catalog has {@code owners};</li>
     * <li>a chart of calculation types' ActionPeriodIsBasic, for data locking, while
     * {@code actionPeriodUse}.</li>
     * </ul>
     * <p>An exchange plan is the exception: EDT offers its Code and Description for both lists whatever the
     * lengths, and only EDT's validator decides them - for data locking, by the length
     * (FixedFieldDescriptorProvider.createExchangePlanDataLockFields, metadata 19.0 / 19.1). Those two rules
     * are marked {@code byValidator}: {@link FieldListSupport#resolve} applies them through {@link FieldOffers#validatorRejects}, and a
     * batch refusal about them speaks of the validator ({@link OfferChange#byValidator}).
     * Every other rule is a projection of what {@link FieldListSupport#resolve} reads live - the source types EDT derived -
     * onto property values: it says what EDT derives from given values, which is what lets the guard judge
     * the values a call leaves before EDT has derived anything from them. The two readings are pinned to one
     * table on all eight kinds (ModifyMetadataToolFieldListTest). No other property of the eight kinds
     * decides either list: a chart of accounts' Order is never offered, whatever its {@code orderLength}; a
     * task's RoutePoint and BusinessProcess, a business process's Started / Completed / HeadTask and every
     * Date and DeletionMark are lockable unconditionally; Posted and ValueType are never offered.</p>
     */
    static final List<Availability> AVAILABILITY;

    static
    {
        Set<SourceType> both = EnumSet.of(SourceType.INPUT_BY_STRING, SourceType.FIELDS_FOR_LOCKING);
        Set<SourceType> dataLock = EnumSet.of(SourceType.FIELDS_FOR_LOCKING);
        List<Availability> rules = new ArrayList<>();
        rules.add(aboveZero(MdClassPackage.Literals.CATALOG, "Code", both, false, //$NON-NLS-1$
            MdClassPackage.Literals.CATALOG__CODE_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CATALOG, FormModelNames.EN_CATALOG_DESCRIPTION, both, false,
            MdClassPackage.Literals.CATALOG__DESCRIPTION_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES, "Code", both, false, //$NON-NLS-1$
            MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES__CODE_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES, FormModelNames.EN_CATALOG_DESCRIPTION, both, false,
            MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES__DESCRIPTION_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CHART_OF_ACCOUNTS, "Code", both, false, //$NON-NLS-1$
            MdClassPackage.Literals.CHART_OF_ACCOUNTS__CODE_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CHART_OF_ACCOUNTS, FormModelNames.EN_CATALOG_DESCRIPTION, both, false,
            MdClassPackage.Literals.CHART_OF_ACCOUNTS__DESCRIPTION_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CHART_OF_CALCULATION_TYPES, "Code", both, false, //$NON-NLS-1$
            MdClassPackage.Literals.CHART_OF_CALCULATION_TYPES__CODE_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.CHART_OF_CALCULATION_TYPES, FormModelNames.EN_CATALOG_DESCRIPTION, both, false,
            MdClassPackage.Literals.CHART_OF_CALCULATION_TYPES__DESCRIPTION_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.TASK, FormModelNames.EN_CATALOG_DESCRIPTION, both, false,
            MdClassPackage.Literals.TASK__DESCRIPTION_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.DOCUMENT, FormModelNames.EN_DOCUMENT_NUMBER, both, false,
            MdClassPackage.Literals.DOCUMENT__NUMBER_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.BUSINESS_PROCESS, FormModelNames.EN_DOCUMENT_NUMBER, both, false,
            MdClassPackage.Literals.BUSINESS_PROCESS__NUMBER_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.TASK, FormModelNames.EN_DOCUMENT_NUMBER, both, false,
            MdClassPackage.Literals.TASK__NUMBER_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.EXCHANGE_PLAN, "Code", dataLock, true, //$NON-NLS-1$
            MdClassPackage.Literals.EXCHANGE_PLAN__CODE_LENGTH));
        rules.add(aboveZero(MdClassPackage.Literals.EXCHANGE_PLAN, FormModelNames.EN_CATALOG_DESCRIPTION, dataLock, true,
            MdClassPackage.Literals.EXCHANGE_PLAN__DESCRIPTION_LENGTH));
        rules.add(whileSet(MdClassPackage.Literals.CATALOG, "Parent", dataLock, //$NON-NLS-1$
            MdClassPackage.Literals.CATALOG__HIERARCHICAL));
        rules.add(new Availability(MdClassPackage.Literals.CATALOG, "IsFolder", dataLock, false, //$NON-NLS-1$
            values -> Boolean.TRUE.equals(values.of(MdClassPackage.Literals.CATALOG__HIERARCHICAL))
                && values.of(MdClassPackage.Literals.CATALOG__HIERARCHY_TYPE) == HierarchyType.HIERARCHY_FOLDERS_AND_ITEMS,
            MdClassPackage.Literals.CATALOG__HIERARCHICAL, MdClassPackage.Literals.CATALOG__HIERARCHY_TYPE));
        rules.add(new Availability(MdClassPackage.Literals.CATALOG, "Owner", dataLock, false, //$NON-NLS-1$
            values -> !isEmpty(values.of(MdClassPackage.Literals.CATALOG__OWNERS)),
            MdClassPackage.Literals.CATALOG__OWNERS));
        rules.add(whileSet(MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES, "Parent", dataLock, //$NON-NLS-1$
            MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES__HIERARCHICAL));
        rules.add(whileSet(MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES, "IsFolder", dataLock, //$NON-NLS-1$
            MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES__HIERARCHICAL));
        rules.add(whileSet(MdClassPackage.Literals.CHART_OF_CALCULATION_TYPES, "ActionPeriodIsBasic", dataLock, //$NON-NLS-1$
            MdClassPackage.Literals.CHART_OF_CALCULATION_TYPES__ACTION_PERIOD_USE));
        AVAILABILITY = Collections.unmodifiableList(rules);
    }

    static boolean decidesAvailability(EStructuralFeature feature)
    {
        for (Availability rule : AVAILABILITY)
        {
            if (rule.decidedBy.contains(feature))
            {
                return true;
            }
        }
        return false;
    }
    /** Reads one deciding property of the object: its value now, or the value a call leaves in it. */
    @FunctionalInterface
    interface Values
    {
        Object of(EStructuralFeature feature);
    }

    /**
     * One rule of {@link FieldAvailability#AVAILABILITY}: EDT offers the standard field {@code field} of a {@code kind} object
     * for the lists of {@code lists} exactly while {@code offered} holds over {@code decidedBy}.
     */
    static final class Availability
    {
        final EClass kind;

        final String field;

        final Set<SourceType> lists;

        /**
         * EDT's editor offers the field whatever the properties say, and only EDT's validator admits it under
         * this rule: {@link FieldListSupport#resolve} applies it through
         * {@link FieldListSupportFieldOffers#validatorRejects}, and the batch guard's refusal speaks of the validator
         * ({@link OfferChange#byValidator}).
         */
        final boolean byValidator;

        final Predicate<Values> offered;

        /** The properties the rule reads, in the order a refusal names them. */
        final List<EStructuralFeature> decidedBy;

        Availability(EClass kind, String field, Set<SourceType> lists, boolean byValidator, Predicate<Values> offered,
            EStructuralFeature... decidedBy)
        {
            this.kind = kind;
            this.field = field;
            this.lists = Collections.unmodifiableSet(lists);
            this.byValidator = byValidator;
            this.offered = offered;
            this.decidedBy = Collections.unmodifiableList(Arrays.asList(decidedBy));
        }
    }

    /** A rule of {@link FieldAvailability#AVAILABILITY}: {@code field} is offered while the object's {@code length} is above 0. */
    private static Availability aboveZero(EClass kind, String field, Set<SourceType> lists, boolean byValidator,
        EStructuralFeature length)
    {
        return new Availability(kind, field, lists, byValidator,
            values -> values.of(length) instanceof Integer && (Integer)values.of(length) > 0, length);
    }

    /** A rule of {@link FieldAvailability#AVAILABILITY}: {@code field} is offered while the object's {@code flag} is set. */
    private static Availability whileSet(EClass kind, String field, Set<SourceType> lists, EStructuralFeature flag)
    {
        return new Availability(kind, field, lists, false, values -> Boolean.TRUE.equals(values.of(flag)), flag);
    }

    /** The rule of {@link FieldAvailability#AVAILABILITY} deciding {@code field} of {@code owner} for the list of {@code list}. */
    static Availability availability(EObject owner, SourceType list, String field)
    {
        for (Availability rule : AVAILABILITY)
        {
            if (rule.kind.isInstance(owner) && rule.lists.contains(list) && rule.field.equalsIgnoreCase(field))
            {
                return rule;
            }
        }
        return null;
    }

    /** What a rule reads of a property's value: a list by whether it holds anything, any other value as it is. */
    static Object reading(EStructuralFeature feature, Object value)
    {
        return feature.isMany() ? Boolean.valueOf(!isEmpty(value)) : value;
    }

    /** Whether a list-valued property holds nothing; a value that is no collection holds nothing. */
    private static boolean isEmpty(Object value)
    {
        return !(value instanceof Collection<?>) || ((Collection<?>)value).isEmpty();
    }
}
