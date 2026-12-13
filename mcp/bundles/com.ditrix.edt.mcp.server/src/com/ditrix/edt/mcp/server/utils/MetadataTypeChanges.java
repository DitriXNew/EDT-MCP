// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.Kind;

/** Type changes that must run before dependent properties and require consent. */
public final class MetadataTypeChanges
{
    private MetadataTypeChanges() { }

    /**
     * A {@code TYPE_DESCRIPTION} change: a scalar set of a freshly-built (detached) type description,
     * flagged {@link PreparedChange#typeChange} so the caller can route it through the destructive-consent gate
     * (retyping data is the destructive case a plain property edit is not).
     */
    public static PreparedChange typeDescription(EStructuralFeature feature, Object typeDescription)
    {
        if (HostKind.current() == HostKind.HEADLESS && typeDescription instanceof TypeDescription value)
            typeDescription = MetadataTypeSnapshot.snapshotTypeDescription(value);
        return new PreparedChange(feature, Kind.SCALAR, typeDescription, null, null, null, null, true);
    }

    /**
     * An adopted defined type's {@code type}, written to its type extension as the router planned it
     * (issue #709). Still a type change: the batch applies its last one, and the consent gate asks.
     */
    public static PreparedChange typeExtension(EStructuralFeature feature, AdoptedPropertyRouter.TypePlan plan)
    {
        return new PreparedChange(feature, Kind.TYPE_EXTENSION, plan, null, null, null, null, true);
    }

    /**
     * An adopted event subscription's {@code source}, extended as the router planned it (issue #710).
     * Still a type change: the batch applies its last one, and the consent gate asks.
     */
    public static PreparedChange extendedSource(EStructuralFeature feature, AdoptedPropertyRouter.SourcePlan plan)
    {
        return new PreparedChange(feature, Kind.EXTENDED_SOURCE, plan, null, null, null, null, true);
    }

    /**
     * Whether this change is a write the adopted-object routing planned (a type extension, an extended
     * source), which checks the object again itself; every other change is written as prepared.
     */
    public static boolean isRoutedWrite(PreparedChange change)
    {
        return change.kind == Kind.TYPE_EXTENSION || change.kind == Kind.EXTENDED_SOURCE;
    }

    /**
     * What a routed write of an adopted object did (issues #709 / #710), once it ran; {@code null} for
     * any other change or before the write.
     */
    public static String routedNote(PreparedChange change)
    {
        AdoptedPropertyRouter.Outcome outcome = null;
        if (change.kind == Kind.TYPE_EXTENSION)
        {
            outcome = ((AdoptedPropertyRouter.TypePlan)change.scalarValue).outcome();
        }
        else if (change.kind == Kind.EXTENDED_SOURCE)
        {
            outcome = ((AdoptedPropertyRouter.SourcePlan)change.scalarValue).outcome();
        }
        return outcome == null ? null : outcome.note();
    }

    /** The consent preview's warning of a routed write (issues #709 / #710), else {@code null}. */
    public static String routedConsentWarning(PreparedChange change)
    {
        if (change.kind == Kind.TYPE_EXTENSION)
        {
            return ((AdoptedPropertyRouter.TypePlan)change.scalarValue).consentWarning();
        }
        return change.kind == Kind.EXTENDED_SOURCE ? ((AdoptedPropertyRouter.SourcePlan)change.scalarValue).consentWarning()
            : null;
    }
}
