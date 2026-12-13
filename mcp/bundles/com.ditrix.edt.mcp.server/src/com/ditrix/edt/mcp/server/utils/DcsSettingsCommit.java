/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;

/** Copies planned model features while preserving the target identity and unset state. */
public final class DcsSettingsCommit
{
    private DcsSettingsCommit() {}

    /**
     * Copies a fully validated detached plan into an existing settings object while preserving the
     * target's BM identity. Preserving that identity is essential for dynamic-list settings that
     * already own the external {@code ListSettings.dcss} top-object FQN.
     */
    public static void commitSettings(DataCompositionSettings target,
        DataCompositionSettings planned)
    {
        commitModel(target, planned);
    }

    /** Copies a validated form-appearance plan while preserving its external BM top-object identity. */
    public static void commitConditionalAppearance(DataCompositionConditionalAppearance target,
        DataCompositionConditionalAppearance planned)
    {
        commitModel(target, planned);
    }

    static void commitModel(EObject target, EObject planned)
    {
        if (target == null || planned == null || target == planned)
        {
            return;
        }
        EObject copy = EcoreUtil.copy(planned);
        for (EStructuralFeature targetFeature : target.eClass().getEAllStructuralFeatures())
        {
            if (!targetFeature.isChangeable() || targetFeature.isDerived())
            {
                continue;
            }
            EStructuralFeature sourceFeature = copy.eClass()
                .getEStructuralFeature(targetFeature.getName());
            if (sourceFeature == null)
            {
                continue;
            }
            commitFeature(target, targetFeature, copy, sourceFeature);
        }
    }

    @SuppressWarnings("unchecked")
    private static void commitFeature(EObject target, EStructuralFeature targetFeature,
        EObject copy, EStructuralFeature sourceFeature)
    {
        Object value = copy.eGet(sourceFeature);
        if (!copy.eIsSet(sourceFeature))
        {
            // BM remembers an explicit eSet(default) even where detached EMF reports the
            // feature as unset. Apart from creating a noisy storage-level hash difference,
            // that is not an authoritative copy of the plan's set/unset state. eUnset is
            // valid for every structural feature, not only features declared unsettable.
            target.eUnset(targetFeature);
        }
        else if (targetFeature.isMany())
        {
            EList<Object> targetValues = (EList<Object>)target.eGet(targetFeature);
            targetValues.clear();
            targetValues.addAll(new ArrayList<>((Collection<Object>)value));
        }
        else
        {
            target.eSet(targetFeature, value);
        }
    }

    static <T extends org.eclipse.emf.ecore.EObject> T copy(T value)
    {
        return value == null ? null : EcoreUtil.copy(value);
    }
}
