/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.FontDef;

/** Formats absolute fonts and the explicit overrides of a font reference. */
final class AppearanceFontText
{
    private AppearanceFontText()
    {
    }

    static String renderFontDefinition(Object value)
    {
        FontDef def = (FontDef)value;
        String members = StyleValueBuilder.renderFont(def);
        String scale = def.getScale() != 100 ? "scale=" + def.getScale() : null; //$NON-NLS-1$
        if (members == null)
        {
            return scale == null ? "Absolute font" : scale; //$NON-NLS-1$
        }
        return scale == null ? members : members + ", " + scale; //$NON-NLS-1$
    }

    static String renderSetOverrides(EObject font)
    {
        StringBuilder sb = new StringBuilder();
        for (String name : StyleValueBuilder.FONT_MEMBERS)
        {
            EStructuralFeature feature = font.eClass().getEStructuralFeature(name);
            if (feature == null || !font.eIsSet(feature))
            {
                continue;
            }
            Object v = font.eGet(feature);
            String part;
            if ("faceName".equals(name)) //$NON-NLS-1$
            {
                part = "face='" + v + "'"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            else if (v instanceof Boolean)
            {
                part = Boolean.TRUE.equals(v) ? name : name + "=false"; //$NON-NLS-1$
            }
            else if (v instanceof Float)
            {
                part = name + "=" + StyleValueBuilder.formatHeight((Float)v); //$NON-NLS-1$
            }
            else
            {
                part = name + "=" + v; //$NON-NLS-1$
            }
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(part);
        }
        return sb.toString();
    }
}
