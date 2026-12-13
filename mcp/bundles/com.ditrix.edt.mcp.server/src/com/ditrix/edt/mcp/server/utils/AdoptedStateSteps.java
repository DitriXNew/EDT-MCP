/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Snap;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Step;
import com.ditrix.edt.mcp.server.utils.AdoptedStateRules.Prepared;

import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

final class AdoptedStateSteps
{
    private AdoptedStateSteps() { }

    static final String REFUSED = "\u0000refused:"; //$NON-NLS-1$

    /**
     * Decides one request from what the object and the base hold right now. It is the only place a step is
     * decided: by {@link AdoptedStatePlanner#plan} in the read preparation and again by {@link AdoptedStatePlanner#confirm} in the write transaction.
     */
    static Step step(MdObject target, String fqn, Prepared one, Map<String, Snap> base)
    {
        String name = one.feature().getName();
        MdPropertyState to = one.request().state();
        MdPropertyState from = one.from();
        Snap own = AdoptedStateSnapshots.snapshot(target, one.feature());
        if (to == from && to != MdPropertyState.CHECKED)
        {
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " already has the state " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + to.getName() + ", left as it is.", false); //$NON-NLS-1$
        }
        switch (to)
        {
        case NONE:
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now None: the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + noneEffect(target, one.feature()) + "; EDT's writer drops the stored value (" + own.text() //$NON-NLS-1$
                + ") from the .mdo together with the state.", true); //$NON-NLS-1$
        case CHECKED:
            return checked(one, fqn, own, base.get(name));
        case EXTENDED:
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now Extended: the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension keeps a value of its own, currently " + own.text() + ".", true); //$NON-NLS-1$ //$NON-NLS-2$
        default:
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now Notify: EDT " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "notifies when the base configuration's value changes; the extension's value stays " //$NON-NLS-1$
                + own.text() + ".", true); //$NON-NLS-1$
        }
    }


    private static Step checked(Prepared one, String fqn, Snap own, Snap baseSnap)
    {
        String name = one.feature().getName();
        if (baseSnap == null)
        {
            return refusedStep(one, name, "the base configuration has no such property to check against. " //$NON-NLS-1$
                + "Nothing was changed."); //$NON-NLS-1$
        }
        if (!baseSnap.comparable() || !own.comparable())
        {
            return refusedStep(one, name, "its value cannot be compared with the base configuration's. " //$NON-NLS-1$
                + "Nothing was changed."); //$NON-NLS-1$
        }
        boolean same = AdoptedStateSnapshots.sameAsBase(one.feature(), own, baseSnap);
        if (one.feature() instanceof EReference)
        {
            return checkedReference(one, fqn, own, baseSnap, same);
        }
        MdPropertyState to = one.request().state();
        MdPropertyState from = one.from();
        if (to == from)
        {
            // already Checked: only a value that drifted from the base is repaired, by copying the base's
            return new Step(name, from, to, !same, baseSnap.value(), "'" + name + "' of " + fqn //$NON-NLS-1$ //$NON-NLS-2$
                + (same ? " already has the state Checked and its value (" + own.text() //$NON-NLS-1$
                    + ") is the base configuration's, left as it is." //$NON-NLS-1$
                    : " already had the state Checked but its value " + own.text() + " differed from the base " //$NON-NLS-1$ //$NON-NLS-2$
                        + "configuration's; the base value " + baseSnap.text() + " was copied into the " //$NON-NLS-1$ //$NON-NLS-2$
                        + "extension, so the control matches."), !same, baseSnap.text()); //$NON-NLS-1$
        }
        return new Step(name, from, to, !same, baseSnap.value(), "'" + name + "' of " + fqn //$NON-NLS-1$ //$NON-NLS-2$
            + " is now Checked" + (same ? "; its value (" + own.text() + ") already is the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "configuration's." //$NON-NLS-1$
                : "; the base configuration's value " + baseSnap.text() + " was copied into the extension " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(it held " + own.text() + "), so the control matches."), true, baseSnap.text()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Step checkedReference(Prepared one, String fqn, Snap own, Snap baseSnap, boolean same)
    {
        String name = one.feature().getName();
        MdPropertyState to = one.request().state();
        MdPropertyState from = one.from();
        if (!same)
        {
            return refusedStep(one, name, "it refers to " + own.text() + ", the base configuration's " //$NON-NLS-1$ //$NON-NLS-2$
                + "refers to " + baseSnap.text() + ", and a reference of another project's model " //$NON-NLS-1$ //$NON-NLS-2$
                + "cannot be copied. Make the extension's value the base's first, or check it in " //$NON-NLS-1$
                + "EDT. Nothing was changed."); //$NON-NLS-1$
        }
        if (to == from)
        {
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " already has the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "state Checked and its value (" + own.text() + ") is the base configuration's, left as " //$NON-NLS-1$ //$NON-NLS-2$
                + "it is.", false, baseSnap.text()); //$NON-NLS-1$
        }
        return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now Checked; its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "value (" + own.text() + ") already is the base configuration's.", true, baseSnap.text()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** What a property that is None means: the compatibility mode of an extension root is its own setting. */
    private static String noneEffect(MdObject target, EStructuralFeature feature)
    {
        if (target instanceof Configuration && feature.getName().equals("compatibilityMode")) //$NON-NLS-1$
        {
            EStructuralFeature own = target.eClass().getEStructuralFeature("configurationExtensionCompatibilityMode"); //$NON-NLS-1$
            if (own != null)
            {
                return "extension no longer controls it, and the extension's own " //$NON-NLS-1$
                    + "configurationExtensionCompatibilityMode (" + AdoptedStateSnapshots.snapshot(target, own).text() + ") applies"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return "extension no longer controls it and follows the base configuration"; //$NON-NLS-1$
    }

    private static Step refusedStep(Prepared one, String name, String why)
    {
        return new Step(name, one.from(), one.request().state(), false, null,
            REFUSED + "Property states were not changed: '" + name + "' " + why, false); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
