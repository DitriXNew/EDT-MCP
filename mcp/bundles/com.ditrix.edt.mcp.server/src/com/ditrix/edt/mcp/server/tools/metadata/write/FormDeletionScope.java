/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.collectRemovedObjects;
import static com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete.fileLabelOf;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.ownNameOf;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteItems.tablePathOf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.form.model.FormAttributeAdditionalColumns;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;

/** Stable identities for the members covered by a form-attribute delete consent. */
final class FormDeletionScope
{

    private FormDeletionScope() {}

    /** A detached object's scope key: {@code "<file> id=<n>"}, either part alone, or {@code ""}. */
    private static String detachedKeyOf(EObject object, IFile file)
    {
        String id = object instanceof IBmObject && ((IBmObject)object).bmGetEngine() != null
            ? DETACHED_ID_PREFIX + ((IBmObject)object).bmGetId() : ""; //$NON-NLS-1$
        if (file == null)
        {
            return id;
        }
        return id.isEmpty() ? fileLabelOf(file) : fileLabelOf(file) + ' ' + id;
    }

    /** Marks the BM id part of a detached object's scope key. */
    static final String DETACHED_ID_PREFIX = "id="; //$NON-NLS-1$

    static List<String> scopeOf(EObject formModel, EObject attribute, FormAttributeDeletion.Plan plan,
        Map<FormAttributeDeletion.Detached, IFile> files)
    {
        List<EObject> walked = new ArrayList<>();
        walked.add(attribute);
        boolean truncated = collectRemovedObjects(attribute, walked);
        for (EObject root : plan.bound)
        {
            walked.add(root);
            truncated |= collectRemovedObjects(root, walked);
        }
        for (EObject entry : plan.additionalColumns)
        {
            walked.add(entry);
            truncated |= collectRemovedObjects(entry, walked);
        }
        if (truncated)
        {
            throw new FormValidationException(ToolResult.error("Cannot delete this form attribute: its removal " //$NON-NLS-1$
                + "scope is larger than " + FormStructureReader.MAX_NODES + " members, so nothing was changed. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Delete its contents first, or delete it in the EDT form designer.").toJson()); //$NON-NLS-1$
        }
        // A bound item inside another bound item is walked twice; each object counts once.
        Set<EObject> members = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<String> scope = new ArrayList<>();
        for (EObject member : walked)
        {
            if (members.add(member))
            {
                scope.add(identityOf(formModel, member));
            }
        }
        String owner = identityOf(formModel, attribute);
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            scope.add(owner + '/' + detached.extInfo + '.' + detached.feature + '['
                + detachedKeyOf(detached.object, files.get(detached)) + "]:" //$NON-NLS-1$
                + detached.object.eClass().getName());
        }
        if (plan.itemsKept)
        {
            scope.add("(bound items kept)"); //$NON-NLS-1$
        }
        Collections.sort(scope);
        return scope;
    }

    /**
     * {@code feature[name]/...:EClass} from the form down. An additional-column entry is keyed by its
     * table path (plus {@code #n} for the n-th repeat), any other unnamed list member by its index.
     */
    private static String identityOf(EObject formModel, EObject member)
    {
        Deque<String> segments = new ArrayDeque<>();
        for (EObject object = member; object != null && object != formModel; object = object.eContainer())
        {
            EStructuralFeature feature = object.eContainingFeature();
            String key = segmentKeyOf(object, feature, ownNameOf(object));
            segments.push((feature == null ? "?" : feature.getName()) + '[' + key + ']'); //$NON-NLS-1$
        }
        return String.join("/", segments) + ':' + member.eClass().getName(); //$NON-NLS-1$
    }

    /** The key of one segment: its own name, an additional-column entry's table path, a list index, or empty. */
    private static String segmentKeyOf(EObject object, EStructuralFeature feature, String name)
    {
        if (name != null)
        {
            return name;
        }
        if (object instanceof FormAttributeAdditionalColumns)
        {
            return tablePathKeyOf(object);
        }
        return feature != null && feature.isMany()
            ? "#" + ((List<?>)object.eContainer().eGet(feature)).indexOf(object) : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An additional-column entry's table path, with {@code #n} when n earlier siblings share it. */
    private static String tablePathKeyOf(EObject entry)
    {
        String path = tablePathOf(entry);
        int repeat = 0;
        for (Object sibling : (List<?>)entry.eContainer().eGet(entry.eContainingFeature()))
        {
            if (sibling == entry)
            {
                break;
            }
            if (sibling instanceof EObject && path.equals(tablePathOf((EObject)sibling)))
            {
                repeat++;
            }
        }
        return repeat == 0 ? path : path + '#' + repeat;
    }
}
