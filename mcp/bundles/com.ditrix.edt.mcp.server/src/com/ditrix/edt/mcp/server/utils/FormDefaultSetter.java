/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Method;

import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/** Resolves the owner's compatible default-form setter. */
final class FormDefaultSetter
{
    private FormDefaultSetter()
    {
    }

    /**
     * The setter names tried, IN ORDER, to assign the owner's default object form. Most owners
     * (Catalog, Document, ChartOf*, ExchangePlan, BusinessProcess, Task) expose
     * {@code setDefaultObjectForm(...)}; DataProcessor (and Report) instead expose
     * {@code setDefaultForm(...)} - issue #262. Package-visible so the headless unit test can assert
     * against the REAL production order rather than duplicating the literal names.
     */
    static final String[] DEFAULT_FORM_SETTER_NAMES = {"setDefaultObjectForm", "setDefaultForm"}; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Sets the owner's default object form via the first compatible setter found among
     * {@link #DEFAULT_FORM_SETTER_NAMES} (tried in order). Uses reflection because the setter is
     * declared per owner type without a common interface; a missing setter (neither name has a
     * single-parameter overload accepting the created form) is reported clearly, naming every setter
     * name that was tried, rather than failing silently or naming only one.
     */
    static void setDefaultObjectForm(MdObject owner, BasicForm mdForm)
    {
        Method method = findCompatibleSetter(owner.getClass(), mdForm, DEFAULT_FORM_SETTER_NAMES);
        if (method == null)
        {
            throw new IllegalArgumentException("Owner type '" + owner.eClass().getName() //$NON-NLS-1$
                + "' has no compatible " + describeSetterNames(DEFAULT_FORM_SETTER_NAMES) //$NON-NLS-1$
                + " method; create the form without setAsDefault and assign it manually."); //$NON-NLS-1$
        }
        try
        {
            method.invoke(owner, mdForm);
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException("Failed to set default object form", e); //$NON-NLS-1$
        }
    }

    /**
     * Finds, among {@code target}'s public methods, the first single-parameter setter named one of
     * {@code setterNames} (tried IN ORDER) whose parameter type accepts {@code argInstance} (the same
     * {@code Class.isInstance} compatibility check the original single-name lookup used). Package-visible
     * for the headless unit test - a small fake class exposing just the setter(s), no real
     * MdObject/BasicForm implementation needed.
     *
     * @param target the class to search (the owner's runtime class)
     * @param argInstance the value the found setter will be invoked with (its instance, not merely its
     *     class, so a {@code null} argument can never spuriously match)
     * @param setterNames the setter names to try, in priority order
     * @return the first matching method, or {@code null} when none of {@code setterNames} has a
     *     compatible single-parameter overload
     */
    static Method findCompatibleSetter(Class<?> target, Object argInstance, String... setterNames)
    {
        for (String setterName : setterNames)
        {
            for (Method method : target.getMethods())
            {
                if (!setterName.equals(method.getName()))
                {
                    continue;
                }
                Class<?>[] paramTypes = method.getParameterTypes();
                if (paramTypes.length == 1 && paramTypes[0].isInstance(argInstance))
                {
                    return method;
                }
            }
        }
        return null;
    }

    /**
     * Builds the "every setter name tried" fragment of the missing-setter error, e.g.
     * {@code "setDefaultObjectForm(...) / setDefaultForm(...)"}. Package-visible for the headless unit
     * test.
     *
     * @param setterNames the setter names that were tried, in order
     * @return the joined, human-readable fragment
     */
    static String describeSetterNames(String... setterNames)
    {
        String[] labels = new String[setterNames.length];
        for (int i = 0; i < setterNames.length; i++)
        {
            labels[i] = setterNames[i] + "(...)"; //$NON-NLS-1$
        }
        return String.join(" / ", labels); //$NON-NLS-1$
    }
}
