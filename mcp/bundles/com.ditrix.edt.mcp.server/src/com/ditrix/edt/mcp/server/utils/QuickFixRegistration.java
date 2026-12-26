// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.function.Function;

import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com.e1c.g5.v8.dt.check.qfix.IFix;
import com.e1c.g5.v8.dt.check.qfix.IFixContext;

/** Check-level availability. EDT still selects applicable variants per marker. */
public enum QuickFixRegistration
{
    NONE(""), INTERACTIVE("interactive"), AUTOMATED("yes");

    private final String cell;

    QuickFixRegistration(String cell)
    {
        this.cell = cell;
    }

    public String cell()
    {
        return cell;
    }

    public QuickFixRegistration combine(QuickFixRegistration other)
    {
        return ordinal() >= other.ordinal() ? this : other;
    }

    static QuickFixRegistration of(Collection<IFix<? extends IFixContext>> fixes)
    {
        return classify(fixes, QuickFixRegistration::bundleName);
    }

    static <T> QuickFixRegistration classify(Collection<T> fixes, Function<T, String> bundle)
    {
        for (T fix : fixes)
        {
            if (!isUi(bundle.apply(fix))) return AUTOMATED;
        }
        return fixes.isEmpty() ? NONE : INTERACTIVE;
    }

    /** EDT's UI bundles supply actions such as opening the documentation comment view. */
    public static String interactiveBundle(Object variant)
    {
        String name = bundleName(variant);
        return isUi(name) ? name : null;
    }

    private static String bundleName(Object implementation)
    {
        Bundle bundle = FrameworkUtil.getBundle(implementation.getClass());
        return bundle != null ? bundle.getSymbolicName() : null;
    }

    private static boolean isUi(String name)
    {
        return name != null && (name.endsWith(".ui") || name.contains(".ui."));
    }
}
