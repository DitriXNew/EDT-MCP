/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataSetSource.address;

import java.util.List;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataSetPath.Step;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

record MetadataSetAddress(MetadataSetLinks links)
{
    /** The name of the corresponding clone node, or the planned name of a not-yet-derived node. */
    private String plannedName(EObject original)
    {
        EObject copy = links.sourceToClone.get(original);
        if (copy != null)
        {
            return name(copy);
        }
        String name = name(original);
        if (name == null)
        {
            return null;
        }
        return original instanceof MdObject ? links.rename.name(name) : links.rename.text(name);
    }

    /**
     * Rebuild every keyed segment using the model's identity feature. EDT's ContainmentUtil uses the
     * CollectionItemId annotation, otherwise Map.Entry.key or name. In the mcore/md/form models the other
     * identities are fieldId (kind + ':' + name), HelpPage.lang and FormAttributeAdditionalColumns.tablePath.
     * Map keys are excluded from copying text changes; lang/tablePath are ordinary copied strings.
     */
    String renamedPath(String top, String path, List<Step> steps)
    {
        String[] segments = path.substring(path.startsWith("/") ? 1 : 0).split("/", -1);
        boolean known = matches(segments, steps);
        EClass type = rootType(top, known, steps);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < segments.length; i++)
        {
            Step step = known ? steps.get(i) : null;
            type = append(result, top, path, segments[i], step, type, i == segments.length - 1);
        }
        return result.toString();
    }

    private static boolean matches(String[] segments, List<Step> steps)
    {
        boolean known = steps.size() == segments.length;
        for (int i = 0; i < segments.length && known; i++)
        {
            String feature = segments[i].split(":", 2)[0];
            known = feature.equals(steps.get(i).feature().getName());
        }
        return known;
    }

    private EClass rootType(String top, boolean known, List<Step> steps)
    {
        EObject root = links.sourceRoots.get(top);
        if (root == null && !known)
        {
            root = links.resolve.apply(address(links.sourceNamespace, top, null));
        }
        if (known)
        {
            return steps.get(0).feature().getEContainingClass();
        }
        return root == null ? null : root.eClass();
    }

    private EClass append(StringBuilder result, String top, String path, String segment, Step step, EClass type, boolean last)
    {
        int colon = segment.indexOf(':');
        String feature = colon < 0 ? segment : segment.substring(0, colon);
        String item = colon < 0 ? null : BmUriUtil.decodeCollectionItemId(segment.substring(colon + 1));
        if ("@findByNameInSubtree".equals(feature) && last && item != null)
        {
            result.append('/').append(feature).append(':')
                .append(BmUriUtil.encodeCollectionItemId(links.rename.name(item)));
            return type;
        }
        EReference reference = reference(top, path, step, type, feature);
        result.append('/').append(feature);
        if (item != null)
        {
            String renamed = plannedIdentity(reference, step != null ? step.node() : null, item);
            result.append(':').append(BmUriUtil.encodeCollectionItemId(renamed));
        }
        return reference.getEReferenceType();
    }

    private static EReference reference(String top, String path, Step step, EClass type, String feature)
    {
        EStructuralFeature structural;
        if (step != null)
        {
            structural = step.feature();
        }
        else
        {
            structural = type == null ? null : type.getEStructuralFeature(feature);
        }
        if (!(structural instanceof EReference reference))
        {
            throw new IllegalStateException("Cannot rebuild clone address '" + top + "#" + path
                + "': unknown containment feature '" + feature + "'. Inspect the source before retrying.");
        }
        return reference;
    }

    String plannedIdentity(EReference collection, EObject original, String oldId)
    {
        EStructuralFeature id = MetadataCloneIdentity.feature(collection);
        if (id == null)
        {
            throw new IllegalStateException("Cannot rebuild clone address for collection '"
                + collection.getName() + "': EDT defines no identity. Inspect the source.");
        }
        EObject copy = original == null ? null : links.sourceToClone.get(original);
        if (copy != null)
        {
            return String.valueOf(copy.eGet(id));
        }
        if (id == com._1c.g5.v8.dt.mcore.McorePackage.Literals.FIELD__FIELD_ID)
        {
            int colon = oldId.indexOf(':');
            String prefix = colon < 0 ? "" : oldId.substring(0, colon + 1);
            String fieldName = original == null ? null : plannedName(original);
            return prefix + (fieldName == null ? links.rename.name(oldId.substring(colon + 1)) : fieldName);
        }
        return MetadataCloneIdentity.renamed(id, oldId, links.rename);
    }

    private static String name(EObject object)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature("name");
        Object value = feature instanceof EAttribute && !feature.isMany() ? object.eGet(feature) : null;
        return value instanceof String text ? text : null;
    }

}
