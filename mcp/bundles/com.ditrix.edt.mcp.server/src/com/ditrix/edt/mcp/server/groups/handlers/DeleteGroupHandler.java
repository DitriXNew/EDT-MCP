/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.handlers;

import java.util.List;

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.dialogs.MessageDialog;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.groups.model.Group;

/**
 * Handler for the "Delete Group" command.
 * Deletes a virtual folder group from the Navigator.
 * Objects in the group return to their original location.
 */
public class DeleteGroupHandler extends AbstractGroupHandler {
    
    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        GroupSelection sel = extractSelection(event);
        if (sel == null || !sel.isValid()) {
            return null;
        }
        
        Group group = sel.group;
        
        boolean confirmed = MessageDialog.openConfirm(
            sel.shell,
            "Delete Group",
            confirmation(group, getGroupService().getGroupStorage(sel.project).getSubtree(group.getFullPath()))
        );
        
        if (!confirmed) {
            return null;
        }
        
        try {
            boolean deleted = getGroupService().deleteGroup(sel.project, group.getFullPath());
            
            if (!deleted) {
                Log.info("Failed to delete group: " + group.getFullPath());
            }
            
        } catch (Exception e) {
            Log.error("Error deleting group", e);
            throw new ExecutionException("Failed to delete group", e);
        }
        
        return null;
    }

    /**
     * The confirmation text: nested groups are deleted with the group, and the objects of all of them return.
     *
     * @param group the group to delete
     * @param subtree the group and its nested groups, as {@code GroupStorage.getSubtree} returns them
     */
    static String confirmation(Group group, List<Group> subtree) {
        String message = "Are you sure you want to delete the group '" + group.getName() + "'?";
        int nested = Math.max(subtree.size() - 1, 0);
        if (nested > 0) {
            message += "\n\n" + nested + " nested group(s) will be deleted with it.";
        }
        int objects = subtree.isEmpty() ? group.getChildren().size()
            : subtree.stream().mapToInt(g -> g.getChildren().size()).sum();
        if (objects > 0) {
            message += "\n\n" + objects + " object(s) will return to their original location.";
        }
        return message;
    }
}
