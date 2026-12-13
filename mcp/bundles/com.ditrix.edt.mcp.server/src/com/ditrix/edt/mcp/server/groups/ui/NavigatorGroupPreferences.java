/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.viewers.StructuredViewer;
import org.eclipse.jface.viewers.ViewerFilter;
import org.eclipse.ui.navigator.ICommonFilterDescriptor;
import org.eclipse.ui.navigator.INavigatorActivationService;
import org.eclipse.ui.navigator.INavigatorContentService;
import org.eclipse.ui.navigator.INavigatorFilterService;

import com.ditrix.edt.mcp.server.settings.PreferenceConstants;

/** Synchronizes Navigator group visibility and filtering with the preference store. */
final class NavigatorGroupPreferences
{
    private NavigatorGroupPreferences() { }

    private static final String GROUPED_OBJECTS_FILTER_ID =
        "com.ditrix.edt.mcp.server.groups.groupedObjectsFilter"; //$NON-NLS-1$

    /**
     * Applies the preference through CNF's public content and filter APIs.
     */
    static void applyPreference(IPreferenceStore preferenceStore,
        INavigatorContentService contentService, StructuredViewer viewer)
    {
        if (contentService == null)
        {
            return;
        }

        boolean enabled = isEnabled(preferenceStore);
        INavigatorActivationService activationService = contentService.getActivationService();
        INavigatorFilterService filterService = contentService.getFilterService();
        if (activationService == null || filterService == null)
        {
            return;
        }

        FilterPreferencePlan filterPlan = prepareFilterPreference(filterService, viewer, enabled);
        if (filterPlan == null)
        {
            return;
        }

        NavigatorContentChange change = NavigatorContentChange.plan(activationService, enabled);
        if (change == NavigatorContentChange.NONE && !filterPlan.isChangeRequired())
        {
            return;
        }

        change.apply(activationService, () -> {
            if (filterPlan.isChangeRequired())
            {
                applyFilterPreference(filterService, viewer, enabled, filterPlan);
            }
        });

        // The plugin preference is the source of truth; do not persist duplicate CNF state.
        contentService.update();
    }

    private static FilterPreferencePlan prepareFilterPreference(INavigatorFilterService filterService,
        StructuredViewer viewer, boolean enabled)
    {
        boolean serviceChangeRequired = filterService.isActive(GROUPED_OBJECTS_FILTER_ID) != enabled;
        if (!serviceChangeRequired && viewer == null)
        {
            return FilterPreferencePlan.NO_CHANGE;
        }

        // setActiveFilterIds replaces the complete set, so retain every active bound filter.
        Set<String> activeFilterIds = new LinkedHashSet<>();
        ICommonFilterDescriptor groupedObjectsDescriptor =
            collectActiveFilters(filterService, serviceChangeRequired, activeFilterIds);

        ViewerFilter groupedObjectsFilter = null;
        boolean viewerChangeRequired = false;
        if (viewer != null)
        {
            if (groupedObjectsDescriptor == null)
            {
                return null;
            }
            groupedObjectsFilter = filterService.getViewerFilter(groupedObjectsDescriptor);
            if (groupedObjectsFilter == null)
            {
                return null;
            }

            viewerChangeRequired = installed(viewer.getFilters(), groupedObjectsFilter) != enabled;
        }

        boolean changeRequired = serviceChangeRequired || viewerChangeRequired;
        if (!changeRequired)
        {
            return FilterPreferencePlan.NO_CHANGE;
        }

        String[] updatedActiveFilterIds = serviceChangeRequired ? updatedIds(activeFilterIds, enabled) : null;
        return new FilterPreferencePlan(updatedActiveFilterIds, groupedObjectsFilter,
            viewerChangeRequired);
    }

    private static String[] updatedIds(Set<String> activeFilterIds, boolean enabled)
    {
        if (enabled)
        {
            activeFilterIds.add(GROUPED_OBJECTS_FILTER_ID);
        }
        else
        {
            activeFilterIds.remove(GROUPED_OBJECTS_FILTER_ID);
        }
        return activeFilterIds.toArray(String[]::new);
    }

    private static boolean installed(ViewerFilter[] viewerFilters, ViewerFilter groupedObjectsFilter)
    {
        if (viewerFilters != null)
        {
            for (ViewerFilter viewerFilter : viewerFilters)
            {
                if (viewerFilter == groupedObjectsFilter)
                {
                    return true;
                }
            }
        }
        return false;
    }

    private static ICommonFilterDescriptor collectActiveFilters(INavigatorFilterService filterService,
        boolean serviceChangeRequired, Set<String> activeFilterIds)
    {
        ICommonFilterDescriptor groupedObjectsDescriptor = null;
        ICommonFilterDescriptor[] descriptors = filterService.getVisibleFilterDescriptors();
        if (descriptors == null)
        {
            return null;
        }
        for (ICommonFilterDescriptor descriptor : descriptors)
        {
            if (descriptor == null)
            {
                continue;
            }
            String filterId = descriptor.getId();
            if (GROUPED_OBJECTS_FILTER_ID.equals(filterId))
            {
                groupedObjectsDescriptor = descriptor;
            }
            if (serviceChangeRequired && filterId != null && filterService.isActive(filterId))
            {
                activeFilterIds.add(filterId);
            }
        }
        return groupedObjectsDescriptor;
    }

    private static void applyFilterPreference(INavigatorFilterService filterService,
        StructuredViewer viewer, boolean enabled, FilterPreferencePlan plan)
    {
        // The convenience update method persists CNF state, so update state and viewer separately.
        if (plan.activeFilterIds != null)
        {
            filterService.setActiveFilterIds(plan.activeFilterIds);
        }
        if (viewer != null && plan.viewerChangeRequired)
        {
            if (enabled)
            {
                viewer.addFilter(plan.groupedObjectsFilter);
            }
            else
            {
                viewer.removeFilter(plan.groupedObjectsFilter);
            }
        }
    }

    private static final class FilterPreferencePlan
    {
        private static final FilterPreferencePlan NO_CHANGE =
            new FilterPreferencePlan(null, null, false);

        private final String[] activeFilterIds;
        private final ViewerFilter groupedObjectsFilter;
        private final boolean viewerChangeRequired;

        private FilterPreferencePlan(String[] activeFilterIds,
            ViewerFilter groupedObjectsFilter, boolean viewerChangeRequired)
        {
            this.activeFilterIds = activeFilterIds;
            this.groupedObjectsFilter = groupedObjectsFilter;
            this.viewerChangeRequired = viewerChangeRequired;
        }

        private boolean isChangeRequired()
        {
            return activeFilterIds != null || viewerChangeRequired;
        }
    }

    /**
     * Resolves the effective preference, including the TRUE default for an uninitialized store.
     */
    static boolean isEnabled(IPreferenceStore preferenceStore)
    {
        if (preferenceStore == null
            || !preferenceStore.contains(PreferenceConstants.PREF_ENHANCE_NAVIGATOR))
        {
            return PreferenceConstants.DEFAULT_ENHANCE_NAVIGATOR;
        }
        return preferenceStore.getBoolean(PreferenceConstants.PREF_ENHANCE_NAVIGATOR);
    }
}
