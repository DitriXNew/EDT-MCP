/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;

import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;

final class XdtoPropertyConstraints
{
    private XdtoPropertyConstraints() { }

    /**
     * Validates the EFFECTIVE {@code lowerBound}/{@code upperBound} once this call's new values (if any)
     * are layered over the property's current ones: {@code lowerBound >= 0} (whenever it is known - just
     * set now, or already set before); {@code upperBound}, whenever known, must be {@code -1} (unbounded)
     * or {@code >= 0} (a bare negative OTHER than {@code -1}, e.g. {@code -2}, is never valid XDTO - codex
     * review residual #4a); {@code upperBound >= lowerBound} is additionally checked when BOTH bounds are
     * actually known (just set or already set - so a call that touches only ONE bound and leaves the
     * other genuinely never-set is not rejected against an invented default); and a PACKAGE-GLOBAL
     * property (its direct container is the Package itself, not an ObjectType) cannot carry occurrence
     * bounds at all - XDTO only gives cardinality meaning to a property nested in an ObjectType. Returns a
     * ready JSON error, or {@code null} when the effective state is valid.
     */
    static String validateEffectiveBounds(Property property, Package pkg, Integer newLower,
        Integer newUpper)
    {
        if (newLower == null && newUpper == null)
        {
            return null;
        }
        boolean isPackageGlobal = property.eContainer() == pkg;
        if (isPackageGlobal)
        {
            return ToolResult.error("A package-global property cannot carry occurrence bounds " //$NON-NLS-1$
                + "('lowerBound'/'upperBound'); those apply only to a property nested in an ObjectType.") //$NON-NLS-1$
                    .toJson();
        }
        // A side neither set in this call nor already set still has an EFFECTIVE value: the model
        // DEFAULT the platform serializes/reads. Comparing against it (read from the EMF feature,
        // not hardcoded) rejects a one-sided range the platform would refuse, e.g. lowerBound=2
        // with the other side at its default.
        Integer effectiveLower;
        if (newLower != null)
        {
            effectiveLower = newLower;
        }
        else
        {
            effectiveLower = property.isSetLowerBound() ? Integer.valueOf(property.getLowerBound())
                : boundDefault(property, "lowerBound"); //$NON-NLS-1$
        }
        Integer effectiveUpper;
        if (newUpper != null)
        {
            effectiveUpper = newUpper;
        }
        else
        {
            effectiveUpper = property.isSetUpperBound() ? Integer.valueOf(property.getUpperBound())
                : boundDefault(property, "upperBound"); //$NON-NLS-1$
        }
        return validateRange(effectiveLower, effectiveUpper);
    }

    private static String validateRange(Integer effectiveLower, Integer effectiveUpper)
    {
        if (effectiveLower != null && effectiveLower.intValue() < 0)
        {
            return ToolResult.error("Property 'lowerBound' must be >= 0.").toJson(); //$NON-NLS-1$
        }
        if (effectiveUpper != null && effectiveUpper.intValue() < -1)
        {
            return ToolResult.error("Property 'upperBound' must be -1 (unbounded) or >= 0.").toJson(); //$NON-NLS-1$
        }
        if (effectiveLower != null && effectiveUpper != null && effectiveUpper.intValue() != -1
            && effectiveUpper.intValue() < effectiveLower.intValue())
        {
            return ToolResult.error("Property 'upperBound' must be -1 (unbounded) or >= 'lowerBound' (" //$NON-NLS-1$
                + effectiveLower + ").").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** The EMF DEFAULT of an occurrence-bound feature ({@code null} when the model declares none). */
    private static Integer boundDefault(Property property, String featureName)
    {
        Object def = property.eClass().getEStructuralFeature(featureName).getDefaultValue();
        return def instanceof Integer ? (Integer)def : null;
    }

    /**
     * Validates the EFFECTIVE {@code fixed}/{@code default} once this call's new values (if any) are
     * layered over the property's current ones: a default is REQUIRED only when {@code fixed=true} is
     * being NEWLY set BY THIS CALL and no default is set now nor supplied in this call (codex review
     * residual #4b) - a call that leaves an ALREADY-{@code fixed} property's {@code fixed} flag untouched
     * (e.g. editing an unrelated bound) never re-fires this check. "Set" is {@code getDefault() != null} -
     * an EMPTY STRING default (a legitimate value; {@link Property} has no {@code isSetDefault()}/unset
     * pair, so {@code null} is the only "absent" signal) counts as present, not absent. Returns a ready
     * JSON error, or {@code null} when the effective state is valid.
     */
    static String validateEffectiveFixed(Property property, Map<String, JsonElement> values,
        Boolean newFixed, String newDefault)
    {
        boolean fixedNewlySetTrue = newFixed != null && newFixed.booleanValue();
        if (!fixedNewlySetTrue)
        {
            return null;
        }
        String effectiveDefault = values.containsKey("default") ? newDefault : property.getDefault(); //$NON-NLS-1$
        if (effectiveDefault == null)
        {
            return ToolResult.error("Property 'fixed'=true requires a 'default' value (either in this " //$NON-NLS-1$
                + "call or already set).").toJson(); //$NON-NLS-1$
        }
        return null;
    }
}
