// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;

/**
 * A detached, comparable picture of a model subtree, built inside a read transaction and compared outside it.
 * Values are read with {@code eGet}, so an unset feature and one set to its default read the same; references
 * are keyed by the target's symbolic path, not its identity, so a copy in another project compares equal; map
 * entries are keyed and sorted, so their stored order does not count.
 */
public final class ModelSnapshot
{
    /** Which parts of the model a snapshot leaves out; the default keeps everything. */
    public interface Filter
    {
        /** Whether {@code feature} of {@code owner} belongs to the snapshot. */
        default boolean includes(EObject owner, EStructuralFeature feature)
        {
            return true;
        }

        /** Whether the contained {@code child} of {@code owner} belongs to the snapshot. */
        default boolean includesChild(EObject owner, EReference feature, EObject child)
        {
            return true;
        }

        /** Whether the referenced {@code target} counts as a value of {@code owner}. */
        default boolean includesTarget(EObject owner, EReference feature, EObject target)
        {
            return true;
        }

        /** Whether only the attributes of {@code object} count (its references and children are left out). */
        default boolean attributesOnly(EObject object)
        {
            return false;
        }
    }

    /** One object: its class, its attribute and reference values, and its contained children per feature. */
    public record Node(String type, Map<String, String> values, Map<String, List<Child>> children)
    {
    }

    /** A contained child and the key it is matched by: its name, its map key or its position. */
    public record Child(String key, Node node)
    {
    }

    private ModelSnapshot()
    {
    }

    /** Snapshot of {@code root} and everything it contains; call inside a read of its model. */
    public static Node of(EObject root, Filter filter)
    {
        return node(root, root, filter, new HashSet<>());
    }

