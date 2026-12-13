/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.core.resources.IProject;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Text;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com.ditrix.edt.mcp.server.tags.ui.TagTreeChecks.TagEntry;

/** Regex search and hide-empty setting shared by the tree and results table. */
final class TagViewSearch
{
    /** Placeholder/tooltip text for the search field */
    private static final String SEARCH_REGEX_HINT = Messages.TagFilterView_SearchRegexHint;

    /** Search filter text */
    private Text searchText;

    /** Current search pattern (regex) */
    private Pattern searchPattern;

    /** Search all tags checkbox */
    private Button searchAllTagsCheckbox;

    private final TagService tagService;
    private final Runnable refreshCounts;

    TagViewSearch(TagService tagService, Runnable refreshCounts) {
        this.tagService = tagService;
        this.refreshCounts = refreshCounts;
    }

    boolean hideEmptyTags() {
        return searchAllTagsCheckbox != null && searchAllTagsCheckbox.getSelection();
    }

    void create(Group group, Runnable refreshTagsTree, Runnable updateFilteredResults) {
        // Search field
        searchText = new Text(group, SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        searchText.setMessage(SEARCH_REGEX_HINT);
        GridData searchData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        searchText.setLayoutData(searchData);
        searchText.addModifyListener(e -> {
            updateSearchPattern(refreshTagsTree);
            updateFilteredResults.run();
        });

        // Checkbox to hide tags with no matching objects when search filter is applied
        searchAllTagsCheckbox = new Button(group, SWT.CHECK);
        searchAllTagsCheckbox.setText(Messages.TagFilterView_HideEmptyTags);
        searchAllTagsCheckbox.setToolTipText(Messages.TagFilterView_HideEmptyTagsTooltip);
        searchAllTagsCheckbox.addSelectionListener(new org.eclipse.swt.events.SelectionAdapter() {
            @Override
            public void widgetSelected(org.eclipse.swt.events.SelectionEvent e) {
                refreshTagsTree.run();
            }
        });

    }

    /**
     * Update the search pattern from the search text field.
     */
    private void updateSearchPattern(Runnable refreshTagsTree) {
        String text = searchText.getText().trim();
        if (text.isEmpty()) {
            searchPattern = null;
            searchText.setToolTipText(SEARCH_REGEX_HINT);
        } else {
            try {
                searchPattern = Pattern.compile(text, Pattern.CASE_INSENSITIVE);
                searchText.setToolTipText(SEARCH_REGEX_HINT);
            } catch (PatternSyntaxException e) {
                // Invalid regex - show error in tooltip
                searchText.setToolTipText(NLS.bind(Messages.TagFilterView_InvalidRegex, e.getDescription()));
                searchPattern = null;
            }
        }

        // Refresh tags to update filtered counts
        if (hideEmptyTags()) {
            // Full refresh if filtering is enabled (will call updateFilteredResults)
            refreshTagsTree.run();
        } else {
            // Just refresh the tags tree to update the count column
            refreshCounts.run();
        }
    }

    /**
     * Check if a FQN matches the current search pattern.
     */
    boolean matchesSearch(String fqn) {
        if (searchPattern == null) {
            return true;
        }
        return searchPattern.matcher(fqn).find();
    }

    /**
     * Count the number of objects matching the search pattern for a tag.
     */
    int countMatchingObjects(TagEntry entry) {
        Set<String> objects = tagService.findObjectsByTag(entry.project(), entry.tag().getName());
        if (searchPattern == null) {
            return objects.size();
        }
        int count = 0;
        for (String fqn : objects) {
            if (matchesSearch(fqn)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Computes the text for the count column of the tags tree: for a tag entry
     * the (optionally search-filtered) object count, for a project the number of
     * tags it has.
     */
    String countColumnText(Object element) {
        if (element instanceof TagEntry entry) {
            Set<String> objects = tagService.findObjectsByTag(entry.project(), entry.tag().getName());
            if (searchPattern != null) {
                int filteredCount = 0;
                int totalCount = objects.size();
                for (String fqn : objects) {
                    if (matchesSearch(fqn)) {
                        filteredCount++;
                    }
                }
                return filteredCount + "/" + totalCount;
            }
            return String.valueOf(objects.size());
        } else if (element instanceof IProject project) {
            // Show total tags count for project
            List<Tag> tags = tagService.getTags(project);
            return NLS.bind(Messages.TagFilterView_ProjectTagCount, tags.size());
        }
        return "";
    }
}
