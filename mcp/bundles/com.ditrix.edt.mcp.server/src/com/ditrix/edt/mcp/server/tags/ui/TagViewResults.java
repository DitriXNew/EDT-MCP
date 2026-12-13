/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/** Results table for the tag filter view. */
final class TagViewResults
{
    private TableViewer resultsViewer;
    // Filtered results with project info
    private List<ObjectEntry> filteredObjects = new ArrayList<>();
    /**
     * Wrapper for result objects with project info.
     */
    record ObjectEntry(IProject project, String fqn, Set<Tag> tags) {}

    void create(Composite parent, TagViewSearch search, Runnable refreshTagsTree, Runnable updateFilteredResults) {
        Group group = new Group(parent, SWT.NONE);
        group.setText(Messages.TagFilterView_MatchingObjects);
        GridLayout layout = new GridLayout(2, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        group.setLayout(layout);

        search.create(group, refreshTagsTree, updateFilteredResults);
        // Table (MULTI allows multiple selection)
        Table table = new Table(group, SWT.BORDER | SWT.V_SCROLL | SWT.FULL_SELECTION | SWT.MULTI);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        GridData tableData = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
        table.setLayoutData(tableData);

        resultsViewer = new TableViewer(table);
        resultsViewer.setContentProvider(ArrayContentProvider.getInstance());

        // Project column
        TableViewerColumn projectColumn = new TableViewerColumn(resultsViewer, SWT.NONE);
        projectColumn.getColumn().setText(Messages.TagFilterView_ColumnProject);
        projectColumn.getColumn().setWidth(100);
        projectColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                if (element instanceof ObjectEntry entry) {
                    return entry.project().getName();
                }
                return "";
            }

            @Override
            public Image getImage(Object element) {
                if (element instanceof ObjectEntry) {
                    return PlatformUI.getWorkbench().getSharedImages()
                        .getImage(IDE.SharedImages.IMG_OBJ_PROJECT);
                }
                return null;
            }
        });

        // FQN column - wider to show full paths, with icon
        TableViewerColumn fqnColumn = new TableViewerColumn(resultsViewer, SWT.NONE);
        fqnColumn.getColumn().setText(Messages.TagFilterView_ColumnObject);
        fqnColumn.getColumn().setWidth(350);
        fqnColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                if (element instanceof ObjectEntry entry) {
                    return TagObjectPresentation.simplifyFqn(entry.fqn());
                }
                return element.toString();
            }

            @Override
            public Image getImage(Object element) {
                if (element instanceof ObjectEntry entry) {
                    return TagObjectPresentation.getObjectIcon(entry.fqn());
                }
                return null;
            }
        });

        // Tags column
        TableViewerColumn tagsColumn = new TableViewerColumn(resultsViewer, SWT.NONE);
        tagsColumn.getColumn().setText(Messages.TagFilterView_ColumnTags);
        tagsColumn.getColumn().setWidth(150);
        tagsColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                if (element instanceof ObjectEntry entry) {
                    return entry.tags().stream()
                        .map(Tag::getName)
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("");
                }
                return "";
            }
        });

        // Double-click to navigate to object
        resultsViewer.addDoubleClickListener(event -> {
            IStructuredSelection selection = resultsViewer.getStructuredSelection();
            if (!selection.isEmpty() && selection.getFirstElement() instanceof ObjectEntry entry) {
                TagObjectPresentation.navigateToObject(entry.project(), entry.fqn());
            }
        });

        // Context menu
        new TagResultMenu(resultsViewer, filteredObjects);
    }

    int updateFilteredResults(Map<IProject, Set<String>> selectedTagsByProject, TagService tagService,
            TagViewSearch search) {
        filteredObjects.clear();

        // Check if any tags are selected across all projects
        boolean hasSelection = selectedTagsByProject.values().stream()
            .anyMatch(tags -> !tags.isEmpty());

        if (!hasSelection) {
            resultsViewer.setInput(filteredObjects);
            return filteredObjects.size();
        }

        // Iterate over all projects with selected tags (OR logic)
        for (Map.Entry<IProject, Set<String>> entry : selectedTagsByProject.entrySet()) {
            IProject project = entry.getKey();
            Set<String> selectedTags = entry.getValue();

            if (selectedTags.isEmpty()) {
                continue;
            }

            // Find objects that have ANY of the selected tags for this project
            Map<String, Set<Tag>> matches = tagService.findObjectsByTags(project, selectedTags);

            // Apply search filter and add to results
            for (Map.Entry<String, Set<Tag>> match : matches.entrySet()) {
                String fqn = match.getKey();
                if (search.matchesSearch(fqn)) {
                    filteredObjects.add(new ObjectEntry(project, fqn, match.getValue()));
                }
            }
        }

        // Sort by project name, then by FQN
        filteredObjects.sort((a, b) -> {
            int projectCompare = a.project().getName().compareTo(b.project().getName());
            if (projectCompare != 0) {
                return projectCompare;
            }
            return a.fqn().compareTo(b.fqn());
        });

        resultsViewer.setInput(filteredObjects);
        return filteredObjects.size();
    }
}
