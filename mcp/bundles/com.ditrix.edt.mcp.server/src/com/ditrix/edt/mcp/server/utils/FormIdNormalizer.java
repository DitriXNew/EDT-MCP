/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.form.service.FormIdentifierService;

/** Normalizes persisted attribute and command identifiers while preserving adopted identifiers. */
final class FormIdNormalizer
{
    private FormIdNormalizer()
    {
    }

    private static final String FEATURE_ADOPTED = "adopted"; //$NON-NLS-1$

    /**
     * Reserves, in {@code seen}, the ids of every candidate this pass may not rewrite, BEFORE the
     * renumbering loop runs. Non-zero item ids follow EDT's
     * {@code FormIdentifierService.hasValidId(FormItem)} rule. Reserving negative ids is inert for
     * attributes and commands, whose passes still keep and allocate only positive ids.
     * <p>
     * Without it the outcome would depend on containment order: an own object visited before the
     * adopted object holding the same id would claim that id and keep it, leaving the collision the
     * pass exists to remove - and the adopted twin can never be moved out of the way. Reserving
     * first makes "an own id avoids every adopted id" hold whichever comes first in the model.
     *
     * @param candidates the pass's candidates, in model order
     * @param seen the id set the renumbering loop allocates around
     */
    static void reserveAdoptedIds(List<EObject> candidates, Set<Integer> seen)
    {
        for (EObject candidate : candidates)
        {
            int id = FormModelValues.intFeature(candidate, FEATURE_ID);
            if (id != 0 && !isFormObjectRenumberable(candidate))
            {
                seen.add(Integer.valueOf(id));
            }
        }
    }

    /**
     * Returns whether id normalization may write to {@code object}. The nearest container (self
     * included) exposing the nullable {@code adopted} feature owns the adoption state; this lets an
     * attribute column inherit the state of its containing attribute without assuming a concrete
     * form-model type. A missing feature preserves the non-extension behaviour.
     *
     * <p>Writing a replacement id into an adopted object marks it changed and materializes merged
     * base-form content into the extension delta, corrupting {@code Form.form} (issue #514).</p>
     */
    static boolean isFormObjectRenumberable(EObject object)
    {
        for (EObject holder = object; holder != null; holder = holder.eContainer())
        {
            EStructuralFeature adopted = holder.eClass().getEStructuralFeature(FEATURE_ADOPTED);
            if (adopted != null)
            {
                return holder.eGet(adopted) == null;
            }
        }
        return true;
    }

    static EObject liveReference(EObject owner, String featureName)
    {
        EObject reference = FormModelAccess.singleReference(owner, featureName);
        return reference != null && !reference.eIsProxy() ? reference : null;
    }

    /**
     * Runs the three id repairs, then drops EDT's cached id counters (BM properties) on the form and
     * its live base/extension peer, which share the attribute and command id space, so the designer's
     * next allocation rescans them (issue #723). Package-visible for the unit test.
     */
    static void normalizeFormIds(EObject formModel)
    {
        normalizeFormAttributeIds(formModel);
        FormItemIds.normalizeFormItemIds(formModel);
        normalizeFormCommandIds(formModel);
        for (EObject form : new EObject[] { formModel, liveReference(formModel, FEATURE_EXTENSION_FORM),
            liveReference(formModel, FEATURE_BASE_FORM) })
        {
            if (form instanceof IBmObject)
            {
                FormIdentifierService.INSTANCE.clearCaches((IBmObject)form);
            }
        }
    }

