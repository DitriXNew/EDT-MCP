/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.List;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuListener;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;

import com.ditrix.edt.mcp.server.tags.ui.TagViewResults.ObjectEntry;

/** Clipboard actions for the current selection and complete set of tag filter results. */
final class TagResultMenu
{
    private final TableViewer resultsViewer;
    private final List<ObjectEntry> filteredObjects;

    TagResultMenu(TableViewer resultsViewer, List<ObjectEntry> filteredObjects) {
        this.resultsViewer = resultsViewer;
        this.filteredObjects = filteredObjects;
        MenuManager menuMgr = new MenuManager("#PopupMenu");
        menuMgr.setRemoveAllWhenShown(true);
        menuMgr.addMenuListener(new IMenuListener() {
            @Override
            public void menuAboutToShow(IMenuManager manager) {
                fillResultsContextMenu(manager);
            }
        });

        Menu menu = menuMgr.createContextMenu(resultsViewer.getControl());
        resultsViewer.getControl().setMenu(menu);
    }

    private void fillResultsContextMenu(IMenuManager manager) {
        IStructuredSelection selection = resultsViewer.getStructuredSelection();

        // Copy selected FQNs (works with multiple selection)
        if (!selection.isEmpty()) {
            manager.add(new Action(NLS.bind(Messages.TagFilterView_CopySelectedAction, selection.size())) {
                @Override
                public void run() {
                    copyToClipboard(buildSelectionClipboardText(selection));
                }
            });
        }

        // Copy All FQNs
        if (!filteredObjects.isEmpty()) {
            manager.add(new Action(NLS.bind(Messages.TagFilterView_CopyAllAction, filteredObjects.size())) {
                @Override
                public void run() {
                    copyToClipboard(buildAllClipboardText());
                }
            });
        }
    }

    /**
     * Builds the newline-separated clipboard text for the current selection,
     * using the simplified FQN for {@link ObjectEntry} elements and the raw
     * string form otherwise. Pure: builds and returns the text only.
     */
    private String buildSelectionClipboardText(IStructuredSelection selection) {
        StringBuilder sb = new StringBuilder();
        for (Object obj : selection) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            // Copy simplified FQN as displayed
            if (obj instanceof ObjectEntry entry) {
                sb.append(TagObjectPresentation.simplifyFqn(entry.fqn()));
            } else {
                sb.append(String.valueOf(obj));
            }
        }
        return sb.toString();
    }

    /**
     * Builds the newline-separated clipboard text of simplified FQNs for all
     * filtered objects. Pure: builds and returns the text only.
     */
    private String buildAllClipboardText() {
        StringBuilder sb = new StringBuilder();
        for (ObjectEntry entry : filteredObjects) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(TagObjectPresentation.simplifyFqn(entry.fqn()));
        }
        return sb.toString();
    }

    /**
     * Copy text to system clipboard.
     */
    private void copyToClipboard(String text) {
        org.eclipse.swt.dnd.Clipboard clipboard =
            new org.eclipse.swt.dnd.Clipboard(Display.getCurrent());
        clipboard.setContents(
            new Object[] { text },
            new org.eclipse.swt.dnd.Transfer[] {
                org.eclipse.swt.dnd.TextTransfer.getInstance()
            });
        clipboard.dispose();
    }
}
