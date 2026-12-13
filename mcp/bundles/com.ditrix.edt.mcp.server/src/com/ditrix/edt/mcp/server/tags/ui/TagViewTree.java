/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TreeViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.ResourceManager;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.tags.TagService;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.tags.ui.TagTreeChecks.TagEntry;
import java.util.function.Consumer;

/** Project and tag tree in the tag filter view. */
final class TagViewTree
{
    /** Size of color icons for tags */
    private static final int COLOR_ICON_SIZE = 16;

    private TagService tagService;
    private IV8ProjectManager v8ProjectManager;

    // Tree viewer with projects and tags
    private CheckboxTreeViewer tagsTreeViewer;
    // ResourceManager for image lifecycle
    private ResourceManager resourceManager;
    private TagTreeChecks checks;
    private TagViewSearch search;

    TagViewTree(TagService tagService, IV8ProjectManager v8ProjectManager, ResourceManager resourceManager,
            TagViewSearch search) {
        this.tagService = tagService;
        this.v8ProjectManager = v8ProjectManager;
        this.resourceManager = resourceManager;
        this.search = search;
    }

    Map<IProject, Set<String>> selection() {
        return checks.selection();
    }

    void refreshCounts() {
        if (tagsTreeViewer != null && !tagsTreeViewer.getControl().isDisposed()) {
            tagsTreeViewer.refresh();
        }
    }

    void create(Composite parent, Runnable refreshTagsTree, Runnable updateFilteredResults, Consumer<IProject> openFile) {
        Group group = new Group(parent, SWT.NONE);
        group.setText(Messages.TagFilterView_FilterByTags);
        GridLayout layout = new GridLayout(3, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        group.setLayout(layout);

        // Load icons
        ImageDescriptor refreshIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/restart.png");
        ImageDescriptor selectAllIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/check_all.png");
        ImageDescriptor deselectAllIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/uncheck_all.png");

        // Buttons row - Select All and Deselect All as icon-only buttons
        Button selectAllBtn = new Button(group, SWT.PUSH);
        selectAllBtn.setToolTipText(Messages.TagFilterView_SelectAllTagsTooltip);
        if (selectAllIcon != null) {
            selectAllBtn.setImage(selectAllIcon.createImage());
        }
        selectAllBtn.addSelectionListener(new org.eclipse.swt.events.SelectionAdapter() {
            @Override
            public void widgetSelected(org.eclipse.swt.events.SelectionEvent e) {
                checks.selectAllTags(true);
            }
        });

        Button deselectAllBtn = new Button(group, SWT.PUSH);
        deselectAllBtn.setToolTipText(Messages.TagFilterView_DeselectAllTagsTooltip);
        if (deselectAllIcon != null) {
            deselectAllBtn.setImage(deselectAllIcon.createImage());
        }
        deselectAllBtn.addSelectionListener(new org.eclipse.swt.events.SelectionAdapter() {
            @Override
            public void widgetSelected(org.eclipse.swt.events.SelectionEvent e) {
                checks.selectAllTags(false);
            }
        });

        // Refresh button aligned to the right
        Button refreshBtn = new Button(group, SWT.PUSH);
        refreshBtn.setToolTipText(Messages.TagFilterView_RefreshTooltip);
        if (refreshIcon != null) {
            refreshBtn.setImage(refreshIcon.createImage());
        }
        GridData refreshData = new GridData(SWT.RIGHT, SWT.CENTER, true, false);
        refreshBtn.setLayoutData(refreshData);
        refreshBtn.addSelectionListener(new org.eclipse.swt.events.SelectionAdapter() {
            @Override
            public void widgetSelected(org.eclipse.swt.events.SelectionEvent e) {
                refreshTagsTree.run();
            }
        });

        // Tree with checkboxes
        Tree tree = new Tree(group, SWT.CHECK | SWT.BORDER | SWT.V_SCROLL | SWT.FULL_SELECTION);
        tree.setHeaderVisible(true);
        GridData treeData = new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1);
        tree.setLayoutData(treeData);

        tagsTreeViewer = new CheckboxTreeViewer(tree);
        checks = new TagTreeChecks(tagService, v8ProjectManager, tagsTreeViewer, updateFilteredResults);
        tagsTreeViewer.setContentProvider(new TagTreeContentProvider(tagService, v8ProjectManager, search));

        // Name column with project/tag icons
        TreeViewerColumn nameColumn = new TreeViewerColumn(tagsTreeViewer, SWT.NONE);
        nameColumn.getColumn().setText(Messages.TagFilterView_ColumnProjectTag);
        nameColumn.getColumn().setWidth(200);
        nameColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                if (element instanceof IProject project) {
                    return project.getName();
                } else if (element instanceof TagEntry entry) {
                    return entry.tag().getName();
                }
                return "";
            }

            @Override
            public Image getImage(Object element) {
                if (element instanceof IProject) {
                    return PlatformUI.getWorkbench().getSharedImages()
                        .getImage(IDE.SharedImages.IMG_OBJ_PROJECT);
                } else if (element instanceof TagEntry entry) {
                    return createColorIcon(entry.tag().getColor());
                }
                return null;
            }
        });

        // Count column
        TreeViewerColumn countColumn = new TreeViewerColumn(tagsTreeViewer, SWT.NONE);
        countColumn.getColumn().setText(Messages.TagFilterView_ColumnCount);
        countColumn.getColumn().setWidth(80);
        countColumn.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return search.countColumnText(element);
            }
        });

        // Context menu for projects (Open YAML)
        TagTreeMenu.attach(tree, tagsTreeViewer, openFile);

        // Handle checkbox changes
        tagsTreeViewer.addCheckStateListener(event ->
            checks.handleCheckStateChanged(event.getElement(), event.getChecked()));

        // Set input
        tagsTreeViewer.setInput(ResourcesPlugin.getWorkspace().getRoot());
        tagsTreeViewer.expandAll();
    }

    /**
     * Refresh the tags tree.
     */
    void refreshTagsTree(Runnable updateFilteredResults) {
        if (tagsTreeViewer == null || tagsTreeViewer.getControl().isDisposed()) {
            return;
        }

        tagsTreeViewer.setInput(ResourcesPlugin.getWorkspace().getRoot());
        tagsTreeViewer.expandAll();

        // Restore checked state
        checks.restoreCheckedState();

        updateFilteredResults.run();
    }

    private Image createColorIcon(String hexColor) {
        return resourceManager.get(TagColorIconFactory.getColorIcon(hexColor, COLOR_ICON_SIZE));
    }

    void setFocus() {
        if (tagsTreeViewer != null && !tagsTreeViewer.getControl().isDisposed()) {
            tagsTreeViewer.getControl().setFocus();
        }
    }
}
