// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.bsl.model.BslPackage;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.ExtensionAdoptedProperty;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/**
 * What of a form EDT keeps in the stored base copy of an adopted form, so the copy and the source form compare
 * without false differences. EDT's form copier leaves out event handlers, command actions, the command
 * interface, the form module, conditional appearance and dynamic-list settings, references to common and
 * standard commands, and every form attribute, command and parameter the extension has not adopted (with the
 * data paths that start at such an attribute); EDT's merge leaves out the attribute and command ids too.
 */
public final class FormSnapshotFilter implements ModelSnapshot.Filter
{
    private static final List<EReference> MEMBER_LISTS = List.of(FormPackage.Literals.FORM__ATTRIBUTES,
        FormPackage.Literals.FORM__FORM_COMMANDS, FormPackage.Literals.FORM__PARAMETERS);

    private static final Set<EStructuralFeature> LEFT_OUT = Set.of(
        FormPackage.Literals.EVENT_HANDLER_CONTAINER__HANDLERS,
        FormPackage.Literals.FORM_COMMAND__ACTION,
        FormPackage.Literals.FORM__COMMAND_INTERFACE,
        FormPackage.Literals.FORM__BASE_FORM,
        FormPackage.Literals.FORM__EXTENSION_FORM,
        FormPackage.Literals.FORM__CONDITIONAL_APPEARANCE,
        FormPackage.Literals.DYNAMIC_LIST_EXT_INFO__LIST_SETTINGS,
        FormPackage.Literals.ABSTRACT_FORM_ATTRIBUTE__ID,
        FormPackage.Literals.FORM_COMMAND__ID,
        FormPackage.Literals.FORM_ITEM__ID,
        MdClassPackage.Literals.ABSTRACT_FORM__MD_FORM,
        MdClassPackage.Literals.ADJUSTABLE_BOOLEAN__FOR);

    /** Per member list of the form, the names the extension adopted. */
    private final Map<EReference, Set<String>> adopted;

    private FormSnapshotFilter(Map<EReference, Set<String>> adopted)
    {
        this.adopted = adopted;
    }

    /**
     * The filter for an adopted form.
     *
     * @param extensionForm the extension's own form (not its base copy); its adopted members decide which
     *     source members the base copy holds
     * @return the filter
     */
    public static FormSnapshotFilter forExtensionForm(Form extensionForm)
    {
        Map<EReference, Set<String>> adopted = new HashMap<>();
        for (EReference list : MEMBER_LISTS)
        {
            Set<String> names = new HashSet<>();
            if (extensionForm != null)
            {
                for (Object member : (List<?>)extensionForm.eGet(list))
                {
                    if (member instanceof ExtensionAdoptedProperty property && Boolean.TRUE.equals(property.getAdopted())
                        && member instanceof EObject object && ModelSnapshot.nameOf(object) != null)
                    {
                        names.add(ModelSnapshot.nameOf(object));
                    }
                }
            }
            adopted.put(list, names);
        }
        return new FormSnapshotFilter(adopted);
    }

    @Override
    public boolean includes(EObject owner, EStructuralFeature feature)
    {
        if (LEFT_OUT.contains(feature)
            || feature.getEContainingClass() == FormPackage.Literals.EXTENSION_ADOPTED_PROPERTY)
        {
            return false;
        }
        return !(feature instanceof EReference reference && reference.getEReferenceType() == BslPackage.Literals.MODULE);
    }

    @Override
    public boolean includesChild(EObject owner, EReference feature, EObject child)
    {
        Set<String> names = adopted.get(feature);
        if (names != null && owner instanceof Form)
        {
            return names.contains(ModelSnapshot.nameOf(child));
        }
        if (child instanceof AbstractDataPath path)
        {
            return startsAtKeptAttribute(path);
        }
        return true;
    }

    @Override
    public boolean includesTarget(EObject owner, EReference feature, EObject target)
    {
        if (MdClassPackage.Literals.COMMON_COMMAND.isInstance(target) || MdClassPackage.Literals.BASIC_COMMAND.isInstance(target))
        {
            return false;
        }
        // A reference to a form member the copy does not hold.
        for (EObject current = target; current != null; current = current.eContainer())
        {
            EObject container = current.eContainer();
            if (container instanceof Form && adopted.containsKey(current.eContainmentFeature()))
            {
                return adopted.get(current.eContainmentFeature()).contains(ModelSnapshot.nameOf(current));
            }
        }
        return true;
    }

    @Override
    public boolean attributesOnly(EObject object)
    {
        // A data path's resolved objects are derived from its segments.
        return object instanceof AbstractDataPath;
    }

    private boolean startsAtKeptAttribute(AbstractDataPath path)
    {
        List<String> segments = path.getSegments();
        if (segments == null || segments.isEmpty() || segments.get(0) == null)
        {
            return true;
        }
        String first = segments.get(0);
        int dot = first.indexOf('.');
        String attribute = dot < 0 ? first : first.substring(0, dot);
        return adopted.get(FormPackage.Literals.FORM__ATTRIBUTES).contains(attribute);
    }
}
