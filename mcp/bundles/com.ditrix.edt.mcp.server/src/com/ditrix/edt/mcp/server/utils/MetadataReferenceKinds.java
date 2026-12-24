/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.ValueKind;

/** Classifies EMF references that can be addressed as individual properties. */
public final class MetadataReferenceKinds
{
    private MetadataReferenceKinds()
    {
    }

    /**
     * Classifies a reference feature: the localized synonym map and the explicitly-supported contained
     * values (TypeDescription, Picture and QName), plus the measured many-containment mcore Value-list
     * shape, are assignable; a non-containment reference to an {@code MdObject} is a plain object
     * reference (single or many); every other reference is excluded ({@code null}).
     *
     * <p>A {@link com._1c.g5.v8.dt.metadata.mdclass.BasicCommand#getGroup() BasicCommand.group} feature
     * is declared against {@code com._1c.g5.v8.dt.mcore.CommandGroup} - the base interface both the
     * platform's {@code StandardCommandGroup} (a built-in group, addressed by an enum category, not an
     * FQN) and the metadata {@code com._1c.g5.v8.dt.metadata.mdclass.CommandGroup} (a real top
     * {@code MdObject}, e.g. {@code CommandGroup.Sales}) implement. The generic MdObject check above
     * would miss it (the DECLARED target type is the mcore interface, not the mdclass one), so a
     * reference declared against that mcore interface is admitted too - issue #262. Only the metadata
     * {@code CommandGroup} resolves by FQN, so WRITING a {@code StandardCommandGroup} stays out of
     * scope (see {@code ModifyMetadataTool}'s reference-not-found handling) - but what a feature
     * admits, it must also READ: an admitted target that is present is rendered and identified by
     * {@link MetadataReferenceLabels#referenceTarget}, never reported as an empty property.</p>
     *
     * <p>A BasicDbObject's {@code inputByString} / {@code dataLockFields} is the one admitted
     * non-containment list whose target is not an {@code MdObject}: it is declared against mcore
     * {@code Field}, the object's own transient derived fields, and is classified as
     * {@link ValueKind#FIELD_LIST} by target type through {@link FieldListSupport}'s measured
     * eligibility table (issue #740). It never reaches the MANY_REFERENCE branch below, so the census
     * {@link MetadataCollectionRead#renderReferenceList} documents stays true.</p>
     */
    static ValueKind classifyReference(EReference ref)
    {
        if (MetadataMemberValues.isFeature(ref)) return ValueKind.MEMBER_VALUES;
        if (FormChoiceParameters.isFeature(ref)) return ValueKind.FORM_CHOICE_VALUES;

        // The synonym (and other localized strings) is a containment map-entry reference reached
        // via getSynonym(); the remaining containment exceptions are explicit small value types.
        // Every other containment reference is a child/owned-object relation, not an assignable value.
        if ("synonym".equals(ref.getName()) || isMapEntry(ref)) //$NON-NLS-1$
        {
            return ValueKind.LOCALIZED_STRING;
        }
        if (isTypeDescription(ref))
        {
            return ValueKind.TYPE_DESCRIPTION;
        }
        return classifyContainedOrLinked(ref);
    }

    private static ValueKind classifyContainedOrLinked(EReference ref)
    {
        if (isContainedValue(ref, McorePackage.Literals.PICTURE, true))
        {
            return ValueKind.PICTURE;
        }
        if (isContainedValue(ref, McorePackage.Literals.QNAME, false))
        {
            return ValueKind.QNAME;
        }
        // A form item's colours and fonts are declared exactly against the abstract mcore Color /
        // Font (issue #660); the concrete value is a ColorDef / ColorRef / FontDef / FontRef.
        if (isContainedValue(ref, McorePackage.Literals.COLOR, false))
        {
            return ValueKind.COLOR;
        }
        if (isContainedValue(ref, McorePackage.Literals.FONT, false))
        {
            return ValueKind.FONT;
        }
        return classifyObjectReference(ref);
    }

