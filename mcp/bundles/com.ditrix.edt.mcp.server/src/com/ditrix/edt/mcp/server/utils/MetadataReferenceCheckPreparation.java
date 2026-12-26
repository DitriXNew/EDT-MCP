// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.*;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Checks that a reference can be re-fetched and assigned to its owning feature. */
public final class MetadataReferenceCheckPreparation
{
    // Member classes offered by the functional option content picker.
    private static final List<EClass> OPTION_MEMBERS = List.of(BASIC_COMMAND, DB_OBJECT_ATTRIBUTE,
        REPORT_ATTRIBUTE, REPORT_TABULAR_SECTION_ATTRIBUTE, DATA_PROCESSOR_ATTRIBUTE,
        DATA_PROCESSOR_TABULAR_SECTION_ATTRIBUTE, REGISTER_ATTRIBUTE, REGISTER_DIMENSION, REGISTER_RESOURCE,
        ADDRESSING_ATTRIBUTE, BASIC_TABULAR_SECTION, TABULAR_SECTION_ATTRIBUTE, ACCOUNTING_FLAG,
        EXT_DIMENSION_ACCOUNTING_FLAG, TABLE, FIELD, CUBE, DIMENSION_TABLE, DIMENSION, RESOURCE, FUNCTION);

    private MetadataReferenceCheckPreparation() { }

    public static String validateReferenceTarget(String prop, EStructuralFeature feature,
        MdObject target, String fqn)
    {
        return validateReferenceTarget(prop, feature, target, fqn, null);
    }

    public static String validateReferenceTarget(String prop, EStructuralFeature feature,
        MdObject target, String fqn, IEObjectProvider groupCatalogue)
    {
        return validateReferenceTarget(prop, feature, target, fqn, groupCatalogue, null);
    }

    public static String validateReferenceTarget(String prop, EStructuralFeature feature, // NOSONAR the owner joins the existing reference inputs
        MdObject target, String fqn, IEObjectProvider groupCatalogue, EObject owner)
    {
        if (target == null)
        {
            return ToolResult.error(MSG_REFERENCE_TARGET + fqn + MSG_FOR_PROP + prop + "' was not found. " //$NON-NLS-1$
                + referenceNotFoundHint(feature, groupCatalogue)).toJson();
        }
        if (!(target instanceof IBmObject))
        {
            return ToolResult.error(MSG_REFERENCE_TARGET + fqn + MSG_FOR_PROP + prop + "' must be a " //$NON-NLS-1$
                + "top-level object; references to members are not supported.").toJson(); //$NON-NLS-1$
        }
        boolean isForm = BASIC_FORM.isSuperTypeOf(target.eClass());
        boolean isTemplate = target instanceof BasicTemplate;
        boolean isField = TableFieldReferences.isFieldReference(feature, target);
        boolean optionMember = feature == FUNCTIONAL_OPTION__CONTENT
            && OPTION_MEMBERS.stream().anyMatch(type -> type.isSuperTypeOf(target.eClass()));
        boolean typedMember = feature == COLUMN__REFERENCES || feature == TASK__MAIN_ADDRESSING_ATTRIBUTE
            || feature == CALCULATION_REGISTER__SCHEDULE_VALUE || feature == CALCULATION_REGISTER__SCHEDULE_DATE;
        if (!isForm && !isTemplate && !isField && !optionMember && !typedMember && !((IBmObject)target).bmIsTop())
        {
            return ToolResult.error(MSG_REFERENCE_TARGET + fqn + MSG_FOR_PROP + prop + "' must be a " //$NON-NLS-1$
                + "top-level object; references to members are not supported here.").toJson(); //$NON-NLS-1$
        }
        String fieldRefusal = isField ? TableFieldReferences.refusal(prop, owner, target, fqn) : null;
        if (fieldRefusal != null)
        {
            return ToolResult.error(fieldRefusal).toJson();
        }
        return referenceTypeError(prop, feature, target, fqn);
    }

    private static String referenceTypeError(String prop, EStructuralFeature feature, MdObject target, String fqn)
    {
        EClass targetType = ((EReference)feature).getEReferenceType();
        if (targetType != null && !targetType.isSuperTypeOf(target.eClass()))
        {
            return ToolResult.error("'" + fqn + MSG_IS_A + target.eClass().getName() + " but '" + prop //$NON-NLS-1$ //$NON-NLS-2$
                + "' requires a " + targetType.getName() + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * The "how to address this reference" hint appended to a not-found error: a {@code group} feature
     * (declared against the mcore {@code CommandGroup} interface - see
     * {@link MetadataPropertyIntrospector} class doc) gets ONE merged hint naming BOTH forms it
     * accepts - the {@code CommandGroup.<Name>} FQN of a configuration group and the bare name of a
     * platform STANDARD group - plus the standard groups themselves, in both identifiers, because the
     * Russian one is discoverable nowhere else (issue #508). Every other reference feature gets the
     * generic FQN hint.
     */
    static String referenceNotFoundHint(EStructuralFeature feature,
        IEObjectProvider groupCatalogue)
    {
        if (MetadataReferenceKinds.isCommandGroupReference(feature))
        {
            return StandardCommandGroupResolver.addressingHint(groupCatalogue);
        }
        return "Use a valid FQN (e.g. 'Catalog.Products'); check with get_metadata_objects."; //$NON-NLS-1$
    }
}
