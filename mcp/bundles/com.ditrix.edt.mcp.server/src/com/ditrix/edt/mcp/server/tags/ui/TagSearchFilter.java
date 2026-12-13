/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.jface.viewers.ViewerFilter;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.navigator.FolderAwareFilter;
import com.ditrix.edt.mcp.server.navigator.NavigatorFolder;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/**
 * ViewerFilter that filters navigator elements by tag.
 * Supports dialog mode: When selected tags are set from FilterByTagDialog
 */
public class TagSearchFilter extends ViewerFilter implements FolderAwareFilter {
    /** Whether we are in dialog-selected tags mode */
    private boolean dialogMode = false;

    private final TagMatchIndex index = new TagMatchIndex();
    private final TagMetadataFolders folders = new TagMetadataFolders(index);

    /**
     * Default constructor for extension factory.
     */
    public TagSearchFilter() {
        // No initialization needed; required by the extension factory.
    }

    /**
     * Sets the filter to dialog mode with the specified selected tags.
     * This mode is activated when user selects tags from FilterByTagDialog.
     *
     * @param selectedTags map of project to set of selected tags
     */
    public void setSelectedTagsMode(Map<IProject, Set<Tag>> selectedTags) {
        this.dialogMode = true;
        index.selectedTagsByProject = new HashMap<>(selectedTags);

        // Recalculate matching FQNs based on selected tags
        index.recalculateMatchingFqnsFromSelectedTags();

        Log.info("TagSearchFilter: dialog mode enabled with " +
            index.matchingFqns.size() + " matching objects");
    }

    /**
     * Sets the filter to show only untagged objects.
     *
     * @param showUntaggedOnly true to show only untagged objects
     */
    public void setShowUntaggedOnly(boolean showUntaggedOnly) {
        index.showUntaggedOnly = showUntaggedOnly;
        if (showUntaggedOnly) {
            this.dialogMode = true; // Enable dialog mode
            // Clear tag selection since we're showing untagged only
            index.recalculateUntaggedFqns();
            Log.info("TagSearchFilter: untagged-only mode enabled with " +
                index.matchingFqns.size() + " untagged objects");
        }
    }

    /**
     * Clears dialog mode.
     */
    public void clearSelectedTagsMode() {
        this.dialogMode = false;
        index.showUntaggedOnly = false;
        index.selectedTagsByProject.clear();
        index.matchingFqns.clear();
        index.matchingFqnsByProject.clear();

        Log.info("TagSearchFilter: dialog mode disabled");
    }

    @Override
    public boolean select(Viewer viewer, Object parentElement, Object element) {
        // Only filter in dialog mode (tags selected from dialog)
        if (!dialogMode) {
            return true; // Not in filter mode, show everything
        }

        // Use the shared filtering logic
        return selectByMatchingFqns(parentElement, element);
    }

    /**
     * Shared filtering logic - checks if element matches the current matching FQNs.
     */
    private boolean selectByMatchingFqns(Object parentElement, Object element) {
        // If no matching FQNs, show everything
        if (index.matchingFqns.isEmpty() && index.matchingFqnsByProject.isEmpty()) {
            return true;
        }

        // Try to determine current project context from element or parent
        index.currentFilterProject = NavigatorObjects.extractProjectFromElement(element);
        if (index.currentFilterProject == null) {
            index.currentFilterProject = NavigatorObjects.extractProjectFromElement(parentElement);
        }

        // Projects always visible if they have matching children
        if (element instanceof IProject project) {
            return index.hasMatchingChildrenInProject(project);
        }

        // Groups should be visible if any of their children match the filter
        if (element instanceof NavigatorFolder folder) {
            return index.hasMatchingChildrenInFolder(folder);
        }

        // Check if element matches
        if (element instanceof EObject eObject) {
            return selectEObject(eObject);
        } else {
            return folders.selectByElementClass(element);
        }
    }

    /**
     * Decides visibility for an {@link EObject} element: Configuration is shown when its project has
     * any matching FQNs; otherwise the element's FQN (or a child subsystem for a Subsystem) is checked
     * against the matching FQNs. Elements without an FQN are assumed visible. Extracted verbatim from
     * {@link #selectByMatchingFqns(Object, Object)}; updates {@code index.currentFilterProject} exactly as
     * the inlined block did.
     *
     * @param eObject the element to test
     * @return true if the element should be visible
     */
    private boolean selectEObject(EObject eObject) {
        // Get the project this EObject belongs to for project-specific matching
        IProject project = NavigatorObjects.extractProject(eObject);
        if (project != null) {
            index.currentFilterProject = project;
        }

        // Special handling for Configuration - always visible if there are matching FQNs for this project
        String typeName = eObject.eClass().getName();
        if ("Configuration".equals(typeName)) {
            Set<String> projectFqns = index.getMatchingFqnsForProject(index.currentFilterProject);
            return !projectFqns.isEmpty();
        }

        String fqn = NavigatorObjects.extractFqn(eObject);

        if (fqn != null) {
            // Check if this FQN or any parent matches IN THIS PROJECT
            boolean result = index.matchesFqnOrParentInProject(fqn, index.currentFilterProject);

            // Special handling for Subsystems: parent subsystem should be visible if ANY child matches
            // Using hardcoded "Subsystem" as the EClass name
            if (!result && "Subsystem".equals(typeName)) {
                result = hasMatchingChildSubsystemInProject(eObject, index.currentFilterProject);
            }

            return result;
        } else {
            // If we can't extract FQN, assume visible (might be a special element)
            return true;
        }
    }

    /**
     * Checks if a subsystem has any child subsystems that match tags within a specific project.
     *
     * @param subsystemEObject the parent subsystem EObject
     * @param project the project (can be null for global check)
     * @return true if any child subsystem or descendant matches
     */
    private boolean hasMatchingChildSubsystemInProject(EObject subsystemEObject, IProject project) {
        try {
            // Get child subsystems using reflection
            java.lang.reflect.Method getSubsystems = subsystemEObject.getClass().getMethod("getSubsystems");
            Object result = getSubsystems.invoke(subsystemEObject);

            if (result instanceof java.util.Collection<?> children) {
                for (Object child : children) {
                    if (childSubsystemMatchesInProject(child, project)) {
                        return true;
                    }
                }
            }
        } catch (NoSuchMethodException e) {
            // Not a subsystem wrapper.
        } catch (IllegalAccessException | java.lang.reflect.InvocationTargetException | SecurityException e) {
            NavigatorObjects.logReflectionFailureOnce(subsystemEObject, "getSubsystems", e);
        }
        return false;
    }

    /**
     * Tells whether a single child of a subsystem (or any of its descendants)
     * matches tags within {@code project}. Extracted loop body of
     * {@link #hasMatchingChildSubsystemInProject(EObject, IProject)} — same decision:
     * a non-{@link EObject} child never matches; otherwise the child matches when its
     * FQN matches (directly or via a matching parent path) or when a recursive descent
     * finds a match.
     *
     * @param child the child element to test (may be any object)
     * @param project the project (can be null for global check)
     * @return true if the child or a descendant matches
     */
    private boolean childSubsystemMatchesInProject(Object child, IProject project) {
        if (child instanceof EObject childEObject) {
            String childFqn = NavigatorObjects.extractFqn(childEObject);
            if (childFqn != null && index.matchesFqnOrParentInProject(childFqn, project)) {
                return true;
            }
            // Recursively check children
            return hasMatchingChildSubsystemInProject(childEObject, project);
        }
        return false;
    }
}
