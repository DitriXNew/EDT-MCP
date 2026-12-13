/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.resource.ResourceManager;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.TreeViewerColumn;
import org.eclipse.jface.viewers.ViewerFilter;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/** Content, labels and search matching for the tag filter tree. */
final class FilterTagColumns
{
    private final TagService tagService;
    private final IV8ProjectManager v8ProjectManager;
    private ResourceManager resourceManager;
    // Search filter
    String searchPattern = "";

    FilterTagColumns(TagService tagService, IV8ProjectManager v8ProjectManager) {
        this.tagService = tagService;
        this.v8ProjectManager = v8ProjectManager;
    }

    void configure(CheckboxTreeViewer treeViewer, ResourceManager resourceManager) {
        this.resourceManager = resourceManager;
        treeViewer.setContentProvider(new TagTreeContentProvider());

        // Name column
        TreeViewerColumn nameColumn = new TreeViewerColumn(treeViewer, SWT.NONE);
        nameColumn.getColumn().setText(Messages.FilterByTagDialog_ColumnName);
        nameColumn.getColumn().setWidth(180);
        nameColumn.setLabelProvider(new TagNameLabelProvider());

        // Description column
        TreeViewerColumn descColumn = new TreeViewerColumn(treeViewer, SWT.NONE);
        descColumn.getColumn().setText(Messages.FilterByTagDialog_ColumnDescription);
        descColumn.getColumn().setWidth(200);
        descColumn.setLabelProvider(new TagDescriptionLabelProvider());

        treeViewer.addFilter(new TagSearchViewerFilter());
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
     * Content provider for the tag tree.
     */
    private class TagTreeContentProvider implements ITreeContentProvider {
        @Override
        public Object[] getElements(Object inputElement) {
            if (inputElement instanceof IWorkspaceRoot root) {
                List<IProject> projects = new ArrayList<>();
                for (IProject project : root.getProjects()) { // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
                    if (!project.isOpen()) continue;
                    IV8Project v8Project = v8ProjectManager.getProject(project);
                    if (v8Project == null) continue;

                    // Only show projects that have tags
                    List<Tag> tags = tagService.getTags(project);
                    if (!tags.isEmpty()) {
                        projects.add(project);
                    }
                }
                return projects.toArray();
            }
            return new Object[0];
        }

        @Override
        public Object[] getChildren(Object parentElement) {
            if (parentElement instanceof IProject project) {
                List<Tag> tags = tagService.getTags(project);
                List<TagEntry> entries = new ArrayList<>();
                for (Tag tag : tags) {
                    entries.add(new TagEntry(project, tag));
                }
                return entries.toArray();
            }
            return new Object[0];
        }

        @Override
        public Object getParent(Object element) {
            if (element instanceof TagEntry tagEntry) {
                return tagEntry.project;
            }
            if (element instanceof IProject) {
                return ResourcesPlugin.getWorkspace().getRoot();
            }
            return null;
        }

        @Override
        public boolean hasChildren(Object element) {
            if (element instanceof IProject project) {
                return !tagService.getTags(project).isEmpty();
            }
            return false;
        }
    }

    /**
     * Label provider for Name column.
     * Shows project icon for projects, color icon for tags.
     */
    private class TagNameLabelProvider extends ColumnLabelProvider {
        @Override
        public String getText(Object element) {
            if (element instanceof IProject project) {
                return project.getName();
            }
            if (element instanceof TagEntry tagEntry) {
                return tagEntry.tag.getName();
            }
            return "";
        }

        @Override
        public Image getImage(Object element) {
            if (element instanceof IProject) {
                return PlatformUI.getWorkbench().getSharedImages()
                    .getImage(IDE.SharedImages.IMG_OBJ_PROJECT);
            }
            if (element instanceof TagEntry tagEntry) {
                return resourceManager.get(TagColorIconFactory.getColorIcon(tagEntry.tag.getColor(), 12));
            }
            return null;
        }
    }

    /**
     * Label provider for Description column.
     */
    private class TagDescriptionLabelProvider extends ColumnLabelProvider {
        @Override
        public String getText(Object element) {
            if (element instanceof TagEntry tagEntry) {
                String description = tagEntry.tag.getDescription();
                return description != null ? description : "";
            }
            return "";
        }
    }

    /**
     * Filter for searching tags by name or description.
     */
    private class TagSearchViewerFilter extends ViewerFilter {
        @Override
        public boolean select(org.eclipse.jface.viewers.Viewer viewer, Object parentElement, Object element) {
            if (searchPattern.isEmpty()) {
                return true;
            }

            if (element instanceof IProject project) {
                // Show project if any of its tags match
                List<Tag> tags = tagService.getTags(project);
                for (Tag tag : tags) {
                    if (matchesSearch(tag)) {
                        return true;
                    }
                }
                return false;
            }

            if (element instanceof TagEntry tagEntry) {
                return matchesSearch(tagEntry.tag);
            }

            return true;
        }

        private boolean matchesSearch(Tag tag) {
            if (tag.getName().toLowerCase(Locale.ROOT).contains(searchPattern)) {
                return true;
            }
            String description = tag.getDescription();
            return description != null && description.toLowerCase(Locale.ROOT).contains(searchPattern);
        }
    }
}
