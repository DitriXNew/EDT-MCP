/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelValidator.*;
import static com.ditrix.edt.mcp.server.utils.FormValidationValues.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.TypeDescription;

/** Root properties, command bar and value type checks. */
final class FormModelRootChecks
{
    private FormModelRootChecks() { }

    private static final String FEATURE_AUTO_COMMAND_BAR = "autoCommandBar"; //$NON-NLS-1$
    private static final String FEATURE_MAIN = "main"; //$NON-NLS-1$
    /** The id the platform WANTS on a form's root auto command bar; see the check that spares it. */
    private static final int AUTO_COMMAND_BAR_ID_SENTINEL = -1;

    static void checkValueTypes(EObject owner, List<Finding> findings)
    {
        Object valueType = value(owner, "valueType"); //$NON-NLS-1$
        if (valueType instanceof TypeDescription)
        {
            FormValueTypePolicy.Problem problem = FormValueTypePolicy.check(owner, (TypeDescription)valueType);
            if (problem != null && FormValueTypePolicy.INVALID_TYPE.equals(problem.code()))
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_INVALID_FORM_VALUE_TYPE,
                    FormValidationTree.pathOf(owner), problem.message()));
            }
            else if (problem != null)
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_UNAVAILABLE_FORM_VALUE_TYPES,
                    FormValidationTree.pathOf(owner), problem.message()));
            }
        }
        for (EObject child : PersistedContents.of(owner))
        {
            checkValueTypes(child, findings);
        }
    }

    // --- the form root -------------------------------------------------------------------------

    /**
     * A form carries ONE main attribute or none - the platform reports two as an error
     * ({@code FormValidator.isMainFormAttributeOneOrNone}, code 5) rather than picking one. A root
     * ext-info left behind by a main attribute that is gone is reported too: the platform tolerates
     * it (nothing clears it on delete), but the form then advertises events it no longer backs.
     */
    static void checkMainAttribute(EObject formModel, List<Finding> findings)
    {
        List<String> mains = new ArrayList<>();
        for (EObject attr : list(formModel, FEATURE_ATTRIBUTES))
        {
            if (Boolean.TRUE.equals(value(attr, FEATURE_MAIN)))
            {
                mains.add(nameOf(attr));
            }
        }
        if (mains.size() > 1)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MULTIPLE_MAIN_ATTRIBUTES, FORM_PATH,
                "The form has " + mains.size() + " main attributes (" + String.join(", ", mains) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "); a form carries one or none. Clear 'main' on all but one.")); //$NON-NLS-1$
        }
        if (mains.isEmpty() && single(formModel, FEATURE_EXT_INFO) != null)
        {
            findings.add(new Finding(SEVERITY_WARNING, CODE_ORPHAN_FORM_EXT_INFO, FORM_PATH,
                "The form root carries an ext-info but no main attribute, so it advertises events " //$NON-NLS-1$
                    + "no attribute backs. Flag an attribute as main, or clear the node.")); //$NON-NLS-1$
        }
    }

    /** Checks the form root's ext-info against the type of its main attribute when readable. */
    static void checkFormExtInfo(EObject formModel, List<Finding> findings)
    {
        FormElementWriter.ExtInfoRequirement requirement =
            FormPairingRules.extInfoRequirement(formModel);
        if (!requirement.readable())
        {
            // An unreadable requirement cannot prove whether an existing node is stale.
            return;
        }
        String mainType = FormRootExtInfo.mainAttributeCategory(formModel);
        EObject actual = FormItemExtInfo.extInfoInstance(formModel);
        if (requirement.classifier() == null)
        {
            if (mainType != null && actual != null)
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_STALE_EXT_INFO, FORM_PATH,
                    "The form root carries a '" + actual.eClass().getName() //$NON-NLS-1$
                        + "' but its main attribute's '" + mainType //$NON-NLS-1$
                        + "' type requires no root ext-info.")); //$NON-NLS-1$
            }
            return;
        }
        String expected = requirement.classifier();
        if (actual == null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_EXT_INFO, FORM_PATH,
                "The form root has no '" + expected + "', which its main attribute's '" //$NON-NLS-1$ //$NON-NLS-2$
                    + mainType + "' type requires.")); //$NON-NLS-1$
        }
        else if (!expected.equals(actual.eClass().getName()))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_STALE_EXT_INFO, FORM_PATH,
                "The form root carries a '" + actual.eClass().getName() //$NON-NLS-1$
                    + "' but its main attribute's '" + mainType + "' type calls for a '" //$NON-NLS-1$ //$NON-NLS-2$
                    + expected + "'.")); //$NON-NLS-1$
        }
    }

    /**
     * The root auto command bar must be there. Its {@code id} is deliberately NOT judged: the
     * platform wants the {@code -1} sentinel on it, because a {@code 0} id serializes without an
     * {@code <id>} element and EDT then flags the form itself (issue #189).
     */
    static void checkAutoCommandBar(EObject formModel, List<Finding> findings)
    {
        if (formModel.eClass().getEStructuralFeature(FEATURE_AUTO_COMMAND_BAR) == null)
        {
            return;
        }
        EObject bar = single(formModel, FEATURE_AUTO_COMMAND_BAR);
        if (bar == null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_AUTO_COMMAND_BAR, FORM_PATH,
                "The form has no root auto command bar; EDT cannot lay the form out without it.")); //$NON-NLS-1$
            return;
        }
        Object id = value(bar, FEATURE_ID);
        if (id instanceof Integer && ((Integer)id).intValue() != AUTO_COMMAND_BAR_ID_SENTINEL
            && ((Integer)id).intValue() <= 0)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_INVALID_AUTO_COMMAND_BAR_ID, FORM_PATH,
                "The root auto command bar has id " + id + "; it must be the -1 sentinel or a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "positive id. A 0 id serializes without an <id> element and EDT refuses the form.")); //$NON-NLS-1$
        }
    }
}