    /**
     * Repairs {@code AbstractFormAttribute.id} uniqueness in the platform's independent per-list
     * scopes: the form's {@code attributes}, each attribute's {@code columns}, and each
     * {@code FormAttributeAdditionalColumns.columns}. The designer allocates replacements from one
     * form-wide attribute id space, independent from {@code FormItem.id}, so the wide allocation
     * ceiling and running maximum are shared by every scope.
     *
     * <p>Targets are reached reflectively through persisted named containments only. Each scope gets
     * its own {@code seen} set and reserves its adopted ids before considering own objects.</p>
     * Package-visible for the headless unit test.
     */
    static void normalizeFormAttributeIds(EObject formModel)
    {
        EClass attributeClass = FormModelAccess.formEClass(formModel, ECLASS_ABSTRACT_FORM_ATTRIBUTE);
        if (attributeClass == null)
        {
            return;
        }

        int max = FormIdAllocation.maxAttributeIdForAllocation(formModel, attributeClass);
        EObject extensionForm = liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, FormIdAllocation.maxAttributeIdForAllocation(extensionForm, attributeClass));
        }
        List<EObject> attributes = persistedAttributeIdScope(formModel, FEATURE_ATTRIBUTES,
            attributeClass);
        max = normalizeIdScope(attributes, max);
        for (EObject attribute : attributes)
        {
            max = normalizeIdScope(
                persistedAttributeIdScope(attribute, FEATURE_COLUMNS, attributeClass), max);
            for (EObject additionalColumns :
                persistedContainmentList(attribute, FEATURE_ADDITIONAL_COLUMNS))
            {
                max = normalizeIdScope(
                    persistedAttributeIdScope(additionalColumns, FEATURE_COLUMNS, attributeClass),
                    max);
            }
        }
    }

    private static int normalizeIdScope(List<EObject> members, int max)
    {
        Set<Integer> seen = new HashSet<>();
        reserveAdoptedIds(members, seen);
        for (EObject member : members)
        {
            int id = FormModelValues.intFeature(member, FEATURE_ID);
            if (id > 0 && seen.add(Integer.valueOf(id)))
            {
                continue;
            }
            if (!isFormObjectRenumberable(member))
            {
                continue;
            }
            do
            {
                max++;
            }
            while (max <= 0 || seen.contains(Integer.valueOf(max)));
            FormModelValues.setIntFeature(member, FEATURE_ID, max);
            seen.add(Integer.valueOf(max));
        }
        return max;
    }

    private static List<EObject> persistedAttributeIdScope(EObject owner, String featureName,
        EClass attributeClass)
    {
        List<EObject> attributes = new ArrayList<>();
        for (EObject child : persistedContainmentList(owner, featureName))
        {
            if (attributeClass.isInstance(child))
            {
                attributes.add(child);
            }
        }
        return attributes;
    }

    /**
     * Returns one persisted containment list by reflective feature name. A missing, computed,
     * transient, non-containment or single-valued feature contributes no list and is never read.
     */
    private static List<EObject> persistedContainmentList(EObject owner, String featureName)
    {
        List<EObject> result = new ArrayList<>();
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || !feature.isMany() || !((EReference)feature).isContainment()
            || feature.isDerived() || feature.isTransient())
        {
            return result;
        }
        for (EObject child : PersistedContents.of(owner))
        {
            if (child.eContainingFeature() == feature)
            {
                result.add(child);
            }
        }
        return result;
    }

    /**
     * Repairs the form-wide {@code FormCommand.id} invariant before validation/export sees the model.
     * The designer allocates these ids through {@code getNextCommandId}; commands have their own id
     * space, independent from form items and form attributes.
     *
     * <p>The ceiling is read WIDE and the repair targets are collected NARROW - see the block
     * comment above. The platform repairs command ids by addressing
     * {@code FormPackage.Literals.FORM__FORM_COMMANDS} outright. The inferred
     * {@code FormStandardCommand} behind the transient {@code FormStandardCommandSource.commands}
     * is NOT a {@code FormCommand} - it extends {@code Command} directly and declares no {@code id}
     * - so it never entered this loop even before the narrowing; this is parity with the platform
     * rather than a change in the numbers produced.</p>
     * Package-visible for the headless unit test.
     */
    static void normalizeFormCommandIds(EObject formModel)
    {
        EClass commandClass = FormModelAccess.formEClass(formModel, ECLASS_FORM_COMMAND);
        if (commandClass == null)
        {
            return;
        }

        List<EObject> commands = new ArrayList<>();
        int max = FormIdAllocation.maxCommandIdForAllocation(formModel, commandClass);
        EObject extensionForm = liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, FormIdAllocation.maxCommandIdForAllocation(extensionForm, commandClass));
        }
        for (EObject obj : PersistedContents.descendants(formModel))
        {
            if (!commandClass.isInstance(obj))
            {
                continue;
            }
            commands.add(obj);
        }

        normalizeIdScope(commands, max);
    }
}
