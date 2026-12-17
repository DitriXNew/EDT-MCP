/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsNodeTypes.TYPE_DYNAMIC_LIST;
import static com.ditrix.edt.mcp.server.utils.DcsNodeTypes.TYPE_SCHEMA;
import static com.ditrix.edt.mcp.server.utils.DcsReadCollections.CollectionRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.asEObject;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.canonicalFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.featureValue;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadSelectors.selector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Enumerates settings items and typed children using canonical EMF addresses. */
final class DcsSettingsCollections
{
    private DcsSettingsCollections() {}

    static CollectionRef settingsCollection(String rootFqn, TargetKind kind, EObject root,
        String type)
    {
        String settingsFeature = kind == TargetKind.DYNAMIC_LIST ? "listSettings" : "defaultSettings"; //$NON-NLS-1$ //$NON-NLS-2$
        EObject settings = asEObject(featureValue(root, settingsFeature));
        String settingsAddress = child(rootFqn, settingsFeature);
        if (DcsReadNode.isStructureKind(type))
        {
            String className;
            if ("grouping".equals(type)) //$NON-NLS-1$
            {
                className = "DataCompositionGroup"; //$NON-NLS-1$
            }
            else if ("table".equals(type)) //$NON-NLS-1$
            {
                className = "DataCompositionTable"; //$NON-NLS-1$
            }
            else
            {
                className = "DataCompositionChart"; //$NON-NLS-1$
            }
            List<NodeRef> matches = new ArrayList<>();
            collectByClass(settings, settingsAddress, className, matches);
            return CollectionRef.success(child(settingsAddress, FEATURE_ITEMS), matches);
        }
        String feature = settingsFeatureForType(type);
        if (feature == null)
        {
            return unsupportedCollection(rootFqn, type, kind);
        }
        if ("additionalProperties".equals(feature)) //$NON-NLS-1$
        {
            EObject value = asEObject(featureValue(settings, feature));
            List<NodeRef> one = value == null ? Collections.<NodeRef> emptyList()
                : Collections.singletonList(new NodeRef(value, child(settingsAddress, feature),
                feature, settings, Collections.<NodeRef> emptyList()));
            return CollectionRef.success(child(settingsAddress, feature), one);
        }
        if (settings == null)
        {
            return CollectionRef.success(child(child(settingsAddress, feature), FEATURE_ITEMS),
                Collections.<NodeRef> emptyList());
        }
        EObject holder = asEObject(featureValue(settings, feature));
        String holderAddress = child(settingsAddress, feature);
        return CollectionRef.success(child(holderAddress, FEATURE_ITEMS),
            directItemsAt(holderAddress, holder, FEATURE_ITEMS));
    }

    private static String settingsFeatureForType(String type)
    {
        switch (type)
        {
            case "selection": //$NON-NLS-1$
                return "selection"; //$NON-NLS-1$
            case "filter": //$NON-NLS-1$
                return "filter"; //$NON-NLS-1$
            case "dataParameter": //$NON-NLS-1$
                return "dataParameters"; //$NON-NLS-1$
            case "order": //$NON-NLS-1$
                return "order"; //$NON-NLS-1$
            case "conditionalAppearance": //$NON-NLS-1$
                return "conditionalAppearance"; //$NON-NLS-1$
            case "userField": //$NON-NLS-1$
                return "userFields"; //$NON-NLS-1$
            case "outputParameter": //$NON-NLS-1$
                return "outputParameters"; //$NON-NLS-1$
            case "userSettings": //$NON-NLS-1$
                return "additionalProperties"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    static CollectionRef directCollection(String rootFqn, EObject owner, String featureName)
    {
        String canonical = canonicalFeature(owner, featureName);
        String address = child(rootFqn, canonical);
        return CollectionRef.success(address, directItemsAt(rootFqn, owner, featureName));
    }

    static CollectionRef directCollection(String rootFqn, EObject owner,
        Class<? extends EObject> resolvedOwnerType, String featureName)
    {
        String canonical = canonicalFeature(owner, resolvedOwnerType, featureName);
        String address = child(rootFqn, canonical);
        return CollectionRef.success(address, directItemsAt(rootFqn, owner, featureName));
    }

    static List<NodeRef> directItems(String rootFqn, EObject owner, String featureName)
    {
        return directItemsAt(rootFqn, owner, featureName);
    }

    private static List<NodeRef> directItemsAt(String ownerAddress, EObject owner, String featureName)
    {
        if (owner == null)
        {
            return Collections.emptyList();
        }
        Object value = DcsReadSelectors.fieldChildren(owner, featureName);
        if (value == null) value = featureValue(owner, featureName);
        if (!(value instanceof List<?>))
        {
            return Collections.emptyList();
        }
        List<NodeRef> result = new ArrayList<>();
        List<?> list = (List<?>)value;
        String canonical = canonicalFeature(owner, featureName);
        String collectionAddress = child(ownerAddress, canonical);
        for (int i = 0; i < list.size(); i++)
        {
            Object item = list.get(i);
            if (item instanceof EObject)
            {
                String selector = selector(canonical, owner, (EObject)item, i);
                result.add(new NodeRef(item, child(collectionAddress, selector), canonical,
                    owner, Collections.<NodeRef> emptyList()));
            }
        }
        return result;
    }

    static CollectionRef unsupportedCollection(String rootFqn, String type, TargetKind kind)
    {
        String rootType;
        if (kind == TargetKind.DYNAMIC_LIST)
        {
            rootType = TYPE_DYNAMIC_LIST;
        }
        else if (kind == TargetKind.FORM)
        {
            rootType = "form conditional-appearance"; //$NON-NLS-1$
        }
        else
        {
            rootType = TYPE_SCHEMA;
        }
        return CollectionRef.failure("Type '" + type + "' is not a collection on " + rootType //$NON-NLS-1$ //$NON-NLS-2$
            + " root '" + rootFqn + "'. Use a compatible type or pass an fqn pointer to a specific node; " //$NON-NLS-1$ //$NON-NLS-2$
            + "call get_tool_guide('dcs') for the address/type map."); //$NON-NLS-1$
    }

    private static void collectByClass(EObject object, String address, String className,
        List<NodeRef> result)
    {
        if (object == null)
        {
            return;
        }
        if (className.equals(object.eClass().getName()))
        {
            result.add(new NodeRef(object, address, FEATURE_ITEMS, null,
                Collections.<NodeRef> emptyList()));
        }
        for (EReference reference : object.eClass().getEAllContainments())
        {
            Object value = object.eGet(reference);
            String feature = canonicalFeature(object, reference.getName());
            String featureAddress = child(address, feature);
            if (reference.isMany() && value instanceof List<?> children)
            {
                collectChildrenByClass(object, feature, featureAddress, children, className, result);
            }
            else if (value instanceof EObject)
            {
                collectByClass((EObject)value, featureAddress, className, result);
            }
        }
    }

    private static void collectChildrenByClass(EObject object, String feature, String featureAddress,
        List<?> children, String className, List<NodeRef> result)
    {
        for (int i = 0; i < children.size(); i++)
        {
            Object child = children.get(i);
            if (child instanceof EObject)
            {
                collectByClass((EObject)child,
                    child(featureAddress, selector(feature, object, (EObject)child, i)),
                    className, result);
            }
        }
    }
}