    private static Node node(EObject root, EObject object, Filter filter, Set<EObject> visiting)
    {
        Map<String, String> values = new TreeMap<>();
        Map<String, List<Child>> children = new TreeMap<>();
        if (!visiting.add(object))
        {
            return new Node(object.eClass().getName(), values, children);
        }
        boolean attributesOnly = filter.attributesOnly(object);
        for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures())
        {
            if (feature.isDerived() || feature.isTransient() || !filter.includes(object, feature))
            {
                continue;
            }
            if (feature instanceof EAttribute)
            {
                values.put(feature.getName(), render(object.eGet(feature)));
            }
            else if (!attributesOnly)
            {
                putReference(root, object, (EReference)feature, filter, visiting, values, children);
            }
        }
        visiting.remove(object);
        return new Node(object.eClass().getName(), values, children);
    }

    /** Puts a reference's contained children, or its targets, into the node's maps. */
    private static void putReference(EObject root, EObject object, EReference reference, Filter filter,
        Set<EObject> visiting, Map<String, String> values, Map<String, List<Child>> children)
    {
        if (reference.isContainment())
        {
            List<Child> contained = contained(root, object, reference, filter, visiting);
            if (!contained.isEmpty())
            {
                children.put(reference.getName(), contained);
            }
        }
        else
        {
            String targets = targets(root, object, reference, filter);
            if (targets != null)
            {
                values.put(reference.getName(), targets);
            }
        }
    }

    private static List<Child> contained(EObject root, EObject owner, EReference reference, Filter filter,
        Set<EObject> visiting)
    {
        List<EObject> objects = new ArrayList<>();
        for (Object value : asList(owner.eGet(reference, false)))
        {
            if (value instanceof EObject child && filter.includesChild(owner, reference, child))
            {
                objects.add(child);
            }
        }
        List<Child> result = new ArrayList<>();
        boolean keyed = objects.size() > 1 && uniquelyNamed(objects);
        for (int i = 0; i < objects.size(); i++)
        {
            EObject child = objects.get(i);
            String key = childKey(reference, keyed, objects.size(), child, i);
            result.add(new Child(key, node(root, child, filter, visiting)));
        }
        if (!objects.isEmpty() && isMapEntry(objects.get(0)))
        {
            // A map's stored order is not part of its content.
            result.sort((a, b) -> a.key().compareTo(b.key()));
        }
        return result;
    }

    /** The key a contained child is matched by: none for a single reference, else its name or its position. */
    private static String childKey(EReference reference, boolean keyed, int count, EObject child, int index)
    {
        if (!reference.isMany())
        {
            return ""; //$NON-NLS-1$
        }
        return keyed || count == 1 && nameOf(child) != null ? nameOf(child) : "#" + index; //$NON-NLS-1$
    }

    private static String targets(EObject root, EObject owner, EReference reference, Filter filter)
    {
        List<String> keys = new ArrayList<>();
        for (Object value : asList(owner.eGet(reference, false)))
        {
            if (value instanceof EObject target && filter.includesTarget(owner, reference, target))
            {
                keys.add(referenceKey(root, target));
            }
        }
        if (keys.isEmpty())
        {
            return null;
        }
        if (!reference.isMany())
        {
            return keys.get(0);
        }
        // Reference lists are compared as sets: a copy may list the same targets in another order.
        Collections.sort(keys);
        return keys.toString();
    }

    /**
     * The symbolic key of a reference target: its path from its root object, where the root of a form is the form
     * itself and the root of a metadata object is its top object's FQN. An unresolved proxy is keyed by the last
     * segment of its URI, the top object's FQN, and its fragment.
     */
    static String referenceKey(EObject formRoot, EObject target)
    {
        if (target.eIsProxy())
        {
            URI uri = ((InternalEObject)target).eProxyURI();
            String fragment = uri == null ? null : uri.fragment();
            String top = uri == null ? "?" : uri.lastSegment(); //$NON-NLS-1$
            return "ref:" + top + (fragment == null || fragment.isEmpty() || "/".equals(fragment) ? "" : "#" + fragment); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        if (EcoreUtil.isAncestor(formRoot, target))
        {
            // The snapshot root may itself be contained (a base copy held by its extension form).
            return "self:" + path(formRoot, target); //$NON-NLS-1$
        }
        EObject root = EcoreUtil.getRootContainer(target);
        if (root.eClass() == formRoot.eClass())
        {
            return "self:" + path(root, target); //$NON-NLS-1$
        }
        String rootKey = topFqn(root);
        if (rootKey == null)
        {
            rootKey = root.eClass().getName() + (nameOf(root) == null ? "" : "." + nameOf(root)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String path = path(root, target);
        return "ref:" + rootKey + (path.isEmpty() ? "" : "/" + path); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String topFqn(EObject root)
    {
        try
        {
            return root instanceof IBmObject bm && bm.bmIsTop() ? bm.bmGetFqn() : null;
        }
        catch (RuntimeException e)
        {
            return null; // a detached object has no FQN
        }
    }

    /** The containment path from {@code root} down to {@code object}, by feature and child name or position. */
    static String path(EObject root, EObject object)
    {
        List<String> segments = new ArrayList<>();
        EObject current = object;
        while (current != null && current != root)
        {
            EObject container = current.eContainer();
            EReference feature = current.eContainmentFeature();
            if (container == null || feature == null)
            {
                break;
            }
            String segment = feature.getName();
            if (feature.isMany())
            {
                String name = nameOf(current);
                segment += "[" + (name != null ? name : String.valueOf(asList(container.eGet(feature, false)) //$NON-NLS-1$
                    .indexOf(current))) + "]"; //$NON-NLS-1$
            }
            segments.add(segment);
            current = container;
        }
        Collections.reverse(segments);
        return String.join("/", segments); //$NON-NLS-1$
    }

    /** The object's name, or its key when it is a map entry; {@code null} when it has neither. */
    static String nameOf(EObject object)
    {
        for (String featureName : new String[] { "name", "key" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
            if (feature instanceof EAttribute && !feature.isMany())
            {
                Object value = object.eGet(feature);
                if (value != null && !value.toString().isEmpty())
                {
                    return value.toString();
                }
            }
        }
        return null;
    }

    private static boolean isMapEntry(EObject object)
    {
        Class<?> instanceClass = object.eClass().getInstanceClass();
        return instanceClass != null && Map.Entry.class.isAssignableFrom(instanceClass);
    }

    private static boolean uniquelyNamed(List<EObject> objects)
    {
        Set<String> names = new HashSet<>();
        for (EObject object : objects)
        {
            String name = nameOf(object);
            if (name == null || !names.add(name))
            {
                return false;
            }
        }
        return true;
    }

    private static List<?> asList(Object value)
    {
        if (value instanceof Collection<?> collection)
        {
            return new ArrayList<>(collection);
        }
        return value == null ? Collections.emptyList() : Collections.singletonList(value);
    }

    /** The complete value, compared as is; only {@link SnapshotDiff} shortens what it reports. */
    private static String render(Object value)
    {
        if (value == null)
        {
            return "null"; //$NON-NLS-1$
        }
        if (value instanceof byte[] bytes)
        {
            // Binary content is compared by a collision-resistant digest of every byte.
            return "bytes:" + bytes.length + ":" + sha256(bytes); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return value.getClass().isArray() ? Arrays.deepToString(new Object[] { value }) : value.toString();
    }

    private static String sha256(byte[] bytes)
    {
        try
        {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); //$NON-NLS-1$
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException("SHA-256 is unavailable", e); //$NON-NLS-1$
        }
    }
}
