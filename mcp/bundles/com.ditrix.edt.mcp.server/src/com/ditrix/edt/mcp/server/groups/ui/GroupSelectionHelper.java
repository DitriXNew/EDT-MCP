/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.viewers.ISelectionChangedListener;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.SelectionChangedEvent;
import org.eclipse.jface.viewers.TreePath;
import org.eclipse.jface.viewers.TreeSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.groups.GroupServices;
import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.groups.model.Group;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;

/**
 * Helper that restores selection for objects inside groups after search filter is cleared.
 * 
 * <p>When a user selects an object in search mode and then clears the search,
 * the object may be hidden by GroupedObjectsFilter (because it's in a group).
 * This helper detects such situations and restores the selection by expanding
 * the group and selecting the object inside it.</p>
 */
public class GroupSelectionHelper implements ISelectionChangedListener {
    
    /**
     * Maximum time (in milliseconds) between selection and empty selection event
     * for which we attempt to restore the selection.
     */
    private static final long SELECTION_RESTORE_TIMEOUT_MS = 2000;
    
    private final TreeViewer viewer;
    private final AtomicReference<IStructuredSelection> lastNonEmptySelection = new AtomicReference<>();
    private volatile long lastSelectionTime;
    
    /**
     * Creates a new selection helper for the given viewer.
     * 
     * @param viewer the tree viewer to monitor
     */
    public GroupSelectionHelper(TreeViewer viewer) {
        this.viewer = viewer;
    }
    
    /**
     * Attaches this helper to the viewer.
     */
    public void attach() {
        viewer.addSelectionChangedListener(this);
    }
    
    /**
     * Detaches this helper from the viewer.
     */
    public void detach() {
        viewer.removeSelectionChangedListener(this);
    }
    
    @Override
    public void selectionChanged(SelectionChangedEvent event) {
        IStructuredSelection selection = (IStructuredSelection) event.getSelection();
        
        if (selection.isEmpty()) {
            // Selection became empty - possibly after search reset
            // Check if we should restore selection for grouped objects
            long timeSinceLastSelection = System.currentTimeMillis() - lastSelectionTime;
            
            // Only try to restore if the last non-empty selection was recent
            // This avoids interfering with intentional selection clearing
            IStructuredSelection last = lastNonEmptySelection.get();
            if (last != null && !last.isEmpty() 
                    && timeSinceLastSelection < SELECTION_RESTORE_TIMEOUT_MS) {
                tryRestoreGroupedSelection();
            }
        } else {
            // Remember last non-empty selection ONLY if it contains metadata objects
            // This is important because Navigator may change selection to Project before clearing
            Object firstElement = selection.getFirstElement();
            if (firstElement instanceof EObject) {
                lastNonEmptySelection.set(selection);
                lastSelectionTime = System.currentTimeMillis();
            }
        }
    }
    
    /**
     * Attempts to restore selection for objects that are in groups.
     */
    private void tryRestoreGroupedSelection() {
        IStructuredSelection last = lastNonEmptySelection.get();
        if (last == null || last.isEmpty()) {
            return;
        }
        
        IGroupService groupService = GroupServices.current();
        if (groupService == null) {
            return;
        }
        
        // Check if any selected element is in a group
        boolean hasGroupedElements = hasGroupedElements(last, groupService);

        if (hasGroupedElements) {
            // Schedule selection restoration asynchronously
            Display display = viewer.getControl().getDisplay();
            if (display != null && !display.isDisposed()) {
                display.asyncExec(this::restoreSelection);
            }
        }
    }
    
