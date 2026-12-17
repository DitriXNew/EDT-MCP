/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.canonicalFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.parentAddress;
import static com.ditrix.edt.mcp.server.utils.DcsReadSelectors.selector;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Resolves model and virtual field pointers with canonical diagnostics and index fallback. */
final class DcsReadPointers
{
    private DcsReadPointers() {}

    /** Canonical diagnostics plus positional exclusions for indexed entries with duplicate keys. */
    record ReplacementScope(String address, Set<EObject> outsideScope) { }

    /** Resolves writer-supported index aliases without merging duplicate siblings into the scope. */
    static ReplacementScope replacementScope(EObject root, DcsAddress target)
    {
        if (!target.hasPointer())
            return new ReplacementScope(target.toString(), Collections.emptySet());
        Set<EObject> outsideScope = new LinkedHashSet<>();
        NodeResolution resolved = resolvePointer(target.rootFqn(), root, target.segments(), true,
            outsideScope);
        return resolved.isSuccess()
            ? new ReplacementScope(resolved.node.address, outsideScope)
            : new ReplacementScope(target.toString(), Collections.emptySet());
    }

    /** Resolves the same canonical pointer used by reads for the read-only options catalogue. */
    static OptionsNode resolveOptionsNode(String rootFqn, EObject root, DcsAddress address)
    {
        if (address == null || !address.hasPointer())
        {
            return OptionsNode.success(root, null, null);
        }
        if (root == null)
        {
            return OptionsNode.failure("Pointer '" + address //$NON-NLS-1$
                + "' cannot be resolved because the DCS root has no content."); //$NON-NLS-1$
        }
        NodeResolution resolution = resolvePointer(rootFqn, root, address.segments());
        return resolution.isSuccess()
            ? OptionsNode.success(resolution.node.value, resolution.node.owner,
                DcsNodeTypes.typeOf(resolution.node))
            : OptionsNode.failure(resolution.error);
    }

    static NodeResolution resolvePointer(String rootFqn, EObject root, List<String> segments)
    {
        return resolvePointer(rootFqn, root, segments, false);
    }

    static NodeResolution resolvePointer(String rootFqn, EObject root, List<String> segments,
        boolean indexFallback)
    {
        return resolvePointer(rootFqn, root, segments, indexFallback, null);
    }

    static NodeResolution resolvePointer(String rootFqn, EObject root, List<String> segments,
        boolean indexFallback, Set<EObject> outsideScope)
    {
        Object current = root;
        EObject owner = null;
        String currentAddress = rootFqn;
        String collectionName = null;
        int next = 0;
        while (next < segments.size())
        {
            String segment = segments.get(next++);
            if (!(current instanceof EObject))
            {
                return DcsReadSelectors.failedSegment(segment, currentAddress, Collections.<String> emptyList());
            }
            EObject object = (EObject)current;
            PointerFeature feature = pointerFeature(object, segment);
            if (feature == null)
            {
                return DcsReadSelectors.failedSegment(segment, currentAddress, DcsReadSelectors.navigationKeys(object));
            }
            owner = object;
            collectionName = feature.name();
            currentAddress = child(currentAddress, collectionName);
            NodeResolution error = feature.validationError(segment, currentAddress, next >= segments.size());
            if (error != null) return error;
            if (!feature.many())
            {
                current = feature.value();
                continue;
            }
            List<?> list = (List<?>)feature.value();
            if (next >= segments.size())
            {
                return NodeResolution.success(new NodeRef(list, currentAddress, collectionName,
                    object, DcsReadSelectors.nodeRefs(currentAddress, object, collectionName, list)));
            }
            String selector = segments.get(next++);
            int selected = DcsReadSelectors.find(list, collectionName, object, selector, indexFallback);
            if (selected < 0)
            {
                return DcsReadSelectors.failedSegment(selector, currentAddress, DcsReadSelectors.selectors(list, collectionName, object));
            }
            current = list.get(selected);
            excludeDuplicateSiblings(list, collectionName, object, selector, selected, outsideScope);
            currentAddress = child(currentAddress, selector(collectionName, object,
                (EObject)current, selected));
        }
        return NodeResolution.success(new NodeRef(current, currentAddress, collectionName,
            owner, Collections.<NodeRef> emptyList()));
    }

    /** Folder children and ordinary EMF features share selector and duplicate handling. */
    private record PointerFeature(String name, Object value, boolean many, boolean attribute)
    {
        NodeResolution validationError(String segment, String address, boolean last)
        {
            if (many && !(value instanceof List<?>))
                return DcsReadSelectors.failedSegment(segment, parentAddress(address), Collections.<String> emptyList());
            if (!many && value == null && !(attribute && last))
                return DcsReadSelectors.unsetFeature(segment, parentAddress(address), address);
            return null;
        }
    }

    private static PointerFeature pointerFeature(EObject object, String segment)
    {
        List<DataSetField> virtualFields = DcsReadSelectors.fieldChildren(object, segment);
        if (virtualFields != null)
        {
            return new PointerFeature("fields", virtualFields, true, false); //$NON-NLS-1$
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(DcsReadFeatures.modelFeature(object, segment));
        if (feature == null) return null;
        Object value = object.eGet(feature);
        if (object instanceof DataSet && "fields".equals(segment)) //$NON-NLS-1$
        {
            value = DcsFieldFolders.children((DataSet)object, null);
        }
        return new PointerFeature(canonicalFeature(object, feature.getName()), value, feature.isMany(),
            feature instanceof EAttribute);
    }

    /** An index selects one entry even when its natural-key address also names other entries. */
    private static void excludeDuplicateSiblings(List<?> list, String collection, EObject owner,
        String requested, int selected, Set<EObject> outsideScope)
    {
        if (outsideScope == null || !DcsAddress.isZeroBasedIndex(requested)) return;
        String key = selector(collection, owner, (EObject)list.get(selected), selected);
        for (int i = 0; i < list.size(); i++)
        {
            Object sibling = list.get(i);
            if (i != selected && sibling instanceof EObject
                && key.equals(selector(collection, owner, (EObject)sibling, i)))
            {
                outsideScope.add((EObject)sibling);
            }
        }
    }

    static final class NodeRef
    {
        final Object value;
        final String address;
        final String collection;
        final EObject owner;
        final List<NodeRef> items;

        NodeRef(Object value, String address, String collection, EObject owner, List<NodeRef> items)
        {
            this.value = value;
            this.address = address;
            this.collection = collection;
            this.owner = owner;
            this.items = items;
        }
    }

    static final class NodeResolution
    {
        final NodeRef node;
        final String error;

        private NodeResolution(NodeRef node, String error)
        {
            this.node = node;
            this.error = error;
        }

        static NodeResolution success(NodeRef node)
        {
            return new NodeResolution(node, null);
        }

        static NodeResolution failure(String error)
        {
            return new NodeResolution(null, error);
        }

        boolean isSuccess()
        {
            return node != null;
        }
    }

    static final class OptionsNode
    {
        final Object value;
        final EObject owner;
        final String actualType;
        final String error;

        private OptionsNode(Object value, EObject owner, String actualType, String error)
        {
            this.value = value;
            this.owner = owner;
            this.actualType = actualType;
            this.error = error;
        }

        static OptionsNode success(Object value, EObject owner, String actualType)
        {
            return new OptionsNode(value, owner, actualType, null);
        }

        static OptionsNode failure(String error)
        {
            return new OptionsNode(null, null, null, error);
        }

        boolean isSuccess()
        {
            return error == null;
        }
    }
}
