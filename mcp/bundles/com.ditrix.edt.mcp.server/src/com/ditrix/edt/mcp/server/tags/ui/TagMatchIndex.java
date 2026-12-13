/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.navigator.NavigatorFolder;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com.ditrix.edt.mcp.server.tags.model.TagStorage;

/** Combined and project-specific indexes of tags selected for Navigator filtering. */
final class TagMatchIndex
{
    /** Matching FQNs per project - each project has its own set of matching FQNs */
    Map<IProject, Set<String>> matchingFqnsByProject = new HashMap<>();

    /** Combined set for quick lookup */
    Set<String> matchingFqns = new HashSet<>();

    /** Current project context for filtering - set at the start of select() */
    IProject currentFilterProject;
    /** Whether to show only untagged objects */
    boolean showUntaggedOnly = false;

    /** Selected tags from dialog per project */
    Map<IProject, Set<Tag>> selectedTagsByProject = new HashMap<>();
    /**
     * Recalculates matching FQNs to show only untagged objects.
     */
    void recalculateUntaggedFqns() {
        matchingFqns.clear();
        matchingFqnsByProject.clear();

        TagService tagService = TagService.getInstance();

        // Get all projects
        for (IProject project : org.eclipse.core.resources.ResourcesPlugin.getWorkspace()
                .getRoot().getProjects()) {
            if (!project.isOpen()) {
                continue;
            }

            TagStorage storage = tagService.getTagStorage(project);

            // Get all assigned FQNs
            Set<String> assignedFqns = new HashSet<>();
            for (Tag tag : storage.getTags()) {
                assignedFqns.addAll(storage.getObjectsByTag(tag.getName()));
            }

            // Store as "untagged FQNs" - we need to invert the logic in select()
            // For untagged mode, we'll mark which FQNs ARE tagged, and reject them
            if (!assignedFqns.isEmpty()) {
                matchingFqnsByProject.put(project, assignedFqns);
                matchingFqns.addAll(assignedFqns);
            }
        }
    }

    /**
     * Recalculates matching FQNs based on selected tags from dialog.
     */
    void recalculateMatchingFqnsFromSelectedTags() {
        matchingFqns.clear();
        matchingFqnsByProject.clear();

        TagService tagService = TagService.getInstance();

        for (Map.Entry<IProject, Set<Tag>> entry : selectedTagsByProject.entrySet()) {
            IProject project = entry.getKey();
            Set<Tag> tags = entry.getValue();

            Set<String> projectFqns = new HashSet<>();
            TagStorage storage = tagService.getTagStorage(project);

            for (Tag tag : tags) {
                Set<String> objectFqns = storage.getObjectsByTag(tag.getName());
                projectFqns.addAll(objectFqns);
                matchingFqns.addAll(objectFqns);
            }

            if (!projectFqns.isEmpty()) {
                matchingFqnsByProject.put(project, projectFqns);
            }
        }
    }

    /**
     * Checks if project has any matching FQNs (used in dialog mode).
     */
    boolean hasMatchingChildrenInProject(IProject project) {
        Set<String> projectFqns = matchingFqnsByProject.get(project);
        return projectFqns != null && !projectFqns.isEmpty();
    }

    /** Matches direct folder members or their tagged descendants in the owning project. */
    boolean hasMatchingChildrenInFolder(NavigatorFolder folder) {
        Set<String> projectFqns = matchingFqnsByProject.get(folder.getProject());
        if (projectFqns == null || projectFqns.isEmpty()) {
            return showUntaggedOnly && !folder.getChildFqns().isEmpty();
        }

        for (String childFqn : folder.getChildFqns()) {
            // In untagged mode the index contains the objects to exclude.
            if (matchesFqnOrChildInSet(childFqn, projectFqns) != showUntaggedOnly) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if an FQN or any of its descendants is in the given set.
     * For example, if set contains "Catalog.X.Attribute.Y" and fqn is "Catalog.X",
     * this returns true.
     */
    boolean matchesFqnOrChildInSet(String fqn, Set<String> fqnSet) {
        // Direct match
        if (fqnSet.contains(fqn)) {
            return true;
        }

        // Check if any matching FQN is a child of this FQN
        String prefix = fqn + ".";
        for (String matchingFqn : fqnSet) {
            if (matchingFqn.startsWith(prefix)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Gets matching FQNs for a specific project.
     *
     * @param project the project (can be null)
     * @return the set of matching FQNs for this project, or empty set if none
     */
    Set<String> getMatchingFqnsForProject(IProject project) {
        IProject effectiveProject = project != null ? project : currentFilterProject;
        if (effectiveProject == null) {
            // If no project specified and no current filter project, return combined set
            return matchingFqns;
        }
        return matchingFqnsByProject.getOrDefault(effectiveProject, java.util.Collections.emptySet());
    }

    /**
     * Gets matching FQNs for the current filter project context.
     * Uses currentFilterProject if set, otherwise returns combined set.
     *
     * @return the set of matching FQNs for current context
     */
    Set<String> getCurrentMatchingFqns() {
        return getMatchingFqnsForProject(currentFilterProject);
    }

    boolean matchesFqnOrParentInProject(String fqn, IProject project) {
        Set<String> projectFqns = getMatchingFqnsForProject(project);
        // The untagged index holds exclusions. Parents remain visible to allow child filtering.
        return showUntaggedOnly ? !projectFqns.contains(fqn) : matchesFqnOrChildInSet(fqn, projectFqns);
    }
}