    /**
     * Scans the remembered selection for any element that belongs to a group.
     *
     * @param selection the remembered selection to scan
     * @param groupService the (non-null) group service used to resolve group membership
     * @return {@code true} as soon as one selected metadata object is found in a group
     */
    private boolean hasGroupedElements(IStructuredSelection selection, IGroupService groupService) {
        for (Iterator<?> it = selection.iterator(); it.hasNext();) {
            Object element = it.next();

            if (element instanceof EObject eObject) {
                IProject project = NavigatorObjects.extractProject(eObject);
                String fqn = NavigatorObjects.extractFqn(eObject);

                if (project != null && fqn != null) {
                    Group group = groupService.findGroupForObject(project, fqn);
                    if (group != null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Restores selection by finding the group adapter and creating a TreePath through it.
     * This is necessary because the object is hidden by GroupedObjectsFilter in its original location,
     * so we need to tell the TreeViewer to look for it inside the group.
     */
    private void restoreSelection() {
        if (viewer.getControl() == null || viewer.getControl().isDisposed()) {
            return;
        }
        
        IStructuredSelection last = lastNonEmptySelection.get();
        if (last == null || last.isEmpty()) {
            return;
        }
        
        IGroupService groupService = GroupServices.current();
        if (groupService == null) {
            return;
        }

        List<TreePath> treePaths = collectGroupedTreePaths(last, groupService);

        if (!treePaths.isEmpty()) {
            TreeSelection treeSelection = new TreeSelection(treePaths.toArray(new TreePath[0]));
            viewer.setSelection(treeSelection, true);
        } else {
            // Fallback to original selection
            viewer.setSelection(last, true);
        }
    }
    
    /**
     * Builds the {@link TreePath}s for every element of {@link #lastNonEmptySelection}
     * that resolves to an object inside a group, routing each through its
     * {@link GroupNavigatorAdapter}. Elements that are not {@link EObject}s, carry no
     * project/fqn, are not grouped, or whose adapter cannot be located are skipped.
     *
     * @param selection the remembered selection to resolve
     * @param groupService the (non-{@code null}) group service to resolve groups with
     * @return the collected tree paths (possibly empty, never {@code null})
     */
    private List<TreePath> collectGroupedTreePaths(IStructuredSelection selection, IGroupService groupService) {
        List<TreePath> treePaths = new ArrayList<>();

        for (Iterator<?> it = selection.iterator(); it.hasNext();) {
            Object element = it.next();
            TreePath path = groupedTreePathFor(element, groupService);
            if (path != null) {
                treePaths.add(path);
            }
        }

        return treePaths;
    }

    /**
     * Builds the {@link TreePath} {@code groupAdapter -> element} for a single selection
     * element when it is an {@link EObject} that resolves to a project + fqn, is in a group,
     * and whose {@link GroupNavigatorAdapter} can be located; otherwise returns {@code null}.
     * Mirrors the per-element body of {@link #collectGroupedTreePaths} (including the
     * tree-expansion side effects of {@link #findOrCreateGroupAdapter}).
     *
     * @param element the selection element to route
     * @param groupService the (non-{@code null}) group service used to resolve groups
     * @return the routed tree path, or {@code null} when the element cannot be routed
     */
    private TreePath groupedTreePathFor(Object element, IGroupService groupService) {
        if (!(element instanceof EObject eObject)) {
            return null;
        }
        IProject project = NavigatorObjects.extractProject(eObject);
        String fqn = NavigatorObjects.extractFqn(eObject);
        if (project == null || fqn == null) {
            return null;
        }
        Group group = groupService.findGroupForObject(project, fqn);
        if (group == null) {
            return null;
        }
        // Find the GroupNavigatorAdapter for this group
        GroupNavigatorAdapter groupAdapter = findOrCreateGroupAdapter(project, group);
        if (groupAdapter == null) {
            return null;
        }
        // Create TreePath: groupAdapter -> element
        return new TreePath(new Object[] { groupAdapter, element });
    }

    /**
     * Finds GroupNavigatorAdapter for the given group by traversing the tree structure.
     * Uses the ContentProvider to navigate through the tree hierarchy.
     */
    private GroupNavigatorAdapter findOrCreateGroupAdapter(IProject project, Group group) {
        if (!(viewer.getContentProvider() instanceof ITreeContentProvider tcp)) {
            return null;
        }
        
        String targetPath = group.getPath(); // e.g., "CommonModule"
        
        // Expand project to see its children
        viewer.expandToLevel(project, 1);
        
        // Find the collection that matches our target path
        Object collection = findCollectionByPath(tcp, project, targetPath);
        
        if (collection == null) {
            return null;
        }
        
        // Expand the collection to see groups
        viewer.expandToLevel(collection, 1);
        
        // Now get children of collection - this will include GroupNavigatorAdapters
        Object[] children = tcp.getChildren(collection);
        for (Object child : children) {
            if (child instanceof GroupNavigatorAdapter adapter) {
                if (adapter.getProject().equals(project) 
                        && adapter.getGroup().getName().equals(group.getName())
                        && adapter.getGroup().getPath().equals(group.getPath())) {
                    // Expand the group to see its children
                    viewer.expandToLevel(adapter, 1);
                    return adapter;
                }
            }
        }
        
        return null;
    }
    
    /**
     * Finds the collection adapter that matches the given path (e.g., "CommonModule").
     * Traverses the tree from project through configuration.
     */
    private Object findCollectionByPath(ITreeContentProvider tcp, IProject project, String targetPath) {
        // Get project children
        Object[] projectChildren = tcp.getChildren(project);
        
        for (Object child : projectChildren) {
            // Look for Configuration (or expand to find it)
            if (child != null) {
                viewer.expandToLevel(child, 1);
                
                // Check this level for matching collection
                String modelName = CollectionAdapterUtils.getModelObjectName(child);
                if (targetPath.equals(modelName)) {
                    return child;
                }
                
                // Check children of this child
                Object[] subChildren = tcp.getChildren(child);
                for (Object subChild : subChildren) {
                    modelName = CollectionAdapterUtils.getModelObjectName(subChild);
                    if (targetPath.equals(modelName)) {
                        return subChild;
                    }
                }
            }
        }
        
        return null;
    }
}
