/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.ui.navigator.CommonViewer;

import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.groups.model.Group;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;
import java.util.function.Supplier;

/** Group nodes contributed to Navigator folders. */
final class GroupFolderChildren
{
    private GroupFolderChildren() { }

    static final Object[] NO_CHILDREN = new Object[0];

    /**
     * Gets children for a collection folder, adding groups and filtering grouped objects.
     */
    static Object[] forCollection(Object collectionAdapter, Supplier<IGroupService> services) {
        // Get the project from the collection adapter
        IProject project = CollectionAdapterUtils.getProjectFromAdapter(collectionAdapter);
        if (project == null) {
            return NO_CHILDREN;
        }

        // Get the path for this collection (e.g., "CommonModules")
        String collectionPath = CollectionAdapterUtils.getFullCollectionPath(collectionAdapter,
            NavigatorObjects::extractFqn);
        if (collectionPath == null) {
            return NO_CHILDREN;
        }

        IGroupService groupService = services.get();
        if (groupService == null) {
            return NO_CHILDREN;
        }

        // Check if there are any groups at this path
        if (!groupService.hasGroupsAtPath(project, collectionPath)) {
            return NO_CHILDREN;
        }

        List<Object> children = new ArrayList<>();

        // Add group folders
        List<Group> groups = groupService.getGroupsAtPath(project, collectionPath);
        for (Group group : groups) {
            children.add(new GroupNavigatorAdapter(group, project, collectionAdapter));
        }

        return children.toArray();
    }

    static boolean hasChildren(Object element, Supplier<IGroupService> services) {
        if (element instanceof GroupNavigatorAdapter groupAdapter) {
            Group group = groupAdapter.getGroup();
            // Has children if has nested groups or objects
            IProject project = groupAdapter.getProject();
            IGroupService service = services.get();
            if (service == null) {
                return !group.getChildren().isEmpty();
            }

            boolean hasNestedGroups = service.hasGroupsAtPath(project, group.getFullPath());
            boolean hasObjects = !group.getChildren().isEmpty();

            return hasNestedGroups || hasObjects;
        }

        if (CollectionAdapterUtils.isCollectionAdapter(element)) {
            // Check if this collection has any groups
            IProject project = CollectionAdapterUtils.getProjectFromAdapter(element);
            String path = CollectionAdapterUtils.getFullCollectionPath(element, NavigatorObjects::extractFqn);
            if (project != null && path != null) {
                IGroupService svc = services.get();
                return svc != null && svc.hasGroupsAtPath(project, path);
            }
        }

        return false;
    }

    /**
     * Answers whether {@code viewer} is the Navigator view itself.
     *
     * <p>EDT creates content services for the Navigator viewer id from metadata-editor pages and
     * picker dialogs as well, driving them with a UI-less viewer instead of the view. Our viewer
     * binding matches those, and a group node reaching them hits platform tree filters that cast
     * every child to a metadata type (issue #587). Only the view gets nodes.</p>
     */
    static boolean servesNavigatorView(Viewer viewer) {
        return viewer != null && isNavigatorViewer(viewer.getClass());
    }

    /**
     * The viewer-class half of {@link #servesNavigatorView(Viewer)}. Split out so a test can ask
     * the question of a class: mocking a JFace viewer costs minutes of build time.
     */
    static boolean isNavigatorViewer(Class<?> viewerType) {
        return CommonViewer.class.isAssignableFrom(viewerType);
    }
}