    private static ValueKind classifyObjectReference(EReference ref)
    {
        // Census of the EDT sources: `contains Value[]` occurs exactly once in MdClass.xcore
        // (WebService.xdtoPackages) and zero times in Form.xcore. Admit that measured shape while
        // keeping every other many containment classified as a child collection and excluded.
        if (isContainedValueList(ref))
        {
            return ValueKind.MCORE_VALUE_LIST;
        }
        if (ExcludedCommandsSupport.isFeature(ref))
        {
            return ValueKind.EXCLUDED_COMMANDS;
        }
        // A list of the object's OWN derived fields (inputByString / dataLockFields, issue #740): a
        // non-containment many-valued reference to mcore Field, gated by a measured table. A Field is
        // no MdObject, so this never overlaps the object-reference branch below.
        if (FieldListSupport.isFieldListFeature(ref))
        {
            return ValueKind.FIELD_LIST;
        }
        // A non-containment reference whose target is a metadata object (MdObject subtype), OR the
        // mcore CommandGroup interface (BasicCommand.group - see the class doc above), is a plain
        // object reference, settable by FQN. Containment refs (child collections) and other non-MdObject
        // refs (e.g. the EObject-typed suppressObject) are excluded. Derived / transient /
        // non-changeable refs are already filtered upstream by isAssignable.
        EClass targetType = ref.getEReferenceType();
        if (!ref.isContainment() && targetType != null
            && (MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(targetType)
                || McorePackage.Literals.COMMAND_GROUP.isSuperTypeOf(targetType)))
        {
            return ref.isMany() ? ValueKind.MANY_REFERENCE : ValueKind.REFERENCE;
        }
        return null;
    }

    /**
     * The target metadata-type name of a reference feature (e.g. {@code "Subsystem"}), or
     * {@code "metadata object"} when the target is the abstract base {@code MdObject} (e.g. a
     * subsystem's content may hold any object). Used to report the allowed target in the schema.
     */
    static String referenceTargetTypeName(EStructuralFeature feature)
    {
        if (!(feature instanceof EReference))
        {
            return null;
        }
        EClass target = ((EReference)feature).getEReferenceType();
        if (target == null)
        {
            return null;
        }
        return MdClassPackage.Literals.MD_OBJECT == target ? "metadata object" : target.getName(); //$NON-NLS-1$
    }

    /**
     * Whether a reference feature's declared target is the mcore {@code CommandGroup} interface - the
     * base both a configuration {@code CommandGroup} (an {@code MdObject}, FQN-addressed) and a
     * platform {@code StandardCommandGroup} (name-addressed) implement.
     */
    public static boolean isCommandGroupReference(EStructuralFeature feature)
    {
        return feature instanceof EReference
            && ((EReference)feature).getEReferenceType() == McorePackage.Literals.COMMAND_GROUP;
    }

    /** A localized-string map feature (e.g. the synonym) is a containment ref to a *MapEntry EClass. */
    private static boolean isMapEntry(EReference reference)
    {
        EClassifier type = reference.getEType();
        return type != null && type.getName() != null && type.getName().contains("MapEntry"); //$NON-NLS-1$
    }

    /** Type properties can be recognized even before a preceding create supplies the instance. */
    public static boolean isTypeProperty(String normalizedFqn, String name)
    {
        if (FormModelNames.FEATURE_VALUE_TYPE.equalsIgnoreCase(name))
        {
            return true;
        }
        // A top-level enum such as StyleItem.type cannot contain a TypeDescription.
        String[] parts = normalizedFqn == null ? new String[0] : normalizedFqn.split("\\.", 3);
        return TypeProperties.NAMES.stream().anyMatch(key -> key.equalsIgnoreCase(name)
            && (parts.length != 2 || MetadataTypeUtils.typeCanContain(parts[0], key)));
    }

    private static final class TypeProperties
    {
        static final java.util.List<String> NAMES = MdClassPackage.eINSTANCE.getEClassifiers().stream()
            .filter(EClass.class::isInstance).map(EClass.class::cast)
            .flatMap(type -> type.getEReferences().stream())
            .filter(MetadataReferenceKinds::isTypeDescription)
            .map(EReference::getName).distinct().toList();
    }

    private static boolean isTypeDescription(EReference reference)
    {
        EClassifier type = reference.getEType();
        return type != null && "TypeDescription".equals(type.getName()); //$NON-NLS-1$
    }

    /**
     * Whether {@code reference} is a single-valued contained value of {@code expectedType}. Picture
     * subtypes are accepted; QName is intentionally exact because the model defines one trivial value
     * class and no polymorphic value family for it.
     */
    private static boolean isContainedValue(EReference reference, EClass expectedType,
        boolean acceptSubtypes)
    {
        EClass target = reference.getEReferenceType();
        return reference.isContainment() && !reference.isMany() && target != null
            && (target == expectedType || acceptSubtypes && expectedType.isSuperTypeOf(target));
    }

    /** A many-valued containment declared exactly against the abstract mcore Value base class. */
    private static boolean isContainedValueList(EReference reference)
    {
        return reference.isContainment() && reference.isMany()
            && reference.getEReferenceType() == McorePackage.Literals.VALUE;
    }
}
