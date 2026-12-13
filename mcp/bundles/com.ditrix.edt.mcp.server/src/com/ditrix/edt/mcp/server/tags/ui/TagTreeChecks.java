/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.viewers.CheckboxTreeViewer;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;

/** Keeps tag checkbox states, project check marks and the filter selection in sync. */
final class TagTreeChecks
{
    private final TagService tagService;
    private final IV8ProjectManager v8ProjectManager;
    // Tree viewer with projects and tags
    private final CheckboxTreeViewer tagsTreeViewer;
    // Selected tags per project (for filtering)
    private final Map<IProject, Set<String>> selectedTagsByProject = new HashMap<>();
    private final Runnable updateFilteredResults;

    TagTreeChecks(TagService tagService, IV8ProjectManager v8ProjectManager, CheckboxTreeViewer tagsTreeViewer,
            Runnable updateFilteredResults) {
        this.tagService = tagService;
        this.v8ProjectManager = v8ProjectManager;
        this.tagsTreeViewer = tagsTreeViewer;
        this.updateFilteredResults = updateFilteredResults;
    }

    Map<IProject, Set<String>> selection() {
        return selectedTagsByProject;
    }

    /**
     * Handles a checkbox state change in the tags tree, then refreshes the
     * filtered results. Runs on the UI thread (invoked from the check-state
     * listener).
     */
    void handleCheckStateChanged(Object element, boolean checked) {
        if (element instanceof IProject project) {
            applyProjectCheck(project, checked);
        } else if (element instanceof TagEntry entry) {
            applyTagEntryCheck(entry, checked);
        }

        updateFilteredResults.run();
    }

    /**
     * Checks or unchecks all tags of a project and resets its grayed state.
     */
    private void applyProjectCheck(IProject project, boolean checked) {
        // Check/uncheck all tags in this project
        List<Tag> tags = tagService.getTags(project);
        Set<String> projectTags = selectedTagsByProject.computeIfAbsent(project, p -> new HashSet<>());

        if (checked) {
            for (Tag tag : tags) {
                projectTags.add(tag.getName());
                tagsTreeViewer.setChecked(new TagEntry(project, tag), true);
            }
        } else {
            projectTags.clear();
            for (Tag tag : tags) {
                tagsTreeViewer.setChecked(new TagEntry(project, tag), false);
            }
        }
        // Reset grayed state when explicitly checking/unchecking project
        tagsTreeViewer.setGrayed(project, false);
    }

    /**
     * Checks or unchecks a single tag entry and updates its parent project's
     * checkbox state.
     */
    private void applyTagEntryCheck(TagEntry entry, boolean checked) {
        Set<String> projectTags = selectedTagsByProject.computeIfAbsent(entry.project(), p -> new HashSet<>());
        if (checked) {
            projectTags.add(entry.tag().getName());
        } else {
            projectTags.remove(entry.tag().getName());
        }
        // Update parent project checkbox state
        updateProjectCheckState(entry.project());
    }

    /**
     * Create context menu for the tags tree.
     */
    private void updateProjectCheckState(IProject project) {
        List<Tag> tags = tagService.getTags(project);
        Set<String> selectedTags = selectedTagsByProject.getOrDefault(project, new HashSet<>());

        int checkedCount = 0;
        for (Tag tag : tags) {
            if (selectedTags.contains(tag.getName())) {
                checkedCount++;
            }
        }

        if (checkedCount == 0) {
            tagsTreeViewer.setChecked(project, false);
            tagsTreeViewer.setGrayed(project, false);
        } else if (checkedCount == tags.size()) {
            tagsTreeViewer.setChecked(project, true);
            tagsTreeViewer.setGrayed(project, false);
        } else {
            tagsTreeViewer.setChecked(project, true);
            tagsTreeViewer.setGrayed(project, true);
        }
    }

    /**
     * Select or deselect all tags.
     */
    void selectAllTags(boolean select) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        for (IProject project : root.getProjects()) { // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            if (!project.isOpen()) continue;
            if (v8ProjectManager != null) {
                IV8Project v8Project = v8ProjectManager.getProject(project);
                if (v8Project == null) continue;
            }

            List<Tag> tags = tagService.getTags(project);
            Set<String> projectTags = selectedTagsByProject.computeIfAbsent(project, p -> new HashSet<>());

            applyTagSelection(project, tags, projectTags, select);
        }
        updateFilteredResults.run();
    }

    /**
     * Apply the select/deselect state to one project's tags and its checkbox.
     */
    private void applyTagSelection(IProject project, List<Tag> tags, Set<String> projectTags, boolean select) {
        if (select) {
            for (Tag tag : tags) {
                projectTags.add(tag.getName());
                tagsTreeViewer.setChecked(new TagEntry(project, tag), true);
            }
            tagsTreeViewer.setChecked(project, true);
            tagsTreeViewer.setGrayed(project, false);
        } else {
            projectTags.clear();
            for (Tag tag : tags) {
                tagsTreeViewer.setChecked(new TagEntry(project, tag), false);
            }
            tagsTreeViewer.setChecked(project, false);
            tagsTreeViewer.setGrayed(project, false);
        }
    }

    /**
     * Wrapper class for tag entries in the tree.
     *
     * <p>Uses record auto-generated equals/hashCode since Tag class
     * already implements proper equality based on tag name.</p>
     */
    record TagEntry(IProject project, Tag tag) {
    }

    /**
     * Restore checked state from selectedTagsByProject map.
     */
    void restoreCheckedState() {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        for (IProject project : root.getProjects()) { // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            if (!project.isOpen()) continue;
            if (v8ProjectManager != null) {
                IV8Project v8Project = v8ProjectManager.getProject(project);
                if (v8Project == null) continue;
            }

            Set<String> selectedTags = selectedTagsByProject.getOrDefault(project, new HashSet<>());
            List<Tag> tags = tagService.getTags(project);

            for (Tag tag : tags) {
                TagEntry entry = new TagEntry(project, tag);
                tagsTreeViewer.setChecked(entry, selectedTags.contains(tag.getName()));
            }

            updateProjectCheckState(project);
        }
    }
}
