/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Snap;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

final class AdoptedStateSnapshots
{
    private AdoptedStateSnapshots() { }

    // ================================ values ================================

    /** How the rows show a property that is content of its own file: it is never read. */
    static final String CONTENT_TEXT = "(content in a file of its own)"; //$NON-NLS-1$

    /**
     * One property of an object as {@link Snap}; only a single-valued attribute or reference compares.
     * Content of its own file ({@link AdoptedStateFeatures#isContent}) is named, not read: {@code eGet} would load the module,
     * the form or the rights the feature stands for.
     */
    static Snap snapshot(EObject object, EStructuralFeature feature)
    {
        if (AdoptedStateFeatures.isContent(feature))
        {
            return new Snap(null, CONTENT_TEXT, false);
        }
        if (feature.isMany())
        {
            return manySnapshot(object, feature);
        }
        Object value = object.eGet(feature);
        if (feature instanceof EAttribute)
        {
            String text = value == null ? "-" //$NON-NLS-1$
                : EcoreUtil.convertToString(((EAttribute)feature).getEAttributeType(), value);
            return new Snap(value, text, true);
        }
        if (value == null)
        {
            return new Snap(null, "-", true); //$NON-NLS-1$
        }
        if (value instanceof MdObject && !((MdObject)value).eIsProxy())
        {
            String name = ((MdObject)value).getName();
            return new Snap(null, name == null ? "-" : name, name != null); //$NON-NLS-1$
        }
        return new Snap(null, "(unresolved)", false); //$NON-NLS-1$
    }

    /**
     * Whether the extension's value is the base's - the one comparison behind a Checked step and a Checked
     * row: a reference by the name(s) it shows (the two sides are objects of different models), anything
     * else by value.
     */
    static boolean sameAsBase(EStructuralFeature feature, Snap own, Snap base)
    {
        return feature instanceof EReference ? Objects.equals(own.text(), base.text())
            : Objects.equals(own.value(), base.value());
    }

    /** A many-valued property: attributes compare as lists, references as lists of names; shown joined. */
    private static Snap manySnapshot(EObject object, EStructuralFeature feature)
    {
        List<?> values = (List<?>)object.eGet(feature);
        List<Object> items = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Object item : values)
        {
            if (feature instanceof EAttribute)
            {
                items.add(item);
                texts.add(EcoreUtil.convertToString(((EAttribute)feature).getEAttributeType(), item));
            }
            else
            {
                String name = item instanceof MdObject && !((MdObject)item).eIsProxy() ? ((MdObject)item).getName()
                    : null;
                if (name == null)
                {
                    return new Snap(null, "(unresolved)", false); //$NON-NLS-1$
                }
                items.add(name);
                texts.add(name);
            }
        }
        return new Snap(items, texts.isEmpty() ? "-" : String.join(", ", texts), true); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The base side of a property. {@code extendedConfigurationObject} is the one property whose base value
     * is not the same feature of the base object (it is null there): an adopted object links to its base
     * object by the base object's UUID.
     */
    static Snap baseSnapshot(EObject source, EStructuralFeature feature)
    {
        if (EXTENDED_OBJECT.equals(feature.getName()) && source instanceof MdObject)
        {
            java.util.UUID uuid = ((MdObject)source).getUuid();
            return new Snap(uuid, uuid == null ? "-" : uuid.toString(), true); //$NON-NLS-1$
        }
        return snapshot(source, feature);
    }

    private static final String EXTENDED_OBJECT = "extendedConfigurationObject"; //$NON-NLS-1$

    static Map<String, Snap> snapshots(EObject source, List<EStructuralFeature> features)
    {
        Map<String, Snap> snaps = new LinkedHashMap<>();
        for (EStructuralFeature feature : features)
        {
            EStructuralFeature own = source.eClass().getEStructuralFeature(feature.getName());
            if (own != null)
            {
                snaps.put(feature.getName(), baseSnapshot(source, own));
            }
        }
        return snaps;
    }

    /**
     * Reads the base object of an adopted object. A root whose base EDT's adopter does not find is looked up
     * as the base project's configuration.
     */
    static <T> BaseValue<T> readBase(IProject project, MdObject adopted, Function<EObject, T> snapshot)
    {
        BaseValue<T> read = AdoptedBaseReads.readBaseValue(project, adopted, snapshot);
        if (read.status() == BaseRead.Status.NOT_FOUND && adopted instanceof Configuration)
        {
            return readBaseRoot(project, snapshot);
        }
        return read;
    }

    private static <T> BaseValue<T> readBaseRoot(IProject project, Function<EObject, T> snapshot)
    {
        IProject base = ExtensionOriginUtils.resolveBaseProject(project);
        BmModelResolver.Resolution model = base == null ? null : BmModelResolver.resolve(base);
        IConfigurationProvider provider = EdtAccess.projects().getConfigurationProvider();
        if (model == null || !model.isAvailable())
        {
            return new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null);
        }
        if (provider == null)
        {
            return new BaseValue<>(BaseRead.Status.UNAVAILABLE, "EDT's configuration provider is unavailable", null);
        }
        try
        {
            return BmTransactions.read(model.getModel(), "Read the base configuration root", (tx, monitor) -> //$NON-NLS-1$
            {
                EObject root = provider.getConfiguration(base);
                if (root instanceof IBmObject)
                {
                    root = (EObject)tx.getObjectById(((IBmObject)root).bmGetId());
                }
                return root == null ? new BaseValue<T>(BaseRead.Status.NOT_FOUND, null, null)
                    : new BaseValue<T>(BaseRead.Status.FOUND, null, snapshot.apply(root));
            });
        }
        catch (RuntimeException e)
        {
            Log.error("Error reading the base configuration root", e); //$NON-NLS-1$
            return new BaseValue<>(BaseRead.Status.UNAVAILABLE, AdoptedBaseReads.describe(e), null);
        }
    }
}
