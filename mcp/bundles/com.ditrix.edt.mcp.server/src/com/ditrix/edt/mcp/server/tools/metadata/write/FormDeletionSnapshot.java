/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.KEY_FIELD;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult.KEY_TABLE_PATH;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteItems.dottedOf;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteItems.itemEntry;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.ownNameOf;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteItems.tablePathOf;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.form.model.FormAttributeAdditionalColumns;
import com._1c.g5.v8.dt.form.model.FormChoiceParameterLink;
import com._1c.g5.v8.dt.form.model.FormField;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.PersistedContents;
import com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete.AttributeDeleteOutcome;

/** Transaction-local member state for reporting the changes EDT made to a form. */
final class FormDeletionSnapshot
{

    private final List<EObject> members = new ArrayList<>();
    private final Map<EObject, EObject> owners = new IdentityHashMap<>();
    private final Map<EObject, String> paths = new IdentityHashMap<>();
    private final Map<EObject, String> tablePaths = new IdentityHashMap<>();

    FormDeletionSnapshot(EObject formModel, EObject target)
    {
        for (EObject member : PersistedContents.descendants(formModel))
        {
            boolean link = member instanceof FormChoiceParameterLink;
            if ((link || ownNameOf(member) != null) && member != target && !EcoreUtil.isAncestor(target, member))
            {
                members.add(member);
                remember(formModel, member, link);
            }
        }
    }

    private void remember(EObject formModel, EObject member, boolean link)
    {
        // A link belongs to the field holding it, named or not.
        owners.put(member, link ? fieldOf(member) : namedOwnerOf(formModel, member));
        paths.put(member, link ? dottedOf(((FormChoiceParameterLink)member).getDatapath())
            : FormAttributeDeletion.pathOf(member));
        if (member.eContainer() instanceof FormAttributeAdditionalColumns)
        {
            tablePaths.put(member, tablePathOf(member.eContainer()));
        }
    }

    void reportChanges(EObject formModel, AttributeDeleteOutcome outcome)
    {
        for (EObject member : members)
        {
            String path = paths.get(member);
            if (!EcoreUtil.isAncestor(formModel, member))
            {
                reportRemoved(formModel, member, path, outcome);
            }
            else if (!(member instanceof FormChoiceParameterLink) && !path.isEmpty()
                && FormAttributeDeletion.pathOf(member).isEmpty())
            {
                outcome.unbound.add(itemEntry(member, path, false, true));
            }
        }
    }

    private void reportRemoved(EObject formModel, EObject member, String path, AttributeDeleteOutcome outcome)
    {
        EObject owner = owners.get(member);
        boolean contained = owner != null && !EcoreUtil.isAncestor(formModel, owner);
        if (member instanceof FormChoiceParameterLink && owner != null && !contained)
        {
            // EDT's cleaner dropped it from a field the delete kept.
            Map<String, Object> entry = itemEntry(member, path, false, false);
            if (ownNameOf(owner) != null)
            {
                entry.put(KEY_FIELD, ownNameOf(owner));
            }
            outcome.droppedLinks.add(entry);
            return;
        }
        Map<String, Object> entry = itemEntry(member, path, contained, false);
        if (tablePaths.containsKey(member))
        {
            entry.put(KEY_TABLE_PATH, tablePaths.get(member));
        }
        outcome.removed.add(entry);
    }

    /** The nearest named container of {@code member} below the form root, or {@code null}. */
    private static EObject namedOwnerOf(EObject formModel, EObject member)
    {
        for (EObject up = member.eContainer(); up != null && up != formModel; up = up.eContainer())
        {
            if (ownNameOf(up) != null)
            {
                return up;
            }
        }
        return null;
    }

    /** The form field holding a choice-parameter link, or {@code null}. */
    private static EObject fieldOf(EObject link)
    {
        EObject up = link.eContainer();
        while (up != null && !(up instanceof FormField))
        {
            up = up.eContainer();
        }
        return up;
    }
}
