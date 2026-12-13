/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.viewers.IStructuredSelection;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/** Project-specific selections and aggregate tag counts for the menu. */
final class TagMenuSelection
{
    private TagMenuSelection() { }

    /**
     * Groups the selected metadata objects by their owning project, keeping only the
     * elements that resolve to both a project and an FQN.
     */
    static Map<IProject, List<String>> collectObjectsByProject(IStructuredSelection structuredSelection) {
        Map<IProject, List<String>> objectsByProject = new HashMap<>();
        for (Iterator<?> it = structuredSelection.iterator(); it.hasNext();) {
            Object element = it.next();
            EObject eObject = NavigatorObjects.extractMdObject(element);
            if (eObject == null) {
                continue;
            }

            IProject project = NavigatorObjects.extractProject(eObject);
            String fqn = NavigatorObjects.extractFqn(eObject);

            if (project != null && fqn != null) {
                objectsByProject.computeIfAbsent(project, k -> new ArrayList<>()).add(fqn);
            }
        }
        return objectsByProject;
    }

    /**
     * Builds the union of tags across all projects, tracking each tag's assignment counts
     * (assigned/total) and minimum hotkey index for the menu.
     */
    static Map<String, TagState> buildTagStates(TagService tagService, Map<IProject, List<String>> objectsByProject) {
        Map<String, TagState> tagStates = new HashMap<>();

        for (Map.Entry<IProject, List<String>> entry : objectsByProject.entrySet()) {
            IProject project = entry.getKey();
            List<String> fqns = entry.getValue();

            List<Tag> projectTags = tagService.getTags(project);

            for (int tagIndex = 0; tagIndex < projectTags.size(); tagIndex++) {
                Tag tag = projectTags.get(tagIndex);
                String tagName = tag.getName();
                TagState state = tagStates.computeIfAbsent(tagName,
                    k -> new TagState(tag.getColor()));

                state.addProject(tagIndex, tagService, project, fqns, tagName);
            }
        }
        return tagStates;
    }

    /**
     * State for tracking tag assignment across multiple objects.
     */
    static final class TagState {
        final String color;
        int assignedCount = 0;  // How many objects have this tag
        int totalCount = 0;     // Total objects in projects that have this tag
        int hotkeyIndex = -1;   // Storage index (1-10), -1 if not in first 10

        TagState(String color) {
            this.color = color;
        }

        private void addProject(int tagIndex, TagService tagService, IProject project, List<String> fqns, String tagName) {
            // Track the minimum storage index (for hotkey display)
            // Use 1-based index (1-10), convert 10 to 0 for display
            int hotkeyIndex = tagIndex + 1;
            if (hotkeyIndex <= 10 && (this.hotkeyIndex == -1 || hotkeyIndex < this.hotkeyIndex)) {
                this.hotkeyIndex = hotkeyIndex;
            }

            for (String fqn : fqns) {
                Set<Tag> assignedTags = tagService.getObjectTags(project, fqn);
                boolean hasTag = assignedTags.stream()
                    .anyMatch(t -> t.getName().equals(tagName));
                if (hasTag) {
                    assignedCount++;
                }
                totalCount++;
            }
        }
    }
}
