/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Tree;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.ui.FilterTagColumns.TagEntry;

/** Context menu for editing a tag from the filter dialog. */
final class FilterTagMenu
{
    private FilterTagMenu() { }

    /**
     * Creates context menu for the tree.
     */
    static void attach(Tree tree, CheckboxTreeViewer treeViewer, TagService tagService) {
        MenuManager menuManager = new MenuManager();

        // Edit Tag action
        Action editTagAction = new Action(Messages.FilterByTagDialog_EditTag) {
            @Override
            public void run() {
                IStructuredSelection selection = (IStructuredSelection) treeViewer.getSelection();
                Object firstElement = selection.getFirstElement();
                if (firstElement instanceof TagEntry tagEntry) {
                    String oldName = tagEntry.tag().getName();
                    EditTagDialog dialog = new EditTagDialog(tree.getShell(), tagEntry.tag());
                    if (dialog.open() == EditTagDialog.OK) {
                        // Update tag using TagService
                        tagService.updateTag(
                            tagEntry.project(),
                            oldName,
                            dialog.getTagName(),
                            dialog.getTagColor(),
                            dialog.getTagDescription()
                        );
                        // Refresh tree
                        treeViewer.refresh();
                    }
                }
            }
        };
        menuManager.add(editTagAction);

        Menu menu = menuManager.createContextMenu(tree);
        tree.setMenu(menu);

        // Enable/disable based on selection
        tree.addMenuDetectListener(e -> {
            IStructuredSelection selection = (IStructuredSelection) treeViewer.getSelection();
            Object firstElement = selection.getFirstElement();
            editTagAction.setEnabled(firstElement instanceof TagEntry);
        });
    }
}
