/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuListener;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Tree;

import java.util.function.Consumer;

/** Project-specific actions on the tag filter tree. */
final class TagTreeMenu
{
    private TagTreeMenu() { }

    static void attach(Tree tree, CheckboxTreeViewer tagsTreeViewer, Consumer<IProject> openFile) {
        MenuManager menuMgr = new MenuManager("#PopupMenu");
        menuMgr.setRemoveAllWhenShown(true);
        menuMgr.addMenuListener(new IMenuListener() {
            @Override
            public void menuAboutToShow(IMenuManager manager) {
                IStructuredSelection selection = tagsTreeViewer.getStructuredSelection();
                if (!selection.isEmpty() && selection.getFirstElement() instanceof IProject project) {
                    manager.add(new Action(Messages.TagFilterView_OpenYamlFileAction) {
                        @Override
                        public void run() {
                            openFile.accept(project);
                        }
                    });
                }
            }
        });

        Menu menu = menuMgr.createContextMenu(tree);
        tree.setMenu(menu);
    }

    /**
     * Update project checkbox to grayed or checked based on children state.
     */
}
