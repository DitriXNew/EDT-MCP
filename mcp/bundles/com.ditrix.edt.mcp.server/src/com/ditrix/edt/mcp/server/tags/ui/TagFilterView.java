/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.core.resources.IProject;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.resource.ResourceManager;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.TagService.ITagChangeListener;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;

/**
 * View for filtering and browsing metadata objects by tags.
 */
public class TagFilterView extends ViewPart implements ITagChangeListener {
    /** The view ID as defined in plugin.xml */
    public static final String ID = "com.ditrix.edt.mcp.server.tags.filterView";

    private TagService tagService;
    private TagViewTree tree;
    private final TagViewResults results = new TagViewResults();
    private TagViewSearch search;

    @Override
    public void createPartControl(Composite parent) {
        tagService = TagService.getInstance();
        tagService.addTagChangeListener(this);
        IV8ProjectManager v8ProjectManager = EdtAccess.projects().getV8ProjectManager();

        // Create resource manager tied to parent lifecycle
        ResourceManager resourceManager = new LocalResourceManager(TagColorIconFactory.getJFaceResources(), parent);

        parent.setLayout(new FillLayout());

        SashForm sashForm = new SashForm(parent, SWT.HORIZONTAL);

        // Left panel - Tags tree
        search = new TagViewSearch(tagService, () -> tree.refreshCounts());
        tree = new TagViewTree(tagService, v8ProjectManager, resourceManager, search);
        tree.create(sashForm, this::refreshTagsTree, this::updateFilteredResults, this::openTagsYamlFile);
        results.create(sashForm, search, this::refreshTagsTree, this::updateFilteredResults);
        sashForm.setWeights(30, 70);

        // Initial data load
        refreshTagsTree();
    }

    private void refreshTagsTree() {
        if (tree != null) {
            tree.refreshTagsTree(this::updateFilteredResults);
        }
    }

    private void updateFilteredResults() {
        int count = results.updateFilteredResults(tree.selection(), tagService, search);
        setPartName(NLS.bind(Messages.TagFilterView_PartName, count));
    }

    /**
     * Open the tags YAML file in an editor.
     *
     * @param project the project to open YAML file for
     */
    private void openTagsYamlFile(IProject project) {
        if (project == null) {
            return;
        }

        try {
            org.eclipse.core.resources.IFile yamlFile = project.getFile(
                new org.eclipse.core.runtime.Path(".settings/metadata-tags.yaml"));

            if (yamlFile.exists()) {
                org.eclipse.ui.IWorkbenchPage page =
                    org.eclipse.ui.PlatformUI.getWorkbench()
                        .getActiveWorkbenchWindow()
                        .getActivePage();
                org.eclipse.ui.ide.IDE.openEditor(page, yamlFile);
            } else {
                // Show message that file doesn't exist
                org.eclipse.jface.dialogs.MessageDialog.openInformation(
                    getSite().getShell(),
                    Messages.TagFilterView_TagsFileDialogTitle,
                    NLS.bind(Messages.TagFilterView_TagsFileMissingMessage, yamlFile.getFullPath()));
            }
        } catch (Exception e) {
            Log.error("Failed to open tags YAML file", e);
        }
    }

    @Override
    public void setFocus() {
        if (tree != null) {
            tree.setFocus();
        }
    }

    @Override
    public void dispose() {
        tagService.removeTagChangeListener(this);
        // ResourceManager is tied to parent lifecycle
        super.dispose();
    }

    @Override
    public void onTagsChanged(IProject project) {
        Display.getDefault().asyncExec(() -> refreshTagsTree());
    }

    @Override
    public void onAssignmentsChanged(IProject project, String objectFqn) {
        Display.getDefault().asyncExec(() -> {
            // Refresh if any project with selected tags changed
            if (tree != null && tree.selection().containsKey(project)) {
                updateFilteredResults();
            }
        });
    }
}
