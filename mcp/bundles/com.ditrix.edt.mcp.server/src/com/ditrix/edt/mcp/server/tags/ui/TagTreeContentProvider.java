/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.jface.viewers.ITreeContentProvider;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.tags.ui.TagTreeChecks.TagEntry;

/** Open EDT projects with their visible tags. */
final class TagTreeContentProvider implements ITreeContentProvider
{
    private final TagService tagService;
    private final IV8ProjectManager v8ProjectManager;
    private final TagViewSearch search;

    TagTreeContentProvider(TagService tagService, IV8ProjectManager v8ProjectManager, TagViewSearch search) {
        this.tagService = tagService;
        this.v8ProjectManager = v8ProjectManager;
        this.search = search;
    }

    @Override
    public Object[] getElements(Object inputElement) {
        if (inputElement instanceof IWorkspaceRoot root) {
            List<IProject> result = new ArrayList<>();
            for (IProject project : root.getProjects()) {
                if (isElementProject(project)) {
                    result.add(project);
                }
            }
            return result.toArray();
        }
        return new Object[0];
    }

    /**
     * Whether an open EDT project should appear as a top-level tree element.
     */
    private boolean isElementProject(IProject project) {
        if (!project.isOpen()) {
            return false;
        }
        // Check if it's an EDT project
        if (v8ProjectManager != null) {
            return v8ProjectManager.getProject(project) != null;
        }
        return true;
    }

    @Override
    public Object[] getChildren(Object parentElement) {
        if (parentElement instanceof IProject project) {
            List<Tag> tags = tagService.getTags(project);

            // Check if we should hide empty tags
            boolean hideEmptyTags = search.hideEmptyTags();

            return tags.stream()
                .map(tag -> new TagEntry(project, tag))
                .filter(entry -> {
                    if (!hideEmptyTags) {
                        return true;
                    }
                    // Count matching objects for this tag
                    int count = search.countMatchingObjects(entry);
                    return count > 0;
                })
                .toArray();
        }
        return new Object[0];
    }

    @Override
    public Object getParent(Object element) {
        if (element instanceof TagEntry entry) {
            return entry.project();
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
