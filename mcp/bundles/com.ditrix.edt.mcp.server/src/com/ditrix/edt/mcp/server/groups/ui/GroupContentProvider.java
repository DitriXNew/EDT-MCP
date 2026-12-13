/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.viewers.StructuredViewer;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IMemento;
import org.eclipse.ui.navigator.ICommonContentExtensionSite;
import org.eclipse.ui.navigator.ICommonContentProvider;

import com.ditrix.edt.mcp.server.groups.GroupServices;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.groups.IGroupChangeListener;

/**
 * Content provider that integrates virtual groups into the EDT Navigator.
 *
 * <p>This provider:
 * <ul>
 *   <li>Adds group folders as children of collection folders (CommonModules, etc.)</li>
 *   <li>Filters out objects that are in groups from their original location</li>
 *   <li>Resolves grouped objects from FQN placeholders</li>
 * </ul>
 * </p>
 */
public class GroupContentProvider implements ICommonContentProvider, IGroupChangeListener {
    private StructuredViewer viewer;
    private GroupSelectionHelper selectionHelper;
    private volatile boolean listenerRegistered = false;
    /** Set from {@link #servesNavigatorView(Viewer)}; false until the viewer is known. */
    private volatile boolean servesNavigatorView = false;

    public GroupContentProvider() {
        Log.debug("GroupContentProvider: constructor called");
    }

    /**
     * Gets the group service with lazy listener registration.
     * Returns null if service is not available.
     */
    private IGroupService getGroupService() {
        IGroupService service = GroupServices.current();
        if (service != null && !listenerRegistered) {
            synchronized (this) {
                if (!listenerRegistered) {
                    service.addGroupChangeListener(this);
                    listenerRegistered = true;
                }
            }
        }
        return service;
    }

    @Override
    public void init(ICommonContentExtensionSite aConfig) {
        Log.debug("GroupContentProvider.init called");
        // Lazy registration - service may not be available yet
        getGroupService();
    }

    @Override
    public Object[] getElements(Object inputElement) {
        return getChildren(inputElement);
    }

    @Override
    public Object[] getChildren(Object parentElement) {
        if (!servesNavigatorView) {
            return GroupFolderChildren.NO_CHILDREN;
        }

        if (GroupVisibilityManager.getInstance().areGroupsHidden()) {
            return GroupFolderChildren.NO_CHILDREN;
        }

        // Handle collection folders (CommonModules, Catalogs, etc.)
        if (CollectionAdapterUtils.isCollectionAdapter(parentElement)) {
            return GroupFolderChildren.forCollection(parentElement, this::getGroupService);
        }

        // Handle our group adapters
        if (parentElement instanceof GroupNavigatorAdapter groupAdapter) {
            return groupAdapter.getChildren(parentElement);
        }

        return GroupFolderChildren.NO_CHILDREN;
    }

    @Override
    public Object getParent(Object element) {
        if (element instanceof GroupNavigatorAdapter groupAdapter) {
            return groupAdapter.getParent(element);
        }
        return null;
    }

    @Override
    public boolean hasChildren(Object element) {
        if (!servesNavigatorView) {
            return false;
        }

        if (GroupVisibilityManager.getInstance().areGroupsHidden()) {
            return false;
        }

        return GroupFolderChildren.hasChildren(element, this::getGroupService);
    }

    @Override
    public void inputChanged(Viewer viewer, Object oldInput, Object newInput) {
        Log.debug("GroupContentProvider.inputChanged called, viewer type: "
            + (viewer != null ? viewer.getClass().getName() : "null"));

        servesNavigatorView = GroupFolderChildren.servesNavigatorView(viewer);
        if (!servesNavigatorView) {
            this.viewer = null;
            return;
        }

        if (viewer instanceof StructuredViewer sv) {
            this.viewer = sv;
            // Note: Filter is added via commonFilter in plugin.xml with activeByDefault="true"
            // No need to add programmatically - this avoids duplicate filter issues

            // Attach selection helper for grouped object selection restoration
            if (viewer instanceof TreeViewer tv && selectionHelper == null) {
                selectionHelper = new GroupSelectionHelper(tv);
                selectionHelper.attach();
                Log.debug("GroupContentProvider: attached GroupSelectionHelper");
            }
        }
    }

    @Override
    public void dispose() {
        if (selectionHelper != null) {
            selectionHelper.detach();
            selectionHelper = null;
        }
        if (listenerRegistered) {
            IGroupService service = GroupServices.current();
            if (service != null) {
                service.removeGroupChangeListener(this);
            }
            listenerRegistered = false;
        }
        viewer = null;
    }

    @Override
    public void onGroupsChanged(IProject project) {
        if (viewer == null || viewer.getControl() == null || viewer.getControl().isDisposed()) {
            return;
        }

        Display display = viewer.getControl().getDisplay();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> {
                if (viewer != null && viewer.getControl() != null && !viewer.getControl().isDisposed()) {
                    viewer.refresh();
                }
            });
        }
    }

    @Override
    public void restoreState(IMemento aMemento) {
        // No state to restore
    }

    @Override
    public void saveState(IMemento aMemento) {
        // No state to save
    }
}
