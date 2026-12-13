/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;

/** Maps model features to canonical addresses and reads typed EMF content. */
final class DcsReadFeatures
{
    private DcsReadFeatures() {}

    static final String FEATURE_VARIANTS = "variants"; //$NON-NLS-1$
    static final String MODEL_FEATURE_VARIANTS = "settingsVariants"; //$NON-NLS-1$
    static final String FEATURE_ITEMS = "items"; //$NON-NLS-1$
    static final String FEATURE_QUERY = "query"; //$NON-NLS-1$
    static final String FEATURE_QUERY_TEXT = "queryText"; //$NON-NLS-1$
    private static final FeatureAlias[] FEATURE_ALIASES = {
        new FeatureAlias(DataCompositionSchema.class, FEATURE_VARIANTS, MODEL_FEATURE_VARIANTS)
    };

    static String stringFeature(EObject object, String name)
    {
        Object value = featureValue(object, name);
        return value == null ? "" : value.toString(); //$NON-NLS-1$
    }

    static Object featureValue(EObject object, String name)
    {
        if (object == null)
        {
            return null;
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(modelFeature(object, name));
        return feature == null ? null : object.eGet(feature);
    }

    static int size(EObject object, String name)
    {
        Object value = featureValue(object, name);
        return value instanceof List<?> ? ((List<?>)value).size() : 0;
    }

    static EObject asEObject(Object value)
    {
        return value instanceof EObject ? (EObject)value : null;
    }

    static DataCompositionSettings asSettings(Object value)
    {
        return value instanceof DataCompositionSettings ? (DataCompositionSettings)value : null;
    }

    static boolean isNestedDataSet(Object value)
    {
        return value instanceof EObject && DcsUnsupportedAuthoring.NESTED_DATA_SET_CLASS
            .equals(((EObject)value).eClass().getName());
    }

    static String canonicalFeature(EObject owner, String modelName)
    {
        return canonicalFeature(owner, null, modelName);
    }

    static String canonicalFeature(EObject owner,
        Class<? extends EObject> resolvedOwnerType, String modelName)
    {
        for (FeatureAlias alias : FEATURE_ALIASES)
        {
            if (alias.matches(owner, resolvedOwnerType) && alias.modelName.equals(modelName))
            {
                return alias.canonicalName;
            }
        }
        return modelName;
    }

    static String modelFeature(EObject owner, String canonicalName)
    {
        for (FeatureAlias alias : FEATURE_ALIASES)
        {
            if (alias.ownerType.isInstance(owner) && alias.canonicalName.equals(canonicalName))
            {
                return alias.modelName;
            }
        }
        return canonicalName;
    }

    static String child(String address, String decodedSegment)
    {
        DcsAddress.ParseResult parsed = DcsAddress.parse(address);
        if (!parsed.isSuccess())
        {
            return address;
        }
        List<String> segments = new ArrayList<>(parsed.address().segments());
        segments.add(decodedSegment);
        return DcsAddress.render(parsed.address().rootFqn(), segments);
    }

    static String parentAddress(String address)
    {
        DcsAddress.ParseResult parsed = DcsAddress.parse(address);
        if (!parsed.isSuccess() || parsed.address().segments().isEmpty())
        {
            return address;
        }
        List<String> segments = new ArrayList<>(parsed.address().segments());
        segments.remove(segments.size() - 1);
        return DcsAddress.render(parsed.address().rootFqn(), segments);
    }

    private static final class FeatureAlias
    {
        final Class<? extends EObject> ownerType;
        final String canonicalName;
        final String modelName;

        FeatureAlias(Class<? extends EObject> ownerType, String canonicalName, String modelName)
        {
            this.ownerType = ownerType;
            this.canonicalName = canonicalName;
            this.modelName = modelName;
        }

        boolean matches(EObject owner, Class<? extends EObject> resolvedOwnerType)
        {
            return owner != null ? ownerType.isInstance(owner)
                : resolvedOwnerType != null && ownerType.isAssignableFrom(resolvedOwnerType);
        }
    }
}
