/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.Locale;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.resource.ResourceManager;
import org.eclipse.jface.viewers.CheckStateChangedEvent;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Tree;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com.ditrix.edt.mcp.server.tags.ui.FilterTagColumns.TagEntry;

/** Project and tag check states in the Navigator filter dialog. */
final class FilterTagTree
{
    private CheckboxTreeViewer treeViewer;
    private final TagService tagService;
    private final IV8ProjectManager v8ProjectManager;
    private final FilterTagColumns columns;

    FilterTagTree(IV8ProjectManager v8ProjectManager) {
        this.tagService = TagService.getInstance();
        this.v8ProjectManager = v8ProjectManager;
        this.columns = new FilterTagColumns(tagService, v8ProjectManager);
    }

    void create(Composite container, ResourceManager resourceManager, Map<IProject, Set<Tag>> selectedTags) {
        // Tree viewer with checkboxes and columns
        Tree tree = new Tree(container, SWT.BORDER | SWT.H_SCROLL | SWT.V_SCROLL | SWT.CHECK | SWT.FULL_SELECTION);
        tree.setHeaderVisible(true);
        tree.setLinesVisible(true);
        GridDataFactory.fillDefaults().grab(true, true).hint(SWT.DEFAULT, 300).applyTo(tree);

        treeViewer = new CheckboxTreeViewer(tree);
        columns.configure(treeViewer, resourceManager);
        treeViewer.setInput(ResourcesPlugin.getWorkspace().getRoot());

        applyInitialSelection(selectedTags);
        treeViewer.addCheckStateListener(this::handleCheckStateChange);
        // Context menu for editing tags
        FilterTagMenu.attach(tree, treeViewer, tagService);

        // Expand all
        treeViewer.expandAll();

    }

    void setEnabled(boolean enabled) {
        treeViewer.getTree().setEnabled(enabled);
    }

    void search(String text) {
        columns.searchPattern = text.toLowerCase(Locale.ROOT).trim();
        treeViewer.refresh();
        if (!columns.searchPattern.isEmpty()) {
            treeViewer.expandAll();
        }
    }

    private void applyInitialSelection(Map<IProject, Set<Tag>> selectedTags) {
        for (Map.Entry<IProject, Set<Tag>> entry : selectedTags.entrySet()) {
            for (Tag tag : entry.getValue()) {
                TagEntry tagEntry = new TagEntry(entry.getKey(), tag);
                treeViewer.setChecked(tagEntry, true);
            }
            // Update project grayed state
            updateProjectCheckState(entry.getKey());
        }
    }

    private void handleCheckStateChange(CheckStateChangedEvent event) {
        Object element = event.getElement();
        boolean checked = event.getChecked();

        if (element instanceof IProject project) {
            // Check/uncheck all tags in this project
            List<Tag> tags = tagService.getTags(project);
            for (Tag tag : tags) {
                TagEntry tagEntry = new TagEntry(project, tag);
                treeViewer.setChecked(tagEntry, checked);
            }
            treeViewer.setGrayed(project, false);
        } else if (element instanceof TagEntry tagEntry) {
            // Update parent project grayed state
            updateProjectCheckState(tagEntry.project());
        }
    }

    private void updateProjectCheckState(IProject project) {
        List<Tag> tags = tagService.getTags(project);
        if (tags.isEmpty()) {
            treeViewer.setChecked(project, false);
            treeViewer.setGrayed(project, false);
            return;
        }

        int checkedCount = 0;
        for (Tag tag : tags) {
            TagEntry tagEntry = new TagEntry(project, tag);
            if (treeViewer.getChecked(tagEntry)) {
                checkedCount++;
            }
        }

        if (checkedCount == 0) {
            treeViewer.setChecked(project, false);
            treeViewer.setGrayed(project, false);
        } else if (checkedCount == tags.size()) {
            treeViewer.setChecked(project, true);
            treeViewer.setGrayed(project, false);
        } else {
            treeViewer.setChecked(project, true);
            treeViewer.setGrayed(project, true);
        }
    }

    void selectAll(boolean select) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        for (IProject project : root.getProjects()) { // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            if (!project.isOpen()) continue;
            IV8Project v8Project = v8ProjectManager.getProject(project);
            if (v8Project == null) continue;

            treeViewer.setChecked(project, select);
            treeViewer.setGrayed(project, false);

            List<Tag> tags = tagService.getTags(project);
            for (Tag tag : tags) {
                TagEntry tagEntry = new TagEntry(project, tag);
                treeViewer.setChecked(tagEntry, select);
            }
        }
    }

    void collectSelectedTags(Map<IProject, Set<Tag>> selectedTags) {
        selectedTags.clear();

        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        for (IProject project : root.getProjects()) { // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            if (!project.isOpen()) continue;
            IV8Project v8Project = v8ProjectManager.getProject(project);
            if (v8Project == null) continue;

            List<Tag> tags = tagService.getTags(project);
            Set<Tag> selected = new HashSet<>();

            for (Tag tag : tags) {
                TagEntry tagEntry = new TagEntry(project, tag);
                if (treeViewer.getChecked(tagEntry) && !treeViewer.getGrayed(tagEntry)) {
                    selected.add(tag);
                }
            }

            if (!selected.isEmpty()) {
                selectedTags.put(project, selected);
            }
        }
    }
}
